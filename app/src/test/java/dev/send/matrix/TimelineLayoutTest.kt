package dev.send.matrix

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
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
    fun messageDayIsExactAtDayBoundariesAcrossDst() {
        val newYork = ZoneId.of("America/New_York")
        fun at(day: LocalDateTime, zone: ZoneId = newYork) = day.atZone(zone).toInstant().toEpochMilli()
        // Spring forward, 2026-03-08: a 23-hour day. Ask mid-day first so the boundary asks below are served
        // from the cached range, then step outside it on both sides and back in.
        val spring = LocalDate.of(2026, 3, 8)
        assertEquals(spring, messageDay(at(LocalDateTime.of(2026, 3, 8, 12, 0)), newYork))
        assertEquals(spring, messageDay(at(LocalDateTime.of(2026, 3, 8, 0, 0)), newYork))
        assertEquals(spring, messageDay(at(LocalDateTime.of(2026, 3, 8, 23, 59, 59, 999_000_000)), newYork))
        assertEquals(spring.minusDays(1), messageDay(at(LocalDateTime.of(2026, 3, 8, 0, 0)) - 1, newYork))
        assertEquals(spring.plusDays(1), messageDay(at(LocalDateTime.of(2026, 3, 9, 0, 0)), newYork))
        assertEquals(spring, messageDay(at(LocalDateTime.of(2026, 3, 8, 3, 30)), newYork))
        // Fall back, 2026-11-01: a 25-hour day, and 01:30 happens twice. Both are the same calendar day, and
        // the day ends a full hour later than a 24-hour range would say.
        val fall = LocalDate.of(2026, 11, 1)
        val firstHalfPastOne = at(LocalDateTime.of(2026, 11, 1, 1, 30))
        assertEquals(fall, messageDay(at(LocalDateTime.of(2026, 11, 1, 12, 0)), newYork))
        assertEquals(fall, messageDay(firstHalfPastOne, newYork))
        assertEquals(fall, messageDay(firstHalfPastOne + 3_600_000, newYork))
        assertEquals(fall, messageDay(at(LocalDateTime.of(2026, 11, 1, 23, 59, 59, 999_000_000)), newYork))
        assertEquals(fall.plusDays(1), messageDay(at(LocalDateTime.of(2026, 11, 2, 0, 0)), newYork))
        assertEquals(fall.minusDays(1), messageDay(at(LocalDateTime.of(2026, 11, 1, 0, 0)) - 1, newYork))
    }

    @Test
    fun messageDayDoesNotServeOneZonesDayForAnother() {
        val newYork = ZoneId.of("America/New_York")
        // 01:00 UTC on 4 March is still the evening of 3 March in New York; alternating zones must not let the
        // single cached entry answer for the wrong one.
        val instant = LocalDateTime.of(2026, 3, 4, 1, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(LocalDate.of(2026, 3, 4), messageDay(instant, ZoneOffset.UTC))
        assertEquals(LocalDate.of(2026, 3, 3), messageDay(instant, newYork))
        assertEquals(LocalDate.of(2026, 3, 4), messageDay(instant, ZoneOffset.UTC))
        assertEquals(LocalDate.of(2026, 3, 3), messageDay(instant, newYork))
    }

    @Test
    fun theUnreadLineIsFoundFromTheEndWithoutReadingTheWholeTimeline() {
        val backing = (0 until 5_000).map { message("$it") }
        var reads = 0
        val counted = object : AbstractList<MatrixMessage>() {
            override val size get() = backing.size
            override fun get(index: Int): MatrixMessage {
                reads++
                return backing[index]
            }
        }
        assertEquals("4995", firstUnreadId(counted, 5))
        assertEquals(5, reads)
        // Own messages at the tail are stepped over, not counted; more unread than loaded is still null.
        val chat = listOf(message("1"), message("2"), message("mine", own = true), message("3"), message("also mine", own = true))
        assertEquals("3", firstUnreadId(chat, 1))
        assertEquals("1", firstUnreadId(chat, 3))
        assertNull(firstUnreadId(chat, 4))
        assertNull(firstUnreadId(chat, -1))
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
