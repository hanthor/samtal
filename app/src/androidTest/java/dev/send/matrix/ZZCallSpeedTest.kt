package dev.send.matrix

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dev.send.matrix.calls.CallTimings
import dev.send.matrix.calls.TelecomCalls
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.NotificationRouter
import dev.send.matrix.notifications.PushedEvent
import dev.send.matrix.notifications.onPushed
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * How long calls take to ring and to connect, step by step ([CallTimings]), against the local backend. Not a check:
 * dev/calls/speed.sh runs it over networks of different delays and compares builds. Each round logs one line of JSON
 * under [TAG]. Runs only when asked to, with the instrumentation argument `callSpeedRounds`.
 */
@RunWith(AndroidJUnit4::class)
class ZZCallSpeedTest {
    private val rounds = InstrumentationRegistry.getArguments().getString("callSpeedRounds")?.toInt() ?: 0

    /** Outside the other rules, so it sees what fails in them and in tearDown. */
    @get:Rule(order = -2)
    val evidence = TelecomEvidence()

    @get:Rule(order = -1)
    val onRequest = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                assumeTrue("measures only with callSpeedRounds", rounds > 0)
                base.evaluate()
            }
        }
    }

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
    private var bob: TestBob? = null
    private lateinit var dm: String

    @After
    fun tearDown() {
        evidence.tearingDown()
        if (rounds == 0) return
        hangUp()
        IncomingCalls.clearAll(context)
        runCatching { BrowserCaller.hangUp() }
        bob?.close()
    }

    /** Alice taps Call in a conversation; Frank, at Element Call in a browser, joins once it rings. */
    @Test
    fun calling() {
        conversationWithFrank()
        repeat(rounds) { round ->
            composeRule.runOnUiThread { composeRule.activity.pendingConversation.value = dm }
            composeRule.waitUntilShown("the conversation", ::state) { NotificationRouter.visibleRoomId == dm }
            // Reading, before the thought of calling.
            Thread.sleep(3_000)
            composeRule.onNodeWithContentDescription("Voice call").performClick()
            composeRule.waitUntilShown("the ring to go out", ::state) { reached("ring sent") && reached("media server connected") }
            BrowserCaller.call(dm, video = false, ring = false)
            composeRule.waitUntilShown("Frank's sound", ::state) { reached("connected") && reached("others' media decrypted") }
            report("calling", round, CallTimings.shared.callSteps())
            endCall()
        }
    }

    /** Frank rings Alice, whose phone lies there with Send in the background; she answers two seconds later. */
    @Test
    fun answering() {
        conversationWithFrank()
        repeat(rounds) { round ->
            composeRule.leaveApp()
            BrowserCaller.call(dm, video = false, ring = true)
            waitUntil("the ring", ::state) { ring() != null }
            Thread.sleep(2_000)
            val tapped = SystemClock.elapsedRealtime()
            checkNotNull(checkNotNull(ring()).notification.extras.getParcelable(Notification.EXTRA_ANSWER_INTENT, PendingIntent::class.java)).tap(context)
            // The steps of the call before stay until this one is begun.
            composeRule.waitUntilShown("Frank's sound", ::state) {
                CallTimings.shared.callSince() >= tapped && reached("connected") && reached("others' media decrypted") && reached("media server connected")
            }
            report("answering", round, CallTimings.shared.callSteps(), CallTimings.shared.callSince() - tapped)
            composeRule.waitUntilShown("Frank's beep to come out", ::state, 10_000) { hearsSomebody() }
            endCall()
        }
    }

    /** Bob rings; how long after his ring is with the homeserver does Alice's phone show it, with Send alive in the background? */
    @Test
    fun ringingBySync() {
        val bob = conversationWithBob()
        composeRule.leaveApp()
        repeat(rounds) { round ->
            val event = bob.call(dm)
            val sent = SystemClock.elapsedRealtime()
            waitUntil("the ring", ::state) { rang(event) }
            report("ringing, Send in the background", round, CallTimings.shared.ringSteps(event), CallTimings.shared.ringSince(event) - sent)
            bobGivesUp(bob)
        }
    }

    /** The same with Send closed: a push brings the news. What Google or a distributor needs to deliver it isn't in here. */
    @Test
    fun ringingByPush() {
        val bob = conversationWithBob()
        composeRule.leaveApp()
        repeat(rounds) { round ->
            // What a closed process leaves behind: the session on disk. Starting the process itself isn't measured.
            runBlocking { repository.close() }
            val event = bob.call(dm)
            onPushed(context, PushedEvent(dm, event))
            waitUntil("the ring", ::state) { rang(event) }
            report("ringing, Send closed", round, CallTimings.shared.ringSteps(event))
            bobGivesUp(bob)
        }
    }

    private fun conversationWithFrank() {
        signIn()
        dm = runBlocking { repository.createEncryptedDirectRoom(FRANK) }
        BrowserCaller.join(dm)
        awaitBoth()
    }

    private fun conversationWithBob(): TestBob {
        signIn()
        dm = runBlocking { repository.createEncryptedDirectRoom(BOB) }
        return TestBob(context, "matrix-call-speed-bob").also {
            bob = it
            it.join(dm)
            awaitBoth()
        }
    }

    private fun signIn() {
        composeRule.signInAsAliceIfNeeded()
        composeRule.waitUntilShown("Alice's session", ::state) { repository.account.value != null }
    }

    private fun awaitBoth() = composeRule.waitUntilShown("both in the conversation", ::state) {
        runBlocking { repository.sdkRoom(dm)?.use { it.roomInfo().joinedMembersCount.toLong() } ?: 0L } >= 2 && repository.joinedRooms.value.any { it.id == dm }
    }

    private fun bobGivesUp(bob: TestBob) {
        bob.leaveCall(dm)
        IncomingCalls.clearAll(context)
        waitUntil("Telecom to be free", ::state, 30_000) { TelecomCalls.get(context).idle }
        Thread.sleep(1_500)
    }

    private fun endCall() {
        hangUp()
        BrowserCaller.hangUp()
        composeRule.waitUntilShown("the call to end", ::state) { repository.activeCallRoomId() == null && TelecomCalls.get(context).idle }
        LiveKitServer.waitUntilAliceLeft(settle = 2_000)
    }

    private fun hangUp() = instrumentation.runOnMainSync {
        repository.runningCallSession()?.takeIf { it.activeRoomId != null || it.starting.value != null }?.hangUp()
    }

    /** He beeps once a second, so this isn't measured. */
    private fun hearsSomebody() = repository.runningCallSession()?.controller?.state?.value
        ?.let { call -> call.audioLevels.any { (member, sound) -> member != call.ownTile?.id?.memberId && sound.level > 0.001f } } == true

    private fun reached(step: String) = CallTimings.shared.callSteps().any { it.name == step }

    private fun rang(event: String) = CallTimings.shared.ringSteps(event).any { it.name == "ringing" }

    private fun ring(): StatusBarNotification? =
        context.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.tag == dm && it.id == IncomingCalls.NOTIFICATION_ID }

    /** One line for dev/calls/speed.py; [offset] is what passed before the steps began to count. */
    private fun report(what: String, round: Int, steps: List<CallTimings.Step>, offset: Long = 0) {
        val times = JSONObject()
        steps.forEach { times.put(it.name, it.atMillis + offset) }
        Log.i(TAG, JSONObject().put("what", what).put("round", round).put("steps", times).toString())
    }

    private fun state() = "call=${CallTimings.shared.callSteps()} connection=${repository.runningCallSession()?.controller?.state?.value?.connection} " +
        "account=${repository.account.value?.userId} ringing=${IncomingCalls.ringing.value.keys} browser=${runCatching { BrowserCaller.state() }} livekit=${LiveKitServer.state()}"

    private companion object {
        const val TAG = "SendCallSpeed"
    }
}
