package dev.send.matrix

import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which bubbles belong together, where the "Unread" line goes, and the attachment shortcuts and send retries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class TimelineLayoutTest {
    private fun message(
        id: String,
        sender: String = "@maya:example.org",
        own: Boolean = false,
        at: LocalDateTime = LocalDateTime.of(2026, 3, 4, 12, 0),
        call: CallEvent? = null,
        senderName: String? = null,
    ) = MatrixMessage(id, sender, "Hi", own, at.toInstant(ZoneOffset.UTC).toEpochMilli(), emptyList(), call = call, senderName = senderName)

    @Test
    fun aReplyWithoutTextGetsItsQuoteInABubbleOfItsOwn() {
        val photo = MatrixAttachment(AttachmentKind.Image, "lake.jpg", "image/jpeg", sizeBytes = null, durationMillis = null, width = null, height = null, sourceJson = "{}", thumbnailSourceJson = null)
        assertTrue(hasTextBubble(message("1")))
        assertFalse(hasTextBubble(message("2").copy(text = "", attachment = photo)))
        assertTrue(hasTextBubble(message("3").copy(text = "Look", attachment = photo)))
    }

    private fun together(older: MatrixMessage?, newer: MatrixMessage?, firstUnread: String? = null) =
        sameCluster(older, newer, firstUnread, ZoneOffset.UTC)

    @Test
    fun consecutiveMessagesFromOnePersonShareACluster() {
        assertTrue(together(message("a"), message("b")))
        assertTrue(together(message("a", "@me:example.org", own = true), message("b", "@me:example.org", own = true)))
    }

    @Test
    fun differentPeopleInAGroupDoNotShareACluster() {
        assertFalse(together(message("a", "@maya:example.org"), message("b", "@sam:example.org")))
        assertFalse(together(message("a"), message("b", "@me:example.org", own = true)))
    }

    @Test
    fun aNewDayOrTheUnreadLineStartsANewCluster() {
        val late = message("a", at = LocalDateTime.of(2026, 3, 4, 23, 59))
        val early = message("b", at = LocalDateTime.of(2026, 3, 5, 0, 1))
        assertFalse(together(late, early))
        assertFalse(together(message("a"), message("b"), firstUnread = "b"))
        assertTrue(together(message("a"), message("b"), firstUnread = "a"))
    }

    @Test
    fun callsAndTheEndsOfTheTimelineStandAlone() {
        val call = message("call", call = CallEvent(video = true, outgoing = false))
        assertFalse(together(call, message("b")))
        assertFalse(together(message("a"), call))
        assertFalse(together(null, message("a")))
        assertFalse(together(message("a"), null))
    }

    @Test
    fun theUnreadLineSitsAboveTheOldestUnreadIncomingMessage() {
        val chat = listOf(message("1"), message("2"), message("mine", own = true), message("3"), message("4"))
        assertEquals("4", firstUnreadId(chat, 1))
        assertEquals("2", firstUnreadId(chat, 3))
        assertNull(firstUnreadId(chat, 0))
        // More unread than loaded so far: nowhere to put the line yet.
        assertNull(firstUnreadId(chat, 5))
        assertNull(firstUnreadId(emptyList(), 2))
    }

    @Test
    fun groupSendersFallBackToTheLocalPartOfTheirId() {
        assertEquals("Maya Chen", senderLabel(message("a", senderName = "Maya Chen")))
        assertEquals("maya", senderLabel(message("a", senderName = " ")))
        assertEquals("maya", senderLabel(message("a")))
    }

    @Test
    fun attachmentShortcutsFollowWhatTheConversationSupports() {
        assertEquals(
            listOf("Gallery", "Camera", "GIFs", "Stickers", "Files", "Real-time location", "Contacts", "Schedule send", "One-time location"),
            attachmentShortcuts(stickers = true, schedule = true, location = true, liveLocation = true).map { it.label },
        )
        assertEquals(listOf("Gallery", "Camera", "Files", "Contacts"), attachmentShortcuts(stickers = false, schedule = false).map { it.label })
    }

    @Test
    fun sendRetriesBackOffToFiveMinutes() {
        assertEquals(listOf(5L, 10L, 20L, 40L, 80L, 160L, 300L, 300L), (0..7).map { sendRetryDelay(it) / 1000 })
        assertEquals(300L, sendRetryDelay(1_000_000) / 1000)
    }
}
