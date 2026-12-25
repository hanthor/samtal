package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Test

class RoomPreviewTest {
    private fun room(id: String, at: Long? = null) = MatrixRoom(id, id, encrypted = true, direct = false, lastTimestampMillis = at)

    @Test fun onlyRowsOnScreenWithNothingToShowAreLoadedOnceAndAFewAtATime() {
        val rooms = listOf(room("!a"), room("!b", at = 5), room("!c"), room("!offscreen"))
        assertEquals(listOf("!c"), roomsToBackfill(listOf("!a", "!b", "!c"), rooms, tried = setOf("!a")))
        val many = (1..30).map { room("!$it") }
        assertEquals(10, roomsToBackfill(many.map { it.id }, many, emptySet()).size)
    }
}
