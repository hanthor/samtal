//! The Matrix Rust SDK for Samtal in a browser: sign-in, the conversation list, one open conversation and sending.
//! The page passes plain values in and gets JSON out, the shapes [`Room`] and [`Message`] below, which the shared
//! screens' `MatrixRoom` and `MatrixMessage` are made of.

#![recursion_limit = "512"]

mod calls;
mod classic;
mod devices;
mod polls;
mod profile;
mod rooms;
mod rooms_delta;
mod search;

use std::{cell::{Cell, RefCell}, collections::{HashMap, HashSet}, rc::Rc, sync::{Arc, Weak}, time::Duration};

use futures_util::{FutureExt, StreamExt, pin_mut};
use imbl::Vector;
use js_sys::Function;
use matrix_sdk::{
    Client, Room as SdkRoom, event_handler::EventHandlerDropGuard,
    authentication::matrix::MatrixSession,
    encryption::{BackupDownloadStrategy, EncryptionSettings},
    notification_settings::RoomNotificationMode,
    media::{MediaFormat, MediaRequestParameters, MediaThumbnailSettings},
    ruma::{
        OwnedRoomId, RoomId, ServerName, UInt, UserId,
        events::{StateEventType, rtc::notification::CallIntent}, events::room::{MediaSource, message::{MessageType, RoomMessageEventContent, RoomMessageEventContentWithoutRelation, TextMessageEventContent}}, OwnedMxcUri,
        EventId, OwnedTransactionId,
    },
    attachment::{AttachmentInfo, BaseAudioInfo, BaseFileInfo, BaseImageInfo, BaseVideoInfo},
    room::edit::EditedContent,
    sleep::sleep,
    store::RoomLoadSettings,
};
use matrix_sdk_ui::{
    eyeball_im::VectorDiff,
    room_list_service::{RoomListItem, filters::new_filter_non_left},
    sync_service::SyncService,
    timeline::{
        AttachmentConfig, AttachmentSource, EventSendState, LatestEventValue, LatestEventValueLocalState, MsgLikeKind, RoomExt, SendTarget, Timeline,
        TimelineDetails, TimelineEventItemId, TimelineItem, TimelineItemContent,
    },
};
use serde::{Deserialize, Serialize};
use wasm_bindgen::prelude::*;
use wasm_bindgen_futures::spawn_local;

/// Changes to the list that come within this time are shown together.
const TOGETHER: Duration = Duration::from_millis(100);
/// Changes to the open conversation that come within this time are shown together: one frame's worth.
const FRAME: Duration = Duration::from_millis(16);
/// The list shows a line or two of the latest message; more than this only inflates every list sent to the page.
/// One long paste otherwise rides along, whole, in every emission for as long as it stays the latest message.
const SNIPPET: usize = 200;

/// The first [`SNIPPET`] characters of a snippet, cut on a character boundary.
pub(crate) fn snippet(text: String) -> String {
    match text.char_indices().nth(SNIPPET) {
        Some((at, _)) => text[..at].to_owned(),
        None => text,
    }
}
const PAGE: u16 = 40;

/// What a browser keeps to stay signed in: the server, the login and the name of the IndexedDB databases.
#[derive(Serialize, Deserialize)]
struct Saved {
    homeserver: String,
    store: String,
    session: MatrixSession,
}

/// What a message is, for the page to name in its own language. `Text` carries its words, `Poll` its question.
#[derive(Serialize, Clone, Copy, PartialEq)]
#[serde(rename_all = "camelCase")]
enum Kind {
    Text,
    Emote,
    Image,
    Video,
    Audio,
    Voice,
    File,
    Location,
    Sticker,
    Poll,
    Deleted,
    Undecryptable,
    Call,
    /// Joins, renames and the like; left out of the timeline.
    Other,
}

/// Compared with the room as last described, so a hand-over carries only rooms that actually changed.
#[derive(Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
struct Room {
    id: String,
    name: String,
    encrypted: bool,
    direct: bool,
    invited: bool,
    kind: Option<Kind>,
    text: Option<String>,
    own: bool,
    sender: Option<String>,
    failed: bool,
    timestamp: Option<f64>,
    unread: u32,
    marked_unread: bool,
    pinned: bool,
    archived: bool,
    call: bool,
    /// How many are on it.
    on_call: usize,
    avatar: Option<String>,
    muted: bool,
    /// The other person of a conversation of two.
    person: Option<String>,
    /// Who invites, while that isn't answered.
    inviter: Option<String>,
    inviter_name: Option<String>,
    people: u32,
}

/// One conversation-list hand-over, protocol 2: the whole list in `full`, or the rooms that changed
/// or arrived in `changed` (each at its place in the new list) and the ids that left in `removed`.
/// `seq` counts hand-overs from one subscription, so the page can tell a missed one from a delta it
/// can apply and ask again for the whole list; `count` is how long the new list is, which the page
/// checks its applying against. `recovery` rides along because the page used to re-read it on every
/// hand-over, and a change in it alone still has to reach the page. See [`rooms_delta`].
#[derive(Serialize)]
struct RoomsHand<'a> {
    v: u32,
    seq: u64,
    recovery: &'static str,
    count: usize,
    #[serde(skip_serializing_if = "Option::is_none")]
    full: Option<Vec<&'a Room>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    changed: Option<Vec<RoomAt<'a>>>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    removed: Vec<String>,
}

#[derive(Serialize)]
struct RoomAt<'a> {
    at: usize,
    room: &'a Room,
}

/// A photo, video, recording or file; [`Session::media`] fetches it.
#[derive(Serialize, Default)]
#[serde(rename_all = "camelCase")]
struct Attachment {
    name: String,
    mime: Option<String>,
    size: Option<f64>,
    width: Option<f64>,
    height: Option<f64>,
    /// There is a small picture of it, made by the sender or by the server.
    preview: bool,
    /// How long a recording is, in milliseconds.
    duration: Option<f64>,
    /// How loud a voice message is all along, from 0 to 1; nothing for other recordings.
    levels: Option<Vec<f32>>,
}

