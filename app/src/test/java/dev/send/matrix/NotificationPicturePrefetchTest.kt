package dev.send.matrix

import dev.send.matrix.notifications.PrefetchedPicture
import dev.send.matrix.notifications.fetchNotificationPictures
import dev.send.matrix.notifications.prefetchRoomPicture
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The room picture a push starts fetching while its event is read (10WH, #333), in virtual time: the event read
 * and the thumbnail round trip are the delays below, so what is asserted is which of them the notification waits
 * for, not how long either takes on a phone. Pictures are strings here; the bitmap is the caller's.
 */
class NotificationPicturePrefetchTest {
    private val roomPicture = "mxc://example.org/room"
    private val senderPicture = "mxc://example.org/sender"

    @Test
    fun thePictureIsFetchedWhileTheEventIsReadAndNotAgainAfter() = runTest {
        var asked = 0
        var loaded = 0
        val picture = async {
            prefetchRoomPicture(hidden = false, waitMs = 2_000, pictureUrl = { asked++; roomPicture }) {
                loaded++; delay(1_000); "room"
            }
        }
        delay(2_053) // Reading the pushed event, #306's median.
        val pictures = fetchNotificationPictures(
            isGroup = false, senderAvatarUrl = roomPicture, prefetched = picture, waitMs = 2_000,
            roomPictureUrl = { asked++; roomPicture },
        ) { loaded++; delay(1_000); "again" }
        // Posted when the event is read, not a thumbnail round trip after it, and the sender reuses that picture.
        assertEquals(2_053, currentTime)
        assertEquals("room", pictures.conversation)
        assertEquals("room", pictures.sender)
        assertEquals(1, asked)
        assertEquals(1, loaded)
    }

    @Test
    fun withoutThePrefetchThePictureSitsAfterTheEvent() = runTest {
        // The path a sync-delivered message still takes, and what a push paid before: the same two delays in a row.
        delay(2_053)
        val pictures = fetchNotificationPictures(
            isGroup = false, senderAvatarUrl = roomPicture, prefetched = null, waitMs = 2_000,
            roomPictureUrl = { roomPicture },
        ) { delay(1_000); "room" }
        assertEquals(3_053, currentTime)
        assertEquals("room", pictures.conversation)
    }

    @Test
    fun aFastEventStillWaitsOnlyForThePicture() = runTest {
        val picture = async {
            prefetchRoomPicture(hidden = false, waitMs = 2_000, pictureUrl = { roomPicture }) { delay(1_000); "room" }
        }
        delay(200) // The event was already here; the thumbnail was not.
        val pictures = fetchNotificationPictures(
            isGroup = false, senderAvatarUrl = null, prefetched = picture, waitMs = 2_000,
            roomPictureUrl = { roomPicture },
        ) { "again" }
        assertEquals(1_000, currentTime)
        assertEquals("room", pictures.conversation)
        // A 1:1 sender with no picture of their own here is shown with the conversation's.
        assertEquals("room", pictures.sender)
    }

    @Test
    fun aDroppedThumbnailDoesNotHoldTheNotificationOrGetAskedAgain() = runTest {
        var loaded = 0
        val picture = async {
            prefetchRoomPicture(hidden = false, waitMs = 2_000, pictureUrl = { roomPicture }) {
                loaded++; delay(60_000); "never"
            }
        }
        delay(2_053)
        val pictures = fetchNotificationPictures(
            isGroup = false, senderAvatarUrl = roomPicture, prefetched = picture, waitMs = 2_000,
            roomPictureUrl = { roomPicture },
        ) { loaded++; "again" }
        // The wait ran out while the event was being read, so posting is not held, and the sender does not retry it.
        assertEquals(2_053, currentTime)
        assertNull(pictures.conversation)
        assertNull(pictures.sender)
        assertEquals(1, loaded)
    }

    @Test
    fun aFailingThumbnailIsLeftOutAndNotRetriedForTheSender() = runTest {
        var loaded = 0
        val picture = async {
            prefetchRoomPicture(hidden = false, waitMs = 2_000, pictureUrl = { roomPicture }) {
                loaded++; error("gone")
            }
        }
        delay(2_053)
        val pictures = fetchNotificationPictures(
            isGroup = false, senderAvatarUrl = roomPicture, prefetched = picture, waitMs = 2_000,
            roomPictureUrl = { roomPicture },
        ) { loaded++; "again" }
        assertEquals(2_053, currentTime)
        assertNull(pictures.conversation)
        assertNull(pictures.sender)
        assertEquals(1, loaded)
    }

    @Test
    fun aRoomWithNoPictureStillLoadsTheSenders() = runTest {
        val loaded = mutableListOf<String>()
        val picture = async {
            prefetchRoomPicture(hidden = false, waitMs = 2_000, pictureUrl = { null }) { loaded += it; "room" }
        }
        delay(2_053)
        val pictures = fetchNotificationPictures(
            isGroup = true, senderAvatarUrl = senderPicture, prefetched = picture, waitMs = 2_000,
            roomPictureUrl = { null },
        ) { loaded += it; delay(300); "sender" }
        assertEquals(2_353, currentTime)
        assertNull(pictures.conversation)
        assertEquals("sender", pictures.sender)
        assertEquals(listOf(senderPicture), loaded)
    }

    @Test
    fun aHiddenRoomFetchesNothingAndIsLoadedIfShownByThen() = runTest {
        var asked = 0
        val hidden = prefetchRoomPicture(hidden = true, waitMs = 2_000, pictureUrl = { asked++; roomPicture }) { "room" }
        assertNull(hidden)
        assertEquals(0, asked)
        // Unhidden between the push and the message: the picture is loaded then, as a sync message's is.
        val pictures = fetchNotificationPictures(
            isGroup = false, senderAvatarUrl = null, prefetched = async { hidden }, waitMs = 2_000,
            roomPictureUrl = { asked++; roomPicture },
        ) { delay(400); "room" }
        assertEquals(400, currentTime)
        assertEquals("room", pictures.conversation)
        assertEquals(1, asked)
    }

    @Test
    fun aGroupSendersPictureDoesNotWaitForTheRooms() = runTest {
        val started = mutableListOf<Pair<String, Long>>()
        // The room picture is still on its way when the message is decided on, and runs out of time.
        val picture = async {
            prefetchRoomPicture(hidden = false, waitMs = 2_000, pictureUrl = { roomPicture }) {
                started += it to currentTime; delay(60_000); "never"
            }
        }
        delay(500)
        val pictures = fetchNotificationPictures(
            isGroup = true, senderAvatarUrl = senderPicture, prefetched = picture, waitMs = 2_000,
            roomPictureUrl = { roomPicture },
        ) { started += it to currentTime; delay(300); "sender" }
        // The sender started at once, not after the room's wait; only the room held posting, to its own limit.
        assertEquals(listOf(roomPicture to 0L, senderPicture to 500L), started)
        assertEquals(2_000, currentTime)
        assertNull(pictures.conversation)
        assertEquals("sender", pictures.sender)
    }

    @Test
    fun duplicatePushesShareOneThumbnailFetch() = runTest {
        // Two pushes for one room at once, as a burst or two accounts deliver them: behind the caller's load is
        // the shared avatar fetch (MatrixRepository.avatarBitmap), so the thumbnail is fetched once for both.
        val shared = SharedFetches<String, String?>(backgroundScope)
        var fetched = 0
        suspend fun load(url: String): String? = shared.get("$url@144") { fetched++; delay(1_000); "room" }
        val first = async { prefetchRoomPicture(hidden = false, waitMs = 2_000, pictureUrl = { roomPicture }, load = ::load) }
        val second = async { prefetchRoomPicture(hidden = false, waitMs = 2_000, pictureUrl = { roomPicture }, load = ::load) }
        delay(2_053)
        val pictures = listOf(first, second).map { picture ->
            fetchNotificationPictures(
                isGroup = false, senderAvatarUrl = roomPicture, prefetched = picture, waitMs = 2_000,
                roomPictureUrl = { roomPicture },
            ) { "again" }
        }
        assertEquals(2_053, currentTime)
        assertEquals(listOf("room", "room"), pictures.map { it.conversation })
        assertEquals(1, fetched)
    }

    @Test
    fun aGroupSenderWithNoPictureIsNotShownWithTheRooms() = runTest {
        val picture = async { PrefetchedPicture(roomPicture, "room") }
        val pictures = fetchNotificationPictures(
            isGroup = true, senderAvatarUrl = null, prefetched = picture, waitMs = 2_000,
            roomPictureUrl = { roomPicture },
        ) { "again" }
        assertEquals("room", pictures.conversation)
        assertNull(pictures.sender)
    }
}
