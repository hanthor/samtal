package dev.send.matrix

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.service.notification.StatusBarNotification
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.calls.MediaAheadCore
import dev.send.matrix.calls.SystemCallEnd
import dev.send.matrix.calls.TelecomCalls
import io.element.android.call.api.ElementCallConnection
import io.element.android.call.api.ElementCallSnapshot
import io.element.android.call.api.rtc.MatrixRtcFrameEncryptionState
import io.element.android.call.api.rtc.MatrixRtcStreamKind
import io.element.android.call.api.rtc.MatrixRtcTile
import io.element.android.call.api.rtc.MatrixRtcVideoFrame
import io.element.android.call.impl.rtc.MatrixRtcNative
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Whole calls with somebody on Element's own app: Frank, whose device is verified, sits at a browser ([BrowserCaller]) with a microphone that beeps
 * and a camera that moves, in an encrypted conversation. What each side hears and sees is checked where it comes out,
 * decrypted and decoded: in Send at Element Call's sound levels and pictures, in the browser at its decoders.
 */
@RunWith(AndroidJUnit4::class)
class ZZCallsWithElementIntegrationTest {
    /** Outside the other rules, so it sees what fails in them and in tearDown. */
    @get:Rule(order = -1)
    val evidence = TelecomEvidence()

    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        android.Manifest.permission.POST_NOTIFICATIONS,
        android.Manifest.permission.RECORD_AUDIO,
        android.Manifest.permission.CAMERA,
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val repository get() = MatrixRepository.get(context)
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private val controller get() = repository.callSession().controller
    private lateinit var dm: String

    @Before
    fun setUp() {
        composeRule.signInAsAliceIfNeeded()
        composeRule.waitUntilShown("Alice's session", { "account=${repository.account.value}" }) { repository.account.value != null }
        dm = runBlocking { repository.createEncryptedDirectRoom(FRANK) }
        BrowserCaller.join(dm)
        composeRule.waitUntilShown("Frank in the DM", ::state) { runBlocking { repository.sdkRoom(dm)?.use { it.roomInfo().joinedMembersCount.toLong() } ?: 0L } >= 2 }
    }

    @After
    fun tearDown() {
        evidence.tearingDown()
        instrumentation.runOnMainSync { repository.runningCallSession()?.takeIf { it.activeRoomId != null || it.starting.value != null }?.hangUp() }
        IncomingCalls.clearAll(context)
        runCatching { BrowserCaller.hangUp() }
        TelecomCalls.get(context).end(dm, SystemCallEnd.Local)
        // The next class's calls need Telecom free of this one's.
        composeRule.waitUntilShown("the calls to end", ::state, 30_000) { repository.activeCallRoomId() == null && TelecomCalls.get(context).idle }
        LiveKitServer.waitUntilAliceLeft(settle = 2_000)
    }

