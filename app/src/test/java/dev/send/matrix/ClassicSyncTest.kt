package dev.send.matrix

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassicSyncTest {
    private var time = 0L
    private val asked = mutableListOf<Long>()
    private val answers = ArrayDeque<CompletableDeferred<Unit>>()
    private var arrived = 0
    private val failures = mutableListOf<Exception>()
    private val sync = ClassicSync(
        CoroutineScope(Job() + Dispatchers.Unconfined), now = { time },
        request = { wait -> asked += wait; time += 5_000; answers.removeFirst().await(); true },
        arrived = { arrived++ }, failed = { failures += it },
    )

    @Test
    fun onlyBeeperNeedsIt() {
        for (server in listOf("https://matrix.beeper.com", "https://matrix.beeper.com/", "https://beeper.com", "https://matrix.beeper-staging.beeper.com:443/")) assertTrue(server, needsClassicSync(server))
        for (server in listOf("https://matrix.org", "https://notbeeper.com", "https://matrix.beeper.com.example.org", "https://example.org/beeper.com", "", "beeper")) assertFalse(server, needsClassicSync(server))
    }

    @Test
    fun theFirstRequestDoesNotWaitAndTheRestDo() {
        val pending = CompletableDeferred<Unit>()
        answers += listOf(CompletableDeferred(Unit), CompletableDeferred(Unit), pending)
        sync.start()
        sync.start()
        assertEquals(listOf(0L, 30_000L, 30_000L), asked)
        assertEquals(2, arrived)
        // The shadow count prices a grace-period stop: every asking is counted, answered or not.
        assertEquals(3, sync.askings)
    }

    @Test
    fun answersNamingNoConversationAreAskedAfterWider() {
        // Presence or account data only, continually: spaced five seconds (720 askings an hour at
        // most), not one (3,600). An answer naming conversations keeps the one-second spacing, so a
        // burst of real messages is followed as closely as before.
        val pauses = mutableListOf<Long>()
        val named = ArrayDeque(listOf(false, false, true, false))
        val pending = CompletableDeferred<Unit>()
        var asks = 0
        val quiet = ClassicSync(
            CoroutineScope(Job() + Dispatchers.Unconfined), now = { time },
            request = {
                asks++
                if (named.isEmpty()) pending.await()
                named.removeFirst()
            },
            arrived = {}, failed = { failures += it },
            pause = { pauses += it },
        )
        quiet.start()
        // The first asking does not wait and is not spaced after; then quiet, named, quiet.
        assertEquals(listOf(5_000L, 1_000L, 5_000L), pauses)
        assertEquals(5, asks)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun anErrorEndsItUntilItIsStartedAgain() {
        answers += CompletableDeferred<Unit>().apply { completeExceptionally(IOException("offline")) }
        sync.start()
        assertEquals(1, failures.size)
        assertEquals(0, arrived)
        answers += CompletableDeferred<Unit>()
        sync.start()
        assertEquals(2, asked.size)
    }

    @Test
    fun itIsCaughtUpOnlyWhileAnswersKeepArriving() = runBlocking {
        val pending = CompletableDeferred<Unit>()
        answers += listOf(CompletableDeferred(Unit), pending)
        assertFalse(sync.arrivedWithin(45_000))
        sync.start()
        // The first answer arrived at 5 s and the long poll after it is still out.
        assertTrue(sync.arrivedWithin(45_000))
        time = 50_000
        assertTrue(sync.arrivedWithin(45_000))
        // Longer than a long poll and taking an answer in: stalled, however it got there.
        time = 50_001
        assertFalse(sync.arrivedWithin(45_000))
        time = 6_000
        sync.stop()
        assertFalse(sync.arrivedWithin(45_000))
    }

    @Test
    fun stoppedItAsksNoMore() = runBlocking {
        val pending = CompletableDeferred<Unit>()
        answers += pending
        sync.start()
        sync.stop()
        pending.complete(Unit)
        assertEquals(1, asked.size)
        assertEquals(0, arrived)
        assertTrue(failures.isEmpty())
    }
}
