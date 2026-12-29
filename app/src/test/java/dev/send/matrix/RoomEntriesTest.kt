package dev.send.matrix

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