/// The message a reply answers; without a sender while it loads, without a kind when it can't be had.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Quote {
    id: String,
    sender: Option<String>,
    sender_name: Option<String>,
    kind: Option<Kind>,
    text: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Reaction {
    emoji: String,
    count: usize,
    own: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Message {
    /// Stays the same while a message goes from sending to sent.
    key: String,
    /// The event ID (`$…`), or the transaction ID until the server has the message.
    id: String,
    sender: String,
    sender_name: Option<String>,
    avatar: Option<String>,
    own: bool,
    timestamp: f64,
    kind: Kind,
    text: String,
    edited: bool,
    /// "sending", "failed" or "sent".
    state: &'static str,
    reactions: Vec<Reaction>,
    reply: Option<Quote>,
    attachment: Option<Attachment>,
    editable: bool,
    call: Option<Call>,
    poll: Option<polls::Poll>,
}

/// A call somebody started, as far as its notification tells.
#[derive(Serialize)]
struct Call {
    video: bool,
    declined: bool,
    ongoing: bool,
    joined: bool,
}

/// A device that went on a call or left it. How a call went, [`Messages`]' reader works out from these.
#[derive(Serialize)]
struct CallChange {
    at: f64,
    device: String,
    user: String,
    joined: bool,
}

/// A conversation's messages, oldest first, and what is needed to say how its calls went.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Messages {
    messages: Vec<Message>,
    call_changes: Vec<CallChange>,
}

fn fail(error: impl std::fmt::Display) -> JsError {
    JsError::new(&error.to_string())
}

/// The ID a message goes by, back from the page.
fn item_id(id: &str) -> Result<TimelineEventItemId, JsError> {
    Ok(if id.starts_with('$') { TimelineEventItemId::EventId(EventId::parse(id).map_err(fail)?) } else { TimelineEventItemId::TransactionId(OwnedTransactionId::from(id)) })
}

/// What a message carries besides words: how to show it, itself, and its small picture.
fn carried(content: &TimelineItemContent) -> Option<(Attachment, MediaSource, Option<MediaSource>)> {
    let TimelineItemContent::MsgLike(like) = content else { return None };
    let number = |value: UInt| u64::from(value) as f64;
    /// Pictures, videos and files name the same things in types of their own.
    macro_rules! of {
        ($media:expr) => {{
            let info = $media.info.as_deref();
            let small = info.and_then(|info| info.thumbnail_source.clone());
            (Attachment { name: $media.filename().to_owned(), mime: info.and_then(|i| i.mimetype.clone()), size: info.and_then(|i| i.size).map(number), ..Default::default() }, $media.source.clone(), small)
        }};
    }
    match &like.kind {
        MsgLikeKind::Message(message) => match message.msgtype() {
            MessageType::Image(image) => {
                let (mut attachment, source, small) = of!(image);
                if let Some(info) = &image.info { (attachment.width, attachment.height) = (info.width.map(number), info.height.map(number)); }
                attachment.preview = true;
                Some((attachment, source, small))
            }
            MessageType::Video(video) => {
                let (mut attachment, source, small) = of!(video);
                if let Some(info) = &video.info { (attachment.width, attachment.height) = (info.width.map(number), info.height.map(number)); }
                attachment.preview = small.is_some();
                Some((attachment, source, small))
            }
            MessageType::File(file) => Some(of!(file)),
            MessageType::Audio(audio) => {
                let info = audio.info.as_deref();
                let attachment = Attachment {
                    name: audio.filename().to_owned(), mime: info.and_then(|i| i.mimetype.clone()), size: info.and_then(|i| i.size).map(number),
                    duration: info.and_then(|i| i.duration).or_else(|| audio.audio.as_ref().map(|audio| audio.duration)).map(|length| length.as_millis() as f64),
                    levels: audio.voice.as_ref().map(|_| audio.audio.iter().flat_map(|audio| &audio.waveform).map(|level| (number(level.get()) / 1024.0).min(1.0) as f32).collect()),
                    ..Default::default()
                };
                Some((attachment, audio.source.clone(), None))
            }
            _ => None,
        },
        MsgLikeKind::Sticker(sticker) => {
            let content = sticker.content();
            let source: MediaSource = content.source.clone().into();
            let attachment = Attachment {
                name: content.body.clone(), mime: content.info.mimetype.clone(), size: content.info.size.map(number),
                width: content.info.width.map(number), height: content.info.height.map(number), preview: true, ..Default::default()
            };
            Some((attachment, source, content.info.thumbnail_source.clone()))
        }
        _ => None,
    }
}

fn quote(content: &TimelineItemContent) -> Option<Quote> {
    let details = content.in_reply_to()?;
    let mut out = Quote { id: details.event_id.to_string(), sender: None, sender_name: None, kind: None, text: String::new() };
    match &details.event {
        TimelineDetails::Ready(event) => {
            let (kind, text) = told(&event.content);
            (out.kind, out.text, out.sender) = (Some(kind), snippet(text), Some(event.sender.to_string()));
            if let TimelineDetails::Ready(profile) = &event.sender_profile { out.sender_name = profile.display_name.clone(); }
        }
        TimelineDetails::Error(_) => out.sender = Some(String::new()),
        _ => {}
    }
    Some(out)
}

