package dev.send.matrix

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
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
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class PinnedMessagesTest {
    @get:Rule val compose = createComposeRule()

    private val now = System.currentTimeMillis()
    private fun message(id: String, text: String, own: Boolean = false, deleted: Boolean = false) = MatrixMessage(
        id = "\$$id", sender = if (own) "@me:example.org" else "@maya:example.org", text = text, own = own,
        timestampMillis = now - (9 - id.toInt()) * 60_000L, reactions = emptyList(), senderName = "Maya".takeIf { !own }, deleted = deleted,
    )

    private val address = message("1", "We meet at Lindenstraße 12, second courtyard, and ring at Chen")
    private val plan = message("2", "Friday: drive up. Saturday: the lake. Sunday: home by six.", own = true)
    private val chat = listOf(address, plan, message("3", "Who's bringing the tent?"))
    private val calls = mutableListOf<String>()
    private var pinned by mutableStateOf(PinnedMessages(setOf("\$1", "\$2"), listOf(plan, address), canPin = true))

    private fun showChat(theme: ThemeChoice = ThemeChoice.Light) = compose.setContent {
        SendTheme(theme) {
            ConversationScreen(
                title = "Camping", isDirect = false, draft = "", onDraft = {}, messages = chat, onBack = {}, onSend = {}, onOlder = {},
                onReact = { _, _ -> }, onCall = {}, onSendAttachment = {}, onSendVoice = {}, loadMedia = { _, _ -> error("unused") },
                uploading = false, error = "", decryptionActionLabel = null, onDecryptionAction = {},
                details = ConversationDetailsActions(
                    load = {
                        RoomDetails(
                            roomId = "!a:example.org", name = "Camping", topic = null, avatarUrl = null, direct = false, encrypted = true,
                            people = listOf(RoomPerson("@me:example.org", "Me", null, isMe = true)), notifications = NotificationLevel.All,
                            canInvite = true, canRename = true, canSetTopic = true, canSetAvatar = true, dmUserId = null, dmIdentity = null,
                        )
                    },
                    setNotifications = {}, invite = {}, rename = {}, setTopic = {}, setAvatar = {}, archive = {}, delete = {}, block = {}, message = {},
                ),
                loadStarred = { emptyList() },
                pins = PinActions(pinned) { id, pin -> calls += "$id:$pin" },
            )
        }
    }

    @Test
    fun theLastPinComesFirstAndDeletedOnesAreLeftOut() {
        val gone = message("3", "", deleted = true)
        // The order of the list says when each was pinned; one of them isn't on this device.
        assertEquals(listOf(address, plan), newestPinFirst(listOf("\$2", "\$3", "\$9", "\$1"), listOf(address, plan, gone)))
        assertEquals(emptyList<MatrixMessage>(), newestPinFirst(emptyList(), listOf(address)))
    }

    @Test
    fun theBarGoesFromPinToPin() {
        showChat()
        saveScreenshot(compose, "pins-bar")
        compose.onNodeWithText("Pinned message 1 of 2").performClick()
        compose.onNodeWithText("Pinned message 2 of 2").assertIsDisplayed().performClick()
        compose.onNodeWithText("Pinned message 1 of 2").assertIsDisplayed()
        pinned = PinnedMessages(setOf("\$1"), listOf(address), canPin = true)
        compose.onNodeWithText("Pinned message").assertIsDisplayed()
        pinned = PinnedMessages()
        compose.onNodeWithText("Pinned message").assertDoesNotExist()
    }

    @Test
    fun aLongPressPinsAndUnpins() {
        showChat()
        compose.onNodeWithText("Who's bringing the tent?").performTouchInput { longClick() }
        compose.onNodeWithText("Pin").performClick()
        compose.onAllNodesWithText(plan.text)[1].performTouchInput { longClick() }
        compose.onNodeWithText("Unpin").performClick()
        assertEquals(listOf("\$3:true", "\$2:false"), calls)
    }

    @Test
    fun withoutPermissionPinningIsNotOffered() {
        pinned = pinned.copy(canPin = false)
        showChat(ThemeChoice.Dark)
        compose.onNodeWithText("Who's bringing the tent?").performTouchInput { longClick() }
        compose.onNodeWithText("Copy").assertIsDisplayed()
        compose.onNodeWithText("Pin").assertDoesNotExist()
        compose.onNodeWithText("Copy").performClick()
        saveScreenshot(compose, "pins-bar-dark")
        openList()
        compose.onNodeWithContentDescription("Unpin").assertDoesNotExist()
    }

    @Test
    fun detailsListEveryPin() {
        showChat()
        openList()
        saveScreenshot(compose, "pins-list")
        compose.onAllNodesWithContentDescription("Unpin").onFirst().performClick()
        assertEquals(listOf("\$2:false"), calls)
        pinned = pinned.copy(messages = emptyList())
        compose.onNodeWithText("Nothing is pinned.", substring = true).assertIsDisplayed()
    }

    private fun openList() {
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Details").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Photos, files and links").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(DETAILS_LIST_TAG).performScrollToNode(hasText("Pinned messages"))
        compose.onNodeWithText("Pinned messages").performClick()
        compose.waitForIdle()
    }
}
