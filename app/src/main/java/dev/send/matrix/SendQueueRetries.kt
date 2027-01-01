package dev.send.matrix

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Errors further apart than this start the send retries over; longer than the longest [sendRetryDelay]. */
private const val SEND_RETRY_RESET_MS = 10 * 60_000L

/** Wait before retry number [attempt] (from 0) of the send queues: 5 s, doubling up to 5 minutes. */
internal fun sendRetryDelay(attempt: Int): Long = (5_000L shl attempt.coerceIn(0, 6)).coerceAtMost(5 * 60_000L)

/**
 * Shortest gap between two retries brought forward by a network coming back. A network that flaps — a tunnel
 * dropping and returning every couple of seconds — must not turn the backoff into a retry every flap; the timer
 * still fires in between.
 */
private const val NETWORK_RETRY_GAP_MS = 10_000L

/**
 * Keeps unsent messages going. The SDK switches the send queues off after an error such as a lost connection and
 * leaves switching them back on to the app; without that, everything written stays unsent. An error schedules one
 * retry after [sendRetryDelay], which grows while errors keep coming; a network coming back brings that pending
 * retry forward to now instead of leaving queued messages waiting out a timer of up to five minutes for a
 * connection that is already there. The waits are not started over by a network returning: if the retry it brought
 * forward fails too, the next wait is the next step of the backoff, so a flapping network cannot keep the queues
 * retrying every few seconds.
 */
internal class SendQueueRetries(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val wait: suspend (Long) -> Unit = { delay(it) },
    private val failed: (Exception) -> Unit = { Log.w("SendQueueRetries", "The send queues could not be switched back on", it) },
    private val enable: suspend () -> Unit,
) {
    private var pending: Job? = null
    private var attempts = 0
    private var lastErrorAt: Long? = null
    private var lastNetworkRetryAt: Long? = null
    private var ended = false

    /** Whether [pending] is still waiting; once it isn't, its retry is under way and is left alone. */
    private var waiting = false

    /**
     * A room's send queue reported an error. One pending retry covers every room: the SDK switches all the queues
     * off on an error, and [enable] switches them all back on, so an error while a retry already waits adds nothing.
     */
    @Synchronized
    fun onError() {
        if (ended || waiting) return
        val errorAt = now()
        // A quiet spell since the last error means that sending worked in between.
        if (lastErrorAt?.let { errorAt - it > SEND_RETRY_RESET_MS } == true) attempts = 0
        lastErrorAt = errorAt
        launchRetry(sendRetryDelay(attempts++))
    }

    /** The phone has a network again: a retry that waits for its timer gets its turn now, unless one just did. */
    @Synchronized
    fun onNetwork() {
        if (ended || !waiting) return
        val at = now()
        if (lastNetworkRetryAt?.let { at - it < NETWORK_RETRY_GAP_MS } == true) return
        lastNetworkRetryAt = at
        launchRetry(0)
    }

    private fun launchRetry(pause: Long) {
        if (waiting) pending?.cancel()
        waiting = true
        pending = scope.launch {
            if (pause > 0) wait(pause)
            val job = coroutineContext[Job]
            synchronized(this@SendQueueRetries) {
                // Replaced or ended a moment ago.
                if (job?.isActive == false) return@launch
                waiting = false
            }
            try {
                enable()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Tried again when the app next comes to the foreground.
                failed(error)
            }
        }
    }

    /** No retry begins after this. */
    @Synchronized
    fun cancel(): Job? {
        ended = true
        return pending?.also { it.cancel() }
    }
}
