package dev.send.matrix

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.graphics.Bitmap
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.testing.WorkManagerTestInitHelper
import dev.send.matrix.calls.SystemCall
import dev.send.matrix.calls.SystemCallHandler
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationContent
import dev.send.matrix.notifications.NotificationRouter
import dev.send.matrix.notifications.NotificationRules
import dev.send.matrix.notifications.ParsedNotification
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Which calls ring, what the ring and the missed call say, and how a ring ends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class IncomingCallsTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() = IncomingCalls.clearAll(context)

    private fun call(
        id: String = "\$ring", room: String = ROOM, ring: Boolean = true, video: Boolean = false, group: String = "Maya", lifetime: Long = 60_000,
    ) = ParsedNotification.IncomingCall(
        roomId = room, eventId = id, callerId = "@maya:example.org", callerName = "Maya", roomName = group,
        ring = ring, video = video, expiresAtMillis = System.currentTimeMillis() + lifetime,
    )

    private fun shown(id: Int, room: String = ROOM): Notification? = manager.activeNotifications.singleOrNull { it.id == id && it.tag == room }?.notification
    private fun ring(room: String = ROOM) = shown(IncomingCalls.NOTIFICATION_ID, room)
    private fun missed(room: String = ROOM) = shown(IncomingCalls.MISSED_NOTIFICATION_ID, room)
    private fun text(notification: Notification, key: String) = notification.extras.getCharSequence(key)?.toString()

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for $what; active=${manager.activeNotifications.map { "${it.tag}/${it.id}" }}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Test
    fun aVideoCallInAGroupSaysWhoCallsAndWhere() {
        IncomingCalls.onIncomingCall(context, call(video = true, group = "Climbing"))
        val notification = checkNotNull(ring())
        assertEquals(IncomingCalls.CHANNEL_CALLS, notification.channelId)
        assertEquals("Maya", text(notification, Notification.EXTRA_TITLE))
        assertEquals("Incoming video call", text(notification, Notification.EXTRA_TEXT))
        assertEquals("Climbing", text(notification, Notification.EXTRA_SUB_TEXT))
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_CALL_IS_VIDEO))
        assertNotNull(notification.fullScreenIntent)
        val answer = checkNotNull(notification.extras.getParcelable(Notification.EXTRA_ANSWER_INTENT, PendingIntent::class.java))
        val intent = shadowOf(answer).savedIntent
        assertEquals(ROOM, intent.getStringExtra(MessageNotifier.EXTRA_ROOM_ID))
        assertTrue("answered as a video call", intent.getBooleanExtra(IncomingCalls.EXTRA_VIDEO, false))
        val unseen = shadowOf(notification.actions.single { it.title.toString() == "Audio" }.actionIntent).savedIntent
        assertEquals(ROOM, unseen.getStringExtra(MessageNotifier.EXTRA_ROOM_ID))
        assertFalse("answered without the camera", unseen.getBooleanExtra(IncomingCalls.EXTRA_VIDEO, true))
    }

    @Test
    fun thePictureArrivingDoesNotRingAgain() {
        IncomingCalls.show(context, call(), 30_000)
        assertEquals(0, checkNotNull(ring()).flags and Notification.FLAG_ONLY_ALERT_ONCE)
        IncomingCalls.show(context, call(), 30_000, picture = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        assertTrue(checkNotNull(ring()).flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    @Test
    fun aVoiceCallHasNoVideoToLeaveOut() {
        IncomingCalls.onIncomingCall(context, call(video = false))
        assertTrue(checkNotNull(ring()).actions.orEmpty().none { it.title.toString() == "Audio" })
    }

    @Test
    fun aGroupCallThatOnlyStartedIsToldWithoutRinging() {
        IncomingCalls.onIncomingCall(context, call(ring = false, video = true, group = "Climbing"))
        assertNull(ring())
        val started = checkNotNull(shown(IncomingCalls.STARTED_NOTIFICATION_ID))
        assertEquals(IncomingCalls.CHANNEL_GROUP_CALLS, started.channelId)
        assertEquals("Climbing", text(started, Notification.EXTRA_TITLE))
        assertEquals("Maya started a video call", text(started, Notification.EXTRA_TEXT))
        IncomingCalls.cancelMissed(context, ROOM)
        assertNull("gone once the conversation is open", shown(IncomingCalls.STARTED_NOTIFICATION_ID))
        assertTrue(IncomingCalls.ringing.value.isEmpty())
    }

    @Test
    fun aRingThatArrivesTooLateDoesNotRing() {
        IncomingCalls.onIncomingCall(context, call(lifetime = -1))
        assertNull(ring())
        assertTrue(IncomingCalls.ringing.value.isEmpty())
    }

    @Test
    fun aRingThatArrivesTooLateIsAMissedCallFromWhenItRang() {
        val late = call(id = "\$slow", lifetime = -20_000).let { it.copy(sentAtMillis = it.expiresAtMillis - 30_000) }
        kotlinx.coroutines.runBlocking { NotificationRouter.onSignedIn(context); NotificationRouter.route(context, late) }
        assertNull("from before this device was signed in", missed())
        val next = late.copy(eventId = "\$next", sentAtMillis = System.currentTimeMillis())
        kotlinx.coroutines.runBlocking { NotificationRouter.route(context, next) }
        assertNull(ring())
        val notification = checkNotNull(missed())
        assertEquals("Missed voice call", text(notification, Notification.EXTRA_TITLE))
        assertEquals(next.sentAtMillis, notification.`when`)
    }

    @Test
    fun aRingNobodyAnswersBecomesAMissedCall() {
        IncomingCalls.onIncomingCall(context, call(id = "\$late", video = true, group = "Climbing", lifetime = 300))
        waitFor("the missed call") { missed() != null }
        assertNull(ring())
        assertTrue("\$late" in IncomingCalls.ended.value)
        val notification = checkNotNull(missed())
        assertEquals(IncomingCalls.CHANNEL_MISSED_CALLS, notification.channelId)
        assertEquals("Missed video call", text(notification, Notification.EXTRA_TITLE))
        assertEquals("Maya · Climbing", text(notification, Notification.EXTRA_TEXT))
        val (callBack, message) = notification.actions.toList().also { actions -> assertEquals(listOf("Call back", "Message"), actions.map { it.title.toString() }) }
        val back = shadowOf(callBack.actionIntent).savedIntent
        assertEquals(IncomingCalls.ACTION_CALL_BACK, back.action)
        assertTrue("called back as it came", back.getBooleanExtra(IncomingCalls.EXTRA_VIDEO, false))
        assertEquals(MessageNotifier.ACTION_OPEN_CONVERSATION, shadowOf(message.actionIntent).savedIntent.action)
    }

    @Test
    fun twoCallsRingBesideEachOther() {
        IncomingCalls.onIncomingCall(context, call())
        IncomingCalls.onIncomingCall(context, call(id = "\$other", room = OTHER))
        assertEquals(setOf(ROOM, OTHER), IncomingCalls.ringing.value.keys)
        fun decline(room: String) = checkNotNull(checkNotNull(ring(room)).extras.getParcelable(Notification.EXTRA_DECLINE_INTENT, PendingIntent::class.java))
        assertNotEquals("each declines its own", shadowOf(decline(ROOM)).savedIntent.data, shadowOf(decline(OTHER)).savedIntent.data)
        IncomingCalls.stop(context, ROOM)
        assertNull(ring())
        assertNotNull(ring(OTHER))
    }

    @Test
    fun rejectingOnAWatchDeclinesTheRing() {
        IncomingCalls.onIncomingCall(context, call())
        SystemCallHandler(context).onDisconnect(SystemCall(ROOM, "Maya", "@maya:example.org", video = false, incoming = true), ringing = true)
        assertNull(ring())
        assertTrue(IncomingCalls.ringing.value.isEmpty())
        assertNull("declined isn't missed", missed())
        assertEquals("the caller is told", 1, WorkManager.getInstance(context).getWorkInfos(WorkQuery.fromStates(WorkInfo.State.entries)).get().size)
    }

    @Test
    fun answeringOnAWatchStopsTheRing() {
        IncomingCalls.onIncomingCall(context, call())
        SystemCallHandler(context).onAnswer(SystemCall(ROOM, "Maya", "@maya:example.org", video = false, incoming = true))
        assertNull(ring())
        assertTrue(IncomingCalls.ringing.value.isEmpty())
        assertNull(missed())
    }

    @Test
    fun signingOutLeavesNoCallBehind() {
        IncomingCalls.onIncomingCall(context, call(id = "\$late", lifetime = 200))
        waitFor("the missed call") { missed() != null }
        IncomingCalls.onIncomingCall(context, call(id = "\$other", room = OTHER))
        assertNotNull(ring(OTHER))
        MessageNotifier.clearAll(context)
        assertEquals(emptyList<String>(), manager.activeNotifications.map { "${it.tag}/${it.id}" })
        assertTrue(IncomingCalls.ringing.value.isEmpty())
        assertFalse("still counted as missed later", missed(OTHER) != null)
    }

    private companion object {
        const val ROOM = "!dm:example.org"
        const val OTHER = "!other:example.org"
    }

    @Test
    fun theFullScreenRingIsToldWhosePictureToShowUnlessItIsHidden() {
        val call = ParsedNotification.IncomingCall("!r:x", "\$e", "@maya:x", "Maya", "Maya", ring = true, video = false, expiresAtMillis = 1L, callerAvatarUrl = "mxc://x/maya")
        assertEquals("mxc://x/maya", IncomingCalls.callFrom(IncomingCalls.putCall(android.content.Intent(), call))?.callerAvatarUrl)
        assertNull(NotificationRules(NotificationContent.Hidden).apply(call).callerAvatarUrl)
    }
}
