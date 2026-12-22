package dev.send.matrix

import android.app.Application
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationRouter
import dev.send.matrix.notifications.ParsedNotification
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** Snooze: a conversation leaves the list until later. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class SnoozeTest {
    @get:Rule val compose = createComposeRule()
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val now = 1_000_000_000L
    private val calls = mutableListOf<String>()

    private fun room(name: String, at: Long?, pinned: Boolean = false, own: Boolean = false, unread: Int = 0) = MatrixRoom(
        "!${name.lowercase()}:x", name, encrypted = true, direct = true, lastMessage = "See you there", lastTimestampMillis = at, pinned = pinned, lastMessageOwn = own, unreadCount = unread,
    )

    private fun id(name: String) = "!${name.lowercase()}:x"

    private fun shot(name: String) {
        val folder = System.getProperty("send.screenshots")?.takeIf { it.isNotBlank() } ?: return
        compose.waitForIdle()
        val file = File(folder, "$name.png").apply { parentFile?.mkdirs() }
        // A sheet is a window of its own, drawn from its view.
        val sheet = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
        val picture = if (sheet != null) Bitmap.createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888).also { compose.runOnUiThread { sheet.draw(Canvas(it)) } }
        else compose.onAllNodes(SemanticsMatcher("is root") { it.isRoot })[0].captureToImage().asAndroidBitmap()
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun show(dark: Boolean = false, content: @Composable () -> Unit) =
        compose.setContent { SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) { content() } }

    private fun options(at: LocalDateTime, zone: String = "Europe/Berlin") =
        snoozeOptions(at.atZone(ZoneId.of(zone))).associate { it.label to it.at.toLocalDateTime() }

    @Test
    fun offersTimesThatSayDifferentThings() {
        // 2026-12-22 is a Tuesday.
        assertEquals(
            mapOf(
                "Later today" to LocalDateTime.of(2026, 12, 22, 18, 0),
                "Tomorrow" to LocalDateTime.of(2026, 12, 23, 8, 0),
                "This weekend" to LocalDateTime.of(2026, 12, 26, 8, 0),
                "Next week" to LocalDateTime.of(2026, 12, 28, 8, 0),
            ),
            options(LocalDateTime.of(2026, 12, 22, 10, 0)),
        )
        assertEquals("in the evening, still today", LocalDateTime.of(2026, 12, 22, 21, 0), options(LocalDateTime.of(2026, 12, 22, 17, 0))["Later today"])
        assertNull("too late for today", options(LocalDateTime.of(2026, 12, 22, 20, 0))["Later today"])
        assertEquals("on Friday the weekend is tomorrow", setOf("Later today", "Tomorrow", "Next week"), options(LocalDateTime.of(2026, 12, 25, 10, 0)).keys)
        assertEquals("on Saturday it is here", setOf("Later today", "Tomorrow", "Next week"), options(LocalDateTime.of(2026, 12, 26, 10, 0)).keys)
        assertEquals("on Sunday next week is tomorrow", setOf("Later today", "Tomorrow"), options(LocalDateTime.of(2026, 12, 27, 10, 0)).keys)
    }

    @Test
    fun afterMidnightThisMorningIsOfferedToo() {
        val night = options(LocalDateTime.of(2026, 12, 23, 0, 30))
        assertEquals(LocalDateTime.of(2026, 12, 23, 8, 0), night["This morning"])
        assertEquals(LocalDateTime.of(2026, 12, 24, 8, 0), night["Tomorrow"])
        assertEquals("over New Year", LocalDateTime.of(2027, 1, 1, 8, 0), options(LocalDateTime.of(2026, 12, 31, 23, 59))["Tomorrow"])
    }

    @Test
    fun newYearsDayIsTomorrow() {
        fun at(day: LocalDateTime) = day.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val label = scheduleLabel(context, at(LocalDateTime.of(2027, 1, 1, 8, 0)), at(LocalDateTime.of(2026, 12, 31, 20, 0)))
        assertTrue(label, label.startsWith("Tomorrow"))
    }

    @Test
    fun morningIsEightOClockAcrossClockChanges() {
        val zone = ZoneId.of("Europe/Berlin")
        // The clocks go forward in the night to 29 March 2026 and back in the night to 25 October.
        for ((day, hours) in listOf(LocalDateTime.of(2026, 3, 28, 12, 0) to 19L, LocalDateTime.of(2026, 10, 24, 12, 0) to 21L)) {
            val from = day.atZone(zone)
            val tomorrow = snoozeOptions(from).single { it.label == "Tomorrow" }.at
            assertEquals(8, tomorrow.hour)
            assertEquals(hours, java.time.Duration.between(from, tomorrow).toHours())
        }
        // The same moment is another day, with other times, elsewhere.
        val moment = ZonedDateTime.of(2026, 12, 22, 23, 0, 0, 0, zone)
        assertEquals(23, snoozeOptions(moment).single { it.label == "Tomorrow" }.at.dayOfMonth)
        assertEquals(24, snoozeOptions(moment.withZoneSameInstant(ZoneId.of("Asia/Tokyo"))).single { it.label == "Tomorrow" }.at.dayOfMonth)
    }

    @Test
    fun staysInTheAccountDataBesideTheThemeAndTheTimedMute() {
        val settings = mapOf(
            "!a:x" to ChatSettings(theme = "Teal", mutedUntilMillis = now + 5, snooze = Snooze(now + 1, 7, keep = true)),
            "!b:x" to ChatSettings(snooze = Snooze(now - 1, 7, returned = true)),
            "!old:x" to ChatSettings(snooze = Snooze(now - 8 * 86_400_000L, 7, returned = true)),
        )
        assertEquals("a finished one is remembered for a week", settings - "!old:x", parseChatSettings(chatSettingsJson(settings, now), now))
        val older = parseChatSettings("""{"rooms":{"!a:x":{"snoozed_until":${now + 5}}}}""", now)
        assertEquals("what older versions call a snooze is the timed mute", ChatSettings(mutedUntilMillis = now + 5), older["!a:x"])
    }

    @Test
    fun leavesTheListAndComesBackToTheTop() {
        val rooms = listOf(room("Pinned", now - 900, pinned = true), room("New", now - 10), room("Maya", now - 500), room("Old", now - 800))
        val settings = mapOf(id("Maya") to ChatSettings(snooze = Snooze(now, now - 500)))
        fun inbox(at: Long, list: List<MatrixRoom> = rooms) = inboxConversations(withSnoozes(list, settings, at), emptySet()).map { it.name }
        assertEquals(listOf("Pinned", "New", "Old"), inbox(now - 1))
        assertEquals(listOf("Maya"), snoozedConversations(withSnoozes(rooms, settings, now - 1), emptySet(), emptySet()).map { it.name })
        assertEquals("at its time, above what is older", listOf("Pinned", "Maya", "New", "Old"), inbox(now))
        assertEquals("below what came after", listOf("Pinned", "Later", "Maya", "New", "Old"), inbox(now + 50, listOf(rooms[0], room("Later", now + 20)) + rooms.drop(1)))
        assertTrue("no snoozes: the same list", withSnoozes(rooms, mapOf("!x" to ChatSettings(theme = "Teal")), now) === rooms)
    }

    @Test
    fun aNewMessageBringsItBackUnlessItShouldStay() {
        val room = room("Maya", now - 500)
        val leaves = snoozeOf(room, SnoozeFor(now + 100))
        val stays = snoozeOf(room, SnoozeFor(now + 100, keep = true))
        assertTrue(leaves.hides(now - 500, now))
        assertFalse(leaves.hides(now - 499, now))
        assertTrue(stays.hides(now - 1, now))
        assertFalse(stays.hides(now - 1, now + 100))
        assertTrue("its messages don't notify", stays.holdsBackAt(now))
        assertFalse(stays.holdsBackAt(now + 100))
        assertFalse("a message that brings it back does", leaves.holdsBackAt(now))
        val settings = mapOf(room.id to ChatSettings(theme = "Teal", snooze = leaves))
        assertEquals(ChatSettings(theme = "Teal"), withoutEndedSnoozes(settings, listOf(room.copy(lastTimestampMillis = now)))[room.id])
        assertEquals(settings, withoutEndedSnoozes(settings, listOf(room)))
        assertTrue("the homeserver's time for a message just sent", snoozeOf(room("Maya", now, own = true), SnoozeFor(now + 100_000)).hides(now + 900, now + 1_000))
        assertTrue("a conversation without messages", snoozeOf(null, SnoozeFor(now + 100), now).hides(null, now))
    }

    @Test
    fun oneDeviceMarksItUnreadAndEachNotifies() {
        val snooze = Snooze(now, now - 500)
        val read = room("Maya", now - 500)
        val hour = 3_600_000L
        assertEquals(SnoozeReturn.BringBack, snoozeReturn(snooze, read, listed = true, now))
        assertEquals("after days without power as well", SnoozeReturn.BringBack, snoozeReturn(snooze, read, listed = true, now + 100 * hour))
        assertEquals("a message came first", SnoozeReturn.Drop, snoozeReturn(snooze, room("Maya", now - 1), listed = true, now))
        assertEquals("archived since", SnoozeReturn.Drop, snoozeReturn(snooze, read, listed = false, now))
        assertEquals("left since", SnoozeReturn.Drop, snoozeReturn(snooze, null, listed = false, now))
        val returned = snooze.copy(returned = true)
        assertEquals("the unread mark may not be here yet", SnoozeReturn.Notify, snoozeReturn(returned, read, listed = true, now + 1))
        assertEquals("read elsewhere", SnoozeReturn.Nothing, snoozeReturn(returned, read, listed = true, now + hour))
        assertEquals("unread still", SnoozeReturn.Notify, snoozeReturn(returned, read.copy(markedUnread = true), listed = true, now + hour))
        assertEquals("long ago", SnoozeReturn.Nothing, snoozeReturn(returned, read.copy(markedUnread = true), listed = true, now + 48 * hour))
    }

    @Test
    fun aJobWaitsForEachTime() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        val settings = mapOf(
            "!a:x" to ChatSettings(snooze = Snooze(now + 5_000, 0)),
            "!b:x" to ChatSettings(snooze = Snooze(now + 5_000, 0)),
            "!c:x" to ChatSettings(snooze = Snooze(now + 9_000, 0)),
            "!d:x" to ChatSettings(snooze = Snooze(now - 9_000, 0, returned = true)),
        )
        fun waiting() = WorkManager.getInstance(context).getWorkInfosByTag("snooze-return").get().filter { !it.state.isFinished }
        repeat(2) { SnoozeReturns.schedule(context, settings, now) }
        assertEquals(listOf(5_000L, 9_000L), waiting().map { it.initialDelayMillis }.sorted())
        SnoozeReturns.clear(context)
        assertEquals(0, waiting().size)
    }

    @Test
    fun itsReturnNotifiesOnceAndKeepsQuietOnTheLockScreen() {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        SnoozeReturns.showReturned(context, room("Maya", now))
        val shown = context.getSystemService(NotificationManager::class.java).activeNotifications.single()
        assertEquals("opening the conversation clears it", id("Maya") to MessageNotifier.NOTIFICATION_ID, shown.tag to shown.id)
        assertEquals("Maya", shown.notification.extras.getString("android.title"))
        assertFalse(shown.notification.publicVersion.extras.toString().contains("See you there"))
        assertTrue(NotificationRouter.claimSnoozeReturn(context, "!a:x", now))
        assertFalse(NotificationRouter.claimSnoozeReturn(context, "!a:x", now))
        assertTrue("snoozed again", NotificationRouter.claimSnoozeReturn(context, "!a:x", now + 1))
    }

    @Test
    fun aMessageNotificationOffersSnooze() {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        MessageNotifier.showMessage(
            context,
            ParsedNotification.Message("!a:x", "\$1", "@maya:x", "Maya", "Maya", isGroup = false, roomEncrypted = true, body = "Hi", timestampMillis = now),
            "@me:x",
        )
        val actions = context.getSystemService(NotificationManager::class.java).activeNotifications.single().notification.actions
        assertEquals(listOf("Mark as read", "Reply", "Snooze"), actions.map { it.title.toString() })
        val intent = shadowOf(actions.last().actionIntent).savedIntent
        assertEquals(SnoozeActivity::class.java.name, intent.component?.className)
        assertEquals("!a:x", intent.getStringExtra(MessageNotifier.EXTRA_ROOM_ID))
    }

    private val actions = ConversationListActions(
        { _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }, {}, {},
        snooze = { rooms, choice -> calls += "${rooms.joinToString { it.name }}:${choice?.keep}" },
    )

    @Composable
    private fun Home(rooms: List<MatrixRoom>, swipes: SwipeActions = SwipeActions()) = HomeScreen(
        rooms = rooms, onOpen = {}, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = {}, onCreateGroup = { _, _ -> },
        onAccount = {}, onVerifyDevice = null, listActions = actions, swipeActions = swipes,
    )

    @Test
    fun theSelectionBarAsksUntilWhenAndOffersUndo() {
        show { Home(listOf(room("Maya", System.currentTimeMillis()), room("Sam", 1))) }
        compose.onNodeWithText("Maya").performTouchInput { longClick() }
        compose.onNodeWithContentDescription("Snooze").performClick()
        compose.onNodeWithText("Snooze until").assertIsDisplayed()
        shot("snooze-sheet")
        compose.onNodeWithText("Bring it back early for a new message").performClick()
        compose.onNodeWithText("Tomorrow", substring = true).performClick()
        compose.runOnIdle { assertEquals(listOf("Maya:true"), calls) }
        compose.onNodeWithText("Snoozed until tomorrow", substring = true).assertIsDisplayed()
        shot("snooze-undo")
        compose.onNodeWithText("Undo").performClick()
        compose.runOnIdle { assertEquals(listOf("Maya:true", "Maya:null"), calls) }
    }

    @Test
    fun aSwipeSnoozes() {
        show { Home(listOf(room("Maya", 1)), SwipeActions(start = SwipeAction.Snooze, end = SwipeAction.Archive)) }
        compose.onNodeWithText("Maya").performTouchInput { swipeRight() }
        compose.onNodeWithText("Tomorrow", substring = true).performClick()
        compose.runOnIdle { assertEquals(listOf("Maya:false"), calls) }
        compose.onNodeWithText("Maya").assertIsDisplayed()
    }

    @Test
    fun theSearchStillFindsIt() {
        val until = System.currentTimeMillis() + 3_600_000
        show { Home(listOf(room("Maya", 1).copy(snoozedUntilMillis = until), room("Sam", 1))) }
        compose.onNodeWithText("Sam").assertIsDisplayed()
        compose.onAllNodesWithText("Maya").assertCountEquals(0)
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput("may")
        compose.onNodeWithText("Maya").assertIsDisplayed()
        compose.onNodeWithContentDescription("Snoozed").assertIsDisplayed()
        shot("snooze-search")
        compose.onNodeWithText("Maya").performTouchInput { longClick() }
        compose.onNodeWithContentDescription("Unsnooze").performClick()
        compose.runOnIdle { assertEquals(listOf("Maya:null"), calls) }
    }

    @Composable
    private fun Snoozed(rooms: List<MatrixRoom>) =
        SnoozedScreen(rooms, emptySet(), snooze = { room, choice -> calls += "${room.name}:${choice?.keep}" }, onOpen = { calls += "open:${it.name}" }, onBack = {})

    private fun waiting() = listOf(
        room("Maya", System.currentTimeMillis() - 7_200_000, unread = 2).copy(snoozedUntilMillis = System.currentTimeMillis() + 86_400_000),
        room("Camping", System.currentTimeMillis() - 90_000_000).copy(snoozedUntilMillis = System.currentTimeMillis() + 9 * 86_400_000L),
    )

    @Test
    fun theSnoozedScreenSaysWhenAndBringsBack() {
        show { Snoozed(waiting()) }
        shot("snoozed")
        compose.onNode(hasText("Until tomorrow", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("Maya").performClick()
        compose.onAllNodesWithText("Unsnooze").onFirst().performClick()
        compose.onAllNodesWithText("Change").onFirst().performClick()
        compose.onNodeWithText("Tomorrow", substring = true).performClick()
        compose.runOnIdle { assertEquals(listOf("open:Maya", "Maya:null", "Maya:false"), calls) }
    }

    @Test
    @Config(fontScale = 2f)
    fun fitsAtDoubleFontSizeInTheDark() {
        show(dark = true) { Snoozed(waiting()) }
        shot("snoozed-large-dark")
        compose.onAllNodesWithText("Unsnooze").onFirst().performClick()
        compose.onAllNodesWithText("Change").onFirst().performClick()
        shot("snooze-sheet-large")
        compose.onNodeWithText("Tomorrow", substring = true).assertIsDisplayed()
    }

    @Test
    fun nothingSnoozed() {
        show { Snoozed(emptyList()) }
        compose.onNodeWithText("Conversations you snooze wait here until their time").assertIsDisplayed()
    }
}
