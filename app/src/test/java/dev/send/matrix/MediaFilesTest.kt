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

    @Test
    fun anAvatarIsFetchedOnceForEachSize() = run {
        val fetches = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        val fetch: suspend () -> ByteArray = { fetches.incrementAndGet(); release.await(); photo }
        val callers = List(8) { async(start = CoroutineStart.UNDISPATCHED) { files.avatar("mxc://example.org/ada", 96, fetch) } }
        release.complete(Unit)
        callers.awaitAll().forEach { assertArrayEquals(photo, it.readBytes()) }
        assertEquals(1, fetches.get())
        // A new cache over the folder is what a restart of the app makes.
        assertArrayEquals(photo, MediaFiles(dir).avatar("mxc://example.org/ada", 96, fetch).readBytes())
        assertEquals(1, fetches.get())
        files.avatar("mxc://example.org/ada", 256, fetch)
        files.avatar("mxc://example.org/grace", 96, fetch)
        assertEquals(3, fetches.get())
    }

    @Test
    fun clearingDeletesTheAvatars() = run {
        val avatar = files.avatar("mxc://example.org/ada", 96) { photo }
        assertTrue(avatar.isFile)
        files.clear()
        assertFalse(dir.exists())
        val fetches = AtomicInteger()
        files.avatar("mxc://example.org/ada", 96) { fetches.incrementAndGet(); photo }
        assertEquals(1, fetches.get())
    }

    @Test
    fun aBoundedCacheDropsWhatWasUsedLongestAgo() = run {
        val bounded = MediaFiles(dir, maxBytes = 450)
        suspend fun add(name: String) = bounded.get(name, "avatar") { ByteArray(100) }
        val old = listOf("a", "b", "c", "d").mapIndexed { index, name -> add(name).also { it.setLastModified(1_000_000L * (index + 1)) } }
        // Looking at the oldest makes it the newest.
        bounded.get("a", "avatar") { error("fetched again") }
        // The fifth is too much: it goes down to three quarters of the limit.
        val new = add("e")
        assertEquals(listOf(true, false, false, true), old.map { it.isFile })
        assertTrue(new.isFile)
        // What an earlier run left counts as well.
        val next = MediaFiles(dir, maxBytes = 300).get("f", "avatar") { ByteArray(100) }
        assertTrue(next.isFile)
        assertEquals(200L, dir.walk().filter { it.isFile }.sumOf { it.length() })
    }
}
