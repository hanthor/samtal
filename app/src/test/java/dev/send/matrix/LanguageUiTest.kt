package dev.send.matrix

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Reading aloud in a conversation. Saves pictures like [ScreenUiTest]. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class LanguageUiTest {
    @get:Rule val compose = createComposeRule()

    private fun message(id: String, text: String, own: Boolean = false) = MatrixMessage(
        id = "\$$id", sender = if (own) "@me:example.org" else "@maya:example.org", text = text, own = own,
        timestampMillis = 1_760_000_000_000 + id.toLong() * 60_000, reactions = emptyList(), senderName = "Maya".takeIf { !own },
    )

    private val chat = listOf(
        message("1", "Are you back?"),
        message("2", "Just got in", own = true),
        message("3", "Wie war die Reise? Erzähl mir alles beim Abendessen."),
        message("4", "Dinner at seven."),
    )

    /** Keeps talking until it is told to stop. */
    private class StandInVoice(override val available: Boolean = true, private val online: Boolean = false) : ReadingVoice {
        val begun = mutableListOf<String>()
        override val engine = "Speech Services"
        override suspend fun connect() = Unit
        override fun choose(language: String) = VoiceChoice("voice", language, online)
        override suspend fun say(text: String, voice: VoiceChoice) { begun += text; awaitCancellation() }
        override fun close() = Unit
    }

    private fun shot(name: String) {
        val folder = System.getProperty("send.screenshots")?.takeIf { it.isNotBlank() } ?: return
        compose.waitForIdle()
        val file = File(folder, "$name.png").apply { parentFile?.mkdirs() }
        val roots = compose.onAllNodes(SemanticsMatcher("is root") { it.isRoot })
        file.outputStream().use { roots[0].captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun show(voice: ReadingVoice = StandInVoice(), unread: Int = 0, dark: Boolean = false) = compose.setContent {
        SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) {
            var draft by remember { mutableStateOf("") }
            ConversationScreen(
                title = "Maya", isDirect = true, draft = draft, onDraft = { draft = it }, messages = chat,
                onBack = {}, onSend = {}, onOlder = {}, onReact = { _, _ -> }, onCall = {}, onSendAttachment = {}, onSendVoice = {},
                loadMedia = { _, _ -> error("No media in this fixture.") }, uploading = false, error = "",
                decryptionActionLabel = null, onDecryptionAction = {}, unreadCount = unread,
                readingVoice = voice, messageLanguage = { null },
            )
        }
    }

    private fun longPress(text: String) = compose.onNodeWithText(text).performTouchInput { longClick() }

    @Test
    fun aMessageIsReadPausedAndStopped() {
        val voice = StandInVoice()
        show(voice)
        longPress("Dinner at seven.")
        compose.onNodeWithText("Read aloud").performClick()
        compose.onNodeWithText("Reading aloud").assertIsDisplayed()
        shot("read-aloud")
        compose.onNodeWithContentDescription("Pause reading").performClick()
        compose.onNodeWithText("Reading paused").assertIsDisplayed()
        compose.onNodeWithContentDescription("Go on reading").performClick()
        assertEquals(listOf("Dinner at seven.", "Dinner at seven."), voice.begun)
        compose.onNodeWithContentDescription("Stop reading").performClick()
        compose.onNodeWithText("Reading aloud").assertDoesNotExist()
    }

    @Test
    fun readingStartsAtTheFirstUnreadMessage() {
        val voice = StandInVoice()
        show(voice, unread = 2, dark = true)
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Read unread aloud").performClick()
        compose.runOnIdle { assertEquals(listOf("Wie war die Reise?"), voice.begun) }
        shot("read-aloud-dark")
    }

    @Test
    fun anOnlineVoiceIsAskedAboutFirst() {
        val voice = StandInVoice(online = true)
        show(voice)
        longPress("Dinner at seven.")
        compose.onNodeWithText("Read aloud").performClick()
        compose.onNodeWithText("Read with an online voice?").assertIsDisplayed()
        assertEquals(emptyList<String>(), voice.begun)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Reading aloud").assertDoesNotExist()
    }

    @Test
    fun aPhoneWithoutSpeechDoesNotOfferReading() {
        show(StandInVoice(available = false), unread = 2)
        longPress("Dinner at seven.")
        compose.onNodeWithText("Copy").assertIsDisplayed()
        compose.onNodeWithText("Read aloud").assertDoesNotExist()
    }

    @Test
    fun talkBackIsNotTalkedOver() {
        val manager = ApplicationProvider.getApplicationContext<Application>().getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val voice = StandInVoice()
        show(voice)
        longPress("Dinner at seven.")
        compose.onNodeWithText("Read aloud").performClick()
        compose.onNodeWithText("Reading aloud").assertIsDisplayed()
        compose.runOnUiThread { shadowOf(manager).setTouchExplorationEnabled(true) }
        compose.waitForIdle()
        compose.onNodeWithText("Reading aloud").assertDoesNotExist()
        longPress("Dinner at seven.")
        compose.onNodeWithText("Read aloud").assertDoesNotExist()
        shadowOf(manager).setTouchExplorationEnabled(false)
    }
}
