package dev.send.matrix

import android.app.Application
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Conversations that were closed and go on in another room. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class MovedRoomsTest {
    @get:Rule val compose = createComposeRule()

    private fun room(id: String, to: String? = null, from: String? = null, encrypted: Boolean = true) =
        MatrixRoom(id, id, encrypted = encrypted, direct = false, movedTo = to, movedFrom = from)

    private fun listed(vararg rooms: MatrixRoom) = inboxConversations(withReplaced(rooms.toList()), emptySet()).map { it.id }

    @Test
    fun theListShowsOnlyTheNewestOfAConversationThatMoved() {
        assertEquals(listOf("!c"), listed(room("!a", to = "!b"), room("!b", to = "!c", from = "!a"), room("!c", from = "!b")))
        assertEquals("not joined yet: the old one leads there", listOf("!a", "!x"), listed(room("!a", to = "!b"), room("!x")))
        assertEquals("a search finds the old one", 2, inboxConversations(withReplaced(listOf(room("!a", to = "!b"), room("!b", from = "!a"))), emptySet(), withMoved = true).size)
        // Left again, the old one is back.
        assertEquals(listOf("!a"), withReplaced(listOf(room("!a", to = "!b").copy(replaced = true))).filter { !it.replaced }.map { it.id })
    }

    @Test
    fun whoClosesARoomCannotHideItBehindAnother() {
        assertEquals("the other one knows nothing of it", listOf("!a", "!b"), listed(room("!a", to = "!b"), room("!b")))
        assertEquals("in a circle", listOf("!a", "!b"), listed(room("!a", to = "!b", from = "!b"), room("!b", to = "!a", from = "!a")))
        assertEquals("less private", listOf("!a", "!b"), listed(room("!a", to = "!b"), room("!b", from = "!a", encrypted = false)))
        assertEquals("never was private", listOf("!b"), listed(room("!a", to = "!b", encrypted = false), room("!b", from = "!a", encrypted = false)))
    }

    @Test
    fun theServersOfTheOldRoomAreAsked() {
        assertEquals(listOf("old.org", "big.org", "me.org:8448"), serversOf(listOf("!newRoomsHaveNoServer", "!a:old.org"), listOf("@me:me.org:8448", "@a:big.org", "@b:big.org", "@c:old.org")))
        assertEquals(2, serversOf(emptyList(), listOf("@a:1.org", "@a:2.org", "@a:3.org"), limit = 2).size)
    }

    private fun message(text: String) = MatrixMessage("\$1", "@maya:example.org", text, own = false, timestampMillis = 1_790_000_000_000, reactions = emptyList())

    @Test
    fun anOldConversationLeadsToTheNewOne() {
        val calls = mutableListOf<String>()
        var going by mutableStateOf(false)
        compose.setContent { SendTheme { Chat(listOf(message("See you there")), moved = MovedActions(going) { calls += "go"; going = true }) } }
        saveScreenshot(compose, "moved-old")
        compose.onNodeWithText("This conversation has moved").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithContentDescription("Voice call").assertDoesNotExist()
        compose.onNodeWithText("Go to the new one").performClick()
        compose.onNodeWithContentDescription("Joining", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(listOf("go"), calls)
    }

    @Test
    fun theNewConversationLeadsBack() {
        val calls = mutableListOf<String>()
        var older by mutableStateOf(true)
        compose.setContent { SendTheme { Chat(listOf(message("First!")), onEarlier = { calls += "back" }, hasOlder = older) } }
        compose.onNodeWithText("Earlier messages are in the old conversation").assertDoesNotExist()
        older = false
        saveScreenshot(compose, "moved-new")
        compose.onNodeWithText("Earlier messages are in the old conversation").performClick()
        assertEquals(listOf("back"), calls)
    }

    @Test
    fun aPageWithNothingToShowIsFollowedByOlderOnes() {
        var asked = 0
        var messages by mutableStateOf(emptyList<MatrixMessage>())
        compose.setContent { SendTheme { Chat(messages, hasOlder = true, onOlder = { asked++ }) } }
        compose.mainClock.advanceTimeBy(30_000)
        assertTrue("asked $asked times", asked >= 2)
        compose.onNodeWithContentDescription("Loading messages").assertIsDisplayed()
        messages = listOf(message("Found"))
        compose.onNodeWithText("Found").assertIsDisplayed()
        compose.onNodeWithContentDescription("Loading messages").assertDoesNotExist()
    }

    @Test
    fun theWaitGoesThroughItsShapes() {
        compose.mainClock.autoAdvance = false
        compose.setContent { SendTheme { Surface { Row { LoadingShapes() } } } }
        repeat(7) {
            compose.mainClock.advanceTimeBy(650)
            saveScreenshot(compose, "loading-$it")
        }
    }

    @androidx.compose.runtime.Composable
    private fun Chat(messages: List<MatrixMessage>, moved: MovedActions? = null, onEarlier: (() -> Unit)? = null, hasOlder: Boolean = false, onOlder: () -> Unit = {}) = ConversationScreen(
        title = "Ubuntu Matrix Ops", isDirect = false, draft = "", onDraft = {}, messages = messages, onBack = {}, onSend = {}, onCall = {}, decryptionActionLabel = null, onDecryptionAction = {},
        onOlder = onOlder, onReact = { _, _ -> }, onSendAttachment = {}, onSendVoice = {}, loadMedia = { _, _ -> java.io.File("") }, uploading = false, error = "", hasOlder = hasOlder, moved = moved, onEarlier = onEarlier,
    )
}
