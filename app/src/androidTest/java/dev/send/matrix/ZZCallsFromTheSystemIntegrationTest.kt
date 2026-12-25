package dev.send.matrix

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.service.notification.StatusBarNotification
import android.view.KeyEvent
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dev.send.matrix.calls.CallActionReceiver
import dev.send.matrix.calls.SystemCall
import dev.send.matrix.calls.SystemCallHandler
import dev.send.matrix.calls.TelecomCalls
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.MessageNotifier
import io.element.android.call.api.ElementCallConnection
import io.element.android.call.api.audio.CallAudioDeviceType
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Calls as the rest of Android sees and steers them, against the local Synapse and LiveKit: answered, muted and hung up
 * as a car, watch or headset asks through Telecom ([SystemCallHandler] is what Core-Telecom's callbacks run), and from
 * the ongoing call's notification, with media really connected; and the rings that must not ring here, or no longer.
 * [ZZRtcCallsIntegrationTest] covers the ring's own notification and calling from the conversation.
 */
@RunWith(AndroidJUnit4::class)
class ZZCallsFromTheSystemIntegrationTest {
    /** Outside the other rules, so it sees what fails in them and in tearDown. */
    @get:Rule(order = -1)
    val evidence = TelecomEvidence()

    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        android.Manifest.permission.POST_NOTIFICATIONS,
        android.Manifest.permission.RECORD_AUDIO,
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val repository get() = MatrixRepository.get(context)
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private val system by lazy { SystemCallHandler(context) }
    private var bob: TestBob? = null
    private var otherDevice: RestDevice? = null
    private lateinit var dm: String

    @Before
    fun setUp() {
        composeRule.signInAsAliceIfNeeded()
        waitUntil("Alice's session", { "account=${repository.account.value}" }) { repository.account.value != null }
        dm = runBlocking { repository.createEncryptedDirectRoom(BOB) }
        bob = TestBob(context, "matrix-system-calls-bob").also { it.join(dm) }
        waitUntil("Bob in the DM", ::state) { joinedMembers(dm) >= 2 }
    }

    @After
    fun tearDown() {
        evidence.tearingDown()
        instrumentation.runOnMainSync { repository.runningCallSession()?.takeIf { it.activeRoomId != null || it.starting.value != null }?.hangUp() }
        IncomingCalls.clearAll(context)
        runCatching { runBlocking { repository.setRoomMuted(dm, muted = false) } }
        otherDevice?.let { device -> runCatching { device.leaveCall(dm) }; device.close() }
        bob?.close()
        // The next class's calls need Telecom free of this one's.
        waitUntil("the calls to end", ::state, 30_000) { repository.activeCallRoomId() == null && TelecomCalls.get(context).idle }
        LiveKitServer.waitUntilAliceLeft(settle = 2_000)
    }

    @Test
    fun aCallAnsweredInTheCarConnectsAndGivesWayToTheNext() {
        val bob = checkNotNull(bob)
        val second = runBlocking { repository.createEncryptedGroup("Second call", listOf(BOB)) }
        bob.join(second)
        waitUntil("Bob in the group", ::state) { joinedMembers(second) >= 2 }

        // Answered in the car, with Send in the background.
        composeRule.leaveApp()
        bob.call(dm)
        waitForRing(dm)
        waitUntil("Telecom to have the ring", ::state, 10_000) { TelecomCalls.get(context).audio(dm) != null }
        system.onAnswer(systemCall(dm))
        waitUntil("the ring to stop", ::state, 10_000) { notification(dm, IncomingCalls.NOTIFICATION_ID) == null && IncomingCalls.ringing.value.isEmpty() }
        waitForCall(dm)

        // Not only joined: the media server has Alice's connection and microphone.
        waitForMedia()

        // The ongoing call's notification, and what it and the car can do.
        val ongoing = waitForOngoing().notification
        assertEquals("android.app.Notification\$CallStyle", ongoing.extras.getString(Notification.EXTRA_TEMPLATE))
        assertEquals(Notification.CallStyle.CALL_TYPE_ONGOING, ongoing.extras.getInt(Notification.EXTRA_CALL_TYPE))
        assertTrue("dismissable: ${ongoing.flags}", ongoing.flags and Notification.FLAG_FOREGROUND_SERVICE != 0)
        assertTrue("opens no screen", checkNotNull(ongoing.contentIntent).isActivity)
        val call = systemCall(dm)
        system.onMuted(call, muted = true)
        waitForMuted(true)
        system.onMuted(call, muted = false)
        waitForMuted(false)
        // The picture-in-picture window's buttons send these.
        context.sendBroadcast(Intent(context, CallActionReceiver::class.java).setAction(CallActionReceiver.MUTE))
        waitForMuted(true)
        context.sendBroadcast(Intent(context, CallActionReceiver::class.java).setAction(CallActionReceiver.UNMUTE))
        waitForMuted(false)
        val audio = checkNotNull(repository.callSession().controller.state.value).audioDevices
        audio.firstOrNull { it.type == CallAudioDeviceType.SPEAKER }?.let { speaker ->
            instrumentation.runOnMainSync { repository.callSession().controller.selectAudioDevice(speaker) }
            waitUntil("the speaker to be used", { "devices=$audio ${state()}" }, 15_000) {
                repository.callSession().controller.state.value?.selectedAudioDevice?.type == CallAudioDeviceType.SPEAKER
            }
        }

        // Someone else calls meanwhile; answering ends the first call and starts theirs.
        bob.call(second)
        val ring = waitForRing(second)
        assertEquals("the first call goes on while the second rings", dm, repository.activeCallRoomId())
        pending(ring, Notification.EXTRA_ANSWER_INTENT).tap(context)
        composeRule.waitUntilShown("the second call", ::state, 120_000) { repository.activeCallRoomId() == second && ALICE in callers(second) }
        waitUntil("the first call to be left", ::state) { ALICE !in callers(dm) && !TelecomCalls.get(context).contains(dm) }
        composeRule.waitUntilShown("the second call's screen", ::state, 30_000) {
            composeRule.onAllNodes(hasContentDescription("End call")).fetchSemanticsNodes().isNotEmpty()
        }

        // Hung up from its notification.
        pending(waitForOngoing(), Notification.EXTRA_HANG_UP_INTENT).send()
        composeRule.waitUntilShown("the call to end everywhere", ::state) {
            repository.activeCallRoomId() == null && ALICE !in callers(second) && !TelecomCalls.get(context).contains(second) && ongoingCall() == null
        }
    }

    @Test
    fun ringsEndWhereTheyShouldAndAMissedCallIsCalledBack() {
        val bob = checkNotNull(bob)
        composeRule.leaveApp()

        // Rejected on a watch: Bob hears of it, and it isn't a missed call.
        val rejected = bob.call(dm)
        waitForRing(dm)
        system.onDisconnect(systemCall(dm), ringing = true)
        waitUntil("Bob to see the decline", ::state) { bob.declines[rejected] == ALICE }
        assertTrue("still ringing: ${state()}", IncomingCalls.ringing.value.isEmpty())
        bob.leaveCall(dm)
        waitUntil("the call to be over", ::state) { !room(dm).callActive }

        // Answered on another device of Alice's: this one stops, also without a missed call.
        val phone = RestDevice(ALICE).also { otherDevice = it }
        bob.call(dm)
        waitForRing(dm)
        phone.joinCall(dm)
        waitUntil("the ring to stop here", ::state) { IncomingCalls.ringing.value.isEmpty() && notification(dm, IncomingCalls.NOTIFICATION_ID) == null }
        assertNull("this device joined as well", repository.activeCallRoomId())
        phone.leaveCall(dm)
        bob.leaveCall(dm)
        waitForNews(dm, "After the call elsewhere")
        assertNull("missed, though answered elsewhere", notification(dm, IncomingCalls.MISSED_NOTIFICATION_ID))
        waitUntil("the call to be over", ::state) { !room(dm).callActive }

        // A call that is only announced, as in a group, shows in the list and doesn't ring.
        val announced = bob.call(dm, ring = false)
        waitForNews(dm, "After the announcement")
        waitUntil("the call in the list", ::state) { room(dm).callActive }
        assertTrue("an announcement rang: ${state()}", announced !in IncomingCalls.ended.value && IncomingCalls.ringing.value.isEmpty())
        bob.leaveCall(dm)
        waitUntil("the call to be over", ::state) { !room(dm).callActive }

        // Bob gives up on a video call; Call back places one of the same kind, which the watch then hangs up.
        bob.call(dm, video = true)
        waitForRing(dm)
        bob.leaveCall(dm)
        waitUntil("the missed call", ::state, 90_000) { notification(dm, IncomingCalls.MISSED_NOTIFICATION_ID) != null }
        val missed = checkNotNull(notification(dm, IncomingCalls.MISSED_NOTIFICATION_ID)).notification
        assertEquals("Missed video call", missed.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        missed.actions.single { it.title.toString() == "Call back" }.actionIntent.tap(context)
        composeRule.waitUntilShown("Bob to be called back", ::state, 120_000) { repository.activeCallRoomId() == dm && bob.ringsSeen.values.any { it == ALICE } }
        assertEquals("called back as it came", true, repository.callSession().controller.state.value?.video)
        assertNull(notification(dm, IncomingCalls.MISSED_NOTIFICATION_ID))
        system.onDisconnect(systemCall(dm, incoming = false), ringing = false)
        composeRule.waitUntilShown("the call to be hung up", ::state) { repository.activeCallRoomId() == null && ALICE !in callers(dm) }
    }

    @Test
    fun aMutedConversationDoesNotRingAndACallWithoutMicrophoneEnds() {
        val bob = checkNotNull(bob)
        composeRule.leaveApp()
        runBlocking { repository.setRoomMuted(dm, muted = true) }
        waitUntil("the conversation to be muted", ::state) { dm in repository.mutedRoomIds.value }
        val quiet = bob.call(dm)
        val after = "After the quiet call ${System.currentTimeMillis()}"
        bob.send(dm, after)
        waitUntil("what came after the call", ::state) { room(dm).lastMessage == after && room(dm).callActive }
        assertTrue("a muted conversation rang: ${state()}", IncomingCalls.ringing.value.isEmpty() && quiet !in IncomingCalls.ended.value)
        bob.leaveCall(dm)
        waitUntil("the call to be over", ::state) { !room(dm).callActive }

        // Taking the permission away would kill this process, so this is what CallActivity does on a refusal.
        val notices = CopyOnWriteArrayList<String>()
        val scope = CoroutineScope(Dispatchers.Main)
        try {
            val session = repository.callSession()
            scope.launch { session.notices.collect(notices::add) }
            instrumentation.runOnMainSync { session.startCall(dm, video = false) }
            waitForCall(dm)
            instrumentation.runOnMainSync { session.microphoneRefused() }
            waitUntil("the call to end", ::state) { repository.activeCallRoomId() == null && ALICE !in callers(dm) }
            waitUntil("why it ended", { "notices=$notices" }, 10_000) { notices.any { "microphone" in it } }
        } finally {
            scope.cancel()
        }
    }

    /**
     * The button of a wired or Bluetooth headset, through Android itself: the key goes to Telecom, which asks Send. Whether
     * Android hands a call button to Telecom is up to the system image, so the test is skipped where it doesn't.
     */
    @Test
    fun aHeadsetButtonAnswersAndHangsUp() {
        composeRule.leaveApp()
        checkNotNull(bob).call(dm)
        waitForRing(dm)
        waitUntil("Telecom to have the ring", ::state, 10_000) { TelecomCalls.get(context).audio(dm) != null }
        pressHeadset()
        val answered = runCatching { waitUntil("the ring to stop", ::state, 15_000) { IncomingCalls.ringing.value.isEmpty() } }.isSuccess
        assumeTrue("This system image doesn't pass the headset's button to Telecom; ${state()}", answered)
        waitForCall(dm)
        waitForMedia()
        pressHeadset()
        waitUntil("the headset to hang up", ::state) { repository.activeCallRoomId() == null && ALICE !in callers(dm) }
    }

    private fun pressHeadset() {
        shellCommand("input keyevent ${KeyEvent.KEYCODE_HEADSETHOOK}")
    }

    private fun systemCall(roomId: String, incoming: Boolean = true) = SystemCall(roomId, "Bob", BOB, video = false, incoming = incoming)

    private fun waitForCall(roomId: String) =
        waitUntil("Alice in the call", ::state, 120_000) { repository.activeCallRoomId() == roomId && ALICE in callers(roomId) }

    /** Element Call reports the connection, and LiveKit itself has Alice's microphone. Needs `enable_loopback_candidate` in dev/matrix/livekit.yaml. */
    private fun waitForMedia() {
        waitUntil("media to connect", { "${state()} livekit=${LiveKitServer.state()}" }) {
            repository.callSession().controller.state.value?.connection == ElementCallConnection.Connected
        }
        waitUntil("LiveKit to have the microphone", { "${state()} livekit=${LiveKitServer.state()}" }, 30_000) { LiveKitServer.speaking().isNotEmpty() }
    }

    private fun waitForMuted(muted: Boolean) =
        waitUntil("muted=$muted", ::state, 15_000) { repository.callSession().controller.state.value?.isMicrophoneMuted == muted }

    private fun waitForRing(roomId: String): StatusBarNotification {
        waitUntil("Alice's phone to ring", ::state, 90_000) { notification(roomId, IncomingCalls.NOTIFICATION_ID) != null }
        return checkNotNull(notification(roomId, IncomingCalls.NOTIFICATION_ID))
    }

    /** Bob writes, and Alice is told: whatever came before it has been dealt with. */
    private fun waitForNews(roomId: String, what: String) {
        val body = "$what ${System.currentTimeMillis()}"
        checkNotNull(bob).send(roomId, body)
        waitUntil("the message after it", ::state, 90_000) {
            notification(roomId, MessageNotifier.NOTIFICATION_ID)?.let { shown ->
                androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(shown.notification)?.messages?.lastOrNull()?.text.toString() == body
            } == true
        }
    }

    private fun waitForOngoing(): StatusBarNotification {
        waitUntil("the ongoing call's notification", ::state, 30_000) { ongoingCall() != null }
        return checkNotNull(ongoingCall())
    }

    /** Element Call's, which has no tag; a ring's is tagged with its conversation. */
    private fun ongoingCall(): StatusBarNotification? =
        notifications.activeNotifications.firstOrNull { it.notification.extras.getInt(Notification.EXTRA_CALL_TYPE) == Notification.CallStyle.CALL_TYPE_ONGOING }

    private fun notification(roomId: String, id: Int): StatusBarNotification? = notifications.activeNotifications.firstOrNull { it.tag == roomId && it.id == id }

    private fun pending(shown: StatusBarNotification, key: String): PendingIntent =
        checkNotNull(shown.notification.extras.getParcelable(key, PendingIntent::class.java)) { "No $key" }

    private fun joinedMembers(roomId: String): Long = runBlocking { repository.sdkRoom(roomId)?.use { it.roomInfo().joinedMembersCount.toLong() } ?: 0L }

    private fun room(roomId: String): MatrixRoom = checkNotNull(repository.joinedRooms.value.firstOrNull { it.id == roomId }) { "No $roomId in Alice's list" }

    private fun callers(roomId: String): List<String> = checkNotNull(bob).room(roomId).activeRoomCallParticipants()

    private fun state(): String {
        val call = runCatching { repository.runningCallSession()?.controller?.state?.value }.getOrNull()
        return "call=${call?.callData?.roomId}/${call?.connection}/muted=${call?.isMicrophoneMuted} starting=${repository.runningCallSession()?.starting?.value} " +
            "ringing=${IncomingCalls.ringing.value.keys} telecomIdle=${TelecomCalls.get(context).idle} " +
            "active=${notifications.activeNotifications.map { "${it.tag}/${it.id}" }} " +
            "rooms=${repository.joinedRooms.value.map { "${it.id}:${it.callActive}:${it.lastMessage}" }} $bob"
    }
}
