package dev.send.matrix

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class PinnedHomeTest {
    @get:Rule val compose = createComposeRule()

    private fun room(name: String, pinned: Boolean = false) =
        MatrixRoom("!${name.lowercase()}:example.org", name, encrypted = true, direct = true, lastMessage = "See you on Thursday", pinned = pinned)

    private val pins = mutableListOf<Boolean>()

    private fun show(rooms: List<MatrixRoom>) = compose.setContent {
        SendTheme(ThemeChoice.Light) {
            HomeScreen(
                rooms = rooms, onOpen = {}, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> },
                onAccount = {}, onVerifyDevice = null,
                listActions = ConversationListActions(
                    setArchived = { _, _ -> }, setPinned = { _, on -> pins += on }, setUnread = { _, _ -> }, setMuted = { _, _ -> }, delete = {}, block = {},
                ),
            )
        }
    }

    @Test
    fun aPinnedConversationIsPicturedOnceAndItsFreePlaceSaysHowToPin() {
        show(listOf(room("Ines", pinned = true), room("Lumi")))
        // Once: a second node with the name would fail here.
        compose.onNodeWithText("Ines").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pin a conversation").performClick()
        compose.onNodeWithText("Touch and hold a conversation, then tap Pin to keep it here").assertIsDisplayed()
    }

    @Test
    fun pinningASeventhIsRefusedAndUnpinningIsNot() {
        show((1..6).map { room("Pin$it", pinned = true) } + room("Lumi"))
        compose.onNodeWithContentDescription("Pin a conversation").assertDoesNotExist()
        compose.onNodeWithText("Lumi").performTouchInput { longClick() }
        compose.onNodeWithContentDescription("Pin").performClick()
        compose.onNodeWithText("You can pin up to 6 conversations").assertIsDisplayed()
        assertEquals(emptyList<Boolean>(), pins)
        compose.onNodeWithContentDescription("Close").performClick()

        compose.onNodeWithText("Pin1").performTouchInput { longClick() }
        compose.onNodeWithContentDescription("Unpin").performClick()
        compose.runOnIdle { assertEquals(listOf(false), pins) }
    }
}
