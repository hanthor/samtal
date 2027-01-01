package dev.send.matrix

import android.app.Application
import android.app.NotificationManager
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import dev.send.matrix.notifications.MessageNotifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Mentions, reminders, kept drafts, and the home screen widget, below their screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class MentionsAndRemindersTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val sam = RoomPerson("@sam:example.org", "Sam", null, isMe = false)
    private val samLee = RoomPerson("@lee:example.org", "Sam Lee", null, isMe = false)
    private val me = RoomPerson("@me:example.org", "Samira", null, isMe = true)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        MessageReminders.get(context).clear()
    }

    @Test
    fun anAtSignStartsAMentionOnlyAtTheStartOfAWord() {
        assertEquals(MentionQuery(0, ""), mentionQuery("@", 1))
        assertEquals(MentionQuery(3, "sa"), mentionQuery("hi @sa", 6))
        assertEquals("only what is before the cursor", MentionQuery(3, "s"), mentionQuery("hi @sam", 5))
        assertNull("an email address", mentionQuery("me@example", 10))
        assertNull("finished", mentionQuery("@sam hello", 10))
        assertNull(mentionQuery("", 0))
        assertNull(mentionQuery("@", 0))
        assertNull("a second @ is not at a word's start", mentionQuery("@@sa", 4))
        assertEquals("the last @ wins", MentionQuery(8, "le"), mentionQuery("hi @sam @le", 11))
        // A long draft is not scanned or copied per keystroke: only the word at the cursor matters.
        assertNull("finished long ago", mentionQuery("@hi " + "x".repeat(10_000), 10_004))
        assertEquals(MentionQuery(10_000, "sa"), mentionQuery("x ".repeat(5_000) + "@sa", 10_003))
    }

    @Test
    fun peopleAreFoundByAnyNameOrByMatrixId() {
        val people = listOf(me, sam, samLee)
        assertEquals("never yourself", listOf(sam, samLee), mentionMatches(people, "SA"))
        assertEquals("by surname, or ID", listOf(samLee), mentionMatches(people, "le"))
        assertEquals(emptyList<RoomPerson>(), mentionMatches(people, "x"))
    }

    @Test
    fun aWordStartsWithWhatWasTypedExactlyAsSplittingTheNameWould() {
        val names = listOf("", "Sam", "Sam Lee", " Sam", "Sam ", "Sam  Lee", "SAM LEE", "S\u00e4m L\u00e9e", "Sam\tLee", "@sam")
        val typed = listOf("", "s", "SA", "sam", "lee", "l", "sam l", "sam ", " lee", "s\u00e4", "l\u00e9", "x", "samx", "@s")
        for (name in names) for (prefix in typed) {
            assertEquals(
                "wordStartsWith(\"$name\", \"$prefix\")",
                name.split(' ').any { it.startsWith(prefix, ignoreCase = true) },
                wordStartsWith(name, prefix),
            )
        }
        // A typed space matches no word, even across two words of the name.
        assertEquals(emptyList<RoomPerson>(), mentionMatches(listOf(samLee), "sam l"))
        assertEquals(listOf(samLee), mentionMatches(listOf(samLee), "le"))
    }

    @Test
    fun anIdStartsWithWhatWasTypedExactlyAsDroppingItsAtSignWould() {
        val ids = listOf("", "@", "@sam:example.org", "@SAM:example.org", "sam:example.org", "@säm:example.org")
        val typed = listOf("", "s", "SA", "sam", "sam:", "sam:example.org", "sam:example.orgx", "@s", "sä", "x")
        for (id in ids) for (prefix in typed) {
            assertEquals(
                "userIdStartsWith(\"$id\", \"$prefix\")",
                id.drop(1).startsWith(prefix, ignoreCase = true),
                userIdStartsWith(id, prefix),
            )
        }
    }

    @Test
    fun mentionMatchesStopAtTheChoicesShown() {
        val people = listOf(me) + (1..6).map { RoomPerson("@sam$it:example.org", "Sam $it", null) } +
            RoomPerson("@invited:example.org", "Sam Invited", null, invited = true)
        assertEquals(listOf("Sam 1", "Sam 2", "Sam 3", "Sam 4"), mentionMatches(people, "sam").map { it.name })
    }

    @Test
    fun aMentionLinksToItsPersonAndTheRestIsEscaped() {
        val text = "@Sam Lee & @Sam <3\nok"
        assertEquals(
            "<a href=\"https://matrix.to/#/@lee:example.org\">@Sam Lee</a> &amp; " +
                "<a href=\"https://matrix.to/#/@sam:example.org\">@Sam</a> &lt;3<br>ok",
            mentionHtml(text, listOf(sam, samLee)),
        )
        assertEquals(listOf("@Sam Lee", "@Sam"), mentionedNames(mentionHtml(text, listOf(sam, samLee))))
        assertEquals("a deleted mention isn't sent", listOf(sam), mentionsIn("hi @Sam", listOf(samLee, sam, sam)))
    }

    @Test
    fun onlyLinksToPeopleAreMentions() {
        assertEquals(listOf("Maya"), mentionedNames("<a href='https://matrix.to/#/%40maya:example.org'>Maya</a>: hi"))
        assertTrue(mentionedNames("<a href=\"https://matrix.to/#/!room:example.org\">Room</a> <a href=\"https://example.org\">x</a>").isEmpty())
        assertTrue(mentionedNames(null).isEmpty())
    }

    @Test
    fun aMessageIsAddressedToTheWholeIdOnly() {
        val me = "@sam:example.org"
        for (text in listOf("@sam:example.org hi", "hi @sam:example.org", "hi @sam:example.org.", "hi @sam:example.org-", "hi @sam:example.org...", "@sam:example.org2 @sam:example.org"))
            assertTrue(text, mentionsPerson(null, text, me))
        for (text in listOf("hi @sam:example.org2", "hi @sam:example.org.uk", "hi @sam:example.org-x", "hi @sam:example.org_x", "hi @sam:example.or", "hi Sam"))
            assertFalse(text, mentionsPerson(null, text, me))
        assertTrue(mentionsPerson("<a href=\"https://matrix.to/#/%40sam%3Aexample.org\">Sam</a>", "hi", me))
        assertFalse(mentionsPerson("<a href=\"https://matrix.to/#/@samlee:example.org\">Sam</a>", "hi", me))
        assertFalse(mentionsPerson("<p>hi</p>", "hi", me))
    }

    @Test
    fun aMentionIsBoldInItsMessage() {
        val styled = messageText("hi @Sam", emptyList(), "", Color.Black, Color.Yellow, listOf("@Sam"))
        val span = styled.spanStyles.single()
        assertEquals(FontWeight.SemiBold, span.item.fontWeight)
        assertEquals("@Sam", styled.text.substring(span.start, span.end))
    }

    @Test
    fun aReminderReplacesTheEarlierOneAndSurvivesARestart() {
        val store = MessageReminders.get(context)
        val first = MessageReminder("!a:example.org", "\$1", "Maya", "Dinner?", System.currentTimeMillis() + 3_600_000)
        store.set(first)
        store.set(first.copy(atMillis = first.atMillis + 1))
        assertEquals(listOf(first.copy(atMillis = first.atMillis + 1)), store.reminders.value)
        assertEquals(store.reminders.value, parseReminders(remindersJson(store.reminders.value)))
        assertTrue(parseReminders("broken").isEmpty())
        store.remove("\$1")
        assertTrue(store.reminders.value.isEmpty())
        assertNull("removed before its time", store.due("\$1"))
    }

    @Test
    fun aReminderNotificationOpensItsMessageAndHidesItOnTheLockScreen() {
        val reminder = MessageReminder("!a:example.org", "\$1", "Maya", "Dinner?", 0)
        MessageNotifier.showReminder(context, reminder)
        val shown = context.getSystemService(NotificationManager::class.java).activeNotifications.single { it.id == MessageNotifier.REMINDER_ID }.notification
        assertEquals("Reminder: Maya", shown.extras.getString("android.title"))
        assertEquals("Dinner?", shown.extras.getString("android.text"))
        assertFalse(shown.publicVersion.extras.toString().contains("Dinner"))
        val intent = shadowOf(shown.contentIntent).savedIntent
        assertEquals("!a:example.org", intent.getStringExtra(MessageNotifier.EXTRA_ROOM_ID))
        assertEquals("\$1", intent.getStringExtra(MessageNotifier.EXTRA_EVENT_ID))
        assertNotEquals("not the conversation's own intent", MessageNotifier.roomUri("!a:example.org"), intent.data)
    }

    private fun room(id: String, message: String?, unread: Int = 0, archived: Boolean = false) =
        MatrixRoom(id = id, name = "Maya", encrypted = true, direct = true, lastMessage = message, lastTimestampMillis = 1_000, unreadCount = unread, archived = archived)

    @Test
    fun aDraftShowsInTheListExceptWhereItIsBeingWritten() {
        val rooms = listOf(room("!a", "Hello"), room("!b", "Hello"))
        val drafts = mapOf("!a" to " on my\nway", "!b" to "x")
        assertEquals(listOf("Draft: on my way", "Hello"), withDrafts(rooms, drafts, openRoomId = "!b").map { it.lastMessage })
    }

    @Test
    fun onlyTheOpenConversationsDraftLeavesTheListAsItIs() {
        val rooms = listOf(room("!a", "Hello"), room("!b", "Hello"))
        // Typing in the open conversation must not rebuild (or replace) the whole list.
        assertSame(rooms, withDrafts(rooms, mapOf("!b" to "typing"), openRoomId = "!b"))
        assertSame(rooms, withDrafts(rooms, mapOf("!a" to "  ", "!b" to "typing"), openRoomId = "!b"))
        assertSame(rooms, withDrafts(rooms, emptyMap(), openRoomId = "!b"))
        assertNotSame(rooms, withDrafts(rooms, mapOf("!a" to "waiting"), openRoomId = "!b"))
    }

    @Test
    fun draftsAreReadBack() {
        assertEquals(mapOf("!a" to "x\"y"), MatrixRepository.parseDrafts("""{"!a":"x\"y"}"""))
        assertTrue(MatrixRepository.parseDrafts(null).isEmpty())
        assertTrue(MatrixRepository.parseDrafts("broken").isEmpty())
    }

    @Test
    fun theWidgetShowsTheInboxAndMarksUnread() {
        val rows = widgetConversations(listOf(room("!a", "Hello", unread = 2), room("!b", "Old", archived = true), room("!c", null)), emptySet(), setOf("!c"))
        assertEquals(listOf("!a"), rows.map { it.roomId })
        assertEquals(rows, parseWidget(widgetJson(rows)))

        val unread = widgetRow(context, rows.single()).apply(context, FrameLayout(context))
        assertEquals("2", unread.findViewById<TextView>(R.id.widget_badge).text)
        assertEquals("Hello", unread.findViewById<TextView>(R.id.widget_snippet_unread).text)
        assertEquals(View.GONE, unread.findViewById<View>(R.id.widget_snippet).visibility)
        val read = widgetRow(context, rows.single().copy(unread = 0)).apply(context, FrameLayout(context))
        assertEquals(View.GONE, read.findViewById<View>(R.id.widget_badge).visibility)
        assertEquals("Hello", read.findViewById<TextView>(R.id.widget_snippet).text)
        widgetViews(context, rows).apply(context, FrameLayout(context))
    }
}
