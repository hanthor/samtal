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
 * Decrypted attachments under [dir], one file per media source. A file in here is taken for complete and never
 * fetched again, so it only appears once everything is written: each download writes to a file of its own and renames
 * it. Those who ask for the same attachment at the same time share one download, which stops with the last of them.
 */
internal class MediaFiles(
    private val dir: File,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private class Download(val result: Deferred<File>) {
        var waiting = 0
    }

    private val downloads = HashMap<File, Download>()

    suspend fun get(sourceJson: String, filename: String, fetch: suspend () -> ByteArray): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(sourceJson.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = dir.resolve("${digest.take(32)}/${safeFileName(filename)}")
        val download = synchronized(this) {
            if (file.isFile && file.length() > 0) return file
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

    private suspend fun publish(bytes: ByteArray, file: File): File {
        val context = currentCoroutineContext()
        val folder = checkNotNull(file.parentFile).apply { mkdirs() }
        val partial = File.createTempFile("media", ".part", folder)
        try {
            partial.writeBytes(bytes)
            // Not after [clear], which would leave a signed-out account's attachment behind.
            synchronized(this) {
                context.ensureActive()
                check(partial.renameTo(file)) { str(R.string.media_could_not_be_cached) }
            }
        } finally {
            partial.delete()
        }
        return file
    }

    /** Stops the downloads and deletes every file (sign-out). */
    fun clear() = synchronized(this) {
        downloads.values.forEach { it.result.cancel() }
        downloads.clear()
        dir.deleteRecursively()
        Unit
    }
}
