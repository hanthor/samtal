package dev.send.matrix

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.send.matrix.notifications.NotificationRouter
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.PollKind
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SqliteStoreBuilder
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.matrix.rustcomponents.sdk.TimelineListener

/**
 * Polls against the local Synapse, in an encrypted room: Alice answers one made by Bob, an independent SDK client, and
 * changes her vote; Bob answers one written in Send, which Alice then ends.
 */
@RunWith(AndroidJUnit4::class)
class ZZPollsIntegrationTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = MatrixRepository.get(context)
    private var bob: Client? = null
    private var sync: SyncService? = null
    private var room: Room? = null
    private var timeline: Timeline? = null
    private var handle: TaskHandle? = null

    /** Polls as Bob's client sees them, by event ID. */
    private val bobPolls = ConcurrentHashMap<String, Poll>()

    @After
    fun closeBob() {
        handle?.close()
        timeline?.close()
        room?.close()
        sync?.stopAndClose()
        runCatching { runBlocking(Dispatchers.IO) { bob?.logout() } }
        bob?.close()
    }

    @Test
    fun pollsAreAnsweredBothWays() {
        composeRule.signInAsAliceIfNeeded()
        waitForUi("Alice's session", 60_000) { repository.account.value != null }
        val stamp = System.currentTimeMillis()
        val roomId = runBlocking { repository.createEncryptedGroup("Polls $stamp", listOf(BOB)) }
        startBob(roomId)

        // Bob's poll: the list names the question, the conversation shows it, and Alice's vote reaches Bob.
        val question = "Where to $stamp?"
        runBlocking(Dispatchers.IO) { checkNotNull(timeline).createPoll(question, listOf("Lake", "Hills"), 1.toUByte(), PollKind.DISCLOSED) }
        waitForUi("the question in the list", 60_000) { repository.joinedRooms.value.any { it.id == roomId && it.lastMessage == "Poll: $question" } }
        composeRule.runOnUiThread { composeRule.activity.pendingConversation.value = roomId }
        waitForUi("the poll on screen", 60_000) { NotificationRouter.visibleRoomId == roomId && has(question) && has("Lake") }
        composeRule.onNodeWithText("Lake").performClick()
        waitForUi("Alice's vote at Bob's", 60_000) { bobPoll(question)?.votes?.get(answer(question, "Lake")) == listOf(ALICE) }
        waitForUi("the result on screen", 30_000) { shows("Lake", "1 vote, 100%") }
        composeRule.onNodeWithText("Hills").performClick()
        waitForUi("the changed vote at Bob's", 60_000) { bobPoll(question)?.let { it.chosenBy(ALICE) == setOf(answer(question, "Hills")) } == true }
        composeRule.auditShot("live-poll")
        runBlocking(Dispatchers.IO) { checkNotNull(timeline).endPoll(eventId(question), "The poll has ended.") }
        waitForUi("Bob's poll ended in Send", 60_000) { has("Poll ended") }

        // Alice's poll, its totals hidden until she ends it.
        val own = "When $stamp?"
        runBlocking {
            repository.openEncryptedRoom(roomId).use { alices ->
                repository.timeline(alices).use { it.startPoll(alices, PollDraft(own, listOf("Friday", "Saturday"), several = true, disclosed = false)) }
            }
        }
        waitForUi("Alice's poll at Bob's", 60_000) { bobPoll(own) != null }
        assertEquals(2, bobPoll(own)?.maxSelections)
        assertTrue(bobPoll(own)?.disclosed == false)
        runBlocking(Dispatchers.IO) { checkNotNull(timeline).sendPollResponse(eventId(own), listOf(checkNotNull(answer(own, "Friday")))) }
        waitForUi("that Bob voted", 60_000) { has("1 person voted · Results show when the poll ends") }
        composeRule.onNodeWithText("End poll").performClick()
        waitForUi("the question whether to end", 10_000) { has("End poll?") }
        composeRule.onAllNodesWithText("End poll")[1].performClick()
        waitForUi("the end at Bob's", 60_000) { bobPoll(own)?.ended == true }
        waitForUi("the result in Send", 30_000) { shows("Friday", "1 vote, 100%") }
    }

    private fun has(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun shows(answer: String, result: String) =
        composeRule.onAllNodes(hasText(answer) and hasContentDescription(result, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun bobPoll(question: String): Poll? = bobPolls.values.firstOrNull { it.question == question }

    private fun eventId(question: String): String = bobPolls.entries.first { it.value.question == question }.key

    private fun answer(question: String, text: String): String? = bobPoll(question)?.options?.first { it.text == text }?.id

    private fun waitForUi(what: String, timeoutMillis: Long, condition: () -> Boolean) {
        try {
            composeRule.waitUntil(timeoutMillis = timeoutMillis, condition = condition)
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Timed out waiting for $what; bob=$bobPolls alice=${repository.messages.value.map { it.poll ?: it.text }}", timeout)
        }
    }

    private fun startBob(roomId: String) {
        val root = context.filesDir.resolve("matrix-polls-bob")
        root.deleteRecursively()
        root.mkdirs()
        runBlocking(Dispatchers.IO) {
            val client = ClientBuilder()
                .homeserverUrl(SYNAPSE_URL)
                .slidingSyncVersionBuilder(SlidingSyncVersionBuilder.UNSTABLE)
                .sqliteStore(SqliteStoreBuilder(root.resolve("store.db").absolutePath, "").key(ByteArray(32)))
                .sessionPaths(root.resolve("cache").absolutePath, root.resolve("crypto").absolutePath)
                .build()
            bob = client
            client.login(BOB, DEMO_PASSWORD, "Send polls test", null)
            sync = client.syncService().finish().also { it.start() }
            val joined = client.joinWhenSynced(roomId)
            room = joined
            timeline = joined.timeline().also { opened ->
                handle = opened.addListener(object : TimelineListener {
                    override fun onUpdate(diffs: List<TimelineDiff>) {
                        for (diff in diffs) items(diff).forEach(::record)
                    }
                })
            }
        }
    }

    private fun record(item: TimelineItem) {
        val event = item.asEvent() ?: return
        val eventId = (event.eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId ?: return
        val poll = (event.content as? TimelineItemContent.MsgLike)?.content?.kind as? MsgLikeKind.Poll ?: return
        bobPolls[eventId] = poll.toPoll()
    }

    private fun items(diff: TimelineDiff): List<TimelineItem> = when (diff) {
        is TimelineDiff.Reset -> diff.values
        is TimelineDiff.Append -> diff.values
        is TimelineDiff.PushBack -> listOf(diff.value)
        is TimelineDiff.PushFront -> listOf(diff.value)
        is TimelineDiff.Insert -> listOf(diff.value)
        is TimelineDiff.Set -> listOf(diff.value)
        else -> emptyList()
    }
}
