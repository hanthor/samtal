package dev.send.matrix

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Decrypted attachments under [dir], one file per media source. A file in here is taken for complete and never
 * fetched again while it is here, so it only appears once everything is written: each download fills a partial
 * file of its own — never a whole-file `ByteArray`, however large the attachment — and renames it. Those who ask
 * for the same attachment at the same time share one download, which stops with the last of them.
 *
 * The cache is bounded to [maxBytes]: past that, the least recently used files go (a hit touches its file, at
 * most every half of [graceMillis]), and asking for one again fetches it again. Without a bound every photo,
 * video, voice clip and file ever opened stayed decrypted on disk until sign-out — gigabytes over months, until
 * Android purged the whole cache directory under storage pressure, staged composer and share copies included.
 * A file used within [graceMillis] is never evicted, so one being played, viewed or handed to another app is
 * not deleted under it; the bound is soft while a burst of new downloads is inside that grace. Because a hit
 * inside the touch throttle leaves the file's time where it was, eviction waits [graceMillis] plus that throttle
 * after the time on the file: a file last used just inside the throttle is still a full grace old by then.
 */
internal class MediaFiles(
    private val dir: File,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val maxBytes: Long = MAX_BYTES,
    private val graceMillis: Long = GRACE_MILLIS,
) {
    private class Download(val result: Deferred<File>) {
        var waiting = 0
    }

    private val downloads = HashMap<File, Download>()

    /** Partial files a download is filling now, guarded by synchronized(this) like [downloads]. */
    private val activePartials = HashSet<File>()

    // Trimming state, guarded by synchronized(this) like [downloads]. A scan stats every cached file
    // (thousands, once previews accumulate), so it runs in the background and only when enough has been
    // published since the last one, or long enough has passed for grace-held files to become evictable.
    private var trimming = false
    private var trimmedOnce = false
    private var lastTrimAt = 0L
    private var publishedSinceTrim = 0L
    private var generation = 0

    /** The trim running now, so its ending cannot settle the state of a trim started after it. */
    private var activeTrim = 0L
    private var activeTrimGeneration = 0
    private var nextTrim = 0L

    /** A use since [clear] asked for a trim while the trim from before it was still running. */
    private var trimOwed = false

    /** A hit touches its file only once it is this old, so a grid of hits is not a write per tile. */
    private val touchAfterMillis = graceMillis / 2

    /** A file is evictable once its time is this old: a full [graceMillis] after its last use, touched or not. */
    private val evictAfterMillis = graceMillis + touchAfterMillis

    /** The cached file for [sourceJson], fetched into a partial file by [fetch] when it isn't there yet. */
    suspend fun get(sourceJson: String, filename: String, fetch: suspend (partial: File) -> Unit): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(sourceJson.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = dir.resolve("${digest.take(32)}/${safeFileName(filename)}")
        val download = synchronized(this) {
            if (file.isFile && file.length() > 0) {
                // Mark it used, so eviction takes files nobody has opened lately first. Throttled: a hit
                // while scrolling a media grid must not become a filesystem write per tile. Inside the lock,
                // so a trim deciding under the same lock cannot delete a file just handed out.
                val now = System.currentTimeMillis()
                if (now - file.lastModified() > touchAfterMillis) file.setLastModified(now)
                maybeTrimLocked(0)
                return file
            }
            val running = downloads[file]?.takeUnless { it.result.isCompleted }
                ?: Download(scope.async(start = CoroutineStart.LAZY) { publish(fetch, file) }).also { downloads[file] = it }
            running.also { it.waiting += 1 }
        }
        try {
            return download.result.await()
        } finally {
            synchronized(this) {
                download.waiting -= 1
                if (download.waiting == 0) {
                    download.result.cancel()
                    if (downloads[file] === download) downloads.remove(file)
                }
            }
        }
    }

    private suspend fun publish(fetch: suspend (partial: File) -> Unit, file: File): File {
        val context = currentCoroutineContext()
        val folder = checkNotNull(file.parentFile)
        // Making the folder and the partial under the lock a trim removes an emptied folder under: a trim
        // cannot take the folder away between the two and leave this download with nowhere to write, and
        // once the partial is there and known, a trim spares it however long the download takes.
        val partial = synchronized(this) {
            folder.mkdirs()
            File.createTempFile("media", ".part", folder).also { activePartials += it }
        }
        try {
            // The fetch creates the partial itself (the SDK persists its download onto it), so the
            // empty file reserved above goes first; its random name is what keeps writers apart.
            partial.delete()
            try {
                fetch(partial)
            } catch (failure: Exception) {
                // A fetch that failed because [clear] deleted its folder under it is a cancellation.
                context.ensureActive()
                throw failure
            }
            check(partial.isFile) { str(R.string.media_could_not_be_cached) }
            // Not after [clear], which would leave a signed-out account's attachment behind.
            synchronized(this) {
                context.ensureActive()
                check(partial.renameTo(file)) { str(R.string.media_could_not_be_cached) }
            }
        } finally {
            partial.delete()
            synchronized(this) { activePartials -= partial }
        }
        synchronized(this) { maybeTrimLocked(file.length()) }
        return file
    }

    /** Stops the downloads and deletes every file (sign-out). */
    fun clear() = synchronized(this) {
        downloads.values.forEach { it.result.cancel() }
        downloads.clear()
        // A trim already scanning must not act on (or account for) the next account's files, and its ending
        // must not settle this cache as trimmed: the next account's first use still owes a trim, which
        // [trimOwed] carries past the stale trim if that use comes while it is still running.
        generation += 1
        trimmedOnce = false
        lastTrimAt = 0
        publishedSinceTrim = 0
        trimOwed = false
        dir.deleteRecursively()
        Unit
    }

    /**
     * Schedules a background [trim] when one is due: the first use of this cache (it may hold more than
     * [maxBytes] from before the bound existed), [TRIM_AFTER_BYTES] published since the last trim, or
     * [TRIM_INTERVAL_MILLIS] passed since it. Called with the lock held; the scan itself never runs here.
     */
    private fun maybeTrimLocked(publishedBytes: Long) {
        publishedSinceTrim += publishedBytes
        if (trimming) {
            // The running trim is from before a [clear] and will not settle this account's cache; the trim
            // this use is owed starts when that one ends, rather than at the next publish or interval.
            if (activeTrimGeneration != generation) trimOwed = true
            return
        }
        val now = System.currentTimeMillis()
        if (trimmedOnce && publishedSinceTrim < minOf(TRIM_AFTER_BYTES, maxBytes) && now - lastTrimAt < TRIM_INTERVAL_MILLIS) return
        trimming = true
        trimOwed = false
        publishedSinceTrim = 0
        val trimGeneration = generation
        val trim = ++nextTrim
        activeTrim = trim
        activeTrimGeneration = trimGeneration
        // Trimming is housekeeping beside the caller's file: neither starting it nor its failing may fail
        // the hit or download that asked, and a trim that never starts must not leave [trimming] set.
        val job = try {
            scope.launch {
                try {
                    trim(trimGeneration)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    logTrimFailure("The media cache could not be trimmed", failure)
                }
            }
        } catch (failure: Exception) {
            trimming = false
            activeTrim = 0
            logTrimFailure("The media cache trim could not be started", failure)
            return
        }
        job.invokeOnCompletion {
            synchronized(this@MediaFiles) {
                if (activeTrim != trim) return@synchronized
                trimming = false
                activeTrim = 0
                if (trimGeneration == generation) {
                    // Settled even where the trim failed: the interval and publish thresholds above are
                    // the backoff, so a failing scan is not retried on every hit.
                    trimmedOnce = true
                    trimOwed = false
                    lastTrimAt = System.currentTimeMillis()
                } else if (trimOwed) {
                    maybeTrimLocked(0)
                }
            }
        }
    }

    /**
     * Deletes least recently used files until the cache is within [maxBytes], sparing anything used within
     * [graceMillis], anything being downloaded, and the partial a download is filling however long it takes.
     * Stale partials from a killed process count towards the bound and go the same way. Internal so tests can
     * trim without waiting for the schedule above.
     */
    internal fun trim(trimGeneration: Int = synchronized(this) { generation }) {
        if (synchronized(this) { generation != trimGeneration }) return
        // Length and last use are read once here, not again per comparison while sorting.
        val files = dir.walk().filter { it.isFile }.map { Triple(it, it.length(), it.lastModified()) }.toList()
        // A [clear] during the scan makes the list another account's business, recreated paths included.
        if (synchronized(this) { generation != trimGeneration }) return
        var total = files.sumOf { it.second }
        if (total <= maxBytes) return
        for ((file, length, _) in files.sortedBy { it.third }) {
            if (total <= maxBytes) break
            synchronized(this) {
                if (generation != trimGeneration) return
                // Re-check under the lock: a hit since the scan touched the file, and a download of it
                // (or into it, for a partial) may have started; either keeps it.
                if (!file.isFile) {
                    total -= length
                } else if (file !in downloads && file !in activePartials &&
                    System.currentTimeMillis() - file.lastModified() > evictAfterMillis && file.delete()
                ) {
                    total -= length
                    // Under the same lock [publish] makes its folder and partial under, so an emptied
                    // folder is not taken from a download about to write into it. A folder with anything
                    // in it refuses to delete, which is the other half of that safety.
                    file.parentFile?.takeIf { it != dir && it.list()?.isEmpty() == true }?.delete()
                }
            }
        }
    }

    /** Housekeeping failing, logging included, must not fail the caller whose file asked for it. */
    private fun logTrimFailure(message: String, failure: Exception) {
        runCatching { android.util.Log.w("MediaFiles", message, failure) }
    }

    private companion object {
        /** Per account: thousands of previews, or a few dozen photos and short videos, and no more. */
        const val MAX_BYTES = 256L * 1024 * 1024
        const val GRACE_MILLIS = 60L * 60 * 1000
        const val TRIM_AFTER_BYTES = 64L * 1024 * 1024
        const val TRIM_INTERVAL_MILLIS = 10L * 60 * 1000
    }
}

