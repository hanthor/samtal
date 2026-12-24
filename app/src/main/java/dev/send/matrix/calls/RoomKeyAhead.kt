package dev.send.matrix.calls

import kotlinx.coroutines.CancellationException
import timber.log.Timber

/** The placeholder's type, only ever seen encrypted and, being cancelled, by nobody. */
internal const val ROOM_KEY_AHEAD_TYPE = "dev.send.matrix.room_key_ahead"

/** Long enough to be cancelled in, within what homeservers allow. */
internal const val ROOM_KEY_AHEAD_DELAY_MS = 60 * 60_000L

/**
 * Shares the room key while a call that rings is being set up, so the ring doesn't wait for a new one. The SDK has no
 * call for just that, but it shares the key to encrypt a delayed event: one is scheduled, then cancelled. Nothing for a
 * call that rings nobody (one [answering], or joining an [ongoing] one) or in a room without encryption.
 */
internal suspend fun shareRoomKeyAhead(
    answering: Boolean,
    ongoing: Boolean,
    encrypted: suspend () -> Boolean?,
    send: suspend () -> String,
    cancel: suspend (delayId: String) -> Unit,
) {
    if (answering || ongoing) return
    try {
        if (encrypted() == true) cancel(send())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // The ring shares the key itself then.
        Timber.i(error, "The room key was not shared ahead of the ring")
    }
}
