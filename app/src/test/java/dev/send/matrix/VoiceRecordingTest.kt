package dev.send.matrix

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The voice recorder in the composer: hold, slide to cancel, slide up to lock, and the panel under it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class VoiceRecordingTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private val sent = mutableListOf<VoiceRecording>()
    private val capture by lazy { FakeCapture(folder.newFile("voice.ogg")) }
    private var dark by mutableStateOf(false)
    private var leaveMessage by mutableStateOf<Boolean?>(null)

    private class FakeCapture(private val clip: File) : VoiceCapture {
        var recording = false
        var isPaused = false
        var suppressing: Boolean? = true
        private var samples = 0
        override val elapsedMillis: Long get() = if (recording) 1_000L + samples * 50L else 0L
        override fun start(): Boolean {
            recording = true
            samples = 0
            return true
        }
        override fun sampleAmplitude(): Float = listOf(0.1f, 0.35f, 0.7f, 0.5f, 0.2f)[samples++ % 5]
        override fun stop(): VoiceRecording? =
            (if (recording && elapsedMillis > 1_050) VoiceRecording(clip, elapsedMillis, List(40) { (it % 7) / 7f }) else null).also { recording = false }
        override fun cancel() {
            recording = false
            isPaused = false
        }
        override val paused: Boolean get() = isPaused
        override fun pause() {
            isPaused = true
        }
        override fun resume() {
            isPaused = false
        }
        override val noiseCancellation: Boolean? get() = suppressing
        override fun setNoiseCancellation(on: Boolean) {
            suppressing = on
        }
    }

    @Before
    fun openConversation() {
        // The recording timer ticks with delay(): the clock is moved by hand.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) {
                ConversationScreen(
                    title = "Maya", isDirect = true, draft = "", onDraft = {},
                    messages = listOf(MatrixMessage(id = "\$1", sender = "@maya:example.org", text = "Made it home. Thanks for today!", own = false, timestampMillis = 1_760_000_000_000, reactions = emptyList(), senderName = "Maya")),
                    onBack = {}, onSend = {}, onOlder = {}, onReact = { _, _ -> }, onCall = {}, onSendAttachment = {},
                    onSendVoice = { sent += it }, loadMedia = { _, _ -> error("No media here.") }, uploading = false, error = "",
                    decryptionActionLabel = null, onDecryptionAction = {}, voiceCapture = capture,
                    leaveMessage = leaveMessage, onLeavingMessage = { leaveMessage = null },
                )
            }
        }
        frames(500)
    }

    /** Input and effects the main thread still holds first, then the clock. */
    private fun frames(millis: Long) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(millis)
        compose.waitForIdle()
    }
    private fun button() = compose.onNodeWithContentDescription("Voice message")
    private fun dp(value: Int) = with(compose.density) { value.dp.toPx() }

    private fun shot(name: String) {
        val into = System.getProperty("send.screenshots")?.takeIf { it.isNotBlank() } ?: return
        File(into).mkdirs()
        File(into, "$name.png").outputStream().use {
            compose.onNode(isRoot()).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun lock() {
        button().performTouchInput {
            down(center)
            moveBy(Offset(0f, -dp(60)))
            moveBy(Offset(0f, -dp(60)))
            up()
        }
        frames(1_000)
    }

    @Test
    fun afterACallNobodyAnsweredTheRecorderIsOpenButWaits() {
        leaveMessage = false
        frames(1_000)
        shot("voice-after-call")
        assertFalse("recorded without being asked", capture.recording)
        assertEquals("taken once", null, leaveMessage)
        compose.onNodeWithText("Tap to record your voice").assertIsDisplayed()
    }

    @Test
    fun holdingRecordsAndReleasingSends() {
        button().performTouchInput { down(center) }
        frames(100)
        shot("voice-press")
        frames(700)
        assertTrue(capture.recording)
        compose.onNodeWithText("Slide to cancel").assertIsDisplayed()
        compose.onNodeWithContentDescription("Slide up to lock").assertIsDisplayed()
        shot("voice-hold")
        button().performTouchInput { up() }
        frames(500)
        assertEquals(1, sent.size)
        compose.onNodeWithText("Message").assertIsDisplayed()
    }

    @Test
    fun slidingAwayAndReleasingDiscards() {
        button().performTouchInput { down(center) }
        frames(300)
        button().performTouchInput { moveBy(Offset(-dp(50), 0f)) }
        frames(200)
        compose.onNodeWithText("Slide to cancel").assertIsDisplayed()
        button().performTouchInput { moveBy(Offset(-dp(60), 0f)) }
        frames(300)
        compose.onNodeWithText("Release to cancel").assertIsDisplayed()
        shot("voice-cancel")
        button().performTouchInput { up() }
        frames(300)
        assertFalse(capture.recording)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun theLockOpensThePanelWithNoiseCancellation() {
        button().performTouchInput { down(center); moveBy(Offset(0f, -dp(90))) }
        frames(400)
        shot("voice-near-lock")
        button().performTouchInput { up() }
        frames(500)
        sent.clear()
        lock()
        compose.onNodeWithText("Pause").assertIsDisplayed()
        assertTrue(capture.recording)
        shot("voice-locked")
        compose.onNodeWithText("Noise cancellation ON").performClick()
        frames(300)
        assertEquals(false, capture.suppressing)
        compose.onNodeWithText("Noise cancellation OFF").assertIsDisplayed()
        dark = true
        frames(300)
        shot("voice-locked-dark")
        compose.onNodeWithContentDescription("Stop recording").performClick()
        frames(500)
        compose.onNodeWithContentDescription("Play recording").assertIsDisplayed()
        compose.onNodeWithContentDescription("Stop recording").assertIsNotEnabled()
        shot("voice-stopped-dark")
        compose.onNodeWithContentDescription("Add \uD83E\uDD73 to the voice message").performClick()
        frames(300)
        compose.onNodeWithText("Attach").assertIsEnabled().performClick()
        frames(700)
        compose.onAllNodesWithText("Restart").assertCountEquals(0)
        shot("voice-attached-dark")
        compose.onNodeWithContentDescription("Send voice message").performClick()
        frames(300)
        assertEquals(listOf<String?>("\uD83E\uDD73"), sent.map { it.effect })
    }

    @Test
    fun aLockedRecordingPausesAndResumes() {
        lock()
        compose.onNodeWithText("Pause").performClick()
        frames(300)
        assertTrue(capture.paused)
        compose.onNodeWithText("Resume").assertIsDisplayed()
        compose.onNodeWithText("Resume").performClick()
        frames(300)
        assertFalse(capture.paused)
        compose.onNodeWithContentDescription("Stop recording").performClick()
        frames(500)
        compose.onNodeWithContentDescription("Play recording").assertIsDisplayed()
    }

    @Test
    fun aTapOpensTheRecorder() {
        button().performTouchInput { down(center); up() }
        frames(700)
        assertTrue(sent.isEmpty())
        assertFalse(capture.recording)
        compose.onNodeWithText("Tap to record your voice").assertIsDisplayed()
        compose.onNodeWithText("Attach").assertIsNotEnabled()
        shot("voice-ready")
        compose.onNodeWithContentDescription("Start recording").performClick()
        frames(700)
        assertTrue(capture.recording)
        compose.onNodeWithContentDescription("Stop recording").performClick()
        frames(500)
        compose.onNodeWithText("Restart").performClick()
        frames(500)
        assertTrue(capture.recording)
        compose.onNodeWithContentDescription("Hide voice recorder").performClick()
        frames(700)
        assertFalse(capture.recording)
        compose.onAllNodesWithText("Restart").assertCountEquals(0)
        compose.onNodeWithText("Voice message discarded").assertIsDisplayed()
    }

    @Test
    fun cancelIsThereWhileRecordingAndAfter() {
        lock()
        frames(500)
        shot("voice-recording-cancel")
        compose.onNodeWithText("Cancel").performClick()
        frames(700)
        assertFalse(capture.recording)
        compose.onNodeWithText("Voice message discarded").assertIsDisplayed()
        lock()
        frames(500)
        compose.onNodeWithContentDescription("Stop recording").performClick()
        frames(500)
        compose.onNodeWithText("Cancel").performClick()
        frames(700)
        compose.onAllNodesWithText("Attach").assertCountEquals(0)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun phonesThatCantCancelNoiseDontOfferIt() {
        capture.suppressing = null
        lock()
        compose.onNodeWithText("Restart").assertIsDisplayed()
        compose.onAllNodesWithText("Noise cancellation", substring = true).assertCountEquals(0)
    }
}
