package dev.send.matrix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertArrayEquals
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
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class OnboardingTest {
    @get:Rule val compose = createComposeRule()

    private var homeserver by mutableStateOf("")
    private var user by mutableStateOf("")
    private var password by mutableStateOf("")
    private var busy by mutableStateOf(false)
    private var error by mutableStateOf("")
    private var recoveryKey by mutableStateOf("")
    private val asked = mutableListOf<String>()
    private var answer: suspend () -> SignInWays = { SignInWays(browser = true, password = true, qr = true) }
    private val done = mutableListOf<String>()
    private val beeperAsked = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    private val beeperAnswers = java.util.concurrent.ConcurrentLinkedDeque<Pair<Int, String>>()

    private fun setup(theme: ThemeChoice = ThemeChoice.Light) {
        // The typing dots, and the line while waiting, never stop by themselves.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SendTheme(theme) {
                SignInScreen(
                    homeserver, { homeserver = it }, user, { user = it }, password, { password = it }, busy, error, { done += "cancel" },
                    ssoPending = false, onCancelSso = {}, onQrLogin = { done += "qr" }, onSsoLogin = { done += "sso" }, onLogin = { done += "login" },
                    recoveryKey = recoveryKey, onRecoveryKey = { recoveryKey = it }, findWays = { asked += it; answer() },
                    beeper = BeeperSignIn { path, body -> beeperAsked += path to body.optString("response"); beeperAnswers.removeFirst() }, onBeeperLogin = { done += "beeper:$it" },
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

    private fun type(label: String, text: String) {
        compose.onNode(hasSetTextAction() and hasText(label)).performTextReplacement(text)
        settle()
    }

    private val next get() = compose.onNodeWithText("Next")

    @Test
    fun theWelcomePlaysOnceAndRests() {
        setup()
        repeat(4) { settle() }
        saveScreenshot(compose, "setup-welcome")
        val rested = compose.onRoot().captureToImage().toPixelMap().buffer
        settle()
        assertArrayEquals(rested, compose.onRoot().captureToImage().toPixelMap().buffer)
        press("Get started")
        back()
        assertArrayEquals("not again", rested, compose.onRoot().captureToImage().toPixelMap().buffer)
    }

    @Test
    fun oneQuestionToAPage() {
        setup()
        press("Get started")
        saveScreenshot(compose, "setup-who")
        next.assertIsNotEnabled()
        // A name alone says too little.
        type("Matrix ID or server", "alice")
        compose.onNodeWithText("Add your server, as in @alice:example.org").assertIsDisplayed()
        next.assertIsNotEnabled()
        type("Matrix ID or server", "@alice:example.org")
        press("Next")
        assertEquals(listOf("@alice:example.org"), asked)
        compose.onNodeWithText("Signing in to example.org").assertIsDisplayed()
        saveScreenshot(compose, "setup-sign-in")
        press("Scan QR code")
        press("Continue with SSO")
        press("Use username and password")
        val signIn = compose.onNode(hasText("Sign in") and hasClickAction())
        signIn.assertIsNotEnabled()
        assertEquals("@alice:example.org", user)
        type("Password", "secret")
        type("Recovery key (optional)", "Es" + "T".repeat(46))
        compose.onNodeWithText("A character is wrong", substring = true).assertExists()
        type("Recovery key (optional)", "a phrase of mine")
        assertEquals("a phrase of mine", recoveryKey)
        signIn.assertIsEnabled().performClick()
        assertEquals(listOf("qr", "sso", "login"), done)
        saveScreenshot(compose, "setup-password")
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
        // Back goes a page at a time and keeps what was typed.
        back()
        back()
        compose.onNode(hasSetTextAction() and hasText("@alice:example.org")).assertIsDisplayed()
        // Whoever that was isn't on another server.
        press("Use matrix.org")
        assertEquals("matrix.org", homeserver)
        assertEquals("", user)
    }

    @Test
    fun onlyWhatTheServerHasIsOffered() {
        answer = { SignInWays(browser = true, password = false, qr = true) }
        setup()
        press("Get started")
        type("Matrix ID or server", "example.org")
        press("Next")
        compose.onNodeWithText("Continue with SSO").assertIsDisplayed()
        compose.onNodeWithText("Scan QR code").assertIsDisplayed()
        compose.onNodeWithText("Use username and password").assertDoesNotExist()
        saveScreenshot(compose, "setup-sso-qr")
        back()
        // Nothing to choose: straight to the password, and from there straight back.
        answer = { SignInWays(browser = false, password = true, qr = false) }
        type("Matrix ID or server", "alice:matrix.example.org")
        press("Next")
        compose.onNodeWithText("Enter your password").assertIsDisplayed()
        compose.onNodeWithText("Continue with SSO").assertDoesNotExist()
        assertEquals("@alice:matrix.example.org", user)
        back()
        next.assertIsEnabled()
    }

    /** The service is asked on another thread. */
    private fun waitForText(text: String) {
        compose.waitUntil(10_000) { compose.mainClock.advanceTimeByFrame(); compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        settle()
    }

    private fun codeGoesOut() {
        beeperAnswers += 200 to "{\"request\":\"r1\"}"
        beeperAnswers += 200 to "{}"
    }

    @Test
    fun beeperSignsInWithACodeFromTheEmail() {
        setup()
        press("Get started")
        compose.onNodeWithText("Sign in with Beeper").performScrollTo()
        press("Sign in with Beeper")
        compose.onNodeWithText("Unofficial: Samtal isn’t made by Beeper.", substring = true).assertExists()
        compose.onNodeWithText("Send code").assertIsNotEnabled()
        type("Email address", "maya@example.org")
        saveScreenshot(compose, "setup-beeper-email")
        codeGoesOut()
        press("Send code")
        waitForText("Beeper sent a code to maya@example.org.")
        saveScreenshot(compose, "setup-beeper-code")
        beeperAnswers += 403 to "{\"retries\":1}"
        type("Sign-in code", "111111")
        press("Sign in")
        waitForText("That code isn’t right. 1 try left.")
        // The last try used up: only a new code helps.
        beeperAnswers += 403 to "{\"retries\":0}"
        press("Sign in")
        waitForText("That code can’t be used any more. Send a new one.")
        compose.onNode(hasText("Sign in") and hasClickAction()).assertDoesNotExist()
        codeGoesOut()
        press("Send a new code")
        waitForText("Sign in")
        beeperAnswers += 200 to "{\"token\":\"t1\"}"
        type("Sign-in code", "222222")
        press("Sign in")
        compose.waitUntil(10_000) { compose.mainClock.advanceTimeByFrame(); done.isNotEmpty() }
        assertEquals(listOf("beeper:t1"), done)
        assertEquals(listOf("111111", "111111", "222222"), beeperAsked.filter { it.first.endsWith("/response") }.map { it.second })
        settle()
        back()
        back()
        compose.onNodeWithText("Matrix ID or server").assertExists()
    }

    @Test
    fun beepersOwnServerOffersTheCode() {
        answer = { SignInWays(browser = false, password = true, qr = false, beeper = true) }
        setup()
        press("Get started")
        type("Matrix ID or server", "@maya:beeper.com")
        press("Next")
        compose.onNodeWithText("Use username and password").assertIsDisplayed()
        compose.onNodeWithText("Continue with SSO").assertDoesNotExist()
        press("Sign in with Beeper")
        back()
        compose.onNodeWithText("Signing in to beeper.com").assertIsDisplayed()
    }

    @Test
    fun aServerThatDoesNotAnswerKeepsThePage() {
        val never = CompletableDeferred<SignInWays>()
        answer = { never.await() }
        setup()
        press("Get started")
        type("Matrix ID or server", "example.org")
        press("Next")
        compose.onNodeWithContentDescription("Connecting").assertIsDisplayed()
        press("Cancel")
        compose.onNodeWithContentDescription("Connecting").assertDoesNotExist()
        answer = { error("example.org doesn't answer like a Matrix server. Check the address.") }
        press("Next")
        compose.onNodeWithText("example.org doesn't answer like a Matrix server. Check the address.").assertIsDisplayed()
        next.assertIsEnabled()
        // The code still works: it brings its own server.
        press("Scan QR code")
        assertEquals(listOf("qr"), done)
    }

    @Test
    @Config(qualifiers = "w914dp-h411dp-land-420dpi")
    fun wideWindowsPutTheTitleBesideTheContent() {
        setup(ThemeChoice.Dark)
        repeat(4) { settle() }
        saveScreenshot(compose, "setup-welcome-wide")
        press("Get started")
        next.assertIsDisplayed()
        compose.onNodeWithText("Matrix ID or server").assertIsDisplayed()
        saveScreenshot(compose, "setup-who-wide")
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
