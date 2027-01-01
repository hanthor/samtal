package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sign-in server field accepts a URL, a server name or a Matrix ID; these helpers sort out which. */
class HomeserverDiscoveryTest {
    @Test
    fun matrixIdYieldsItsServerName() {
        assertEquals("reilly.asia", serverNameFromMxid("@james:reilly.asia"))
        assertEquals("reilly.asia", serverNameFromMxid("  @james:reilly.asia \n"))
    }

    @Test
    fun matrixIdKeepsThePortOfItsServerName() {
        assertEquals("reilly.asia:8448", serverNameFromMxid("@james:reilly.asia:8448"))
    }

    @Test
    fun matrixIdWithoutTheSigilStillCounts() {
        assertEquals("reilly.asia", serverNameFromMxid("james:reilly.asia"))
    }

    @Test
    fun malformedMatrixIdsAreRejected() {
        assertNull("no server part", serverNameFromMxid("@james"))
        assertNull("empty server part", serverNameFromMxid("@james:"))
        assertNull("empty localpart", serverNameFromMxid("@:reilly.asia"))
        assertNull("whitespace in server", serverNameFromMxid("@james:reilly .asia"))
        assertNull("path in server", serverNameFromMxid("@james:reilly.asia/path"))
        assertNull("blank", serverNameFromMxid("   "))
    }

    @Test
    fun serverNamesAndUrlsAreNotMatrixIds() {
        assertNull(serverNameFromMxid("reilly.asia"))
        assertNull(serverNameFromMxid("https://matrix.example.org"))
        assertNull(serverNameFromMxid("https://matrix.example.org:8448"))
        assertNull(serverNameFromMxid("matrix.example.org:8448/path"))
    }

    @Test
    fun hostAndPortIsNotReadAsUserAndServer() {
        assertNull("numeric port", serverNameFromMxid("reilly.asia:8448"))
        assertNull("dotless host", serverNameFromMxid("localhost:8008"))
        assertNull("dotless suffix", serverNameFromMxid("james:localhost"))
    }

    @Test
    fun serverNameValidationRejectsSeparatorsAndWhitespace() {
        assertTrue("reilly.asia".isValidServerName())
        assertTrue("reilly.asia:8448".isValidServerName())
        assertFalse("".isValidServerName())
        for (bad in listOf("a b", "a\tb", "a/b", "a?b", "a#b", "a@b")) {
            assertFalse("'$bad' should be invalid", bad.isValidServerName())
        }
    }

    @Test
    fun typedServerWinsOverTheUsername() {
        assertEquals("matrix.example.org", effectiveServerInput("  matrix.example.org ", "@james:reilly.asia"))
    }

    @Test
    fun blankServerFallsBackToTheMatrixIdInTheUsername() {
        assertEquals("reilly.asia", effectiveServerInput("", "@james:reilly.asia"))
        assertEquals("reilly.asia", effectiveServerInput("   ", "@james:reilly.asia"))
    }

    @Test
    fun blankServerAndPlainUsernameLeaveNothingToConnectTo() {
        assertEquals("", effectiveServerInput("", "james"))
        assertEquals("", effectiveServerInput("", ""))
    }

    @Test
    fun aServerHasToBeNamedBeforeItIsAsked() {
        for (enough in listOf("@james:reilly.asia", "james:reilly.asia", "reilly.asia", " reilly.asia:8448 ", "localhost:8008", "https://matrix.example.org", "http://10.0.2.2:8008")) {
            assertTrue("'$enough' names a server", namesServer(enough))
        }
        for (little in listOf("", "james", "@james", "@james:", "you@mail.example.org", "two words.org")) {
            assertFalse("'$little' names none", namesServer(little))
        }
    }

    @Test
    fun discoveryIsReusedOnlyForTheExactInputAndOnlyBriefly() {
        val cache = DiscoveryCache()
        val ways = SignInWays(browser = true, password = true, qr = true)
        cache.put("reilly.asia", "https://matrix.reilly.asia", ways = ways, browser = BrowserSignIn.OAuth, nowMillis = 1_000)
        assertEquals(ways, cache.get("reilly.asia", 1_000)?.ways)
        assertEquals(BrowserSignIn.OAuth, cache.get("reilly.asia", 1_000)?.browser)
        // A different spelling is a different server until it has been asked itself.
        assertNull(cache.get("Reilly.asia", 1_000))
        assertNull(cache.get("@james:reilly.asia", 1_000))
        assertNull(cache.get(" reilly.asia", 1_000))
        // Five minutes from when it was stored, and a hit does not extend it.
        assertEquals(ways, cache.get("reilly.asia", 1_000 + DISCOVERY_CACHE_MILLIS - 1)?.ways)
        assertNull(cache.get("reilly.asia", 1_000 + DISCOVERY_CACHE_MILLIS))
    }

    @Test
    fun discoveryPartsFillInWithoutLosingWhatWasReadBefore() {
        val cache = DiscoveryCache()
        val ways = SignInWays(browser = true, password = false, qr = false)
        // Resolving the address alone knows neither the ways nor the browser sign-in.
        cache.put("example.org", "https://matrix.example.org", nowMillis = 0)
        assertNull(cache.get("example.org", 0)?.ways)
        assertNull(cache.get("example.org", 0)?.browser)
        cache.put("example.org", "https://matrix.example.org", ways = ways, browser = BrowserSignIn.Sso, nowMillis = 10)
        // Browser sign-in re-storing only its part keeps the ways read before it.
        cache.put("example.org", "https://matrix.example.org", browser = BrowserSignIn.Sso, nowMillis = 20)
        assertEquals(ways, cache.get("example.org", 20)?.ways)
        // A different address for the same input starts over: the old ways were another server's.
        cache.put("example.org", "https://elsewhere.example.org", nowMillis = 30)
        assertNull(cache.get("example.org", 30)?.ways)
        assertNull(cache.get("example.org", 30)?.browser)
    }

    @Test
    fun aFailedSignInDropsTheCachedDiscovery() {
        val cache = DiscoveryCache()
        cache.put("example.org", "https://matrix.example.org", nowMillis = 0)
        cache.invalidate("example.org")
        assertNull(cache.get("example.org", 0))
    }

    @Test
    fun whoIsSigningInComesOutOfTheMatrixId() {
        assertEquals("@james:reilly.asia", typedMxid(" james:reilly.asia "))
        assertEquals("@james:reilly.asia", typedMxid("@james:reilly.asia"))
        assertNull(typedMxid("reilly.asia"))
        assertNull(typedMxid("http://10.0.2.2:8008"))
    }
}