fn told(content: &TimelineItemContent) -> (Kind, String) {
    use matrix_sdk::ruma::events::room::message::MessageType as T;
    let like = match content {
        TimelineItemContent::MsgLike(like) => like,
        TimelineItemContent::CallInvite | TimelineItemContent::RtcNotification { .. } => return (Kind::Call, String::new()),
        _ => return (Kind::Other, String::new()),
    };
    match &like.kind {
        MsgLikeKind::Message(message) => {
            let kind = match message.msgtype() {
                T::Emote(_) => Kind::Emote,
                T::Image(_) => Kind::Image,
                T::Video(_) => Kind::Video,
                T::Audio(audio) if audio.voice.is_some() => Kind::Voice,
                T::Audio(_) => Kind::Audio,
                T::File(_) => Kind::File,
                T::Location(_) => Kind::Location,
                _ => Kind::Text,
            };
            // A picture's words are what was written under it; its file name goes with the attachment.
            let text = match message.msgtype() {
                T::Image(image) => image.caption(),
                T::Video(video) => video.caption(),
                T::Audio(audio) => audio.caption(),
                T::File(file) => Some(file.caption().unwrap_or(file.filename())),
                _ => Some(message.body()),
            };
            (kind, text.unwrap_or_default().to_owned())
        }
        MsgLikeKind::Sticker(sticker) => (Kind::Sticker, sticker.content().body.clone()),
        MsgLikeKind::Poll(poll) => (Kind::Poll, poll.results().question),
        MsgLikeKind::Redacted => (Kind::Deleted, String::new()),
        MsgLikeKind::UnableToDecrypt(_) => (Kind::Undecryptable, String::new()),
        _ => (Kind::Other, String::new()),
    }
}

/// Whoever has joined is counted, this account too.
fn is_known(room: &SdkRoom) -> bool {
    room.state() != matrix_sdk::RoomState::Joined || room.joined_members_count() > 0 || room.name().is_some()
}

fn is_muted(room: &SdkRoom) -> bool {
    room.cached_user_defined_notification_mode() == Some(RoomNotificationMode::Mute)
}

async fn describe(room: &SdkRoom) -> Room {
    let mut out = Room {
        id: room.room_id().to_string(),
        // The room's own name first: the computed one can stay at the "Empty Room" it was before the name arrived.
        name: match room.name().filter(|name| !name.trim().is_empty()) {
            Some(name) => name,
            None => room.display_name().await.map(|name| name.to_string()).unwrap_or_default(),
        },
        // An invitation doesn't always say; only what is known not to be is called that.
        encrypted: room.encryption_state().is_encrypted() || (room.state() == matrix_sdk::RoomState::Invited && room.encryption_state().is_unknown()),
        direct: room.is_direct().await.unwrap_or(false),
        invited: room.state() == matrix_sdk::RoomState::Invited,
        kind: None,
        text: None,
        own: false,
        sender: None,
        failed: false,
        timestamp: None,
        unread: room.num_unread_messages().min(u32::MAX as u64) as u32,
        marked_unread: room.is_marked_unread(),
        pinned: room.is_favourite(),
        archived: room.is_low_priority(),
        call: room.has_active_room_call(),
        on_call: room.active_room_call_participants().iter().collect::<HashSet<_>>().len(),
        avatar: room.avatar_url().map(|url| url.to_string()),
        muted: is_muted(room),
        person: None,
        inviter: None,
        inviter_name: None,
        people: room.joined_members_count().min(u64::from(u32::MAX)) as u32,
    };
    if out.direct {
        out.person = room.direct_targets().iter().next().map(ToString::to_string);
    }
    if out.invited && let Ok(invite) = room.invite_details().await {
        out.inviter = Some(invite.inviter_id.to_string());
        out.inviter_name = invite.inviter.and_then(|member| member.display_name().map(ToOwned::to_owned));
    }
    if out.avatar.is_none() && out.direct {
        out.avatar = room.heroes().await.into_iter().next().and_then(|hero| hero.avatar_url).map(|url| url.to_string());
    }
    let name_of = |profile: &TimelineDetails<matrix_sdk_ui::timeline::Profile>| match profile {
        TimelineDetails::Ready(profile) => profile.display_name.clone(),
        _ => None,
    };
    match RoomExt::latest_event(room).await {
        LatestEventValue::Remote { timestamp, sender, is_own, profile, content } => {
            let (kind, text) = told(&content);
            (out.kind, out.text, out.own) = (Some(kind), Some(snippet(text)), is_own);
            out.sender = name_of(&profile).or_else(|| Some(sender.localpart().to_owned()));
            out.timestamp = Some(u64::from(timestamp.get()) as f64);
        }
        LatestEventValue::Local { timestamp, content, state, .. } => {
            let (kind, text) = told(&content);
            (out.kind, out.text, out.own) = (Some(kind), Some(snippet(text)), true);
            out.failed = matches!(state, LatestEventValueLocalState::CannotBeSent);
            out.timestamp = Some(u64::from(timestamp.get()) as f64);
        }
        _ => {}
    }
    out
}

