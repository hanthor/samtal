package dev.send.matrix

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
}