    /** The browser's ring doesn't say that it is for video, so Alice answers as one does "without video": she sees Frank with her camera off. */
    @Test
    fun aVideoCallFromElementIsHeardAndSeenOnBothSides() {
        BrowserCaller.call(dm, video = true, ring = true)
        composeRule.waitUntilShown("Alice's phone to ring", ::state, 60_000) { ring() != null }
        checkNotNull(checkNotNull(ring()).notification.extras.getParcelable(Notification.EXTRA_ANSWER_INTENT, PendingIntent::class.java)).tap(context)
        composeRule.waitUntilShown("the call to stand", ::state, 90_000) { call()?.connection == ElementCallConnection.Connected && franksTile() != null }

        // Frank reaches Alice.
        composeRule.waitUntilShown("Frank's beeps", ::state) { hearsFrank() }
        composeRule.waitUntilShown("Frank's camera", ::state) { franksTile()?.hasVideo == true }
        seeFrank()
        assertEquals(state(), false, call()?.isCameraEnabled)
        assertEquals("Frank sees Alice", 0L, BrowserCaller.state().pictures)

        // Alice reaches Frank: Element Call's test tone in place of the emulator's silent microphone.
        steer { setAudioTestToneEnabled(true); setCameraEnabled(true) }
        composeRule.waitUntilShown("Frank to hear Alice", ::state) { BrowserCaller.state().soundEnergy > 0.0001 }
        composeRule.waitUntilShown("Frank to see Alice", ::state) { BrowserCaller.state().pictures > 10 }

        // All of it encrypted, between the two of them.
        val tracks = LiveKitServer.tracks()
        assertEquals("microphones and cameras: ${LiveKitServer.state()}", 4, tracks.size)
        assertTrue("sent in the clear: $tracks", tracks.all { it.optString("encryption", "NONE") != "NONE" })
        assertEquals(state(), null, franksTile()?.unableToDecrypt)
        assertTrue(state(), checkNotNull(call()).frameEncryption.values.all { it == MatrixRtcFrameEncryptionState.OK })

        // Frank goes quiet, and dark.
        BrowserCaller.setMicrophone(false)
        composeRule.waitUntilShown("Frank muted", ::state, 20_000) { franksTile()?.isMicrophoneMuted == true }
        BrowserCaller.setCamera(false)
        composeRule.waitUntilShown("Frank's camera off", ::state, 20_000) { franksTile()?.hasVideo == false }
        BrowserCaller.setMicrophone(true)
        composeRule.waitUntilShown("Frank's beeps again", ::state, 30_000) { franksTile()?.isMicrophoneMuted == false && hearsFrank() }

        // So does Alice.
        steer { setMicrophoneMuted(true); setCameraEnabled(false) }
        composeRule.waitUntilShown("Frank to hear and see nothing more", ::state, 30_000) {
            val before = BrowserCaller.state()
            Thread.sleep(2_000)
            val after = BrowserCaller.state()
            after.people == 2 && after.soundEnergy == before.soundEnergy && after.pictures == before.pictures
        }
        steer { setMicrophoneMuted(false) }
        val silent = BrowserCaller.state().soundEnergy
        composeRule.waitUntilShown("Frank to hear Alice again", ::state, 30_000) { BrowserCaller.state().soundEnergy > silent + 0.0001 }

        // Frank hangs up, which ends a call between two.
        BrowserCaller.hangUp()
        composeRule.waitUntilShown("the call to end for Alice", ::state, 30_000) { repository.activeCallRoomId() == null && TelecomCalls.get(context).idle }
    }

    @Test
    fun elementPicksUpACallFromSend() {
        steerSession { startCall(dm, video = false) }
        composeRule.waitUntilShown("Alice to call", ::state) { repository.activeCallRoomId() == dm && LiveKitServer.speaking().isNotEmpty() }
        BrowserCaller.call(dm, video = false, ring = false)
        composeRule.waitUntilShown("the call to stand", ::state, 60_000) { call()?.connection == ElementCallConnection.Connected && franksTile() != null }
        steer { setAudioTestToneEnabled(true) }
        composeRule.waitUntilShown("Frank's beeps", ::state) { hearsFrank() }
        composeRule.waitUntilShown("Frank to hear Alice", ::state) { BrowserCaller.state().soundEnergy > 0.0001 }
        assertEquals("a camera is on in a voice call", 0L, BrowserCaller.state().pictures)

        // Alice hangs up: Frank is left alone in the call.
        steer { hangUp() }
        composeRule.waitUntilShown("the call to end for Alice", ::state, 30_000) { repository.activeCallRoomId() == null && TelecomCalls.get(context).idle }
        composeRule.waitUntilShown("Frank to be alone", ::state, 30_000) { BrowserCaller.state().people == 1 }
    }

    /**
     * While it rings, Alice's phone is connected to the media server already (MediaAhead), which nobody may notice: she
     * sends nothing, and Frank waits as before. Answering goes on with that connection, and declining closes it.
     */
    @Test
    fun aRingingPhoneIsConnectedAndKeepsItToItself() {
        assumeTrue("needs Samtal's copy of the RTC core (dev/rtc-core)", mediaAheadIsThere())
        BrowserCaller.call(dm, video = false, ring = true)
        composeRule.waitUntilShown("Alice's phone to ring", ::state, 60_000) { ring() != null }
        val connection = connectedWhileRinging()
        assertEquals("Frank counts her in: ${state()}", 1, BrowserCaller.state().people)
        checkNotNull(checkNotNull(ring()).notification.extras.getParcelable(Notification.EXTRA_ANSWER_INTENT, PendingIntent::class.java)).tap(context)
        composeRule.waitUntilShown("the call to stand", ::state, 60_000) { call()?.connection == ElementCallConnection.Connected && franksTile() != null }
        composeRule.waitUntilShown("Frank's beeps", ::state) { hearsFrank() }
        steer { setAudioTestToneEnabled(true) }
        composeRule.waitUntilShown("Frank to hear Alice", ::state) { BrowserCaller.state().soundEnergy > 0.0001 }
        assertEquals("she connected again: ${LiveKitServer.state()}", connection, alice()?.getString("sid"))
        val tracks = LiveKitServer.tracks()
        assertTrue("sent in the clear: $tracks", tracks.isNotEmpty() && tracks.all { it.optString("encryption", "NONE") != "NONE" })
        BrowserCaller.hangUp()
        composeRule.waitUntilShown("the call to end for Alice", ::state, 30_000) { repository.activeCallRoomId() == null && TelecomCalls.get(context).idle }
        LiveKitServer.waitUntilAliceLeft(settle = 1_000)

        BrowserCaller.call(dm, video = false, ring = true)
        composeRule.waitUntilShown("Alice's phone to ring again", ::state, 60_000) { ring() != null }
        connectedWhileRinging()
        checkNotNull(checkNotNull(ring()).notification.extras.getParcelable(Notification.EXTRA_DECLINE_INTENT, PendingIntent::class.java)).send()
        composeRule.waitUntilShown("the ring to stop", ::state, 30_000) { ring() == null }
        LiveKitServer.waitUntilAliceLeft()
    }

