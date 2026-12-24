package dev.send.matrix.calls

import kotlinx.coroutines.CancellationException
import timber.log.Timber

/** The placeholder's type, only ever seen encrypted and, being cancelled, by nobody. */
internal const val ROOM_KEY_AHEAD_TYPE = "dev.send.matrix.room_key_ahead"

/** Long enough to be cancelled in, within what homeservers allow. */
internal const val ROOM_KEY_AHEAD_DELAY_MS = 60 * 60_000L

/**
 * Whether starting a call rings anyone: never when [answering] one. A [direct] conversation is rung even with a session
 * [ongoing] in it (the other side's, or one a crashed client left); a group with one going on is only joined.
 */
internal fun callRings(answering: Boolean, direct: Boolean, ongoing: Boolean): Boolean = !answering && (direct || !ongoing)

/**
 * Shares the room key while a call that [rings] is being set up, so the ring doesn't wait for a new one. The SDK has no
 * call for just that, but it shares the key to encrypt a delayed event: one is scheduled, then cancelled. Nothing for a
 * call that rings nobody or in a room without encryption.
 */
internal suspend fun shareRoomKeyAhead(
    rings: Boolean,
    encrypted: suspend () -> Boolean?,
    send: suspend () -> String,
    cancel: suspend (delayId: String) -> Unit,
) {
    if (!rings) return
    try {
        if (encrypted() == true) cancel(send())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // The ring shares the key itself then.
        Timber.i(error, "The room key was not shared ahead of the ring")
    }
}
