package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uniffi.matrix_sdk_base.EncryptionState

/** The 10WH crypto bundle's pure decisions: what is not asked, what is kept, and what signing out waits for. */
class CryptoSpeedTest {
    @Test
    fun identityChangesAreFollowedOnlyWhereMessagesAreEncrypted() {
        assertEquals(false, identityNoticesWanted(EncryptionState.NOT_ENCRYPTED))
        assertEquals(true, identityNoticesWanted(EncryptionState.ENCRYPTED))
        // A summary that hasn't caught up must not hide a changed identity in an encrypted room.
        assertEquals(true, identityNoticesWanted(EncryptionState.UNKNOWN))
        assertEquals(true, identityNoticesWanted(null))
    }

    @Test
    fun aKeptAnswerIsServedUntilItExpiresOrIsDropped() {
        val cache = ExpiringCache<String, String>(ttlMs = 60_000)
        var fetches = 0
        fun answer(nowMs: Long): String = cache.get("maya", nowMs) ?: "fetched ${++fetches}".also { cache.put("maya", it, nowMs) }

        assertEquals("fetched 1", answer(1_000))
        // Repeat openings inside the window ask nothing again.
        repeat(9) { assertEquals("fetched 1", answer(2_000 + it * 1_000L)) }
        assertEquals(1, fetches)
        // At the expiry it is asked again, not served stale.
        assertEquals("fetched 2", answer(61_000))
        // A relevant change drops it at once, however fresh it is.
        cache.remove("maya")
        assertEquals("fetched 3", answer(62_000))
        cache.clear()
        assertNull(cache.get("maya", 62_000))
        assertNull(cache.get("nobody", 62_000))
    }

    @Test
    fun signingOutWaitsOutABackgroundBackupButOnlyBrieflyOtherwise() {
        assertNull(backupWaitTimeoutMs(backgroundUploadGoing = true))
        assertEquals(30_000L, backupWaitTimeoutMs(backgroundUploadGoing = false))
    }
}
