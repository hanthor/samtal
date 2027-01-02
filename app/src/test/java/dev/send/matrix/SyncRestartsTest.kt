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

    @Test
    fun aNetworkComingBackEndsTheWait() = runBlocking {
        val slow = SyncRestarts(scope, now = { time }, wait = { waits += it; awaitCancellation() }) { restarts++ }
        slow.onNetwork()
        assertEquals("nothing waits yet", 0, restarts)
        repeat(3) { slow.onState(SyncServiceState.ERROR) }
        assertEquals(0, restarts)
        slow.onNetwork()
        assertEquals(1, restarts)
        slow.onNetwork()
        assertEquals("only once", 1, restarts)
        slow.onState(SyncServiceState.ERROR)
        assertEquals("the waits do not start over", 8_000L, waits.last())
        slow.end()
        slow.onNetwork()
        assertEquals(1, restarts)
    }

    @Test
    fun aFlappingNetworkDoesNotRestartTheBackoff() = runBlocking {
        val slow = SyncRestarts(scope, now = { time }, wait = { waits += it; awaitCancellation() }) { restarts++ }
        slow.onState(SyncServiceState.ERROR)
        time += 500L
        slow.onNetwork()
        assertEquals("the pending restart goes now", 1, restarts)
        // It fails again, and the network flaps back two seconds later: too soon to bring the restart
        // forward again, and the wait is the backoff's next step rather than a second over. A tunnel
        // flapping every couple of seconds used to restart sync at that rate for as long as it flapped.
        slow.onState(SyncServiceState.ERROR)
        assertEquals(2_000L, waits.last())
        time += 2_000L
        slow.onNetwork()
        assertEquals(1, restarts)
        // Once the flap guard has passed, a network returning brings the pending restart forward again.
        time += 10_000L
        slow.onNetwork()
        assertEquals(2, restarts)
        slow.end()
        slow.onState(SyncServiceState.ERROR)
        assertEquals(2, restarts)
    }

    /** Each account's repository has its own: signing one out, or its homeserver failing, is nothing to the others. */
    @Test
    fun accountsRestartAndEndApart() = runBlocking {
        val restarted = mutableListOf<String>()
        val (alice, work) = listOf("alice", "work").map { SyncRestarts(scope, now = { time }, wait = { waits += it }) { restarted += it } }
        repeat(3) { work.onState(SyncServiceState.ERROR) }
        alice.onState(SyncServiceState.ERROR)
        assertEquals("its own first wait", 1_000L, waits.last())
        work.end()
        work.onState(SyncServiceState.ERROR)
        alice.onState(SyncServiceState.ERROR)
        assertEquals(listOf("work", "work", "work", "alice", "alice"), restarted)
    }

    @Test
    fun aRestartThatFailsDoesNotTakeTheAppDown() {
        var uncaught: Throwable? = null
        val guarded = CoroutineScope(Job() + Dispatchers.Unconfined + kotlinx.coroutines.CoroutineExceptionHandler { _, error -> uncaught = error })
        var reported: Exception? = null
        val failing = SyncRestarts(guarded, now = { time }, wait = {}, failed = { reported = it }) { error("closed") }
        failing.onState(SyncServiceState.ERROR)
        assertEquals("closed", reported?.message)
        assertEquals(null, uncaught)
    }
}
