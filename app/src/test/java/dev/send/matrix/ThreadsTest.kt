package dev.send.matrix

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.ParsedNotification
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class ThreadsTest {
    @get:Rule val compose = createComposeRule()

    private val now = System.currentTimeMillis()
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val calls = mutableListOf<String>()

    private fun reply(id: String, text: String, minutesAgo: Int, own: Boolean = false) = ThreadReply("\$$id", if (own) "Me" else "Sam", own, text, now - minutesAgo * 60_000L)
    private fun message(id: String, text: String, minutesAgo: Int, own: Boolean = false, thread: MessageThread? = null) = MatrixMessage(
        id = "\$$id", sender = if (own) "@me:example.org" else "@maya:example.org", text = text, own = own,
        timestampMillis = now - minutesAgo * 60_000L, reactions = emptyList(), senderName = "Maya".takeIf { !own }, thread = thread,
    )

    private val tent = message("1", "Who's bringing the tent?", 60, thread = MessageThread(3, reply("r3", "It's in my car, with the pegs", 4)))
    private val food = message("2", "I'll do the shopping, tell me what you want", 50, own = true, thread = MessageThread(1, reply("q1", "Oat milk please", 40)))
    private val chat = listOf(tent, food, message("3", "See you all on Friday", 30))
    private var actions by mutableStateOf(threads(setOf("\$1")))

    private fun threads(unread: Set<String>) =
        ThreadActions(currentThreads(emptyList(), chat), unread, open = { calls += "open:$it" }, markAllRead = { calls += "read" })

    private fun showChat(dark: Boolean = false, fontScale: Float = 1f, messages: List<MatrixMessage> = chat, threadOf: String? = null, withThreads: Boolean = true) = compose.setContent {
        SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                ConversationScreen(
                    title = "Camping", isDirect = false, draft = "", onDraft = {}, messages = messages, onBack = { calls += "back" }, onSend = {}, onOlder = {},
                    onReact = { _, _ -> }, onCall = {}, onSendAttachment = {}, onSendVoice = {}, loadMedia = { _, _ -> error("unused") },
                    uploading = false, error = "", decryptionActionLabel = null, onDecryptionAction = {},
                    threads = if (withThreads) actions else null,
                    threadOf = threadOf,
                )
            }
        }
    }

    @Test
    fun loadedMessagesBringTheListUpToDate() {
        val old = ConversationThread(reply("1", "Who's bringing the tent?", 60), MessageThread(2, reply("r2", "Not me", 20)))
        val far = ConversationThread(reply("0", "Dates?", 9_000), MessageThread(5, reply("p5", "Works", 10)))
        val current = currentThreads(listOf(old, far), chat)
        assertEquals(listOf("\$1", "\$0", "\$2"), current.map { it.rootId })
        assertEquals(3, current.first().thread.replies)
        // The other way round: the list already knows a later reply.
        val later = old.copy(thread = MessageThread(4, reply("r4", "Good", 1)))
        assertEquals(4, currentThreads(listOf(later), chat).first().thread.replies)
        assertEquals("1 reply", repliesLabel(1))
        assertEquals("3 replies", repliesLabel(3))
    }

    @Test
    fun receiptsAreAskedOncePerNewestReply() {
        // Five hundred never-opened threads: asking is two store calls each, and the conversation
        // republishes on every event in it. The first check asks about all of them; a publish that
        // changes none of them (a reaction elsewhere) asks about none, one new reply asks about
        // its thread alone, and coming back to the front asks about all of them again.
        val gate = ThreadReceiptGate()
        val candidates = (0 until 500).map { "\$$it" to 1_000L + it }
        assertEquals(500, gate.askFor(candidates, emptySet(), recheck = 0).size)
        candidates.forEach { (root, latest) -> gate.remember(root, latest, readAt = 0, waits = true) }
        val waiting = candidates.mapTo(HashSet()) { it.first }
        assertEquals(emptyList<String>(), gate.askFor(candidates, waiting, recheck = 0))
        assertEquals(0L, gate.readAt("\$7", 1_007))
        val oneNew = candidates.map { if (it.first == "\$7") it.first to 2_000L else it }
        assertEquals(listOf("\$7"), gate.askFor(oneNew, waiting, recheck = 0))
        gate.remember("\$7", 2_000, readAt = 2_000, waits = false)
        assertEquals(emptyList<String>(), gate.askFor(oneNew, waiting - "\$7", recheck = 0))
        // Read on another device: its waiting mark goes, and only that thread is asked again.
        assertEquals(listOf("\$8"), gate.askFor(oneNew, waiting - "\$7" - "\$8", recheck = 0))
        gate.remember("\$8", 1_008, readAt = 1_008, waits = false)
        assertEquals(500, gate.askFor(oneNew, waiting - "\$7" - "\$8", recheck = 1).size)
    }

    @Test
    fun aThreadIsDescribedOnceUntilItChanges() {
        // A hundred listed threads, one update: describing is a preview parse of root and newest
        // reply each. Unchanged threads are handed back; a changed one is described again, and
        // one the list drops is forgotten.
        val described = DescribedThreads()
        var parses = 0
        fun thread(root: String, key: String) = described.thread(root, key) {
            parses += 2
            ConversationThread(reply(root.removePrefix("\$"), key, 60), MessageThread(1, reply("r", key, 4)))
        }
        val first = (0 until 100).map { thread("\$$it", "same") }
        assertEquals(200, parses)
        val again = (0 until 100).map { thread("\$$it", if (it == 7) "edited" else "same") }
        assertEquals(202, parses)
        assertSame(first[0], again[0])
        assertEquals("edited", again[7].root.text)
        described.retain(listOf("\$0"))
        thread("\$1", "same")
        assertEquals(204, parses)
    }

    @Test
    fun aThreadWaitsUntilItIsRead() = runBlocking {
        var stored: String? = null
        val never: suspend (String) -> Long = { 0 }
        val reads = ThreadReads({ stored }, { stored = it })
        assertFalse(reads.anyUnread("!a", never))
        reads.note("!a", "\$1", 100, own = false)
        reads.note("!a", "\$2", 120, own = false)
        assertTrue(reads.anyUnread("!a", never))
        assertFalse("another conversation", reads.anyUnread("!b", never))
        // Kept over a restart.
        val again = ThreadReads({ stored }, { stored = it })
        assertTrue(again.anyUnread("!a", never))
        // Reading one of them leaves the other; an older receipt changes nothing.
        again.markRead("!a", "\$1", 100)
        assertTrue(again.anyUnread("!a") { if (it == "\$2") 119 else 0 })
        // Read on another device.
        assertFalse(again.anyUnread("!a") { if (it == "\$2") 120 else 0 })
        // The next reply counts again, an own one doesn't.
        again.note("!a", "\$1", 200, own = false)
        assertTrue(again.anyUnread("!a", never))
        again.note("!a", "\$1", 210, own = true)
        assertFalse(again.anyUnread("!a", never))
        // Nobody reads the same reply twice: the conversation's newest message is looked at again and again.
        again.note("!a", "\$3", 300, own = false)
        again.markRead("!a", "\$3", 300)
        again.note("!a", "\$3", 300, own = false)
        assertFalse(again.anyUnread("!a", never))
        again.note("!a", "\$3", 301, own = false)
        again.markAllRead("!a", 400)
        assertFalse(again.anyUnread("!a", never))
    }

    @Test
    fun clearingManyThreadsIsKeptOnce() = runBlocking {
        var stored: String? = null
        var saves = 0
        val reads = ThreadReads({ stored }, { stored = it; saves++ })
        repeat(50) { reads.note("!a", "\$$it", 100L + it, own = false) }
        // Keeping them serialises, seals and rewrites the whole of what waits, so clearing fifty threads
        // is one keeping, not fifty.
        saves = 0
        reads.markAllRead("!a", 1_000)
        assertEquals(1, saves)
        assertFalse(reads.anyUnread("!a") { 0 })
        repeat(50) { reads.note("!a", "\$$it", 2_000L + it, own = false) }
        saves = 0
        assertFalse(reads.anyUnread("!a") { 3_000 })
        assertEquals(1, saves)
        // And asking about a conversation with nothing waiting copies and keeps nothing: the list asks
        // for every conversation it converts.
        val waiting = reads.waiting.value
        assertFalse(reads.anyUnread("!b") { 0 })
        assertEquals(1, saves)
        assertSame(waiting, reads.waiting.value)
        // Notes and reads that say nothing new keep and publish nothing: the newest message of a
        // conversation is noted again on every conversion of the list.
        reads.note("!a", "\$9", 5_000, own = false)
        saves = 0
        val noted = reads.waiting.value
        reads.note("!a", "\$9", 5_000, own = false)
        reads.note("!a", "\$9", 4_000, own = false)
        reads.note("!a", "\$absent", 6_000, own = true)
        reads.markRead("!a", "\$absent", 6_000)
        assertEquals(0, saves)
        assertSame(noted, reads.waiting.value)
        val read = reads.read.value
        reads.markRead("!a", "\$absent", 6_000)
        reads.markRead("!a", "\$absent", 5_000)
        assertSame(read, reads.read.value)
        assertTrue(reads.anyUnread("!a") { 0 })
    }

    @Test
    fun aStickerGoesIntoTheThread() {
        val relation = threadRelation("\$1", "\$r3")
        assertEquals("m.thread", relation.getString("rel_type"))
        assertEquals("\$1", relation.getString("event_id"))
        assertTrue(relation.getBoolean("is_falling_back"))
        assertEquals("\$r3", relation.getJSONObject("m.in_reply_to").getString("event_id"))
    }

    @Test
    fun repliesShowUnderTheirMessageAndOpenTheThread() {
        showChat()
        saveScreenshot(compose, "threads-conversation")
        compose.onNodeWithContentDescription("Thread, 3 replies, unread").assertTouchHeightIsEqualTo(48.dp).performClick()
        compose.onNodeWithContentDescription("Thread, 1 reply").performClick()
        compose.onNodeWithText("New replies in a thread").performClick()
        assertEquals(listOf("open:\$1", "open:\$2", "open:\$1"), calls)
        actions = threads(emptySet())
        compose.onNodeWithText("New replies in a thread").assertDoesNotExist()
        compose.onNodeWithContentDescription("Thread, 3 replies").assertIsDisplayed()
    }

    @Test
    fun severalUnreadThreadsOpenTheList() {
        actions = threads(setOf("\$1", "\$2"))
        showChat(dark = true, fontScale = 2f)
        saveScreenshot(compose, "threads-conversation-large")
        compose.onNodeWithText("New replies in 2 threads").performClick()
        compose.onNodeWithText("Threads").assertIsDisplayed()
        saveScreenshot(compose, "threads-list-large")
        compose.onNodeWithText("Mark all as read").performClick()
        assertEquals(listOf("read"), calls)
    }

    @Test
    fun theListOpensAThread() {
        showChat()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Threads").performClick()
        compose.waitForIdle()
        saveScreenshot(compose, "threads-list")
        // The conversation behind the list says it, too.
        compose.onNodeWithText(" · Sam: It's in my car, with the pegs").assertIsDisplayed()
        compose.onNodeWithText(" · Sam: Oat milk please").performClick()
        assertEquals(listOf("open:\$2"), calls)
    }

    @Test
    fun aThreadHasNoCallsOrConversationMenu() {
        val replies = listOf(tent, message("r1", "I thought you had it?", 20, own = true), message("r3", "It's in my car, with the pegs", 4))
        showChat(messages = replies, threadOf = "Camping", withThreads = false)
        saveScreenshot(compose, "threads-thread")
        compose.onNodeWithText("Thread").assertIsDisplayed()
        compose.onNodeWithText("Camping").assertIsDisplayed()
        compose.onNodeWithContentDescription("Video call").assertDoesNotExist()
        compose.onNodeWithContentDescription("Thread, 3 replies").assertDoesNotExist()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Search").assertIsDisplayed()
        compose.onNodeWithText("Details").assertDoesNotExist()
    }

    private fun notification(id: String, threadRoot: String?) = ParsedNotification.Message(
        roomId = "!a:example.org", eventId = "\$$id", senderId = "@sam:example.org", senderName = "Sam", roomName = "Camping", isGroup = true,
        body = "Message $id", timestampMillis = now, threadRoot = threadRoot,
    )

    @Test
    fun aThreadHasItsOwnNotification() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        fun shown(threadRoot: String?) = manager.activeNotifications.singleOrNull { it.tag == MessageNotifier.tag("!a:example.org", threadRoot) }?.notification
        MessageNotifier.showMessage(context, notification("m", null), "@me:example.org")
        MessageNotifier.showMessage(context, notification("r1", "\$1"), "@me:example.org")
        MessageNotifier.showMessage(context, notification("r2", "\$1"), "@me:example.org")
        val thread = checkNotNull(shown("\$1"))
        assertEquals(2, NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(thread)?.messages?.size)
        assertEquals("Thread", thread.extras.getCharSequence("android.subText").toString())
        assertNull(thread.bubbleMetadata)
        // Its tap and its actions are about the thread, and don't change those of the conversation's own notification.
        assertEquals(listOf("Mark as read", "Reply", "Snooze"), thread.actions.map { it.title.toString() })
        for (intent in listOf(thread.contentIntent) + thread.actions.take(2).map { it.actionIntent }) {
            assertEquals("\$1", shadowOf(intent).savedIntent.getStringExtra(MessageNotifier.EXTRA_THREAD_ROOT))
        }
        // Snooze is about the whole conversation: a thread has no place in the list to leave.
        with(shadowOf(thread.actions[2].actionIntent).savedIntent) {
            assertEquals(SnoozeActivity::class.java.name, component?.className)
            assertEquals("!a:example.org", getStringExtra(MessageNotifier.EXTRA_ROOM_ID))
        }
        val conversation = checkNotNull(shown(null))
        for (intent in listOf(conversation.contentIntent) + conversation.actions.map { it.actionIntent }) {
            assertNull(shadowOf(intent).savedIntent.getStringExtra(MessageNotifier.EXTRA_THREAD_ROOT))
        }
        // Reading the conversation leaves the thread's, and the other way round; reading everything takes both.
        MessageNotifier.cancelThread(context, "!a:example.org", null)
        assertNull(shown(null))
        assertNotNull(shown("\$1"))
        MessageNotifier.showMessage(context, notification("m", null), "@me:example.org")
        MessageNotifier.cancelThread(context, "!a:example.org", "\$1")
        assertNull(shown("\$1"))
        assertNotNull(shown(null))
        MessageNotifier.showMessage(context, notification("r3", "\$1"), "@me:example.org")
        MessageNotifier.cancel(context, "!a:example.org")
        assertNull(shown("\$1"))
        assertNull(shown(null))
    }
}
