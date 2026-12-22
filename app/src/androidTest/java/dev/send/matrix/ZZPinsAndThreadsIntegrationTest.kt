package dev.send.matrix

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.send.matrix.notifications.NotificationRouter
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SqliteStoreBuilder
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.TextMessageContent
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineFocus
import org.matrix.rustcomponents.sdk.TimelineItem
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.matrix.rustcomponents.sdk.TimelineListener

/** Pinned messages and threads between Alice in the app and Bob, an independent SDK client, on the local Synapse. */
@RunWith(AndroidJUnit4::class)
class ZZPinsAndThreadsIntegrationTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    /** One message as Bob's client sees it, with the thread it belongs to. */
    private data class BobEvent(val roomId: String, val eventId: String, val body: String, val threadRoot: String?)

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = MatrixRepository.get(context)
    private var bob: Client? = null
    private var bobSync: SyncService? = null
    private val bobRooms = ConcurrentHashMap<String, Room>()
    private val bobTimelines = ConcurrentHashMap<String, Timeline>()
    private val bobHandles = mutableListOf<TaskHandle>()
    private val bobEvents = ConcurrentHashMap<String, BobEvent>()

    @After
    fun closeBob() {
        bobHandles.forEach { it.close() }
        bobTimelines.values.forEach { it.close() }
        bobRooms.values.forEach { it.close() }
        bobSync?.stopAndClose()
        runCatching { runBlocking(Dispatchers.IO) { bob?.logout() } }
        bob?.close()
    }

    @Test
    fun pinsShowBothWaysAndFollowTheRole() {
        composeRule.signInAsAliceIfNeeded()
        waitForUi("Alice's session", 60_000) { repository.account.value != null }
        val stamp = System.currentTimeMillis()
        val dm = runBlocking { repository.createEncryptedDirectRoom(BOB) }
        val group = runBlocking { repository.createEncryptedGroup("Pins $stamp", listOf(BOB)) }
        startBob(dm, group)
        open(dm)

        // Pinned elsewhere: it shows under the title.
        val address = "Address $stamp"
        val addressId = bobSends(dm, address)
        waitForUi("Bob's message", 60_000) { has(address) }
        runBlocking(Dispatchers.IO) { checkNotNull(bobTimelines[dm]).pinEvent(addressId) }
        waitForUi("Bob's pin under the title", 60_000) { has("Pinned message") }
        composeRule.auditShot("live-pinned-bar")

        // Pinned here: Bob's client has it, behind his own.
        val plan = "Plan $stamp"
        val planId = bobSends(dm, plan)
        waitForUi("the second message", 60_000) { has(plan) }
        composeRule.onNodeWithText(plan).performTouchInput { longClick() }
        waitForUi("Pin among the actions", 10_000) { has("Pin") }
        composeRule.onNodeWithText("Pin").performClick()
        waitForUi("both pins for Bob", 60_000) { bobPins(dm) == listOf(addressId, planId) }
        waitForUi("both pins under the title", 60_000) { has("Pinned message 1 of 2") }

        // Unpinned elsewhere.
        runBlocking(Dispatchers.IO) { checkNotNull(bobTimelines[dm]).unpinEvent(planId) }
        waitForUi("one pin left", 60_000) { has("Pinned message") && !has("Pinned message 1 of 2") }

        // In a group made by Send only its admin may pin.
        runBlocking {
            withTimeout(60_000) { repository.pinnedMessages(checkNotNull(repository.sdkRoom(group))).first { it.canPin } }
            assertFalse(checkNotNull(bobRooms[group]).getPowerLevels().use { it.canOwnUserPinUnpin() })
        }
    }

    @Test
    fun aThreadIsReadAndAnsweredByItself() {
        composeRule.signInAsAliceIfNeeded()
        waitForUi("Alice's session", 60_000) { repository.account.value != null }
        val stamp = System.currentTimeMillis()
        val dm = runBlocking { repository.createEncryptedDirectRoom(BOB) }
        startBob(dm)
        open(dm)
        val question = "Question $stamp"
        val rootId = bobSends(dm, question)
        waitForUi("Bob's message", 60_000) { has(question) }

        // Started elsewhere: the reply shows as a thread under its message, not among the messages.
        val thread = runBlocking(Dispatchers.IO) { checkNotNull(bobRooms[dm]).timelineWithConfiguration(timelineConfiguration(TimelineFocus.Thread(rootId))) }
        thread.use {
            val first = "First reply $stamp"
            val firstId = bobSends(dm, first, thread)
            assertEquals(rootId, bobEvents[firstId]?.threadRoot)
            waitForUi("the thread under its message", 60_000) { described("Thread, 1 reply, unread") && has("New replies in a thread") }
            assertTrue(repository.messages.value.none { it.text == first })
            composeRule.auditShot("live-thread-pill")

            // A message outside the thread is read with the conversation; the thread keeps waiting.
            val aside = "Aside $stamp"
            bobSends(dm, aside)
            waitForUi("the message beside the thread, read", 60_000) { has(aside) && repository.joinedRooms.value.first { it.id == dm }.let { it.unreadCount == 0 && it.markedUnread } }

            // Read and answered from the thread's own screen.
            composeRule.onNodeWithContentDescription("Thread, 1 reply, unread").performClick()
            waitForUi("the thread's screen", 60_000) { has("Thread") && has(first) }
            waitForUi("the conversation without anything unread", 60_000) { repository.joinedRooms.value.first { it.id == dm }.let { it.unreadCount == 0 && !it.markedUnread } }
            val answer = "Answer $stamp"
            // The conversation is still there behind it.
            composeRule.onAllNodes(hasSetTextAction()).onLast().performTextInput(answer)
            composeRule.onNodeWithContentDescription("Send").performClick()
            waitForUi("Alice's answer in Bob's thread", 60_000) { bobEvent(dm, answer)?.threadRoot == rootId }
            composeRule.auditShot("live-thread")
            composeRule.onAllNodesWithContentDescription("Back").onLast().performClick()
            waitForUi("two replies under the message", 60_000) { described("Thread, 2 replies") }
            assertTrue(repository.messages.value.none { it.text == answer })

            // With Undo send on, an answer waits in the queue and still arrives in its thread.
            val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
            val later = "Held answer $stamp"
            ScheduledMessages.get(context).hold(dm, HeldDraft(later, emptyList(), null, emptyList(), rootId), 1_000L)
            waitForUi("the held answer in Bob's thread", 60_000) { bobEvent(dm, later)?.threadRoot == rootId }
            waitForUi("three replies under the message", 60_000) { described("Thread, 3 replies") }
            assertTrue(repository.messages.value.none { it.text == later })
        }
    }

    private fun described(description: String) = composeRule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()

    private fun bobPins(roomId: String): List<String> = runBlocking(Dispatchers.IO) { checkNotNull(bobRooms[roomId]).roomInfo().pinnedEventIds }

    /** Opens a conversation the way a notification tap does. */
    private fun open(roomId: String) {
        waitForUi("the room in Alice's list", 60_000) { repository.joinedRooms.value.any { it.id == roomId && it.encrypted } }
        composeRule.runOnUiThread { composeRule.activity.pendingConversation.value = roomId }
        waitForUi("the conversation on screen", 60_000) {
            NotificationRouter.visibleRoomId == roomId && composeRule.onAllNodesWithContentDescription("More options").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun has(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun waitForUi(what: String, timeoutMillis: Long, condition: () -> Boolean) {
        try {
            composeRule.waitUntil(timeoutMillis = timeoutMillis, condition = condition)
        } catch (timeout: ComposeTimeoutException) {
            throw composeRule.timedOut(what, "visible=${NotificationRouter.visibleRoomId} messages=${repository.messages.value.map { it.text }} unread=${repository.joinedRooms.value.filter { it.isUnread }.map { listOf(it.id, it.unreadCount, it.markedUnread) }} waiting=${repository.threadReads.waiting.value} bob=${bobEvents.values}", timeout)
        }
    }

    private fun startBob(vararg roomIds: String) {
        val root = context.filesDir.resolve("matrix-pins-threads-bob")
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
            client.login(BOB, DEMO_PASSWORD, "Send pins and threads test", null)
            bobSync = client.syncService().finish().also { it.start() }
            for (roomId in roomIds) {
                val room = client.joinWhenSynced(roomId)
                // As an open conversation: pins come only for those.
                checkNotNull(bobSync).roomListService().use { it.resetAndAddRoomSubscriptions(roomIds.toList()) }
                bobRooms[roomId] = room
                val timeline = room.timeline()
                bobTimelines[roomId] = timeline
                bobHandles += timeline.addListener(object : TimelineListener {
                    override fun onUpdate(diff: List<TimelineDiff>) {
                        for (change in diff) for (item in timelineDiffItems(change)) record(roomId, item)
                    }
                })
            }
        }
    }

    private fun record(roomId: String, item: TimelineItem) {
        val event = item.asEvent() ?: return
        val eventId = (event.eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId ?: return
        val content = (event.content as? TimelineItemContent.MsgLike)?.content ?: return
        val message = content.kind as? MsgLikeKind.Message ?: return
        bobEvents[eventId] = BobEvent(roomId, eventId, message.content.body, content.threadRoot)
    }

    private fun bobEvent(roomId: String, body: String) = bobEvents.values.firstOrNull { it.roomId == roomId && it.body == body }

    /** Sends [body] as Bob and returns its event ID once the homeserver has it. */
    private fun bobSends(roomId: String, body: String, through: Timeline = checkNotNull(bobTimelines[roomId])): String {
        runBlocking(Dispatchers.IO) { through.send(checkNotNull(through.createMessageContent(MessageType.Text(TextMessageContent(body, null))))) }
        waitForUi("Bob's message to be sent", 60_000) { bobEvent(roomId, body) != null }
        return checkNotNull(bobEvent(roomId, body)).eventId
    }
}
