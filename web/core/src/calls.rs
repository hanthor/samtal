//! What calls need from Matrix. The call engine (matrix-rust-rtc, resources/calls.js) decides what is sent and what it
//! means; this sends it as asked and hands over what arrives. It follows the engine's own bridge to this SDK,
//! `matrix-rtc-matrix-sdk`, which doesn't build for browsers.

use std::{cell::Cell, collections::HashSet, rc::Rc, sync::{Arc, Mutex}, time::Duration};

use futures_util::{FutureExt, pin_mut, select_biased};
use js_sys::{Function, Reflect};
use matrix_sdk::{
    Client, Room, RoomMemberships,
    config::RequestConfig,
    deserialized_responses::{AlgorithmInfo, DeviceLinkProblem, EncryptionInfo, RawAnySyncOrStrippedState, VerificationLevel, VerificationState},
    event_handler::EventHandlerDropGuard,
    room::{IncludeRelations, RelationsOptions},
    ruma::{
        DeviceId, EventId, OwnedUserId, RoomId, UInt, UserId,
        api::{
            client::{
                delayed_events::{DelayParameters, delayed_state_event, update_delayed_event::UpdateAction},
                state::{get_state_events, send_state_event},
            },
            error::{ErrorKind, RetryAfter},
        },
        events::{
            AnyStateEventContent, AnySyncMessageLikeEvent, AnyToDeviceEvent, AnyToDeviceEventContent, StateEventType, TimelineEventType,
            relation::RelationType,
            room::encrypted::OriginalSyncRoomEncryptedEvent,
            rtc::notification::{CallIntent, NotificationType},
        },
        serde::Raw,
    },
    sleep::sleep,
};
use matrix_sdk_base::crypto::{CollectStrategy, OlmError};
use tokio::sync::broadcast::error::RecvError;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use wasm_bindgen::prelude::*;
use wasm_bindgen_futures::spawn_local;

use crate::{Session, hand};

/// A sync that touches the room can wake a subscription twice, and each time costs a request for the room's state.
const TOGETHER: Duration = Duration::from_millis(250);
const RETRY: Duration = Duration::from_secs(5);
const HANDS: u32 = 50;
/// In milliseconds.
const KEY_WAIT: f64 = 30_000.0;

/// An error as the engine reads it: what the server said, or that asking again is no use.
fn refusal(message: String) -> js_sys::Error {
    let error = js_sys::Error::new(&message);
    put(&error, "permanent", true);
    error
}

fn put(error: &js_sys::Error, name: &str, value: impl Into<JsValue>) {
    let _ = Reflect::set(error, &name.into(), &value.into());
}

fn wrong(error: impl std::fmt::Display) -> JsValue {
    refusal(error.to_string()).into()
}

fn failed(error: impl Into<matrix_sdk::Error>) -> JsValue {
    let error = error.into();
    // Our own encryption refused the recipients, such as while this browser isn't verified: nothing was sent.
    if matches!(&error, matrix_sdk::Error::OlmError(olm) if matches!(**olm, OlmError::SessionRecipientCollectionError(_))) {
        return wrong(error);
    }
    let out = js_sys::Error::new(&error.to_string());
    if let Some(said) = error.as_client_api_error() {
        put(&out, "httpStatus", said.status_code.as_u16());
        if let Some(kind) = said.error_kind() {
            put(&out, "errcode", kind.errcode().to_string());
            if let ErrorKind::LimitExceeded(limit) = kind && let Some(RetryAfter::Delay(delay)) = limit.retry_after {
                let data = js_sys::Object::new();
                let _ = Reflect::set(&data, &"retry_after_ms".into(), &(delay.as_millis() as f64).into());
                put(&out, "data", data);
            }
        }
    }
    out.into()
}

/// The engine sends again by itself, so one request must not take longer than its patience.
fn promptly() -> RequestConfig {
    RequestConfig::new().timeout(Duration::from_secs(10)).retry_limit(2)
}

fn as_event<T>(raw: &Raw<T>, encryption: Value) -> Option<Value> {
    let field = |name: &str| raw.get_field::<Value>(name).ok().flatten();
    Some(json!({
        "event_id": field("event_id")?, "sender": field("sender")?, "event_type": field("type")?, "state_key": field("state_key"),
        "origin_server_ts": field("origin_server_ts").unwrap_or(json!(0)), "content": field("content").unwrap_or(json!({})), "encryption": encryption,
    }))
}

