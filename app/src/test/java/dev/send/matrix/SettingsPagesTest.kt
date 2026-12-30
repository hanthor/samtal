package dev.send.matrix

import android.app.Application
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings' pages and the choices that have an effect of their own. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class SettingsPagesTest {
    @get:Rule val compose = createComposeRule()

    private val settings get() = SendSettings.get(ApplicationProvider.getApplicationContext<Application>())

    @After
    fun backToDefaults() {
        settings.setSmartReplySends(false)
        settings.setDownloadOnMobile(true)
        settings.setDownloadRoaming(false)
        settings.setPreviewsWifiOnly(false)
        settings.setTranscripts(true)
    }

    private fun showSettings() = compose.setContent {
        SendTheme(ThemeChoice.Light) {
            SettingsScreen(
                notificationSummary = "", onNotifications = {}, sounds = true, onSounds = {}, theme = ThemeChoice.System, onTheme = {}, linkPreviews = true, onLinkPreviews = {},
                securitySummary = "", onSecurity = {}, onDevices = {}, onBlocked = {}, onArchived = {}, onAbout = {}, accountId = "@maya:example.org", onBack = {},
            )
        }
    }

    private fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

    @Test
    fun theChoicesArePickedAndKept() {
        showSettings()
        tap("Chat & messaging")
        compose.onNodeWithText("example.org").assertExists()
        tap("Auto-download over mobile data")
        tap("Auto-download while roaming")
        compose.onNodeWithContentDescription("Back").performClick()
        tap("Suggestions")
        tap("Smart replies")
        compose.onNodeWithText("Edit before sending").assertIsSelected()
        tap("Send immediately")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        tap("Automatic previews")
        tap("Only download previews on Wi-Fi")
        compose.onNodeWithContentDescription("Back").performClick()
        tap("Voice message transcription")
        compose.onNodeWithText("Show transcripts of voice messages").assertIsOn().performClick()
        compose.runOnIdle {
            assertFalse(settings.downloadOnMobile.value)
            assertTrue(settings.downloadRoaming.value)
            assertTrue(settings.smartReplySends.value)
            assertTrue(settings.previewsWifiOnly.value)
            assertFalse(settings.transcripts.value)
        }
    }

    @Test
    fun aSuggestedReplyIsSentOnlyWhenChosenSo() {
        val calls = mutableListOf<String>()
        compose.setContent { SendTheme { SmartReplyRow(listOf("Sure"), onPick = { calls += "draft $it" }, onSendNow = { calls += "send $it" }) } }
        compose.onNodeWithText("Sure").performClick()
        compose.runOnIdle { settings.setSmartReplySends(true) }
        compose.onNodeWithText("Sure").performClick()
        compose.runOnIdle { assertEquals(listOf("draft Sure", "send Sure"), calls) }
    }

    @Test
    fun aReplySentAtOnceStillWaitsForUndoSend() {
        val calls = mutableListOf<String>()
        fun send(hold: ((HeldDraft) -> Unit)?) =
            sendSuggestedReply("Sure", hold, { calls += "draft $it" }, { _, _ -> calls += "send" }, {}, { calls += "problem $it" })
        send(null)
        send { calls += "held ${it.text}" }
        send { error("full") }
        assertEquals(listOf("draft Sure", "send", "held Sure", "draft Sure", "problem full"), calls)
    }

    @Test
    fun whatIsDownloadedUnasked() {
        val wifi = NetworkCost()
        val mobile = NetworkCost(metered = true)
        val abroad = NetworkCost(metered = true, roaming = true)
        assertTrue(mayAutoDownload(wifi, onMobile = false, roaming = false))
        assertTrue(mayAutoDownload(mobile, onMobile = true, roaming = false))
        assertFalse(mayAutoDownload(mobile, onMobile = false, roaming = true))
        assertFalse(mayAutoDownload(abroad, onMobile = true, roaming = false))
        assertTrue(mayAutoDownload(abroad, onMobile = false, roaming = true))
    }
}
