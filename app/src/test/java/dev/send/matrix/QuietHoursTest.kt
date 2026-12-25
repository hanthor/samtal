package dev.send.matrix

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationRouter
import dev.send.matrix.notifications.ParsedNotification
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings → Quiet hours. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class QuietHoursTest {
    @get:Rule val compose = createComposeRule()
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val berlin = ZoneId.of("Europe/Berlin")
    private val night = QuietHours(enabled = true)

    private fun QuietHours.at(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0, zone: ZoneId = berlin) =
        activeAt(LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli(), zone)

    /** By UTC, where the local time would be ambiguous or not exist. */
    private fun QuietHours.atUtc(month: Int, day: Int, hour: Int, minute: Int) =
        activeAt(LocalDateTime.of(2026, month, day, hour, minute).toInstant(ZoneOffset.UTC).toEpochMilli(), berlin)

    @Test
    fun goesOnPastMidnight() {
        assertFalse(night.at(2026, 12, 22, 21, 59))
        assertTrue(night.at(2026, 12, 22, 22, 0))
        assertTrue(night.at(2026, 12, 23, 0, 0))
        assertTrue(night.at(2026, 12, 23, 6, 59))
        assertFalse(night.at(2026, 12, 23, 7, 0))
        assertTrue("over New Year", night.at(2027, 1, 1, 3))
        assertFalse("off", night.copy(enabled = false).at(2026, 12, 23, 0))
    }

    @Test
    fun withinADayAndTheWholeDay() {
        val work = QuietHours(enabled = true, startMinute = 9 * 60, endMinute = 17 * 60 + 30)
        assertFalse(work.at(2026, 12, 22, 8, 59))
        assertTrue(work.at(2026, 12, 22, 17, 29))
        assertFalse(work.at(2026, 12, 22, 17, 30))
        val sunday = QuietHours(enabled = true, startMinute = 0, endMinute = 0, days = setOf(DayOfWeek.SUNDAY))
        assertFalse(sunday.at(2026, 12, 26, 23, 59))
        assertTrue(sunday.at(2026, 12, 27, 0))
        assertTrue(sunday.at(2026, 12, 27, 23, 59))
        assertFalse(sunday.at(2026, 12, 28, 0))
    }

    @Test
    fun aDayIsTheOneItStartsOn() {
        val friday = night.copy(days = setOf(DayOfWeek.FRIDAY))
        assertFalse("Thursday's night", friday.at(2026, 12, 25, 3))
        assertTrue(friday.at(2026, 12, 25, 23))
        assertTrue("on into Saturday", friday.at(2026, 12, 26, 3))
        assertFalse(friday.at(2026, 12, 26, 23))
        assertFalse("no days", night.copy(days = emptySet()).at(2026, 12, 25, 23))
    }

    @Test
    fun followsTheZoneThePhoneIsIn() {
        val moment = LocalDateTime.of(2026, 12, 22, 23, 0).atZone(berlin).toInstant().toEpochMilli()
        assertTrue(night.activeAt(moment, berlin))
        assertFalse("5 PM there", night.activeAt(moment, ZoneId.of("America/New_York")))
        assertFalse("7 AM there", night.activeAt(moment, ZoneId.of("Asia/Tokyo")))
        // Tuesday evening in Berlin is Wednesday in Auckland.
        val tuesday = QuietHours(enabled = true, startMinute = 0, endMinute = 0, days = setOf(DayOfWeek.TUESDAY))
        assertTrue(tuesday.activeAt(moment, berlin))
        assertFalse(tuesday.activeAt(moment, ZoneId.of("Pacific/Auckland")))
    }

    @Test
    fun endsByTheClockWhenItChanges() {
        // Forward in the night to 29 March 2026: 7 AM is 05:00 UTC, no longer 06:00.
        assertTrue(night.atUtc(3, 29, 4, 59))
        assertFalse(night.atUtc(3, 29, 5, 0))
        // Back in the night to 25 October: 7 AM is 06:00 UTC.
        assertTrue(night.atUtc(10, 25, 5, 59))
        assertFalse(night.atUtc(10, 25, 6, 0))
    }

    @Test
    fun timesThatTheClockSkipsOrShowsTwice() {
        val half = QuietHours(enabled = true, startMinute = 2 * 60 + 30, endMinute = 5 * 60)
        // 02:30 doesn't exist on 29 March: quiet from the jump at 01:00 UTC.
        assertFalse(half.atUtc(3, 29, 0, 59))
        assertTrue(half.atUtc(3, 29, 1, 0))
        // 02:30 comes twice on 25 October: quiet from the first, 00:30 UTC, through the second.
        assertFalse(half.atUtc(10, 25, 0, 29))
        assertTrue(half.atUtc(10, 25, 0, 30))
        assertTrue(half.atUtc(10, 25, 1, 10))
        assertTrue(half.atUtc(10, 25, 3, 59))
        assertFalse(half.atUtc(10, 25, 4, 0))
        // Ending inside the hour that isn't there.
        val until = QuietHours(enabled = true, endMinute = 2 * 60 + 30)
        assertTrue(until.atUtc(3, 29, 0, 59))
        assertFalse(until.atUtc(3, 29, 1, 0))
    }

    @Test
    fun whoStillAlertsAndCalls() {
        val quiet = night.copy(allowedRooms = setOf("!family:x"), allowedPeople = setOf("@maya:x"))
        val midnight = LocalDateTime.of(2026, 12, 23, 0, 0).atZone(berlin).toInstant().toEpochMilli()
        fun silences(room: String, sender: String, call: Boolean = false, of: QuietHours = quiet, at: Long = midnight) = of.silences(room, sender, call, at, berlin)
        assertTrue(silences("!work:x", "@sam:x"))
        assertFalse("a group", silences("!family:x", "@sam:x"))
        assertFalse("a person, in any conversation", silences("!work:x", "@maya:x"))
        assertFalse("calls ring", silences("!work:x", "@sam:x", call = true))
        val noCalls = quiet.copy(callsRing = false)
        assertTrue(silences("!work:x", "@sam:x", call = true, of = noCalls))
        assertFalse("but for them", silences("!work:x", "@maya:x", call = true, of = noCalls))
        assertFalse("in the daytime", silences("!work:x", "@sam:x", call = true, of = noCalls, at = midnight + 12 * 3_600_000))
    }

    @Test
    fun keptForEachAccount() {
        val quiet = QuietHours(true, 60, 120, setOf(DayOfWeek.MONDAY), setOf("!a:x"), setOf("@m:x"), callsRing = false)
        assertEquals(quiet, parseQuietHours(quietHoursJson(quiet)))
        assertEquals(QuietHours(), parseQuietHours("nonsense"))
        assertEquals("nothing saved", QuietHours(), parseQuietHours(null))
        val store = QuietHoursStore.get(context)
        store.set("@me:x", quiet)
        assertEquals(quiet, store.of("@me:x"))
        assertEquals(QuietHours(), store.of("@other:x"))
        store.clear()
        assertEquals(QuietHours(), store.of("@me:x"))
    }

    @Test
    fun silentNotificationsStillShow() {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        // How a notification asks for no sound, vibration or pop-up: only its group's summary may alert, and it isn't one.
        fun silent(tag: String) = manager.activeNotifications.single { it.tag == tag }.notification.let { it.groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY && it.group != null }
        fun message(room: String) = ParsedNotification.Message(room, "\$$room", "@maya:x", "Maya", "Maya", isGroup = false, body = "Hi", timestampMillis = 1)
        MessageNotifier.showMessage(context, message("!loud"), "@me:x")
        MessageNotifier.showMessage(context, message("!quiet"), "@me:x", silent = true)
        assertFalse(silent("!loud"))
        assertTrue(silent("!quiet"))
        MessageNotifier.showRequest(context, ParsedNotification.Request("!invite", "@sam:x", "Sam", "Sam", direct = true), silent = true)
        assertTrue(silent("!invite"))
        fun call(room: String) = ParsedNotification.IncomingCall(room, "\$$room", "@sam:x", "Sam", "Sam", ring = true, video = false, expiresAtMillis = 0)
        IncomingCalls.show(context, call("!ring"), 30_000, silent = false)
        IncomingCalls.show(context, call("!still"), 30_000, silent = true)
        assertFalse(silent("!ring"))
        assertTrue(silent("!still"))
        fun insists(tag: String) = manager.activeNotifications.single { it.tag == tag }.notification.flags and Notification.FLAG_INSISTENT != 0
        assertTrue(insists("!ring"))
        assertFalse(insists("!still"))
    }

    @Test
    fun whatArrivesAsksTheAccountsOwnSchedule() {
        val always = QuietHours(enabled = true, startMinute = 0, endMinute = 0, allowedPeople = setOf("@maya:x"))
        QuietHoursStore.get(context).set("@me:x", always)
        fun message(from: String) = ParsedNotification.Message("!a:x", "\$1", from, "Name", "Name", isGroup = false, body = "Hi", timestampMillis = 1)
        val request = ParsedNotification.Request("!b:x", "@sam:x", "Sam", "Sam", direct = true)
        val call = ParsedNotification.IncomingCall("!a:x", "\$2", "@sam:x", "Sam", "Sam", ring = true, video = false, expiresAtMillis = 0)
        fun quiet(what: ParsedNotification, account: String? = "@me:x") = NotificationRouter.isQuiet(context, account, what)
        assertTrue(quiet(message("@sam:x")))
        assertTrue("before it is decrypted", quiet(ParsedNotification.Encrypted(message("@sam:x"))))
        assertFalse(quiet(message("@maya:x")))
        assertTrue(quiet(request))
        assertFalse("calls have their own switch", quiet(call))
        assertFalse("another account's", quiet(message("@sam:x"), "@other:x"))
        assertFalse("no account", quiet(message("@sam:x"), null))
        QuietHoursStore.get(context).set("@me:x", always.copy(callsRing = false))
        assertTrue(quiet(call))
        assertFalse(quiet(call.copy(callerId = "@maya:x")))
        QuietHoursStore.get(context).clear()
        assertFalse(quiet(message("@sam:x")))
    }

    private val conversations = listOf(
        MatrixRoom("!work:x", "Work", encrypted = true, direct = false, dmUserId = null),
        MatrixRoom("!maya:x", "Maya", encrypted = true, direct = true, dmUserId = "@maya:x"),
    )

    private fun show(start: QuietHours, dark: Boolean = false, rooms: List<MatrixRoom> = conversations, changed: (QuietHours) -> Unit = {}) = compose.setContent {
        var quiet by remember { mutableStateOf(start) }
        SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) { QuietHoursPage(quiet, rooms, onChange = { quiet = it; changed(it) }, onBack = {}) }
    }

    @Test
    fun setUpInSettings() {
        var last = QuietHours()
        show(last) { last = it }
        compose.onNodeWithText("From").assertDoesNotExist()
        compose.onNodeWithText("Use quiet hours").performClick()
        compose.onNodeWithText("7:00", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Sunday").performClick()
        compose.onNodeWithText("Calls still ring").performClick()
        saveScreenshot(compose, "quiet-hours")
        compose.runOnIdle { assertEquals(QuietHours(enabled = true, days = DayOfWeek.entries.toSet() - DayOfWeek.SUNDAY, callsRing = false), last) }
        compose.onNodeWithText("To").performClick()
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Type the time").performClick()
        compose.onNodeWithText("Set").performClick()
        compose.onNodeWithText("Still alert").performClick()
        compose.onNode(hasText("Work") and isToggleable()).assertIsOff().performClick()
        compose.onNodeWithText("Maya").performClick()
        saveScreenshot(compose, "quiet-hours-people")
        compose.runOnIdle { assertEquals(setOf("!work:x") to setOf("@maya:x"), last.allowedRooms to last.allowedPeople) }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Work, Maya").assertIsDisplayed()
    }

    /** Allowed as groups, before a bridge made them chats of two; the same person has a second room. */
    @Test
    fun aChatThatGotAPersonCanStillBeSilenced() {
        val maya = conversations[1]
        var last = night.copy(allowedRooms = setOf("!maya:x", "!old:x"), allowedPeople = setOf("@maya:x"))
        show(last, rooms = listOf(maya, maya.copy(id = "!old:x"))) { last = it }
        compose.onNodeWithText("Maya").assertIsDisplayed()
        compose.onNodeWithText("Still alert").performClick()
        compose.onNode(hasText("Maya") and isToggleable()).assertIsOn().performClick()
        compose.runOnIdle { assertEquals(emptySet<String>() to emptySet<String>(), last.allowedRooms to last.allowedPeople) }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Nobody").assertIsDisplayed()
    }

    @Test
    fun aRoomAllowedBeforeItHadAPersonShowsAsChosen() {
        var last = night.copy(allowedRooms = setOf("!old:x"))
        show(last, rooms = listOf(conversations[1], conversations[1].copy(id = "!old:x"))) { last = it }
        compose.onNodeWithText("Maya").assertIsDisplayed()
        compose.onNodeWithText("Still alert").performClick()
        compose.onNode(hasText("Maya") and isToggleable()).assertIsOn().performClick()
        compose.runOnIdle { assertEquals(emptySet<String>(), last.allowedRooms) }
    }

    @Test
    @Config(fontScale = 2f)
    fun fitsAtDoubleFontSizeInTheDark() {
        show(night.copy(days = emptySet()), dark = true)
        saveScreenshot(compose, "quiet-hours-large")
        compose.onNodeWithText("Calls still ring").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theSettingsRowSaysWhen() {
        assertEquals("Off", quietHoursSummary(context, QuietHours()))
        assertEquals("No days chosen", quietHoursSummary(context, night.copy(days = emptySet())))
        val weekend = quietHoursSummary(context, night.copy(days = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)))
        assertTrue(weekend, weekend.startsWith("10:00") && weekend.endsWith("Sun, Sat"))
    }
}
