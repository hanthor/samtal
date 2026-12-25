//! Searching what was written. This browser has the messages it got, decrypted, in its store; all of them are read once
//! when a search begins, and each word typed is then looked for in memory. The SDK's own index would add a whole text
//! engine to the download. Older messages that aren't encrypted are asked of the server.

use std::{
    cell::{Cell, RefCell},
    cmp::Reverse,
    collections::{HashMap, HashSet},
    rc::{Rc, Weak},
};

use js_sys::{Date, Function};
use matrix_sdk::{
    Client,
    ruma::{
        OwnedRoomId, OwnedUserId, RoomId, UserId,
        api::client::{
            filter::RoomEventFilter,
            search::search_events::v3::{Categories, Criteria, OrderBy, Request, SearchKeys},
        },
    },
};
use serde::{Deserialize, Serialize};
use wasm_bindgen::prelude::*;
use wasm_bindgen_futures::spawn_local;

use crate::{Session, hand};

/// More than anybody reads through; a further word narrows it down.
const SHOWN: usize = 200;
/// Milliseconds between two looks at what was found so far.
const EVERY: f64 = 300.0;

#[derive(Clone)]
struct Said {
    room: OwnedRoomId,
    id: String,
    sender: OwnedUserId,
    text: String,
    lower: String,
    at: f64,
}

#[derive(Serialize)]
struct Hit<'a> {
    room: &'a RoomId,
    id: &'a str,
    sender: &'a UserId,
    name: Option<String>,
    text: &'a str,
    timestamp: f64,
}

#[derive(Serialize)]
struct Found<'a> {
    /// What was looked for, since that may have changed meanwhile.
    query: &'a str,
    hits: Vec<Hit<'a>>,
    /// More may come.
    loading: bool,
}

/// The parts of an event that a search needs. The content of a deleted message is empty.
#[derive(Deserialize)]
struct Event {
    event_id: String,
    sender: OwnedUserId,
    origin_server_ts: f64,
    room_id: Option<OwnedRoomId>,
    content: Content,
}

#[derive(Deserialize)]
struct Content {
    body: Option<String>,
    #[serde(rename = "m.new_content")]
    new: Option<Body>,
    #[serde(rename = "m.relates_to")]
    relates: Option<Relates>,
}

#[derive(Deserialize)]
struct Body {
    body: Option<String>,
}

#[derive(Deserialize)]
struct Relates {
    rel_type: Option<String>,
    event_id: Option<String>,
    #[serde(rename = "m.in_reply_to")]
    reply: Option<serde::de::IgnoredAny>,
}

/// What a reply says itself: some apps put the message it answers before it, in lines that begin with `>`.
fn own_words(body: &str) -> &str {
    if !body.starts_with("> <") {
        return body;
    }
    let mut rest = body;
    while rest.starts_with('>') {
        rest = rest.split_once('\n').map_or("", |(_, rest)| rest);
    }
    rest.trim_start_matches('\n')
}

/// The messages among `events`, each as it reads after its last edit.
fn messages(events: Vec<Event>, room: Option<&RoomId>) -> Vec<Said> {
    let mut edits: HashMap<(String, OwnedUserId), (f64, String)> = HashMap::new();
    let mut said: Vec<Said> = Vec::new();
    for event in events {
        let relates = event.content.relates.as_ref();
        if relates.is_some_and(|relates| relates.rel_type.as_deref() == Some("m.replace")) {
            let (Some(of), Some(text)) = (event.content.relates.and_then(|relates| relates.event_id), event.content.new.and_then(|new| new.body)) else { continue };
            let last = edits.entry((of, event.sender)).or_insert((0.0, String::new()));
            if event.origin_server_ts >= last.0 {
                *last = (event.origin_server_ts, text);
            }
            continue;
        }
        let (Some(body), Some(room)) = (event.content.body, event.room_id.or_else(|| room.map(ToOwned::to_owned))) else { continue };
        let text = if relates.is_some_and(|relates| relates.reply.is_some()) { own_words(&body).to_owned() } else { body };
        said.push(Said { room, id: event.event_id, sender: event.sender, lower: String::new(), text, at: event.origin_server_ts });
    }
    for message in &mut said {
        if let Some((_, text)) = edits.remove(&(message.id.clone(), message.sender.clone())) {
            message.text = text;
        }
        message.lower = message.text.to_lowercase();
    }
    said
}

pub(crate) struct Search {
    client: Client,
    changed: Function,
    query: RefCell<String>,
    here: RefCell<Vec<Said>>,
    there: RefCell<Vec<Said>>,
    /// Still reading what this browser has.
    reading: Cell<bool>,
    /// The server was asked and hasn't answered.
    asking: Cell<bool>,
    /// Bumped by each question, so that only the last one is told of.
    asked: Cell<u32>,
    names: RefCell<HashMap<(OwnedRoomId, OwnedUserId), Option<String>>>,
}

