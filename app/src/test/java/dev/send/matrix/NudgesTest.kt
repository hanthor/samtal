package dev.send.matrix

import android.app.Application
import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "Received 3 days ago. Reply?" and "Sent 3 days ago. Follow up?" in the conversation list. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class NudgesTest {
    @get:Rule val compose = createComposeRule()
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val berlin = ZoneId.of("Europe/Berlin")
    // Today itself, not a fixed date: dismissals are pruned against the real day, so a fixed one would age out.
    private val today: LocalDate = LocalDate.now()

    private fun at(day: LocalDate, hour: Int = 12, minute: Int = 0, zone: ZoneId = berlin) = day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun chat(name: String, days: Long = 3, text: String = "Are you coming?", own: Boolean = false) = MatrixRoom(
        "!${name.lowercase()}:x", name, encrypted = true, direct = true, dmUserId = "@${name.lowercase()}:x",
        lastMessage = if (own) "You: $text" else text, lastMessageOwn = own, lastTimestampMillis = at(today.minusDays(days)),
    )

    private fun nudge(room: MatrixRoom, settings: NudgeSettings = NudgeSettings()) = nudgeFor(room, settings, today, berlin)?.text

    @After
    fun forget() {
        NudgeStore.get(context).clearDismissed()
        NudgeStore.get(context).setKinds(reply = true, followUp = true)
    }

    @Test
    fun aQuestionLeftOpenForDays() {
        assertEquals("Received 3 days ago. Reply?", nudge(chat("Maya")))
        assertEquals("Sent 4 days ago. Follow up?", nudge(chat("Maya", days = 4, own = true)))
        assertNull("too soon", nudge(chat("Maya", days = 2)))
        assertEquals("Received 14 days ago. Reply?", nudge(chat("Maya", days = 14)))
        assertNull("settled by now", nudge(chat("Maya", days = 15)))
        assertNull("a clock that is ahead", nudge(chat("Maya", days = -3)))
    }

    @Test
    fun onlyQuestions() {
        assertTrue(asksSomething("Are you coming? Let me know"))
        assertTrue(asksSomething("来る？"))
        assertTrue(asksSomething("هل أنت قادم؟"))
        assertFalse(asksSomething("See you there"))
        assertFalse("a link's", asksSomething("Look: https://example.org/?q=1"))
        assertTrue(asksSomething("Seen https://example.org/?q=1 yet?"))
        assertFalse(asksSomething("???"))
        assertFalse(asksSomething(""))
        assertNull(nudge(chat("Maya").copy(lastMessage = null)))
        assertNull(nudge(chat("Maya").copy(lastTimestampMillis = null)))
    }

    @Test
    fun onlyChatsOfTwoThatWaitInTheList() {
        val room = chat("Maya")
        assertNull("a group", nudge(room.copy(direct = false, dmUserId = null)))
        assertNull(nudge(room.copy(archived = true)))
        assertNull(nudge(room.copy(snoozedUntilMillis = 1)))
        assertNull("unread already stands out", nudge(room.copy(unreadCount = 1)))
        assertNull(nudge(room.copy(markedUnread = true)))
        assertNull("not sent", nudge(chat("Maya", own = true).copy(lastMessageFailed = true)))
        assertNull(nudge(room.copy(callActive = true)))
        assertEquals("muted, blocked, in the Trash or with a message scheduled", listOf(room), withNudges(listOf(room), NudgeSettings(), setOf(room.id), today, berlin))
    }

    @Test
    fun daysAreThoseOfTheCalendarHere() {
        val late = chat("Maya").copy(lastTimestampMillis = at(today.minusDays(3), 23, 59))
        assertEquals("Received 3 days ago. Reply?", nudge(late))
        // The same moment was already the next day in Tokyo.
        assertNull(nudgeFor(late, NudgeSettings(), today, ZoneId.of("Asia/Tokyo")))
        // Over the clock change of 29 March, three days have 71 hours.
        val before = chat("Maya").copy(lastTimestampMillis = LocalDateTime.of(2026, 3, 27, 23, 30).atZone(berlin).toInstant().toEpochMilli())
        assertEquals(3, nudgeFor(before, NudgeSettings(), LocalDate.of(2026, 3, 30), berlin)?.days)
        assertNull(nudgeFor(before, NudgeSettings(), LocalDate.of(2026, 3, 29), berlin))
    }

    @Test
    fun aFewAtATimeAtTheTop() {
        val rooms = listOf(chat("New", days = 0)) + (3L..7L).map { chat("Day$it", days = it) }
        val listed = withNudges(rooms, NudgeSettings(), emptySet(), today, berlin)
        assertEquals(listOf("Day3", "Day4", "Day5", "New", "Day6", "Day7"), listed.map { it.name })
        assertEquals(3, listed.count { it.nudge != null })
        assertEquals("pinned stays first", "Pinned", inboxConversations(withNudges(listOf(chat("Pinned", days = 0).copy(pinned = true)) + rooms, NudgeSettings(), emptySet(), today, berlin), emptySet()).first().name)
        val quiet = listOf(chat("New", days = 0))
        assertTrue("nothing to nudge about: the same list", withNudges(quiet, NudgeSettings(), emptySet(), today, berlin) === quiet)
        assertEquals(emptyList<MatrixRoom>(), withNudges(emptyList(), NudgeSettings(), emptySet(), today, berlin))
    }

    @Test
    fun eitherKindCanBeOff() {
        assertNull(nudge(chat("Maya"), NudgeSettings(reply = false)))
        assertEquals("Sent 3 days ago. Follow up?", nudge(chat("Maya", own = true), NudgeSettings(reply = false)))
        assertNull(nudge(chat("Maya", own = true), NudgeSettings(followUp = false)))
        assertEquals("Received 3 days ago. Reply?", nudge(chat("Maya"), NudgeSettings(followUp = false)))
    }

    @Test
    fun aDismissedNudgeStaysAwayForThatMessage() {
        val room = chat("Maya")
        NudgeStore.open(context).dismiss(room)
        // As the next start of Send reads it, and a day later.
        val settings = NudgeStore.open(context).settings.value
        assertNull(nudge(room, settings))
        assertNull(nudgeFor(room, settings, today.plusDays(1), berlin))
        assertEquals("others are left alone", "Received 3 days ago. Reply?", nudge(chat("Sam"), settings))
        val later = room.copy(lastTimestampMillis = room.lastTimestampMillis!! + 60_000)
        assertEquals("a later question", "Received 3 days ago. Reply?", nudge(later, settings))
        NudgeStore.open(context).run {
            setKinds(reply = false, followUp = true)
            clearDismissed()
        }
        assertEquals("sign-out forgets conversations, not the switches", NudgeSettings(reply = false), NudgeStore.open(context).settings.value)
    }

    @Test
    fun dismissalsPastTheNudgeWindowAreForgotten() {
        // The first moment of the oldest day that can still be nudged about, over Berlin's clock change.
        val edge = at(LocalDate.of(2026, 3, 16), 0, 0)
        val kept = prunedDismissed(
            mapOf("!edge:x" to edge, "!just-past:x" to edge - 1, "!ancient:x" to 1L, "!ahead:x" to edge + 86_400_000L),
            LocalDate.of(2026, 3, 30), berlin,
        )
        assertEquals(setOf("!edge:x", "!ahead:x"), kept.keys)
        assertEquals(emptyMap<String, Long>(), prunedDismissed(emptyMap(), today, berlin))
    }

    @Test
    fun openingAndDismissingPruneWhatIsKept() {
        val prefs = context.getSharedPreferences("nudges", Context.MODE_PRIVATE)
        val recent = System.currentTimeMillis() - 3 * 86_400_000L
        prefs.edit()
            .putLong("dismissed:!stale:x", System.currentTimeMillis() - 30 * 86_400_000L)
            .putLong("dismissed:!recent:x", recent)
            .putString("dismissed:!not-a-time:x", "never")
            .commit()
        val store = NudgeStore.open(context)
        assertEquals(mapOf("!recent:x" to recent), store.settings.value.dismissed)
        assertEquals("gone from the file too", setOf("dismissed:!recent:x"), prefs.all.keys.filter { it.startsWith("dismissed:") }.toSet())
        // Dismissing a message already past the window stores nothing; a current one is kept.
        store.dismiss(chat("Old", days = 30))
        assertEquals(setOf("!recent:x"), store.settings.value.dismissed.keys)
        store.dismiss(chat("Maya"))
        assertEquals(setOf("!recent:x", "!maya:x"), NudgeStore.open(context).settings.value.dismissed.keys)
    }

    @Test
    fun decidedWithoutAskingAnyone() {
        // Nobody is signed in and no server is known here: the list's own rows and this phone's store are all there is.
        assertNull(MatrixRepository.get(context).account.value)
        val room = chat("Maya")
        val store = NudgeStore.open(context)
        fun nudges() = withNudges(listOf(room), store.settings.value, emptySet(), today, berlin).mapNotNull { it.nudge?.text }
        assertEquals(listOf("Received 3 days ago. Reply?"), nudges())
        store.dismiss(room)
        assertEquals(emptyList<String>(), nudges())
    }

    private val calls = mutableListOf<String>()

    private fun showList(dark: Boolean = false) = compose.setContent {
        val store = NudgeStore.get(context)
        val settings by store.settings.collectAsState()
        val rooms = withNudges(listOf(chat("New", days = 0), chat("Maya"), chat("Sam", days = 5, own = true)), settings, emptySet(), today, berlin)
        val actions = ConversationListActions({ _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }, {}, {}, dismissNudge = store::dismiss)
        SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) {
            HomeScreen(
                rooms = rooms, onOpen = { calls += it.name }, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> },
                onAccount = {}, onVerifyDevice = null, listActions = actions,
            )
        }
    }

    @Test
    fun theRowAsksAndCanBeDismissed() {
        showList()
        compose.onNodeWithText("Received 3 days ago. Reply?").assertIsDisplayed()
        compose.onNodeWithText("Sent 5 days ago. Follow up?").assertIsDisplayed()
        saveScreenshot(compose, "nudges")
        compose.onAllNodesWithContentDescription("Dismiss suggestion")[0].assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onAllNodesWithText("Received 3 days ago. Reply?").assertCountEquals(0)
        compose.onNodeWithText("Maya").assertIsDisplayed()
        compose.onNodeWithText("Sent 5 days ago. Follow up?").performClick()
        compose.runOnIdle { assertEquals("dismissing doesn't open, the row does", listOf("Sam"), calls) }
        compose.onNodeWithText("Sam").performTouchInput { longClick() }
        compose.onAllNodesWithContentDescription("Dismiss suggestion").assertCountEquals(0)
    }

    @Test
    @Config(fontScale = 2f)
    fun fitsAtDoubleFontSizeInTheDark() {
        showList(dark = true)
        saveScreenshot(compose, "nudges-large")
        compose.onNodeWithText("Received 3 days ago. Reply?").assertIsDisplayed()
    }

    @Test
    fun turnedOffInSettings() {
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                SettingsScreen(
                    notificationSummary = "", onNotifications = {}, sounds = true, onSounds = {}, theme = ThemeChoice.Light, onTheme = {}, linkPreviews = true, onLinkPreviews = {},
                    securitySummary = "", onSecurity = {}, onDevices = {}, onBlocked = {}, onArchived = {}, onAbout = {}, accountId = "@me:x", onBack = {},
                )
            }
        }
        compose.onNodeWithText("Quiet hours").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Suggestions").performScrollTo().performClick()
        compose.onNodeWithText("Replies and follow-ups").performClick()
        saveScreenshot(compose, "nudges-settings")
        compose.onNodeWithText("Suggest messages to reply to").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText("Suggest messages to follow up on").performClick()
        assertEquals(NudgeSettings(reply = false, followUp = false), NudgeStore.get(context).settings.value)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Nudges").assertIsDisplayed()
        compose.runOnIdle { assertEquals("Off", nudgeSummary(NudgeStore.get(context).settings.value)) }
    }
}
