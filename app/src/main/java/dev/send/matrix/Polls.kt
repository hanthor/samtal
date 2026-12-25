package dev.send.matrix

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.PollKind
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.Timeline

internal fun MsgLikeKind.Poll.toPoll(): Poll = Poll(
    question = question,
    options = answers.map { PollOption(it.id, it.text) },
    votes = votes,
    maxSelections = maxSelections.coerceIn(1uL, Int.MAX_VALUE.toULong()).toInt(),
    disclosed = kind == PollKind.DISCLOSED,
    ended = endTime != null,
)

internal suspend fun Timeline.startPoll(room: Room, draft: PollDraft) = withContext(Dispatchers.IO) {
    createPoll(
        draft.question,
        draft.answers,
        (if (draft.several) draft.answers.size else 1).toUByte(),
        if (draft.disclosed) PollKind.DISCLOSED else PollKind.UNDISCLOSED,
    )
}

/** Replaces this account's vote; an empty list takes it back. */
internal suspend fun Timeline.vote(room: Room, pollId: String, optionIds: List<String>) = withContext(Dispatchers.IO) {
    sendPollResponse(pollId, optionIds)
}

/**
 * Sent past the timeline, so that the poll ends at the homeserver's time. `endPoll` ends it at this phone's at once and
 * keeps that; where the phone's clock is behind, the latest votes would then count as too late, on this phone alone.
 */
internal suspend fun Room.finishPoll(pollId: String) = withContext(Dispatchers.IO) {
    sendRaw(POLL_END_EVENT_TYPE, pollEndContent(pollId, str(R.string.the_poll_has_ended)).toString())
    Unit
}

private const val POLL_END_EVENT_TYPE = "org.matrix.msc3381.poll.end"

/** [text] is for apps that don't know polls. */
internal fun pollEndContent(pollId: String, text: String): JSONObject = JSONObject()
    .put("org.matrix.msc1767.text", text)
    .put(POLL_END_EVENT_TYPE, JSONObject())
    .put("m.relates_to", JSONObject().put("rel_type", "m.reference").put("event_id", pollId))
