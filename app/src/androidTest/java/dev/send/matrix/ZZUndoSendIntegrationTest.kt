package dev.send.matrix

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Undo send against the local Synapse: what is undone never becomes an event, and what isn't becomes exactly one. */
@RunWith(AndroidJUnit4::class)
class ZZUndoSendIntegrationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = MatrixRepository.get(context)

    @After
    fun off() = SendSettings.get(context).setUndoSendSeconds(0)

    private fun shown(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    /** Without a touch: the keyboard is still sliding in and takes the button along, so a touch can land beside it. */
    private fun tapSend() = composeRule.onNodeWithContentDescription("Send").performSemanticsAction(SemanticsActions.OnClick)
    private fun sent(text: String) = repository.messages.value.filter { it.text == text }

    @Test
    fun undoneIsNeverSentAndTheRestExactlyOnce() {
        composeRule.signInAsAliceIfNeeded()
        composeRule.waitUntil(60_000) { repository.account.value != null }
        val stamp = System.currentTimeMillis()
        val room = runBlocking { repository.createEncryptedGroup("Undo $stamp", listOf(BOB)) }
        SendSettings.get(context).setUndoSendSeconds(5)
        composeRule.runOnUiThread { composeRule.activity.pendingConversation.value = room }
        composeRule.waitUntil(60_000) { composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }

        val undone = "Undone $stamp"
        composeRule.onNode(hasSetTextAction()).performTextInput(undone)
        tapSend()
        composeRule.waitUntil(5_000) { shown("Undo") }
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(5_000) { !shown("Undo") && shown(undone) }

        val kept = "Kept $stamp"
        composeRule.onNode(hasSetTextAction()).performTextReplacement(kept)
        tapSend()
        composeRule.waitUntil(60_000) { sent(kept).any { it.id.startsWith("$") } }
        // The job for it, and the app's own ticker, have come round by now.
        runBlocking { delay(15_000) }
        assertEquals(1, sent(kept).size)
        assertEquals(emptyList<MatrixMessage>(), sent(undone))
        composeRule.waitUntil(60_000) { ScheduledMessages.get(context).messages.value.none { it.roomId == room } }

        // After a crash the SDK's queue is asked whether it has the message: it must recognise its own.
        val sender = MatrixScheduledSender(context)
        val crashed = ScheduledMessage("crashed", room, "Crashed $stamp", 0, 0, startedAtMillis = System.currentTimeMillis())
        runBlocking {
            assertFalse(sender.wasEnqueued(crashed, crashed.parts.single()))
            sender.enqueue(crashed, crashed.parts.single())
            assertTrue("while it waits or right after", sender.wasEnqueued(crashed, crashed.parts.single()))
            assertTrue(sender.awaitSent(crashed))
            assertTrue("once the homeserver has it", sender.wasEnqueued(crashed, crashed.parts.single()))
        }
        composeRule.waitUntil(60_000) { sent(crashed.text).size == 1 }
    }
}
