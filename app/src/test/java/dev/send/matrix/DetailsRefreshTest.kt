package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailsRefreshTest {
    private fun group() = MatrixRoom(
        "!big:example.org", "Big group", encrypted = true, direct = false,
        lastMessage = "hello", lastTimestampMillis = 1_000L, unreadCount = 0,
        avatarUrl = "mxc://example.org/group", people = 10_000, invited = 3,
    )

    @Test
    fun aMessageDoesNotReloadDetails() {
        val room = group()
        // Everything a message (or reading, pinning, a call) changes in the room's list entry.
        val messaged = room.copy(
            lastMessage = "anyone here?", lastMessageSpans = listOf(TextSpan(0, 6, TextLook.Bold)),
            lastTimestampMillis = 2_000L, unreadCount = 5, markedUnread = true,
            lastMessageOwn = true, lastMessageSending = true, lastMessageFailed = true,
            pinned = true, archived = true, labels = setOf("u.work"), hiddenByLabel = true,
            callActive = true, callParticipants = listOf("@maya:example.org"), callVideo = true,
            snoozedUntilMillis = 3_000L, hasDraft = true,
        )
        assertEquals(room.detailsKey, messaged.detailsKey)
    }

    @Test
    fun whoIsInTheRoomReloadsDetails() {
        val room = group()
        val changed = listOf(
            room.copy(people = 10_001),
            room.copy(people = 9_999),
            room.copy(invited = 4),
            room.copy(name = "Renamed"),
            room.copy(avatarUrl = "mxc://example.org/new"),
            room.copy(direct = true, dmUserId = "@maya:example.org"),
            room.copy(encrypted = false),
            room.copy(bridge = BridgedNetwork("irc", "IRC")),
            room.copy(id = "!other:example.org"),
        )
        for (other in changed) assertNotEquals(other.toString(), room.detailsKey, other.detailsKey)
    }

    @Test
    fun peopleRowsAreCappedAndTheRestCounted() {
        val people = (1..10_000).toList()
        val (rows, more) = peopleRows(people)
        assertEquals((1..100).toList(), rows)
        assertEquals(9_900, more)
        assertEquals(people.take(2) to 0, peopleRows(people.take(2)))
        assertEquals(emptyList<Int>() to 0, peopleRows(emptyList<Int>()))
        assertEquals(100 to 0, peopleRows(people.take(100)).let { it.first.size to it.second })
    }

    @Test
    fun theStoreListIsCompleteOnlyWhenItProvablyMatchesTheRoom() {
        // Exact counts, sync running: the homeserver need not be asked again.
        assertTrue(membersComplete(localJoined = 10_000, localInvited = 3, expectedJoined = 10_000u, expectedInvited = 3u, syncRunning = true))
        assertTrue(membersComplete(localJoined = 2, localInvited = 0, expectedJoined = 2u, expectedInvited = 0u, syncRunning = true))
        // Short, over, or invited mismatch: ask as before.
        assertFalse(membersComplete(localJoined = 9_999, localInvited = 3, expectedJoined = 10_000u, expectedInvited = 3u, syncRunning = true))
        assertFalse(membersComplete(localJoined = 10_001, localInvited = 3, expectedJoined = 10_000u, expectedInvited = 3u, syncRunning = true))
        assertFalse(membersComplete(localJoined = 10_000, localInvited = 2, expectedJoined = 10_000u, expectedInvited = 3u, syncRunning = true))
        // Counts not known yet (none joined is never a joined room), or sync not running to
        // keep the store current: ask as before.
        assertFalse(membersComplete(localJoined = 0, localInvited = 0, expectedJoined = 0u, expectedInvited = 0u, syncRunning = true))
        assertFalse(membersComplete(localJoined = 10_000, localInvited = 3, expectedJoined = 10_000u, expectedInvited = 3u, syncRunning = false))
    }
}
