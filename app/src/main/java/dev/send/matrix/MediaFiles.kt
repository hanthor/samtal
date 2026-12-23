package dev.send.matrix

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Decrypted attachments, or avatars, under [dir], one file per media source. A file in here is taken for complete and
 * never fetched again, so it only appears once everything is written: each download writes to a file of its own and renames
 * it. Those who ask for the same attachment at the same time share one download, which stops with the last of them.
 * Once the files take more than [maxBytes], those used longest ago go.
 */
internal class MediaFiles(
    private val dir: File,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val maxBytes: Long = Long.MAX_VALUE,
) {
    private class Download(val result: Deferred<File>) {
        var waiting = 0
    }

    private val downloads = HashMap<File, Download>()

    /** What the files take, once counted. */
    private var storedBytes: Long? = null

    suspend fun get(sourceJson: String, filename: String, fetch: suspend () -> ByteArray): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(sourceJson.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = dir.resolve("${digest.take(32)}/${safeFileName(filename)}")
        val download = synchronized(this) {
            if (file.isFile && file.length() > 0) {
                if (maxBytes != Long.MAX_VALUE) file.setLastModified(System.currentTimeMillis())
                return file
            }
            val running = downloads[file]?.takeUnless { it.result.isCompleted }
                ?: Download(scope.async(start = CoroutineStart.LAZY) { publish(fetch(), file) }).also { downloads[file] = it }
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

    /** The picture at [url] (`mxc://`, whose content never changes) as a thumbnail [side] pixels square. */
    suspend fun avatar(url: String, side: Int, fetch: suspend () -> ByteArray): File =
        get("$url@$side", "avatar", fetch)

    private suspend fun publish(bytes: ByteArray, file: File): File {
        val context = currentCoroutineContext()
        val folder = checkNotNull(file.parentFile).apply { mkdirs() }
        val partial = File.createTempFile("media", ".part", folder)
        try {
            partial.writeBytes(bytes)
            // Not after [clear], which would leave a signed-out account's attachment behind.
            synchronized(this) {
                context.ensureActive()
                check(partial.renameTo(file)) { "Media could not be cached." }
                if (maxBytes != Long.MAX_VALUE) trim(file)
            }
        } finally {
            partial.delete()
        }
        return file
    }

    /** Makes room after [added] came in: down to three quarters, so that not every new file has to look through all. */
    private fun trim(added: File) {
        val counted = storedBytes?.plus(added.length())
        storedBytes = counted
        if (counted != null && counted <= maxBytes) return
        val stored = dir.walk().filter { it.isFile && it.extension != "part" }.toList()
        var total = stored.sumOf { it.length() }
        if (total > maxBytes) {
            for ((file, _) in stored.filter { it != added }.map { it to it.lastModified() }.sortedBy { it.second }) {
                if (total <= maxBytes / 4 * 3) break
                val size = file.length()
                if (!file.delete()) continue
                total -= size
                // Only goes when empty: a download may be writing next to it.
                file.parentFile?.delete()
            }
        }
        storedBytes = total
    }

    /** Stops the downloads and deletes every file (sign-out). */
    fun clear() = synchronized(this) {
        downloads.values.forEach { it.result.cancel() }
        downloads.clear()
        storedBytes = null
        dir.deleteRecursively()
        Unit
    }
}
