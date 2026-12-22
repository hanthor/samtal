package dev.send.matrix

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationRouter
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Send's places in Android outside its own screens, with real conversations: the widget in a real widget host, shortcuts,
 * the live location service, and what WorkManager does at its time also when Send was closed.
 */
@RunWith(AndroidJUnit4::class)
class ZZSystemSurfacesIntegrationTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        android.Manifest.permission.POST_NOTIFICATIONS,
        android.Manifest.permission.ACCESS_COARSE_LOCATION,
        android.Manifest.permission.ACCESS_FINE_LOCATION,
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val repository get() = MatrixRepository.get(context)
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private var bob: TestBob? = null
    private var host: AppWidgetHost? = null

    @After
    fun tearDown() {
        host?.let { host ->
            instrumentation.runOnMainSync { host.stopListening(); host.deleteHost() }
            shellCommand("appwidget revokebind --package ${context.packageName} --user 0")
        }
        LiveLocationSharing.get(context).run { shares.value.forEach { stop(it.roomId) } }
        MessageReminders.get(context).clear()
        ScheduledMessages.get(context).clear()
        notifications.activeNotifications.filter { it.id == MessageNotifier.REMINDER_ID }.forEach { notifications.cancel(it.tag, it.id) }
        bob?.close()
    }

    private fun signInAndMeetBob(name: String): String {
        composeRule.signInAsAliceIfNeeded()
        waitUntil("Alice's session", { "account=${repository.account.value}" }) { repository.account.value != null }
        val roomId = runBlocking { repository.createEncryptedGroup(name, listOf(BOB)) }
        bob = TestBob(context, "matrix-surfaces-bob").also { it.join(roomId) }
        waitUntil("the group in Alice's list", ::state) { repository.joinedRooms.value.any { it.id == roomId && it.encrypted } }
        return roomId
    }

    @Test
    fun theWidgetShowsAndOpensConversationsAndShortcutsLeadThere() {
        val name = "Widget check"
        val roomId = signInAndMeetBob(name)
        val widget = addWidget()
        composeRule.leaveApp()

        // Bob writes while Send is off the screen: the home screen says so.
        val body = "For the widget ${System.currentTimeMillis()}"
        checkNotNull(bob).send(roomId, body)
        waitUntil("the message in the widget", { "widget=${rows(widget)} ${state()}" }, 90_000) { rows(widget).any { name in it && body in it && "1" in it } }

        // What the widget keeps for the next start is sealed.
        val kept = checkNotNull(context.getSharedPreferences("matrix_session_locator", Context.MODE_PRIVATE).getString("sealed_widget", null)) { "Nothing kept for the widget" }
        assertTrue("readable: $kept", name !in kept && body !in kept && roomId !in kept)
        assertTrue(checkNotNull(repository.loadSealed("widget")).contains(name))

        // The conversation is a long-lived shortcut to Android, which the share sheet and the notification use.
        waitUntil("the conversation's shortcut", ::state, 30_000) { conversationShortcuts().any { it == roomId } }

        // A tap on the row opens that conversation, and reading it takes the count away.
        val launcher = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        PendingIntent.getActivity(context, WIDGET_HOST_ID, launcher, PendingIntent.FLAG_IMMUTABLE).tap(context)
        waitUntil("Send to be back on the screen", ::state, 30_000) { composeRule.activityRule.scenario.state == Lifecycle.State.RESUMED }
        tapRow(widget, name)
        composeRule.waitUntilShown("the tapped conversation", ::state) {
            NotificationRouter.visibleRoomId == roomId && composeRule.onAllNodesWithText(body).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntilShown("the count to go", { "widget=${rows(widget)} ${state()}" }) { rows(widget).any { name in it && body in it && "1" !in it } }

        // New chat on a long press of Send's icon.
        val newChat = context.getSystemService(ShortcutManager::class.java).manifestShortcuts.single()
        assertEquals("new_chat", newChat.id)
        context.startActivity(Intent(newChat.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        composeRule.waitUntilShown("the New chat page", ::state) { composeRule.onAllNodesWithText("Create group").fetchSemanticsNodes().isNotEmpty() }

        // What sign-out does, also for a shortcut that newer ones have pushed out while Android still holds on to it.
        ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(roomId))
        MessageNotifier.clearAll(context)
        waitUntil("the shortcuts to go", { "shortcuts=${conversationShortcuts()}" }, 10_000) { conversationShortcuts().isEmpty() }
    }

    @Test
    fun liveLocationRunsBehindItsNotificationUntilStoppedThere() {
        val roomId = signInAndMeetBob("Live location service")
        val bobsRoom = checkNotNull(bob).room(roomId)
        waitUntil("Bob to be allowed to follow", ::state) { runCatching { runBlocking { repository.canShareLiveLocation(bobsRoom) } }.getOrDefault(false) }
        val seen = AtomicReference<List<LiveShare>>(emptyList())
        val scope = CoroutineScope(Dispatchers.IO)
        try {
            scope.launch { repository.liveShares(bobsRoom).collect { seen.set(it) } }
            val sharing = LiveLocationSharing.get(context)
            runBlocking { sharing.start(roomId, "Live location service", SharedLocation(52.52, 13.405, 12.0), 15.minutes) }
            waitUntil("the service's notification", ::state, 30_000) { liveLocation() != null }
            val shown = checkNotNull(liveLocation()).notification
            assertTrue("no foreground service: ${shown.flags}", shown.flags and Notification.FLAG_FOREGROUND_SERVICE != 0)
            assertEquals(Notification.CATEGORY_LOCATION_SHARING, shown.category)

            // The service sends on its own, with Send off the screen.
            composeRule.leaveApp()
            waitUntil("Bob to see where Alice is", { "seen=${seen.get()} ${state()}" }, 90_000) { seen.get().singleOrNull()?.location != null }

            shown.actions.single { it.title.toString() == "Stop sharing" }.actionIntent.send()
            waitUntil("the service to stop", ::state, 30_000) { liveLocation() == null }
            assertTrue(sharing.shares.value.isEmpty())
            waitUntil("Bob to see it end", { "seen=${seen.get()}" }) { seen.get().isEmpty() }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun remindersAndScheduledMessagesComeAlsoWhenSendIsClosed() {
        val roomId = signInAndMeetBob("Timed check")
        val stamp = System.currentTimeMillis()
        val body = "Remember this $stamp"
        val eventId = checkNotNull(bob).send(roomId, body)
        composeRule.leaveApp()

        // Its time comes while Send is in the background; a tap opens the conversation.
        MessageReminders.get(context).set(MessageReminder(roomId, eventId, "Timed check", body, System.currentTimeMillis() + 2_000))
        waitUntil("the reminder", ::state, 90_000) { reminder(eventId) != null }
        checkNotNull(reminder(eventId)).notification.contentIntent.tap(context)
        composeRule.waitUntilShown("the reminder's conversation", ::state) {
            NotificationRouter.visibleRoomId == roomId && composeRule.onAllNodesWithText(body).fetchSemanticsNodes().isNotEmpty()
        }
        notifications.cancel(eventId, MessageNotifier.REMINDER_ID)
        composeRule.leaveApp()

        // As after process death: nothing of the session is in memory when WorkManager starts the jobs.
        runBlocking { repository.close() }
        assertNull(repository.account.value)
        val scheduled = "Written earlier $stamp"
        MessageReminders.get(context).set(MessageReminder(roomId, eventId, "Timed check", body, System.currentTimeMillis() + 2_000))
        ScheduledMessages.get(context).schedule(roomId, scheduled, System.currentTimeMillis() + 2_000)
        waitUntil("Bob to read the scheduled message", ::state, 120_000) { checkNotNull(bob).saw(scheduled) != null }
        assertEquals(ALICE, checkNotNull(checkNotNull(bob).saw(scheduled)).sender)
        waitUntil("the scheduled message to leave the list", ::state, 30_000) { ScheduledMessages.get(context).messages.value.isEmpty() }
        waitUntil("the reminder after the restart", ::state, 90_000) { reminder(eventId) != null }
        assertTrue(MessageReminders.get(context).reminders.value.isEmpty())
    }

    /** Puts Send's widget on a home screen that this process plays. */
    private fun addWidget(): AppWidgetHostView {
        shellCommand("appwidget grantbind --package ${context.packageName} --user 0")
        val manager = AppWidgetManager.getInstance(context)
        val provider = ComponentName(context, ConversationWidget::class.java)
        return onMain {
            val host = AppWidgetHost(context, WIDGET_HOST_ID).also { this.host = it }
            host.startListening()
            val id = host.allocateAppWidgetId()
            check(manager.bindAppWidgetIdIfAllowed(id, provider)) { "Android didn't let the test add the widget" }
            host.createView(context, id, checkNotNull(manager.getAppWidgetInfo(id)))
        }
    }

    /** Runs [work] on the main thread; what it throws fails the test, not the whole process. */
    private fun <T> onMain(work: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(work) }
        return checkNotNull(result).getOrThrow()
    }

    /** Every row of the widget as the texts it shows. */
    private fun rows(widget: AppWidgetHostView): List<List<String>> = onList(widget) { list ->
        List(list.adapter?.count ?: 0) { index -> texts(list.adapter.getView(index, null, list)) }
    }.orEmpty()

    private fun tapRow(widget: AppWidgetHostView, name: String) {
        val tapped = onList(widget) { list ->
            val index = (0 until (list.adapter?.count ?: 0)).firstOrNull { name in texts(list.adapter.getView(it, null, list)) } ?: return@onList false
            // The row on screen: one made for this has no list around it, which Android wants for the row's own intent.
            val row = list.getChildAt(index - list.firstVisiblePosition) ?: return@onList false
            list.performItemClick(row, index, list.adapter.getItemId(index))
        }
        assertEquals("the row took no tap", true, tapped)
    }

    private fun <T> onList(widget: AppWidgetHostView, read: (ListView) -> T): T? = onMain {
        widget.measure(View.MeasureSpec.makeMeasureSpec(1_000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1_600, View.MeasureSpec.EXACTLY))
        widget.layout(0, 0, 1_000, 1_600)
        widget.findViewById<ListView>(R.id.widget_list)?.let(read)
    }

    private fun texts(view: View): List<String> = when {
        view.visibility != View.VISIBLE -> emptyList()
        view is TextView -> listOf(view.text.toString())
        view is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun conversationShortcuts(): List<String> =
        ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_CACHED).map { it.id }

    private fun reminder(eventId: String): StatusBarNotification? = notifications.activeNotifications.firstOrNull { it.id == MessageNotifier.REMINDER_ID && it.tag == eventId }

    private fun liveLocation(): StatusBarNotification? = notifications.activeNotifications.firstOrNull { it.notification.channelId == "live_location" }

    private fun state(): String =
        "visible=${NotificationRouter.visibleRoomId} account=${repository.account.value?.userId} active=${notifications.activeNotifications.map { "${it.tag}/${it.id}" }} " +
            "shares=${LiveLocationSharing.get(context).shares.value} scheduled=${ScheduledMessages.get(context).messages.value} " +
            "rooms=${repository.joinedRooms.value.map { "${it.name}:${it.unreadCount}:${it.lastMessage}" }} $bob"

    private companion object {
        const val WIDGET_HOST_ID = 4_711
    }
}
