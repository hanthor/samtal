package dev.send.matrix

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The caches behind sealing: the Keystore wrapping key is loaded once and forgotten on sign-out, and a sealed
 * value kept again unchanged is recognised by hash so it is neither resealed nor rewritten.
 */
class SealedCachesTest {
    private fun key(byte: Int): SecretKey = SecretKeySpec(ByteArray(32) { byte.toByte() }, "AES")

    @Test
    fun theWrappingKeyIsLoadedOnceAndAgainAfterItIsForgotten() {
        val cache = CachedWrappingKey()
        var loads = 0
        val first = cache.get { loads++; key(1) }
        assertSame(first, cache.get { loads++; key(2) })
        assertEquals("the Keystore is asked once, not per seal", 1, loads)
        // Sign-out deletes the entry and forgets the handle: the next sign-in loads (or makes) its own key,
        // never seals with the deleted one.
        cache.clear()
        val second = cache.get { loads++; key(2) }
        assertNotSame(first, second)
        assertEquals(2, loads)
        assertSame(second, cache.get { loads++; key(3) })
        assertEquals(2, loads)
    }

    @Test
    fun aFailedLoadIsNotRemembered() {
        val cache = CachedWrappingKey()
        var loads = 0
        try {
            cache.get { loads++; error("the Keystore is not there") }
            fail("the failure is the caller's to see")
        } catch (expected: IllegalStateException) {
            // And not the cache's to keep: the next ask tries the Keystore again.
        }
        assertEquals("AES", cache.get { loads++; key(1) }.algorithm)
        assertEquals(2, loads)
    }

    @Test
    fun concurrentFirstAsksLoadOnceBetweenThem() {
        val cache = CachedWrappingKey()
        var loads = 0
        val threads = 8
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val asks = (1..threads).map {
                pool.submit<SecretKey> {
                    start.await()
                    cache.get {
                        // Slow enough that the asks overlap: two loads racing to make a missing key could
                        // leave ciphertext sealed under a key the other load replaced.
                        synchronized(this) { loads++ }
                        Thread.sleep(50)
                        key(1)
                    }
                }
            }
            start.countDown()
            val keys = asks.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(1, loads)
            keys.forEach { assertSame(keys.first(), it) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun theSameTextAgainIsUnchangedAndAnyOtherIsNot() {
        val texts = SealedTexts()
        assertFalse("nothing kept yet, so nothing is unchanged", texts.unchanged("widget", texts.hash("rows")))
        texts.remember("widget", texts.hash("rows"))
        assertTrue(texts.unchanged("widget", texts.hash("rows")))
        assertFalse(texts.unchanged("widget", texts.hash("other rows")))
        assertFalse("another value's text is its own", texts.unchanged("drafts", texts.hash("rows")))
        texts.remember("widget", texts.hash("other rows"))
        assertTrue(texts.unchanged("widget", texts.hash("other rows")))
        assertFalse("the older text is no longer what is kept", texts.unchanged("widget", texts.hash("rows")))
    }

    @Test
    fun forgettingTheTextsMakesTheSameTextNewAgain() {
        val texts = SealedTexts()
        texts.remember("widget", texts.hash("rows"))
        texts.remember("drafts", texts.hash("a draft"))
        // Sign-out empties the files and forgets what they held: the next sign-in's first save of the same
        // text must be written, not skipped into an empty file.
        texts.clear()
        assertFalse(texts.unchanged("widget", texts.hash("rows")))
        assertFalse(texts.unchanged("drafts", texts.hash("a draft")))
    }
}
