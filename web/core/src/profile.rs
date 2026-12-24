//! What the settings change: how others see this account, whom it doesn't want to hear from, and read receipts.

use matrix_sdk::ruma::{UserId, api::client::receipt::create_receipt::v3::ReceiptType};
use serde::Serialize;
use wasm_bindgen::prelude::*;

use crate::{Session, fail};

#[derive(Serialize)]
struct Profile {
    name: Option<String>,
    avatar: Option<String>,
}

fn json<T: Serialize>(value: &T) -> Result<String, JsError> {
    serde_json::to_string(value).map_err(fail)
}

impl Session {
    pub(crate) fn receipt(&self) -> ReceiptType {
        if self.quiet.get() { ReceiptType::ReadPrivate } else { ReceiptType::Read }
    }
}

#[wasm_bindgen]
impl Session {
    /// `{"name": …, "avatar": "mxc://…"}`, null where there is none.
    pub async fn profile(&self) -> Result<String, JsError> {
        let account = self.client.account();
        let name = account.get_display_name().await.map_err(fail)?;
        let avatar = account.get_avatar_url().await.map_err(fail)?.map(|url| url.to_string());
        json(&Profile { name, avatar })
    }

    #[wasm_bindgen(js_name = setName)]
    pub async fn set_name(&self, name: String) -> Result<(), JsError> {
        self.client.account().set_display_name(Some(name.trim())).await.map_err(fail)
    }

    #[wasm_bindgen(js_name = setPicture)]
    pub async fn set_picture(&self, mime: String, bytes: Vec<u8>) -> Result<(), JsError> {
        self.client.account().upload_avatar(&mime.parse().map_err(fail)?, bytes).await.map(drop).map_err(fail)
    }

    #[wasm_bindgen(js_name = removePicture)]
    pub async fn remove_picture(&self) -> Result<(), JsError> {
        self.client.account().set_avatar_url(None).await.map_err(fail)
    }

    /// The Matrix IDs of everyone this account has blocked, from any device.
    pub async fn blocked(&self) -> Result<String, JsError> {
        use matrix_sdk::ruma::events::ignored_user_list::IgnoredUserListEventContent;
        let list = self.client.account().fetch_account_data_static::<IgnoredUserListEventContent>().await.map_err(fail)?;
        let list = list.map(|list| list.deserialize()).transpose().map_err(fail)?;
        json(&list.map(|list| list.ignored_users.keys().map(ToString::to_string).collect::<Vec<_>>()).unwrap_or_default())
    }

    pub async fn unblock(&self, person: String) -> Result<(), JsError> {
        self.client.account().unignore_user(&UserId::parse(person).map_err(fail)?).await.map_err(fail)
    }

    /// Whether others are told what was read here; this account's other devices always are.
    #[wasm_bindgen(js_name = showRead)]
    pub fn show_read(&self, on: bool) {
        self.quiet.set(!on);
    }
}
