package dev.send.matrix

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.matrix.rustcomponents.sdk.SyncServiceState

/** Errors further apart than this start the waits over; longer than the longest [syncRestartDelay]. */
private const val SYNC_RESTART_RESET_MS = 10 * 60_000L

/** Wait before restart number [attempt] (from 0) of a sync that failed: 1 s, doubling up to 5 minutes. */
internal fun syncRestartDelay(attempt: Int): Long = (1_000L shl attempt.coerceIn(0, 9)).coerceAtMost(5 * 60_000L)

/**
 * Shortest gap between two restarts brought forward by a network coming back, as for the send queues
 * ([SendQueueRetries]). A network that flaps — a tunnel dropping and returning every couple of seconds — must
 * not turn the backoff into a restart every flap; the timer still fires in between.
 */
private const val NETWORK_RESTART_GAP_MS = 10_000L

/**
 * Starts the SDK's sync again after it ended by itself. The SDK stops its sync service for good on any error, not only
 * a lost connection: declining an invitation while a response about that room is being processed is enough
 * (`EventCache(RoomNotFound)`). Without this, nothing arrives until the app next comes to the foreground.
 *
 * (The SDK's own `withOfflineMode` has no wait between attempts while the server answers, so a session revoked
 * elsewhere would sync in a tight loop.)
 */
internal class SyncRestarts(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val wait: suspend (Long) -> Unit = { delay(it) },
    private val failed: (Exception) -> Unit = { Log.w("SyncRestarts", "Sync could not be started again", it) },
    private val restart: suspend () -> Unit,
) {
    private var pending: Job? = null
    private var attempts = 0
    private var lastFailureAt: Long? = null
    private var lastNetworkRestartAt: Long? = null
    private var ended = false

    /** Whether [pending] is still waiting; once it isn't, its restart is under way and is left alone. */
    private var waiting = false

    /** Called with every state the sync service reports. IDLE is a sync the app stopped itself. */
    @Synchronized
    fun onState(state: SyncServiceState) {
        if (ended || (state != SyncServiceState.ERROR && state != SyncServiceState.TERMINATED)) return
        val failedAt = now()
        if (lastFailureAt?.let { failedAt - it > SYNC_RESTART_RESET_MS } == true) attempts = 0
        lastFailureAt = failedAt
        val pause = syncRestartDelay(attempts++)
        launchRestart(pause)
    }

    /**
     * The phone has a network again: a sync that waits for its next attempt gets it now, unless one just did.
     * The waits are not started over: if the restart it brought forward fails too, the next wait is the next
     * step of the backoff, so a flapping network cannot keep sync restarting every few seconds. (It used to
     * start them over, and every flap brought a restart forward, so a tunnel dropping and returning every
     * couple of seconds restarted sync at that rate for as long as it flapped.)
     */
    @Synchronized
    fun onNetwork() {
        if (ended || !waiting) return
        val at = now()
        if (lastNetworkRestartAt?.let { at - it < NETWORK_RESTART_GAP_MS } == true) return
        lastNetworkRestartAt = at
        launchRestart(0)
    }

    private fun launchRestart(pause: Long) {
        if (waiting) pending?.cancel()
        waiting = true
        pending = scope.launch {
            if (pause > 0) wait(pause)
            val job = coroutineContext[Job]
            synchronized(this@SyncRestarts) {
                // Replaced or ended a moment ago.
                if (job?.isActive == false) return@launch
                waiting = false
            }
            try {
                restart()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Tried again when the app next comes to the foreground.
                failed(error)
            }
        }
    }

    /** No restart begins after this. */
    @Synchronized
    fun cancel(): Job? {
        ended = true
        return pending?.also { it.cancel() }
    }

    /** [cancel], and waits for a restart that is already under way, so that stopping the sync afterwards is final. */
    suspend fun end() {
        cancel()?.cancelAndJoin()
    }
}
