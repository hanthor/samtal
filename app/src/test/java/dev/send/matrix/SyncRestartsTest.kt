package dev.send.matrix

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.matrix.rustcomponents.sdk.SyncServiceState

class SyncRestartsTest {
    private var time = 0L
    private val waits = mutableListOf<Long>()
    private var restarts = 0
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val sync = SyncRestarts(scope, now = { time }, wait = { waits += it }) { restarts++ }

    @Test
    fun aSyncThatEndedByItselfStartsAgain() {
        sync.onState(SyncServiceState.RUNNING)
        assertEquals(0, restarts)
        // What the SDK reports after declining an invitation while a response about that room is processed.
        sync.onState(SyncServiceState.ERROR)
        assertEquals(1, restarts)
        sync.onState(SyncServiceState.TERMINATED)
        assertEquals(2, restarts)
    }

    @Test
    fun aSyncTheAppStoppedStaysStopped() = runBlocking {
        sync.onState(SyncServiceState.IDLE)
        sync.end()
        sync.onState(SyncServiceState.ERROR)
        assertEquals(0, restarts)
    }

    @Test
    fun waitsGrowWhileErrorsKeepComingAndStartOverAfterAQuietSpell() {
        repeat(11) { sync.onState(SyncServiceState.ERROR) }
        assertEquals(listOf(1L, 2L, 4L, 8L, 16L, 32L, 64L, 128L, 256L, 300L, 300L), waits.map { it / 1000 })
        time += 11 * 60_000L
        sync.onState(SyncServiceState.ERROR)
        assertEquals(1_000L, waits.last())
    }

    @Test
    fun endingCancelsAWaitingRestart() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val slow = SyncRestarts(scope, now = { time }, wait = { waiting.complete(Unit); awaitCancellation() }) { restarts++ }
        slow.onState(SyncServiceState.ERROR)
        waiting.await()
        slow.end()
        assertEquals(0, restarts)
    }
}