fn cleartext() -> Value {
    json!({ "kind": "cleartext" })
}

/// Whether an event was encrypted, by which device, and whether that device's owner vouches for it.
fn encryption(info: Option<&EncryptionInfo>) -> Value {
    let Some(info) = info else { return cleartext() };
    let confirmed = !matches!(
        info.verification_state,
        VerificationState::Unverified(VerificationLevel::UnsignedDevice | VerificationLevel::None(_) | VerificationLevel::MismatchedSender)
    );
    json!({ "kind": "encrypted", "sender_device_id": info.sender_device, "sender_confirmed": confirmed })
}

/// Whether "not vouched for" may only mean that the sender's keys haven't been fetched yet.
async fn unsettled(client: &Client, info: &EncryptionInfo) -> bool {
    match info.verification_state {
        VerificationState::Unverified(VerificationLevel::None(DeviceLinkProblem::MissingDevice)) => true,
        VerificationState::Unverified(VerificationLevel::UnsignedDevice) => client.encryption().get_user_identity(&info.sender).await.ok().flatten().is_none(),
        _ => false,
    }
}

/// Fetches the sender's keys and looks again: the engine refuses a media key from an unknown device for good.
async fn settled(client: &Client, info: &EncryptionInfo) -> Value {
    if let AlgorithmInfo::OlmV1Curve25519AesSha2 { curve25519_public_key_base64: key } = &info.algorithm_info
        && client.encryption().request_user_identity(&info.sender).await.is_ok()
        && let Ok(devices) = client.encryption().get_user_devices(&info.sender).await
        && let Some(device) = devices.devices().find(|device| device.curve25519_key().is_some_and(|known| known.to_base64() == *key))
    {
        return json!({ "kind": "encrypted", "sender_device_id": device.device_id(), "sender_confirmed": device.is_verified() || device.is_cross_signed_by_owner() });
    }
    encryption(Some(info))
}

/// A subscription; dropping or stopping it ends it.
#[wasm_bindgen]
pub struct Watch {
    live: Rc<Cell<bool>>,
    handlers: Vec<EventHandlerDropGuard>,
}

#[wasm_bindgen]
impl Watch {
    pub fn stop(&mut self) {
        self.live.set(false);
        self.handlers.clear();
    }
}

impl Drop for Watch {
    fn drop(&mut self) {
        self.live.set(false);
    }
}

fn tell(to: &Function, kind: &str, value: Value) {
    let _ = to.call2(&JsValue::NULL, &kind.into(), &value.to_string().into());
}

/// Hands over everything a call follows in a room, complete each time; false when something couldn't be read.
async fn room_as_it_is(room: &Room, state_types: &[String], to: &Function) -> bool {
    let mut complete = true;
    match room.latest_encryption_state().await {
        Ok(state) => tell(to, "encryption", json!(state.is_encrypted())),
        Err(_) => complete = false,
    }
    // Who is on the call is kept up to date by syncing; anything else has to be asked for.
    let (kept, asked): (Vec<_>, Vec<_>) = state_types.iter().partition(|name| StateEventType::from(name.as_str()) == StateEventType::CallMember);
    for name in kept {
        match room.get_state_events(StateEventType::from(name.as_str())).await {
            Ok(events) => {
                let events = events.iter().filter_map(|event| match event {
                    RawAnySyncOrStrippedState::Sync(raw) => as_event(raw, cleartext()),
                    RawAnySyncOrStrippedState::Stripped(_) => None,
                });
                tell(to, "state", json!({ "type": name, "events": events.collect::<Vec<_>>() }));
            }
            Err(_) => complete = false,
        }
    }
    if !asked.is_empty() {
        match room.client().send(get_state_events::v3::Request::new(room.room_id().to_owned())).await {
            Ok(answer) => {
                for name in asked {
                    let events = answer.room_state.iter().filter(|raw| raw.get_field::<String>("type").ok().flatten().as_ref() == Some(name));
                    tell(to, "state", json!({ "type": name, "events": events.filter_map(|raw| as_event(raw, cleartext())).collect::<Vec<_>>() }));
                }
            }
            // "Couldn't be read" must not look like "there is none", which would end the call.
            Err(_) => complete = false,
        }
    }
    match room.members(RoomMemberships::JOIN).await {
        Ok(members) => tell(to, "members", json!(members.iter().map(|member| member.user_id()).collect::<Vec<_>>())),
        Err(_) => complete = false,
    }
    complete
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Recipient {
    user_id: String,
    device_id: String,
}

fn delivery(user: &str, device: &str, error: Option<String>) -> Value {
    match error {
        Some(error) => json!({ "userId": user, "deviceId": device, "error": error }),
        None => json!({ "userId": user, "deviceId": device }),
    }
}

/// Someone calls; `over` once it is answered elsewhere, declined, given up or too old.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Ring {
    room: String,
    id: String,
    video: bool,
    over: bool,
}

