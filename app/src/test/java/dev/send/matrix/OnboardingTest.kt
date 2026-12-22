package dev.send.matrix

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** First run, page by page. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class OnboardingTest {
    @get:Rule val compose = createComposeRule()

    private var homeserver by mutableStateOf("")
    private var user by mutableStateOf("")
    private var password by mutableStateOf("")
    private var busy by mutableStateOf(false)
    private var error by mutableStateOf("")
    private val done = mutableListOf<String>()

    private fun setup(theme: ThemeChoice = ThemeChoice.Light) {
        // The welcome picture never stops moving.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SendTheme(theme) {
                SignInScreen(
                    homeserver, { homeserver = it }, user, { user = it }, password, { password = it }, busy, error, { done += "cancel" },
                    ssoPending = false, onCancelSso = {}, onQrLogin = { done += "qr" }, onSsoLogin = { done += "sso" }, onLogin = { done += "login" },
                )
            }
        }
        settle()
    }

    private fun settle() = repeat(8) {
        compose.mainClock.advanceTimeBy(150)
        compose.waitForIdle()
    }

    private fun press(text: String) {
        compose.onNodeWithText(text).performClick()
        settle()
    }

    private fun back() {
        compose.onNodeWithContentDescription("Back").performClick()
        settle()
    }

    @Test
    fun oneQuestionToAPage() {
        setup()
        saveScreenshot(compose, "setup-welcome")
        press("Get started")
        assertEquals("matrix.org", homeserver)
        compose.onNodeWithText("matrix.org").assertIsSelected()
        saveScreenshot(compose, "setup-server")
        press("Another server")
        compose.onNodeWithText("Next").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("@alice:example.org")
        settle()
        saveScreenshot(compose, "setup-server-own")
        press("Next")
        compose.onNodeWithText("Signing in to example.org").assertIsDisplayed()
        saveScreenshot(compose, "setup-sign-in")
        press("Scan QR code")
        press("Continue with SSO")
        press("Use username and password")
        val signIn = compose.onNode(hasText("Sign in") and hasClickAction())
        signIn.assertIsNotEnabled()
        compose.onNode(hasSetTextAction() and hasText("Username")).performTextInput("alice")
        compose.onNode(hasSetTextAction() and hasText("Password")).performTextInput("secret")
        settle()
        signIn.assertIsEnabled().performClick()
        assertEquals(listOf("qr", "sso", "login"), done)
        busy = true
        settle()
        compose.onNodeWithContentDescription("Connecting").assertIsDisplayed()
        // No way back while it is signing in, only out of it.
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
        saveScreenshot(compose, "setup-busy")
        press("Cancel sign-in")
        busy = false
        error = "Wrong password."
        settle()
        compose.onNodeWithText("Wrong password.").assertIsDisplayed()
        saveScreenshot(compose, "setup-password")
        // Back goes a page at a time and keeps what was typed.
        back()
        back()
        compose.onNode(hasSetTextAction() and hasText("@alice:example.org")).assertIsDisplayed()
        press("matrix.org")
        assertEquals("matrix.org", homeserver)
    }

    @Test
    @Config(qualifiers = "w914dp-h411dp-land-420dpi")
    fun wideWindowsPutTheTitleBesideTheContent() {
        setup(ThemeChoice.Dark)
        press("Get started")
        compose.onNodeWithText("Next").assertIsDisplayed()
        compose.onNodeWithText("Another server").assertIsDisplayed()
        saveScreenshot(compose, "setup-server-wide")
    }

    @Test
    fun notificationsAreExplainedBeforeAndroidAsks() {
        compose.setContent { SendTheme(ThemeChoice.Light) { NotificationSetupPage({ done += "on" }, { done += "later" }) } }
        saveScreenshot(compose, "setup-notifications")
        compose.onNodeWithText("Turn on").performClick()
        compose.onNodeWithText("Not now").performClick()
        assertEquals(listOf("on", "later"), done)
    }

    @Test
    fun serversAreNamedPlainly() {
        assertEquals("example.org", serverLabel("https://example.org/"))
        assertEquals("example.org", serverLabel("@alice:example.org"))
        assertEquals("example.org:8448", serverLabel("example.org:8448"))
        assertEquals("your server", serverLabel(" "))
    }
}
