package dev.send.matrix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Searching the messages of every conversation from the list, with a fake index. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class MessageSearchTest {
    @get:Rule val compose = createComposeRule()

    private val now = System.currentTimeMillis()
    private val rooms = listOf(
        MatrixRoom("!maya", "Maya Chen", encrypted = true, direct = true, dmUserId = "@maya:example.org"),
        MatrixRoom("!hikes", "Weekend hikes", encrypted = true, direct = false),
        MatrixRoom("!old", "Old flat", encrypted = true, direct = false, archived = true),
        MatrixRoom("!gone", "Binned", encrypted = true, direct = false),
        MatrixRoom("!open", "Public room", encrypted = false, direct = false),
        MatrixRoom("!spam", "Spam", encrypted = true, direct = true, dmUserId = "@spam:example.org"),
    )

    private fun hit(room: String, text: String, sender: String = "Maya") = MessageHit(room, "\$$room$text", sender, text, now - 60_000)

    private class FakeSearch(val index: List<MessageHit>, val pageSize: Int = 10) : MessageSearch {
        override val state = MutableStateFlow(MessageSearchState())
        val queries = mutableListOf<String>()
        var pages = 0
        var closed = false
        private var matches = emptyList<MessageHit>()
        override suspend fun query(text: String) {
            queries += text
            matches = if (text.isBlank()) emptyList() else index.filter { it.text.contains(text, ignoreCase = true) }
            state.value = MessageSearchState(matches.take(pageSize), complete = matches.size <= pageSize)
        }
        override suspend fun more() {
            pages++
            val shown = state.value.hits.size + pageSize
            state.value = MessageSearchState(matches.take(shown), complete = shown >= matches.size)
        }
        override fun close() { closed = true }
    }

    private fun home(search: FakeSearch, onOpenSearch: () -> Unit = {}, onOpenMessage: (MatrixRoom, MessageHit) -> Unit = { _, _ -> }) = compose.setContent {
        SendTheme(ThemeChoice.Light) {
            HomeScreen(
                rooms = rooms, onOpen = {}, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> },
                onAccount = {}, onVerifyDevice = null, trashedRoomIds = setOf("!gone"), blockedUserIds = setOf("@spam:example.org"),
                openMessageSearch = { onOpenSearch(); search }, onOpenMessage = onOpenMessage,
            )
        }
    }

    @Test
    fun messagesAreFoundAcrossConversationsAndOpenAtTheMessage() {
        val search = FakeSearch(
            listOf(
                hit("!maya", "Let's meet by the river"), hit("!hikes", "The river trail is open", "You"), hit("!old", "River Street 4"),
                hit("!gone", "river in the trash"), hit("!open", "river in the open"), hit("!spam", "river of spam"),
            ),
        )
        val opened = mutableListOf<Pair<String, String>>()
        home(search) { room, hit -> opened += room.id to hit.eventId }
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("river")
        compose.waitUntil { compose.onAllNodesWithText("Messages").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Let's meet by the river").assertIsDisplayed()
        compose.onNodeWithText("You: The river trail is open").assertIsDisplayed()
        // Archived conversations count; the Trash and blocked people don't.
        compose.onNodeWithText("Maya: River Street 4").assertIsDisplayed()
        compose.onNodeWithText("river in the open", substring = true).assertExists()
        for (hidden in listOf("river in the trash", "river of spam")) compose.onAllNodesWithText(hidden, substring = true).assertCountEquals(0)
        saveScreenshot(compose, "message-search")
        compose.onNodeWithText("You: The river trail is open").performClick()
        assertEquals(listOf("!hikes" to "\$!hikesThe river trail is open"), opened)
        compose.onNodeWithContentDescription("Close search").performClick()
        compose.waitForIdle()
        assertTrue("the index closes with the search", search.closed)
    }

    @Test
    fun theIndexOnlyOpensOnceMessagesAreSearchedFor() {
        // Opening it starts a backfill per account, so a search by name alone must not open it.
        val search = FakeSearch(listOf(hit("!maya", "Let's meet by the river")))
        var opens = 0
        home(search, onOpenSearch = { opens++ })
        compose.onNodeWithContentDescription("Search").performClick()
        compose.waitForIdle()
        assertEquals("opening the search page opens nothing", 0, opens)
        compose.onNode(hasSetTextAction()).performTextInput("M")
        compose.waitForIdle()
        assertEquals("one letter is a search by name", 0, opens)
        compose.onNode(hasSetTextAction()).performTextReplacement("Ma")
        compose.waitUntil { opens == 1 }
        // Latched for the rest of this search: deleting back and typing again doesn't reopen it.
        compose.onNode(hasSetTextAction()).performTextReplacement("M")
        compose.waitForIdle()
        assertEquals(1, opens)
        assertTrue("still open below the length messages are searched at", !search.closed)
        compose.onNode(hasSetTextAction()).performTextReplacement("river")
        compose.waitUntil { compose.onAllNodesWithText("Let's meet by the river").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, opens)
        // Closing resets the latch, so the next search by name opens nothing either.
        compose.onNodeWithContentDescription("Close search").performClick()
        compose.waitForIdle()
        assertTrue("the index closes with the search", search.closed)
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("M")
        compose.waitForIdle()
        assertEquals(1, opens)
        compose.onNode(hasSetTextAction()).performTextReplacement("ri")
        compose.waitUntil { opens == 2 }
    }

    @Test
    fun moreMatchesLoadWhileScrolling() {
        val search = FakeSearch(List(45) { hit("!maya", "note $it") }, pageSize = 20)
        home(search)
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("n")
        compose.waitForIdle()
        assertTrue("one letter isn't searched for", search.queries.all { it.isEmpty() })
        compose.onNode(hasSetTextAction()).performTextReplacement("note")
        compose.waitUntil { compose.onAllNodesWithText("note 0").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, search.pages)
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("note 44"))
        assertEquals(2, search.pages)
        compose.onNode(hasSetTextAction()).performTextReplacement("nothing like it")
        compose.waitUntil { compose.onAllNodesWithText("No results for “nothing like it”.").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aSearchedMessageScrollsIntoView() {
        val chat = List(60) { MatrixMessage("\$m$it", "@maya:example.org", "Message $it", false, now - (60 - it) * 60_000L, emptyList()) }
        var target by mutableStateOf<String?>("\$m3")
        var loaded by mutableStateOf(chat.drop(30))
        val asked = mutableListOf<String>()
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                ConversationScreen(
                    title = "Maya", isDirect = true, draft = "", onDraft = {}, messages = loaded, onBack = {}, onSend = {}, onOlder = {},
                    onReact = { _, _ -> }, onCall = {}, onSendAttachment = {}, onSendVoice = {}, loadMedia = { _, _ -> error("") },
                    uploading = false, error = "", decryptionActionLabel = null, onDecryptionAction = {},
                    onLoadUntil = { asked += it }, jumpToEventId = target, onJumped = { target = null },
                )
            }
        }
        compose.waitForIdle()
        assertEquals(listOf("\$m3"), asked)
        loaded = chat
        compose.waitForIdle()
        compose.onNodeWithText("Message 3").assertIsDisplayed()
        assertEquals(null, target)
    }

    @Test
    fun snippetsShowTheMatchInBold() {
        val long = "We walked for hours past the old mill and the lock gates\nbefore the river came into view again"
        val snippet = matchSnippet(long, "river")
        assertTrue(snippet.text, snippet.text.startsWith("…") && "\n" !in snippet.text)
        val bold = snippet.spanStyles.single()
        assertEquals("river", snippet.text.substring(bold.start, bold.end))
        assertEquals(FontWeight.Bold, bold.item.fontWeight)
        // Every word counts, unless the words stand together as typed.
        assertEquals(2, matchSnippet("Dinner on Thursday? A table by the river", "river dinner").spanStyles.size)
        assertEquals(1, matchSnippet("Dinner on Thursday", "dinner on").spanStyles.size)
        // Found by another form of the word: the message from its start.
        assertEquals("We went walking", matchSnippet("We went walking", "walked").text)
        assertTrue(matchSnippet("We went walking", "walked").spanStyles.isEmpty())
    }

    @Test
    fun theIndexPasswordIsDerivedFromTheStoreKey() {
        val password = MatrixRepository.searchIndexPassword(ByteArray(32) { 1 })
        assertEquals(64, password.length)
        assertEquals(password, MatrixRepository.searchIndexPassword(ByteArray(32) { 1 }))
        assertNotEquals(password, MatrixRepository.searchIndexPassword(ByteArray(32) { 2 }))
    }
}
