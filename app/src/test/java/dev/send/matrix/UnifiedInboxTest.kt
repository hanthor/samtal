package dev.send.matrix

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
import androidx.compose.ui.test.onAllNodesWithTag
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
import kotlinx.coroutines.flow.flowOf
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
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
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
    fun aBridgedAccountsConversationsWithoutATimeComeAfterAllOthers() {
        val bridged = listOf(room("!alder", "Alder", null), room("!b", "B", 50), room("!birch", "Birch", null)).map { it.copy(bridgedAccount = true) }
        val merged = mergeInboxes(listOf(AccountInbox(FIRST_ACCOUNT, bridged), AccountInbox(WORK, listOf(room("!c", "C", 60), room("!d", "D", 10)))))
        assertEquals(listOf("$WORK|!c", "!b", "$WORK|!d", "!alder", "!birch"), merged.rooms.map { it.id })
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
    fun mergingKeepsTheFirstAccountsConversationsAsTheyAre() {
        val mine = room("!a", "A", 50)
        val merged = mergeInboxes(listOf(AccountInbox(FIRST_ACCOUNT, listOf(mine)), AccountInbox(WORK, listOf(room("!b", "B", 60)))))
        // Its ID needs no account in front of it, so the conversation itself stands in the one list and
        // nothing downstream has to compare it field by field to know it is the same.
        assertTrue(merged.rooms[1] === mine)
        assertEquals(listOf("$WORK|!b", "!a"), merged.rooms.map { it.id })
        // No room of two accounts: one row each already, the same list.
        assertTrue(oneRowPerRoom(merged.rooms) === merged.rooms)
    }

    @Test
    fun aListThatIsNotNewestFirstStillMergesByTime() {
        // A message still being sent stands first in its account's list whatever its time, and a bridged
        // conversation without a time stands before dated ones: neither list is newest first.
        val sending = room("!sending", "Sending", 10).copy(lastMessageSending = true)
        val bridged = listOf(room("!alder", "Alder", null), room("!b", "B", 50)).map { it.copy(bridgedAccount = true) }
        val merged = mergeInboxes(
            listOf(
                AccountInbox(FIRST_ACCOUNT, listOf(sending, room("!a", "A", 50))),
                AccountInbox(WORK, bridged + room("!c", "C", 60)),
            ),
        )
        assertEquals(listOf("$WORK|!c", "!a", "$WORK|!b", "!sending", "$WORK|!alder"), merged.rooms.map { it.id })
    }

    @Test
    fun nothingMergesToNothing() {
        assertTrue(mergeInboxes(emptyList()).rooms.isEmpty())
        assertTrue(mergeInboxes(listOf(AccountInbox(FIRST_ACCOUNT), AccountInbox(WORK))).rooms.isEmpty())
    }

    private fun request(roomId: String, from: String) = MessageRequest(roomId, "Someone", direct = true, encrypted = true, inviterId = from, inviterName = from)

    private fun fullHouse() = listOf(FIRST_ACCOUNT, WORK).mapIndexed { n, account ->
        AccountInbox(account, List(500) { i -> room("!$i-$n:x", "Room $i of ${n + 1}", 1_000_000L - i * 2 - n, unread = i % 3) }, muted = List(100) { "!$it-$n:x" }.toSet())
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

    // --- One row for a room that several accounts are in

    @Test
    fun aRoomOfSeveralAccountsIsOneRow() {
        val mine = room("!a", "Support", 50, unread = 2).copy(lastMessage = "Hi", labels = setOf("u.Work"))
        val works = room("$WORK|!a", "Support", 60, unread = 3, pinned = true).copy(lastMessage = "You: Hello", lastMessageOwn = true)
        val rows = oneRowPerRoom(listOf(works, room("$WORK|!b", "Maya", 55, dm = "@maya:x"), mine, room("!c", "Maya", 10, dm = "@maya:x")))
        assertEquals("in the place of the first; one person in two rooms stays two", listOf("!a", "$WORK|!b", "!c"), rows.map { it.id })
        val row = rows.first()
        assertEquals(listOf("You: Hello", 60L, 2, true, setOf("u.Work")), listOf(row.lastMessage, row.lastTimestampMillis, row.unreadCount, row.pinned, row.labels))
        assertEquals(listOf("$WORK|!a"), row.alsoIn.map { it.id })
        assertEquals("read in one account is read", false, oneRowPerRoom(listOf(works, mine.copy(unreadCount = 0))).single().isUnread)
        assertTrue(oneRowPerRoom(listOf(works, mine.copy(unreadCount = 0, markedUnread = true))).single().isUnread)
        // Muted only where nobody is told any more.
        assertFalse(row.allIn(setOf("!a")))
        assertTrue(row.allIn(setOf("!a", "$WORK|!a")))
    }

    @Test
    fun theRowOpensWhereItIsWrittenFrom() {
        val both = listOf(room("$WORK|!a", "Support", 60), room("!a", "Support", 50))
        fun opens(rooms: List<MatrixRoom> = both, sendAs: Map<String, String> = emptyMap(), open: String? = null) = oneRowPerRoom(rooms, sendAs, open).single().id
        assertEquals("!a", opens())
        assertEquals("$WORK|!a", opens(sendAs = mapOf("!a" to WORK)))
        assertEquals("a signed-out account", "!a", opens(sendAs = mapOf("!a" to "gone")))
        val drafted = withDrafts(both, mapOf("!a" to "Well"), openRoomId = "")
        assertEquals("!a", opens(drafted, sendAs = mapOf("!a" to WORK)))
        assertEquals("Draft: Well", oneRowPerRoom(drafted).single().lastMessage)
        assertEquals("$WORK|!a", opens(drafted, open = "$WORK|!a"))
    }

    @Test
    fun whatIsDoneToTheRowIsDoneInEachAccount() {
        val row = oneRowPerRoom(listOf(room("!a", "A", 1), room("$WORK|!a", "A", 1)))
        done.clear()
        actions.setArchived(row, true)
        actions.dismissNudge(row.single())
        assertEquals(listOf("own archive [!a] true", "$WORK archive [!a] true", "own dismiss !a", "$WORK dismiss !a"), done)
        // A person is blocked by the account that was asked.
        done.clear()
        actions.blockIn!!(row.single(), "@maya:x")
        actions.reportSpam(row.single().copy(dmUserId = "@maya:x"))
        assertEquals(1, done.count { "block" in it })
        assertTrue(done.none { it.startsWith(WORK) })
    }

    @Test
    fun oneRowShowsBothAccounts() {
        show { Inbox(listOf(room("$WORK|!s", "Support team", System.currentTimeMillis() - 60_000, unread = 1), room("!s", "Support team", System.currentTimeMillis() - 60_000, unread = 1), room("!3", "Climbing", System.currentTimeMillis() - 90_000_000))) }
        shot("unified-one-row")
        compose.onNode(hasText("Support team") and hasContentDescription("In Alice Moreau and Alice at work")).performClick()
        assertEquals(listOf("open !s"), calls)
    }

    @Test
    fun theSenderKeepsTheAccountChosenLast() {
        val settings = SendSettings.get(RuntimeEnvironment.getApplication())
        settings.setSendAs("!a", WORK)
        settings.setSendAs("!b", FIRST_ACCOUNT)
        settings.forgetSender(WORK)
        assertEquals(mapOf("!b" to FIRST_ACCOUNT), settings.sendAs.value)
        settings.forgetSender(FIRST_ACCOUNT)
        assertTrue(settings.sendAs.value.isEmpty())
    }

    @Composable
    private fun Chat(draft: String = "", senders: SenderChoice?) = ConversationScreen(
        title = "Support team", isDirect = false, draft = draft, onDraft = {}, messages = emptyList(), onBack = {}, onSend = {}, onCall = {}, decryptionActionLabel = null, onDecryptionAction = {},
        onOlder = {}, onReact = { _, _ -> }, onSendAttachment = {}, onSendVoice = {}, loadMedia = { _, _ -> java.io.File("") }, uploading = false, error = "", senders = senders,
    )

    @Test
    fun theComposerChangesWhoWrites() {
        show { Chat("Half a sentence", SenderChoice(listOf(FIRST_ACCOUNT, WORK)) { id, typed -> calls += "as $id: $typed" }) }
        shot("composer-sender")
        val button = compose.onNodeWithContentDescription("Send as Alice Moreau. Change account")
        button.performClick()
        shot("composer-sender-menu")
        // The one that writes already changes nothing.
        compose.onNodeWithText("Alice Moreau").performClick()
        assertTrue(calls.isEmpty())
        button.performClick()
        compose.onNodeWithText("Alice at work").performClick()
        assertEquals(listOf("as $WORK: Half a sentence"), calls)
    }

    @Test
    fun aRoomOfOneAccountHasNoSenderToChoose() {
        show { Chat(senders = SenderChoice(listOf(FIRST_ACCOUNT)) { _, _ -> }) }
        compose.onNodeWithContentDescription("Send as Alice Moreau. Change account").assertDoesNotExist()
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
        assertEquals(listOf(FIRST_ACCOUNT to "!p", FIRST_ACCOUNT to "!a"), rows.map { it.accountId to it.roomId })
        // Both are in it: read in one, it is read. It opens where it was written from last.
        assertEquals(0, rows[1].unread)
        assertEquals(WORK, mergeWidgetRows(mapOf(FIRST_ACCOUNT to mine, WORK to theirs), sendAs = mapOf("!a" to WORK))[1].accountId)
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
    private fun Inbox(rooms: List<MatrixRoom>, requests: List<MessageRequest> = emptyList(), newChat: Boolean = false, search: (suspend () -> MessageSearch)? = null, people: PeopleSource? = null) = HomeScreen(
        people = people,
        rooms = rooms, messageRequests = requests, onOpen = { calls += "open ${it.id}" }, error = "", notice = "", creatingDirectRoom = false,
        onCreateDirectRoom = { id, account -> calls += "create $id" + (account?.let { " from $it" }.orEmpty()) }, onCreateGroup = { _, _, _ -> }, onAccount = {}, onVerifyDevice = null, newChatRequested = newChat,
        listActions = actions, starredRoomIds = setOf("$WORK|!2"), openMessageSearch = search,
        onOpenMessage = { room, hit -> calls += "message ${room.id} ${hit.eventId}" },
    )

    private val few = listOf(
        room("$WORK|!r", "Release planning", System.currentTimeMillis() - 60_000, unread = 3), room("!1", "Maya", System.currentTimeMillis() - 600_000, dm = "@maya:x"),
        room("$WORK|!2", "Maya", System.currentTimeMillis() - 7_200_000, dm = "@maya:x"), room("!3", "Climbing", System.currentTimeMillis() - 90_000_000, unread = 1),
    )

    @Test
    fun rowsOfOneAccountCarryNoMark() {
        show { Inbox(few) }
        shot("unified-list")
        assertEquals("marked only where several accounts are in it", 0, compose.onAllNodes(hasContentDescription("In Alice", substring = true)).fetchSemanticsNodes().size)
        assertEquals("the same person in two accounts", 2, compose.onAllNodesWithText("Maya").fetchSemanticsNodes().size)
        compose.onNodeWithText("Release planning").performClick()
        assertEquals(listOf("open $WORK|!r"), calls)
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
        assertEquals(setOf("own archive [!3] true", "$WORK archive [!r] true"), done.toSet())
    }

    @Test
    fun filtersAndSearchReachEveryAccount() {
        val found = FakeSearch(listOf(listOf(MessageHit("!3", "\$old", "Sam", "Hello there", 5))))
        val theirs = FakeSearch(listOf(listOf(MessageHit("!r", "\$new", "Lena", "Hello team", 9))))
        show { Inbox(few, search = { UnifiedMessageSearch(linkedMapOf(FIRST_ACCOUNT to found, WORK to theirs)) }) }
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNodeWithText("Unread").performClick()
        compose.onNodeWithText("Release planning").assertIsDisplayed()
        compose.onNodeWithText("Climbing").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Maya").fetchSemanticsNodes().size)
        compose.onNodeWithText("Starred").performClick()
        assertEquals("only the starred one", 1, compose.onAllNodesWithText("Maya").fetchSemanticsNodes().size)
        compose.onNodeWithText("Starred").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Hello")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Lena: Hello team").fetchSemanticsNodes().isNotEmpty() }
        shot("unified-search")
        compose.onNodeWithText("Lena: Hello team").performClick()
        assertEquals("message $WORK|!r \$new", calls.last())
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
    fun aNewChatAsksForTheAccountOnlyWhenNothingTells() {
        show { Inbox(few, newChat = true) }
        compose.waitForIdle()
        assertEquals("nothing to choose up front", 0, compose.onAllNodesWithTag("account-picker").fetchSemanticsNodes().size)
        compose.onNode(hasSetTextAction()).performTextInput("@bob:example.org")
        compose.onNodeWithText("Create").assertIsEnabled().performClick()
        compose.onNodeWithText("Which account?").assertIsDisplayed()
        shot("unified-new-chat-which")
        compose.onNodeWithText("@a.moreau:work.example.com").performClick()
        assertEquals("create @bob:example.org from $WORK", calls.last())
    }

    @Test
    fun aNewChatWithSomeoneKnownOpensWhatIsThere() {
        val people = listOf(
            KnownPerson("@maya:x", "Maya", conversations = mapOf(WORK to "!2"), knownTo = setOf(WORK, FIRST_ACCOUNT), lastMillis = 9),
            KnownPerson("@noor:x", "Noor", conversations = mapOf(FIRST_ACCOUNT to "!4", WORK to "!5"), knownTo = setOf(FIRST_ACCOUNT, WORK), lastMillis = 8),
            KnownPerson("@sam:x", "Sam", knownTo = setOf(WORK)),
        )
        val source = PeopleSource(
            flowOf(people), search = { emptyList() }, open = { account, room, name -> calls += "open $account $room $name" },
        )
        show { Inbox(few, newChat = true, people = source) }
        shot("unified-new-chat")
        compose.onNodeWithText("@maya:x").performClick()
        compose.waitForIdle()
        assertEquals("open $WORK !2 Maya", calls.last())
    }

    @Test
    fun peopleAreFoundByNameAndInTheDirectory() {
        val people = listOf(KnownPerson("@noor:x", "Noor", conversations = mapOf(FIRST_ACCOUNT to "!4", WORK to "!5"), knownTo = setOf(FIRST_ACCOUNT, WORK)), KnownPerson("@sam:x", "Sam", knownTo = setOf(WORK)))
        val source = PeopleSource(flowOf(people), search = { listOf(KnownPerson("@samuel:y", "Samuel"), people[1]) }, open = { account, room, name -> calls += "open $account $room $name" })
        show { Inbox(few, newChat = true, people = source) }
        compose.waitForIdle()
        compose.onNodeWithText("Noor").performClick()
        compose.onNodeWithText("Which account?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("sam")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Samuel").fetchSemanticsNodes().isNotEmpty() }
        shot("unified-new-chat-search")
        assertEquals(0, compose.onAllNodesWithText("Noor").fetchSemanticsNodes().size)
        assertEquals("who is known isn't listed twice", 1, compose.onAllNodesWithText("@sam:x").fetchSemanticsNodes().size)
        // Only the work account knows Sam: no question.
        compose.onNodeWithText("@sam:x").performClick()
        assertEquals("create @sam:x from $WORK", calls.last())
    }

    @Test
    fun theAccountPageTurnsTheOneListOnAndOff() {
        show { AccountSheet(userId = "@alice:example.org", securitySummary = "", onSecurity = {}, onSignOut = {}, onDismiss = {}, onSettings = {}, profile = OwnProfile("Alice Moreau", null)) }
        shot("unified-account-page")
        compose.onNodeWithText("All accounts").assertIsSelected()
        // Every account once, and none above the others.
        assertEquals(1, compose.onAllNodesWithText("@alice:example.org").fetchSemanticsNodes().size)
        compose.onNodeWithText("Alice at work").performClick()
        compose.waitForIdle()
        assertFalse(unified)
        compose.onNodeWithText("Alice at work").assertIsSelected()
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
        compose.onNodeWithText("To work.example.com").assertIsDisplayed()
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
        compose.onNodeWithText("From work.example.com").assertIsDisplayed()
        compose.onNodeWithText("Message as work.example.com").assertIsDisplayed()
    }

    // --- New call

    @Test
    fun newCallOffersWhoCanBeCalled() {
        val now = System.currentTimeMillis()
        val rooms = few + room("!old", "Zoe", now - 95_000_000, dm = "@zoe:x") + room("!open", "Open", now, dm = "@open:x").copy(encrypted = false) + room("!bad", "Blocked", now, dm = "@bad:x")
        assertEquals(listOf("!1", "$WORK|!2", "!old"), callable(rooms, setOf("@bad:x"), emptySet()).map { it.id })
        assertEquals(listOf("$WORK|!2", "!old"), callable(rooms, setOf("@bad:x"), setOf("!1")).map { it.id })
    }

    @Test
    fun aCallIsTwoTapsFromTheList() {
        show {
            HomeScreen(
                rooms = few + room("!z", "Zoe", 5, dm = "@zoe:x"), onOpen = {}, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> },
                onAccount = {}, onVerifyDevice = null, listActions = actions, onCall = { room, video -> calls += "call ${room.id} $video" },
            )
        }
        shot("home-new-call")
        compose.onNodeWithContentDescription("New call").performClick()
        shot("new-call")
        compose.onNodeWithText("From work.example.com").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("zo")
        compose.onNodeWithContentDescription("Voice call Maya").assertDoesNotExist()
        compose.onNodeWithContentDescription("Voice call Zoe").performClick()
        compose.onNodeWithContentDescription("New call").performClick()
        compose.onNodeWithContentDescription("Video call Zoe").performClick()
        assertEquals(listOf("call !z false", "call !z true"), calls)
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
