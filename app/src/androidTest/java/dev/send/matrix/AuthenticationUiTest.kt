package dev.send.matrix

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AuthenticationUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun setupAsksForAServerThenHowToSignIn() {
        composeRule.onNodeWithText("Get started").performClick()
        composeRule.onNodeWithText("Next").assertIsEnabled()
        composeRule.onNodeWithText("Another server").performScrollTo().performClick()
        composeRule.onNodeWithText("Next").assertIsNotEnabled()
        // A bare server name is enough.
        composeRule.onNode(hasSetTextAction()).performScrollTo().performTextInput("example.org")
        composeRule.onNodeWithText("Next").assertIsEnabled().performClick()
        composeRule.onNodeWithText("Signing in to example.org").assertIsDisplayed()
        composeRule.onNodeWithText("Scan QR code").assertIsEnabled()
        composeRule.onNodeWithText("Continue with SSO").assertIsEnabled()
        composeRule.onNodeWithText("Use username and password").performScrollTo().performClick()
        composeRule.onNode(signInButton).assertIsNotEnabled()
    }

    @Test
    fun aMatrixIdNamesTheServer() {
        composeRule.enterPasswordSignIn("@alice:example.org", "@alice:example.org", "not-a-real-password")
        composeRule.onNodeWithText("Signing in to example.org").performScrollTo().assertIsDisplayed()
        composeRule.onNode(signInButton).assertIsEnabled()
    }

    @Test
    fun rejectsPlainHttpHomeserverBeforeLogin() {
        composeRule.enterPasswordSignIn("http://matrix.example.org", "@alice:example.org", "not-a-real-password")
        composeRule.onNode(signInButton).performClick()
        composeRule.onNodeWithText("Enter a valid HTTPS homeserver URL.").performScrollTo().assertIsDisplayed()
    }
}
