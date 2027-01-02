package dev.send.matrix

import android.content.ComponentCallbacks2
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.matrix.rustcomponents.sdk.StoreSizes

/** The memory/storage bounds: SDK media retention, store sizes, picture shedding, staging sweep. */
class MemoryStorageTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun theSdkMediaCacheIsBoundedAtTheSdkDefaults() {
        val policy = sdkMediaRetentionPolicy()
        assertEquals((400L * 1024 * 1024).toULong(), policy.maxCacheSize)
        assertEquals((20L * 1024 * 1024).toULong(), policy.maxFileSize)
        assertEquals(Duration.ofDays(60), policy.lastAccessExpiry)
        assertEquals(Duration.ofDays(1), policy.cleanupFrequency)
    }

    @Test
    fun storeSizesAreSaidInMibWithUnknownsNamed() {
        val sizes = StoreSizes(
            cryptoStore = (2L * 1024 * 1024).toULong(),
            stateStore = (512L * 1024).toULong(),
            eventCacheStore = null,
            mediaStore = (400L * 1024 * 1024).toULong(),
            searchIndex = 0uL,
        )
        assertEquals(
            "media 400.0 MiB, events not known, state 0.5 MiB, crypto 2.0 MiB, search 0.0 MiB",
            storeSizesValue(sizes),
        )
    }

    @Test
    fun decodedPicturesAreShedOnlyAtCriticalLevels() {
        assertFalse(shedDecodedPicturesAt(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertFalse(shedDecodedPicturesAt(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertFalse(shedDecodedPicturesAt(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(shedDecodedPicturesAt(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertFalse(shedDecodedPicturesAt(ComponentCallbacks2.TRIM_MEMORY_MODERATE))
        assertTrue(shedDecodedPicturesAt(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertTrue(shedDecodedPicturesAt(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }

    @Test
    fun aWallpaperDecodesToNoMorePixelsThanTheDisplay() {
        // The stored photo at its largest, on a 1080x2400 screen: 1800x2400 holds 4.32 Mpx,
        // the display 2.59 Mpx, so the decode holds the display's count and no more.
        val (width, height) = wallpaperDecodeSize(1800, 2400, 1080, 2400)
        assertTrue(width.toLong() * height <= 1080L * 2400)
        assertEquals(1395, width)
        assertEquals(1860, height)
        // Already smaller than the display: itself, never upscaled.
        assertEquals(800 to 600, wallpaperDecodeSize(800, 600, 1080, 2400))
        assertEquals(0 to 600, wallpaperDecodeSize(0, 600, 1080, 2400))
    }

    private fun staged(root: String, id: String, bytes: Int, ageMillis: Long, manifest: Boolean = false): File {
        val dir = folder.root.resolve("$root/$id").apply { mkdirs() }
        val file = dir.resolve("0/video.mp4").apply { parentFile?.mkdirs(); writeBytes(ByteArray(bytes)) }
        val then = NOW - ageMillis
        file.setLastModified(then)
        if (manifest) dir.resolve("share.json").apply { writeText("{}"); setLastModified(then) }
        dir.setLastModified(then)
        return dir
    }

    @Test
    fun orphanStagingIsSweptAndLiveStagingIsLeft() {
        val hour = 60L * 60 * 1000
        // Died mid-share: no manifest, two hours old. Gone, bytes counted.
        val orphan = staged("share", "orphan", 100_000, ageMillis = 2 * hour)
        // Mid-share right now: no manifest yet, but fresh. Kept.
        val staging = staged("share", "staging", 100_000, ageMillis = 60_000)
        // A staged share awaiting confirmation since yesterday: kept inside the stale limit.
        val waiting = staged("share", "waiting", 100_000, ageMillis = 24 * hour, manifest = true)
        // The same share three days on: the confirmation is long gone with its process.
        val abandoned = staged("share", "abandoned", 100_000, ageMillis = 72 * hour, manifest = true)
        // Composer and outgoing copies follow the stale limit too.
        val tray = staged("composer", "tray", 50_000, ageMillis = 72 * hour)
        val sending = staged("outgoing", "sending", 50_000, ageMillis = 60_000)
        // The bounded media cache is not staging and is never swept here.
        val media = staged("media", "kept", 50_000, ageMillis = 30L * 24 * hour)

        val freed = sweepOrphanStaging(folder.root, NOW)

        assertFalse(orphan.exists())
        assertTrue(staging.exists())
        assertTrue(waiting.exists())
        assertFalse(abandoned.exists())
        assertFalse(tray.exists())
        assertTrue(sending.exists())
        assertTrue(media.exists())
        // The abandoned share's manifest goes with it and counts in the bytes.
        assertEquals(100_000L + 100_002L + 50_000L, freed)
    }

    @Test
    fun aBoundedCacheCanBeForgottenWhole() {
        val kept = ByteBoundedCache<Int>(maxBytes = 100, maxCount = 96) { it.toLong() }
        kept.put("a", 40)
        kept.put("b", 40)
        kept.clear()
        assertEquals(0, kept.size)
        assertEquals(0L, kept.bytesKept)
        assertEquals(null, kept.get("a"))
        // And it works again afterwards, as the next account's pictures need.
        kept.put("c", 10)
        assertEquals(10, kept.get("c"))
    }

    @Test
    fun anExpiringCacheBoundedByCountDropsTheStalest() {
        val kept = ExpiringCache<String, Int>(ttlMs = 60_000, maxEntries = 2)
        kept.put("a", 1, nowMs = 0)
        kept.put("b", 2, nowMs = 1)
        kept.put("c", 3, nowMs = 2)
        assertEquals(null, kept.get("a", nowMs = 3))
        assertEquals(2, kept.get("b", nowMs = 3))
        assertEquals(3, kept.get("c", nowMs = 3))
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
    }
}