    private fun mediaAheadIsThere(): Boolean = try {
        MatrixRtcNative.ensureInitialized()
        MediaAheadCore.drop("", "")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    /** Waits for Alice to be connected to the media server, checks that she sends nothing for a while, and returns which connection it is. */
    private fun connectedWhileRinging(): String {
        composeRule.waitUntilShown("Alice's connection while it rings", ::state, 20_000) { alice()?.optString("state") == "ACTIVE" }
        Thread.sleep(2_000)
        val alice = checkNotNull(alice()) { "Alice left the media server: ${state()}" }
        assertEquals("she sends something: $alice", 0, alice.optJSONArray("tracks")?.length() ?: 0)
        assertEquals("she is in the call: ${state()}", null, repository.activeCallRoomId())
        assertTrue("it stopped ringing: ${state()}", ring() != null)
        return alice.getString("sid")
    }

    /** Alice in the call with Frank: one she hung up before it was connected can still come up elsewhere, and closes itself. */
    private fun alice() = LiveKitServer.calls().firstOrNull { call -> call.any { it.isOf(FRANK) } }?.firstOrNull { it.isOf(ALICE) }

    private fun JSONObject.isOf(user: String) = optString("identity").startsWith(user)

    /** Hung up before the media server has answered: the connection that comes up after that must not stay. */
    @Test
    fun hangingUpWhileConnectingLeavesTheMediaServer() {
        listOf(0L, 300L, 700L, 1_200L).forEach { wait ->
            steerSession { startCall(dm, video = false) }
            composeRule.waitUntilShown("Alice to call", ::state) { repository.activeCallRoomId() == dm }
            Thread.sleep(wait)
            steer { hangUp() }
            composeRule.waitUntilShown("the call to end for Alice", ::state, 30_000) { repository.activeCallRoomId() == null && TelecomCalls.get(context).idle }
            LiveKitServer.waitUntilAliceLeft(settle = 3_000)
        }
    }

    /** After Element Call's own reconnect.spec.ts, and matrix-rust-rtc's e2e_resilience_reconnects_its_own_sfu. */
    @Test
    fun aCallSurvivesLosingTheNetwork() {
        BrowserCaller.call(dm, video = false, ring = true)
        composeRule.waitUntilShown("Alice's phone to ring", ::state, 60_000) { ring() != null }
        checkNotNull(checkNotNull(ring()).notification.extras.getParcelable(Notification.EXTRA_ANSWER_INTENT, PendingIntent::class.java)).tap(context)
        composeRule.waitUntilShown("the call to stand", ::state, 90_000) { call()?.connection == ElementCallConnection.Connected && franksTile() != null }
        steer { setAudioTestToneEnabled(true) }
        composeRule.waitUntilShown("Frank's beeps", ::state) { hearsFrank() }
        composeRule.waitUntilShown("Frank to hear Alice", ::state) { BrowserCaller.state().soundEnergy > 0.0001 }

        try {
            shellCommand("cmd connectivity airplane-mode enable")
            // The browser is out of the test's reach as well, so only Alice's side can be asked.
            composeRule.waitUntilShown("Frank to fall silent", { "call=${call()}" }, 30_000) { !hearsFrank() }
            assertEquals("the call ended with the network", dm, repository.activeCallRoomId())
        } finally {
            shellCommand("cmd connectivity airplane-mode disable")
            composeRule.waitUntilShown("the network", { "" }, 60_000) { runCatching { BrowserCaller.state() }.isSuccess }
        }

        composeRule.waitUntilShown("Frank's beeps again", ::state, 90_000) { franksTile() != null && hearsFrank() }
        val before = BrowserCaller.state().soundEnergy
        composeRule.waitUntilShown("Frank to hear Alice again", ::state, 90_000) { BrowserCaller.state().soundEnergy > before + 0.0001 }
        assertEquals("another call", dm, repository.activeCallRoomId())
    }

    /** Element Call stops its foreground service before that is up, which Android answers by ending the app. */
    @Test
    fun hangingUpAtOnceDoesNotEndSend() {
        repeat(8) {
            steerSession { startCall(dm, video = false) }
            runBlocking { withTimeoutOrNull(30_000) { controller.state.first { it != null } } }
            steer { hangUp() }
            composeRule.waitUntilShown("the call to end for Alice", ::state, 30_000) { repository.activeCallRoomId() == null && TelecomCalls.get(context).idle }
        }
        // The exception comes from the system a moment after.
        Thread.sleep(2_000)
        @Suppress("DEPRECATION")
        val left = context.getSystemService(android.app.ActivityManager::class.java).getRunningServices(Int.MAX_VALUE).filter { "ElementCall" in it.service.className }
        assertTrue("still running: $left", left.isEmpty())
        LiveKitServer.waitUntilAliceLeft(settle = 3_000)
    }

    private fun steer(command: io.element.android.call.api.ElementCallController.() -> Unit) = instrumentation.runOnMainSync { controller.command() }

    private fun steerSession(command: NativeMatrixCallSession.() -> Unit) = instrumentation.runOnMainSync { repository.callSession().command() }

    private fun call(): ElementCallSnapshot? = repository.runningCallSession()?.controller?.state?.value

    private fun franksTile(): MatrixRtcTile? = call()?.roster?.detail?.values?.firstOrNull { it.userId.value == FRANK }

    /**
     * Sound comes out of Frank's stream at this moment or within the next two seconds: he beeps once in each.
     * A level is counted once it changes: the last one stays when the stream stops in the middle of a beep.
     */
    private fun hearsFrank(): Boolean = runBlocking {
        withTimeoutOrNull(2_000) {
            controller.state.map { call -> franksTile()?.let { call?.audioLevels?.get(it.id.memberId)?.level } ?: 0f }
                .distinctUntilChanged().drop(1).first { it > 0.001f }
        } != null
    }

    /** Waits for a picture of Frank with something in it, while Send's screen goes on: it says which pictures the call has to fetch. */
    private fun seeFrank() {
        val member = checkNotNull(franksTile()).id.memberId
        val seen = AtomicReference("none")
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val picture = scope.async {
                controller.videoFrames(member, MatrixRtcStreamKind.CAMERA).first { frame ->
                    shades(frame).also { seen.set("${frame.width}x${frame.height} with $it shades") } > 32
                }
            }
            composeRule.waitUntilShown("a picture of Frank", { "last=${seen.get()} ${state()}" }) { picture.isCompleted }
        } finally {
            scope.cancel()
        }
    }

    /** Between the darkest and the lightest point: nothing in a black or grey picture, much in the browser's test picture. */
    private fun shades(frame: MatrixRtcVideoFrame): Int {
        val luma = frame.dataY
        val points = (0 until frame.height step 16).flatMap { y -> (0 until frame.width step 16).map { x -> luma.get(luma.position() + y * frame.strideY + x).toInt() and 0xff } }
        return points.max() - points.min()
    }

    private fun ring(): StatusBarNotification? = notifications.activeNotifications.firstOrNull { it.tag == dm && it.id == IncomingCalls.NOTIFICATION_ID }

    private fun state(): String {
        val call = runCatching { call() }.getOrNull()
        return "call=${call?.callData?.roomId}/${call?.connection} tiles=${call?.roster?.detail?.values} levels=${call?.audioLevels} " +
            "encryption=${call?.frameEncryption} missingKeys=${call?.membersMissingKeys} interruptions=${call?.interruptions} " +
            "camera=${call?.isCameraEnabled}/${call?.isCameraPermissionGranted} ringing=${IncomingCalls.ringing.value.keys} " +
            "browser=${runCatching { BrowserCaller.state() }} livekit=${LiveKitServer.state()}"
    }
}
