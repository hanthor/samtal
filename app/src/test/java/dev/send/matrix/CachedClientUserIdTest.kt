package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The account's user ID is asked of the SDK once per client, never remembered from another client or from a failure. */
class CachedClientUserIdTest {
    @Test
    fun askedOncePerClientAndAgainForANewOne() {
        val cache = CachedClientUserId<Any>()
        val first = Any()
        val second = Any()
        var asks = 0
        assertEquals("@a:send.test", cache.of(first) { asks++; "@a:send.test" })
        assertEquals("@a:send.test", cache.of(first) { asks++; "@other:send.test" })
        assertEquals("the same client is not asked again", 1, asks)
        assertEquals("@b:send.test", cache.of(second) { asks++; "@b:send.test" })
        assertEquals(2, asks)
        // Back to the first client: its answer was replaced, so it is asked again rather than given the second's.
        assertEquals("@a:send.test", cache.of(first) { asks++; "@a:send.test" })
        assertEquals(3, asks)
    }

    @Test
    fun aFailedAskIsNotRemembered() {
        val cache = CachedClientUserId<Any>()
        val client = Any()
        var asks = 0
        assertNull(cache.of(client) { asks++; null })
        assertEquals("@a:send.test", cache.of(client) { asks++; "@a:send.test" })
        assertEquals("a closing client's silence is not kept as its answer", 2, asks)
        assertEquals("@a:send.test", cache.of(client) { asks++; null })
        assertEquals(2, asks)
    }
}
