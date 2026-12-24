package dev.send.matrix

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w320dp-h480dp")
class IncomingCallScreenTest {
    @get:Rule val compose = createComposeRule()

    private val settings get() = SendSettings.get(ApplicationProvider.getApplicationContext())

    @After
    fun moveAgain() = settings.setExpressiveAnimations(true)

    private fun answersOnASmallScreen(expressive: Boolean) {
        settings.setExpressiveAnimations(expressive)
        val answered = mutableListOf<String>()
        // The rings never stop by themselves.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SendTheme {
                IncomingCallScreen(
                    "A caller with a name long enough to take a second and third line", roomName = "Flat 4B", video = true,
                    onAnswer = { answered += "video" }, onDecline = { answered += "no" }, onAnswerWithoutVideo = { answered += "audio" },
                    account = "Alice at work",
                )
            }
        }
        compose.mainClock.advanceTimeBy(900)
        compose.onNodeWithText("Answer without video").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Answer").assertIsDisplayed().assertHasClickAction().performClick()
        compose.onNodeWithContentDescription("Decline").assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(100)
        assertEquals(listOf("audio", "video", "no"), answered)
    }

    @Test
    fun aSmallScreenKeepsEveryAnswerInReach() = answersOnASmallScreen(expressive = true)

    @Test
    fun withExpressiveAnimationsOffItIsTheSameScreenStill() = answersOnASmallScreen(expressive = false)
}
