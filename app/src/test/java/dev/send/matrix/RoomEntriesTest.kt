package dev.send.matrix

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomEntriesTest {
    @Test
    fun theFirstOfManyConversationsAreShownBeforeTheRestIsReady() = runBlocking {
        var made = 0
        val shown = mutableListOf<Pair<Int, Int>>()
        val list = mutableListOf<String>()
        List(2_775) { it }.convertInSteps({ made++; "Room $it" }) { rooms, _ ->
            list += rooms
            shown += list.size to made
        }
        assertEquals("shown with no more than that made", 40 to 40, shown.first())
        assertEquals(List(2_775) { "Room $it" }, list)
        // Showing the list costs something too.
        assertTrue("shown ${shown.size} times", shown.size < 10)
    }

    @Test
    fun aFewAreMadeAtATimeAndKeepTheirOrder() = runBlocking {
        val now = AtomicInteger()
        var most = 0
        val steps = mutableListOf<Boolean>()
        val list = mutableListOf<Int>()
        List(100) { it }.convertInSteps({
            most = maxOf(most, now.incrementAndGet())
            // The later ones are ready first.
            delay(10L - it % 8)
            now.decrementAndGet()
            it
        }) { rooms, more ->
            list += rooms
            steps += more
        }
        assertEquals(List(100) { it }, list)
        assertEquals(8, most)
        assertEquals(listOf(true, false), steps)
    }

    @Test
    fun blockingConversionsOverlapOnTheirOwnDispatcherNotTheCallersOneThread() = runBlocking {
        // The repository scope is one thread wide; a conversion that blocks in the SDK, as
        // toMatrixRoom's FFI calls do, used to serialise its whole chunk on that thread however
        // wide the chunk was in name. On a dispatcher of their own the eight of a chunk are all
        // inside the conversion at once — the latch only opens when every one has arrived, so
        // serial conversions would each wait it out alone and this would take the timeout eight
        // times over. Modelled on the baseline account (2,777 conversations at ≈3.1 ms), that
        // serial chunking is ≈8.6 s against ≈1.1 s eight wide, ≈2.2 s at half width.
        val arrived = CountDownLatch(CONVERSION_AT_ONCE)
        val caller = Executors.newSingleThreadExecutor { Thread(it, "repository") }.asCoroutineDispatcher()
        val conversions = Dispatchers.IO.limitedParallelism(CONVERSION_AT_ONCE)
        val list = mutableListOf<Int>()
        val stepThreads = mutableListOf<String>()
        try {
            withContext(caller) {
                List(CONVERSION_AT_ONCE) { it }.convertInSteps(
                    convert = { room ->
                        arrived.countDown()
                        check(arrived.await(10, TimeUnit.SECONDS)) { "conversion $room waited alone" }
                        room
                    },
                    dispatcher = conversions,
                ) { rooms, more ->
                    // Showing what is ready stays on the caller's thread, in order, as it always did.
                    stepThreads += Thread.currentThread().name
                    list += rooms
                    assertFalse(more)
                }
            }
        } finally {
            caller.close()
        }
        assertEquals(List(CONVERSION_AT_ONCE) { it }, list)
        // The caller's thread, coroutine suffix and all — never a conversion thread.
        assertEquals(1, stepThreads.size)
        assertTrue(stepThreads.single(), stepThreads.single().startsWith("repository"))
    }

    @Test
    fun aProbeTellsSerialConversionsFromOverlappingOnes() {
        // Eight conversions back to back, as a blocking SDK call on a one-thread scope leaves them.
        val serial = ConversionProbe()
        repeat(8) { serial.record("worker-1", "worker-1", it * 10L, it * 10L + 10) }
        val serialLine = serial.summary("room list")!!
        assertTrue(serialLine, "count=8 wallMs=80 sumMs=80 parallelPermille=1000 mostAtOnce=1" in serialLine)
        // The same eight suspending together: the sum is eight times the wall time.
        val overlapping = ConversionProbe()
        repeat(8) { overlapping.record("worker-1", "worker-2", 0, 80) }
        val overlappingLine = overlapping.summary("room list")!!
        assertTrue(overlappingLine, "count=8 wallMs=80 sumMs=640 parallelPermille=8000 mostAtOnce=8" in overlappingLine)
        assertTrue(overlappingLine, "threads=worker-1,worker-2" in overlappingLine)
        // Too few, and too fast, say nothing.
        val few = ConversionProbe()
        repeat(7) { few.record("worker-1", "worker-1", 0, 100) }
        assertNull(few.summary("room list"))
        val fast = ConversionProbe()
        repeat(8) { fast.record("worker-1", "worker-1", it * 2L, it * 2L + 2) }
        assertNull(fast.summary("room list"))
    }

    @Test
    fun everyPageIsAskedForAtOnce() {
        // Once the homeserver has said how many there are, the list may hold all of them.
        assertEquals(2_800, roomListTarget(shown = 200, roomsOnServer = 2_775, pageSize = 200))
        assertEquals(200, roomListTarget(shown = 0, roomsOnServer = 12, pageSize = 200))
        // Until then it stays well ahead of what is shown, rather than a page at a time.
        assertEquals(2_000, roomListTarget(shown = 0, roomsOnServer = null, pageSize = 200))
        assertEquals(2_000, roomListTarget(shown = 200, roomsOnServer = null, pageSize = 200))
        assertEquals(2_200, roomListTarget(shown = 201, roomsOnServer = null, pageSize = 200))
        // A count of none, or one that overflowed on its way here, doesn't stop the list asking ahead.
        assertEquals(2_000, roomListTarget(shown = 200, roomsOnServer = 0, pageSize = 200))
        assertEquals(2_000, roomListTarget(shown = 200, roomsOnServer = -1, pageSize = 200))
    }

    @Test
    fun aHugeAccountIsAskedForInBoundedBatches() {
        assertEquals(100_000, roomListTarget(shown = 200, roomsOnServer = 100_000, pageSize = 200))
        assertEquals(101_800, roomListTarget(shown = 99_999, roomsOnServer = null, pageSize = 200))
        // However many a homeserver claims, the target stays a number the list can hold.
        assertEquals(Int.MAX_VALUE, roomListTarget(shown = 200, roomsOnServer = Int.MAX_VALUE, pageSize = 200))
        assertEquals(Int.MAX_VALUE, roomListTarget(shown = Int.MAX_VALUE, roomsOnServer = null, pageSize = 200))
        // The 2,775 conversations of #240 are one batch of pages; a huge account's are bounded, and
        // asking again from the new limit is how the rest are reached as they arrive.
        assertEquals(13, roomListPagesToAsk(target = 2_800, limit = 200, pageSize = 200))
        assertEquals(50, roomListPagesToAsk(target = 100_000, limit = 200, pageSize = 200))
        assertEquals(50, roomListPagesToAsk(target = Int.MAX_VALUE, limit = 200, pageSize = 200))
        assertEquals(0, roomListPagesToAsk(target = 2_800, limit = 2_800, pageSize = 200))
        assertEquals(0, roomListPagesToAsk(target = 200, limit = 2_800, pageSize = 200))
        // A page size gone wrong is taken as one, not divided by.
        assertEquals(2_775, roomListTarget(shown = 200, roomsOnServer = 2_775, pageSize = 0))
        assertEquals(50, roomListPagesToAsk(target = 2_800, limit = 200, pageSize = -1))
        assertEquals(0, roomListPagesToAsk(target = 200, limit = Int.MAX_VALUE, pageSize = 200))
    }

    @Test
    fun nothingNeedsNoStep() = runBlocking {
        emptyList<Int>().convertInSteps({ it }) { _, _ -> error("Nothing to show") }
    }

    private fun room(id: String, unread: Int = 0) =
        MatrixRoom(id = id, name = id, encrypted = false, direct = true, unreadCount = unread)

    @Test
    fun aDrainsIndexFindsAndReplacesWithoutWalkingTheList() {
        val rooms = (1..2_777).map { room("room$it") }.toMutableList()
        val index = RoomIndex(rooms)
        assertEquals("room2777", index.room(rooms, "room2777")?.id)
        assertNull(index.room(rooms, "a-space"))
        // A refresh that reads as shown changes nothing, and keeps the shown conversation itself.
        val shown = rooms[41]
        assertFalse(index.replace(rooms, shown.copy()))
        assertSame(shown, rooms[41])
        assertTrue(index.replace(rooms, shown.copy(unreadCount = 3)))
        assertEquals(3, rooms[41].unreadCount)
        assertFalse(index.replace(rooms, room("a-space", unread = 1)))
    }

    @Test
    fun aDrainsIndexKeepsUpWithTheListChangingUnderIt() {
        val rooms = (1..100).map { room("room$it") }.toMutableList()
        val index = RoomIndex(rooms)
        // A diff lands between chunks: one arrives at the front, shifting every place, one goes, one is new.
        rooms.add(0, room("arrived"))
        rooms.removeAll { it.id == "room50" }
        rooms += room("appended")
        assertEquals("room1", index.room(rooms, "room1")?.id)
        assertEquals("room100", index.room(rooms, "room100")?.id)
        assertEquals("arrived", index.room(rooms, "arrived")?.id)
        assertEquals("appended", index.room(rooms, "appended")?.id)
        assertNull(index.room(rooms, "room50"))
        assertTrue(index.replace(rooms, room("room100", unread = 2)))
        assertEquals(2, rooms.last { it.id == "room100" }.unreadCount)
        // The same conversation replaced in place by a diff is the one found afterwards.
        val place = rooms.indexOfFirst { it.id == "room7" }
        rooms[place] = room("room7", unread = 5)
        assertEquals(5, index.room(rooms, "room7")?.unreadCount)
        // Emptied, as on signing out, nothing is found and nothing is put back.
        rooms.clear()
        assertNull(index.room(rooms, "room7"))
        assertFalse(index.replace(rooms, room("room7", unread = 1)))
    }

    @Test
    fun aBurstPaintsAFewTimesNotOnceAChunk() {
        // The baseline account's first answer: 2,777 conversations in chunks of fifty is 56 chunks.
        val paints = SyncedPublishCoalescer()
        val paintedAt = (1..56).filter { chunk -> paints.onChunk(changed = true, drained = chunk == 56) }
        // The first change paints at once; the rest gather, and the last of the drain paints.
        assertEquals(listOf(1, 17, 33, 49, 56), paintedAt)
        assertFalse(paints.finish())
    }

    @Test
    fun aSyncedConversationConvertedAfterTheAnswerSettledIsNotConvertedAgain() {
        // An answer at 0 settles at 1,500, as SYNCED_SETTLE_MS has it.
        val gate = SyncedRefreshGate()
        gate.queue(listOf("before", "at", "after", "dropped"), settledAtMs = 1_500)
        gate.converted("before", startedAtMs = 1_499)
        gate.converted("at", startedAtMs = 1_500)
        gate.converted("after", startedAtMs = 4_000)
        // "dropped" is the conversation refreshSynced exists for: its diff never arrived, so
        // nothing converted it after the answer, and it is read again however late the drain is.
        val chunk = gate.take(atOnce = 50, listed = { true }, maySkip = { true })
        assertEquals(listOf("before", "at", "after", "dropped"), chunk.roomIds)
        assertEquals(setOf("before", "dropped"), chunk.convert)
        assertEquals(listOf("at", "after"), chunk.skipped)
        assertTrue(gate.isEmpty())
        // An older conversion finishing late does not move the remembered start back.
        gate.converted("after", startedAtMs = 100)
        gate.queue(listOf("after"), settledAtMs = 1_500)
        assertEquals(emptySet<String>(), gate.take(50, { true }, { true }).convert)
    }

    @Test
    fun aSecondAnswerDuringTheDrainMovesTheSettleOfWhatItNames() {
        val gate = SyncedRefreshGate()
        gate.queue(listOf("done", "waiting", "dropped"), settledAtMs = 1_500)
        gate.converted("done", startedAtMs = 1_600)
        gate.converted("waiting", startedAtMs = 1_600)
        // The drain takes the first chunk; a second answer then names the rest again, settling
        // at 4,000, and also names "done" once more.
        assertEquals(listOf("done"), gate.take(atOnce = 1, listed = { true }, maySkip = { true }).skipped)
        gate.queue(listOf("waiting", "dropped", "done"), settledAtMs = 4_000)
        // "waiting" was converted after the first answer settled but before the second did, so
        // it is read again for the second; "done" likewise, its drain conversion included.
        // "dropped" finally gets its diff, after the second answer settled, so it is skipped.
        gate.converted("dropped", startedAtMs = 4_100)
        val chunk = gate.take(atOnce = 50, listed = { true }, maySkip = { true })
        assertEquals(listOf("waiting", "dropped", "done"), chunk.roomIds)
        assertEquals(setOf("waiting", "done"), chunk.convert)
        assertEquals(listOf("dropped"), chunk.skipped)
        // Queueing again never moves a settle earlier than the latest answer's.
        gate.queue(listOf("waiting"), settledAtMs = 6_000)
        gate.queue(listOf("waiting"), settledAtMs = 5_000)
        gate.converted("waiting", startedAtMs = 5_500)
        assertEquals(setOf("waiting"), gate.take(50, { true }, { true }).convert)
    }

    @Test
    fun aSkippedConversationIsOnlyOneTheNewestCheckStillCovers() {
        // The repository's maySkip, modelled: not on screen, and either the latest events are
        // lost (the check marks it suspect) or it has no time (the check reads it now).
        fun maySkip(id: String, onScreen: Set<String>, lost: Boolean, times: Map<String, Long?>) =
            id !in onScreen && (lost || times[id] == null)
        val times = mapOf<String, Long?>("shown" to 30L, "covered" to 30L, "undated" to null, "plain" to 30L)
        val gate = SyncedRefreshGate()
        gate.queue(times.keys, settledAtMs = 1_500)
        for (id in times.keys) gate.converted(id, startedAtMs = 2_000)
        // Latest events not lost: only the undated one may be skipped, and its unchanged check
        // reads the newest message now rather than letting it stand.
        val small = gate.take(50, { true }, { maySkip(it, setOf("shown"), lost = false, times) })
        assertEquals(setOf("shown", "covered", "plain"), small.convert)
        assertEquals(listOf("undated"), small.skipped)
        assertEquals(
            NewestCheck.NOW,
            newestCheck(null, 0, null, null, 0, null, latestEventsLost = false, storeRead = false),
        )
        // Latest events lost, as a first answer of 2,777 leaves them: every unshown one may be
        // skipped, and each unchanged check marks it suspect instead of letting it stand. The
        // row on screen is still read again, so it is never left to that suspect read.
        gate.queue(times.keys, settledAtMs = 1_500)
        val large = gate.take(50, { true }, { maySkip(it, setOf("shown"), lost = true, times) })
        assertEquals(setOf("shown"), large.convert)
        assertEquals(listOf("covered", "undated", "plain"), large.skipped)
        for (id in large.skipped) {
            val time = times[id]
            val check = newestCheck(time, 1, "hi".takeIf { time != null }, time, 1, "hi".takeIf { time != null }, latestEventsLost = true, storeRead = false)
            assertTrue("$id: $check", check != NewestCheck.NONE)
        }
        // Without the lost latest events, that same unchanged check would let a stale snippet
        // stand unmarked, which is why "plain" above was read again instead of skipped.
        assertEquals(
            NewestCheck.NONE,
            newestCheck(30, 1, "hi", 30, 1, "hi", latestEventsLost = false, storeRead = false),
        )
    }

    @Test
    fun theFirstAnswerOfALargeAccountIsNotConvertedTwice() {
        // Modelled on the baseline account: 2,777 conversations in the first answer, settling
        // at 1,500. The list converted 400 of them before the settle and 2,350 after it; 27
        // diffs were dropped and converted not at all. At the baseline's ≈3.1 ms a conversion,
        // reading the answer again was ≈8.6 s; the gate leaves 427 conversions, ≈1.3 s.
        val gate = SyncedRefreshGate()
        val rooms = (1..2_777).map { "room$it" }
        gate.queue(rooms, settledAtMs = 1_500)
        for (room in rooms.take(400)) gate.converted(room, startedAtMs = 1_000)
        for (room in rooms.drop(427)) gate.converted(room, startedAtMs = 2_000)
        var converted = 0
        var skipped = 0
        var chunks = 0
        while (true) {
            val chunk = gate.take(atOnce = 50, listed = { true }, maySkip = { true })
            if (chunk.roomIds.isEmpty()) break
            chunks++
            converted += chunk.convert.size
            skipped += chunk.skipped.size
            // The drain's own conversions are remembered too, and change nothing already taken.
            for (room in chunk.convert) gate.converted(room, startedAtMs = 3_000)
        }
        assertEquals(56, chunks)
        assertEquals(427, converted)
        assertEquals(2_350, skipped)
        // Conversations the list doesn't hold are dropped with the queue, as before, and
        // signing out forgets conversions as well as what was waiting.
        gate.queue(listOf("a-space", "room1"), settledAtMs = 1_500)
        assertTrue(gate.take(50, { false }, { true }).roomIds.isEmpty())
        assertTrue(gate.isEmpty())
        gate.queue(listOf("room2777"), settledAtMs = 1_500)
        gate.clear()
        gate.queue(listOf("room2777"), settledAtMs = 1_500)
        assertEquals(setOf("room2777"), gate.take(50, { true }, { true }).convert)
    }

    @Test
    fun aDrainSaysWhyItConvertedWhatItConverted() {
        // A burst of 200 changed conversations, as the double-conversion model has it: 120 converted
        // by their diff before the answer settled, 50 after it but not covered for skipping, 20
        // never converted (dropped diffs), 10 skipped. The probe's line is what says whether the
        // settle is the lever before anyone shortens it.
        val gate = SyncedRefreshGate()
        val rooms = (1..200).map { "room$it" }
        gate.queue(rooms, settledAtMs = 1_500)
        for (room in rooms.take(120)) gate.converted(room, startedAtMs = 1_000)
        for (room in rooms.drop(140)) gate.converted(room, startedAtMs = 2_000)
        val probe = DrainProbe()
        while (true) {
            val chunk = gate.take(atOnce = 50, listed = { true }, maySkip = { it.removePrefix("room").toInt() > 190 })
            if (chunk.roomIds.isEmpty()) break
            probe.onChunk(chunk, timelinesRead = 0, painted = false)
        }
        assertEquals(
            "10WH drain: queued=200 converted=190 skipped=10 neverConverted=20 beforeSettle=120 " +
                "uncovered=50 timelines=0 paints=0 chunks=4 wallMs=42 settleMs=1500",
            probe.summary(wallMs = 42, settleMs = 1_500),
        )
        // Small drains arrive all day and say nothing.
        val small = DrainProbe()
        small.onChunk(SyncedRefreshGate.Chunk(listOf("a", "b"), setOf("a")), timelinesRead = 0, painted = true)
        assertNull(small.summary(wallMs = 3, settleMs = 1_500))
    }

    @Test
    fun publishingTheSameConversationsAgainIsKnownWithoutPuttingThemTogether() {
        // The baseline account: a diff that changed nothing used to pay dedupe, marks, the replaced
        // scan and the sort over all 2,777 to show the same list. The very conversations last
        // published, under the same marks and sync kind, are a no-op by identity alone.
        val rooms = (1..2_777).map { room("room$it") }
        val marks = RoomMarks()
        val cache = PublishedRoomsCache()
        assertFalse(cache.isNoOp(rooms, marks, classic = true))
        cache.remember(rooms, marks, classic = true)
        assertTrue(cache.isNoOp(rooms.toList(), marks, classic = true))
        // One conversation replaced, the marks moved, or the sync kind changed: publish in full.
        assertFalse(cache.isNoOp(rooms.toMutableList().also { it[41] = it[41].copy(unreadCount = 1) }, marks, classic = true))
        assertFalse(cache.isNoOp(rooms, RoomMarks(), classic = true))
        assertFalse(cache.isNoOp(rooms, marks, classic = false))
        assertFalse(cache.isNoOp(rooms.drop(1), marks, classic = true))
        // The caller's list may go on changing after it is remembered; the memory does not.
        val changing = rooms.toMutableList()
        cache.remember(changing, marks, classic = true)
        changing[0] = changing[0].copy(unreadCount = 9)
        assertTrue(cache.isNoOp(rooms, marks, classic = true))
        cache.clear()
        assertFalse(cache.isNoOp(rooms, marks, classic = true))
    }

    @Test
    fun arrivingDetailsGatherLongerWhileTheyKeepComingAndQuicklyAgainAfterQuiet() {
        val cadence = RefreshSoonCadence()
        // The first batch of a burst gathers as it always did, half a second.
        assertEquals(500L, cadence.windowMs(0))
        cadence.flushed(500, gathered = 8)
        // Still coming a burst at a time: the wait doubles, then holds at two seconds.
        assertEquals(1_000L, cadence.windowMs(600))
        cadence.flushed(1_600, gathered = 16)
        assertEquals(2_000L, cadence.windowMs(1_700))
        cadence.flushed(3_700, gathered = 32)
        assertEquals(2_000L, cadence.windowMs(3_800))
        // The burst thins to a trickle: gathering longer would paint no fewer times, only later.
        cadence.flushed(5_800, gathered = 1)
        assertEquals(500L, cadence.windowMs(5_900))
        // And a burst after a quiet spell starts quick again, however the last one ended.
        cadence.flushed(6_400, gathered = 16)
        assertEquals(500L, cadence.windowMs(20_000))
    }

    @Test
    fun aTrickleNeverGathersLongerThanHalfASecond() {
        val cadence = RefreshSoonCadence()
        var at = 0L
        repeat(20) {
            assertEquals(500L, cadence.windowMs(at))
            cadence.flushed(at + 500, gathered = 1)
            at += 3_000
        }
    }

    @Test
    fun aQuietDrainPaintsNothingAndASmallOnePaintsAtOnce() {
        val quiet = SyncedPublishCoalescer()
        assertFalse((1..56).any { chunk -> quiet.onChunk(changed = false, drained = chunk == 56) })
        assertFalse(quiet.finish())
        // One chunk, as most syncs are: its change paints as it always did.
        assertTrue(SyncedPublishCoalescer().onChunk(changed = true, drained = true))
        // A first change deep into a burst still paints at once, not sixteen chunks later.
        val late = SyncedPublishCoalescer()
        repeat(20) { assertFalse(late.onChunk(changed = false, drained = false)) }
        assertTrue(late.onChunk(changed = true, drained = false))
        // Whatever gathered after the last paint is painted when the drain ends, once.
        assertFalse(late.onChunk(changed = true, drained = false))
        assertTrue(late.finish())
        assertFalse(late.finish())
    }
}