/// How often a ring looks whether it is still wanted.
const RING_CHECK: Duration = Duration::from_millis(700);

async fn follow_ring(room: Room, me: OwnedUserId, caller: OwnedUserId, sent: f64, until: f64, mut ring: Ring, to: Function) {
    let (mut seen, mut told) = (false, false);
    while js_sys::Date::now() < until && room.state() == matrix_sdk::RoomState::Joined {
        let on_call = room.active_room_call_participants();
        seen |= on_call.contains(&caller);
        // The caller's own arrival can be a sync behind the ring.
        if on_call.contains(&me) || (!on_call.contains(&caller) && (seen || js_sys::Date::now() - sent > 10_000.0)) {
            break;
        }
        if !told {
            hand(&to, &ring);
            told = true;
        }
        sleep(RING_CHECK).await;
    }
    if told {
        ring.over = true;
        hand(&to, &ring);
    }
}

/// Which events were already looked at: opening a conversation has the server send its latest ones again, and what was
/// declined mustn't ring twice.
#[derive(Clone, Default)]
struct Seen(Arc<Mutex<HashSet<String>>>);

impl Seen {
    fn first(&self, event: &Raw<AnySyncMessageLikeEvent>) -> bool {
        event.get_field::<String>("event_id").ok().flatten().is_none_or(|id| self.0.lock().unwrap().insert(id))
    }
}

/// Gives `take` an event once it can be read. The key to one often comes just after it: messages and keys are synced
/// apart. What is older than a call takes to be missed isn't waited for.
pub(crate) fn readable(event: Raw<AnySyncMessageLikeEvent>, info: Option<EncryptionInfo>, room: Room, take: impl FnOnce(Raw<AnySyncMessageLikeEvent>, Option<EncryptionInfo>) + 'static) {
    if event.get_field::<String>("type").ok().flatten().as_deref() != Some("m.room.encrypted") {
        return take(event, info);
    }
    let sent = event.get_field::<f64>("origin_server_ts").ok().flatten().unwrap_or(0.0);
    if js_sys::Date::now() - sent > KEY_WAIT {
        return;
    }
    spawn_local(async move {
        let encrypted = event.cast_unchecked::<OriginalSyncRoomEncryptedEvent>();
        while js_sys::Date::now() - sent < KEY_WAIT {
            sleep(TOGETHER).await;
            if let Ok(found) = room.decrypt_event(&encrypted, None).await && !found.kind.is_utd() {
                let info = found.encryption_info().map(|info| (**info).clone());
                return take(found.into_raw().cast_unchecked(), info);
            }
        }
    });
}

/// Looks whether an event starts a ring here, or is this account's own no to one.
fn heard(event: Raw<AnySyncMessageLikeEvent>, room: Room, me: OwnedUserId, to: Function) {
    match event.deserialize() {
        Ok(AnySyncMessageLikeEvent::RtcNotification(event)) => {
            let Some(event) = event.as_original() else { return };
            let content = &event.content;
            let until = f64::from(content.expiration_ts(event.origin_server_ts, None).get());
            let meant = content.mentions.as_ref().is_none_or(|mentions| mentions.room || mentions.user_ids.contains(&me));
            if event.sender == me || content.notification_type != NotificationType::Ring || !meant || until <= js_sys::Date::now() {
                return;
            }
            let ring = Ring { room: room.room_id().to_string(), id: event.event_id.to_string(), video: content.call_intent == Some(CallIntent::Video), over: false };
            let sent = f64::from(event.origin_server_ts.get());
            spawn_local(follow_ring(room, me, event.sender.clone(), sent, until, ring, to));
        }
        Ok(AnySyncMessageLikeEvent::RtcDecline(event)) => {
            if let Some(event) = event.as_original().filter(|event| event.sender == me) {
                hand(&to, &Ring { room: room.room_id().to_string(), id: event.content.relates_to.event_id.to_string(), video: false, over: true });
            }
        }
        _ => {}
    }
}

