package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinnedConversationsTest {
    private fun room(name: String, pinned: Boolean = false) = MatrixRoom("!$name:example.org", name, encrypted = true, direct = true, pinned = pinned)

    private val rooms = listOf(room("Ines", pinned = true), room("Otto", pinned = true), room("Lumi"))

    @Test
    fun pinnedStandAboveAndTheRestStayRows() {
        val (tiles, rows) = splitPinned(rooms, showTiles = true)
        assertEquals(listOf("Ines", "Otto"), tiles.map { it.name })
        assertEquals(listOf("Lumi"), rows.map { it.name })
    }

    @Test
    fun narrowedDownEverythingIsARow() {
        val (tiles, rows) = splitPinned(rooms, showTiles = false)
        assertEquals(emptyList<MatrixRoom>(), tiles)
        assertEquals(rooms, rows)
    }

    @Test
    fun theSeventhPinIsRefused() {
        val six = (1..6).map { room("Pin$it", pinned = true) }
        assertFalse(canPinMore(listOf(room("Lumi")), pinned = 6))
        assertFalse(canPinMore(listOf(room("Lumi"), room("Ines")), pinned = 5))
        assertTrue(canPinMore(listOf(room("Lumi")), pinned = 5))
        // Already pinned ones in the selection don't count twice, even with more than the limit from elsewhere.
        assertTrue(canPinMore(six, pinned = 8))
    }

    @Test
    fun favouritesBeyondTheLimitAllShow() {
        val eight = (1..8).map { room("Pin$it", pinned = true) }
        assertEquals(eight, splitPinned(eight, showTiles = true).first)
        assertEquals(8, pinnedCount(eight, emptySet(), emptySet()))
    }

    @Test
    fun snoozedPinsStillCountAndArchivedAndTrashedOnesDont() {
        val rooms = listOf(
            room("Ines", pinned = true).copy(snoozedUntilMillis = Long.MAX_VALUE),
            room("Otto", pinned = true).copy(archived = true),
            room("Lumi", pinned = true),
        )
        assertEquals(1, pinnedCount(rooms, emptySet(), setOf("!Lumi:example.org")))
    }

    @Test
    fun onlyNewIncomingMessagesArePreviewed() {
        val new = room("Ines", pinned = true).copy(lastMessage = "Lunch?", unreadCount = 1)
        assertEquals("Lunch?", tilePreview(new))
        assertNull(tilePreview(new.copy(unreadCount = 0)))
        assertNull(tilePreview(new.copy(lastMessageOwn = true)))
        assertNull(tilePreview(new.copy(hasDraft = true)))
    }

    @Test
    fun picturedConversationsCountAsShown() {
        val shown = shownRooms(listOf(PINNED_TILES_KEY, "filters", "!Lumi:example.org"), setOf("!Lumi:example.org"), listOf("!Ines:example.org"))
        assertEquals(listOf("!Ines:example.org", "!Lumi:example.org"), shown)
    }
}
