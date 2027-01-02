package dev.send.matrix

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Undo send and the queue under it, with a stand-in for the SDK's send queue. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class UndoSendTest {
    @get:Rule val compose = createComposeRule()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val scopes = mutableListOf<CoroutineScope>()
    @Volatile private var now = 1_800_000_000_000L
    private val sam = RoomPerson("@sam:example.org", "Sam", null)

    /** The SDK's queue, which outlives the app: what was put in, and whether it reached the homeserver. */
    private inner class FakeQueue : ScheduledSender {
        val queued = java.util.Collections.synchronizedList(mutableListOf<String>())
        @Volatile var online = true
        /** Runs around the next hand-over: false before the queue has it, true after. */
        @Volatile var interrupt: ((stored: Boolean) -> Unit)? = null

        private fun name(message: ScheduledMessage, part: ScheduledPart) = "${message.id}:${part.file?.name.orEmpty()}:${part.text.orEmpty()}"
        override suspend fun enqueue(message: ScheduledMessage, part: ScheduledPart) {
            val interrupted = interrupt
            interrupt = null
            interrupted?.invoke(false)
            part.file?.let { check(File(it.path).isFile) { "The file is gone." } }
            queued += name(message, part)
            interrupted?.invoke(true)
        }
        override suspend fun wasEnqueued(message: ScheduledMessage, part: ScheduledPart) = name(message, part) in queued
        override suspend fun awaitSent(message: ScheduledMessage) = online
        /** What went out, without the message IDs. */
        val sent get() = queued.map { it.substringAfter(':') }
    }

    private val queue = FakeQueue()

    /** A start of the app: reads what an earlier one left on disk. */
    private fun start(): ScheduledMessages {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        return ScheduledMessages(context, queue, scope) { now }.also { ScheduledMessages.instance = it }
    }

    /** The process ends: nothing in it goes on. */
    private fun kill() = scopes.forEach { it.cancel() }

    private fun draft(text: String = "On my way", files: List<SharedFile> = emptyList()) = HeldDraft(text, files, null, emptyList())

    private fun file(name: String, type: String): SharedFile {
        val file = context.cacheDir.resolve("composer/${java.util.UUID.randomUUID()}/$name").apply { parentFile?.mkdirs(); writeText(name) }
        return SharedFile(file, name, type)
    }

    private fun work(id: String): WorkInfo.State? = WorkManager.getInstance(context).getWorkInfosForUniqueWork("scheduled-send-$id").get().singleOrNull()?.state
    private fun runJob(id: String, attempt: Int = 0): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<ScheduledSendWorker>(context, workDataOf(ScheduledMessages.KEY_ID to id)).setRunAttemptCount(attempt).build().doWork()
    }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        context.getSharedPreferences("scheduled_messages", 0).edit().clear().commit()
    }

    @After
    fun tearDown() {
        kill()
        ScheduledMessages.instance = null
    }

    @Test
    fun undoInTimeSendsNothingAndGivesEverythingBack() = runBlocking {
        val store = start()
        val written = HeldDraft("  Two\nlines ", listOf(file("a.pdf", "application/pdf"), file("b.jpg", "image/jpeg")), "\$answered", listOf(sam))
        val held = store.hold(ROOM, written, HOLD)
        assertTrue(held.undoable)
        assertFalse("moved out of the cache", written.files.any { it.file.exists() })
        now += HOLD - 1
        store.sendDue()
        val back = checkNotNull(store.undo(held.id))
        assertEquals(written.text, back.text)
        assertEquals(listOf("a.pdf", "b.jpg"), back.files.map { it.file.readText() })
        assertEquals(listOf("application/pdf", "image/jpeg"), back.files.map { it.mimeType })
        assertEquals("\$answered" to listOf(sam), back.replyToEventId to back.mentions)
        now += HOLD
        store.sendDue()
        assertEquals(ListenableWorker.Result.success(), runJob(held.id))
        assertEquals(emptyList<String>(), queue.queued)
        assertEquals(WorkInfo.State.CANCELLED, work(held.id))
        assertNull("only once", store.undo(held.id))
        kill()
        assertEquals("and not after a restart", emptyList<ScheduledMessage>(), start().messages.value)
    }

    @Test
    fun aHeldMessageStaysInItsThread() = runBlocking {
        val store = start()
        var emptied = 0
        fun actions(root: String, seconds: Int = 10) = threadUndoSend(store, store.messages.value, ROOM, root, seconds) { emptied++ }
        assertNull("off", actions("\$root", seconds = 0).hold)
        checkNotNull(actions("\$root").hold)(draft("To the thread"))
        assertEquals(1, emptied)
        val held = actions("\$root").held.single()
        assertEquals("\$root", held.threadRoot)
        assertEquals("not in another thread", emptyList<ScheduledMessage>(), actions("\$other").held)
        // The thread is still known to whoever sends it after a restart, and to who takes it back.
        kill()
        val again = start()
        assertEquals("\$root", again.messages.value.single().threadRoot)
        assertEquals("\$root", checkNotNull(again.undo(held.id)).threadRoot)
    }

    @Test
    fun closingTheAppDuringTheWaitStillSendsItOnce() = runBlocking {
        val held = start().hold(ROOM, HeldDraft("Hi @Sam", emptyList(), "\$answered", listOf(sam)), HOLD)
        assertEquals("a job waits for it", WorkInfo.State.ENQUEUED, work(held.id))
        kill()
        val restarted = start()
        val kept = restarted.messages.value.single()
        assertEquals("\$answered" to listOf(sam), kept.replyToEventId to kept.mentions)
        now += HOLD
        assertEquals(ListenableWorker.Result.success(), runJob(held.id))
        assertEquals(listOf(":Hi @Sam"), queue.sent)
        // The job once more, and the app opened again.
        assertEquals(ListenableWorker.Result.success(), runJob(held.id))
        kill()
        start().sendDue()
        assertEquals(listOf(":Hi @Sam"), queue.sent)
    }

    @Test
    fun theOpenAppAndTheJobTogetherSendItOnce() = runBlocking {
        val store = start()
        repeat(5) { store.hold(ROOM, draft("Message $it"), HOLD + it) }
        now += HOLD + 5
        List(12) { async(Dispatchers.IO) { store.sendDue() } }.awaitAll()
        assertEquals("each once, in order", List(5) { ":Message $it" }, queue.sent)
        assertEquals(emptyList<ScheduledMessage>(), store.messages.value)
    }

    @Test
    fun aCrashRightAfterTheHandOverDoesNotSendItAgain() = runBlocking {
        val held = start().hold(ROOM, draft(), HOLD)
        now += HOLD
        queue.interrupt = { stored -> if (stored) { kill(); throw java.util.concurrent.CancellationException("killed") } }
        runCatching { runJob(held.id) }
        kill()
        val restarted = start()
        assertNull("too late to undo", restarted.undo(held.id))
        assertEquals(ListenableWorker.Result.success(), runJob(held.id, attempt = 1))
        assertEquals(listOf(":On my way"), queue.sent)
        assertNull(restarted.find(held.id))
    }

    @Test
    fun aCrashRightBeforeTheHandOverStillSendsIt() = runBlocking {
        val held = start().hold(ROOM, draft(), HOLD)
        now += HOLD
        queue.interrupt = { stored -> if (!stored) throw java.util.concurrent.CancellationException("killed") }
        runCatching { runJob(held.id) }
        assertEquals(emptyList<String>(), queue.sent)
        kill()
        start()
        assertEquals(ListenableWorker.Result.success(), runJob(held.id, attempt = 1))
        assertEquals(listOf(":On my way"), queue.sent)
    }

    @Test
    fun aFileThatWentIsNotSentAgainWithTheText() = runBlocking {
        val store = start()
        val held = store.hold(ROOM, draft("Both", listOf(file("a.pdf", "application/pdf"))), HOLD)
        now += HOLD
        store.sendDue()
        // A second message fails on its text after its file went.
        val second = store.hold(ROOM, draft("Again", listOf(file("b.pdf", "application/pdf"))), HOLD)
        now += HOLD
        queue.interrupt = { stored -> if (stored) queue.interrupt = { throw IllegalStateException("full") } }
        store.sendDue()
        assertEquals(1, checkNotNull(store.find(second.id)).queuedParts)
        assertEquals(ListenableWorker.Result.success(), runJob(second.id, attempt = 1))
        assertEquals(listOf("a.pdf:", ":Both", "b.pdf:", ":Again"), queue.sent)
        assertFalse("its copy is deleted", context.filesDir.resolve("scheduled/${held.id}").exists())
    }

    @Test
    fun offlineTheJobWaitsWithoutSendingTwice() = runBlocking {
        val store = start()
        queue.online = false
        val held = store.hold(ROOM, draft(), HOLD)
        now += HOLD
        repeat(ScheduledMessages.MAX_ATTEMPTS + 2) { assertEquals(ListenableWorker.Result.retry(), runJob(held.id, attempt = it)) }
        assertEquals("the conversation shows it as sending", emptyList<ScheduledMessage>(), store.messages.value)
        queue.online = true
        assertEquals(ListenableWorker.Result.success(), runJob(held.id, attempt = 9))
        assertEquals(listOf(":On my way"), queue.sent)
        assertNull(store.find(held.id))
    }

    @Test
    fun confirmingGivesUpAfterItsLastTryInsteadOfRetryingForEver() = runBlocking {
        // Confirming holds the phone awake up to 30 s a try and used to retry without limit — at the
        // backoff's cap, some 12 wakelock-minutes a day indefinitely for one stuck message. It now gives
        // up after MAX_CONFIRM_ATTEMPTS tries; the queue still holds the message, so it is neither lost
        // nor handed over again, and it goes out once a connection is back and Send runs.
        val store = start()
        queue.online = false
        val held = store.hold(ROOM, draft(), HOLD)
        now += HOLD
        store.sendDue()
        assertTrue(checkNotNull(store.find(held.id)).queued)
        assertEquals(ListenableWorker.Result.retry(), runJob(held.id, attempt = ScheduledMessages.MAX_CONFIRM_ATTEMPTS - 2))
        assertEquals(ListenableWorker.Result.failure(), runJob(held.id, attempt = ScheduledMessages.MAX_CONFIRM_ATTEMPTS - 1))
        assertTrue("still the queue's, not lost", checkNotNull(store.find(held.id)).queued)
        assertEquals(listOf(":On my way"), queue.sent)
        // Coming back to the foreground asks about it again, and forgets it once it has gone out.
        queue.online = true
        store.onForeground(true)
        store.onForeground(false)
        val deadline = System.currentTimeMillis() + 5_000
        while (store.find(held.id) != null && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertNull(store.find(held.id))
    }

    @Test
    fun aMessageThatCannotBeHandedOverSaysSoAfterItsLastTry() = runBlocking {
        val store = start()
        val held = store.hold(ROOM, draft("", listOf(file("a.pdf", "application/pdf"))), HOLD)
        context.filesDir.resolve("scheduled/${held.id}").deleteRecursively()
        now += HOLD
        assertEquals(ListenableWorker.Result.retry(), runJob(held.id, attempt = 0))
        assertFalse(store.messages.value.single().failed)
        assertEquals(ListenableWorker.Result.failure(), runJob(held.id, attempt = ScheduledMessages.MAX_ATTEMPTS - 1))
        assertTrue(store.messages.value.single().failed)
        assertEquals(emptyList<String>(), queue.sent)
    }

    @Test
    fun aSinglePhotoKeepsItsCaptionAndScheduledOnesStayApart() {
        val photo = file("a.jpg", "image/jpeg")
        val store = start()
        val held = store.hold(ROOM, draft("Look", listOf(photo)), HOLD)
        assertEquals(listOf("a.jpg" to "Look"), held.parts.map { it.file?.name to it.text })
        val scheduled = store.schedule(ROOM, "Look", now + HOLD, listOf(file("a.jpg", "image/jpeg")))
        assertEquals(listOf("a.jpg" to null, null to "Look"), scheduled.parts.map { it.file?.name to it.text })
        store.clear()
        assertFalse(context.filesDir.resolve("scheduled").exists())
    }

    @Test
    fun countsDownToOne() {
        assertEquals(listOf(5, 5, 1, 0, 0), listOf(5_000L, 4_001L, 1L, 0L, -50L).map { secondsUntil(1_000L + it, 1_000L) })
    }

    private fun showChat(dark: Boolean = false, fontScale: Float = 1f, holding: Boolean = true, held: () -> List<ScheduledMessage>, onHold: (HeldDraft) -> Unit = {}, onUndo: (String) -> HeldDraft?) =
        compose.setContent { SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, fontScale)) {
                var text by remember { mutableStateOf("") }
                ConversationScreen(
                    title = "Maya", isDirect = true, draft = text, onDraft = { text = it },
                    messages = listOf(MatrixMessage("\$1", "@maya:example.org", "Are you coming?", own = false, timestampMillis = 1_700_000_000_000L, reactions = emptyList(), senderName = "Maya")),
                    onBack = {}, onSend = { error("sent at once") }, onOlder = {}, onReact = { _, _ -> }, onCall = {}, onSendAttachment = { error("sent at once") }, onSendVoice = {},
                    loadMedia = { _, _ -> error("none") }, uploading = false, error = "", decryptionActionLabel = null, onDecryptionAction = {},
                    undoSend = UndoSendActions(held(), if (holding) onHold else null, onUndo),
                )
            }
        } }

    private fun heldMessage(text: String = "On my way", files: List<SharedFile> = emptyList(), started: Long = 0) = ScheduledMessage(
        "h1", ROOM, text, System.currentTimeMillis() + 9_500, System.currentTimeMillis(), held = true, startedAtMillis = started,
        attachments = files.map { ScheduledAttachment(it.file.path, it.name, it.mimeType) },
    )

    @Test
    fun sendHoldsTheMessageAndUndoBringsItBackBeforeWhatWasBegun() {
        var held by mutableStateOf(emptyList<ScheduledMessage>())
        val drafts = mutableListOf<HeldDraft>()
        showChat(held = { held }, onHold = { drafts += it; held = listOf(heldMessage(it.text)) }) { held = emptyList(); drafts.single().copy(files = listOf(file("a.pdf", "application/pdf"))) }
        compose.onNode(hasSetTextAction()).performTextReplacement("On my way")
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        assertEquals(listOf("On my way"), drafts.map { it.text })
        compose.onNodeWithText("Undo").assertIsDisplayed().assertHeightIsAtLeast(40.dp)
        saveScreenshot(compose, "undo-send")
        compose.onNode(hasSetTextAction()).performTextReplacement("Next one")
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("On my way\nNext one").assertIsDisplayed()
        compose.onNodeWithTag(COMPOSER_TRAY_TAG).assertIsDisplayed()
        compose.onNodeWithText("Undo").assertDoesNotExist()
    }

    @Test
    fun aMessageThatCannotBeHeldStaysInTheComposer() {
        showChat(held = { emptyList() }, onHold = { error("No space left.") }) { null }
        compose.onNode(hasSetTextAction()).performTextReplacement("On my way")
        compose.onNodeWithContentDescription("Send").performClick()
        compose.onNodeWithText("On my way").assertIsDisplayed()
        compose.onNodeWithText("No space left.").assertIsDisplayed()
    }

    @Test
    fun undoTooLateSaysSo() {
        showChat(dark = true, fontScale = 2f, held = { listOf(heldMessage()) }) { null }
        saveScreenshot(compose, "undo-send-dark-large")
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("Too late to undo, it was already sent.").assertIsDisplayed()
    }

    @Test
    fun aMessageOnItsWayOffersNoUndo() {
        showChat(held = { listOf(heldMessage(started = 1)) }) { null }
        compose.onNodeWithText("On my way").assertIsDisplayed()
        compose.onNodeWithText("Undo").assertDoesNotExist()
    }

    @Test
    fun theWaitIsChosenInSettings() {
        val picked = mutableListOf<Int>()
        compose.setContent { SendTheme(ThemeChoice.Light) {
            SettingsScreen(
                notificationSummary = "On", onNotifications = {}, sounds = true, onSounds = {}, theme = ThemeChoice.System, onTheme = {},
                linkPreviews = true, onLinkPreviews = {}, securitySummary = "", onSecurity = {}, onDevices = {}, onBlocked = {},
                onArchived = {}, onAbout = {}, onBack = {}, onUndoSend = { picked += it },
            )
        } }
        assertEquals("off unless asked for", 0, SendSettings.get(context).undoSendSeconds.value)
        compose.onNodeWithText("Chat & messaging").performScrollTo().performClick()
        compose.onNodeWithText("Undo send").performScrollTo().performClick()
        listOf("5 seconds", "10 seconds", "30 seconds").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose.onNodeWithText("10 seconds").performClick()
        compose.onNodeWithText("OK").performClick()
        compose.runOnIdle { assertEquals(listOf(10), picked) }
    }

    private companion object {
        const val ROOM = "!a:example.org"
        const val HOLD = 600_000L
    }
}
