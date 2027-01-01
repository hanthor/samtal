package dev.send.matrix

import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Coalesced read receipts and deduplicated typing notices, counted rather than timed. */
class EphemeralNoticesTest {
    private fun run(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000, block) }

    private suspend fun awaitSent(sent: List<Int>, count: Int) =
        withTimeout(5_000) { while (sent.size < count) delay(5) }

    @Test
    fun aBurstBecomesTheFirstSendAndOneTrailingSendOfTheLatest() = run {
        val sent = Collections.synchronizedList(mutableListOf<Int>())
        val receipts = CoalescedSends<String, Int>(quietMillis = 60, maxWaitMillis = 5_000, now = System::currentTimeMillis) { _, value -> sent += value }
        // Fifty messages arriving while the conversation is watched: fifty receipts before, two now.
        repeat(50) { receipts.offer("room", it) }
        awaitSent(sent, 2)
        delay(150)
        assertEquals(listOf(0, 49), sent.toList())
    }

    @Test
    fun aBusyConversationIsSentForAtMostEveryMaxWait() = run {
        val sent = Collections.synchronizedList(mutableListOf<Int>())
        val receipts = CoalescedSends<String, Int>(quietMillis = 60, maxWaitMillis = 150, now = System::currentTimeMillis) { _, value -> sent += value }
        repeat(14) {
            receipts.offer("room", it)
            delay(30)
        }
        // The latest is never lost, and fourteen arrivals took a handful of sends, not fourteen.
        withTimeout(5_000) { while (sent.lastOrNull() != 13) delay(5) }
        assertTrue("sent ${sent.size} for 14 arrivals", sent.size <= 5)
    }

    @Test
    fun arrivalsAfterAQuietSpellStillGoAtOnce() = run {
        val sent = Collections.synchronizedList(mutableListOf<Int>())
        val receipts = CoalescedSends<String, Int>(quietMillis = 60, maxWaitMillis = 5_000, now = System::currentTimeMillis) { _, value -> sent += value }
        receipts.offer("room", 1)
        awaitSent(sent, 1)
        delay(90)
        receipts.offer("room", 2)
        awaitSent(sent, 2)
        assertEquals(listOf(1, 2), sent.toList())
    }

    @Test
    fun leavingFlushesWhatIsHeldAndAnotherRoomSettlesTheFirst() = run {
        val sent = Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
        val receipts = CoalescedSends<String, Int>(quietMillis = 60_000, maxWaitMillis = 60_000, now = System::currentTimeMillis) { key, value -> sent += key to value }
        receipts.offer("first", 1)
        receipts.offer("first", 2)
        receipts.flushOthers("second")
        withTimeout(5_000) { while (sent.size < 2) delay(5) }
        assertEquals(listOf("first" to 1, "first" to 2), sent.toList())
        receipts.offer("second", 3)
        receipts.offer("second", 4)
        receipts.flush("second")
        withTimeout(5_000) { while (sent.size < 4) delay(5) }
        assertEquals(listOf("first" to 1, "first" to 2, "second" to 3, "second" to 4), sent.toList())
    }

    @Test
    fun whatIsHeldIsDroppedWhenTheSessionCloses() = run {
        val sent = Collections.synchronizedList(mutableListOf<Int>())
        val receipts = CoalescedSends<String, Int>(quietMillis = 60, maxWaitMillis = 5_000, now = System::currentTimeMillis) { _, value -> sent += value }
        receipts.offer("room", 1)
        receipts.offer("room", 2)
        receipts.cancelAll()
        delay(200)
        assertEquals(listOf(1), sent.toList())
    }

    @Test
    fun arrivalsDuringASendAreHeldForOneTrailingSend() = run {
        val sent = Collections.synchronizedList(mutableListOf<Int>())
        val release = CompletableDeferred<Unit>()
        val receipts = CoalescedSends<String, Int>(quietMillis = 60, maxWaitMillis = 5_000, now = System::currentTimeMillis) { _, value ->
            if (value == 0) release.await()
            sent += value
        }
        repeat(10) { receipts.offer("room", it) }
        receipts.flush("room")
        release.complete(Unit)
        awaitSent(sent, 2)
        delay(150)
        assertEquals(listOf(0, 9), sent.toList())
    }

    @Test
    fun typingIsAskedOfTheSdkOncePerChangeNotOncePerKeystroke() {
        var at = 0L
        val notices = TypingNotices(refreshMillis = 10_000) { at }
        val room = Any()
        val other = Any()
        // A hundred keystrokes of one message: one notice, not a hundred.
        assertEquals(1, (1..100).count { notices.shouldSend(room, typing = true) })
        // Still typing a few seconds later: nothing new to say.
        at += 5_000
        assertFalse(notices.shouldSend(room, typing = true))
        // Long enough that the notice wants renewing before it lapses.
        at += 6_000
        assertTrue(notices.shouldSend(room, typing = true))
        // Stopping goes through once; repeating it never does.
        assertTrue(notices.shouldSend(room, typing = false))
        assertFalse(notices.shouldSend(room, typing = false))
        // Another room is another notice, whatever the last one said.
        assertTrue(notices.shouldSend(other, typing = false))
        assertTrue(notices.shouldSend(other, typing = true))
    }

    @Test
    fun aReceiptRefreshesTheListOnlyWhereItStillShowsSomethingToClear() {
        // Already read on the list: no badge to clear, so no re-reading the room and no re-publishing
        // every conversation to say what the list already says. A busy room watched on screen sends a
        // receipt every few seconds; each of those used to pay for the whole list again.
        assertFalse(receiptRefreshNeeded(shownUnreadCount = 0, shownMarkedUnread = false))
        // Anything still showing refreshes, so opening a conversation still clears its badge at once.
        assertTrue(receiptRefreshNeeded(shownUnreadCount = 3, shownMarkedUnread = false))
        assertTrue(receiptRefreshNeeded(shownUnreadCount = 0, shownMarkedUnread = true))
        assertTrue(receiptRefreshNeeded(shownUnreadCount = 1, shownMarkedUnread = true))
        // Not on the list at all is unknown, not read.
        assertTrue(receiptRefreshNeeded(shownUnreadCount = null, shownMarkedUnread = false))
    }
}
