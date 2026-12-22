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
            async(start = CoroutineStart.UNDISPATCHED) { files.get("source", "photo.jpg") { fetches.incrementAndGet(); release.await(); photo } }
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
            val callers = listOf(files, other).map { cache -> async(Dispatchers.IO) { cache.get("source $round", "photo.jpg") { release.await(); photo } } }
            release.complete(Unit)
            callers.awaitAll().forEach { assertArrayEquals(photo, it.readBytes()) }
        }
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test
    fun oneCallerLeavingDoesNotStopTheOthers() = run {
        val release = CompletableDeferred<Unit>()
        val leaving = launch(start = CoroutineStart.UNDISPATCHED) { files.get("source", "photo.jpg") { release.await(); photo } }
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
        assertArrayEquals(photo, files.get("source", "photo.jpg") { photo }.readBytes())
    }

    @Test
    fun aFailedDownloadLeavesNothingAndIsTriedAgain() = run {
        val failure = runCatching { files.get("source", "photo.jpg") { error("offline") } }.exceptionOrNull()
        assertEquals("offline", failure?.message)
        assertFalse(dir.walk().any { it.isFile })
        assertArrayEquals(photo, files.get("source", "photo.jpg") { photo }.readBytes())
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
                    photo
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
        val first = files.get("one", "image.png") { byteArrayOf(1) }
        val second = files.get("two", "image.png") { byteArrayOf(2) }
        assertNotEquals(first, second)
        assertArrayEquals(byteArrayOf(1), first.readBytes())
    }
}