fn message(item: &TimelineItem, me: Option<&UserId>) -> Option<Message> {
    let event = item.as_event()?;
    let (kind, text) = told(event.content());
    if kind == Kind::Other {
        return None;
    }
    let (sender_name, avatar) = match event.sender_profile() {
        TimelineDetails::Ready(profile) => (profile.display_name.clone(), profile.avatar_url.as_ref().map(ToString::to_string)),
        _ => (None, None),
    };
    let edited = matches!(event.content(), TimelineItemContent::MsgLike(like) if like.as_message().is_some_and(|m| m.is_edited()));
    Some(Message {
        key: item.unique_id().0.clone(),
        id: match event.identifier() {
            TimelineEventItemId::EventId(id) => id.to_string(),
            TimelineEventItemId::TransactionId(id) => id.to_string(),
        },
        sender: event.sender().to_string(),
        sender_name,
        avatar,
        own: event.is_own(),
        timestamp: u64::from(event.timestamp().get()) as f64,
        kind,
        text,
        edited,
        state: match event.send_state() {
            Some(EventSendState::NotSentYet { .. }) => "sending",
            Some(EventSendState::SendingFailed { .. }) => "failed",
            _ => "sent",
        },
        reactions: event.reactions().iter().map(|(emoji, senders)| Reaction { emoji: emoji.clone(), count: senders.len(), own: me.is_some_and(|me| senders.contains_key(me)) }).collect(),
        reply: quote(event.content()),
        attachment: carried(event.content()).map(|(attachment, ..)| attachment),
        editable: event.is_editable(),
        call: match event.content() {
            TimelineItemContent::RtcNotification { call_intent, declined_by, active_call_info } => Some(Call {
                video: *call_intent == Some(CallIntent::Video),
                declined: !declined_by.is_empty(),
                ongoing: active_call_info.is_some(),
                joined: active_call_info.as_ref().is_some_and(|call| call.is_joined),
            }),
            _ => None,
        },
        poll: event.content().as_poll().map(Into::into),
    })
}

fn call_change(item: &TimelineItem) -> Option<CallChange> {
    let event = item.as_event()?;
    let TimelineItemContent::OtherState(state) = event.content() else { return None };
    if state.content().event_type() != StateEventType::CallMember {
        return None;
    }
    let content = event.latest_json()?.get_field::<serde_json::Map<String, serde_json::Value>>("content").ok()??;
    Some(CallChange {
        at: u64::from(event.timestamp().get()) as f64,
        device: state.state_key().to_owned(),
        user: event.sender().to_string(),
        // Nothing once the device left; the older form has a list, which is empty then.
        joined: !content.is_empty() && content.get("memberships").and_then(|list| list.as_array()).is_none_or(|list| !list.is_empty()),
    })
}

fn hand<T: Serialize>(to: &Function, value: &T) {
    if let Ok(json) = serde_json::to_string(value) {
        let _ = to.call1(&JsValue::NULL, &JsValue::from_str(&json));
    }
}

fn hand_json(to: &Function, json: &str) {
    let _ = to.call1(&JsValue::NULL, &JsValue::from_str(json));
}

/// Fetches the messages that replies on screen answer and that are too old to be loaded; each once.
fn ask_for_answers(items: &Vector<Arc<TimelineItem>>, timeline: &Weak<Timeline>, asked: &mut HashSet<String>) {
    for event in items.iter().filter_map(|item| item.as_event()) {
        let Some(id) = event.event_id() else { continue };
        if !event.content().in_reply_to().is_some_and(|reply| matches!(reply.event, TimelineDetails::Unavailable)) || !asked.insert(id.to_string()) {
            continue;
        }
        let (Some(timeline), id) = (timeline.upgrade(), id.to_owned()) else { return };
        spawn_local(async move {
            let _ = timeline.fetch_details_for_event(&id).await;
        });
    }
}

struct Open {
    room: String,
    timeline: Arc<Timeline>,
    /// Following who types ends with it.
    _typing: EventHandlerDropGuard,
}

/// One signed-in account.
#[wasm_bindgen]
pub struct Session {
    client: Client,
    sync: Arc<SyncService>,
    /// Set where the server's own sync leaves conversations out; `sync` then never starts and only makes the list.
    classic: Option<classic::ClassicSync>,
    open: Rc<RefCell<Option<Open>>>,
    /// The conversation asked for last, which may still be opening.
    wanted: Rc<RefCell<Option<String>>>,
    /// Others aren't told what was read.
    quiet: Cell<bool>,
    search: RefCell<Option<Rc<search::Search>>>,
    /// Which room-list subscription is the live one; asking again (the page lost its place in the
    /// deltas) ends the one before and starts over with the whole list.
    rooms_generation: Rc<Cell<u64>>,
}

#[wasm_bindgen(start)]
pub fn start() {
    console_error_panic_hook::set_once();
}

async fn client(server: &str, store: &str) -> Result<Client, JsError> {
    // A new account gets its encryption identity here, as on the phone: without one nobody accepts this browser's calls.
    let encryption = EncryptionSettings { auto_enable_cross_signing: true, backup_download_strategy: BackupDownloadStrategy::AfterDecryptionFailure, ..Default::default() };
    let builder = Client::builder().indexeddb_store(store, None).handle_refresh_tokens().with_enable_automatic_back_pagination(true).with_encryption_settings(encryption);
    let builder = if server.contains("://") { builder.homeserver_url(server) } else { builder.server_name(&ServerName::parse(server).map_err(fail)?) };
    builder.build().await.map_err(fail)
}

/// The server someone meant: `@maya:example.org`, `example.org` or a full address.
fn server_of(typed: &str) -> String {
    match UserId::parse(typed) {
        Ok(user) => user.server_name().to_string(),
        Err(_) => typed.trim().trim_end_matches('/').to_owned(),
    }
}

/// How the server lets people in: `{"password": true, "sso": true, "homeserver": "https://…"}`.
#[wasm_bindgen(js_name = signInWays)]
pub async fn sign_in_ways(typed: String) -> Result<String, JsError> {
    use matrix_sdk::ruma::api::client::session::get_login_types::v3::LoginType;
    let server = server_of(&typed);
    let builder = Client::builder();
    let builder = if server.contains("://") { builder.homeserver_url(&server) } else { builder.server_name(&ServerName::parse(&server).map_err(fail)?) };
    let client = builder.build().await.map_err(fail)?;
    let flows = client.matrix_auth().get_login_types().await.map_err(fail)?.flows;
    Ok(serde_json::json!({
        "password": flows.iter().any(|flow| matches!(flow, LoginType::Password(_))),
        "sso": flows.iter().any(|flow| matches!(flow, LoginType::Sso(_))),
        "homeserver": client.homeserver().to_string(),
    })
    .to_string())
}

