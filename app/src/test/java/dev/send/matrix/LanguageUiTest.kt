package dev.send.matrix

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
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
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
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

/** Reading aloud and translating in a conversation. Saves pictures like [ScreenUiTest]. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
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

    private fun show(voice: ReadingVoice = StandInVoice(), unread: Int = 0, dark: Boolean = false, translator: MessageTranslator = StandInTranslator(emptyList()), offer: TranslateOffer = TranslateOffer.OnRequest) = compose.setContent {
        SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) {
            var settings by remember { mutableStateOf(ChatSettings(translate = offer)) }
            var draft by remember { mutableStateOf("") }
            ConversationScreen(
                title = "Maya", isDirect = true, draft = draft, onDraft = { draft = it }, messages = chat,
                onBack = {}, onSend = {}, onOlder = {}, onReact = { _, _ -> }, onCall = {}, onSendAttachment = {}, onSendVoice = {},
                loadMedia = { _, _ -> error("No media in this fixture.") }, uploading = false, error = "",
                decryptionActionLabel = null, onDecryptionAction = {}, unreadCount = unread,
                readingVoice = voice, messageLanguage = { if (it.startsWith("Wie")) "de" else "en" }, translator = translator,
                chatSettings = settings, details = details { settings = settings.copy(translate = it) },
            )
        }
    }

    private class StandInTranslator(private val from: List<SourceLanguage> = listOf(SourceLanguage("de", ModelState.OnPhone))) : MessageTranslator {
        override suspend fun sources() = from
        override suspend fun translate(text: String, from: String) = "How was the trip? Tell me all about it over dinner."
        override fun settings(): PendingIntent = PendingIntent.getActivity(ApplicationProvider.getApplicationContext(), 0, Intent("translation.settings"), PendingIntent.FLAG_IMMUTABLE)
    }

    private fun details(translate: (TranslateOffer) -> Unit) = ConversationDetailsActions(
        load = {
            RoomDetails(
                roomId = "!a:example.org", name = "Maya", topic = null, avatarUrl = null, direct = true, encrypted = true, people = emptyList(),
                notifications = NotificationLevel.All, canInvite = false, canRename = false, canSetTopic = false, canSetAvatar = false, dmUserId = null, dmIdentity = null,
            )
        },
        setNotifications = {}, invite = {}, rename = {}, setTopic = {}, setAvatar = {}, archive = {}, delete = {}, block = {}, message = {}, setTranslate = translate,
    )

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

    private val german = "Wie war die Reise? Erzähl mir alles beim Abendessen."
    private val english = "How was the trip? Tell me all about it over dinner."

    @Test
    fun aMessageIsTranslatedWithTheOriginalOneTapAway() {
        val voice = StandInVoice()
        show(voice, translator = StandInTranslator())
        compose.onNodeWithText("Translate from German").assertDoesNotExist()
        longPress(german)
        compose.onNodeWithText("Translate").performClick()
        compose.onNodeWithText(english).assertIsDisplayed()
        shot("translated")
        // Reading aloud reads what is on the screen.
        longPress(english)
        compose.onNodeWithText("Translate").assertDoesNotExist()
        compose.onNodeWithText("Read aloud").performClick()
        compose.runOnIdle { assertEquals(listOf("How was the trip?"), voice.begun) }
        compose.onNodeWithText("Translated from German · Show original").performClick()
        compose.onNodeWithText(german).assertIsDisplayed()
        compose.onNodeWithText("Show translation").performClick()
        compose.onNodeWithText(english).assertIsDisplayed()
    }

    @Test
    fun messagesInThePhonesLanguageAreNotTranslated() {
        show(translator = StandInTranslator())
        longPress("Dinner at seven.")
        compose.onNodeWithText("Copy").assertIsDisplayed()
        compose.onNodeWithText("Translate").assertDoesNotExist()
    }

    @Test
    fun aPhoneThatCannotTranslateDoesNotOfferIt() {
        show(offer = TranslateOffer.Always)
        compose.onNodeWithText("Translate from German").assertDoesNotExist()
        longPress(german)
        compose.onNodeWithText("Copy").assertIsDisplayed()
        compose.onNodeWithText("Translate").assertDoesNotExist()
    }

    @Test
    fun aConversationCanAlwaysOfferOrNever() {
        show(translator = StandInTranslator(), offer = TranslateOffer.Always, dark = true)
        compose.onNodeWithText("Translate from German").assertIsDisplayed()
        shot("translate-offer-dark")
        compose.onNodeWithText("Maya").performClick()
        compose.onNodeWithTag(DETAILS_LIST_TAG).performScrollToNode(hasText("Translate messages"))
        shot("translate-setting")
        compose.onNodeWithText("Translate messages").performClick()
        compose.onNodeWithText("Never").performClick()
        compose.onNodeWithText("OK").performClick()
        // The conversation behind has one too.
        compose.onAllNodesWithContentDescription("Back")[1].performClick()
        compose.onNodeWithText("Translate from German").assertDoesNotExist()
        longPress(german)
        compose.onNodeWithText("Translate").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-420dpi", fontScale = 2f)
    fun aLanguageThatIsNotThereSaysSo() {
        show(translator = StandInTranslator(listOf(SourceLanguage("de", ModelState.NotDownloaded))), offer = TranslateOffer.Always)
        compose.onNodeWithText("Translate from German").performClick()
        compose.onNodeWithText("German isn't on this phone yet.", substring = true).assertIsDisplayed()
        shot("translate-missing-large")
        compose.onNodeWithText("Try again").assertIsDisplayed()
        compose.onNodeWithText("Open settings").performClick()
        assertEquals("translation.settings", shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity?.action)
    }
}
