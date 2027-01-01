package dev.send.matrix

import android.app.Activity
import android.app.Application
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dev.send.matrix.calls.CallActivity
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationActionReceiver
import dev.send.matrix.notifications.NotificationActionWorker
import dev.send.matrix.notifications.NotificationContent
import dev.send.matrix.notifications.NotificationRouter
import dev.send.matrix.notifications.ParsedNotification
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Stands in for the provider, whose own update needs a session. */
class QuietWidget : android.appwidget.AppWidgetProvider()

/** The app lock with the real activities: every way into Send, and everything Send shows outside itself. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class AppLockTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var now = 1_000_000L
    private var answer: Unlock = Unlock.Cancelled
    private val asked = mutableListOf<String>()
    private lateinit var lock: AppLock
    private val maya = "!maya:example.org"

    /** Send's process starts (again), with what was saved. */
    private fun startProcess() {
        lock = AppLock(context, clock = { now })
        lock.authenticator = Authenticator { _, title -> asked += title; answer }
        AppLock.use(lock)
    }

    private fun lockAfter(after: LockAfter) {
        startProcess()
        lock.setAfter(after)
        startProcess()
    }

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        startProcess()
    }

    @After
    fun forget() {
        context.getSharedPreferences("send_lock", Context.MODE_PRIVATE).edit().clear().commit()
        startProcess()
        NotificationRouter.openRoomId = null
    }

    private fun assertOnlyLockScreen(way: String) {
        compose.waitForIdle()
        assertEquals(way, 1, compose.onAllNodesWithTag(LOCK_SCREEN_TAG).fetchSemanticsNodes().size)
        compose.onNodeWithText("Samtal is locked").assertIsDisplayed()
        // Nothing of Send itself, not even its welcome page.
        compose.onAllNodesWithText("Get started").assertCountEquals(0)
    }

    private fun message(text: String = "See you at eight") = ParsedNotification.Message(
        maya, "\$1", "@maya:example.org", "Maya Lin", "Maya Lin", isGroup = false, body = text, timestampMillis = 1_000,
    )

    private fun call(expires: Long = System.currentTimeMillis() + 60_000) =
        ParsedNotification.IncomingCall(maya, "\$call", "@maya:example.org", "Maya Lin", "Maya Lin", ring = true, video = false, expiresAtMillis = expires)

    private val shade: List<StatusBarNotification> get() = context.getSystemService(NotificationManager::class.java).activeNotifications.toList()
    private fun posted(id: Int = MessageNotifier.NOTIFICATION_ID) = shade.firstOrNull { it.id == id }?.notification

    /** Everything a notification carries that something may show or read out. */
    private fun said(notification: android.app.Notification?): String {
        val extras = checkNotNull(notification).extras
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        return (extras.keySet().map { key -> @Suppress("DEPRECATION") extras.get(key) } +
            style?.messages.orEmpty().flatMap { listOf(it.text, it.person?.name, it.person?.key, it.person?.uri) } +
            style?.conversationTitle + notification.tickerText + notification.shortcutId).joinToString(" | ")
    }

    // ---- Ways in ----

    @Test
    fun everyWayInShowsOnlyTheLockScreen() {
        lockAfter(LockAfter.AtOnce)
        val share = kotlinx.coroutines.runBlocking { ShareTarget.stage(context, Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Shared secret")) }!!
        val ways = mapOf(
            "launcher" to Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN),
            "notification or shortcut" to MessageNotifier.conversationIntent(context, maya),
            "reminder" to MessageNotifier.conversationIntent(context, maya).putExtra(MessageNotifier.EXTRA_EVENT_ID, "\$1"),
            "widget row" to Intent(context, MainActivity::class.java).setAction(MessageNotifier.ACTION_OPEN_CONVERSATION).putExtra(MessageNotifier.EXTRA_ROOM_ID, maya),
            "new chat (launcher shortcut, widget)" to Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_NEW_CHAT),
            "message request" to Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_REQUESTS),
            "group of notifications" to MainActivity.chatsIntent(context),
            "call back" to IncomingCalls.callBackIntent(context, maya, video = false),
            "share" to ShareTarget.openIntent(context, share.id),
            "bubble" to MessageNotifier.bubbleIntent(context, maya),
        )
        // Calling back asks Android to dismiss its own lock screen first, which Robolectric only plays along with while there is one.
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        for ((way, intent) in ways) {
            asked.clear()
            ActivityScenario.launch<MainActivity>(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
                assertOnlyLockScreen(way)
                assertEquals(way, listOf("Unlock Samtal"), asked)
                // What was asked for waits behind the lock.
                it.onActivity { activity ->
                    if (intent.action == MessageNotifier.ACTION_OPEN_CONVERSATION) assertEquals(way, maya, activity.pendingConversation.value)
                    if (way == "share") assertEquals("Shared secret", activity.pendingShare.value?.text)
                    if (way == "bubble") assertTrue(activity is BubbleActivity)
                }
                assertNull(way, NotificationRouter.openRoomId)
            }
        }
    }

    @Test
    fun theShareSheetLeadsToTheLockedSend() {
        lockAfter(LockAfter.AtOnce)
        val intent = Intent(context, ShareActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Shared secret").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<ShareActivity>(intent).use { }
        val next = generateSequence { shadowOf(context).nextStartedActivity }.first { it.action == ShareTarget.ACTION_SHARE }
        assertEquals(ComponentName(context, MainActivity::class.java), next.component)
        ActivityScenario.launch<MainActivity>(next).use { assertOnlyLockScreen("share") }
    }

    @Test
    fun aNewIntentWhileLockedDoesNotGetPast() {
        lockAfter(LockAfter.AtOnce)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.startActivity(MessageNotifier.conversationIntent(context, maya)) }
            assertOnlyLockScreen("new intent")
        }
    }

    @Test
    fun unlockingShowsSendAndAWrongFingerDoesNot() {
        lockAfter(LockAfter.AtOnce)
        ActivityScenario.launch(MainActivity::class.java).use {
            assertOnlyLockScreen("cancelled")
            answer = Unlock.Failed("Too many attempts. Try again later.")
            compose.onNodeWithText("Unlock").performClick()
            compose.onNodeWithText("Too many attempts. Try again later.").assertIsDisplayed()
            assertOnlyLockScreen("failed")
            answer = Unlock.Done
            compose.onNodeWithText("Unlock").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag(LOCK_SCREEN_TAG).fetchSemanticsNodes().isEmpty() }
            assertFalse(lock.locked)
        }
    }

    @Test
    fun aPhoneWithoutScreenLockStaysLockedAndSaysWhatToDo() {
        lockAfter(LockAfter.AtOnce)
        // The real prompt: this phone has no screen lock.
        lock.authenticator = SystemAuthenticator
        ActivityScenario.launch(MainActivity::class.java).use {
            assertOnlyLockScreen("no screen lock")
            compose.onNodeWithText("no longer has a screen lock", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Open settings").assertIsDisplayed()
        }
    }

    @Test
    fun theScreenLockIsEnoughWithoutAFingerprintReader() {
        assertTrue(UNLOCK_WITH and android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL != 0)
    }

    @Test
    fun withoutTheLockNothingAsks() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitForIdle()
            compose.onAllNodesWithTag(LOCK_SCREEN_TAG).assertCountEquals(0)
            assertEquals(emptyList<String>(), asked)
        }
    }

    // ---- When it locks ----

    /** Leaves Send for [away] and comes back; whether it is locked then. */
    private fun lockedAfter(after: LockAfter, away: Long, leave: (ActivityScenario<MainActivity>) -> Unit = {}): Boolean {
        lockAfter(after)
        answer = Unlock.Done
        return ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(10_000) { !lock.locked }
            answer = Unlock.Cancelled
            leave(scenario)
            scenario.moveToState(Lifecycle.State.CREATED)
            now += away
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
            val locked = lock.locked
            assertEquals(if (locked) 1 else 0, compose.onAllNodesWithTag(LOCK_SCREEN_TAG).fetchSemanticsNodes().size)
            locked
        }
    }

    @Test fun atOnceLocksAsSoonAsSendIsLeft() = assertTrue(lockedAfter(LockAfter.AtOnce, 0))

    @Test
    fun aMinuteAndAnHourAreCountedFromLeaving() {
        assertFalse(lockedAfter(LockAfter.Minute, 59_999))
        assertTrue(lockedAfter(LockAfter.Minute, 60_000))
        assertFalse(lockedAfter(LockAfter.Hour, 3_599_999))
        assertTrue(lockedAfter(LockAfter.Hour, 3_600_000))
    }

    @Test
    fun aNewProcessAsksWhateverTheDelay() {
        lockAfter(LockAfter.Hour)
        assertTrue(lock.locked)
        lockAfter(LockAfter.Off)
        assertFalse(lock.locked)
    }

    @Test
    fun aPickerIsNotLeavingForTwoMinutes() {
        val pick: (ActivityScenario<MainActivity>) -> Unit = { it.onActivity { activity -> @Suppress("DEPRECATION") activity.startActivityForResult(Intent(Intent.ACTION_GET_CONTENT), 7) } }
        assertFalse(lockedAfter(LockAfter.AtOnce, AppLock.RESULT_MS - 1, pick))
        assertTrue(lockedAfter(LockAfter.AtOnce, AppLock.RESULT_MS, pick))
        // A plain link or call screen is leaving.
        assertTrue(lockedAfter(LockAfter.AtOnce, 0) { it.onActivity { activity -> activity.startActivity(Intent(Intent.ACTION_VIEW)) } })
    }

    @Test
    fun turningThePhoneIsNotLeaving() {
        lockAfter(LockAfter.AtOnce)
        answer = Unlock.Done
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(10_000) { !lock.locked }
            scenario.recreate()
            compose.waitForIdle()
            assertFalse(lock.locked)
        }
    }

    @Test
    fun whatWasOnScreenIsHiddenBeforeTheNextFrame() {
        lockAfter(LockAfter.AtOnce)
        answer = Unlock.Done
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(10_000) { !lock.locked }
            compose.waitForIdle()
            compose.onAllNodesWithTag(LOCK_SCREEN_TAG).assertCountEquals(0)
            answer = Unlock.Cancelled
            // The very moment Send is left, before Compose had a turn.
            var left: Int? = null
            val watch = object : Application.ActivityLifecycleCallbacks by lock {
                override fun onActivityStopped(activity: Activity) {
                    lock.onActivityStopped(activity)
                    left = activity.findViewById<View>(android.R.id.content).visibility
                }
            }
            context.unregisterActivityLifecycleCallbacks(lock)
            context.registerActivityLifecycleCallbacks(watch)
            scenario.moveToState(Lifecycle.State.CREATED)
            context.unregisterActivityLifecycleCallbacks(watch)
            context.registerActivityLifecycleCallbacks(lock)
            assertTrue(lock.locked)
            assertEquals(View.INVISIBLE, left)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertOnlyLockScreen("back")
            // Again and again, also without ever unlocking.
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertOnlyLockScreen("back again")
            scenario.onActivity { assertEquals(View.VISIBLE, it.findViewById<View>(android.R.id.content).visibility) }
        }
    }

    // ---- Locked conversations ----

    @Test
    fun aLockedConversationAsksAgainAfterLeaving() {
        lock.setConversationLocked(maya, true)
        answer = Unlock.Done
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitForIdle()
            assertFalse(lock.mayShow(maya))
            lock.conversationsOpen = true
            scenario.onActivity { it.gate.showing(maya, lockedList = false) }
            compose.waitForIdle()
            compose.onAllNodesWithTag(LOCK_SCREEN_TAG).assertCountEquals(0)
            answer = Unlock.Cancelled
            scenario.moveToState(Lifecycle.State.CREATED)
            assertFalse(lock.conversationsOpen)
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
            compose.onNodeWithText("This conversation is locked").assertIsDisplayed()
            assertEquals("Unlock conversations", asked.last())
            // The rest of Send is still there for whoever doesn't unlock it.
            compose.onNodeWithText("Back to your conversations").performClick()
            compose.waitForIdle()
            compose.onAllNodesWithTag(LOCK_SCREEN_TAG).assertCountEquals(0)
            assertFalse(lock.mayShow(maya))
        }
    }

    @Test
    fun openingALockedConversationNeedsTheUnlock() {
        lock.setConversationLocked(maya, true)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val refused = kotlinx.coroutines.runBlocking { runCatching { activity.gate.requireOpen(maya) } }
                assertEquals("This conversation is locked.", refused.exceptionOrNull()?.message)
                kotlinx.coroutines.runBlocking { activity.gate.requireOpen("!other:example.org") }
                assertEquals(1, asked.size)
                answer = Unlock.Done
                kotlinx.coroutines.runBlocking { activity.gate.requireOpen(maya) }
                assertTrue(lock.mayShow(maya))
            }
        }
    }

    @Test
    fun lockingAConversationAsksAndSigningOutForgetsIt() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                kotlinx.coroutines.runBlocking { activity.gate.changeConversation(maya, locked = true) }
                assertFalse(lock.isConversationLocked(maya))
                answer = Unlock.Done
                kotlinx.coroutines.runBlocking { activity.gate.changeConversation(maya, locked = true) }
                assertTrue(lock.isConversationLocked(maya))
            }
        }
        startProcess()
        assertTrue("kept", lock.isConversationLocked(maya))
        lock.setAfter(LockAfter.Hour)
        lock.onSignedOut(FIRST_ACCOUNT)
        startProcess()
        assertFalse(lock.isConversationLocked(maya))
        assertEquals("the lock itself stays", LockAfter.Hour, lock.after.value)
    }

    @Test
    fun theListsLeaveLockedConversationsOut() {
        val rooms = listOf(
            MatrixRoom(maya, "Maya", encrypted = true, direct = true, dmUserId = "@maya:example.org"),
            MatrixRoom("!sam:example.org", "Sam", encrypted = true, direct = true, dmUserId = "@sam:example.org"),
        )
        assertEquals(rooms, unlockedConversations(rooms, emptySet()))
        assertEquals(listOf("Sam"), unlockedConversations(rooms, setOf(maya)).map { it.name })
        assertEquals(listOf("Maya"), lockedConversations(rooms, setOf(maya)).map { it.name })
        assertEquals(emptyList<MatrixRoom>(), lockedConversations(rooms, setOf(maya), blockedUserIds = setOf("@maya:example.org")))
        assertEquals(emptyList<MatrixRoom>(), lockedConversations(rooms, emptySet()))
        assertEquals("the share sheet", listOf("Sam"), shareTargets(unlockedConversations(rooms, setOf(maya)), emptySet()).map { it.name })
    }

    // ---- Recents and screenshots ----

    private fun secure(activity: Activity) = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test
    fun recentsAndScreenshots() {
        answer = Unlock.Done
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertFalse(secure(activity))
                assertTrue(recentsPicture(activity))
                lock.setAfter(LockAfter.Hour)
                assertFalse("no picture in Recents with the lock on", recentsPicture(activity))
                assertFalse("screenshots stay allowed", secure(activity))
                lock.setBlockScreenshots(true)
                assertTrue("at once, without a restart", secure(activity))
                lock.setBlockScreenshots(false)
                assertFalse(secure(activity))
                lock.setAfter(LockAfter.Off)
                assertTrue(recentsPicture(activity))
                lock.setConversationLocked(maya, true)
                lock.conversationsOpen = true
                activity.gate.showing(maya, lockedList = false)
                assertFalse("nor of a locked conversation", recentsPicture(activity))
            }
        }
        lock.setBlockScreenshots(true)
        val ring = IncomingCalls.putCall(Intent(context, IncomingCallActivity::class.java), call()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<IncomingCallActivity>(ring).use { it.onActivity { activity -> assertTrue("the ring too", secure(activity)) } }
    }

    /** What the activity last told Android; there is no getter. */
    private fun recentsPicture(activity: Activity) = recents[activity] ?: true
    private val recents: Map<Activity, Boolean> get() = lock.recentsPictures

    // ---- Notifications ----

    @Test
    fun notificationsSayWhatWasChosen() {
        MessageNotifier.showMessage(context, message(), "@me:example.org")
        assertTrue(said(posted()).let { "Maya Lin" in it && "See you at eight" in it })

        lock.setNotificationContent(NotificationContent.Name)
        assertNull("the old one goes", posted())
        MessageNotifier.showMessage(context, message(), "@me:example.org")
        assertTrue(said(posted()).let { "Maya Lin" in it && "eight" !in it && "New message" in it })

        lock.setNotificationContent(NotificationContent.Hidden)
        MessageNotifier.showMessage(context, message(), "@me:example.org")
        assertTrue(said(posted()), said(posted()).let { "Maya" !in it && "maya" !in it && "eight" !in it && "New message" in it })
        assertNull("no bubble", posted()!!.bubbleMetadata)
        assertEquals("nobody answers someone they can't see", listOf("Mark as read"), posted()!!.actions.map { it.title })
    }

    @Test
    fun aLockedConversationNotifiesWithoutSayingWho() {
        MessageNotifier.showMessage(context, message(), "@me:example.org")
        lock.setConversationLocked(maya, true)
        assertNull(posted())
        MessageNotifier.showMessage(context, message(), "@me:example.org")
        assertTrue(said(posted()).let { "Maya" !in it && "eight" !in it })
        assertEquals(emptyList<Any>(), ShortcutManagerCompat.getDynamicShortcuts(context))
        MessageNotifier.showMessage(context, message().copy(roomId = "!sam:example.org", senderId = "@sam:example.org", senderName = "Sam", roomName = "Sam"), "@me:example.org")
        assertTrue("others as before", shade.any { "Sam" in said(it.notification) })
    }

    @Test
    fun theLockTakesButtonsBubblesAndShortcutsAway() {
        MessageNotifier.showMessage(context, message(), "@me:example.org")
        assertEquals(listOf("Mark as read", "Reply", "Snooze"), posted()!!.actions.map { it.title })
        assertNotNull(posted()!!.bubbleMetadata)
        assertEquals(1, ShortcutManagerCompat.getDynamicShortcuts(context).size)

        lock.setAfter(LockAfter.Hour)
        assertEquals("share sheet and launcher", emptyList<Any>(), ShortcutManagerCompat.getDynamicShortcuts(context))
        MessageNotifier.showMessage(context, message(), "@me:example.org")
        // Android Auto only offers a conversation that has both Reply and Mark as read.
        assertTrue(posted()!!.actions.isNullOrEmpty())
        assertNull(posted()!!.bubbleMetadata)
        assertNull(posted()!!.shortcutId)
        MessageNotifier.publishConversationShortcut(context, maya, "Maya Lin", "@maya:example.org")
        assertEquals(emptyList<Any>(), ShortcutManagerCompat.getDynamicShortcuts(context))
    }

    @Test
    fun aReplyFromAnOldNotificationIsRefused() {
        MessageNotifier.showMessage(context, message(), "@me:example.org")
        val reply = Intent(context, NotificationActionReceiver::class.java).setAction(NotificationActionReceiver.ACTION_REPLY).putExtra(MessageNotifier.EXTRA_ROOM_ID, maya)
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(MessageNotifier.REMOTE_INPUT_REPLY).build()), reply,
            android.os.Bundle().apply { putCharSequence(MessageNotifier.REMOTE_INPUT_REPLY, "On my way") },
        )
        lock.setAfter(LockAfter.Hour)
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        fun takenOn() = WorkManager.getInstance(context).getWorkInfosByTag(NotificationActionWorker::class.java.name).get().size
        for (action in listOf(reply.action, NotificationActionReceiver.ACTION_MARK_READ, NotificationActionReceiver.ACTION_ACCEPT_REQUEST, NotificationActionReceiver.ACTION_DECLINE_REQUEST)) {
            NotificationActionReceiver().onReceive(context, Intent(reply).setAction(action))
        }
        assertEquals(0, takenOn())
        lock.setAfter(LockAfter.Off)
        NotificationActionReceiver().onReceive(context, reply)
        assertEquals("taken on without the lock", 1, takenOn())
    }

    @Test
    fun remindersAndRequestsKeepQuietToo() {
        val reminder = MessageReminder(maya, "\$1", "Maya Lin", "See you at eight", 0)
        val request = ParsedNotification.Request(maya, "@maya:example.org", "Maya Lin", "Maya Lin", direct = true)
        MessageNotifier.showReminder(context, reminder)
        MessageNotifier.showRequest(context, request)
        assertTrue("eight" in said(posted(MessageNotifier.REMINDER_ID)))
        assertEquals(2, posted(MessageNotifier.REQUEST_ID)!!.actions.size)

        lock.setNotificationContent(NotificationContent.Name)
        MessageNotifier.showReminder(context, reminder)
        assertTrue(said(posted(MessageNotifier.REMINDER_ID)).let { "Maya" in it && "eight" !in it })

        lock.setNotificationContent(NotificationContent.Hidden)
        lock.setAfter(LockAfter.Hour)
        MessageNotifier.showReminder(context, reminder)
        MessageNotifier.showRequest(context, request)
        assertFalse("maya" in said(posted(MessageNotifier.REMINDER_ID)).lowercase())
        assertFalse("maya" in said(posted(MessageNotifier.REQUEST_ID)).lowercase())
        assertTrue(posted(MessageNotifier.REQUEST_ID)!!.actions.isNullOrEmpty())
    }

    // ---- Calls ----

    private fun answers(notification: android.app.Notification?): Intent =
        shadowOf(checkNotNull(notification).actions.last().actionIntent as PendingIntent).savedIntent

    @Test
    fun aRingCanBeAnsweredWhileLockedWithoutTheConversation() {
        IncomingCalls.show(context, call(), 60_000)
        assertEquals(MainActivity::class.java.name, answers(posted(IncomingCalls.NOTIFICATION_ID)).component?.className)
        lock.setAfter(LockAfter.AtOnce)
        IncomingCalls.show(context, call(), 60_000)
        assertEquals(CallActivity::class.java.name, answers(posted(IncomingCalls.NOTIFICATION_ID)).component?.className)
        assertTrue("still says who rings", "Maya Lin" in said(posted(IncomingCalls.NOTIFICATION_ID)))

        // The full-screen ring, and an old notification's Answer that leads to the locked Send.
        startProcess()
        val ring = IncomingCalls.putCall(Intent(context, IncomingCallActivity::class.java), call()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<IncomingCallActivity>(ring).use { compose.onNode(hasClickAction() and (hasText("Answer") or hasContentDescription("Answer"))).performClick(); compose.waitForIdle() }
        assertEquals(CallActivity::class.java.name, generateSequence { shadowOf(context).nextStartedActivity }.last().component?.className)
        ActivityScenario.launch<MainActivity>(IncomingCalls.answerIntent(context, call()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use {
            assertOnlyLockScreen("answer")
            it.onActivity { activity -> assertNull(activity.pendingConversation.value) }
        }
        assertEquals(CallActivity::class.java.name, generateSequence { shadowOf(context).nextStartedActivity }.last().component?.className)
    }

    @Test
    fun aHiddenCallerStaysHidden() {
        val rules = { lock.rules.value }
        assertEquals("Maya Lin", rules().apply(call()).callerName)
        lock.setNotificationContent(NotificationContent.Name)
        assertEquals("Maya Lin", rules().apply(call()).callerName)
        lock.setConversationLocked(maya, true)
        assertEquals("Someone", rules().apply(call()).callerName)
        assertFalse("maya" in rules().apply(call()).copy(roomId = "").toString())
        // A ring that is over already only leaves a missed call.
        IncomingCalls.showMissed(context, call())
        assertFalse("maya" in said(posted(IncomingCalls.MISSED_NOTIFICATION_ID)).replace(maya, "").lowercase())
    }

    @Test
    fun sharingALocationDoesNotNameALockedConversation() {
        val share = OwnLiveShare(maya, "Maya", 5)
        assertEquals("With Maya until 5", liveNotificationText(listOf(share)) { "$it" })
        assertEquals("In a conversation until 5", liveNotificationText(listOf(share), named = false) { "$it" })
    }

    // ---- Widget ----

    @Test
    fun theWidgetIsEmptyWhileTheLockIsOn() {
        val widgets = shadowOf(AppWidgetManager.getInstance(context))
        val id = widgets.createWidget(QuietWidget::class.java, R.layout.widget_conversations)
        val manager = AppWidgetManager.getInstance(context)
        manager.updateAppWidget(id, widgetViews(context, emptyList()))
        assertEquals("Your conversations show here once Samtal has them.", widgets.getViewFor(id).findViewById<TextView>(R.id.widget_empty).text)
        lock.setAfter(LockAfter.Hour)
        assertEquals(emptyList<WidgetConversation>(), widgetRows(lock.rules.value, listOf(MatrixRoom(maya, "Maya", encrypted = true, direct = true)), emptySet(), emptySet()))
        manager.updateAppWidget(id, widgetViews(context, emptyList(), locked = true))
        assertEquals("Samtal is locked. Open it to see your conversations.", widgets.getViewFor(id).findViewById<TextView>(R.id.widget_empty).text)
    }

    @Test
    fun theWidgetLeavesLockedConversationsOut() {
        val rooms = listOf(MatrixRoom(maya, "Maya", encrypted = true, direct = true), MatrixRoom("!sam:example.org", "Sam", encrypted = true, direct = true))
        assertEquals(2, widgetRows(lock.rules.value, rooms, emptySet(), emptySet()).size)
        lock.setConversationLocked(maya, true)
        assertEquals(listOf("Sam"), widgetRows(lock.rules.value, rooms, emptySet(), emptySet()).map { it.name })
    }
}