#[wasm_bindgen]
impl Session {
    fn joined(&self, room: &str) -> Result<Room, JsValue> {
        self.client.get_room(&RoomId::parse(room).map_err(wrong)?).ok_or_else(|| wrong("no such conversation"))
    }

    #[wasm_bindgen(js_name = deviceId)]
    pub fn device_id(&self) -> String {
        self.client.device_id().map(ToString::to_string).unwrap_or_default()
    }

    /// Calls `changed` with a [`Ring`] when a call starts to ring here, and again when it is over.
    #[wasm_bindgen(js_name = onRings)]
    pub fn on_rings(&self, changed: Function) {
        let Some(me) = self.client.user_id().map(ToOwned::to_owned) else { return };
        let seen = Seen::default();
        self.client.add_event_handler(move |event: Raw<AnySyncMessageLikeEvent>, info: Option<EncryptionInfo>, room: Room| {
            let (me, changed, first) = (me.clone(), changed.clone(), seen.first(&event));
            async move { if first { readable(event, info, room.clone(), move |event, _| heard(event, room, me, changed)) } }
        });
    }

    /// Tells the caller, and this account's other devices, that nobody will pick up.
    #[wasm_bindgen(js_name = declineCall)]
    pub async fn decline_call(&self, room: String, ring: String) -> Result<(), JsValue> {
        let room = self.joined(&room)?;
        let content = room.make_decline_call_event(&EventId::parse(&ring).map_err(wrong)?).await.map_err(wrong)?;
        room.send(content).await.map_err(failed)?;
        Ok(())
    }

    /// Who is in a room, for the names and pictures on a call: `{"@maya:…": {"name": …, "avatar": …}}`.
    pub async fn people(&self, room: String) -> Result<String, JsValue> {
        let members = self.joined(&room)?.members(RoomMemberships::JOIN).await.map_err(failed)?;
        let people: serde_json::Map<String, Value> =
            members.iter().map(|member| (member.user_id().to_string(), json!({ "name": member.display_name(), "avatar": member.avatar_url() }))).collect();
        Ok(Value::Object(people).to_string())
    }

    // ---- The engine's `MatrixBackendHost`, in plain values ----

    #[wasm_bindgen(js_name = sendState)]
    pub async fn send_state(&self, room: String, kind: String, key: String, content: String) -> Result<String, JsValue> {
        let content = Raw::<AnyStateEventContent>::from_json_string(content).map_err(wrong)?;
        let request = send_state_event::v3::Request::new_raw(RoomId::parse(room).map_err(wrong)?, StateEventType::from(kind), key, content);
        Ok(self.client.send(request).with_request_config(promptly()).await.map_err(failed)?.event_id.to_string())
    }

    /// Has the server send this in `delay` milliseconds unless it is told otherwise: how a call ends when the tab dies.
    #[wasm_bindgen(js_name = sendStateLater)]
    pub async fn send_state_later(&self, room: String, kind: String, key: String, content: String, delay: f64) -> Result<String, JsValue> {
        let content = Raw::<AnyStateEventContent>::from_json_string(content).map_err(wrong)?;
        let delay = DelayParameters::Timeout { timeout: Duration::from_millis(delay as u64) };
        let request = delayed_state_event::msc4140::Request::new_raw(RoomId::parse(room).map_err(wrong)?, key, StateEventType::from(kind), delay, content);
        Ok(self.client.send(request).with_request_config(promptly()).await.map_err(failed)?.delay_id)
    }

    /// Starts the wait for such an event over, or calls it off.
    #[wasm_bindgen(js_name = updateLater)]
    pub async fn update_later(&self, delayed: String, cancel: bool) -> Result<(), JsValue> {
        let action = if cancel { UpdateAction::Cancel } else { UpdateAction::Restart };
        self.client.update_delayed_event(delayed, action, Some(promptly())).await.map_err(failed)?;
        Ok(())
    }

