package dev.send.matrix

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class ShareSearchUiTest {
    @get:Rule val compose = createComposeRule()

    private val rooms = listOf(
        MatrixRoom("!a:x", "Maya", encrypted = true, direct = true, dmUserId = "@maya:x"),
        MatrixRoom("!b:x", "Samtal speed test", encrypted = true, direct = false),
    )
    private val calls = mutableListOf<String>()

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test
    fun aShareFindsConversationsAndPeople() {
        val people = PeopleSource(flowOf(listOf(KnownPerson("@sam:x", "Sam"))), search = { listOf(KnownPerson("@samuel:y", "Samuel")) })
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                ShareFlow(
                    SharePayload("1", "A link worth reading", emptyList(), 0, null), rooms, emptySet(),
                    onSend = { calls += "room ${it.id}" }, onDiscard = { calls += "discard" }, people = people, onSendToPerson = { calls += "person ${it.userId}" },
                )
            }
        }
        compose.waitForIdle()
        assertEquals("nobody before something is typed", 0, count("Sam"))
        compose.onNode(hasSetTextAction()).performTextInput("sam")
        compose.waitUntil(5_000) { count("Samuel") > 0 }
        saveScreenshot(compose, "share-search")
        assertEquals(0, count("Maya"))
        compose.onNodeWithText("Samtal speed test").assertIsDisplayed()
        compose.onNodeWithText("People you know").assertIsDisplayed()

        // Someone new is confirmed with their Matrix ID, and nothing goes out before that.
        compose.onNodeWithText("@samuel:y").performClick()
        compose.onNodeWithText("Send to Samuel?").assertIsDisplayed()
        compose.onNodeWithText("This starts a new encrypted chat with @samuel:y.").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(emptyList<String>(), calls)
        compose.onNodeWithText("@sam:x").performClick()
        compose.onNodeWithText("Send").performClick()
        assertEquals(listOf("person @sam:x"), calls)
    }

    private fun photos(count: Int) = SharePayload(
        "1", null,
        (0 until count).map { SharedFile(File("/share/photo-$it.jpg"), "photo-$it.jpg", "image/jpeg") },
        0, null,
    )

    @Test
    fun aHundredPhotosComposeOnlyTheRowsOnShow() {
        compose.setContent { SendTheme(ThemeChoice.Light) { ShareConfirmDialog(photos(100), "Maya", onSend = {}, onCancel = {}) } }
        compose.waitForIdle()
        compose.onNodeWithText("100 photos").assertIsDisplayed()
        compose.onNodeWithText("photo-0.jpg").assertIsDisplayed()
        // The 360 dp window shows about six 56 dp rows: only those compose (and decode a thumbnail),
        // not all hundred. One TalkBack stop per file, naming it once, thumbnail undescribed.
        val composed = compose.onAllNodes(hasText("photo-", substring = true)).fetchSemanticsNodes().size
        assertTrue("composed $composed of 100 rows", composed in 1..12)
        compose.onAllNodesWithText("photo-0.jpg").assertCountEquals(1)
        compose.onAllNodesWithContentDescription("Preview of photo-0.jpg").assertCountEquals(0)
        assertEquals(0, count("photo-99.jpg"))
        // The rest are still there to scroll to: summary, then the hundred files.
        compose.onNodeWithTag("share-confirm-files").performScrollToIndex(100)
        compose.onNodeWithText("photo-99.jpg").assertIsDisplayed()
    }

    @Test
    fun aSmallShareDoesNotStretchTheConfirmation() {
        compose.setContent { SendTheme(ThemeChoice.Light) { ShareConfirmDialog(photos(1), "Maya", onSend = {}, onCancel = {}) } }
        compose.waitForIdle()
        compose.onNodeWithText("photo-0.jpg").assertIsDisplayed()
        val height = with(compose.density) { compose.onNodeWithTag("share-confirm-files").fetchSemanticsNode().boundsInRoot.height.toDp() }
        assertTrue("one photo took $height of the 360.dp window", height < 200.dp)
    }

    @Test
    fun forwardingSearchesConversationsOnly() {
        compose.setContent { SendTheme(ThemeChoice.Light) { ForwardScreen(rooms, emptySet(), "Hi", onPick = { calls += it.id }, onBack = {}) } }
        compose.onNode(hasSetTextAction()).performTextInput("zzz")
        compose.onNodeWithText("No conversations match “zzz”.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("speed")
        assertEquals(0, count("Maya"))
        compose.onNodeWithText("Samtal speed test").performClick()
        assertEquals(listOf("!b:x"), calls)
    }
}
