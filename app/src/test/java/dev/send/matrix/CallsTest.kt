package dev.send.matrix

import android.graphics.Bitmap
import android.os.ParcelUuid
import android.telecom.DisconnectCause
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlResult
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallEndpointCompat
import dev.send.matrix.calls.FlyingReaction
import dev.send.matrix.calls.callFailure
import io.element.android.call.api.ElementCallEndReason
import io.element.android.call.api.ElementCallFailure
import dev.send.matrix.calls.CallAudio
import dev.send.matrix.calls.CallAudioFocus
import dev.send.matrix.calls.CallPhase
import dev.send.matrix.calls.CallRegistrar
import dev.send.matrix.calls.CallScreen
import dev.send.matrix.calls.CallScreenActions
import dev.send.matrix.calls.CallScreenState
import dev.send.matrix.calls.CallTile
import dev.send.matrix.calls.SystemCall
import dev.send.matrix.calls.SystemCallEnd
import dev.send.matrix.calls.SystemCallRequests
import dev.send.matrix.calls.TelecomCalls
import dev.send.matrix.calls.callGridColumns
import dev.send.matrix.calls.callTimer
import io.element.android.call.api.audio.AudioFocus
import io.element.android.call.api.audio.CallAudioDevice
import io.element.android.call.api.audio.CallAudioDeviceController
import io.element.android.call.api.audio.CallAudioDeviceType
import io.element.android.call.api.rtc.MatrixRtcTileId
import io.element.android.call.api.rtc.MatrixRtcTileKind
import androidx.core.telecom.CallException
import kotlinx.coroutines.delay
import java.io.File
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Native calls on the JVM: how Send's calls and Android's Telecom service drive each other, and the call screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class CallsTest {
    @get:Rule val compose = createComposeRule()

    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @After fun tearDown() = scope.cancel()

    private val earpiece = CallEndpointCompat("Earpiece", CallEndpointCompat.TYPE_EARPIECE, ParcelUuid(UUID(0, 1)))
    private val speaker = CallEndpointCompat("Speaker", CallEndpointCompat.TYPE_SPEAKER, ParcelUuid(UUID(0, 2)))
    private val headset = CallEndpointCompat("Pixel Buds", CallEndpointCompat.TYPE_BLUETOOTH, ParcelUuid(UUID(0, 3)))

    /** Telecom as an app sees it: remembers what was asked and lets the test act for the system. */
    private inner class FakeTelecom(private val refuses: Boolean = false) : CallRegistrar {
        val log = mutableListOf<String>()
        lateinit var attributes: CallAttributesCompat
        lateinit var answer: suspend (Int) -> Unit
        lateinit var disconnect: suspend (DisconnectCause) -> Unit
        val endpoints = MutableStateFlow(listOf(earpiece, speaker))
        val current = MutableStateFlow(earpiece)
        val muted = MutableStateFlow(false)

        override suspend fun addCall(
            attributes: CallAttributesCompat,
            onAnswer: suspend (Int) -> Unit,
            onDisconnect: suspend (DisconnectCause) -> Unit,
            block: CallControlScope.() -> Unit,
        ) {
            check(!refuses) { "No Telecom" }
            this.attributes = attributes
            answer = onAnswer
            val over = CompletableDeferred<Unit>()
            disconnect = { cause -> onDisconnect(cause); over.complete(Unit) }
            // Like Core-Telecom's: returns only once everything [block] launched is done, which nobody does for it.
            coroutineScope {
                launch {
                    val context = coroutineContext
                    object : CallControlScope {
                        override val coroutineContext: CoroutineContext = context
                        override fun getCallId() = ParcelUuid(UUID(1, 1))
                        override suspend fun setActive() = did("active")
                        override suspend fun setInactive() = did("inactive")
                        override suspend fun answer(callType: Int) = did("answer $callType")
                        override suspend fun disconnect(disconnectCause: DisconnectCause) = did("disconnect ${disconnectCause.code}").also { over.complete(Unit) }
                        override suspend fun requestEndpointChange(endpoint: CallEndpointCompat) = did("route ${endpoint.name}").also { current.value = endpoint }
                        override val currentCallEndpoint: Flow<CallEndpointCompat> = current
                        override val availableEndpoints: Flow<List<CallEndpointCompat>> = endpoints
                        override val isMuted: Flow<Boolean> = muted
                    }.block()
                    over.await()
                }
            }
        }

        private fun did(what: String): CallControlResult {
            log += what
            return CallControlResult.Success()
        }
    }

    private class Requests : SystemCallRequests {
        val log = mutableListOf<String>()
        override fun onAnswer(call: SystemCall) { log += "answer ${call.roomId}" }
        override fun onDisconnect(call: SystemCall, ringing: Boolean) { log += if (ringing) "reject ${call.roomId}" else "hang up ${call.roomId}" }
        override fun onMuted(call: SystemCall, muted: Boolean) { log += if (muted) "mute" else "unmute" }
    }

    private val requests = Requests()
    private fun calls(telecom: CallRegistrar) = TelecomCalls(telecom, scope, requests)
    private val maya = SystemCall("!dm:example.org", "Maya", "@maya:example.org", video = false, incoming = true)

    /** Telecom as Android runs it: no new call while one is there, and a moment to let a call go. */
    private inner class BusyTelecom(private var refusals: Int = 0) : CallRegistrar {
        private val telecom = java.util.concurrent.atomic.AtomicInteger()
        var added = 0
        override suspend fun addCall(
            attributes: CallAttributesCompat,
            onAnswer: suspend (Int) -> Unit,
            onDisconnect: suspend (DisconnectCause) -> Unit,
            block: CallControlScope.() -> Unit,
        ) {
            if (telecom.get() > 0 || refusals-- > 0) throw CallException(CallException.ERROR_CALL_NOT_PERMITTED_AT_PRESENT_TIME)
            telecom.incrementAndGet()
            added++
            try {
                FakeTelecom().addCall(attributes, onAnswer, onDisconnect, block)
                delay(100)
            } finally {
                telecom.decrementAndGet()
            }
        }
    }

    @Test
    fun aCallRightAfterHangingUpWaitsForTelecomToLetTheLastOneGo() = runBlocking {
        val telecom = BusyTelecom()
        val calls = calls(telecom)
        assertTrue(calls.start(maya))
        calls.end(maya.roomId, SystemCallEnd.Local)
        assertTrue(calls.start(maya))
        assertEquals(2, telecom.added)
        assertTrue(calls.contains(maya.roomId))
    }

    @Test
    fun anEndedCallIsLetGo() = runBlocking {
        val telecom = FakeTelecom()
        val calls = calls(telecom)
        calls.ring(maya)
        calls.end(maya.roomId, SystemCallEnd.Missed)
        withTimeout(2_000) { while (!calls.idle) delay(10) }
        // Also when a watch hangs up.
        calls.ring(maya)
        assertFalse(calls.idle)
        telecom.disconnect(DisconnectCause(DisconnectCause.LOCAL))
        withTimeout(2_000) { while (!calls.idle) delay(10) }
    }

    @Test
    fun aCallRefusedForAMomentIsOfferedOnceMore() = runBlocking {
        assertTrue(calls(BusyTelecom(refusals = 1)).start(maya))
        assertFalse(calls(BusyTelecom(refusals = 2)).start(maya))
    }

    /** The calling library may ask for something that only a newer Android has. */
    @Test
    fun aCallGoesOnWhereTheLibraryDoesNotFitAndroid() = runBlocking {
        val calls = calls({ _, _, _, _ -> throw NoSuchFieldError("SDK_INT_FULL") })
        assertFalse(calls.start(maya))
        calls.ring(maya)
        withTimeout(2_000) { while (!calls.idle) delay(10) }
        assertFalse(calls.contains(maya.roomId))
    }

    @Test
    fun aRingAnsweredInSendIsAnsweredForTheSystemToo() = runBlocking {
        val telecom = FakeTelecom()
        val calls = calls(telecom)
        calls.ring(maya)
        assertEquals("Maya", telecom.attributes.displayName)
        assertEquals("matrix:@maya:example.org", android.net.Uri.decode(telecom.attributes.address.toString()))
        assertEquals(CallAttributesCompat.DIRECTION_INCOMING, telecom.attributes.direction)
        // The phone's shared call history doesn't learn who is called in Send.
        assertEquals(true, telecom.attributes.isLogExcluded)
        // The same ring arriving from another source is the same call.
        calls.ring(maya)
        assertTrue(calls.start(maya))
        assertEquals(listOf("answer ${CallAttributesCompat.CALL_TYPE_AUDIO_CALL}"), telecom.log)
        // Answering made it active; joining says nothing new.
        calls.connected(maya.roomId)
        calls.end(maya.roomId, SystemCallEnd.Local)
        calls.end(maya.roomId, SystemCallEnd.Remote)
        assertEquals(listOf("disconnect ${DisconnectCause.LOCAL}"), telecom.log.drop(1))
        assertFalse(calls.contains(maya.roomId))
        assertTrue(requests.log.isEmpty())
    }

    @Test
    fun aWatchOrHeadsetAnswersMutesAndHangsUp() = runBlocking {
        val telecom = FakeTelecom()
        val calls = calls(telecom)
        calls.ring(maya)
        telecom.answer(CallAttributesCompat.CALL_TYPE_AUDIO_CALL)
        // Joining then finds the call answered already.
        assertTrue(calls.start(maya))
        assertTrue(telecom.log.isEmpty())
        telecom.muted.value = true
        telecom.muted.value = false
        telecom.disconnect(DisconnectCause(DisconnectCause.LOCAL))
        assertEquals(listOf("answer !dm:example.org", "mute", "unmute", "hang up !dm:example.org"), requests.log)
    }

    @Test
    fun hangingUpBeforeAnsweringRejects() = runBlocking {
        val telecom = FakeTelecom()
        calls(telecom).ring(maya)
        telecom.disconnect(DisconnectCause(DisconnectCause.REJECTED))
        assertEquals(listOf("reject !dm:example.org"), requests.log)
    }

    @Test
    fun anOutgoingCallDialsUntilAnswered() = runBlocking {
        val telecom = FakeTelecom()
        val calls = calls(telecom)
        assertTrue(calls.start(maya.copy(video = true)))
        assertEquals(CallAttributesCompat.DIRECTION_OUTGOING, telecom.attributes.direction)
        assertEquals(CallAttributesCompat.CALL_TYPE_VIDEO_CALL, telecom.attributes.callType)
        assertTrue(telecom.log.isEmpty())
        calls.connected(maya.roomId)
        assertEquals(listOf("active"), telecom.log)
    }

    @Test
    fun callsWorkWithoutTelecom() = runBlocking {
        val calls = calls(FakeTelecom(refuses = true))
        calls.ring(maya)
        assertFalse(calls.contains(maya.roomId))
        assertFalse(calls.start(maya))
        assertNull(calls.audio(maya.roomId))
        // Nothing to tell anyone.
        calls.connected(maya.roomId)
        calls.end(maya.roomId, SystemCallEnd.Local)
    }

    private class FakeController : CallAudioDeviceController {
        val log = mutableListOf<String>()
        override val devices = MutableStateFlow<List<CallAudioDevice>>(emptyList())
        override val selectedDevice = MutableStateFlow<CallAudioDevice?>(null)
        override fun start(preferLoudspeaker: Boolean) { log += "start $preferLoudspeaker" }
        override fun select(device: CallAudioDevice) { log += "select ${device.type}"; selectedDevice.value = device }
        override fun setProximityBlankingAllowed(allowed: Boolean) { log += "proximity $allowed" }
        override fun stop() { log += "stop" }
    }

    @Test
    fun telecomRoutesTheAudioOfItsCalls() = runBlocking {
        val telecom = FakeTelecom()
        val calls = calls(telecom)
        calls.start(maya)
        val fallback = FakeController()
        val dark = mutableListOf<Boolean>()
        val audio = CallAudio({ calls.audio(maya.roomId) }, fallback, { dark += it }, scope)
        audio.start(preferLoudspeaker = false)
        assertEquals(listOf(CallAudioDeviceType.EARPIECE, CallAudioDeviceType.SPEAKER), audio.devices.value.map { it.type })
        assertEquals(CallAudioDeviceType.EARPIECE, audio.selectedDevice.value?.type)
        audio.setProximityBlankingAllowed(true)
        assertTrue("dark at the ear", dark.last())
        audio.select(audio.devices.value.first { it.type == CallAudioDeviceType.SPEAKER })
        assertEquals(listOf("route Speaker"), telecom.log)
        assertEquals(CallAudioDeviceType.SPEAKER, audio.selectedDevice.value?.type)
        assertFalse(dark.last())
        // Headphones connect: the system moves the call, and Send shows where it went.
        telecom.endpoints.value = listOf(earpiece, speaker, headset)
        telecom.current.value = headset
        assertEquals("Pixel Buds", audio.selectedDevice.value?.productName)
        audio.stop()
        assertTrue(audio.devices.value.isEmpty())
        assertTrue("Element Call's routing stayed out of it: ${fallback.log}", fallback.log.none { it.startsWith("start") || it == "stop" || it == "proximity true" })
    }

    @Test
    fun videoCallsStartOnTheLoudspeakerUnlessAHeadsetIsOn() = runBlocking {
        val telecom = FakeTelecom()
        val calls = calls(telecom)
        calls.start(maya)
        CallAudio({ calls.audio(maya.roomId) }, FakeController(), {}, scope).start(preferLoudspeaker = true)
        assertEquals(listOf("route Speaker"), telecom.log)
        telecom.log.clear()
        telecom.current.value = headset
        CallAudio({ calls.audio(maya.roomId) }, FakeController(), {}, scope).start(preferLoudspeaker = true)
        assertTrue(telecom.log.isEmpty())
    }

    @Test
    fun withoutTelecomElementCallRoutes() {
        val fallback = FakeController()
        val audio = CallAudio({ null }, fallback, {}, scope)
        audio.start(preferLoudspeaker = true)
        val phone = CallAudioDevice(7, CallAudioDeviceType.SPEAKER, null)
        fallback.devices.value = listOf(phone)
        audio.select(phone)
        assertEquals(phone, audio.selectedDevice.value)
        audio.stop()
        assertEquals(listOf("start true", "select SPEAKER", "stop"), fallback.log)
    }

    @Test
    fun audioWaitsUntilItIsKnownWhoRoutesIt() = runBlocking {
        val telecom = FakeTelecom()
        val calls = calls(telecom)
        val settled = CompletableDeferred<Unit>()
        val fallback = FakeController()
        val focus = mutableListOf<String>()
        val system: suspend () -> TelecomCalls.Audio? = { settled.await(); calls.audio(maya.roomId) }
        val audio = CallAudio(system, fallback, {}, scope)
        val callFocus = CallAudioFocus(system, FakeFocus(focus), scope)
        callFocus.requestAudioFocus {}
        audio.start(preferLoudspeaker = false)
        audio.setProximityBlankingAllowed(true)
        assertTrue(audio.devices.value.isEmpty())
        calls.start(maya)
        settled.complete(Unit)
        assertEquals(CallAudioDeviceType.EARPIECE, audio.selectedDevice.value?.type)
        assertTrue("Element Call's routing stayed out of it: ${fallback.log}", fallback.log.none { it.startsWith("start") || it == "proximity true" })
        audio.stop()
        callFocus.releaseAudioFocus()
        assertTrue("Telecom has the focus: $focus", focus.isEmpty())
    }

    @Test
    fun aCallHungUpBeforeItsAudioStartsLeavesNothing() = runBlocking {
        val settled = CompletableDeferred<Unit>()
        val fallback = FakeController()
        val focus = mutableListOf<String>()
        val system: suspend () -> TelecomCalls.Audio? = { settled.await(); null }
        val audio = CallAudio(system, fallback, {}, scope)
        val callFocus = CallAudioFocus(system, FakeFocus(focus), scope)
        callFocus.requestAudioFocus {}
        audio.start(preferLoudspeaker = false)
        audio.stop()
        callFocus.releaseAudioFocus()
        settled.complete(Unit)
        assertTrue("${fallback.log}", fallback.log.isEmpty())
        assertTrue("$focus", focus.isEmpty())
        // The next one, without Telecom.
        callFocus.requestAudioFocus {}
        audio.setProximityBlankingAllowed(true)
        audio.start(preferLoudspeaker = false)
        assertEquals(listOf("proximity false", "start false", "proximity true"), fallback.log)
        callFocus.releaseAudioFocus()
        assertEquals(listOf("request", "release"), focus)
    }

    private class FakeFocus(private val log: MutableList<String>) : AudioFocus {
        override fun requestAudioFocus(onFocusLost: () -> Unit) { log += "request" }
        override fun releaseAudioFocus() { log += "release" }
    }

    @Test
    fun timerAndGrid() {
        assertEquals("0:07", callTimer(7_400))
        assertEquals("12:31", callTimer(751_000))
        assertEquals("1:02:31", callTimer(3_751_000))
        assertEquals("0:00", callTimer(-5))
        assertEquals(listOf(1, 1, 2, 2, 2), listOf(1, 2, 3, 4, 8).map { callGridColumns(it, portrait = true) })
        assertEquals(listOf(1, 2, 2, 3, 4), listOf(1, 2, 4, 6, 12).map { callGridColumns(it, portrait = false) })
    }

    // --- The call screen -------------------------------------------------------------------------------------------

    private fun tile(name: String, video: Boolean = false, muted: Boolean = false, speaking: Boolean = false, local: Boolean = false, shared: Boolean = false) = CallTile(
        MatrixRtcTileId(name, if (shared) MatrixRtcTileKind.SCREEN_SHARE else MatrixRtcTileKind.PERSON),
        name, hasVideo = video, muted = muted, speaking = speaking, local = local,
    )

    private val phoneAndSpeaker = listOf(CallAudioDevice(1, CallAudioDeviceType.EARPIECE, null), CallAudioDevice(2, CallAudioDeviceType.SPEAKER, null))

    private fun screen(state: () -> CallScreenState, actions: CallScreenActions = CallScreenActions(), dark: Boolean = false, pip: Boolean = false) {
        compose.setContent {
            SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) {
                CallScreen(state(), actions, pictureInPicture = pip, now = { 151_000 }, video = { tile, modifier, _ ->
                    val hue = (tile.name.hashCode() and 0xFF) / 255f * 360f
                    Box(modifier.background(Brush.verticalGradient(listOf(Color.hsv(hue, 0.35f, 0.75f), Color.hsv(hue, 0.6f, 0.35f)))))
                })
            }
        }
    }

    private fun shot(name: String) {
        val folder = System.getProperty("send.screenshots")?.takeIf { it.isNotBlank() } ?: return
        val file = File(folder, "$name.png").apply { parentFile?.mkdirs() }
        val root = compose.onAllNodes(SemanticsMatcher("is root") { it.isRoot })[0]
        file.outputStream().use { root.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun voiceCallFromRingingToTheEnd() {
        compose.mainClock.autoAdvance = false
        val done = mutableListOf<String>()
        var state by mutableStateOf(CallScreenState("Maya Chen", phase = CallPhase.Calling, audioDevices = phoneAndSpeaker, audioDevice = phoneAndSpeaker[0]))
        screen({ state }, CallScreenActions(
            onMute = { done += "mute $it"; state = state.copy(muted = it) },
            onAudioDevice = { done += "audio ${it.type}"; state = state.copy(audioDevice = it) },
            onCamera = { done += "camera $it" },
            onHangUp = { done += "hang up" },
            onMinimize = { done += "minimize" },
        ))
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithText("Maya Chen").assertIsDisplayed()
        compose.onNodeWithContentDescription("Calling").assertIsDisplayed()
        shot("call-voice-calling")
        state = state.copy(phase = CallPhase.Connected, connectedAt = 0, others = listOf(tile("Maya Chen", speaking = true)))
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithContentDescription("Connected").assertIsDisplayed()
        compose.onNodeWithContentDescription("Mute").assert(hasStateDescription("Off")).performClick()
        compose.onNodeWithContentDescription("Speaker").performClick()
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithContentDescription("Mute").assert(hasStateDescription("On"))
        compose.onNodeWithContentDescription("Speaker").assert(hasStateDescription("On"))
        shot("call-voice-connected")
        compose.onNodeWithContentDescription("Speaker").performClick()
        compose.onNodeWithContentDescription("Video").performClick()
        compose.onNodeWithContentDescription("Minimize call").performClick()
        compose.onNodeWithContentDescription("End call").performClick()
        assertEquals(listOf("mute true", "audio SPEAKER", "audio EARPIECE", "camera true", "minimize", "hang up"), done)
        state = state.copy(phase = CallPhase.Ended)
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithContentDescription("Call ended").assertIsDisplayed()
    }

    @Test
    fun aCallNobodyAnswersOffersToLeaveAMessage() {
        compose.mainClock.autoAdvance = false
        val done = mutableListOf<String>()
        var state by mutableStateOf(CallScreenState("Maya Chen", phase = CallPhase.Calling, audioDevices = phoneAndSpeaker, audioDevice = phoneAndSpeaker[0]))
        screen({ state }, CallScreenActions(onLeaveMessage = { done += "message" }, onHangUp = { done += "close" }))
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithText("Leave a voice message").assertDoesNotExist()
        state = state.copy(offersMessage = true)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Leave a voice message").assertIsDisplayed().performClick()
        shot("call-offer-ringing")
        state = state.copy(phase = CallPhase.Ended, failure = "No answer", video = true)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Leave a video message").assertIsDisplayed().performClick()
        shot("call-offer-unanswered")
        compose.onNodeWithContentDescription("Close").performClick()
        assertEquals(listOf("message", "message", "close"), done)
    }

    @Test
    fun aHeadsetOffersAChoiceOfDevices() {
        val buds = CallAudioDevice(3, CallAudioDeviceType.BLUETOOTH, "Pixel Buds")
        val chosen = mutableListOf<CallAudioDevice>()
        screen({ CallScreenState("Maya", phase = CallPhase.Connected, connectedAt = 0, others = listOf(tile("Maya")), audioDevices = phoneAndSpeaker + buds, audioDevice = buds) }, CallScreenActions(onAudioDevice = { chosen += it }))
        compose.onNodeWithContentDescription("Audio").assert(hasStateDescription("Pixel Buds")).performClick()
        compose.onNodeWithText("Phone").performClick()
        assertEquals(listOf(phoneAndSpeaker[0]), chosen)
    }

    @Test
    fun moreOptionsHoldWhatTheToolbarDoesNot() {
        val done = mutableListOf<String>()
        var state by mutableStateOf(CallScreenState(
            "Maya Chen", phase = CallPhase.Connected, connectedAt = 0, canShareScreen = true, muted = true, others = listOf(tile("Maya Chen")),
            self = tile("Me", local = true, muted = true), audioDevices = phoneAndSpeaker, audioDevice = phoneAndSpeaker[0],
        ))
        screen({ state }, CallScreenActions(
            onShareScreen = { done += "share $it"; state = state.copy(sharingScreen = it) },
            onMessages = { done += "messages" },
            onAudioDevice = { done += "audio ${it.type}"; state = state.copy(audioDevice = it) },
            onMinimize = { done += "minimize" },
        ))
        // A voice call shows no picture of yourself, muted or not.
        compose.onNodeWithContentDescription("You").assertDoesNotExist()
        shot("call-voice-self")
        compose.onNodeWithContentDescription("More options").performClick()
        compose.waitForIdle()
        shot("call-more")
        // Two people have no use for a raised hand.
        compose.onNodeWithText("Raise hand").assertDoesNotExist()
        compose.onNodeWithText("In-call messages").performClick()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Speaker").performClick()
        compose.onNodeWithText("Share screen").performClick()
        compose.waitForIdle()
        // Choosing closes the sheet; it comes back with the way to stop.
        compose.onNodeWithText("Share screen").assertDoesNotExist()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Stop sharing").performClick()
        assertEquals(listOf("messages", "audio SPEAKER", "share true", "share false"), done)
    }

    @Test
    fun reactionsAndRaisedHands() {
        val done = mutableListOf<String>()
        val flying = mutableStateListOf<FlyingReaction>()
        var state by mutableStateOf(CallScreenState(
            "Weekend hikes", direct = false, phase = CallPhase.Connected, connectedAt = 0, reactions = listOf("👍", "🎉", "👏", "🐶"),
            others = listOf(tile("Maya").copy(handRaised = true), tile("Luis")), self = tile("Me", local = true),
        ))
        compose.setContent {
            CallScreen(
                state, now = { 151_000 }, video = { _, _, _ -> }, flying = flying, onLanded = flying::remove,
                actions = CallScreenActions(
                    onReaction = { done += it; flying += FlyingReaction(flying.size + 1L, it, "You") },
                    onRaiseHand = { done += "hand $it"; state = state.copy(handRaised = it, self = state.self?.copy(handRaised = it)) },
                ),
            )
        }
        compose.onNodeWithContentDescription("Hand raised").assertIsDisplayed()
        compose.onNodeWithContentDescription("React with 🎉").assertDoesNotExist()
        compose.onNodeWithContentDescription("Reactions").performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("React with 🎉").performClick()
        compose.mainClock.advanceTimeBy(1_200)
        compose.onNodeWithContentDescription("You reacted with 🎉").assertIsDisplayed()
        shot("call-reactions")
        // It rises out of sight and is gone; the strip stays for another.
        compose.mainClock.advanceTimeBy(4_000)
        compose.waitForIdle()
        assertEquals(emptyList<FlyingReaction>(), flying.toList())
        compose.onNodeWithContentDescription("React with 👍").assertIsDisplayed()
        compose.mainClock.autoAdvance = true
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Raise hand").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.waitForIdle()
        shot("call-hand")
        compose.onNodeWithText("Lower hand").performClick()
        assertEquals(listOf("🎉", "hand true", "hand false"), done)
    }

    @Test
    fun aCallThatEndsByItselfSaysWhy() {
        assertEquals("Call declined", callEndNotice(ElementCallEndReason.DECLINED))
        assertEquals("No answer", callEndNotice(ElementCallEndReason.UNANSWERED))
        assertEquals(null, callEndNotice(ElementCallEndReason.LEFT))
        assertEquals("Your server took too long to answer", callFailure(ElementCallFailure.JoinTimedOut))
    }

    @Test
    fun videoControlsLeaveAndComeBack() {
        compose.mainClock.autoAdvance = false
        val state = CallScreenState(
            "Maya Chen", video = true, phase = CallPhase.Connected, connectedAt = 0, cameraOn = true, canSwitchCamera = true, canShareScreen = true,
            others = listOf(tile("Maya Chen", video = true)), self = tile("Me", video = true, local = true), audioDevices = phoneAndSpeaker, audioDevice = phoneAndSpeaker[1],
        )
        screen({ state })
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithContentDescription("End call").assertIsDisplayed()
        compose.onNodeWithContentDescription("Your video").assertIsDisplayed()
        shot("call-video")
        compose.mainClock.advanceTimeBy(6_000)
        compose.onNodeWithContentDescription("End call").assertDoesNotExist()
        shot("call-video-watching")
        compose.onNode(androidx.compose.ui.test.hasClickAction() and SemanticsMatcher("shows controls") {
            androidx.compose.ui.semantics.SemanticsActions.OnClick in it.config && it.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].label == "Show controls"
        }).performClick()
        // The clock stands still, so let each change compose before its animation runs.
        repeat(10) {
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
        }
        compose.onNodeWithContentDescription("End call").assertIsDisplayed()
    }

    @Test
    fun groupCalls() {
        compose.mainClock.autoAdvance = false
        val people = listOf("Maya", "Luis", "Priya", "Theo")
        var state by mutableStateOf(CallScreenState("Weekend hikes", direct = false, phase = CallPhase.Connected, connectedAt = 0, audioDevices = phoneAndSpeaker, audioDevice = phoneAndSpeaker[1], others = people.map { tile(it, muted = it == "Luis", speaking = it == "Priya") }))
        screen({ state }, dark = true)
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithContentDescription("Connected, 5 people").assertIsDisplayed()
        compose.onNodeWithContentDescription("Muted").assertIsDisplayed()
        shot("call-group-voice-dark")
        state = state.copy(others = people.map { tile(it, video = it != "Theo", muted = it == "Luis", speaking = it == "Priya") }, cameraOn = true, self = tile("Me", video = true, local = true))
        compose.mainClock.advanceTimeBy(1_000)
        shot("call-group-video-dark")
        state = state.copy(others = listOf(tile("Luis", video = true, shared = true)) + state.others)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Luis's screen").assertIsDisplayed()
        shot("call-group-sharing-dark")
    }

    @Test
    fun pictureInPictureShowsOnlyThePicture() {
        screen({ CallScreenState("Maya", phase = CallPhase.Connected, connectedAt = 0, others = listOf(tile("Maya", video = true)), cameraOn = true) }, pip = true)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("End call").assertDoesNotExist()
        compose.onNodeWithText("Maya").assertDoesNotExist()
    }

    @Test
    fun aFailedCallSaysWhyAndCloses() {
        var closed = 0
        screen({ CallScreenState("Maya", phase = CallPhase.Failed, failure = "The homeserver has no call service") }, CallScreenActions(onHangUp = { closed++ }))
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("The homeserver has no call service").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun theBarOverSendLeadsBackToTheCall() {
        var returned = 0
        compose.mainClock.autoAdvance = false
        compose.setContent { SendTheme { ReturnToCallBar("Maya Chen", voice = true, connectedAt = null, onReturn = { returned++ }) } }
        compose.onNodeWithText("Connecting…").assertIsDisplayed()
        compose.onNodeWithText("Maya Chen").performClick()
        assertEquals(1, returned)
        shot("call-bar")
    }
}
