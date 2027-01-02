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

/**
 * A sync that ran healthily this long has earned the waits starting over, however the failures before it
 * were spaced: two long polls' worth, so one answer and an immediate error (a flap) does not reset them,
 * but an evening of working sync followed by one failure waits 1 s again, not whatever the morning's
 * failures had grown the wait to (up to 5 minutes).
 */
internal const val SYNC_HEALTHY_RUN_MS = 60_000L

/** Wait before restart number [attempt] (from 0) of a sync that failed: 1 s, doubling up to 5 minutes. */
internal fun syncRestartDelay(attempt: Int): Long = (1_000L shl attempt.coerceIn(0, 9)).coerceAtMost(5 * 60_000L)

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
    private var ended = false

    /** When the sync now running was first seen healthy; null while it isn't. See [SYNC_HEALTHY_RUN_MS]. */
    private var healthySince: Long? = null

    /** Whether [pending] is still waiting; once it isn't, its restart is under way and is left alone. */
    private var waiting = false

    /** Called with every state the sync service reports. IDLE is a sync the app stopped itself. */
    @Synchronized
    fun onState(state: SyncServiceState) {
        if (ended) return
        if (state == SyncServiceState.RUNNING) return noteHealthyLocked()
        if (state != SyncServiceState.ERROR && state != SyncServiceState.TERMINATED) {
            healthySince = null
            return
        }
        val failedAt = now()
        if (healthySince?.let { failedAt - it >= SYNC_HEALTHY_RUN_MS } == true) attempts = 0
        healthySince = null
        if (lastFailureAt?.let { failedAt - it > SYNC_RESTART_RESET_MS } == true) attempts = 0
        lastFailureAt = failedAt
        val pause = syncRestartDelay(attempts++)
        launchRestart(pause)
    }

    /**
     * The sync is answering: the classic sync says so per answer, where the sync service says RUNNING
     * once. A healthy spell of [SYNC_HEALTHY_RUN_MS] starts the waits over there and then, so the next
     * failure's wait is the first one again even if this spell ends in that failure.
     */
    @Synchronized
    fun noteHealthy() {
        if (!ended) noteHealthyLocked()
    }

    private fun noteHealthyLocked() {
        val at = now()
        val since = healthySince ?: at.also { healthySince = it }
        if (at - since >= SYNC_HEALTHY_RUN_MS) attempts = 0
    }

    /** The phone has a network again: a sync that waits for its next attempt gets it now. */
    @Synchronized
    fun onNetwork() {
        nudgeLocked()
    }

    /**
     * Send came to the foreground: a sync that died in the background and is waiting out its backoff
     * (up to 5 minutes) restarts now, rather than the shown list standing stale for the rest of the wait.
     * True where a waiting restart was brought forward; false where none was waiting, so the caller
     * starts the sync itself (one that ended and whose restart already failed is owed that).
     */
    @Synchronized
    fun onForeground(): Boolean = nudgeLocked()

    private fun nudgeLocked(): Boolean {
        if (ended || !waiting) return false
        attempts = 0
        launchRestart(0)
        return true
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