    #[wasm_bindgen(js_name = sendEvent)]
    pub async fn send_event(&self, room: String, kind: String, content: String) -> Result<String, JsValue> {
        let content: Value = serde_json::from_str(&content).map_err(wrong)?;
        let sent = self.joined(&room)?.send_raw(&kind, content).with_request_config(promptly()).await.map_err(failed)?;
        Ok(sent.response.event_id.to_string())
    }

    #[wasm_bindgen(js_name = redactEvent)]
    pub async fn redact_event(&self, room: String, id: String, reason: Option<String>) -> Result<(), JsValue> {
        self.joined(&room)?.redact(&EventId::parse(&id).map_err(wrong)?, reason.as_deref(), None).await.map_err(failed)?;
        Ok(())
    }

    /// Sends the key of one's own sound and picture, encrypted for each device by itself; answers with who got it.
    #[wasm_bindgen(js_name = sendToDevices)]
    pub async fn send_to_devices(&self, recipients: String, kind: String, content: String) -> Result<String, JsValue> {
        let recipients: Vec<Recipient> = serde_json::from_str(&recipients).map_err(wrong)?;
        let content = Raw::<AnyToDeviceEventContent>::from_json_string(content).map_err(wrong)?;
        let encryption = self.client.encryption();
        let (mut devices, mut out, mut asked) = (Vec::new(), Vec::new(), HashSet::new());
        for Recipient { user_id, device_id } in &recipients {
            let user = UserId::parse(user_id).map_err(wrong)?;
            let device = <&DeviceId>::from(device_id.as_str());
            let mut found = encryption.get_device(&user, device).await;
            // The first time someone is called, their devices aren't known here yet.
            if matches!(found, Ok(None)) && asked.insert(user.clone()) {
                let _ = encryption.request_user_identity(&user).await;
                found = encryption.get_device(&user, device).await;
            }
            match found {
                Ok(Some(device)) => devices.push(device),
                Ok(None) => out.push(delivery(user_id, device_id, Some("this device isn't known".to_owned()))),
                Err(error) => out.push(delivery(user_id, device_id, Some(error.to_string()))),
            }
        }
        if !devices.is_empty() {
            // Only to devices their owners vouch for, as on the phone.
            let missed = encryption.encrypt_and_send_raw_to_device(devices.iter().collect(), &kind, content, CollectStrategy::IdentityBasedStrategy).await.map_err(failed)?;
            for device in &devices {
                let lost = missed.iter().any(|(user, id)| user == device.user_id() && id == device.device_id());
                out.push(delivery(device.user_id().as_str(), device.device_id().as_str(), lost.then(|| "the server didn't take it".to_owned())));
            }
        }
        Ok(json!(out).to_string())
    }

    /// Calls `changed(kind, json)` with what a call follows in a room: "encryption", "state", "members", "timeline"
    /// and "redaction".
    #[wasm_bindgen(js_name = watchRoom)]
    pub fn watch_room(&self, room: String, state_types: Vec<String>, timeline_types: Vec<String>, changed: Function) -> Result<Watch, JsValue> {
        let room = self.joined(&room)?;
        let live = Rc::new(Cell::new(true));
        let (timeline_types, to) = (Arc::new(timeline_types), changed.clone());
        let seen = Seen::default();
        let handler = room.add_event_handler(move |event: Raw<AnySyncMessageLikeEvent>, info: Option<EncryptionInfo>, room: Room| {
            let first = seen.first(&event);
            let (timeline_types, to) = (timeline_types.clone(), to.clone());
            let told = move |event: Raw<AnySyncMessageLikeEvent>, info: Option<EncryptionInfo>| {
                let Some(kind) = event.get_field::<String>("type").ok().flatten() else { return };
                if kind == "m.room.redaction" {
                    let gone = event.get_field::<Value>("redacts").ok().flatten().or_else(|| event.get_field::<Value>("content").ok().flatten()?.get("redacts").cloned());
                    gone.into_iter().for_each(|id| tell(&to, "redaction", id));
                } else if timeline_types.contains(&kind) {
                    as_event(&event, encryption(info.as_ref())).into_iter().for_each(|event| tell(&to, "timeline", event));
                }
            };
            async move { if first { readable(event, info, room, told) } }
        });
        let going = live.clone();
        spawn_local(async move {
            let mut updates = room.subscribe_to_updates();
            while going.get() {
                let complete = room_as_it_is(&room, &state_types, &changed).await;
                let update = updates.recv().fuse();
                let again = async { if complete { std::future::pending().await } else { sleep(RETRY).await } }.fuse();
                pin_mut!(update, again);
                select_biased! {
                    result = update => if matches!(result, Err(RecvError::Closed)) { return },
                    _ = again => {},
                }
                sleep(TOGETHER).await;
            }
        });
        Ok(Watch { live, handlers: vec![self.client.event_handler_drop_guard(handler)] })
    }

