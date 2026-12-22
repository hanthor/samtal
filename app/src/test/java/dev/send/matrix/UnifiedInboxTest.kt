package dev.send.matrix

import android.app.Application
import android.widget.FrameLayout
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeUp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every account in one list: what is merged, whose it stays, and how it shows. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class UnifiedInboxTest {
    @get:Rule val compose = createComposeRule()

    private fun room(id: String, name: String, at: Long?, unread: Int = 0, dm: String? = null, pinned: Boolean = false, archived: Boolean = false) =
        MatrixRoom(id, name, encrypted = true, direct = dm != null, lastMessage = "Hello", lastTimestampMillis = at, unreadCount = unread, dmUserId = dm, pinned = pinned, archived = archived)

    // --- What is merged

    @Test
    fun conversationsOfAllAccountsAreOneListByTime() {
        val merged = mergeInboxes(
            listOf(
                AccountInbox(FIRST_ACCOUNT, listOf(room("!a", "A", 50), room("!empty", "No messages yet", null), room("!b", "B", 10))),
                AccountInbox(WORK, listOf(room("!c", "C", 60), room("!a", "A", 40))),
            ),
        )
        // The same room in two accounts is two conversations.
        assertEquals(listOf("$WORK|!c", "!a", "!empty", "$WORK|!a", "!b"), merged.rooms.map { it.id })
    }

    @Test
    fun whatEachAccountMarkedStaysItsOwn() {
        val maya = "@maya:x"
        val merged = mergeInboxes(
            listOf(
                AccountInbox(
                    FIRST_ACCOUNT, listOf(room("!dm", "Maya", 1, dm = maya), room("!g", "Group", 2)), blocked = setOf(maya), muted = setOf("!g"), starred = setOf("!g"),
                    trashed = mapOf("!g" to TrashEntry(1, false)), drafts = mapOf("!g" to "mine"), settings = mapOf("!g" to ChatSettings()),
                    requests = listOf(request("!r1", maya), request("!r2", "@sam:x")),
                ),
                AccountInbox(WORK, listOf(room("!dm", "Maya", 1, dm = maya), room("!g", "Group", 2)), requests = listOf(request("!r1", maya))),
            ),
        )
        assertEquals("blocked by one account only", listOf("$WORK|!dm"), merged.rooms.filter { it.dmUserId == maya }.map { it.id })
        assertEquals(setOf("!g"), merged.muted)
        assertEquals(setOf("!g"), merged.starred)
        assertEquals(setOf("!g"), merged.trashed.keys)
        assertEquals(setOf("!g"), merged.settings.keys)
        assertEquals(mapOf("!g" to "mine"), merged.drafts)
        assertEquals(listOf("!r2", "$WORK|!r1"), merged.requests.map { it.roomId })
        assertEquals("known to the account that is invited", setOf("$WORK|!r1"), merged.knownRequests)
    }

    @Test
    fun nothingMergesToNothing() {
        assertTrue(mergeInboxes(emptyList()).rooms.isEmpty())
        assertTrue(mergeInboxes(listOf(AccountInbox(FIRST_ACCOUNT), AccountInbox(WORK))).rooms.isEmpty())
    }

    private fun request(roomId: String, from: String) = MessageRequest(roomId, "Someone", direct = true, encrypted = true, inviterId = from, inviterName = from)

    private fun fullHouse() = listOf(FIRST_ACCOUNT, WORK).mapIndexed { n, account ->
        AccountInbox(account, List(500) { i -> room("!$i:x", "Room $i of ${n + 1}", 1_000_000L - i * 2 - n, unread = i % 3) }, muted = List(100) { "!$it:x" }.toSet())
    }

    @Test
    fun aThousandConversationsMergeWithinAFrameOrTwo() {
        val accounts = fullHouse()
        repeat(20) { mergeInboxes(accounts) }
        val millis = List(21) { val start = System.nanoTime(); mergeInboxes(accounts); (System.nanoTime() - start) / 1e6 }.sorted()[10]
        val merged = mergeInboxes(accounts).rooms
        assertEquals(1_000, merged.map { it.id }.toSet().size)
        assertEquals(merged.map { it.lastTimestampMillis }, merged.map { it.lastTimestampMillis }.sortedByDescending { it })
        // Off the main thread; the bound is generous for a busy build machine.
        assertTrue("took $millis ms", millis < 50)
    }

    // --- What is done to it

    private val done = mutableListOf<String>()
    private val operations = object : InboxOperations<String> {
        override suspend fun archive(account: String, ids: List<String>, on: Boolean) { done += "$account archive $ids $on" }
        override suspend fun pin(account: String, ids: List<String>, on: Boolean) { done += "$account pin $ids $on" }
        override suspend fun unread(account: String, ids: List<String>, on: Boolean) { done += "$account unread $ids $on" }
        override suspend fun mute(account: String, ids: List<String>, on: Boolean) { done += "$account mute $ids $on" }
        override suspend fun muteUntil(account: String, ids: List<String>, untilMillis: Long?) { done += "$account mute for $ids $untilMillis" }
        override suspend fun snooze(account: String, ids: List<String>, choice: SnoozeFor?) { done += "$account snooze $ids ${choice?.untilMillis}" }
        override suspend fun label(account: String, ids: List<String>, add: Set<String>, remove: Set<String>) { done += "$account label $ids $add $remove" }
        override suspend fun dismissNudge(account: String, room: MatrixRoom) { done += "$account dismiss ${room.id}" }
        override suspend fun trash(account: String, ids: List<String>) = error("Offline")
        override suspend fun block(account: String, userId: String) { done += "$account block $userId" }
        override suspend fun report(account: String, id: String, userId: String) { done += "$account report $id $userId" }
    }
    private val failures = mutableListOf<String>()
    private val own = ConversationListActions(
        setArchived = { rooms, on -> done += "own archive ${rooms.map { it.id }} $on" },
        setPinned = { rooms, on -> done += "own pin ${rooms.map { it.id }} $on" },
        setUnread = { rooms, on -> done += "own unread ${rooms.map { it.id }} $on" },
        setMuted = { rooms, on -> done += "own mute ${rooms.map { it.id }} $on" },
        delete = { rooms -> done += "own trash ${rooms.map { it.id }}" },
        block = { done += "own block $it" },
        reportSpam = { done += "own report ${it.id}" },
        setMutedUntil = { rooms, until -> done += "own mute for ${rooms.map { it.id }} $until" },
        snooze = { rooms, choice -> done += "own snooze ${rooms.map { it.id }} ${choice?.untilMillis}" },
        labels = LabelActions(set = { rooms, add, remove -> done += "own label ${rooms.map { it.id }} $add $remove" }, change = { _, _ -> }, rename = { _, _ -> }, delete = {}),
        dismissNudge = { done += "own dismiss ${it.id}" },
    )
    private val actions = unifiedListActions(FIRST_ACCOUNT, own, account = { it }, operations) { failure, action ->
        runBlocking { try { action() } catch (_: IllegalStateException) { failures += failure } }
    }

    @Test
    fun eachAccountIsToldOnlyItsOwn() {
        val picked = listOf(room("!a", "A", 1), room("$WORK|!a", "A", 1), room("$WORK|!b", "B", 1))
        fun did(action: () -> Unit): List<String> { done.clear(); action(); return done.toList() }
        assertEquals(listOf("own archive [!a] true", "$WORK archive [!a, !b] true"), did { actions.setArchived(picked, true) })
        assertEquals(listOf("own pin [!a] true", "$WORK pin [!a, !b] true"), did { actions.setPinned(picked, true) })
        assertEquals(listOf("own unread [!a] false", "$WORK unread [!a, !b] false"), did { actions.setUnread(picked, false) })
        assertEquals(listOf("own mute [!a] true", "$WORK mute [!a, !b] true"), did { actions.setMuted(picked, true) })
        assertEquals(listOf("own snooze [!a] 5", "$WORK snooze [!a, !b] 5"), did { actions.snooze(picked, SnoozeFor(5)) })
        assertEquals(listOf("own snooze [!a] null", "$WORK snooze [!a, !b] null"), did { actions.snooze(picked, null) })
        assertEquals(listOf("own mute for [!a] 5", "$WORK mute for [!a, !b] 5"), did { actions.setMutedUntil(picked, 5) })
        assertEquals(listOf("own label [!a] [u.Work] []", "$WORK label [!a, !b] [u.Work] []"), did { actions.labels!!.set(picked, setOf("u.Work"), emptySet()) })
        assertEquals(listOf("$WORK dismiss !a"), did { actions.dismissNudge(picked[1]) })
        assertEquals(listOf("own dismiss !a"), did { actions.dismissNudge(picked[0]) })
        assertEquals(listOf("$WORK block @maya:x"), did { actions.blockIn!!(picked[1], "@maya:x") })
        assertEquals(listOf("own block @maya:x"), did { actions.blockIn!!(picked[0], "@maya:x") })
        val dm = room("$WORK|!dm", "Maya", 1, dm = "@maya:x")
        assertEquals(listOf("$WORK report !dm @maya:x"), did { actions.reportSpam(dm) })
        assertEquals("nobody to report in a group", emptyList<String>(), did { actions.reportSpam(picked[1]) })
        assertTrue(failures.isEmpty())
        // One account can't: it is said, and the other's is done all the same.
        assertEquals(listOf("own trash [!a]"), did { actions.delete(picked) })
        assertEquals(listOf("Conversation could not be deleted."), failures)
    }

    // --- What is found in it

    private class FakeSearch(private val pages: List<List<MessageHit>>, private val fails: Boolean = false) : MessageSearch {
        override val state = MutableStateFlow(MessageSearchState())
        var closed = false
        private var loaded = 0
        override suspend fun query(text: String) {
            check(!fails) { "No index" }
            loaded = 0
            state.value = MessageSearchState()
            if (text.isNotBlank()) more()
        }
        override suspend fun more() {
            if (loaded == pages.size) return
            val page = pages[loaded++]
            state.update { MessageSearchState(it.hits + page, complete = loaded == pages.size) }
        }
        override fun close() { closed = true }
    }

    private fun hit(id: String, at: Long) = MessageHit("!r", id, "Maya", "text $id", at)
    private fun MessageSearch.await(vararg ids: String) = runBlocking { withTimeout(5_000) { state.first { found -> found.hits.map { it.eventId } == ids.toList() } } }

    @Test
    fun aSearchLooksThroughEveryAccountInOrder() = runBlocking {
        val mine = FakeSearch(listOf(listOf(hit("a9", 9), hit("a7", 7)), listOf(hit("a5", 5), hit("a1", 1))))
        val theirs = FakeSearch(listOf(listOf(hit("b8", 8), hit("b2", 2)), listOf(hit("b0", 0))))
        val search = UnifiedMessageSearch(linkedMapOf(FIRST_ACCOUNT to mine, WORK to theirs))
        search.query("text")
        // b2 waits: this account may have something newer on its next page.
        val first = search.await("a9", "b8", "a7")
        assertEquals(listOf("!r", "$WORK|!r", "!r"), first.hits.map { it.roomId })
        assertFalse(first.complete)
        search.more()
        search.await("a9", "b8", "a7", "a5", "b2")
        search.more()
        assertTrue(search.await("a9", "b8", "a7", "a5", "b2", "a1", "b0").complete)
        search.query("")
        assertTrue(search.await().hits.isEmpty())
        search.close()
        assertTrue(mine.closed && theirs.closed)
    }

    @Test
    fun oneAccountThatCantBeSearchedDoesntStopTheOther() = runBlocking {
        val good = FakeSearch(listOf(listOf(hit("a", 1))))
        val opened = UnifiedMessageSearch.open(linkedMapOf(WORK to { error("Signed out") }, FIRST_ACCOUNT to { good }))
        opened.query("text")
        opened.await("a")
        opened.close()
        val mixed = UnifiedMessageSearch(linkedMapOf(FIRST_ACCOUNT to FakeSearch(listOf(listOf(hit("a", 1)))), WORK to FakeSearch(emptyList(), fails = true)))
        mixed.query("text")
        mixed.await("a")
        mixed.close()
        assertThrows(IllegalStateException::class.java) { runBlocking { UnifiedMessageSearch.open(mapOf(WORK to { error("Signed out") })) } }
        Unit
    }

    // --- The widget

    @Test
    fun theWidgetHoldsEveryAccountsNewest() {
        val app = RuntimeEnvironment.getApplication()
        val mine = widgetConversations(listOf(room("!a", "A", 50), room("!p", "Pinned", 1, pinned = true)), emptySet(), emptySet())
        val theirs = widgetConversations(listOf(room("!a", "A", 60, unread = 2)), emptySet(), emptySet())
        val rows = mergeWidgetRows(mapOf(FIRST_ACCOUNT to parseWidget(widgetJson(mine)), WORK to parseWidget(widgetJson(theirs))))
        assertEquals(listOf(FIRST_ACCOUNT to "!p", WORK to "!a", FIRST_ACCOUNT to "!a"), rows.map { it.accountId to it.roomId })
        assertEquals(12, mergeWidgetRows(fullHouse().associate { it.accountId to widgetConversations(it.rooms, emptySet(), emptySet()) }).size)
        assertTrue(mergeWidgetRows(emptyMap()).isEmpty())
        // Drawn without a crash, whichever account the widget itself follows.
        widgetRow(app, rows[1]).apply(app, FrameLayout(app))
    }

    @Test
    fun theChoiceOfOneListIsKept() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue("one list until an account is picked", AccountRegistry(app).unified.value)
        AccountRegistry(app).setUnified(false)
        assertFalse(AccountRegistry(app).unified.value)
        AccountRegistry(app).setUnified(true)
        assertTrue(AccountRegistry(app).unified.value)
    }

    // --- How it shows

    private val alice = AccountEntry(FIRST_ACCOUNT, "@alice:example.org", "Alice Moreau", unread = 2)
    private val work = AccountEntry(WORK, "@a.moreau:work.example.com", "Alice at work", unread = 3)
    private val calls = mutableListOf<String>()
    private var unified by mutableStateOf(true)
    private var current by mutableStateOf(FIRST_ACCOUNT)

    private fun show(dark: Boolean = false, content: @Composable () -> Unit) = compose.setContent {
        val choice = AccountChoice(
            listOf(alice, work), current, onPick = { calls += "pick $it"; current = it }, onAdd = {}, unified = unified,
            onAll = { calls += "all"; unified = true }, onOnly = { calls += "only $it"; unified = false; current = it },
        )
        SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) {
            CompositionLocalProvider(LocalAccountChoice provides choice, LocalRowAccounts provides choice.takeIf { unified }, content = content)
        }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        saveScreenshot(compose, name)
    }

    @Composable
    private fun Inbox(rooms: List<MatrixRoom>, requests: List<MessageRequest> = emptyList(), newChat: Boolean = false, search: (suspend () -> MessageSearch)? = null) = HomeScreen(
        rooms = rooms, messageRequests = requests, onOpen = { calls += "open ${it.id}" }, error = "", notice = "", creatingDirectRoom = false,
        onCreateDirectRoom = { calls += "create $it" }, onCreateGroup = { _, _ -> }, onAccount = {}, onVerifyDevice = null, newChatRequested = newChat,
        listActions = actions, starredRoomIds = setOf("$WORK|!2"), openMessageSearch = search,
        onOpenMessage = { room, hit -> calls += "message ${room.id} ${hit.eventId}" },
    )

    private val few = listOf(
        room("$WORK|!1", "Release planning", System.currentTimeMillis() - 60_000, unread = 3), room("!1", "Maya", System.currentTimeMillis() - 600_000, dm = "@maya:x"),
        room("$WORK|!2", "Maya", System.currentTimeMillis() - 7_200_000, dm = "@maya:x"), room("!3", "Climbing", System.currentTimeMillis() - 90_000_000, unread = 1),
    )

    @Test
    fun rowsSayWhichAccountTheyAreIn() {
        show { Inbox(few) }
        shot("unified-list")
        compose.onNode(hasText("Release planning") and hasContentDescription("In Alice at work")).assertIsDisplayed()
        compose.onNode(hasText("Climbing") and hasContentDescription("In Alice Moreau")).assertIsDisplayed()
        assertEquals("the same person in two accounts", 2, compose.onAllNodesWithText("Maya").fetchSemanticsNodes().size)
        compose.onNodeWithText("Release planning").performClick()
        assertEquals(listOf("open $WORK|!1"), calls)
        assertEquals("All accounts", compose.onNodeWithContentDescription("Account").fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    }

    @Test
    @Config(fontScale = 2f)
    fun rowsFitLargeTextInTheDark() {
        show(dark = true) { Inbox(few) }
        shot("unified-list-large-dark")
        compose.onNodeWithText("Release planning").assertIsDisplayed()
    }

    @Test
    fun rowsOfSeveralAccountsAreArchivedTogether() {
        show { Inbox(few) }
        compose.onNodeWithText("Release planning").performTouchInput { longClick() }
        compose.onNodeWithText("Climbing").performClick()
        compose.onNodeWithContentDescription("Archive").performClick()
        compose.waitForIdle()
        assertEquals(setOf("own archive [!3] true", "$WORK archive [!1] true"), done.toSet())
    }

    @Test
    fun filtersAndSearchReachEveryAccount() {
        val found = FakeSearch(listOf(listOf(MessageHit("!3", "\$old", "Sam", "Hello there", 5))))
        val theirs = FakeSearch(listOf(listOf(MessageHit("!1", "\$new", "Lena", "Hello team", 9))))
        show { Inbox(few, search = { UnifiedMessageSearch(linkedMapOf(FIRST_ACCOUNT to found, WORK to theirs)) }) }
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNodeWithText("Unread").performClick()
        compose.onNodeWithText("Release planning").assertIsDisplayed()
        compose.onNodeWithText("Climbing").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Maya").fetchSemanticsNodes().size)
        compose.onNodeWithText("Starred").performClick()
        compose.onNode(hasText("Maya") and hasContentDescription("In Alice at work")).assertIsDisplayed()
        compose.onNodeWithText("Starred").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Hello")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Lena: Hello team").fetchSemanticsNodes().isNotEmpty() }
        shot("unified-search")
        compose.onNodeWithText("Lena: Hello team").performClick()
        assertEquals("message $WORK|!1 \$new", calls.last())
    }

    @Test
    fun wordsInALockedConversationAreNotFound() {
        val room = room("!1", "Maya", 9, dm = "@maya:x")
        // The same room in both accounts, locked in the first; each one's index has the message.
        val merged = mergeInboxes(listOf(AccountInbox(FIRST_ACCOUNT, listOf(room)), AccountInbox(WORK, listOf(room))), lockedRooms = setOf("!1"))
        val searches = listOf("Locked words", "Open words").map { FakeSearch(listOf(listOf(MessageHit("!1", "\$1", "Maya", it, 5)))) }
        show { Inbox(merged.rooms, search = { UnifiedMessageSearch(linkedMapOf(FIRST_ACCOUNT to searches[0], WORK to searches[1])) }) }
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("words")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Open words", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, searches.sumOf { it.state.value.hits.size })
        assertEquals(0, compose.onAllNodesWithText("Locked words", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun aThousandRowsScrollInOrder() {
        val rooms = mergeInboxes(fullHouse()).rooms
        show { Inbox(rooms) }
        compose.onNodeWithText("Room 0 of 1").assertIsDisplayed()
        for (index in listOf(250, 999, 0)) {
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
            compose.onNodeWithText(rooms[index].name).assertIsDisplayed()
            // Only what fits is there, however long the list.
            assertTrue(compose.onAllNodesWithText("Room ", substring = true).fetchSemanticsNodes().size < 40)
        }
    }

    @Test
    fun aNewChatAsksForTheAccountInTheOneList() {
        show { Inbox(few, newChat = true) }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("@bob:example.org")
        shot("unified-new-chat")
        compose.onNodeWithTag("account-picker").assertTextContains("Choose an account")
        compose.onNodeWithText("Create").assertIsNotEnabled()
        compose.onNodeWithText("Create group").assertIsNotEnabled()
        compose.onNodeWithTag("account-picker").performClick()
        compose.onNodeWithText("@alice:example.org").performClick()
        compose.onNodeWithText("Create").assertIsEnabled().performClick()
        assertEquals("create @bob:example.org", calls.last())
    }

    @Test
    fun aChatStartedFromAnotherAccountIsNotAskedAgain() {
        compose.setContent {
            val choice = AccountChoice(listOf(alice, work), WORK, onPick = {}, onAdd = {}, unified = true, takeTyped = { "@bob:example.org" })
            SendTheme { CompositionLocalProvider(LocalAccountChoice provides choice, LocalRowAccounts provides choice) { Inbox(few, newChat = true) } }
        }
        compose.onNodeWithTag("account-picker").assertTextContains("Alice at work")
        compose.onNodeWithText("Create").assertIsEnabled()
    }

    @Test
    fun theAccountPageTurnsTheOneListOnAndOff() {
        show { AccountSheet(userId = "@alice:example.org", securitySummary = "", onSecurity = {}, onSignOut = {}, onDismiss = {}, onSettings = {}, profile = OwnProfile("Alice Moreau", null)) }
        shot("unified-account-page")
        compose.onNodeWithText("All accounts").assertIsSelected()
        compose.onNodeWithText("Alice at work").performClick()
        compose.waitForIdle()
        assertFalse(unified)
        shot("unified-account-page-off")
        compose.onNodeWithContentDescription("5 unread conversations", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("All accounts").performClick()
        assertEquals(listOf("only $WORK", "all"), calls)
    }

    @Test
    fun swipingThePictureLeavesTheOneList() {
        show { Inbox(few) }
        compose.onNodeWithContentDescription("Account").performTouchInput { swipeUp() }
        compose.waitForIdle()
        assertEquals(listOf("only $FIRST_ACCOUNT"), calls)
    }

    @Test
    fun aRequestSaysWhoIsInvited() {
        show { MessageRequestsScreen(listOf(request("$WORK|!r", "@sam:x")), emptySet(), MessageRequestActions({ calls += it.roomId }, {}, { _, _ -> }), onBack = {}) }
        shot("unified-requests")
        compose.onNodeWithText("To Alice at work").assertIsDisplayed()
        compose.onNodeWithText("Accept").performClick()
        assertEquals(listOf("$WORK|!r"), calls)
    }

    @Test
    fun aConversationSaysWhoWrites() {
        current = WORK
        show {
            ConversationScreen(title = "Release planning", isDirect = false, draft = "", onDraft = {}, messages = emptyList(), onBack = {}, onSend = {}, onCall = {}, decryptionActionLabel = null, onDecryptionAction = {}, onOlder = {}, onReact = { _, _ -> }, onSendAttachment = {}, onSendVoice = {}, loadMedia = { _, _ -> java.io.File("") }, uploading = false, error = "")
        }
        shot("unified-conversation")
        compose.onNodeWithText("From Alice at work").assertIsDisplayed()
    }

    // --- What waits while another account shows

    @Test
    fun switchingKeepsWhatWasTypedAndWhereItWasScrolled() {
        var shown by mutableStateOf("a")
        var known by mutableStateOf(setOf("a", "b"))
        compose.setContent {
            SendTheme {
                KeptPerAccount(shown, known) {
                    var typed by rememberSaveable { mutableStateOf("") }
                    androidx.compose.foundation.layout.Column {
                        TextField(typed, { typed = it })
                        val list = rememberTopAnchoredListState("0")
                        androidx.compose.foundation.lazy.LazyColumn(state = list) { items(100) { Text("$shown row $it") } }
                    }
                }
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput("not sent yet")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(60)
        compose.runOnIdle { shown = "b" }
        compose.onNodeWithText("b row 0").assertIsDisplayed()
        assertEquals("the other account sees nothing of it", 0, compose.onAllNodesWithText("not sent yet").fetchSemanticsNodes().size)
        compose.runOnIdle { shown = "a" }
        compose.onNodeWithText("a row 60").assertIsDisplayed()
        compose.onNodeWithText("not sent yet").assertIsDisplayed()
        // Signed out: nothing of it comes back.
        compose.runOnIdle { shown = "b" }
        compose.runOnIdle { known = setOf("b") }
        compose.runOnIdle { known = setOf("a", "b") }
        compose.runOnIdle { shown = "a" }
        compose.onNodeWithText("a row 0").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("not sent yet").fetchSemanticsNodes().size)
    }

    @Test
    fun theOneListStaysPutWhileTheWindowChangesAccount() {
        var shown by mutableStateOf("a")
        compose.setContent {
            SendTheme {
                val scroll = rememberLazyListState()
                KeptPerAccount(shown, setOf("a", "b")) {
                    Surface {
                        val list = rememberTopAnchoredListState("0", kept = scroll)
                        androidx.compose.foundation.lazy.LazyColumn(state = list) { items(100) { Text("row $it") } }
                    }
                }
            }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(60)
        compose.runOnIdle { shown = "b" }
        compose.onNodeWithText("row 60").assertIsDisplayed()
    }

    private companion object {
        const val WORK = "0123456789ab"
    }
}
