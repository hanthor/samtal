package dev.send.matrix

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomOrderTest {
    private fun room(id: String, time: Long?, sending: Boolean = false) =
        MatrixRoom(id = id, name = id, encrypted = false, direct = true, lastMessage = null, lastTimestampMillis = time, lastMessageSending = sending, unreadCount = 0, pinned = false, avatarUrl = null)

    @Test
    fun aConversationWhoseNoticeWasDroppedMovesToItsTime() {
        val listed = listOf(room("a", 30), room("b", 20), room("new", 40), room("undated", null), room("c", 10), room("mine", 5, sending = true))
        assertEquals(listOf("mine", "new", "a", "b", "c", "undated"), newestFirst(listed).map { it.id })
    }

    @Test
    fun conversationsWithoutATimeComeLastInTheOrderTheyHad() {
        val listed = listOf(room("alder", null), room("b", 20), room("birch", null), room("cedar", null), room("a", 30))
        assertEquals(listOf("a", "b", "alder", "birch", "cedar"), newestFirst(listed).map { it.id })
    }

    @Test
    fun onlyAChangeTheSummaryDoesNotExplainReadsATimeline() {
        // No time at all, or the time it had was lost: the store is the only place the newest message is.
        assertTrue(needsNewestRead(shownTime = null, shownUnread = 0, refreshedTime = null, refreshedUnread = 0))
        assertTrue(needsNewestRead(shownTime = 30, shownUnread = 0, refreshedTime = null, refreshedUnread = 0))
        // More unread with the time standing still: a message the SDK did not work out.
        assertTrue(needsNewestRead(shownTime = 30, shownUnread = 1, refreshedTime = 30, refreshedUnread = 2))
        // The SDK's own time moved on, unread or not: its newest message is the one shown.
        assertFalse(needsNewestRead(shownTime = 30, shownUnread = 0, refreshedTime = 40, refreshedUnread = 1))
        assertFalse(needsNewestRead(shownTime = null, shownUnread = 0, refreshedTime = 40, refreshedUnread = 3))
        // A typing notice or a receipt: nothing moved, so no timeline is read for it.
        assertFalse(needsNewestRead(shownTime = 30, shownUnread = 1, refreshedTime = 30, refreshedUnread = 1))
        assertFalse(needsNewestRead(shownTime = 30, shownUnread = 1, refreshedTime = 30, refreshedUnread = 0))
        // Newly listed with a time and unread already on it: the summary brought both.
        assertFalse(needsNewestRead(shownTime = null, shownUnread = null, refreshedTime = 40, refreshedUnread = 3))
    }

    @Test
    fun aPictureIsAskedForOnceAndShownWhenItArrives() {
        var asked = 0
        val arrived = mutableListOf<String>()
        val pictures = MemberDetails(CoroutineScope(Dispatchers.Unconfined), { _, user -> asked++; "mxc://s/$user".takeIf { user == "@a:s" } }, arrived::add)
        assertNull(pictures.of("!one", "@a:s"))
        assertNull(pictures.of("!two", "@none:s"))
        assertEquals("mxc://s/@a:s", pictures.of("!one", "@a:s"))
        assertNull(pictures.of("!two", "@none:s"))
        assertEquals(listOf("!one"), arrived)
        assertEquals(2, asked)
    }
}
