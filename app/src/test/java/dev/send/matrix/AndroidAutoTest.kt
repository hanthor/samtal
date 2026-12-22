package dev.send.matrix

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.ParsedNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/**
 * What Android Auto needs of Send, by its public contract
 * (https://developer.android.com/training/cars/communication/notification-messaging): there is no Auto host here, so
 * the test reads the posted notifications and fires their actions as one would.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AndroidAutoTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun message(id: String, body: String, group: Boolean = false, thread: String? = null, sender: String = "bob") = ParsedNotification.Message(
        roomId = ROOM, eventId = id, senderId = "@$sender:example.org", senderName = sender.replaceFirstChar { it.uppercase() },
        roomName = if (group) "Climbing" else "Bob", isGroup = group, roomEncrypted = true, body = body,
        timestampMillis = System.currentTimeMillis(), threadRoot = thread,
    )

    private fun shown(thread: String? = null): Notification =
        checkNotNull(manager.activeNotifications.singleOrNull { it.tag == MessageNotifier.tag(ROOM, thread) }) { "active=${manager.activeNotifications.map { it.tag }}" }.notification

    private fun style(notification: Notification) =
        checkNotNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)) { "Not a MessagingStyle" }

    /** The two actions Auto looks for, neither of which may open a screen while someone drives. */
    private fun assertAutoActions(notification: Notification) {
        val reply = notification.actions.single { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
        val input = reply.remoteInputs.single()
        assertTrue("free text", input.allowFreeFormInput)
        assertEquals(MessageNotifier.REMOTE_INPUT_REPLY, input.resultKey)
        assertFalse("the reply can't be filled in", reply.actionIntent.isImmutable)
        val read = notification.actions.single { it.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ }
        assertNull(read.remoteInputs)
        for (action in listOf(reply, read)) {
            assertFalse("${action.title} opens a screen", action.extras.getBoolean("android.support.action.showsUserInterface", true))
            assertTrue("${action.title} isn't a broadcast", action.actionIntent.isBroadcast)
        }
    }

    /** Auto fills the spoken words into the reply's own intent. */
    private fun speak(notification: Notification, words: String) {
        val reply = notification.actions.single { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
        val fillIn = Intent()
        RemoteInput.addResultsToIntent(reply.remoteInputs, fillIn, Bundle().apply { putCharSequence(reply.remoteInputs.single().resultKey, words) })
        reply.actionIntent.send(context, 0, fillIn)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitForWork() {
        val deadline = System.currentTimeMillis() + 20_000
        fun work() = WorkManager.getInstance(context).getWorkInfos(WorkQuery.fromStates(WorkInfo.State.entries)).get()
        while (work().let { it.isEmpty() || it.any { info -> !info.state.isFinished } }) {
            check(System.currentTimeMillis() < deadline) { "The action never finished: ${work()}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Test
    fun theAppDeclaresThatItsNotificationsAreForTheCar() {
        val info = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        val description = info.metaData.getInt("com.google.android.gms.car.application")
        assertEquals(R.xml.automotive_app_desc, description)
        val uses = mutableListOf<String>()
        context.resources.getXml(description).use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == XmlPullParser.START_TAG && xml.name == "uses") uses += xml.getAttributeValue(null, "name")
            }
        }
        assertEquals(listOf("notification"), uses)
    }

    @Test
    fun aDirectMessageCanBeReadOutAndAnswered() {
        MessageNotifier.showMessage(context, message("\$1", "Are you on your way?"), "@me:example.org")
        MessageNotifier.showMessage(context, message("\$2", "Bring milk"), "@me:example.org")
        val notification = shown()
        val style = style(notification)
        assertEquals(listOf("Are you on your way?", "Bring milk"), style.messages.map { it.text.toString() })
        assertTrue(style.messages.all { it.person?.key == "@bob:example.org" && it.person?.name == "Bob" && it.timestamp > 0 })
        assertFalse(style.isGroupConversation)
        assertNull(style.conversationTitle)
        assertEquals("@me:example.org", style.user.key)
        assertEquals(Notification.CATEGORY_MESSAGE, notification.category)
        assertAutoActions(notification)
    }

    @Test
    fun aGroupMessageSaysWhoWroteAndWhere() {
        MessageNotifier.showMessage(context, message("\$1", "Saturday?", group = true), "@me:example.org")
        MessageNotifier.showMessage(context, message("\$2", "I'm in", group = true, sender = "carol"), "@me:example.org")
        val style = style(shown())
        assertTrue(style.isGroupConversation)
        assertEquals("Climbing", style.conversationTitle.toString())
        assertEquals(listOf("Bob", "Carol"), style.messages.map { it.person?.name.toString() })
        assertAutoActions(shown())
    }

    @Test
    fun aThreadIsAConversationOfItsOwnWhoseReplyStaysInIt() {
        MessageNotifier.showMessage(context, message("\$1", "In the conversation"), "@me:example.org")
        MessageNotifier.showMessage(context, message("\$2", "In the thread", thread = "\$root"), "@me:example.org")
        assertEquals(listOf("In the conversation"), style(shown()).messages.map { it.text.toString() })
        val thread = shown("\$root")
        assertEquals(listOf("In the thread"), style(thread).messages.map { it.text.toString() })
        assertEquals("Thread", thread.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertAutoActions(thread)
        fun root(notification: Notification, action: Int) =
            savedIntent(notification.actions.single { it.semanticAction == action }.actionIntent).getStringExtra(MessageNotifier.EXTRA_THREAD_ROOT)
        for (action in listOf(Notification.Action.SEMANTIC_ACTION_REPLY, Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)) {
            assertEquals("\$root", root(thread, action))
            // Not overwritten by the thread's: they are different intents to Android.
            assertNull(root(shown(), action))
        }
    }

    @Test
    fun aReplyThatCouldNotBeSentSaysSoAndOpensNothing() {
        // Nobody is signed in here, so sending fails.
        MessageNotifier.showMessage(context, message("\$1", "Are you on your way?"), "@me:example.org")
        speak(shown(), "Nearly there")
        waitForWork()
        assertEquals("Reply not sent", shown().extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertEquals("not shown as said", listOf("Are you on your way?"), style(shown()).messages.map { it.text.toString() })
        assertAutoActions(shown())
        assertNull("a screen opened", shadowOf(context).nextStartedActivity)
    }

    @Test
    fun aMessageThatCouldNotBeMarkedAsReadStays() {
        MessageNotifier.showMessage(context, message("\$1", "Are you on your way?"), "@me:example.org")
        shown().actions.single { it.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ }.actionIntent.send()
        shadowOf(Looper.getMainLooper()).idle()
        waitForWork()
        assertEquals("Couldn't mark as read", shown().extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertNull("a screen opened", shadowOf(context).nextStartedActivity)
    }

    @Test
    fun silenceIsNotAReply() {
        MessageNotifier.showMessage(context, message("\$1", "Are you on your way?"), "@me:example.org")
        speak(shown(), "  ")
        assertTrue(WorkManager.getInstance(context).getWorkInfos(WorkQuery.fromStates(WorkInfo.State.entries)).get().isEmpty())
        assertNotNull(shown())
    }

    private fun savedIntent(pending: PendingIntent): Intent = shadowOf(pending).savedIntent

    private companion object {
        const val ROOM = "!dm:example.org"
    }
}
