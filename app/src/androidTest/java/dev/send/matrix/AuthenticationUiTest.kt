package dev.send.matrix

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AuthenticationUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun setupAsksWhoIsSigningIn() {
        composeRule.onNodeWithText("Get started").performClick()
        composeRule.onNodeWithText("Next").assertIsNotEnabled()
        composeRule.onNodeWithText("Scan QR code").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithText("Use matrix.org").performScrollTo().assertIsEnabled()
        // A name alone doesn't say where; a bare server name or a Matrix ID does.
        val who = composeRule.onNode(hasSetTextAction())
        who.performScrollTo().performTextReplacement("alice")
        composeRule.onNodeWithText("Next").assertIsNotEnabled()
        who.performTextReplacement("example.org")
        composeRule.onNodeWithText("Next").assertIsEnabled()
        who.performTextReplacement("@alice:example.org")
        composeRule.onNodeWithText("Next").assertIsEnabled()
    }

    @Test
    fun rejectsPlainHttpHomeserverBeforeAskingIt() {
        composeRule.onNodeWithText("Get started").performClick()
        composeRule.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("http://matrix.example.org")
        composeRule.onNodeWithText("Next").performClick()
        composeRule.waitUntil(10_000) { composeRule.onAllNodesWithText("Enter a valid HTTPS homeserver URL.").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("Enter a valid HTTPS homeserver URL.").performScrollTo().assertIsDisplayed()
    }
}
