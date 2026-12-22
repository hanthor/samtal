package dev.send.matrix

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationOpenerTest {
    private val opener = ConversationOpener()
    private var followed = ""
    private var shown = ""

    private suspend fun open(id: String, loading: CompletableDeferred<Unit>, following: CompletableDeferred<Unit>? = null) =
        opener.open(load = { loading.await(); id }, follow = { followed = it; following?.await() }, show = { shown = it })

    @Test
    fun aSlowlyRestoredConversationDoesNotReplaceTheOneAskedForSince() = runBlocking {
        val slow = CompletableDeferred<Unit>()
        var restored = ""
        val restoring = launch(start = CoroutineStart.UNDISPATCHED) { restored = open("before", slow) }
        open("tapped", CompletableDeferred(Unit))
        slow.complete(Unit)
        restoring.join()
        assertEquals("tapped", shown)
        assertEquals("tapped", followed)
        // Whoever opened it to send something there still gets it, not the one on screen.
        assertEquals("before", restored)
    }

    @Test
    fun theMessagesAreThoseOfTheConversationOnScreen() = runBlocking {
        val following = CompletableDeferred<Unit>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) { open("first", CompletableDeferred(Unit), following) }
        val second = launch(start = CoroutineStart.UNDISPATCHED) { open("second", CompletableDeferred(Unit)) }
        yield()
        assertEquals("first", followed)
        following.complete(Unit)
        first.join()
        second.join()
        assertEquals("second", shown)
        assertEquals("second", followed)
    }
}
