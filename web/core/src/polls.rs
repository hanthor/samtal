//! Polls (`org.matrix.msc3381.poll`): what one looks like to the page, and asking, answering and ending them.

use std::collections::BTreeMap;

use matrix_sdk::ruma::{
    EventId, TransactionId, UInt,
    events::{
        AnyMessageLikeEventContent,
        poll::{
            start::PollKind,
            unstable_response::UnstablePollResponseEventContent,
            unstable_start::{NewUnstablePollStartEventContent, UnstablePollAnswer, UnstablePollAnswers, UnstablePollStartContentBlock},
        },
    },
};
use matrix_sdk_ui::timeline::PollState;
use serde::Serialize;
use serde_json::json;
use wasm_bindgen::prelude::*;

use crate::{Session, fail};

#[derive(Serialize)]
struct Answer {
    id: String,
    text: String,
}

/// A poll; its question is the message's text.
#[derive(Serialize)]
pub(crate) struct Poll {
    answers: Vec<Answer>,
    /// Who chose each answer, by its ID.
    votes: BTreeMap<String, Vec<String>>,
    /// How many one may choose.
    most: u32,
    /// The votes are for everyone to see as they come in.
    open: bool,
    ended: bool,
}

impl From<&PollState> for Poll {
    fn from(state: &PollState) -> Self {
        let results = state.results();
        Poll {
            answers: results.answers.into_iter().map(|answer| Answer { id: answer.id, text: answer.text }).collect(),
            votes: results.votes.into_iter().map(|(answer, voters)| (answer, voters.iter().map(ToString::to_string).collect())).collect(),
            // A page counts no further than this.
            most: results.max_selections.clamp(1, i32::MAX as u64) as u32,
            open: results.kind == PollKind::Disclosed,
            ended: results.end_time.is_some(),
        }
    }
}

#[wasm_bindgen]
impl Session {
    /// Asks a question; `open` when everyone may see the votes before it ends.
    #[wasm_bindgen(js_name = startPoll)]
    pub async fn start_poll(&self, room: String, question: String, answers: Vec<String>, several: bool, open: bool) -> Result<(), JsError> {
        // For apps that don't know polls.
        let plain = answers.iter().enumerate().fold(question.clone(), |text, (at, answer)| format!("{text}\n{}. {answer}", at + 1));
        let most = if several { answers.len() as u32 } else { 1 };
        let answers = answers.into_iter().map(|answer| UnstablePollAnswer::new(TransactionId::new().to_string(), answer)).collect::<Vec<_>>();
        let mut poll = UnstablePollStartContentBlock::new(question, UnstablePollAnswers::try_from(answers).map_err(fail)?);
        poll.kind = if open { PollKind::Disclosed } else { PollKind::Undisclosed };
        poll.max_selections = UInt::from(most);
        let content = NewUnstablePollStartEventContent::plain_text(plain, poll);
        self.timeline(&room).await?.send(AnyMessageLikeEventContent::UnstablePollStart(content.into())).await.map_err(fail)?;
        Ok(())
    }

    /// Replaces this account's vote; no answers take it back.
    pub async fn vote(&self, room: String, poll: String, answers: Vec<String>) -> Result<(), JsError> {
        let content = UnstablePollResponseEventContent::new(answers, EventId::parse(poll).map_err(fail)?);
        self.timeline(&room).await?.send(AnyMessageLikeEventContent::UnstablePollResponse(content)).await.map_err(fail)?;
        Ok(())
    }

    /// Ends a poll. Past the timeline, which would end it at this computer's time and keep that: votes from just
    /// before would then count as too late here where its clock is behind the server's. `text` is for apps that don't know polls.
    #[wasm_bindgen(js_name = endPoll)]
    pub async fn end_poll(&self, room: String, poll: String, text: String) -> Result<(), JsError> {
        let content = json!({
            "org.matrix.msc1767.text": text,
            "org.matrix.msc3381.poll.end": {},
            "m.relates_to": { "rel_type": "m.reference", "event_id": EventId::parse(poll).map_err(fail)? },
        });
        self.room(&room)?.send_raw("org.matrix.msc3381.poll.end", content).await.map_err(fail)?;
        Ok(())
    }
}