impl Search {
    async fn read(search: Weak<Self>) {
        let Some(client) = search.upgrade().map(|search| search.client.clone()) else { return };
        let mut rooms = client.joined_rooms();
        rooms.sort_by_cached_key(|room| Reverse(room.latest_event_timestamp()));
        let mut told = Date::now();
        for room in rooms.iter().filter(|room| !room.is_space()) {
            let found = match client.event_cache_store().lock().await {
                Ok(store) => {
                    let store = match &store {
                        matrix_sdk_base::event_cache::store::EventCacheStoreLockState::Clean(store) | matrix_sdk_base::event_cache::store::EventCacheStoreLockState::Dirty(store) => store,
                    };
                    store.get_room_events(room.room_id(), Some("m.room.message"), None).await.unwrap_or_default()
                }
                Err(_) => continue,
            };
            // The search was closed meanwhile.
            let Some(search) = search.upgrade() else { return };
            let events = found.iter().filter_map(|event| event.raw().deserialize_as_unchecked::<Event>().ok()).collect();
            search.here.borrow_mut().extend(messages(events, Some(room.room_id())));
            if Date::now() - told > EVERY {
                search.tell().await;
                told = Date::now();
            }
        }
        if let Some(search) = search.upgrade() {
            search.reading.set(false);
            search.tell().await;
        }
    }

    /// Asks the server, which can read what isn't encrypted. Not every server has this; then there is what is here.
    async fn ask(self: Rc<Self>, query: String, question: u32) {
        let mut wanted = Criteria::new(query);
        wanted.keys = Some(vec![SearchKeys::ContentBody]);
        wanted.order_by = Some(OrderBy::Recent);
        let mut filter = RoomEventFilter::default();
        filter.limit = Some(50u8.into());
        filter.types = Some(vec!["m.room.message".to_owned()]);
        wanted.filter = filter;
        let mut categories = Categories::new();
        categories.room_events = Some(wanted);
        let answer = self.client.send(Request::new(categories)).await;
        if self.asked.get() != question {
            return;
        }
        if let Ok(answer) = answer {
            let events = answer.search_categories.room_events.results.into_iter().filter_map(|found| found.result?.deserialize_as_unchecked::<Event>().ok()).collect();
            *self.there.borrow_mut() = messages(events, None);
        }
        self.asking.set(false);
        self.tell().await;
    }

    async fn tell(&self) {
        let question = self.asked.get();
        let query = self.query.borrow().clone();
        if query.is_empty() {
            return;
        }
        let whole = query.to_lowercase();
        let words: Vec<_> = whole.split_whitespace().collect();
        let mut hits: Vec<Said> = self.here.borrow().iter().filter(|said| words.iter().all(|word| said.lower.contains(word))).cloned().collect();
        let known: HashSet<_> = self.here.borrow().iter().map(|said| said.id.clone()).collect();
        // What is here is newer: an edit, say, that the server's index doesn't look at.
        hits.extend(self.there.borrow().iter().filter(|said| !known.contains(&said.id)).cloned());
        hits.sort_by(|a, b| b.at.total_cmp(&a.at));
        let mut out = Vec::new();
        for said in &hits {
            if out.len() == SHOWN {
                break;
            }
            if !self.client.is_user_ignored(&said.sender).await {
                out.push(Hit { room: &said.room, id: &said.id, sender: &said.sender, name: self.name(said).await, text: &said.text, timestamp: said.at });
            }
        }
        // Something else is looked for by now.
        if self.asked.get() == question {
            hand(&self.changed, &Found { query: &query, hits: out, loading: self.reading.get() || self.asking.get() });
        }
    }

    async fn name(&self, said: &Said) -> Option<String> {
        let key = (said.room.clone(), said.sender.clone());
        if let Some(known) = self.names.borrow().get(&key) {
            return known.clone();
        }
        let member = match self.client.get_room(&said.room) {
            Some(room) => room.get_member_no_sync(&said.sender).await.ok().flatten(),
            None => None,
        };
        let name = member.and_then(|member| member.display_name().map(ToOwned::to_owned));
        self.names.borrow_mut().insert(key, name.clone());
        name
    }
}

#[wasm_bindgen]
impl Session {
    /// Begins a search over all conversations; `changed` gets what is found, newest first, until [`Self::close_search`].
    #[wasm_bindgen(js_name = openSearch)]
    pub fn open_search(&self, changed: Function) {
        let search = Rc::new(Search {
            client: self.client.clone(), changed, query: RefCell::default(), here: RefCell::default(), there: RefCell::default(),
            reading: Cell::new(true), asking: Cell::new(false), asked: Cell::new(0), names: RefCell::default(),
        });
        spawn_local(Search::read(Rc::downgrade(&search)));
        *self.search.borrow_mut() = Some(search);
    }

    /// Looks for messages that have all of these words, or parts of words.
    pub fn search(&self, words: String) {
        let Some(search) = self.search.borrow().clone() else { return };
        let query = words.trim().to_owned();
        let question = search.asked.get() + 1;
        search.asked.set(question);
        *search.query.borrow_mut() = query.clone();
        search.there.borrow_mut().clear();
        search.asking.set(!query.is_empty());
        if !query.is_empty() {
            let asking = search.clone();
            spawn_local(async move { search.tell().await });
            spawn_local(asking.ask(query, question));
        }
    }

    #[wasm_bindgen(js_name = closeSearch)]
    pub fn close_search(&self) {
        if let Some(search) = self.search.borrow_mut().take() {
            // Nobody listens any more, whatever still runs.
            search.asked.set(u32::MAX);
            search.query.borrow_mut().clear();
        }
    }
}
