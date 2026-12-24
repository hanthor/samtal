package dev.send.matrix

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pictures asked for from several places, with a stand-in for the homeserver. */
class SharedFetchesTest {
    private val fetches = SharedFetches<String, String>()

    private fun run(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000, block) }

    @Test
    fun callersAtTheSameTimeShareOneFetch() = run {
        val count = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        val callers = List(8) {
            async(start = CoroutineStart.UNDISPATCHED) { fetches.get("ada") { count.incrementAndGet(); release.await(); "picture" } }
        }
        val other = async(start = CoroutineStart.UNDISPATCHED) { fetches.get("grace") { "another" } }
        assertEquals("another", other.await())
        release.complete(Unit)
        assertEquals(List(8) { "picture" }, callers.awaitAll())
        assertEquals(1, count.get())
        // Nothing is kept: the SDK has it from here on.
        assertEquals("anew", fetches.get("ada") { "anew" })
    }

    @Test
    fun oneCallerLeavingDoesNotStopTheOthers() = run {
        val release = CompletableDeferred<Unit>()
        val leaving = launch(start = CoroutineStart.UNDISPATCHED) { fetches.get("ada") { release.await(); "picture" } }
        val staying = async(start = CoroutineStart.UNDISPATCHED) { fetches.get("ada") { error("a second fetch") } }
        leaving.cancelAndJoin()
        release.complete(Unit)
        assertEquals("picture", staying.await())
    }

    @Test
    fun theFetchStopsWithTheLastCallerAndCanStartAgain() = run {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val caller = launch { fetches.get("ada") { started.complete(Unit); try { awaitCancellation() } finally { stopped.complete(Unit) } } }
        started.await()
        caller.cancelAndJoin()
        stopped.await()
        assertEquals("picture", fetches.get("ada") { "picture" })
    }

    @Test
    fun aFailureReachesEveryCallerAndIsTriedAgain() = run {
        val release = CompletableDeferred<Unit>()
        val callers = List(2) {
            async(start = CoroutineStart.UNDISPATCHED) { runCatching { fetches.get("ada") { release.await(); error("offline") } } }
        }
        release.complete(Unit)
        assertEquals(listOf("offline", "offline"), callers.awaitAll().map { it.exceptionOrNull()?.message })
        assertEquals("picture", fetches.get("ada") { "picture" })
    }
}
