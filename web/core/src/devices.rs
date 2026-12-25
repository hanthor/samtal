//! Where else this account is signed in, and signing out there.

use matrix_sdk::ruma::{OwnedDeviceId, api::client::uiaa::{AuthData, AuthType, FallbackAcknowledgement, MatrixUserIdentifier, Password, UserIdentifier}};
use serde_json::json;
use wasm_bindgen::prelude::*;

use crate::{Session, fail};

#[wasm_bindgen]
impl Session {
    /// `[{"id": …, "name": …, "seen": …, "ip": …, "current": …}]`; servers don't always tell when and from where.
    pub async fn devices(&self) -> Result<String, JsError> {
        let current = self.client.device_id();
        let devices = self.client.devices().await.map_err(fail)?.devices;
        let devices: Vec<_> = devices
            .iter()
            .map(|device| {
                json!({
                    "id": device.device_id,
                    "name": device.display_name.as_deref().filter(|name| !name.trim().is_empty()),
                    "seen": device.last_seen_ts.map(|at| u64::from(at.get()) as f64),
                    "ip": device.last_seen_ip.as_deref().filter(|ip| !ip.is_empty()),
                    "current": current == Some(&*device.device_id),
                })
            })
            .collect();
        Ok(json!(devices).to_string())
    }

    /// Signs another device out. The server asks to confirm it: with the password and the `session` it hands out, or on
    /// a page of its own, after which `session` alone is enough. `{"step": "done" | "password" | "page", …}`.
    #[wasm_bindgen(js_name = signOutDevice)]
    pub async fn sign_out_device(&self, id: String, password: Option<String>, session: Option<String>) -> Result<String, JsError> {
        let me = self.client.user_id().ok_or_else(|| JsError::new("not signed in"))?;
        let tried = password.is_some();
        let proof = match (password, session) {
            (Some(password), session) => {
                let mut proof = Password::new(UserIdentifier::Matrix(MatrixUserIdentifier::new(me.to_string())), password);
                proof.session = session;
                Some(AuthData::Password(proof))
            }
            (None, Some(session)) => Some(AuthData::FallbackAcknowledgement(FallbackAcknowledgement::new(session))),
            (None, None) => None,
        };
        let Err(refused) = self.client.delete_devices(&[OwnedDeviceId::from(id)], proof).await else {
            return Ok(json!({ "step": "done" }).to_string());
        };
        let Some((asked, session)) = refused.as_uiaa_response().and_then(|asked| Some((asked, asked.session.as_ref()?))) else { return Err(fail(refused)) };
        if asked.flows.iter().any(|flow| flow.stages == [AuthType::Password]) {
            return Ok(json!({ "step": "password", "session": session, "wrong": tried && asked.auth_error.is_some() }).to_string());
        }
        let Some(stage) = asked.flows.iter().find_map(|flow| flow.stages.first()) else { return Err(fail(refused)) };
        let mut page = self.client.homeserver();
        page.path_segments_mut().map_err(|()| JsError::new("the server has no pages"))?.pop_if_empty().extend(["_matrix", "client", "v3", "auth", stage.as_str(), "fallback", "web"]);
        page.query_pairs_mut().append_pair("session", session);
        Ok(json!({ "step": "page", "session": session, "page": page.as_str() }).to_string())
    }
}
