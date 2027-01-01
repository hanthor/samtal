package dev.send.matrix

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SendQueueRetriesTest {
    private var time = 0L
    private val waits = mutableListOf<Long>()
    private var enables = 0
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val retries = SendQueueRetries(scope, now = { time }, wait = { waits += it }) { enables++ }

    @Test
    fun anErrorRetriesAfterAWaitThatGrowsAndStartsOverAfterAQuietSpell() {
        repeat(8) { retries.onError() }
        assertEquals(listOf(5L, 10L, 20L, 40L, 80L, 160L, 300L, 300L), waits.map { it / 1000 })
        assertEquals(8, enables)
        time += 11 * 60_000L
        retries.onError()
        assertEquals(5_000L, waits.last())
    }

    @Test
    fun aNetworkComingBackEndsTheWait() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val slow = SendQueueRetries(scope, now = { time }, wait = { waits += it; waiting.complete(Unit); awaitCancellation() }) { enables++ }
        slow.onNetwork()
        assertEquals("nothing waits yet", 0, enables)
        // A tunnel drops, the queues error and wait five minutes by now; the network is back two seconds later.
        repeat(7) { slow.onError(); time += 2_000L; slow.onNetwork(); time += 10_000L }
        waiting.await()
        assertEquals(listOf(5L, 10L, 20L, 40L, 80L, 160L, 300L), waits.map { it / 1000 })
        assertEquals(7, enables)
        slow.onNetwork()
        assertEquals("only the pending retry, once", 7, enables)
        slow.cancel()
        slow.onError()
        slow.onNetwork()
        assertEquals(7, enables)
    }

    @Test
    fun aFlappingNetworkDoesNotRestartTheBackoff() = runBlocking {
        val slow = SendQueueRetries(scope, now = { time }, wait = { waits += it; awaitCancellation() }) { enables++ }
        slow.onError()
        time += 2_000L
        slow.onNetwork()
        assertEquals("the pending retry goes now", 1, enables)
        // It fails again, and the network flaps back two seconds later: too soon to bring the retry forward again,
        // and the wait is the backoff's next step rather than five seconds over.
        slow.onError()
        assertEquals(10_000L, waits.last())
        time += 2_000L
        slow.onNetwork()
        assertEquals(1, enables)
        // Once the flap guard has passed, a network returning brings the pending retry forward again.
        time += 10_000L
        slow.onNetwork()
        assertEquals(2, enables)
        slow.cancel()
        slow.onError()
        assertEquals(2, enables)
    }

    @Test
    fun errorsWhileARetryWaitsAddNothing() = runBlocking {
        val slow = SendQueueRetries(scope, now = { time }, wait = { waits += it; awaitCancellation() }) { enables++ }
        repeat(5) { slow.onError() }
        assertEquals(listOf(5_000L), waits)
        slow.cancel()
        assertEquals(0, enables)
    }

    @Test
    fun aRetryThatFailsDoesNotTakeTheAppDown() {
        var uncaught: Throwable? = null
        val guarded = CoroutineScope(Job() + Dispatchers.Unconfined + kotlinx.coroutines.CoroutineExceptionHandler { _, error -> uncaught = error })
        var reported: Exception? = null
        val failing = SendQueueRetries(guarded, now = { time }, wait = {}, failed = { reported = it }) { error("closed") }
        failing.onError()
        assertEquals("closed", reported?.message)
        assertEquals(null, uncaught)
    }
}
