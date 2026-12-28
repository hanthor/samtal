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
        assertEquals(2_000, roomListTarget(shown = 200, roomsOnServer = null, pageSize = 200))
        assertEquals(2_200, roomListTarget(shown = 201, roomsOnServer = null, pageSize = 200))
    }

    @Test
    fun nothingNeedsNoStep() = runBlocking {
        emptyList<Int>().convertInSteps({ it }) { _, _ -> error("Nothing to show") }
    }
}
