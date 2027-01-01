package dev.send.matrix

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reads made when sync starts (own profile, blocked users, starred, chat settings, Trash) run together:
 * three of them wait on the homeserver, so one after another the list waited for the sum of the round trips.
 * Gates, not clocks: a read held at its gate proves the others were not queued behind it.
 */
class ListStateRefreshTest {
    private fun run(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000, block) }

    @Test
    fun everyReadStartsBeforeAnyHasToFinish() = run {
        val release = CompletableDeferred<Unit>()
        val started = List(5) { CompletableDeferred<Unit>() }
        val finished = AtomicInteger()
        val refreshing = launch {
            refreshListStateTogether(
                started.mapIndexed { index, signal ->
                    ListStateRead("read $index could not be read") {
                        signal.complete(Unit)
                        release.await()
                        finished.incrementAndGet()
                    }
                },
            ) { what, _ -> error("nothing should fail: $what") }
        }
        // In a row, only the first read would ever start while it is held; together, all five do.
        withTimeout(5_000) { started.forEach { it.await() } }
        assertEquals(0, finished.get())
        release.complete(Unit)
        refreshing.join()
        assertEquals(5, finished.get())
    }

    @Test
    fun aSlowOrFailingReadLeavesTheOthersToLand() = run {
        val releaseSlow = CompletableDeferred<Unit>()
        val slowFinished = AtomicBoolean()
        val fastLanded = CompletableDeferred<Unit>()
        val failureReported = CompletableDeferred<Unit>()
        val failures = ConcurrentLinkedQueue<String>()
        val refreshing = launch {
            refreshListStateTogether(
                listOf(
                    ListStateRead("Slow could not be read") {
                        releaseSlow.await()
                        slowFinished.set(true)
                    },
                    ListStateRead("Fast could not be read") { fastLanded.complete(Unit) },
                    ListStateRead("Broken could not be read") { error("offline") },
                ),
            ) { what, _ ->
                failures += what
                failureReported.complete(Unit)
            }
        }
        // The fast read lands and the broken one is reported while the slow one is still waiting on its server.
        withTimeout(5_000) { fastLanded.await() }
        withTimeout(5_000) { failureReported.await() }
        assertFalse(slowFinished.get())
        assertEquals(listOf("Broken could not be read"), failures.toList())
        releaseSlow.complete(Unit)
        refreshing.join()
        assertTrue(slowFinished.get())
        assertEquals(listOf("Broken could not be read"), failures.toList())
    }

    @Test
    fun cancellingStopsEveryRead() = run {
        val never = CompletableDeferred<Unit>()
        val started = List(3) { CompletableDeferred<Unit>() }
        val stopped = AtomicInteger()
        val failures = ConcurrentLinkedQueue<String>()
        val refreshing = launch {
            refreshListStateTogether(
                started.mapIndexed { index, signal ->
                    ListStateRead("read $index could not be read") {
                        signal.complete(Unit)
                        try {
                            never.await()
                        } finally {
                            stopped.incrementAndGet()
                        }
                    }
                },
            ) { what, _ -> failures += what }
        }
        withTimeout(5_000) { started.forEach { it.await() } }
        refreshing.cancelAndJoin()
        assertEquals(3, stopped.get())
        assertTrue("cancellation is not a failure to log: $failures", failures.isEmpty())
    }
}