/// The server's own sign-in page; it returns to `back` with a `loginToken` for [`sign_in_with_token`].
#[wasm_bindgen(js_name = ssoAddress)]
pub async fn sso_address(homeserver: String, back: String) -> Result<String, JsError> {
    let client = Client::builder().homeserver_url(&homeserver).build().await.map_err(fail)?;
    client.matrix_auth().get_sso_login_url(&back, None).await.map_err(fail)
}

#[wasm_bindgen(js_name = signInWithPassword)]
pub async fn sign_in_with_password(homeserver: String, user: String, password: String, store: String) -> Result<Session, JsError> {
    let client = client(&homeserver, &store).await?;
    client.matrix_auth().login_username(&user, &password).initial_device_display_name("Samtal (web)").send().await.map_err(fail)?;
    Session::begin(client).await
}

#[wasm_bindgen(js_name = signInWithToken)]
pub async fn sign_in_with_token(homeserver: String, token: String, store: String) -> Result<Session, JsError> {
    let client = client(&homeserver, &store).await?;
    client.matrix_auth().login_token(&token).initial_device_display_name("Samtal (web)").send().await.map_err(fail)?;
    Session::begin(client).await
}

/// Continues with what [`Session::saved`] gave.
#[wasm_bindgen]
pub async fn restore(saved: String) -> Result<Session, JsError> {
    let saved: Saved = serde_json::from_str(&saved).map_err(fail)?;
    let client = client(&saved.homeserver, &saved.store).await?;
    client.matrix_auth().restore_session(saved.session, RoomLoadSettings::default()).await.map_err(fail)?;
    Session::begin(client).await
}

#[wasm_bindgen]
impl Session {
    async fn begin(client: Client) -> Result<Session, JsError> {
        let sync = SyncService::builder(client.clone()).with_offline_mode().build().await.map_err(fail)?;
        let classic = classic::needed(&client).then(|| classic::ClassicSync::start(&client));
        if classic.is_none() { sync.start().await; }
        Ok(Session { client, sync: Arc::new(sync), classic, open: Rc::default(), wanted: Rc::default(), quiet: Cell::new(false), search: RefCell::default(), rooms_generation: Rc::default() })
    }

    #[wasm_bindgen(js_name = userId)]
    pub fn user_id(&self) -> String {
        self.client.user_id().map(ToString::to_string).unwrap_or_default()
    }

    /// What to keep for [`restore`]. It holds the access token, so it belongs in this browser only.
    pub fn saved(&self, store: String) -> Option<String> {
        let session = self.client.matrix_auth().session()?;
        serde_json::to_string(&Saved { homeserver: self.client.homeserver().to_string(), store, session }).ok()
    }

    /// Calls `changed` when the server handed out new tokens and [`Self::saved`] is out of date.
    #[wasm_bindgen(js_name = onTokens)]
    pub fn on_tokens(&self, changed: Function) {
        let mut changes = self.client.subscribe_to_session_changes();
        spawn_local(async move {
            while let Ok(change) = changes.recv().await {
                let signed_out = matches!(change, matrix_sdk::SessionChange::UnknownToken { .. });
                let _ = changed.call1(&JsValue::NULL, &JsValue::from_bool(signed_out));
            }
        });
    }

