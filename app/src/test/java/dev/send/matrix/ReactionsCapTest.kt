package dev.send.matrix

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A message everyone reacted to: the pill stops growing, the sheet scrolls, nobody is hidden. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class ReactionsCapTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun thePillCountsWhatItDoesNotDraw() {
        assertEquals(0, reactionPillOverflow(emptyList()))
        assertEquals(0, reactionPillOverflow(List(REACTION_PILL_SHOWN) { "e$it" }))
        assertEquals(494, reactionPillOverflow(List(500) { "e$it" }))
        val reactions = listOf("👍", "❤️", "😂", "🎉", "🔥", "👏", "🙏", "💯")
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                ReactionPill("k", reactions, count = { 1 }, onClick = {})
            }
        }
        compose.onNodeWithText("+2", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("🙏", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun theSheetComposesTheRowsOnScreen() {
        val senders = (0 until 500).map { "@user$it:example.org" }
        val message = MatrixMessage(
            id = "\$1", sender = "@maya:example.org", text = "hi", own = false,
            timestampMillis = 0, reactions = listOf("👍"), reactionSenders = mapOf("👍" to senders),
        )
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                ReactionList(message, ownUserId = null, nameOf = { it.removePrefix("@").substringBefore(":") }, onRemove = {})
            }
        }
        compose.onNodeWithText("user0").assertIsDisplayed()
        // Still in the list to scroll to, just not composed five hundred rows deep at once.
        compose.onNodeWithText("user499").assertDoesNotExist()
    }
}
