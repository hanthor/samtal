package dev.send.matrix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import java.io.IOException
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings → Bridges, and how it words a bridge's state. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class BridgesPageTest {
    @get:Rule val compose = createComposeRule()

    private fun show(load: suspend () -> List<BridgeStatus>) = compose.setContent { BridgesPage(load, onBack = {}) }

    private fun logins(vararg states: BridgeState) =
        listOf(BridgeStatus("whatsapp", "WhatsApp", states.map { BridgeLogin("login ${it.name}", it) }))

    private fun assertShown(vararg texts: String) = texts.forEach { compose.onNodeWithText(it).assertIsDisplayed() }

    @Test
    fun loginsBridgesWithoutAnyAndSilentOnesAreListed() {
        show {
            logins(BridgeState.CONNECTED, BridgeState.CONNECTING) +
                BridgeStatus("signal", "Signal", emptyList()) + BridgeStatus("telegram", "Telegram", null)
        }
        assertShown("WhatsApp", "login CONNECTED", "Connected", "Connecting", "Signal", "Not signed in", "Telegram", "Unavailable")
    }

    @Test
    fun anAccountWithoutBridgesSaysSo() {
        show { emptyList() }
        assertShown("This account has no bridges.")
    }

    @Test
    fun aListThatCantBeHadCanBeAskedForAgain() {
        var asked = 0
        show { if (asked++ == 0) throw IOException("offline") else logins(BridgeState.CONNECTED) }
        assertShown("The bridges couldn’t be listed.")
        compose.onNodeWithText("Try again").performClick()
        assertShown("Connected")
    }

    @Test
    fun onlyABeeperAccountHasTheRowAndItOpensThePage() {
        var bridges by mutableStateOf<(suspend () -> List<BridgeStatus>)?>(null)
        compose.setContent {
            SettingsScreen(
                notificationSummary = "", onNotifications = {}, sounds = true, onSounds = {}, theme = ThemeChoice.Light, onTheme = {}, linkPreviews = true, onLinkPreviews = {},
                securitySummary = "", onSecurity = {}, onDevices = {}, onBlocked = {}, onArchived = {}, onAbout = {}, bridges = bridges, onBack = {},
            )
        }
        compose.onNodeWithText("Bridges").assertDoesNotExist()
        bridges = { logins(BridgeState.CONNECTED) }
        compose.onNodeWithText("Bridges").performScrollTo().performClick()
        assertShown("login CONNECTED")
    }

    /** The call screen's "Connected" says a call was put through. */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun aConnectedBridgeIsNotAnAnsweredCallInChinese() {
        show { logins(BridgeState.CONNECTED) }
        assertShown("已连接")
    }

    /** "Verbinden" would read as something to tap. */
    @Test
    @Config(qualifiers = "+de")
    fun connectingIsAStateAndNotAnActionInGerman() {
        show { logins(BridgeState.CONNECTING) }
        assertShown("Verbindung wird hergestellt")
    }

    /** "Non connecté" would read as a lost connection. */
    @Test
    @Config(qualifiers = "+fr")
    fun notSignedInIsNotALostConnectionInFrench() {
        show { listOf(BridgeStatus("signal", "Signal", emptyList())) }
        assertShown("Aucune session ouverte")
    }
}