    /// The conversation list, newest first, now and after every change.
    ///
    /// `protocol` 2 is handed [`RoomsHand`] envelopes — the whole list first, then only the rooms
    /// that changed — where the list of a big account is over a megabyte of JSON and one changed
    /// room used to re-send all of it, several times a second through a sync. A page that asks
    /// without a protocol (an older page against this core) is handed the whole list as a plain
    /// array, as before. Asking again ends the subscription before and starts over with the whole
    /// list, which is how the page recovers when it has lost its place in the deltas. Nothing here
    /// waits longer than it did: the gathering below is the same 100 ms it always was, so a change
    /// shows no later than before — only less is carried.
    #[wasm_bindgen(js_name = onRooms)]
    pub fn on_rooms(&self, changed: Function, protocol: Option<u32>) {
        let service = self.sync.room_list_service();
        let client = self.client.clone();
        let generation = self.rooms_generation.get() + 1;
        self.rooms_generation.set(generation);
        let live = self.rooms_generation.clone();
        spawn_local(async move {
            let Ok(list) = service.all_rooms().await else { return };
            let (entries, controller) = list.entries_with_dynamic_adapters(usize::MAX);
            controller.set_filter(Box::new(new_filter_non_left()));
            pin_mut!(entries);
            let mut rooms: Vector<RoomListItem> = Vector::new();
            // An account can have many hundreds of them, so only those that changed are described anew.
            let mut described: HashMap<OwnedRoomId, Room> = HashMap::new();
            // The ids last handed to the page, in order, and the recovery state handed with them.
            // Against these, an emission that changed nothing the page shows is skipped without
            // serializing anything: serializing thousands of rooms to compare strings was itself
            // the cost of finding out nothing had changed.
            let mut handed: Option<(Vec<String>, &'static str)> = None;
            let mut seq = 0_u64;
            // What the hand-overs cost, said in the console every twenty of them (10WH web:) so the
            // modelled parse cost can be replaced with a measured one from a real account.
            let (mut hands, mut fulls, mut deltas, mut skipped, mut carried, mut bytes, mut serialize_ms) = (0_u64, 0_u64, 0_u64, 0_u64, 0_u64, 0_usize, 0.0_f64);
            while let Some(diffs) = entries.next().await {
                if live.get() != generation {
                    return;
                }
                let mut stale = HashSet::new();
                let mut take = |diffs: Vec<VectorDiff<RoomListItem>>| {
                    for diff in diffs {
                        match &diff {
                            VectorDiff::Append { values } | VectorDiff::Reset { values } => stale.extend(values.iter().map(|room| room.room_id().to_owned())),
                            VectorDiff::PushFront { value } | VectorDiff::PushBack { value } | VectorDiff::Insert { value, .. } | VectorDiff::Set { value, .. } => {
                                stale.insert(value.room_id().to_owned());
                            }
                            _ => {}
                        }
                        diff.apply(&mut rooms);
                    }
                };
                take(diffs);
                // At first they come one by one.
                sleep(TOGETHER).await;
                while let Some(Some(diffs)) = entries.next().now_or_never() {
                    take(diffs);
                }
                if live.get() != generation {
                    return;
                }
                let shown: Vec<_> = rooms.iter().filter(|room| !room.is_space()).collect();
                // Rooms whose contents differ from what was last handed over, by id. A room described
                // anew that comes out the same — the SDK announces more than the page shows — is not
                // one of them, and neither is one whose muting alone was re-read and held.
                let mut dirty: HashSet<String> = HashSet::new();
                // Describing waits on the store; doing them one by one makes the first list of a big account
                // wait for thousands of round trips in a row. A chunk at a time keeps the store from being
                // asked for everything at once.
                let mut fresh: Vec<&RoomListItem> = Vec::new();
                for room in &shown {
                    if stale.contains(room.room_id()) || !described.contains_key(room.room_id()) {
                        fresh.push(room);
                    } else if let Some(known) = described.get_mut(room.room_id()) {
                        // The account's rules are no part of the conversation: changing them doesn't announce it.
                        let muted = is_muted(room);
                        if known.muted != muted {
                            known.muted = muted;
                            dirty.insert(room.room_id().to_string());
                        }
                    }
                }
                for chunk in fresh.chunks(32) {
                    let done = futures_util::future::join_all(chunk.iter().map(|room| describe(room))).await;
                    for (room, room_described) in chunk.iter().zip(done) {
                        if described.get(room.room_id()) != Some(&room_described) {
                            dirty.insert(room.room_id().to_string());
                        }
                        described.insert(room.room_id().to_owned(), room_described);
                    }
                }
                let ids: HashSet<_> = shown.iter().map(|room| room.room_id()).collect();
                described.retain(|id, _| ids.contains(&**id));
                // The SDK lists them before it has put in what the server says of them.
                let list: Vec<_> = shown.iter().filter(|room| is_known(room)).filter_map(|room| described.get(room.room_id())).collect();
                let new_ids: Vec<&str> = list.iter().map(|room| room.id.as_str()).collect();
                let recovery = match client.encryption().recovery().state() {
                    matrix_sdk::encryption::recovery::RecoveryState::Unknown => "unknown",
                    matrix_sdk::encryption::recovery::RecoveryState::Enabled => "enabled",
                    matrix_sdk::encryption::recovery::RecoveryState::Disabled => "disabled",
                    matrix_sdk::encryption::recovery::RecoveryState::Incomplete => "incomplete",
                };
                // Nothing the page shows changed — same rooms, same order, none of them dirty, same
                // recovery state — so nothing is serialized and nothing is handed over.
                if let Some((old_ids, old_recovery)) = &handed
                    && old_ids.len() == new_ids.len()
                    && old_ids.iter().zip(&new_ids).all(|(old, new)| old == new)
                    && *old_recovery == recovery
                    && !new_ids.iter().any(|id| dirty.contains(*id))
                {
                    skipped += 1;
                } else {
                    seq += 1;
                    let delta = match (&handed, protocol) {
                        (Some((old_ids, _)), Some(2)) => rooms_delta::delta(old_ids, &new_ids, &dirty),
                        _ => None,
                    };
                    let started = js_sys::Date::now();
                    let json = match (protocol, &delta) {
                        (Some(2), Some(delta)) => {
                            deltas += 1;
                            carried += delta.changed.len() as u64;
                            serde_json::to_string(&RoomsHand {
                                v: 2,
                                seq,
                                recovery,
                                count: list.len(),
                                full: None,
                                // A changed room's place is its place in this list.
                                changed: Some(delta.changed.iter().map(|(at, _)| RoomAt { at: *at, room: list[*at] }).collect()),
                                removed: delta.removed.clone(),
                            })
                        }
                        (Some(2), None) => {
                            fulls += 1;
                            carried += list.len() as u64;
                            serde_json::to_string(&RoomsHand { v: 2, seq, recovery, count: list.len(), full: Some(list.clone()), changed: None, removed: Vec::new() })
                        }
                        _ => {
                            fulls += 1;
                            carried += list.len() as u64;
                            serde_json::to_string(&list)
                        }
                    };
                    serialize_ms += js_sys::Date::now() - started;
                    if let Ok(json) = json {
                        bytes += json.len();
                        hands += 1;
                        hand_json(&changed, &json);
                        handed = Some(match (handed.take(), &delta) {
                            (Some((mut old_ids, _)), Some(delta)) => {
                                rooms_delta::apply_in_place(&mut old_ids, delta);
                                (old_ids, recovery)
                            }
                            _ => (new_ids.iter().map(|id| (*id).to_owned()).collect(), recovery),
                        });
                    }
                }
                if hands + skipped >= 20 {
                    rooms::log(&format!(
                        "10WH web: core rooms hands={hands} full={fulls} delta={deltas} skipped={skipped} rooms={} carried={carried} bytes={bytes} serializeMs={serialize_ms:.1}",
                        handed.as_ref().map_or(0, |(ids, _)| ids.len()),
                    ));
                    (hands, fulls, deltas, skipped, carried, bytes, serialize_ms) = (0, 0, 0, 0, 0, 0, 0.0);
                }
            }
        });
    }

    /// Opens a conversation; `changed` gets its messages, oldest first, and `typing` the names of who is writing, until
    /// another one is opened.
    #[wasm_bindgen(js_name = openRoom)]
    pub async fn open_room(&self, id: String, changed: Function, typing: Function) -> Result<(), JsError> {
        let room_id = RoomId::parse(&id).map_err(fail)?;
        let room = self.client.get_room(&room_id).ok_or_else(|| JsError::new("no such conversation"))?;
        // Opening takes a while during the first sync; the last one asked for is the one that opens.
        self.open.borrow_mut().take();
        *self.wanted.borrow_mut() = Some(id.clone());
        self.sync.room_list_service().set_room_subscriptions(&[&room_id]).await;
        let timeline = Arc::new(room.timeline().await.map_err(fail)?);
        if self.wanted.borrow().as_deref() != Some(id.as_str()) {
            return Ok(());
        }
        let (following, mut writers) = room.subscribe_to_typing_notifications();
        *self.open.borrow_mut() = Some(Open { room: id, timeline: timeline.clone(), _typing: following });
        let writers_room = room.clone();
        spawn_local(async move {
            // Ends once `following` is dropped.
            while let Ok(ids) = writers.recv().await {
                let mut names = Vec::new();
                for id in ids {
                    let member = writers_room.get_member_no_sync(&id).await.ok().flatten();
                    names.push(member.and_then(|member| member.display_name().map(ToOwned::to_owned)).unwrap_or_else(|| id.localpart().to_owned()));
                }
                hand(&typing, &names);
            }
        });
        let (mut items, stream) = timeline.subscribe().await;
        let me = self.client.user_id().map(ToOwned::to_owned);
        let list = move |items: &Vector<Arc<TimelineItem>>| Messages {
            messages: items.iter().filter_map(|item| message(item, me.as_deref())).collect(),
            call_changes: items.iter().filter_map(|item| call_change(item)).collect(),
        };
        hand(&changed, &list(&items));
        let weak = Arc::downgrade(&timeline);
        let answers = weak.clone();
        spawn_local(async move {
            pin_mut!(stream);
            let mut asked = HashSet::new();
            ask_for_answers(&items, &answers, &mut asked);
            let mut handed_at = 0.0;
            while let Some(diffs) = stream.next().await {
                // Another conversation is open now.
                if weak.strong_count() == 0 {
                    return;
                }
                diffs.into_iter().for_each(|diff| diff.apply(&mut items));
                // During a sync these come in bursts, and each one re-sends the whole conversation to the
                // page to decode and draw anew, so a burst is gathered for a frame and shown once. A change
                // on its own — a message arriving, one's own going out — is shown at once, as before:
                // gathering must never make the conversation feel slower to save work nobody sees.
                let since = js_sys::Date::now() - handed_at;
                if since < FRAME.as_millis() as f64 {
                    sleep(Duration::from_millis((FRAME.as_millis() as f64 - since) as u64)).await;
                    while let Some(Some(diffs)) = stream.next().now_or_never() {
                        diffs.into_iter().for_each(|diff| diff.apply(&mut items));
                    }
                    if weak.strong_count() == 0 {
                        return;
                    }
                }
                hand(&changed, &list(&items));
                handed_at = js_sys::Date::now();
                ask_for_answers(&items, &answers, &mut asked);
            }
        });
        let receipt = self.receipt();
        spawn_local(async move {
            timeline.fetch_members().await;
            let _ = timeline.paginate_backwards(PAGE).await;
            let _ = timeline.mark_as_read(receipt).await;
        });
        Ok(())
    }

    #[wasm_bindgen(js_name = closeRoom)]
    pub fn close_room(&self) {
        self.wanted.borrow_mut().take();
        self.open.borrow_mut().take();
    }

    fn opened(&self, room: &str) -> Option<Arc<Timeline>> {
        self.open.borrow().as_ref().filter(|open| open.room == room).map(|open| open.timeline.clone())
    }

    /// What happens to a message names its conversation: another may be open by now, or this one still opening.
    async fn timeline(&self, room: &str) -> Result<Arc<Timeline>, JsError> {
        if let Some(timeline) = self.opened(room) {
            return Ok(timeline);
        }
        let room = self.client.get_room(&RoomId::parse(room).map_err(fail)?).ok_or_else(|| JsError::new("no such conversation"))?;
        Ok(Arc::new(room.timeline().await.map_err(fail)?))
    }

    /// Tells the others that this account is writing, or that it stopped; the SDK leaves out what they know already.
    #[wasm_bindgen(js_name = setTyping)]
    pub async fn set_typing(&self, room: String, on: bool) -> Result<(), JsError> {
        let room = self.client.get_room(&RoomId::parse(room).map_err(fail)?).ok_or_else(|| JsError::new("no such conversation"))?;
        room.typing_notice(on).await.map_err(fail)
    }

    #[wasm_bindgen(js_name = openRoomId)]
    pub fn open_room_id(&self) -> Option<String> {
        self.open.borrow().as_ref().map(|open| open.room.clone())
    }

    /// Loads older messages; true once the beginning is reached.
    pub async fn older(&self, room: String) -> Result<bool, JsError> {
        let timeline = self.opened(&room).ok_or_else(|| JsError::new("this conversation isn't open"))?;
        timeline.paginate_backwards(PAGE).await.map_err(fail)
    }

    /// Sends words, as an answer to the message `reply_to` if there is one.
    pub async fn send(&self, room: String, text: String, reply_to: Option<String>) -> Result<(), JsError> {
        let timeline = self.timeline(&room).await?;
        match reply_to {
            Some(id) => timeline.send_reply(RoomMessageEventContentWithoutRelation::text_plain(text), EventId::parse(&id).map_err(fail)?).await,
            None => timeline.send(RoomMessageEventContent::text_plain(text).into()).await,
        }
        .map_err(fail)?;
        Ok(())
    }

    /// Queues a file; it shows as being sent at once. `width` and `height` are a picture's or video's, else 0.
    #[wasm_bindgen(js_name = sendFile)]
    pub async fn send_file(&self, room: String, name: String, mime: String, bytes: Vec<u8>, width: u32, height: u32, caption: Option<String>, reply_to: Option<String>) -> Result<(), JsError> {
        let timeline = self.timeline(&room).await?;
        let mime: mime::Mime = mime.parse().unwrap_or(mime::APPLICATION_OCTET_STREAM);
        let size = u32::try_from(bytes.len()).ok().map(UInt::from);
        let (width, height) = ((width > 0).then(|| UInt::from(width)), (height > 0).then(|| UInt::from(height)));
        let info = match mime.type_() {
            mime::IMAGE => AttachmentInfo::Image(BaseImageInfo { width, height, size, ..Default::default() }),
            mime::VIDEO => AttachmentInfo::Video(BaseVideoInfo { width, height, size, ..Default::default() }),
            mime::AUDIO => AttachmentInfo::Audio(BaseAudioInfo { size, ..Default::default() }),
            _ => AttachmentInfo::File(BaseFileInfo { size }),
        };
        let config = AttachmentConfig {
            info: Some(info),
            caption: caption.map(TextMessageEventContent::plain),
            in_reply_to: reply_to.map(EventId::parse).transpose().map_err(fail)?,
            ..Default::default()
        };
        timeline.send_attachment(AttachmentSource::Data { bytes, filename: name }, mime, config).use_send_queue().await.map_err(fail)
    }

    /// Adds this reaction, or takes back one's own.
    pub async fn react(&self, room: String, id: String, emoji: String) -> Result<(), JsError> {
        self.timeline(&room).await?.toggle_reaction(&item_id(&id)?, &emoji).await.map_err(fail)?;
        Ok(())
    }

    pub async fn edit(&self, room: String, id: String, text: String) -> Result<(), JsError> {
        self.timeline(&room).await?.edit(&item_id(&id)?, EditedContent::RoomMessage(RoomMessageEventContentWithoutRelation::text_plain(text))).await.map_err(fail)
    }

    /// Deletes a message for everyone, or drops one that wasn't sent.
    pub async fn delete(&self, room: String, id: String) -> Result<(), JsError> {
        self.timeline(&room).await?.redact(&item_id(&id)?, None).await.map_err(fail)
    }

    /// Tries a message again that couldn't be sent.
    pub async fn retry(&self, room: String, id: String) -> Result<(), JsError> {
        self.timeline(&room).await?.retry_send(&item_id(&id)?, SendTarget::Event).await.map_err(fail)?;
        Ok(())
    }

    /// What the message `id` of a conversation carries, decrypted; `small` for a picture to show in the timeline.
    pub async fn media(&self, room: String, id: String, small: bool) -> Result<Vec<u8>, JsError> {
        let wanted = item_id(&id)?;
        let items = self.timeline(&room).await?.items().await;
        let found = items.iter().filter_map(|item| item.as_event()).find(|event| event.identifier() == wanted).and_then(|event| carried(event.content()));
        let (_, source, preview) = found.ok_or_else(|| JsError::new("this message carries nothing"))?;
        let (source, format) = match (small, preview, source) {
            (true, Some(preview), _) => (preview, MediaFormat::File),
            // The server makes one, where it can read the picture; one still on its way up is only here.
            (true, None, MediaSource::Plain(url)) if id.starts_with('$') => (MediaSource::Plain(url), MediaFormat::Thumbnail(MediaThumbnailSettings::new(UInt::from(800u32), UInt::from(800u32)))),
            (_, _, source) => (source, MediaFormat::File),
        };
        self.client.media().get_media_content(&MediaRequestParameters { source, format }, true).await.map_err(fail)
    }

    #[wasm_bindgen(js_name = markRead)]
    pub async fn mark_read(&self, room: String) -> Result<(), JsError> {
        let timeline = self.opened(&room).ok_or_else(|| JsError::new("this conversation isn't open"))?;
        timeline.mark_as_read(self.receipt()).await.map_err(fail)?;
        Ok(())
    }

    /// A picture (`mxc://…`) about `size` pixels square.
    pub async fn picture(&self, url: String, size: u32) -> Result<Vec<u8>, JsError> {
        let request = MediaRequestParameters {
            source: MediaSource::Plain(OwnedMxcUri::from(url)),
            format: MediaFormat::Thumbnail(MediaThumbnailSettings::new(UInt::from(size), UInt::from(size))),
        };
        self.client.media().get_media_content(&request, true).await.map_err(fail)
    }

    /// Unlocks earlier encrypted messages with the account's recovery key, and verifies this browser with it.
    pub async fn recover(&self, key: String) -> Result<(), JsError> {
        self.client.encryption().recovery().recover(key.trim()).await.map_err(fail)
    }

    /// "enabled", "disabled", "incomplete" (the recovery key is needed here) or "unknown" until the first sync.
    #[wasm_bindgen(js_name = recoveryState)]
    pub fn recovery_state(&self) -> String {
        use matrix_sdk::encryption::recovery::RecoveryState::*;
        match self.client.encryption().recovery().state() {
            Unknown => "unknown",
            Enabled => "enabled",
            Disabled => "disabled",
            Incomplete => "incomplete",
        }
        .to_owned()
    }

    #[wasm_bindgen(js_name = signOut)]
    pub async fn sign_out(&self) -> Result<(), JsError> {
        self.close_room();
        match &self.classic {
            Some(classic) => classic.stop(),
            None => self.sync.stop().await,
        }
        self.client.matrix_auth().logout().await.map_err(fail)?;
        Ok(())
    }
}
