package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerceivedSpeedTest {
    private fun load(
        published: Boolean = true,
        loaded: Int = 0,
        roomsOnServer: Int? = null,
        spaces: Int = 0,
        running: Boolean = true,
        failed: Boolean = false,
        settled: Boolean = false,
    ) = conversationListLoad(published, loaded, roomsOnServer, spaces, pageSize = 200, running, failed, settled)

    @Test
    fun beforeAnythingArrivesTheListIsLoadingNotEmpty() {
        assertEquals(ConversationListLoad.Loading, load(published = false, running = false))
        assertEquals(ConversationListLoad.Loading, load(published = false, loaded = 0))
        // Published empty before sync runs is still not a true empty.
        assertEquals(ConversationListLoad.Loading, load(loaded = 0, running = false))
    }

    @Test
    fun aSmallListIsReadyOnceSyncRuns() {
        assertEquals(ConversationListLoad.Ready, load(loaded = 0))
        assertEquals(ConversationListLoad.Ready, load(loaded = 42))
        assertEquals(ConversationListLoad.Partial, load(loaded = 42, running = false))
    }

    @Test
    fun aLargeListIsPartialUntilTheServerCountIsHere() {
        // First page of a large account, count not yet said.
        assertEquals(ConversationListLoad.Partial, load(loaded = 200))
        // Count said, most still arriving: the silently incomplete list this replaces.
        assertEquals(ConversationListLoad.Partial, load(loaded = 200, roomsOnServer = 2_777))
        assertEquals(ConversationListLoad.Ready, load(loaded = 2_777, roomsOnServer = 2_777))
        // Spaces are in the server count but not in the list.
        assertEquals(ConversationListLoad.Ready, load(loaded = 2_700, roomsOnServer = 2_777, spaces = 77))
        assertEquals(ConversationListLoad.Partial, load(loaded = 2_700, roomsOnServer = 2_777, spaces = 10))
    }

    @Test
    fun settlingAndFailureEndTheWait() {
        assertEquals(ConversationListLoad.Ready, load(loaded = 200, roomsOnServer = 2_777, settled = true))
        assertEquals(ConversationListLoad.Ready, load(published = false, failed = true))
        assertEquals(ConversationListLoad.Ready, load(loaded = 0, running = false, failed = true))
    }

    @Test
    fun theMergedListClaimsOnlyItsLeastReadyAccount() {
        assertEquals(ConversationListLoad.Ready, worstListLoad(emptyList()))
        assertEquals(
            ConversationListLoad.Partial,
            worstListLoad(listOf(ConversationListLoad.Ready, ConversationListLoad.Partial)),
        )
        assertEquals(
            ConversationListLoad.Loading,
            worstListLoad(listOf(ConversationListLoad.Partial, ConversationListLoad.Loading, ConversationListLoad.Ready)),
        )
    }

    @Test
    fun searchSaysSearchingUntilItHasActuallySearched() {
        // Typed, debounce/index still between typing and issuing: not no results.
        assertTrue(searchStillSearching("hello", issuedQuery = "", messageLoading = false, ConversationListLoad.Ready))
        assertTrue(searchStillSearching("hello", issuedQuery = "hell", messageLoading = false, ConversationListLoad.Ready))
        // Issued and loading.
        assertTrue(searchStillSearching("hello", issuedQuery = "hello", messageLoading = true, ConversationListLoad.Ready))
        // Issued and done: no results may be said.
        assertFalse(searchStillSearching("hello", issuedQuery = "hello", messageLoading = false, ConversationListLoad.Ready))
        // The list itself is still arriving, so a name match may not be here yet.
        assertTrue(searchStillSearching("", issuedQuery = "", messageLoading = false, ConversationListLoad.Partial))
        assertTrue(searchStillSearching("hello", issuedQuery = "hello", messageLoading = false, ConversationListLoad.Loading))
    }

    @Test
    fun aFailedSendGivesTheTextBack() {
        assertEquals("hello", draftAfterFailedSend("", "hello"))
        assertEquals("hello", draftAfterFailedSend("  ", "hello"))
        assertEquals("hello\nnext one", draftAfterFailedSend("next one", "hello"))
    }

    @Test
    fun openTimingsSplitTheWaitAtTheScreenChange() {
        var now = 1_000L
        val timings = OpenTimings { now }
        timings.tap("!a:example.org")
        now = 1_450L
        assertEquals("10WH perceived: open tapToShownMs=450", timings.shown("!a:example.org"))
        // Shown once; another room's open says nothing.
        assertNull(timings.shown("!a:example.org"))
        assertNull(timings.firstMessages("!b:example.org", 20))
        now = 1_700L
        assertEquals(
            "10WH perceived: open tapToFirstDiffMs=700 shownToFirstDiffMs=250 messages=20",
            timings.firstMessages("!a:example.org", 20),
        )
        assertNull(timings.firstMessages("!a:example.org", 21))
        // A newer tap replaces the older wait, as the opener does.
        timings.tap("!b:example.org")
        assertNull(timings.shown("!a:example.org"))
        now = 1_800L
        assertEquals("10WH perceived: open tapToShownMs=100", timings.shown("!b:example.org"))
        // An empty conversation has no first diff to log.
        assertNull(timings.firstMessages("!b:example.org", 0))
    }
}
