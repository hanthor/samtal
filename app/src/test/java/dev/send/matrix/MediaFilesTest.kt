package dev.send.matrix

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The attachment cache with a stand-in for the download. */
class MediaFilesTest {
    @get:Rule val folder = TemporaryFolder()

    private val dir by lazy { folder.root.resolve("media") }
    private val files by lazy { MediaFiles(dir) }
    private val photo = ByteArray(300_000) { (it % 251).toByte() }

    private fun run(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000, block) }
    private fun leftovers(): List<File> = dir.walk().filter { it.isFile && it.extension == "part" }.toList()

    @Test
    fun callersAtTheSameTimeShareOneDownload() = run {
        val fetches = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        val callers = List(8) {
            async(start = CoroutineStart.UNDISPATCHED) { files.get("source", "photo.jpg") { fetches.incrementAndGet(); release.await(); it.writeBytes(photo) } }
        }
        release.complete(Unit)
        val results = callers.awaitAll()
        assertEquals(1, fetches.get())
        assertEquals(1, results.toSet().size)
        assertArrayEquals(photo, results.first().readBytes())
        assertEquals(emptyList<File>(), leftovers())
        // From then on it comes from the cache.
        assertArrayEquals(photo, files.get("source", "photo.jpg") { error("fetched again") }.readBytes())
    }

    @Test
    fun aWriterNeverTouchesAnothersFile() = run {
        // Two caches over one folder stand for writers that know nothing of each other.
        val other = MediaFiles(dir)
        repeat(20) { round ->
            val release = CompletableDeferred<Unit>()
            val callers = listOf(files, other).map { cache -> async(Dispatchers.IO) { cache.get("source $round", "photo.jpg") { release.await(); it.writeBytes(photo) } } }
            release.complete(Unit)
            callers.awaitAll().forEach { assertArrayEquals(photo, it.readBytes()) }
        }
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test
    fun oneCallerLeavingDoesNotStopTheOthers() = run {
        val release = CompletableDeferred<Unit>()
        val leaving = launch(start = CoroutineStart.UNDISPATCHED) { files.get("source", "photo.jpg") { release.await(); it.writeBytes(photo) } }
        val staying = async(start = CoroutineStart.UNDISPATCHED) { files.get("source", "photo.jpg") { error("a second download") } }
        leaving.cancelAndJoin()
        release.complete(Unit)
        assertArrayEquals(photo, staying.await().readBytes())
    }

    @Test
    fun theDownloadStopsWithTheLastCallerAndCanStartAgain() = run {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val caller = launch { files.get("source", "photo.jpg") { started.complete(Unit); try { awaitCancellation() } finally { stopped.complete(Unit) } } }
        started.await()
        caller.cancelAndJoin()
        stopped.await()
        assertArrayEquals(photo, files.get("source", "photo.jpg") { it.writeBytes(photo) }.readBytes())
    }

    @Test
    fun aFailedDownloadLeavesNothingAndIsTriedAgain() = run {
        val failure = runCatching { files.get("source", "photo.jpg") { error("offline") } }.exceptionOrNull()
        assertEquals("offline", failure?.message)
        assertFalse(dir.walk().any { it.isFile })
        assertArrayEquals(photo, files.get("source", "photo.jpg") { it.writeBytes(photo) }.readBytes())
    }

    @Test
    fun nothingAppearsAfterClearing() = run {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val caller = async(Dispatchers.IO) {
            runCatching {
                files.get("source", "photo.jpg") {
                    started.complete(Unit)
                    // A download that doesn't notice that it was cancelled.
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { release.await() }
                    it.writeBytes(photo)
                }
            }
        }
        started.await()
        files.clear()
        release.complete(Unit)
        assertTrue(caller.await().exceptionOrNull() is CancellationException)
        kotlinx.coroutines.delay(200)
        assertFalse(dir.walk().any { it.isFile })
    }

    @Test
    fun differentSourcesWithOneNameAreDifferentFiles() = run {
        val first = files.get("one", "image.png") { it.writeBytes(byteArrayOf(1)) }
        val second = files.get("two", "image.png") { it.writeBytes(byteArrayOf(2)) }
        assertNotEquals(first, second)
        assertArrayEquals(byteArrayOf(1), first.readBytes())
    }

    @Test
    fun aFetchThatWritesNothingOrFailsPartWayPublishesNothing() = run {
        // Nothing written (a persist that left no file), then written and failed: neither is cached.
        assertTrue(runCatching { files.get("source", "photo.jpg") { } }.isFailure)
        assertFalse(dir.walk().any { it.isFile })
        val failure = runCatching { files.get("source", "photo.jpg") { it.writeBytes(photo); error("offline") } }.exceptionOrNull()
        assertEquals("offline", failure?.message)
        assertFalse(dir.walk().any { it.isFile })
        assertArrayEquals(photo, files.get("source", "photo.jpg") { it.writeBytes(photo) }.readBytes())
    }

    @Test
    fun leavingPartWayThroughAWritePublishesNothing() = run {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val caller = launch {
            files.get("source", "photo.jpg") {
                it.writeBytes(photo)
                started.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
        }
        started.await()
        caller.cancelAndJoin()
        stopped.await()
        repeat(50) { if (dir.walk().none { it.isFile }) return@repeat; kotlinx.coroutines.delay(100) }
        assertFalse(dir.walk().any { it.isFile })
        assertArrayEquals(photo, files.get("source", "photo.jpg") { it.writeBytes(photo) }.readBytes())
    }

    /** A file far larger than the heap a whole-file download would need, written a chunk at a time. */
    @Test
    fun aHugeFileIsPublishedAsWritten() = run {
        val chunk = ByteArray(64 * 1024) { (it % 251).toByte() }
        val chunks = 512 // 32 MiB
        val expected = java.security.MessageDigest.getInstance("SHA-256")
        repeat(chunks) { expected.update(chunk) }
        val file = files.get("source", "video.mp4") { partial ->
            partial.outputStream().buffered().use { output -> repeat(chunks) { output.write(chunk) } }
        }
        assertEquals(chunk.size.toLong() * chunks, file.length())
        val actual = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                actual.update(buffer, 0, read)
            }
        }
        assertArrayEquals(expected.digest(), actual.digest())
        assertEquals(emptyList<File>(), leftovers())
    }

    /** Past the bound, the least recently used go; what was just used, and a fresh download, stay. */
    @Test
    fun theCacheIsBoundedAndEvictsLeastRecentlyUsedFirst() = run {
        val bounded = MediaFiles(dir, maxBytes = 700_000)
        val now = System.currentTimeMillis()
        val oldest = bounded.get("one", "photo.jpg") { it.writeBytes(photo) }
        val middle = bounded.get("two", "photo.jpg") { it.writeBytes(photo) }
        val newest = bounded.get("three", "photo.jpg") { it.writeBytes(photo) }
        // 900 kB in a 700 kB cache, all long unused: only the oldest needs to go.
        assertTrue(oldest.setLastModified(now - 3 * 60 * 60_000))
        assertTrue(middle.setLastModified(now - 2 * 60 * 60_000))
        assertTrue(newest.setLastModified(now - 90 * 60_000))
        bounded.trim()
        assertFalse(oldest.exists())
        assertFalse(oldest.parentFile!!.exists())
        assertTrue(middle.isFile)
        assertTrue(newest.isFile)
        // An evicted attachment is simply fetched again when asked for.
        assertArrayEquals(photo, bounded.get("one", "photo.jpg") { it.writeBytes(photo) }.readBytes())
    }

    @Test
    fun aFileJustUsedIsNotEvictedUnderItsUser() = run {
        val bounded = MediaFiles(dir, maxBytes = 400_000)
        val now = System.currentTimeMillis()
        val opened = bounded.get("one", "video.mp4") { it.writeBytes(photo) }
        val untouched = bounded.get("two", "video.mp4") { it.writeBytes(photo) }
        assertTrue(opened.setLastModified(now - 3 * 60 * 60_000))
        assertTrue(untouched.setLastModified(now - 2 * 60 * 60_000))
        // Opening it again marks it used, so the other file goes instead, older or not.
        assertEquals(opened, bounded.get("one", "video.mp4") { error("fetched again") })
        bounded.trim()
        assertTrue(opened.isFile)
        assertFalse(untouched.exists())
        // Inside the grace the bound is soft: a fresh download is never deleted under its caller.
        val fresh = bounded.get("three", "video.mp4") { it.writeBytes(photo) }
        bounded.trim()
        assertTrue(fresh.isFile)
        assertTrue(opened.isFile)
    }

    /** Persisting the SDK's file is the new step; only its failure falls back to fetching the bytes. */
    @Test
    fun onlyAPersistFailureFetchesTheBytesInstead() = run {
        val dest = folder.root.resolve("media.part")
        var fallbacks = 0
        suspend fun fetch(persist: suspend (File) -> Boolean): ByteArray {
            downloadTo(dest, persist, { photo }) { fallbacks += 1 }
            return dest.readBytes()
        }
        // Persisted: the bytes are never fetched, and a stale partial is cleared for the rename.
        dest.writeBytes(byteArrayOf(9))
        assertArrayEquals(photo, fetch { target -> assertFalse(target.exists()); target.writeBytes(photo); true })
        assertEquals(0, fallbacks)
        // Persist refused, and persist claiming success with nothing there: the old way, whole.
        assertArrayEquals(photo, fetch { false })
        assertArrayEquals(photo, fetch { true })
        assertEquals(2, fallbacks)
        // A download that fails, or a caller who leaves, is not retried whole.
        assertTrue(runCatching { fetch { it.writeBytes(photo); error("offline") } }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { fetch { throw CancellationException("left") } }.exceptionOrNull() is CancellationException)
        assertEquals(2, fallbacks)
        assertFalse(dest.exists())
        // And if the fallback itself fails, nothing partial is left for the caller to publish.
        assertTrue(runCatching { downloadTo(dest, { false }, { error("offline") }) }.exceptionOrNull() is IllegalStateException)
        assertFalse(dest.exists())
    }
}
