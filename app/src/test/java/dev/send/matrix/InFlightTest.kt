package dev.send.matrix

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/** Shared in-flight requests, as link previews use them. */
class InFlightTest {
    private fun run(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000, block) }

    @Test
    fun callersForOneKeyShareOneRequest() = run {
        val requests = InFlight<String, String>()
        val loads = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        val callers = List(8) {
            async(start = CoroutineStart.UNDISPATCHED) {
                requests.get("https://example.com") { loads.incrementAndGet(); release.await(); "preview" }
            }
        }
        release.complete(Unit)
        assertEquals(List(8) { "preview" }, callers.awaitAll())
        assertEquals(1, loads.get())
        // Once it has landed it is forgotten: asking again loads again (the caller's cache answers meanwhile).
        assertEquals("again", requests.get("https://example.com") { "again" })
    }

    @Test
    fun differentKeysLoadApart() = run {
        val requests = InFlight<String, String>()
        val loads = AtomicInteger()
        val results = listOf("a", "b").map { key ->
            async(start = CoroutineStart.UNDISPATCHED) { requests.get(key) { loads.incrementAndGet(); key } }
        }.awaitAll()
        assertEquals(listOf("a", "b"), results)
        assertEquals(2, loads.get())
    }

    @Test
    fun oneCallerGoingAwayLeavesTheAnswerForTheOthers() = run {
        val requests = InFlight<String, String>()
        val release = CompletableDeferred<Unit>()
        val staying = async(start = CoroutineStart.UNDISPATCHED) {
            requests.get("url") { release.await(); "preview" }
        }
        val leaving = launch(start = CoroutineStart.UNDISPATCHED) {
            requests.get("url") { error("loaded twice") }
        }
        leaving.cancelAndJoin()
        release.complete(Unit)
        assertEquals("preview", staying.await())
    }
}
