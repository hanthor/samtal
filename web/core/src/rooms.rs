//! Starting, answering and tidying conversations, passing messages on, voice messages, and what to notify of.

use std::time::Duration;

use js_sys::Function;
use matrix_sdk::{
    Room as SdkRoom, RoomState,
    attachment::{AttachmentInfo, BaseAudioInfo},
    deserialized_responses::RawAnySyncOrStrippedTimelineEvent,
    notification_settings::{IsEncrypted, IsOneToOne, RoomNotificationMode},
    ruma::{
        OwnedUserId, RoomId, UInt, UserId,
        api::client::{receipt::create_receipt::v3::ReceiptType, room::create_room::v3::{Request as CreateRoom, RoomPreset}},
        events::{
            AnySyncMessageLikeEvent, InitialStateEvent,
            room::{encryption::RoomEncryptionEventContent, message::{MessageType, RoomMessageEventContent}},
        },
        serde::Raw,
    },
};
use matrix_sdk_ui::timeline::{AttachmentConfig, AttachmentSource, MsgLikeKind, RoomExt, TimelineItemContent};
use serde::Serialize;
use wasm_bindgen::prelude::*;

use crate::{Session, calls::readable, fail, hand, item_id};

#[wasm_bindgen]
extern "C" {
    #[wasm_bindgen(js_namespace = console, js_name = info)]
    pub(crate) fn log(text: &str);
}

#[derive(Serialize)]
struct Found {
    id: String,
    name: Option<String>,
    avatar: Option<String>,
}

/// A message to tell of while the page isn't looked at.
#[derive(Serialize)]
struct News {
    room: String,
    id: String,
    sender: String,
    name: Option<String>,
    /// The message's kind as in the timeline, and its words where it has some.
    kind: &'static str,
    text: String,
}

/// Until the next one: what is older was read elsewhere or is history.
const NEWS: f64 = 60_000.0;

#[wasm_bindgen]
impl Session {
    fn room(&self, id: &str) -> Result<SdkRoom, JsError> {
        self.client.get_room(&RoomId::parse(id).map_err(fail)?).ok_or_else(|| JsError::new("no such conversation"))
    }

    /// People the server knows by a name or a part of their address.
    #[wasm_bindgen(js_name = findPeople)]
    pub async fn find_people(&self, words: String) -> Result<String, JsError> {
        let found = self.client.search_users(&words, 20).await.map_err(fail)?.results;
        let found: Vec<_> = found.into_iter().map(|user| Found { id: user.user_id.to_string(), name: user.display_name, avatar: user.avatar_url.map(|url| url.to_string()) }).collect();
        serde_json::to_string(&found).map_err(fail)
    }

    /// The conversation with one person, a new one only if there is none; with several people, or a name, a new group.
    #[wasm_bindgen(js_name = startChat)]
    pub async fn start_chat(&self, people: Vec<String>, name: Option<String>) -> Result<String, JsError> {
        let people = people.iter().map(UserId::parse).collect::<Result<Vec<OwnedUserId>, _>>().map_err(fail)?;
        if let ([person], None) = (people.as_slice(), &name) {
            if let Some(room) = self.client.get_dm_room(person) {
                return Ok(room.room_id().to_string());
            }
            return Ok(self.client.create_dm(person).await.map_err(fail)?.room_id().to_string());
        }
        let mut request = CreateRoom::new();
        request.name = name.filter(|name| !name.trim().is_empty());
        request.invite = people;
        request.preset = Some(RoomPreset::PrivateChat);
        request.initial_state = vec![InitialStateEvent::with_empty_state_key(RoomEncryptionEventContent::with_recommended_defaults()).to_raw_any()];
        // As the phone app makes groups: everyone can call and share where they are. The server takes this list instead of
        // its own, so the usual ones are in it too.
        request.power_level_content_override = Some(Raw::from_json(serde_json::value::to_raw_value(&serde_json::json!({ "events": {
            "m.room.name": 50, "m.room.power_levels": 100, "m.room.history_visibility": 100, "m.room.canonical_alias": 50, "m.room.avatar": 50,
            "m.room.tombstone": 100, "m.room.server_acl": 100, "m.room.encryption": 100,
            "org.matrix.msc3401.call.member": 0, "m.call.member": 0, "org.matrix.msc3672.beacon_info": 0, "m.beacon_info": 0,
        } })).map_err(fail)?));
        Ok(self.client.create_room(request).await.map_err(fail)?.room_id().to_string())
    }

    pub async fn accept(&self, room: String) -> Result<(), JsError> {
        self.room(&room)?.join().await.map_err(fail)
    }

    /// Declines an invitation, or leaves a conversation for good.
    pub async fn leave(&self, room: String) -> Result<(), JsError> {
        let room = self.room(&room)?;
        if room.state() != RoomState::Left {
            room.leave().await.map_err(fail)?;
        }
        // Gone from the list either way.
        let _ = room.forget().await;
        Ok(())
    }

    pub async fn pin(&self, room: String, on: bool) -> Result<(), JsError> {
        self.room(&room)?.set_is_favourite(on, None).await.map_err(fail)
    }

    pub async fn archive(&self, room: String, on: bool) -> Result<(), JsError> {
        self.room(&room)?.set_is_low_priority(on, None).await.map_err(fail)
    }

