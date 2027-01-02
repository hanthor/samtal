package dev.send.matrix

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
    fun aListAlreadyNewestFirstIsNotSortedAgain() {
        // Publishing usually moves nothing: the ordered list comes back as itself, one walk instead
        // of the sort's copy and comparisons over every conversation. Equal times and undated
        // conversations keep the order they had, as the stable sort left them.
        val listed = listOf(room("mine", 5, sending = true), room("a", 30), room("b", 30), room("c", 10), room("undated", null), room("also-undated", null))
        assertSame(listed, newestFirst(listed))
        assertSame(emptyList<MatrixRoom>(), newestFirst(emptyList()))
        // One conversation out of place, by time or by sending, and it is sorted as before.
        val moved = listOf(room("a", 30), room("new", 40), room("mine", 5, sending = true))
        assertEquals(listOf("mine", "new", "a"), newestFirst(moved).map { it.id })
    }

    @Test
    fun conversationsWithoutATimeComeLastInTheOrderTheyHad() {
        val listed = listOf(room("alder", null), room("b", 20), room("birch", null), room("cedar", null), room("a", 30))
        assertEquals(listOf("a", "b", "alder", "birch", "cedar"), newestFirst(listed).map { it.id })
    }

    /** [newestCheck] with the common case filled in: shown "hi" at 30, one unread, SDK keeping up, no store read. */
    private fun check(
        shownTime: Long? = 30,
        shownUnread: Int? = 1,
        shownSnippet: String? = "hi",
        refreshedTime: Long? = 30,
        refreshedUnread: Int = 1,
        refreshedSnippet: String? = "hi",
        latestEventsLost: Boolean = false,
        storeRead: Boolean = false,
    ) = newestCheck(shownTime, shownUnread, shownSnippet, refreshedTime, refreshedUnread, refreshedSnippet, latestEventsLost, storeRead)

    @Test
    fun onlyAChangeTheSummaryDoesNotExplainReadsATimeline() {
        // No time at all, or the time it had was lost: the store is the only place the newest message is.
        assertEquals(NewestCheck.NOW, check(shownTime = null, shownUnread = 0, shownSnippet = null, refreshedTime = null, refreshedUnread = 0, refreshedSnippet = null))
        assertEquals(NewestCheck.NOW, check(refreshedTime = null, refreshedUnread = 0, refreshedSnippet = null))
        // A time but no snippet, with more unread: a message the summary isn't showing.
        assertEquals(NewestCheck.NOW, check(shownSnippet = null, refreshedTime = 40, refreshedUnread = 2, refreshedSnippet = null))
        // More unread with the time and snippet standing still: a message the SDK did not work out.
        assertEquals(NewestCheck.NOW, check(refreshedUnread = 2))
        assertEquals(NewestCheck.NOW, check(refreshedUnread = 2, latestEventsLost = true))
        // The SDK's own time moved on, unread or not: its newest message is the one shown.
        assertEquals(NewestCheck.NONE, check(refreshedTime = 40, refreshedUnread = 2, refreshedSnippet = "new"))
        assertEquals(NewestCheck.NONE, check(refreshedTime = 40, refreshedUnread = 1, refreshedSnippet = "mine"))
        // It had no time and gained one, unread and all: the SDK worked it out after all.
        assertEquals(NewestCheck.NONE, check(shownTime = null, shownUnread = 0, shownSnippet = null, refreshedTime = 40, refreshedUnread = 3, refreshedSnippet = "new"))
        // Newly listed with a time and unread already on it: the summary brought both.
        assertEquals(NewestCheck.NONE, check(shownTime = null, shownUnread = null, shownSnippet = null, refreshedTime = 40, refreshedUnread = 3, refreshedSnippet = "new"))
        // Newly listed with a time and unread but no snippet, or a snippet that vanished under unread:
        // the summary isn't showing the message, so the store is asked rather than the row staying blank.
        assertEquals(NewestCheck.NOW, check(shownTime = null, shownUnread = null, shownSnippet = null, refreshedTime = 40, refreshedUnread = 3, refreshedSnippet = null))
        assertEquals(NewestCheck.NOW, check(refreshedTime = 40, refreshedUnread = 1, refreshedSnippet = null))
        // No snippet and nothing unread is not a message being hidden: no timeline for it.
        assertEquals(NewestCheck.NONE, check(shownSnippet = null, refreshedUnread = 0, refreshedSnippet = null))
        // Newly listed with no time: still read, as before.
        assertEquals(NewestCheck.NOW, check(shownTime = null, shownUnread = null, shownSnippet = null, refreshedTime = null, refreshedUnread = 3, refreshedSnippet = null))
    }

    @Test
    fun anEditOrRedactionTheSummaryShowsNeedsNoTimelineAndOneItHidesIsCheckedWhenShown() {
        // Edited, same time and unread, snippet changed: the summary already shows the edit.
        assertEquals(NewestCheck.NONE, check(refreshedSnippet = "hi, edited"))
        // Redacted, same time: the summary shows that too.
        assertEquals(NewestCheck.NONE, check(refreshedSnippet = "Message deleted"))
        // Redacted and the summary fell back to the message before: shown as it stands, unless the SDK
        // may have missed the change or a store-read snippet is standing over it.
        assertEquals(NewestCheck.NONE, check(refreshedTime = 20, refreshedSnippet = "earlier"))
        assertEquals(NewestCheck.WHEN_SHOWN, check(refreshedTime = 20, refreshedSnippet = "earlier", latestEventsLost = true))
        assertEquals(NewestCheck.WHEN_SHOWN, check(refreshedTime = 20, refreshedSnippet = "hi", storeRead = true))
        // Edited or redacted under a store-read snippet: time, unread and snippet all stand still, so
        // nothing in the summary can say so — checked when the row is shown, even with the SDK keeping up.
        assertEquals(NewestCheck.WHEN_SHOWN, check(storeRead = true))
        assertEquals(NewestCheck.WHEN_SHOWN, check(refreshedUnread = 0, storeRead = true))
    }

    @Test
    fun aTypingNoticeOrReceiptAloneReadsNoTimeline() {
        // Nothing moved and the SDK is keeping up: no timeline, now or later.
        assertEquals(NewestCheck.NONE, check())
        // A receipt: unread fell, nothing else moved.
        assertEquals(NewestCheck.NONE, check(refreshedUnread = 0))
        // The same with latest events lost could be a message of one's own from elsewhere, or one
        // already read there: still no timeline now, but checked when the row is shown.
        assertEquals(NewestCheck.WHEN_SHOWN, check(latestEventsLost = true))
        assertEquals(NewestCheck.WHEN_SHOWN, check(refreshedUnread = 0, latestEventsLost = true))
    }

    @Test
    fun aHugeBeeperAccountReadsOnlyTheTimelinesItsSummariesCannotExplain() {
        // The baseline account: 2,775 conversations, latest events lost in the first answer. A later
        // answer touching every one of them — typing and receipts — reads no timeline at all; the
        // checks wait for rows to be shown, a screenful at a time.
        val typing = (1..2_775).map { check(latestEventsLost = true) }
        assertEquals(0, typing.count { it == NewestCheck.NOW })
        assertEquals(2_775, typing.count { it == NewestCheck.WHEN_SHOWN })
        // The same answer with 10 new messages the SDK didn't work out and 5 still undated reads
        // those 15 timelines, not 2,775.
        val mixed = (1..2_775).map { room ->
            when {
                room <= 10 -> check(refreshedUnread = 2, latestEventsLost = true)
                room <= 15 -> check(shownTime = null, shownSnippet = null, refreshedTime = null, refreshedSnippet = null, latestEventsLost = true)
                else -> check(latestEventsLost = true)
            }
        }
        assertEquals(15, mixed.count { it == NewestCheck.NOW })
        assertEquals(2_760, mixed.count { it == NewestCheck.WHEN_SHOWN })
    }

    @Test
    fun whatArrivedWhileTheConnectionWasDownIsGatedTheSameWhenItReturns() {
        // The answer after a dropped connection carries everything that arrived meanwhile, latest
        // events lost or not: unread that rose over a standing-still snippet is read now, a message
        // of one's own from elsewhere waits for its row, and one the SDK did work out is shown as is.
        assertEquals(NewestCheck.NOW, check(refreshedUnread = 4, latestEventsLost = true))
        assertEquals(NewestCheck.WHEN_SHOWN, check(refreshedUnread = 0, latestEventsLost = true))
        assertEquals(NewestCheck.NONE, check(refreshedTime = 90, refreshedUnread = 4, refreshedSnippet = "while you were gone", latestEventsLost = true))
        assertEquals(NewestCheck.NONE, check(refreshedTime = 90, refreshedUnread = 0, refreshedSnippet = "You: sent from the laptop", latestEventsLost = true))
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
