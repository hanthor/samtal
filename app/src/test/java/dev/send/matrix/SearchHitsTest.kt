package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Test

/** The search result mirror and the merge of several accounts' hits, without an index. */
class SearchHitsTest {
    private fun hit(room: String, event: String, at: Long = 0) = MessageHit(room, event, "Maya", "text $event", at)

    @Test
    fun appendedPagesDedupeAgainstWhatWasSeen() {
        val hits = MirroredHits()
        hits.append(listOf(hit("!a", "\$1"), null, hit("!a", "\$2")))
        assertEquals(listOf("\$1", "\$2"), hits.hits.map { it.eventId })
        // The next page repeats one and adds one; only the new one joins.
        hits.append(listOf(hit("!a", "\$2"), hit("!b", "\$3"), null))
        assertEquals(listOf("\$1", "\$2", "\$3"), hits.hits.map { it.eventId })
        assertEquals(3, hits.size)
    }

    @Test
    fun aResetOrAnEditRebuilds() {
        val hits = MirroredHits()
        hits.append(listOf(hit("!a", "\$1"), hit("!a", "\$2")))
        hits.reset(listOf(hit("!a", "\$2"), hit("!a", "\$2"), hit("!a", "\$3")))
        assertEquals(listOf("\$2", "\$3"), hits.hits.map { it.eventId })
        hits.rebuild { it.removeAt(0) }
        assertEquals(listOf("\$2", "\$3"), hits.hits.map { it.eventId })
        hits.rebuild { it.clear() }
        assertEquals(emptyList<MessageHit>(), hits.hits)
    }

    @Test
    fun mergingAccountsKeepsNewestFirstAndBothCopiesOfASharedMessage() {
        val first = MessageSearchState(listOf(hit("!shared", "\$s", 90), hit("!a", "\$a", 50)), complete = true)
        val second = MessageSearchState(listOf(hit("!shared", "\$s", 90), hit("!b", "\$b", 80), hit("!c", "\$c", 10)), complete = true)
        val merged = mergeHits(listOf(FIRST_ACCOUNT to first, "work" to second))
        assertEquals(listOf("\$s", "\$s", "\$b", "\$a", "\$c"), merged.hits.map { it.eventId })
        // The shared message keeps the first account's room; the other's rows are keyed by their account.
        assertEquals("!shared", merged.hits[0].roomId)
        assertEquals("work|!shared", merged.hits[1].roomId)
        assertEquals("work|!b", merged.hits[2].roomId)
    }

    @Test
    fun mergingWaitsForTheSlowestAccount() {
        // The second account has only loaded down to 80, so nothing older than that shows yet.
        val first = MessageSearchState(listOf(hit("!a", "\$a", 90), hit("!a", "\$old", 10)), complete = true)
        val second = MessageSearchState(listOf(hit("!b", "\$b", 80)), complete = false)
        val merged = mergeHits(listOf(FIRST_ACCOUNT to first, "work" to second))
        assertEquals(listOf("\$a", "\$b"), merged.hits.map { it.eventId })
    }
}
