package dev.send.matrix

import dev.send.matrix.calls.callTimer

/** MSC4196 `m.call.intent` for video, as the SDK reports it. */
internal const val CALL_INTENT_VIDEO = "video"

/**
 * A MatrixRTC call notification (`m.rtc.notification`, the ring or "call started" event) as a timeline row,
 * with what happened to that call worked out from the room's call memberships.
 */
data class CallEvent(
    val video: Boolean,
    /** This account placed the call (sent the notification). */
    val outgoing: Boolean,
    /** The call is still running in the room. */
    val ongoing: Boolean = false,
    /** This account is in the running call (on any device). */
    val joined: Boolean = false,
    /** Somebody declined the ring (`m.rtc.decline`). */
    val declined: Boolean = false,
    /** Outgoing: somebody else joined. Incoming: this account joined. */
    val answered: Boolean = false,
    /** From the answer until the last member left, when the room's history shows both. */
    val durationMillis: Long? = null,
    /** A call on a bridged network, in the bridge's words; all that is known of it. */
    val note: String? = null,
) {
    val missed: Boolean get() = !outgoing && !ongoing && !declined && !answered && note == null

    val label: String
        get() {
            val kind = if (video) str(R.string.video_call) else str(R.string.voice_call)
            return when {
                note != null -> note
                ongoing -> if (video) str(R.string.video_call_in_progress) else str(R.string.voice_call_in_progress)
                declined -> str(R.string.call_declined)
                answered && durationMillis != null -> "$kind · ${callTimer(durationMillis)}"
                answered -> kind
                outgoing -> "$kind · ${str(R.string.no_answer)}"
                else -> if (video) str(R.string.missed_video_call) else str(R.string.missed_voice_call)
            }
        }
}

/** One `org.matrix.msc3401.call.member` state change from the timeline: a device joining (content) or leaving (`{}`). */
internal data class CallMemberChange(
    val timestampMillis: Long,
    val stateKey: String,
    val userId: String,
    val joined: Boolean,
)

/**
 * Whether the call a notification at [ringMillis] from [callerId] was answered, and for how long it ran: the
 * memberships before the ring give the state it started from, and the changes until [nextRingMillis] (the
 * room's next call) are replayed in order. Answered means somebody other than the caller joined for an
 * outgoing call, and [ownUserId] joined for an incoming one; the call ends when its last device leaves.
 */
internal fun callOutcome(
    ringMillis: Long,
    nextRingMillis: Long?,
    callerId: String,
    ownUserId: String?,
    changes: List<CallMemberChange>,
): Pair<Boolean, Long?> {
    val outgoing = callerId == ownUserId
    val active = LinkedHashMap<String, String>()
    fun apply(change: CallMemberChange) {
        if (change.joined) active[change.stateKey] = change.userId else active.remove(change.stateKey)
    }
    fun answering() = active.values.any { if (outgoing) it != callerId else it == ownUserId }
    changes.filter { it.timestampMillis < ringMillis }.forEach(::apply)
    var answeredAt = if (answering()) ringMillis else null
    for (change in changes) {
        if (change.timestampMillis < ringMillis) continue
        if (nextRingMillis != null && change.timestampMillis >= nextRingMillis) break
        apply(change)
        if (answeredAt == null && answering()) answeredAt = change.timestampMillis
        if (answeredAt != null && active.isEmpty()) return true to change.timestampMillis - answeredAt
    }
    return (answeredAt != null) to null
}
