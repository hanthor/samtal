package dev.send.matrix

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A room that the homeserver upgraded: Send leads to the new one, and only when asked to. */
@RunWith(AndroidJUnit4::class)
class ZZMovedRoomIntegrationTest {
    @get:Rule val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun followsAConversationToItsNewRoom() {
        composeRule.signInAsAliceIfNeeded()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = MatrixRepository.get(context)
        fun state() = repository.joinedRooms.value.joinToString { "${it.id} to ${it.movedTo} from ${it.movedFrom}, replaced ${it.replaced}" }
        fun waitFor(what: String, condition: () -> Boolean) = composeRule.waitUntilShown(what, ::state, 60_000, condition)
        val name = "Moving ${System.currentTimeMillis()}"
        RestDevice(BOB).use { bob ->
            val old = bob.createOpenRoom(name, invited = ALICE)
            waitFor("the invitation") { repository.messageRequests.value.any { it.roomId == old } }
            runBlocking(Dispatchers.IO) { repository.acceptRequest(old) }
            waitFor("the old room") { repository.joinedRooms.value.any { it.id == old } }
            runBlocking(Dispatchers.IO) { repository.setPinned(listOf(old), true) }
            repository.setDraft(old, "Half a sentence")

            val new = bob.upgrade(old)
            waitFor("where it went") { repository.joinedRooms.value.any { it.id == old && it.movedTo == new } }
            assertTrue("joined without being asked", repository.joinedRooms.value.none { it.id == new })
            composeRule.onNodeWithText(name).performClick()
            waitFor("the card") { composeRule.onAllNodesWithText("Go to the new one").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
            composeRule.auditShot("live-moved")

            composeRule.onNodeWithText("Go to the new one").performClick()
            waitFor("the new room with what was typed") { composeRule.onAllNodesWithText("Half a sentence").fetchSemanticsNodes().isNotEmpty() }
            waitFor("only the new one in the list, pinned") {
                val rooms = repository.joinedRooms.value
                rooms.any { it.id == new && it.movedFrom == old && it.pinned } && rooms.any { it.id == old && it.replaced }
            }
            repository.setDraft(new, "")
            runBlocking(Dispatchers.IO) { repository.deleteConversations(listOf(old, new)) }
        }
    }
}
