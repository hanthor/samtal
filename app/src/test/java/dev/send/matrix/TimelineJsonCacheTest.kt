package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The event-JSON cache and the gate in front of it: an event's JSON is read once however often its
 * conversation is reopened or converted again, an edit reads it again, the cache stays bounded, and
 * a message whose extras could not show anything never has its JSON read at all.
 */
class TimelineJsonCacheTest {
    private var fetches = 0

    private fun json(body: String, name: String = "Maya") =
        """{"type":"m.room.message","content":{"body":"$body","com.beeper.per_message_profile":{"id":"u1","displayname":"$name"}}}"""

    private fun fingerprint(body: String, edited: Boolean = false) = EditFingerprint(edited, body, null, null)

    @Test
    fun anEventsJsonIsReadOnceAcrossConversions() {
        val cache = LatestJsonCache()
        val first = cache.extras("\$a", fingerprint("hi")) { fetches++; json("hi") }
        val again = cache.extras("\$a", fingerprint("hi")) { fetches++; json("hi") }
        assertEquals("Maya", first.profile?.name)
        assertEquals(first, again)
        assertEquals(1, fetches)
    }

    @Test
    fun anEditReadsTheJsonAgain() {
        val cache = LatestJsonCache()
        cache.extras("\$a", fingerprint("hi")) { fetches++; json("hi") }
        // The words changed, and so did what the bridge added.
        val edited = cache.extras("\$a", fingerprint("hello", edited = true)) { fetches++; json("hello", name = "Bo") }
        assertEquals("Bo", edited.profile?.name)
        assertEquals(2, fetches)
        // The same words under the edited flag alone are still an edit worth re-reading.
        cache.extras("\$a", fingerprint("hello", edited = false)) { fetches++; json("hello") }
        assertEquals(3, fetches)
    }

    @Test
    fun aFailedReadIsNotKept() {
        val cache = LatestJsonCache()
        assertThrowsFetch(cache)
        val read = cache.extras("\$a", fingerprint("hi")) { fetches++; json("hi") }
        assertEquals("Maya", read.profile?.name)
        assertEquals(2, fetches)
    }

    private fun assertThrowsFetch(cache: LatestJsonCache) {
        var thrown = false
        try {
            cache.extras("\$a", fingerprint("hi")) { fetches++; throw IllegalStateException("unreadable") }
        } catch (_: IllegalStateException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun theCacheStaysBoundedAndDropsTheLeastRecentlyUsed() {
        val cache = LatestJsonCache(capacity = 3)
        for (id in listOf("\$a", "\$b", "\$c")) cache.extras(id, fingerprint("hi")) { fetches++; json("hi") }
        // Touching $a makes $b the least recently used.
        cache.extras("\$a", fingerprint("hi")) { fetches++; json("hi") }
        cache.extras("\$d", fingerprint("hi")) { fetches++; json("hi") }
        assertEquals(3, cache.size)
        val before = fetches
        cache.extras("\$a", fingerprint("hi")) { fetches++; json("hi") }
        assertEquals("still kept", before, fetches)
        cache.extras("\$b", fingerprint("hi")) { fetches++; json("hi") }
        assertEquals("pushed out, read again", before + 1, fetches)
    }

    @Test
    fun callMemberChangesShareTheCacheAndItsBound() {
        val cache = LatestJsonCache(capacity = 2)
        val member = """{"type":"org.matrix.msc3401.call.member","sender":"@maya:example.org","state_key":"_@maya:example.org_DEVICE","origin_server_ts":7,"content":{"memberships":[{}]}}"""
        val first = cache.callChange("\$call") { fetches++; member }
        val again = cache.callChange("\$call") { fetches++; member }
        assertEquals(first, again)
        assertEquals(true, first?.joined)
        assertEquals(1, fetches)
        cache.clear()
        assertEquals(0, cache.size)
        cache.callChange("\$call") { fetches++; member }
        assertEquals(2, fetches)
    }

    @Test
    fun aMessageWithNoEventIdYetIsNotKept() {
        val cache = LatestJsonCache()
        cache.extras(null, fingerprint("hi")) { fetches++; json("hi") }
        cache.extras(null, fingerprint("hi")) { fetches++; json("hi") }
        assertEquals(2, fetches)
        assertEquals(0, cache.size)
    }

    @Test
    fun extrasAreOnlyReadWhereTheyCouldShow() {
        // Somebody else's plain words, no bridge: only link previews would be believed, and there
        // is no link for one to sit beside.
        assertFalse(extrasWorthReading(own = false, fromBridge = false, text = "see you at six", links = emptyList()))
        assertFalse(extrasWorthReading(own = false, fromBridge = false, text = "Done. Thanks!", links = emptyList()))
        // A link in the words, or one the message was sent with, keeps its previews.
        assertTrue(extrasWorthReading(own = false, fromBridge = false, text = "look https://example.org/a", links = emptyList()))
        assertTrue(extrasWorthReading(own = false, fromBridge = false, text = "example.org/a", links = emptyList()))
        assertTrue(extrasWorthReading(own = false, fromBridge = false, text = "look", links = listOf(TextLink(0, 4, "https://example.org/a"))))
        // A link that is not a web link gets no preview card.
        assertFalse(extrasWorthReading(own = false, fromBridge = false, text = "look", links = listOf(TextLink(0, 4, "mailto:maya@example.org"))))
        // Own and bridged messages believe everything, link or not.
        assertTrue(extrasWorthReading(own = true, fromBridge = false, text = "hi", links = emptyList()))
        assertTrue(extrasWorthReading(own = false, fromBridge = true, text = "hi", links = emptyList()))
        assertNull(MessageExtras.NONE.profile)
    }
}