/**
 * An attachment downloaded straight to [dest] by [fetchFile], which persists the SDK's downloaded
 * file onto [dest] and says whether that worked. Persisting is the one step the old whole-file
 * download did not have, so if it fails — or claims success and leaves nothing there — the
 * attachment is fetched the old way, as bytes from [fetchBytes], rather than not at all. A download
 * that itself fails, or a caller that leaves, is not retried that way: the old way would meet the
 * same server, network, or cancellation, only with the whole file in the heap.
 */
internal suspend fun downloadTo(
    dest: File,
    fetchFile: suspend (dest: File) -> Boolean,
    fetchBytes: suspend () -> ByteArray,
    onFallback: () -> Unit = {},
) {
    // A persist is a rename onto [dest], which need not replace a file already there; [dest] is a
    // partial of the caller's own, so nothing of anyone's is lost by clearing it first.
    dest.delete()
    val persisted = try {
        fetchFile(dest)
    } catch (failure: Exception) {
        dest.delete()
        throw failure
    }
    if (persisted && dest.isFile) return
    dest.delete()
    onFallback()
    try {
        dest.writeBytes(fetchBytes())
    } catch (failure: Exception) {
        dest.delete()
        throw failure
    }
}

/**
 * Copies a media file's bytes to [out] through a buffer sized for one: the 8 KB default of
 * [InputStream.copyTo] turns a 200 MB video into some 25,000 read/write pairs, each a syscall
 * (and, from another app's provider, a pipe wakeup). Measured on a desktop filesystem as a
 * proxy: 200 MB copied in 242 ms through 8 KB and 110 ms through 256 KB, and twenty 5 MB
 * photos in 107 ms and 48 ms — the same bytes, a quarter of the calls at 64 KB and up.
 */
internal fun InputStream.copyLargeTo(out: OutputStream): Long = copyTo(out, MEDIA_COPY_BUFFER_BYTES)

internal const val MEDIA_COPY_BUFFER_BYTES = 256 * 1024

/**
 * [transform] over every item, at most [atOnce] of them running together, as one [Deferred]
 * per item in the items' own order. Awaiting them in order therefore gives the order the
 * sequential loop produced, however they finished — staging twenty picked photos one after
 * another paid each provider's open-and-copy latency in full before the next began, and
 * sending a share of twenty did the same with each photo's decode, thumbnail and upload,
 * where the composer already sends its tray's files together. The bound is what keeps that
 * from becoming twenty decoded photos and twenty uploads at once.
 */
internal fun <T, R> CoroutineScope.asyncBounded(
    items: List<T>,
    atOnce: Int,
    transform: suspend (T) -> R,
): List<Deferred<R>> {
    val few = Semaphore(atOnce)
    return items.map { item -> async { few.withPermit { transform(item) } } }
}
