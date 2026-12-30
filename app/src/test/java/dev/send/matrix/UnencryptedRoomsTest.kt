package dev.send.matrix

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Rooms without end-to-end encryption are shown and marked, and what first use on a real account turned up. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class UnencryptedRoomsTest {
    @get:Rule val compose = createComposeRule()

    private fun room(name: String, encrypted: Boolean) = MatrixRoom("!${name.lowercase()}:x", name, encrypted = encrypted, direct = false)

    private fun chat(encrypted: Boolean) = compose.setContent {
        SendTheme {
            ConversationScreen(
                title = "Lobby", isDirect = false, draft = "", onDraft = {}, messages = emptyList(), onBack = {}, onSend = {}, onOlder = {},
                onReact = { _, _ -> }, onCall = {}, onSendAttachment = {}, onSendVoice = {}, loadMedia = { _, _ -> error("unused") },
                uploading = false, error = "", decryptionActionLabel = null, onDecryptionAction = {}, encrypted = encrypted,
            )
        }
    }

    @Test
    fun theListShowsAndMarksThem() {
        compose.setContent {
            SendTheme {
                HomeScreen(
                    rooms = listOf(room("Lobby", false), room("Family", true)), onOpen = {}, error = "", notice = "", creatingDirectRoom = false,
                    onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> }, onAccount = {}, onVerifyDevice = null,
                )
            }
        }
        compose.onNodeWithText("Lobby", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Not encrypted", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithContentDescription("Not encrypted", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun theyCountInEveryList() {
        val open = room("Lobby", false)
        assertEquals(listOf(open), inboxConversations(listOf(open), emptySet()))
        assertEquals(listOf(open.copy(archived = true)), archivedConversations(listOf(open.copy(archived = true)), emptySet()))
        assertEquals(listOf(open), shareTargets(listOf(open), emptySet()))
    }

    @Test
    fun theMessageBoxSaysSoAndNoCallIsOffered() {
        chat(encrypted = false)
        compose.onNodeWithText("Not encrypted: servers can read what you write here").assertExists()
        for (call in listOf("Voice call", "Video call")) compose.onAllNodesWithContentDescription(call).assertCountEquals(0)
    }

    @Test
    fun anEncryptedConversationIsAsBefore() {
        chat(encrypted = true)
        compose.onAllNodesWithText("Not encrypted", substring = true).assertCountEquals(0)
        for (call in listOf("Voice call", "Video call")) compose.onAllNodesWithContentDescription(call).assertCountEquals(1)
    }

    @Test
    fun aServerThatDoesNotSayWhenDevicesWereActiveIsNotTakenForNever() {
        compose.setContent {
            SendTheme {
                DevicesScreen(
                    load = { listOf(SessionDevice("THIS", "Samtal on Pixel", null, null, true), SessionDevice("OTHER", "Element X", null, null, false), SessionDevice("BARE", null, null, null, false)) },
                    signOut = { _, _, _ -> DeviceSignOut.Done }, onBack = {}, accountPage = { "https://account.example.org" },
                )
            }
        }
        compose.onNodeWithText("Element X").assertExists()
        compose.onAllNodesWithText("Never active", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Your server doesn't tell apps when these were last active.", substring = true).assertExists()
        compose.onNodeWithText("Open account page").assertExists()
    }

    @Test
    fun swipeChoicesAreAsTallAsOtherRowsAndSnoozeIsOne() {
        var chosen = SwipeActions()
        compose.setContent { SendTheme { SwipeActionsPage(chosen, { chosen = it }, onBack = {}) } }
        compose.onAllNodesWithText("Customize").onFirst().performClick()
        compose.onAllNodes(isSelectable()).onFirst().assertHeightIsAtLeast(56.dp)
        compose.onAllNodes(hasText("Snooze") and isSelectable()).onFirst().performClick()
        compose.runOnIdle { assertEquals(SwipeAction.Snooze, chosen.start) }
    }

    /** Left to choose, Android moves the window up as well, and the room for the keyboard is there twice. */
    @Test
    fun onlyTheScreensMakeRoomForTheKeyboard() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        for (activity in listOf(".MainActivity", ".BubbleActivity", ".ShareActivity", ".SnoozeActivity")) {
            val tag = Regex("""<activity\s+android:name="${Regex.escape(activity)}"[^>]*>""").find(manifest)?.value.orEmpty()
            assertTrue(activity, "android:windowSoftInputMode=\"adjustResize\"" in tag)
        }
    }
}
