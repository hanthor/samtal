package dev.send.matrix

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.NoHandle
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Photos, files and links of a conversation: what counts, looking further back, and the screens for it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class SharedContentTest {
    @get:Rule val compose = createComposeRule()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val calls = mutableListOf<String>()

    private fun message(id: String, text: String = "", kind: AttachmentKind? = null, name: String = "$id.bin") = MatrixMessage(
        id = id, sender = "@maya:example.org", text = text, own = false, timestampMillis = 1_700_000_000_000L, reactions = emptyList(), senderName = "Maya",
        attachment = kind?.let { MatrixAttachment(it, name, if (it == AttachmentKind.Image) "image/png" else null, 52_000, null, 400, 400, "{\"url\":\"mxc://example.org/$id\"}", null) },
    )

    private fun photo(id: Int) = message("\$p$id", kind = AttachmentKind.Image)
    private val loadMedia: MediaLoader = { _, name ->
        File(context.cacheDir, "fixture-$name.png").also { file ->
            if (!file.exists()) file.outputStream().use { out ->
                Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF000000.toInt() or (name.hashCode() and 0xFFFFFF)) }.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    }

    /** A conversation in [pages], newest page first and each oldest first; the first is there from the start. */
    private inner class FakeContent(private val pages: List<List<MatrixMessage>>) : SharedContent {
        var loaded = 1
        var closed = false
        var failure: String? = null
        private val paging: SharedPaging = SharedPaging {
            failure?.let { error(it) }
            if (loaded < pages.size) add(pages[loaded++])
            loaded >= pages.size
        }
        init { add(pages.first()) }
        private fun add(page: List<MatrixMessage>): Unit = paging.update { addAll(0, page.map(SharedItem::of)) }
        /** As the SDK does after a gap in the sync. */
        fun startOver() {
            loaded = 1
            paging.update(restarted = true) { clear(); addAll(pages.first().map(SharedItem::of)) }
        }
        fun delete(id: String) = paging.update { replaceAll { if (it?.message?.id == id) null else it } }
        override val state: StateFlow<SharedContentState> get() = paging.state
        override suspend fun more(kind: SharedKind) = paging.more(kind)
        override fun close() { closed = true }
    }

    private fun holder(content: FakeContent) = SharedContentHolder(content.state.value).also { it.content = content }

    // What counts

    @Test
    fun eachMessageGoesUnderItsTab() {
        val state = SharedContentState.of(
            listOf(
                message("\$1", "See https://example.org/a and https://example.org/a, https://example.org/b"),
                message("\$2", kind = AttachmentKind.Image), message("\$3", kind = AttachmentKind.Video), message("\$4", kind = AttachmentKind.File),
                message("\$5", kind = AttachmentKind.Audio), message("\$6", kind = AttachmentKind.Voice), message("\$7", kind = AttachmentKind.Sticker),
                message("\$8", "Caption with https://example.org/c", AttachmentKind.Image), message("\$9", "Nothing here"),
                message("\$10", "https://matrix.to/#/@sam:example.org"),
            ),
            complete = true,
        )
        assertEquals("newest first", listOf("\$8", "\$3", "\$2"), state.photos.map { it.id })
        assertEquals("no voice messages", listOf("\$5", "\$4"), state.files.map { it.id })
        assertEquals("once each, no mentions", listOf("https://example.org/c", "https://example.org/a", "https://example.org/b"), state.links.map { it.url })
    }

    @Test
    fun deletedAndUnsentMessagesAreLeftOut() {
        assertNull(SharedItem.of(message("\$1", kind = AttachmentKind.Image).copy(deleted = true)))
        assertNull(SharedItem.of(message("t1", kind = AttachmentKind.Image).copy(status = DeliveryStatus.Sending)))
        assertNull(SharedItem.of(message("t1", "https://example.org").copy(status = DeliveryStatus.Failed)))
    }

    @Test
    fun theListFollowsEveryChangeOfTheTimeline() {
        val names = java.util.IdentityHashMap<TimelineItem, String>()
        fun item(name: String) = TimelineItem(NoHandle).also { names[it] = name }
        val list = mutableListOf<String?>()
        fun apply(diff: TimelineDiff): List<String?> = list.apply { applyDiff(diff) { names[it] } }.toList()
        assertEquals(listOf("a", "b"), apply(TimelineDiff.Append(listOf(item("a"), item("b")))))
        assertEquals(listOf("a", "b", "c"), apply(TimelineDiff.PushBack(item("c"))))
        assertEquals(listOf("z", "a", "b", "c"), apply(TimelineDiff.PushFront(item("z"))))
        assertEquals(listOf("z", "y", "a", "b", "c"), apply(TimelineDiff.Insert(1u, item("y"))))
        assertEquals("a deleted message is set to one without content", listOf("z", null, "a", "b", "c"), apply(TimelineDiff.Set(1u, TimelineItem(NoHandle))))
        assertEquals(listOf("z", "a", "b", "c"), apply(TimelineDiff.Remove(1u)))
        assertEquals(listOf("z", "a", "b"), apply(TimelineDiff.PopBack))
        assertEquals(listOf("a", "b"), apply(TimelineDiff.PopFront))
        assertEquals(listOf("a"), apply(TimelineDiff.Truncate(1u)))
        assertEquals(listOf("q"), apply(TimelineDiff.Reset(listOf(item("q")))))
        assertEquals(emptyList<String>(), apply(TimelineDiff.Clear))
    }

    // Looking further back

    @Test
    fun looksBackUntilThereIsAScreenful() = runBlocking {
        val content = FakeContent(List(20) { page -> List(10) { photo(page * 10 + it) } })
        content.more(SharedKind.Photos)
        assertEquals("three pages of ten for 24", 40, content.state.value.photos.size)
        assertFalse(content.state.value.complete)
        repeat(9) { content.more(SharedKind.Photos) }
        assertEquals(200, content.state.value.photos.size)
        assertTrue(content.state.value.complete)
    }

    @Test
    fun lookingBackIsOneAtATime() = runBlocking {
        // The grid, a tab switch and the card can all ask at once; each used to run its own
        // paginateBackwards loop over the same pages, publishing the whole list as it went.
        var active = 0
        var most = 0
        var pages = 0
        lateinit var paging: SharedPaging
        paging = SharedPaging {
            active++
            most = maxOf(most, active)
            delay(20)
            val first = pages * SharedPaging.SCREENFUL
            pages++
            paging.update { addAll((0 until SharedPaging.SCREENFUL).map { SharedItem.of(photo(first + it)) }) }
            active--
            false
        }
        coroutineScope { repeat(3) { launch { paging.more(SharedKind.Photos) } } }
        println("shared paging: 3 concurrent more() calls, most pages in flight at once=$most, pages=$pages")
        assertEquals("one paginateBackwards loop at a time", 1, most)
        assertEquals("each caller still gets its screenful", 3, pages)
        assertEquals(3 * SharedPaging.SCREENFUL, paging.state.value.photos.size)
    }

    @Test
    fun aListThatStartsOverIsLookedThroughAgain() = runBlocking {
        val content = FakeContent(listOf(listOf(message("\$t", "Hello")), listOf(photo(1))))
        content.more(SharedKind.Photos)
        assertTrue(content.state.value.complete)
        content.startOver()
        assertFalse(content.state.value.complete)
        assertEquals(0, content.state.value.photos.size)
        content.more(SharedKind.Photos)
        assertEquals(1, content.state.value.photos.size)
        assertTrue(content.state.value.complete)
    }

    @Test
    fun aListThatStartsOverOnScreenFillsAgain() {
        val content = FakeContent(listOf(listOf(message("\$t", "Hello")), listOf(photo(1))))
        showScreen(holder(content))
        compose.waitUntil(5_000) { content.state.value.complete && compose.onAllNodesWithContentDescription("Photo").fetchSemanticsNodes().size == 1 }
        content.startOver()
        compose.waitUntil(5_000) { content.state.value.complete && compose.onAllNodesWithContentDescription("Photo").fetchSemanticsNodes().size == 1 }
    }

    @Test
    fun givesUpForNowAfterManyMessagesWithNothing() = runBlocking {
        val content = FakeContent(List(30) { listOf(message("\$t$it", "Hello")) } + listOf(listOf(photo(1))))
        content.more(SharedKind.Photos)
        assertEquals(1 + SharedPaging.MAX_PAGES, content.loaded)
        assertFalse(content.state.value.complete)
        repeat(2) { content.more(SharedKind.Photos) }
        assertEquals(1, content.state.value.photos.size)
        assertTrue(content.state.value.complete)
    }

    @Test
    fun aFailedLookKeepsWhatWasFoundAndCanBeRepeated() = runBlocking {
        val content = FakeContent(listOf(listOf(photo(1)), listOf(photo(2))))
        content.failure = "No connection"
        assertEquals("No connection", runCatching { content.more(SharedKind.Photos) }.exceptionOrNull()?.message)
        assertEquals(listOf("\$p1"), content.state.value.photos.map { it.id })
        assertFalse(content.state.value.complete)
        content.failure = null
        content.more(SharedKind.Photos)
        assertEquals(listOf("\$p1", "\$p2"), content.state.value.photos.map { it.id })
    }

    // The screens

    private fun showScreen(holder: SharedContentHolder, dark: Boolean = false, fontScale: Float = 1f) = compose.setContent {
        SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { calls += "link:$uri" } },
            ) {
                // The holder is fed as rememberSharedContent does.
                val content = holder.content
                if (content != null) androidx.compose.runtime.LaunchedEffect(content) { content.state.collect { holder.state = it } }
                SharedContentScreen(holder, { it.senderName ?: "You" }, loadMedia, onOpen = { calls += "open:${it.id}" }, onShowInConversation = { calls += "show:${it.id}" }, onBack = { calls += "back" })
            }
        }
    }

    @Test
    fun olderPhotosLoadWhileScrolling() {
        val content = FakeContent(List(40) { page -> List(30) { photo(page * 30 + it) } })
        showScreen(holder(content))
        compose.waitForIdle()
        val atFirst = content.state.value.photos.size
        assertTrue("not everything at once: $atFirst", atFirst in 30..120)
        saveScreenshot(compose, "shared-photos")
        compose.onNodeWithTag(MEDIA_GRID_TAG).performScrollToIndex(atFirst - 1)
        compose.waitUntil(5_000) { content.state.value.photos.size > atFirst }
        val then = content.state.value.photos.size
        compose.onNodeWithTag(MEDIA_GRID_TAG).performScrollToIndex(then - 1)
        compose.waitUntil(5_000) { content.state.value.photos.size > then }
        compose.onAllNodesWithContentDescription("Photo").onFirst().performClick()
        assertEquals(1, calls.count { it.startsWith("open:") })
    }

    @Test
    fun aDeletedMessageDisappearsFromEveryTab() {
        val content = FakeContent(listOf(listOf(photo(1), message("\$f", kind = AttachmentKind.File, name = "Plan.pdf"), message("\$l", "https://example.org/x"), photo(2)), emptyList()))
        showScreen(holder(content))
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Photo").assertCountEquals(2)
        content.delete("\$p1")
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Photo").assertCountEquals(1)
        compose.onNodeWithText("Files").performClick()
        compose.onNodeWithText("Plan.pdf").assertIsDisplayed()
        content.delete("\$f")
        compose.waitForIdle()
        compose.onNodeWithText("Plan.pdf").assertDoesNotExist()
        compose.onNodeWithText("Files in this conversation appear here.").assertIsDisplayed()
        compose.onNodeWithText("Links").performClick()
        compose.onNodeWithText("example.org/x").assertIsDisplayed()
        content.delete("\$l")
        compose.waitForIdle()
        compose.onNodeWithText("Links in this conversation appear here.").assertIsDisplayed()
    }

    private val mixed get() = listOf(
        listOf(
            message("\$a", kind = AttachmentKind.Audio, name = "Interview, second part, recorded in the kitchen.mp3"), message("\$f", kind = AttachmentKind.File, name = "Itinerary.pdf"),
            message("\$l", "Two: https://example.org/tickets/2026/berlin-to-prague?class=2&seats=4 and https://matrix.org/"),
        ),
        emptyList(),
    )

    @Test
    fun filesAndLinksOpenAndLeadToTheirMessage() {
        showScreen(holder(FakeContent(mixed)))
        compose.onNodeWithText("Files").performClick()
        compose.onNodeWithText("Itinerary.pdf").performClick()
        saveScreenshot(compose, "shared-files")
        compose.onAllNodesWithContentDescription("Show in conversation").onFirst().performClick()
        compose.onNodeWithText("Links").performClick()
        compose.onNodeWithText("matrix.org").performClick()
        saveScreenshot(compose, "shared-links")
        compose.onAllNodesWithContentDescription("Show in conversation").onFirst().performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("open:\$f", "show:\$f", "link:https://matrix.org/", "show:\$l", "back"), calls)
    }

    @Test
    fun filesFitInDarkWithLargeText() {
        showScreen(holder(FakeContent(mixed)), dark = true, fontScale = 2f)
        compose.onNodeWithText("Files").performClick()
        compose.onNodeWithText("Itinerary.pdf").assertIsDisplayed()
        saveScreenshot(compose, "shared-files-dark-large")
    }

    @Test
    fun anEmptyConversationSaysSo() {
        showScreen(holder(FakeContent(listOf(emptyList(), emptyList()))))
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Photos and videos in this conversation appear here.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Photos and videos in this conversation appear here.").assertIsDisplayed()
    }

    @Test
    fun aLongStretchOfNothingAsksBeforeGoingOn() {
        val content = FakeContent(List(15) { listOf(message("\$t$it", "Hello")) } + listOf(listOf(photo(1))))
        showScreen(holder(content))
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Look further back").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1 + SharedPaging.MAX_PAGES, content.loaded)
        compose.onNodeWithText("Nothing in the newer messages.").assertIsDisplayed()
        compose.onNodeWithText("Look further back").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Photo").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("Look further back").assertDoesNotExist()
    }

    @Test
    fun withoutAConnectionItSaysSoAndTriesAgain() {
        val content = FakeContent(listOf(listOf(photo(1)), listOf(photo(2)))).apply { failure = "No connection" }
        showScreen(holder(content))
        compose.waitUntil(5_000) { compose.onAllNodesWithText("No connection").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithContentDescription("Photo").assertCountEquals(1)
        content.failure = null
        compose.onNodeWithText("Try again").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Photo").fetchSemanticsNodes().size == 2 }
        compose.onNodeWithText("Try again").assertDoesNotExist()
    }

    @Test
    fun theCardShowsTheNewestEightAndSeeAll() {
        val content = FakeContent(listOf(listOf(photo(1)), List(20) { photo(10 + it) }, emptyList()))
        val shared = holder(content)
        compose.setContent { SendTheme(ThemeChoice.Light) {
            androidx.compose.runtime.LaunchedEffect(Unit) { content.state.collect { shared.state = it } }
            Column { SharedContentCard(shared, loadMedia, onSeeAll = { calls += "all" }, onOpen = { calls += "open:${it.id}" }) }
        } }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Photo").assertCountEquals(8)
        saveScreenshot(compose, "shared-card")
        compose.onAllNodesWithContentDescription("Photo").onFirst().performClick()
        compose.onNodeWithText("See all").performClick()
        assertEquals(listOf("open:\$p1", "all"), calls)
    }

    @Test
    fun theCardOffersFilesAndLinksWithoutPhotosToo() {
        compose.setContent { SendTheme(ThemeChoice.Light) { SharedContentCard(SharedContentHolder(SharedContentState(emptyList(), true)), loadMedia, onSeeAll = { calls += "all" }, onOpen = {}) } }
        compose.onNodeWithText("No recent photos").assertIsDisplayed()
        compose.onNodeWithText("See all").performClick()
        assertEquals(listOf("all"), calls)
    }

    // Opening and closing it

    @Test
    fun itIsOpenOnlyWhileShownAndClosedEvenWhenLeftWhileOpening() {
        val opened = mutableListOf<FakeContent>()
        val gate = CompletableDeferred<Unit>()
        var wait = false
        var active by mutableStateOf(false)
        lateinit var shared: SharedContentHolder
        val open: suspend () -> SharedContent = { if (wait) gate.await(); FakeContent(listOf(listOf(photo(1), photo(2)), emptyList())).also { opened += it } }
        compose.setContent { shared = rememberSharedContent(active, listOf(photo(2)), open) }
        compose.runOnIdle { assertEquals(0, opened.size); active = true }
        compose.runOnIdle { assertEquals(2, shared.state.photos.size); active = false }
        compose.runOnIdle { assertTrue(opened.single().closed); assertNull(shared.content); wait = true; active = true }
        compose.runOnIdle { active = false }
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitUntil(5_000) { opened.size == 2 && opened.all { it.closed } }
    }

    @Test
    fun whenItCannotBeOpenedTheLoadedMessagesStayAndItCanBeTriedAgain() {
        var fail = true
        lateinit var shared: SharedContentHolder
        val open: suspend () -> SharedContent = { if (fail) error("Conversation is unavailable."); FakeContent(listOf(listOf(photo(1), photo(2)), emptyList())) }
        compose.setContent { SendTheme(ThemeChoice.Light) {
            shared = rememberSharedContent(true, listOf(photo(2)), open)
            SharedContentScreen(shared, { "" }, loadMedia, {}, {}, {})
        } }
        compose.onNodeWithText("Conversation is unavailable.").assertIsDisplayed()
        compose.onAllNodesWithContentDescription("Photo").assertCountEquals(1)
        fail = false
        compose.onNodeWithText("Try again").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Photo").fetchSemanticsNodes().size == 2 }
    }

    /** From the conversation's menu to a file under See all, and back at its message. */
    @Test
    fun showInConversationClosesDetailsAndLoadsUpToTheMessage() {
        val content = FakeContent(listOf(listOf(message("\$old", kind = AttachmentKind.File, name = "Old plan.pdf"), photo(1)), emptyList()))
        val details = ConversationDetailsActions(
            load = {
                RoomDetails(
                    roomId = "!a:example.org", name = "Maya", topic = null, avatarUrl = null, direct = true, encrypted = true, people = listOf(RoomPerson("@maya:example.org", "Maya", null)),
                    notifications = NotificationLevel.All, canInvite = false, canRename = false, canSetTopic = false, canSetAvatar = false, dmUserId = "@maya:example.org", dmIdentity = null,
                )
            },
            setNotifications = {}, invite = {}, rename = {}, setTopic = {}, setAvatar = {}, archive = {}, delete = {}, block = {}, message = {}, openShared = { content },
        )
        compose.setContent { SendTheme(ThemeChoice.Light) {
            ConversationScreen(
                title = "Maya", isDirect = true, draft = "", onDraft = {}, messages = listOf(message("\$1", "Hello")), onBack = {}, onSend = {}, onOlder = {}, onReact = { _, _ -> }, onCall = {},
                onSendAttachment = {}, onSendVoice = {}, loadMedia = loadMedia, uploading = false, error = "", decryptionActionLabel = null, onDecryptionAction = {},
                details = details, onLoadUntil = { calls += "until:$it" },
            )
        } }
        fun openAll() {
            compose.onNodeWithContentDescription("More options").performClick()
            compose.onNodeWithText("Details").performClick()
            compose.onNodeWithTag(DETAILS_LIST_TAG).performScrollToNode(hasText("Photos, files and links"))
            saveScreenshot(compose, "shared-details")
            compose.onNodeWithText("See all").performClick()
        }
        openAll()
        compose.onNodeWithText("Files").performClick()
        compose.onNodeWithText("Old plan.pdf").assertIsDisplayed()
        compose.onNodeWithContentDescription("Show in conversation").performClick()
        compose.waitForIdle()
        assertEquals(listOf("until:\$old"), calls)
        compose.onNodeWithText("Photos, files and links").assertDoesNotExist()
        assertTrue("closed with Details", content.closed)
    }
}
