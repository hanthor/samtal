package dev.send.matrix

import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.NotificationCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.ParsedNotification
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Messages in the car, against the local Synapse. CI has no Android Auto, so the test does what Auto does with the posted
 * notification: reads its MessagingStyle, and fires Reply (words filled into its RemoteInput) and Mark as read, while
 * Send stays off the screen. The notification's shape is checked in more detail by AndroidAutoTest on the JVM.
 */
@RunWith(AndroidJUnit4::class)
class ZZAndroidAutoIntegrationTest {
    @get:Rule(order = 0)
    val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = MatrixRepository.get(context)
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private var bob: TestBob? = null
    private var server: RestDevice? = null

    /** Screens of Send that opened since the app went to the background. */
    private val opened = CopyOnWriteArrayList<String>()
    private val watcher = ActivityLifecycleCallback { activity: Activity, stage: Stage ->
        if (stage == Stage.CREATED || stage == Stage.RESUMED) opened += "${activity.javaClass.simpleName} $stage"
    }

    @After
    fun tearDown() {
        ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(watcher)
        MessageNotifier.cancel(context, GONE)
        ShortcutManagerCompat.removeLongLivedShortcuts(context, listOf(GONE))
        server?.close()
        bob?.close()
    }

    @Test
    fun conversationsAndThreadsAreReadAndAnsweredWithoutAScreen() {
        composeRule.signInAsAliceIfNeeded()
        waitUntil("Alice's session", { "account=${repository.account.value}" }) { repository.account.value != null }
        val roomId = runBlocking { repository.createEncryptedGroup(GROUP_NAME, listOf(BOB)) }
        val bob = TestBob(context, "matrix-auto-bob").also { this.bob = it }
        bob.join(roomId)
        val server = RestDevice(ALICE).also { this.server = it }
        waitUntil("the group in Alice's list", ::state) { repository.joinedRooms.value.any { it.id == roomId && it.encrypted } }
        val stamp = System.currentTimeMillis()

        composeRule.leaveApp()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(watcher) }

        // Read out: who, where and what.
        val question = "Are you on your way? $stamp"
        val questionId = bob.send(roomId, question)
        val message = waitForMessage(roomId, null, question)
        val style = style(message)
        assertTrue(style.isGroupConversation)
        assertEquals(GROUP_NAME, style.conversationTitle.toString())
        assertEquals(BOB, style.messages.last().person?.key)

        // Answered by voice: encrypted on the homeserver, readable for Bob, and part of what Auto shows next.
        val answer = "Ten minutes $stamp"
        speak(message, answer)
        waitUntil("Bob to read the answer", ::state) { bob.saw(answer) != null }
        val sent = checkNotNull(bob.saw(answer))
        assertEquals(ALICE, sent.sender)
        assertEquals("m.room.encrypted", server.event(roomId, sent.eventId).getString("type"))
        waitUntil("the answer in the notification", ::state, 30_000) { shown(roomId, null)?.let { style(it).messages.last().text.toString() } == answer }

        // A thread is announced as a conversation of its own, and answered in it.
        val aside = "In the thread $stamp"
        val asideId = bob.send(roomId, aside, threadRoot = questionId)
        val thread = waitForMessage(roomId, questionId, aside)
        assertEquals("Thread", thread.notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        val threadAnswer = "Answered in the thread $stamp"
        speak(thread, threadAnswer)
        waitUntil("the answer in Bob's thread", ::state) { bob.saw(threadAnswer)?.threadRoot == questionId }

        // Marked as read: the homeserver has the receipt, for that thread alone, and only its notification goes.
        action(checkNotNull(shown(roomId, questionId)), Notification.Action.SEMANTIC_ACTION_MARK_AS_READ).actionIntent.send()
        waitUntil("the thread's receipt on the homeserver", ::state) { server.receiptThread(roomId, asideId) == questionId }
        waitUntil("the thread's notification to go", ::state, 30_000) { shown(roomId, questionId) == null }
        val last = "One more thing $stamp"
        val lastId = bob.send(roomId, last)
        action(waitForMessage(roomId, null, last), Notification.Action.SEMANTIC_ACTION_MARK_AS_READ).actionIntent.send()
        waitUntil("the receipt on the homeserver", ::state) { server.receiptThread(roomId, lastId) == "main" }
        waitUntil("the notification to go", ::state, 30_000) { shown(roomId, null) == null }

        // An answer that can't be sent (Alice isn't in that conversation) says so instead of looking sent.
        MessageNotifier.showMessage(
            context,
            ParsedNotification.Message(
                roomId = GONE, eventId = "\$gone", senderId = BOB, senderName = "Bob", roomName = "Bob", isGroup = false, roomEncrypted = true,
                body = "Still there?", timestampMillis = System.currentTimeMillis(), threadRoot = null,
            ),
            ALICE,
        )
        speak(waitForMessage(GONE, null, "Still there?"), "Nobody hears this")
        waitUntil("the failure to be told", ::state) {
            shown(GONE, null)?.notification?.extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() == "Reply not sent"
        }
        assertEquals("Still there?", style(checkNotNull(shown(GONE, null))).messages.last().text.toString())

        assertEquals("a screen opened while driving", emptyList<String>(), opened.toList())
    }

    /** What Auto needs before it offers a reply: one free-text input and no screen. */
    private fun speak(shown: StatusBarNotification, words: String) {
        val action = action(shown, Notification.Action.SEMANTIC_ACTION_REPLY)
        val input = action.remoteInputs.single()
        assertTrue(input.allowFreeFormInput)
        val fillIn = Intent()
        RemoteInput.addResultsToIntent(action.remoteInputs, fillIn, Bundle().apply { putCharSequence(input.resultKey, words) })
        action.actionIntent.send(context, 0, fillIn)
    }

    private fun action(shown: StatusBarNotification, semantic: Int): Notification.Action {
        val action = shown.notification.actions.orEmpty().single { it.semanticAction == semantic }
        assertFalse("${action.title} opens a screen", action.extras.getBoolean("android.support.action.showsUserInterface", true))
        assertFalse("${action.title} opens a screen", action.actionIntent.isActivity)
        return action
    }

    private fun shown(roomId: String, threadRoot: String?): StatusBarNotification? =
        notifications.activeNotifications.firstOrNull { it.id == MessageNotifier.NOTIFICATION_ID && it.tag == MessageNotifier.tag(roomId, threadRoot) }

    private fun style(shown: StatusBarNotification) =
        checkNotNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(shown.notification)) { "Not a MessagingStyle" }

    private fun waitForMessage(roomId: String, threadRoot: String?, body: String): StatusBarNotification {
        waitUntil("a notification showing \"$body\"", ::state, 90_000) { shown(roomId, threadRoot)?.let { style(it).messages.last().text.toString() } == body }
        return checkNotNull(shown(roomId, threadRoot))
    }

    private fun state(): String {
        val active = notifications.activeNotifications.filter { it.id == MessageNotifier.NOTIFICATION_ID }
            .map { "${it.tag}: ${style(it).messages.map { message -> message.text }} (${it.notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)})" }
        return "active=$active opened=$opened rooms=${repository.joinedRooms.value.map { "${it.name}:${it.unreadCount}:${it.lastMessage}" }} $bob"
    }

    private companion object {
        const val GROUP_NAME = "Android Auto check"
        const val GONE = "!gone:send.test"
    }
}
