package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoomDetailsCacheTest {
    private fun details(roomId: String, name: String = roomId) = RoomDetails(
        roomId = roomId, name = name, topic = null, avatarUrl = null, direct = false, encrypted = true,
        people = emptyList(), notifications = NotificationLevel.All, canInvite = true, canRename = true,
        canSetTopic = true, canSetAvatar = true, dmUserId = null, dmIdentity = null,
    )

    private fun key(people: Int) = listOf<Any?>("!g:x", "Group", null, false, false, null, true, people, 0, null)

    @Test
    fun keptDetailsAreServedOnlyForTheSameRoomState() {
        val cache = RoomDetailsCache(ttlMs = 60_000, maxRooms = 4)
        val read = details("!g:x")
        cache.put("!g:x", key(people = 10), read, nowMs = 1_000, generation = cache.generation())
        assertEquals("a reopen, or a retyped @, is answered at once", read, cache.get("!g:x", key(people = 10), nowMs = 2_000))
        assertNull("someone joined: read fresh", cache.get("!g:x", key(people = 11), nowMs = 2_000))
        assertNull("the stale entry is gone, not served later", cache.get("!g:x", key(people = 10), nowMs = 2_000))
    }

    @Test
    fun keptDetailsExpire() {
        val cache = RoomDetailsCache(ttlMs = 60_000, maxRooms = 4)
        cache.put("!g:x", key(people = 10), details("!g:x"), nowMs = 1_000, generation = cache.generation())
        assertEquals(details("!g:x"), cache.get("!g:x", key(people = 10), nowMs = 60_999))
        assertNull(cache.get("!g:x", key(people = 10), nowMs = 61_000))
    }

    @Test
    fun aChangeDuringAReadIsNotPutBack() {
        val cache = RoomDetailsCache(ttlMs = 60_000, maxRooms = 4)
        val generation = cache.generation()
        // This device renames the group (or changes its notifications) while details are being read.
        cache.remove("!g:x")
        cache.put("!g:x", key(people = 10), details("!g:x", "Before"), nowMs = 1_000, generation = generation)
        assertNull(cache.get("!g:x", key(people = 10), nowMs = 1_000))
    }

    @Test
    fun onlyTheLastFewRoomsAreKept() {
        val cache = RoomDetailsCache(ttlMs = 60_000, maxRooms = 2)
        for (room in listOf("!a:x", "!b:x", "!c:x")) {
            cache.put(room, key(people = 1), details(room), nowMs = 1_000, generation = cache.generation())
        }
        assertNull("the stalest room's people list is dropped", cache.get("!a:x", key(people = 1), nowMs = 1_000))
        assertEquals(details("!c:x"), cache.get("!c:x", key(people = 1), nowMs = 1_000))
    }

    @Test
    fun identifierCacheIsBounded() {
        val cache = ExpiringCache<String, List<String>>(ttlMs = 60_000, maxEntries = 2)
        cache.put("@a:beeper.local", listOf("a"), nowMs = 0)
        cache.put("@b:beeper.local", listOf("b"), nowMs = 0)
        assertEquals(listOf("a"), cache.get("@a:beeper.local", nowMs = 1))
        cache.put("@c:beeper.local", listOf("c"), nowMs = 2)
        assertNull("the least recently used identifier goes", cache.get("@b:beeper.local", nowMs = 3))
        assertEquals(listOf("a"), cache.get("@a:beeper.local", nowMs = 3))
    }
}