    /// Hears nothing more of a person who invites, and turns the invitation down; `report` also tells the server.
    pub async fn block(&self, room: String, person: String, report: bool) -> Result<(), JsError> {
        if report && let Err(failure) = self.room(&room)?.report_room("Spam".to_owned()).await {
            log(&format!("The report wasn't accepted: {failure}"));
        }
        self.client.account().ignore_user(&UserId::parse(person).map_err(fail)?).await.map_err(fail)?;
        self.leave(room).await
    }

    #[wasm_bindgen(js_name = markUnread)]
    pub async fn mark_unread(&self, room: String, on: bool) -> Result<(), JsError> {
        let room = self.room(&room)?;
        room.set_unread_flag(on).await.map_err(fail)?;
        if !on {
            room.timeline().await.map_err(fail)?.mark_as_read(ReceiptType::Read).await.map_err(fail)?;
        }
        Ok(())
    }

    pub async fn mute(&self, room: String, on: bool) -> Result<(), JsError> {
        let room = self.room(&room)?;
        let settings = self.client.notification_settings().await;
        if on {
            settings.set_room_notification_mode(room.room_id(), RoomNotificationMode::Mute).await.map_err(fail)
        } else {
            let two = room.active_members_count() <= 2;
            settings.unmute_room(room.room_id(), IsEncrypted::from(room.encryption_state().is_encrypted()), IsOneToOne::from(two)).await.map_err(fail)
        }
    }

    /// Sends a message of one conversation to another, as new: without what it answered or whom it named.
    pub async fn forward(&self, room: String, id: String, to: String) -> Result<(), JsError> {
        let wanted = item_id(&id)?;
        let items = self.timeline(&room).await?.items().await;
        let found = items.iter().filter_map(|item| item.as_event()).find(|event| event.identifier() == wanted);
        let to = self.room(&to)?;
        let cannot = || JsError::new("this message can't be forwarded");
        let TimelineItemContent::MsgLike(like) = found.ok_or_else(cannot)?.content() else { return Err(cannot()) };
        match &like.kind {
            MsgLikeKind::Message(message) => {
                to.send_queue().send(RoomMessageEventContent::new(message.msgtype().clone()).into()).await.map_err(fail)?;
            }
            MsgLikeKind::Sticker(sticker) => {
                to.send_queue().send(sticker.content().clone().into()).await.map_err(fail)?;
            }
            _ => return Err(cannot()),
        }
        Ok(())
    }

    /// Queues a voice message; `levels` are how loud it was, from 0 to 1.
    #[wasm_bindgen(js_name = sendVoice)]
    pub async fn send_voice(&self, room: String, name: String, mime: String, bytes: Vec<u8>, millis: f64, levels: Vec<f32>, reply_to: Option<String>) -> Result<(), JsError> {
        let info = BaseAudioInfo { duration: Some(Duration::from_millis(millis as u64)), size: u32::try_from(bytes.len()).ok().map(UInt::from), waveform: Some(levels) };
        let config = AttachmentConfig {
            info: Some(AttachmentInfo::Voice(info)),
            in_reply_to: reply_to.map(matrix_sdk::ruma::EventId::parse).transpose().map_err(fail)?,
            ..Default::default()
        };
        self.timeline(&room).await?.send_attachment(AttachmentSource::Data { bytes, filename: name }, mime.parse().map_err(fail)?, config).use_send_queue().await.map_err(fail)
    }

    /// Hands over what this account's rules want to be told of, as [`News`], when it comes.
    #[wasm_bindgen(js_name = onNews)]
    pub async fn on_news(&self, changed: Function) {
        let me = self.client.user_id().map(ToOwned::to_owned);
        self.client
            .register_notification_handler(move |notification, room, _| {
                let (me, changed) = (me.clone(), changed.clone());
                async move {
                    if !notification.actions.iter().any(|action| action.should_notify()) {
                        return;
                    }
                    let RawAnySyncOrStrippedTimelineEvent::Sync(event) = notification.event else { return };
                    readable(event.cast_unchecked::<AnySyncMessageLikeEvent>(), None, room.clone(), move |event, _| {
                        wasm_bindgen_futures::spawn_local(async move {
                            let Ok(AnySyncMessageLikeEvent::RoomMessage(message)) = event.deserialize() else { return };
                            let Some(message) = message.as_original() else { return };
                            let at = f64::from(message.origin_server_ts.get());
                            let edit = matches!(message.content.relates_to, Some(matrix_sdk::ruma::events::room::message::Relation::Replacement(_)));
                            if Some(&message.sender) == me.as_ref() || edit || js_sys::Date::now() - at > NEWS {
                                return;
                            }
                            let name = room.get_member_no_sync(&message.sender).await.ok().flatten().and_then(|member| member.display_name().map(ToOwned::to_owned));
                            let (kind, text) = match &message.content.msgtype {
                                MessageType::Image(image) => ("image", image.caption()),
                                MessageType::Video(video) => ("video", video.caption()),
                                MessageType::Audio(audio) => (if audio.voice.is_some() { "voice" } else { "audio" }, audio.caption()),
                                MessageType::File(file) => ("file", Some(file.filename())),
                                MessageType::Location(_) => ("location", None),
                                MessageType::Emote(emote) => ("emote", Some(emote.body.as_str())),
                                other => ("text", Some(other.body())),
                            };
                            let text = text.unwrap_or_default().to_owned();
                            hand(&changed, &News { room: room.room_id().to_string(), id: message.event_id.to_string(), sender: message.sender.to_string(), name, kind, text });
                        });
                    });
                }
            })
            .await;
    }
}