    /// Calls `changed` with messages of these kinds that other devices send to this one, such as media keys.
    #[wasm_bindgen(js_name = watchDevice)]
    pub fn watch_device(&self, kinds: Vec<String>, changed: Function) -> Watch {
        let (kinds, client) = (Arc::new(kinds), self.client.clone());
        let handler = self.client.add_event_handler(move |event: Raw<AnyToDeviceEvent>, info: Option<EncryptionInfo>| {
            let (kinds, client, to) = (kinds.clone(), client.clone(), changed.clone());
            async move {
                let Some(kind) = event.get_field::<String>("type").ok().flatten().filter(|kind| kinds.contains(kind)) else { return };
                let sender = info.as_ref().map(|info| info.sender.to_string()).or_else(|| event.get_field("sender").ok().flatten());
                let (Some(sender), Ok(Some(content))) = (sender, event.get_field::<Value>("content")) else { return };
                let deliver = move |encryption| hand(&to, &json!({ "sender": sender, "event_type": kind, "content": content, "encryption": encryption }));
                match info {
                    // Not here: syncing would wait for the answer.
                    Some(info) if unsettled(&client, &info).await => spawn_local(async move { deliver(settled(&client, &info).await) }),
                    info => deliver(encryption(info.as_ref())),
                }
            }
        });
        Watch { live: Rc::new(Cell::new(true)), handlers: vec![self.client.event_handler_drop_guard(handler)] }
    }

    /// The events of a kind that answer another one, such as the raised hand of someone on the call.
    pub async fn relations(&self, room: String, id: String, relation: String, kind: String) -> Result<String, JsValue> {
        let options = RelationsOptions {
            limit: Some(UInt::from(HANDS)),
            include_relations: IncludeRelations::RelationsOfTypeAndEventType(RelationType::from(relation.as_str()), TimelineEventType::from(kind.as_str())),
            ..RelationsOptions::default()
        };
        let found = self.joined(&room)?.relations(EventId::parse(&id).map_err(wrong)?, options).await.map_err(failed)?;
        let events = found.chunk.iter().filter(|event| event.raw().get_field::<String>("type").ok().flatten().as_ref() == Some(&kind));
        Ok(json!(events.filter_map(|event| as_event(event.raw(), encryption(event.encryption_info().map(Arc::as_ref)))).collect::<Vec<_>>()).to_string())
    }

    /// Proves to the call server whose account this is.
    #[wasm_bindgen(js_name = openIdToken)]
    pub async fn open_id_token(&self) -> Result<String, JsValue> {
        let token = self.client.account().request_openid_token().await.map_err(failed)?;
        Ok(json!({
            "access_token": token.access_token, "token_type": token.token_type.to_string(),
            "matrix_server_name": token.matrix_server_name, "expires_in": token.expires_in.as_secs(),
        })
        .to_string())
    }

    /// The call servers the homeserver names, exactly as it names them; an empty list when it has none.
    #[wasm_bindgen(js_name = callServers)]
    pub async fn call_servers(&self) -> Result<String, JsValue> {
        for (path, field) in [("_matrix/client/v1/rtc/transports", "transports"), ("_matrix/client/unstable/org.matrix.msc4143/rtc/transports", "rtc_transports")] {
            let mut request = matrix_sdk::reqwest::Client::new().get(self.client.homeserver().join(path).map_err(wrong)?);
            if let Some(token) = self.client.access_token() {
                request = request.bearer_auth(token);
            }
            let answer = request.send().await.map_err(|error| js_sys::Error::new(&error.to_string()))?;
            if answer.status().is_success() {
                let body: Value = serde_json::from_str(&answer.text().await.unwrap_or_default()).unwrap_or_default();
                return Ok(body.get(field).cloned().unwrap_or(json!([])).to_string());
            }
        }
        // Servers without either name them in their .well-known file.
        let found = self.client.discover_rtc_transports().await.map_err(failed)?.unwrap_or_default();
        serde_json::to_string(&found).map_err(wrong)
    }
}
