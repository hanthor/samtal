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
        request = { wait -> asked += wait; time += 5_000; answers.removeFirst().await() },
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
