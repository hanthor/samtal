package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checking for notifications read since, counted rather than timed: a publish with nothing newly read asks nothing. */
class ReadNotificationsTest {
    private fun room(id: String, unread: Int = 0, marked: Boolean = false, at: Long = 1_000) =
        MatrixRoom(id, id, encrypted = true, direct = true, lastTimestampMillis = at, unreadCount = unread, markedUnread = marked)

    @Test
    fun aHundredPublishesWithNothingNewlyReadCheckOnce() {
        val gate = ReadNotificationGate(recheckMillis = 30_000)
        // Twenty conversations with notifications up, and a busy read one whose newest message keeps moving:
        // every publish of the list while Send is on screen used to ask Android and the SDK about all twenty.
        var checks = 0
        repeat(100) { publish ->
            val rooms = (1..20).map { room("!unread$it", unread = 1) } + room("!busy", at = 1_000L + publish)
            if (gate.shouldCheck(rooms, nowMillis = publish * 100L)) checks++
        }
        assertEquals(1, checks)
    }

    @Test
    fun becomingReadChecksAtOnce() {
        val gate = ReadNotificationGate(recheckMillis = 30_000)
        val unread = listOf(room("!a", unread = 2), room("!b", marked = true))
        assertTrue(gate.shouldCheck(unread, nowMillis = 0))
        assertFalse(gate.shouldCheck(unread, nowMillis = 100))
        // Read on another device: the count goes, and the check that takes its notification away runs now,
        // not at the recheck bound.
        assertTrue(gate.shouldCheck(listOf(room("!a"), room("!b", marked = true)), nowMillis = 200))
        // A thread read elsewhere takes the marked-unread flag with it.
        assertTrue(gate.shouldCheck(listOf(room("!a"), room("!b")), nowMillis = 300))
    }

    @Test
    fun aNewerMessageInAnUnreadConversationChecksAgain() {
        val gate = ReadNotificationGate(recheckMillis = 30_000)
        assertTrue(gate.shouldCheck(listOf(room("!a", unread = 1, at = 1_000)), nowMillis = 0))
        assertTrue(gate.shouldCheck(listOf(room("!a", unread = 2, at = 2_000)), nowMillis = 100))
    }

    @Test
    fun whatTheListCantShowIsFoundAtTheBound() {
        val gate = ReadNotificationGate(recheckMillis = 30_000)
        // Marked unread by hand and read on another device: the list shows no change, so the check waits
        // for the bound — and then runs, rather than never.
        val rooms = listOf(room("!a", marked = true))
        assertTrue(gate.shouldCheck(rooms, nowMillis = 0))
        assertFalse(gate.shouldCheck(rooms, nowMillis = 29_999))
        // The caller waits this out, so the check happens even if no further publish comes to ask again.
        assertEquals(1L, gate.recheckInMillis(nowMillis = 29_999))
        assertTrue(gate.shouldCheck(rooms, nowMillis = 30_000))
    }

    @Test
    fun reorderingAloneIsNoChange() {
        val rooms = listOf(room("!a", unread = 1), room("!b", unread = 3), room("!c"))
        assertEquals(unreadFingerprint(rooms), unreadFingerprint(rooms.reversed()))
    }
}
