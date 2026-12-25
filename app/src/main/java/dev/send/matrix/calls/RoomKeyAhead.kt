package dev.send.matrix.calls

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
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

/** What a homeserver answers to a request it has no route for. */
private const val UNKNOWN_REQUEST = "M_UNRECOGNIZED"

/**
 * Shares the room key while a call that [rings] is being set up, so the ring doesn't wait for a new one. The SDK has no
 * call for just that, but it shares the key to encrypt a delayed event: one is scheduled, then cancelled. It encrypts
 * before it asks the homeserver, so the key is [shared] too when the homeserver doesn't know that request
 * (`M_UNRECOGNIZED`, as with only the older request for delayed events), and then nothing is left to cancel. Any other
 * error may come from sharing the key itself, so it doesn't count. Once asked for, the event is cancelled even if the
 * call is closed meanwhile, without recording the step. Nothing for a call that rings nobody or in a room without
 * encryption.
 */
internal suspend fun shareRoomKeyAhead(
    rings: Boolean,
    encrypted: suspend () -> Boolean?,
    send: suspend () -> String,
    cancel: suspend (delayId: String) -> Unit,
    errcode: (Exception) -> String?,
    shared: () -> Unit,
) {
    if (!rings) return
    try {
        if (encrypted() != true) return
        val call = currentCoroutineContext()
        // The homeserver may hold the event before its answer is here: closing the call must not leave it there.
        withContext(NonCancellable) {
            val delayId = try {
                send()
            } catch (error: Exception) {
                if (errcode(error) == UNKNOWN_REQUEST && call.isActive) shared()
                throw error
            }
            if (call.isActive) shared()
            cancel(delayId)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // The ring shares the key itself, if this didn't get that far.
        Timber.i(error, "Sharing the room key ahead of the ring ended with an error")
    }
}
