//! The sync from before sliding sync, for Beeper: its sliding sync leaves out every bridged conversation, whether
//! asked for in a list or by name. It runs in place of the other, never beside it.

use std::{cell::Cell, rc::Rc, time::Duration};

use matrix_sdk::{
    Client, LoopCtrl,
    config::SyncSettings,
    ruma::api::client::{filter::FilterDefinition, sync::sync_events::v3::Filter},
    sleep::sleep,
};
use wasm_bindgen_futures::spawn_local;

const LONG_POLL: Duration = Duration::from_secs(30);
const AFTER_ERROR: Duration = Duration::from_secs(5);

pub(crate) fn needed(client: &Client) -> bool {
    // Set while building to try this against a server that has both.
    option_env!("SAMTAL_CLASSIC_SYNC").is_some() || client.homeserver().host_str().is_some_and(|host| host == "beeper.com" || host.ends_with(".beeper.com"))
}

/// Runs until it is stopped or dropped.
pub(crate) struct ClassicSync(Rc<Cell<bool>>);

impl ClassicSync {
    pub(crate) fn start(client: &Client) -> Self {
        let running = Rc::new(Cell::new(true));
        let (client, on) = (client.clone(), running.clone());
        spawn_local(async move {
            while on.get() {
                let settings = SyncSettings::default().timeout(LONG_POLL).ignore_timeout_on_first_sync(true).filter(Filter::FilterDefinition(FilterDefinition::with_lazy_loading()));
                let wanted = || if on.get() { LoopCtrl::Continue } else { LoopCtrl::Break };
                // Ends with an error when the connection is lost, say; it goes on from where it was.
                if let Err(error) = client.sync_with_callback(settings, |_| async { wanted() }).await {
                    crate::rooms::log(&format!("sync: {error}"));
                    if on.get() { sleep(AFTER_ERROR).await; }
                }
            }
        });
        Self(running)
    }

    pub(crate) fn stop(&self) {
        self.0.set(false);
    }
}

impl Drop for ClassicSync {
    fn drop(&mut self) {
        self.stop();
    }
}
