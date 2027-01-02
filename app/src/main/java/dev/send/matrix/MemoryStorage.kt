package dev.send.matrix

import android.content.ComponentCallbacks2
import androidx.compose.ui.graphics.ImageBitmap
import java.io.File
import java.time.Duration
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.matrix.rustcomponents.sdk.StoreSizes
import uniffi.matrix_sdk_base.MediaRetentionPolicy

/**
 * The SDK media cache's bounds, at the SDK's own defaults (400 MiB in all, 20 MiB a file, gone
 * after 60 days unaccessed, cleaned up daily). Samtal never set a policy, and the SDK's unset
 * policy caches everything forever: the store lives in `filesDir`, which Android never purges,
 * beside the app's own decrypted-media cache ([MediaFiles], 256 MiB an account). Modelled at five
 * 2 MiB photos a day an account, the SDK store alone grew ~3.7 GiB a year an account with no
 * ceiling; with the policy it is capped at 400 MiB an account, oldest first out at each cleanup.
 * Tuning the numbers down is a product call (it trades instant reopen for disk), so the defaults
 * stand until that call is made.
 */
internal fun sdkMediaRetentionPolicy(): MediaRetentionPolicy = MediaRetentionPolicy(
    maxCacheSize = (400L * 1024 * 1024).toULong(),
    maxFileSize = (20L * 1024 * 1024).toULong(),
    lastAccessExpiry = Duration.ofDays(60),
    cleanupFrequency = Duration.ofDays(1),
)

/** One Developer options line for [sizes]: each store in MiB, or "not known" where the SDK can't say. */
internal fun storeSizesValue(sizes: StoreSizes): String {
    fun mib(bytes: ULong?): String = bytes?.let { "%.1f MiB".format(it.toDouble() / (1024 * 1024)) } ?: "not known"
    return "media ${mib(sizes.mediaStore)}, events ${mib(sizes.eventCacheStore)}, " +
        "state ${mib(sizes.stateStore)}, crypto ${mib(sizes.cryptoStore)}, search ${mib(sizes.searchIndex)}"
}

/**
 * The one decoded wallpaper photo kept, by file, its time and the size it was decoded at. Opening
 * a conversation used to decode the stored photo (up to 2400 px a side, modelled 16.5 MiB for a
 * 1800×2400 photo) afresh every time and drop it on leaving: the same allocation churned per
 * open. Kept once at no more pixels than the display has, it is modelled ~9.9 MiB resident on a
 * 1080×2400 screen and no decode at all on the next open; [forgetDecodedPictures] drops it with
 * the rest under memory pressure or at sign-out.
 */
internal object WallpaperBitmaps {
    private var key: String? = null
    private var bitmap: ImageBitmap? = null

    @Synchronized fun get(key: String): ImageBitmap? = bitmap.takeIf { this.key == key }

    @Synchronized fun put(key: String, bitmap: ImageBitmap) {
        this.key = key
        this.bitmap = bitmap
    }

    @Synchronized fun clear() {
        key = null
        bitmap = null
    }
}

/**
 * [width]×[height] scaled to hold no more pixels than a [displayWidth]×[displayHeight] screen,
 * or itself when it already holds fewer. The backdrop is drawn cropped to fill and softened
 * under the page colour, so pixels beyond the display's own count are decoded, held and then
 * sampled away by the GPU.
 */
internal fun wallpaperDecodeSize(width: Int, height: Int, displayWidth: Int, displayHeight: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0 || displayWidth <= 0 || displayHeight <= 0) return width to height
    val pixels = width.toLong() * height
    val displayPixels = displayWidth.toLong() * displayHeight
    if (pixels <= displayPixels) return width to height
    val scale = sqrt(displayPixels.toDouble() / pixels)
    return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
}

/**
 * Drops every decoded picture the process keeps between screens: media previews (24 MiB),
 * link-preview images (8 MiB), avatars (12 MiB), network marks (2 MiB), staged thumbnails and
 * the wallpaper — modelled up to ~46 MiB plus the wallpaper. At sign-out this is what stops a
 * signed-out account's decrypted previews staying in RAM for the next account (the files already
 * go with [MediaFiles.clear]); the cost is only re-decoding from disk, never a re-download, so
 * nothing a user sees gets slower beyond a decode. With several accounts it also drops the other
 * accounts' previews, which decode again the same way.
 */
internal fun forgetDecodedPictures() {
    MediaBitmapCache.evictAll()
    LinkPreviewBitmapCache.evictAll()
    forgetAvatarBitmaps()
    forgetNetworkPictures()
    forgetStagedThumbnails()
    WallpaperBitmaps.clear()
}

/**
 * Whether [level] from `onTrimMemory` is critical enough to shed decoded pictures. Only the
 * critical levels: shedding earlier would trade the instant scroll-back these caches exist for
 * (a bubble re-decodes from disk, modelled a few ms a picture, where a kept one shows at once)
 * against memory Android is not yet asking for. At [ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL]
 * the process is next in line to be killed, and a re-decode is cheaper than a cold restart.
 */
internal fun shedDecodedPicturesAt(level: Int): Boolean =
    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE

/** How long a staged share with no manifest (the process died mid-copy) may sit before the sweep. */
internal const val ORPHAN_SHARE_MILLIS = 60L * 60 * 1000

/** How long any staging directory may sit untouched before the sweep takes it. */
internal const val STALE_STAGING_MILLIS = 48L * 60 * 60 * 1000

/**
 * Deletes staging directories nothing can still reach, and says how many bytes went. A share
 * staged into `cacheDir/share/<uuid>` whose process died before its manifest was written can
 * never be loaded, and a share, composer tray or outgoing copy untouched for
 * [STALE_STAGING_MILLIS] belongs to a confirmation or tray the process death already took —
 * modelled, one abandoned 100 MiB video share sat in the cache until Android purged the whole
 * directory under storage pressure. Runs at process start, so a directory being staged now is
 * always fresh and never swept; scheduled messages keep their files in `filesDir`, not here.
 */
internal fun sweepOrphanStaging(cacheDir: File, nowMillis: Long): Long {
    var freed = 0L
    for (rootName in listOf("share", "composer", "outgoing")) {
        val root = cacheDir.resolve(rootName)
        for (dir in root.listFiles().orEmpty()) {
            if (!dir.isDirectory) continue
            val files = dir.walk().filter { it.isFile }.toList()
            val newest = files.maxOfOrNull { it.lastModified() } ?: dir.lastModified()
            val orphanShare = rootName == "share" && !dir.resolve("share.json").isFile
            val limit = if (orphanShare) ORPHAN_SHARE_MILLIS else STALE_STAGING_MILLIS
            if (nowMillis - newest <= limit) continue
            val bytes = files.sumOf { it.length() }
            if (dir.deleteRecursively()) freed += bytes
        }
    }
    return freed
}
