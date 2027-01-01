package dev.send.matrix

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.app.NotificationCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import dev.send.matrix.calls.CallActivity
import dev.send.matrix.calls.QuietRoomContext
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationContent
import dev.send.matrix.notifications.NotificationRouter
import dev.send.matrix.notifications.ParsedNotification
import dev.send.matrix.notifications.markNotificationPermissionPrompted
import io.element.android.call.api.ElementCallRoomContext
import io.element.android.call.api.ElementCallRoomContextProvider
import io.element.android.call.api.rtc.id.RoomId
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.NoHandle
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A conversation locked in one account, while another account is in the same room and doesn't lock it: goes through all
 * of Send's own screens and everything it shows outside them. Whatever the locking account calls it says [SECRET].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h2000dp-420dpi")
class LockedEverywhereTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val registry get() = AccountRegistry.get(app)
    private lateinit var second: String
    private val first get() = AccountContext(app, FIRST_ACCOUNT)
    private val work get() = AccountContext(app, second)
    private lateinit var lock: AppLock
    private val asked = mutableListOf<String>()
    private var answer: Unlock = Unlock.Done
    private val now = System.currentTimeMillis()

    /** The states a conversation can be in, each of which has a list or a filter of its own. */
    private val kinds = listOf("plain", "archived", "deleted", "snoozed", "starred", "asking", "unread", "group")
    private fun id(kind: String) = "!$kind:example.org"

    @Before
    fun twoAccounts() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        markNotificationPermissionPrompted(app)
        NotificationRouter.onSignedOut(first)
        registry.signedIn(FIRST_ACCOUNT, "@alice:example.org")
        registry.setProfile(FIRST_ACCOUNT, "Alice", null)
        second = registry.prepare()
        registry.signedIn(second, "@a.moreau:work.example.com")
        registry.setProfile(second, "Alice at work", null)
        registry.activate(FIRST_ACCOUNT)
        lock = AppLock(app)
        lock.authenticator = Authenticator { _, title -> asked += title; answer }
        AppLock.use(lock)
    }

    @After
    fun forget() {
        app.getSharedPreferences("send_lock", Context.MODE_PRIVATE).edit().clear().commit()
        AppLock.use(AppLock(app))
        NotificationRouter.openRoomId = null
        NotificationRouter.openAccountId = FIRST_ACCOUNT
        NotificationRouter.activityResumed = false
    }

    /** What sync would have filled in. */
    private fun MatrixRepository.put(field: String, value: Any?) {
        val target = MatrixRepository::class.java.getDeclaredField(field).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        if (target.type == MutableStateFlow::class.java) (target.get(this) as MutableStateFlow<Any?>).value = value else target.set(this, value)
    }

    private fun fill(context: AccountContext, name: String) {
        val repository = MatrixRepository.get(context)
        // A session as far as the screens can tell; every request to it fails, as without a network.
        val userId = registry.account(context.accountId)!!.userId!!
        repository.put("client", object : Client(NoHandle) {
            override fun userId() = userId
            override fun deviceId() = "DEVICE"
        })
        repository.put("_account", AccountInfo(userId, "DEVICE"))
        repository.put("_joinedRooms", kinds.map { kind ->
            MatrixRoom(
                id(kind), "$name $kind", encrypted = true, direct = kind != "group", dmUserId = if (kind == "group") null else "@$name.$kind:example.org",
                lastMessage = if (kind == "asking") "$name, are you coming?" else "$name words", lastTimestampMillis = if (kind == "asking") now - 5 * 86_400_000L else now - 60_000,
                archived = kind == "archived", unreadCount = if (kind == "unread") 3 else 0, labels = setOf("u.$name label"),
                bridge = BridgedNetwork("$name-net", "$name network"),
            )
        })
        repository.put("_trashed", mapOf(id("deleted") to TrashEntry(now, false)))
        repository.put("_chatSettings", mapOf(id("snoozed") to ChatSettings(snooze = Snooze(now + 3_600_000, now, keep = true))))
        repository.put("_starredEvents", mapOf(id("starred") to listOf("\$star")))
        repository.put("_drafts", mapOf(id("plain") to "$name draft"))
        repository.put("_messageRequests", listOf(MessageRequest(id("request"), "$name request", direct = true, encrypted = true, inviterId = "@$name.request:example.org", inviterName = "$name inviter")))
    }

    private fun fillBoth() {
        fill(first, SECRET)
        fill(work, OPEN)
        (kinds + "request").forEach { lock.setConversationLocked(id(it), true) }
    }

    // --- Send's own screens

    private fun SemanticsNode.said(): String = listOfNotNull(
        config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }, config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(),
        config.getOrNull(SemanticsProperties.EditableText)?.text, config.getOrNull(SemanticsProperties.StateDescription), config.getOrNull(SemanticsProperties.PaneTitle),
        config.getOrNull(SemanticsActions.CustomActions)?.joinToString { it.label },
    ).joinToString(" | ")

    private fun screen(): List<String> {
        shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle()
        return compose.onAllNodes(SemanticsMatcher("anything") { true }, useUnmergedTree = true).fetchSemanticsNodes().map { it.said() }.filter { it.isNotBlank() }
    }

    /** Nothing here is from a locked conversation; [shows] proves that this is the page that was meant. */
    private fun assertKept(where: String, vararg shows: String) {
        val said = screen()
        assertEquals("$where gives away a locked conversation", emptyList<String>(), said.filter { SECRET in it })
        for (text in shows) assertTrue("$where should show “$text”: $said", said.any { text in it })
    }

    private fun await(text: String) = compose.waitUntil(20_000) { screen().any { text in it } }
    private fun click(text: String) = compose.onAllNodes(hasText(text) and hasClickAction()).onFirst().performClick()

    private fun openAccountPage() {
        compose.onAllNodes(SemanticsMatcher("the account button") { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith("Account") } == true } and hasClickAction()).onFirst().performClick()
        await("Add another account")
    }

    private fun withSend(intent: Intent = Intent(app, MainActivity::class.java), action: (MainActivity) -> Unit) =
        Robolectric.buildActivity(MainActivity::class.java, intent).use { controller ->
            controller.setup()
            compose.waitUntil(20_000) { screen(); compose.onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isNotEmpty() || compose.onAllNodesWithTag(LOCK_SCREEN_TAG).fetchSemanticsNodes().isNotEmpty() }
            action(controller.get())
        }

    private val back get() = compose.onAllNodesWithContentDescription("Back").onLast()

    private fun backs() = screen().let { compose.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().size }
    private fun toTheList(activity: MainActivity) {
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
        if (dialog != null) compose.runOnUiThread { @Suppress("DEPRECATION") dialog.onBackPressed() }
        for (attempt in 0 until 5) {
            if (backs() == 0) return
            compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        }
        assertEquals(emptyList<String>(), screen())
    }

    /** Every page behind the account button and Settings, found on the spot: a new one is looked at too. */
    private fun walkThePages(activity: MainActivity, where: String) {
        // Leaves the account, or changes something for good.
        val skipped = listOf("Sign out", "Mark all as read", "Locked conversations", "Add another account", "Add account", "All accounts", "Alice", "@")
        // "A" is the picture of an account, whose row leaves the list as well.
        fun rows() = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text }
            .filter { row -> row != "A" && skipped.none { row.startsWith(it) } }.distinct()
        // The list is still there, under the pages.
        val under = rows()
        openAccountPage()
        assertKept("$where: the account page", "Locked conversations")
        val pages = rows() - under.toSet()
        assertTrue("$pages", pages.containsAll(listOf("Archived", "Snoozed", "Trash", "Settings")))
        var settings = emptyList<String>()
        for (page in pages) {
            click(page)
            assertKept("$where: $page")
            if (page == "Settings") settings = rows() - under.toSet()
            toTheList(activity)
            openAccountPage()
        }
        for (page in listOf("Profile", "Security")) {
            compose.onNodeWithContentDescription("Options for Alice").performClick()
            click(page)
            assertKept("$where: $page")
            toTheList(activity)
            openAccountPage()
        }
        assertTrue("$settings", settings.containsAll(listOf("Notifications", "Privacy", "Quiet hours")))
        for (row in settings) {
            click("Settings")
            screen()
            compose.onAllNodes(hasText(row) and hasClickAction()).onFirst().performScrollTo().performClick()
            assertKept("$where: Settings, $row")
            toTheList(activity)
            openAccountPage()
        }
        compose.onAllNodesWithContentDescription("Close").onFirst().performClick()
        screen()
    }

    @Test
    fun noPageOfTheLockingAccountShowsThem() {
        fillBoth()
        // The list of the locking account alone; all accounts together is the default.
        registry.setUnified(false)
        withSend { activity ->
            assertKept("The list")
            walkThePages(activity, "One account")
        }
    }

    @Test
    fun oneListForAllShowsOnlyTheOtherAccounts() {
        fillBoth()
        registry.setUnified(true)
        withSend { activity ->
            await("$OPEN plain")
            assertKept("The one list", "$OPEN plain", "$OPEN unread", "$OPEN group", "$OPEN label", "$OPEN network")
            walkThePages(activity, "All accounts")
            for ((page, conversation) in listOf("Archived" to "archived", "Snoozed" to "snoozed", "Trash" to "deleted")) {
                openAccountPage()
                click(page)
                assertKept(page, "$OPEN $conversation")
                back.performClick()
                screen()
            }
            compose.onAllNodesWithText("Message request", substring = true).onFirst().performClick()
            assertKept("Message requests", "$OPEN inviter")
            back.performClick()

            compose.onAllNodesWithContentDescription("Search").onFirst().performClick()
            screen()
            compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("e")
            assertKept("Search", "$OPEN plain", "$OPEN snoozed")
            compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("$SECRET pla")
            assertTrue("found by its name", screen().none { "$SECRET plain" in it })
        }
    }

    @Test
    fun newChatAndSharingDoNotOfferThem() {
        fill(first, SECRET)
        lock.setConversationLocked(id("plain"), true)
        withSend(Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_NEW_CHAT)) {
            await("$SECRET unread")
            assertTrue("New chat", screen().none { "$SECRET plain" in it || "$SECRET.plain" in it })
        }
        val share = kotlinx.coroutines.runBlocking { ShareTarget.stage(app, Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Look at this")) }!!
        withSend(ShareTarget.openIntent(app, share.id)) { activity ->
            assertNotNull(activity.pendingShare.value)
            await("Share")
            assertTrue("Share: ${screen()}", screen().let { said -> said.any { "$SECRET starred" in it } && said.none { "$SECRET plain" in it } })
        }
    }

    @Test
    fun unlockingShowsThemInAListOfTheirOwn() {
        fillBoth()
        registry.setUnified(true)
        withSend { activity ->
            await("$OPEN plain")
            answer = Unlock.Cancelled
            openAccountPage()
            click("Locked conversations")
            assertKept("Not unlocked", "Add another account")
            answer = Unlock.Done
            click("Locked conversations")
            await("$SECRET plain")
            assertEquals(listOf("Unlock conversations", "Unlock conversations"), asked)
            val said = screen()
            for (kind in kinds) assertTrue(kind, said.any { "$SECRET $kind" in it })
            compose.runOnIdle { }
            saveScreenshot(compose, "locked-conversations-all-accounts")
            // An invitation back into one of them is reached from here only.
            compose.onAllNodesWithText("Message request", substring = true).onLast().performClick()
            await("$SECRET inviter")
            back.performClick()
            screen()
            back.performClick()
            compose.waitUntil(20_000) { screen().none { SECRET in it } }
            assertFalse("closed again", activity.gate.lock.conversationsOpen)
        }
    }

    @Test
    fun lockingAtOnceTakesItOffTheOpenList() {
        fill(first, SECRET)
        fill(work, OPEN)
        registry.setUnified(true)
        withSend {
            await("$SECRET plain")
            compose.runOnUiThread { kinds.forEach { lock.setConversationLocked(id(it), true) }; lock.setConversationLocked(id("request"), true) }
            assertKept("The list, once they are locked", "$OPEN plain")
            compose.runOnUiThread { lock.setConversationLocked(id("plain"), false); lock.setConversationLocked("$second|${id("plain")}", true) }
            compose.waitUntil(20_000) { screen().let { said -> said.any { "$SECRET plain" in it } && said.none { "$OPEN plain" in it } } }
        }
    }

    @Test
    fun aLockedConversationOfTheOtherAccountAsksBeforeItOpens() {
        fillBoth()
        lock.setConversationLocked(accountKey(second, id("plain")), true)
        answer = Unlock.Cancelled
        withSend { activity ->
            activity.runOnUiThread { activity.openConversationOf(second, id("plain")) }
            compose.waitUntil(20_000) { screen(); asked.isNotEmpty() }
            screen()
            assertEquals(listOf("Unlock conversations"), asked)
            assertFalse(lock.conversationsOpen)
            assertNull(NotificationRouter.openRoomId)
            asked.clear()
            // The first account's lock on the same room isn't the second one's.
            activity.runOnUiThread { activity.openConversationOf(second, id("unread")) }
            screen()
            assertEquals(emptyList<String>(), asked)
        }
    }

    @Test
    fun aContactsRowOpensTheChatOfTheAccountThatHasIt() {
        fillBoth()
        lock.setConversationLocked(accountKey(second, id("plain")), true)
        answer = Unlock.Cancelled
        withSend { activity ->
            activity.runOnUiThread { activity.pendingContact.value = "@$OPEN.unread:example.org" }
            compose.waitUntil(20_000) { screen(); activity.pendingContact.value == null }
            assertEquals("Send switched to it", second, activity.shownAccountId)
            assertFalse("no New chat", activity.pendingNewChat.value || activity.pendingNewChatWith != null)
            assertEquals(emptyList<String>(), asked)
            activity.runOnUiThread { activity.pendingContact.value = "@$OPEN.plain:example.org" }
            compose.waitUntil(20_000) { screen(); asked.isNotEmpty() }
            assertEquals("a locked one asks first", listOf("Unlock conversations"), asked)
            assertNull(NotificationRouter.openRoomId)
        }
    }

    @Test
    fun aContactsRowWaitsForTheAppLockAndThenOpensNewChat() {
        fillBoth()
        lock.setAfter(LockAfter.AtOnce)
        lock = AppLock(app).also { it.authenticator = Authenticator { _, title -> asked += title; answer }; AppLock.use(it) }
        answer = Unlock.Cancelled
        withSend { activity ->
            activity.runOnUiThread { activity.pendingContact.value = "@nobody:example.org" }
            assertKept("Locked, from a contact", "Samtal is locked")
            assertEquals("waits for the unlock", "@nobody:example.org", activity.pendingContact.value)
            answer = Unlock.Done
            click("Unlock")
            await("@nobody:example.org")
            assertEquals("in the account that was shown", FIRST_ACCOUNT, activity.shownAccountId)
            assertNull(activity.pendingContact.value)
        }
    }

    @Test
    fun theBrowserComesBackToALockedSend() {
        val joining = registry.prepare()
        BrowserSignIns.began(joining)
        fillBoth()
        lock.setAfter(LockAfter.AtOnce)
        lock = AppLock(app).also { it.authenticator = Authenticator { _, title -> asked += title; answer }; AppLock.use(it) }
        answer = Unlock.Cancelled
        withSend(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("$OAUTH_REDIRECT_URI?code=abc&state=xyz"))) { activity ->
            assertKept("Locked, back from the browser", "Samtal is locked")
            assertNotNull("waits for the unlock", activity.ssoCallback.value)
            answer = Unlock.Done
            click("Unlock")
            compose.waitUntil(20_000) { screen(); activity.ssoCallback.value == null }
            assertEquals("the account that asked", joining, activity.shownAccountId)
        }
    }

    @Test
    fun recoveryOfOneAccountIsNotTheOthers() {
        fillBoth()
        withSend { activity ->
            compose.runOnUiThread {
                activity.security(FIRST_ACCOUNT).recoveryKey = "EsTk aaaa"
                assertNull(activity.security(second).recoveryKey)
                activity.security(second).recoveryKey = "EsTk bbbb"
                activity.security(FIRST_ACCOUNT).clear()
                assertEquals("EsTk bbbb", activity.security(second).recoveryKey)
            }
        }
    }

    // --- Lists that are put together without a screen

    @Test
    fun theSameRoomIsLockedForOneAccountOnly() {
        lock.setConversationLocked(ROOM, true)
        assertEquals(setOf(ROOM), AppLock.rules(first).lockedRooms)
        assertEquals(emptySet<String>(), AppLock.rules(work).lockedRooms)
        fun inbox(id: String, name: String) = AccountInbox(
            id, listOf(MatrixRoom(ROOM, name, encrypted = true, direct = true, dmUserId = "@maya:example.org", labels = setOf("u.$name"), lastTimestampMillis = 1)),
            starred = setOf(ROOM), drafts = mapOf(ROOM to name), scheduled = setOf(ROOM), requests = listOf(MessageRequest("!new:example.org", name, true, true, "@maya:example.org", name)),
        )
        val merged = mergeInboxes(listOf(inbox(FIRST_ACCOUNT, SECRET), inbox(second, OPEN)), lock.rules.value.lockedRooms)
        val theirs = accountKey(second, ROOM)
        assertEquals(listOf(theirs), merged.rooms.map { it.id })
        assertEquals(listOf(ROOM), merged.locked.map { it.id })
        assertEquals(listOf(setOf(theirs), setOf(theirs), setOf(theirs)), listOf(merged.starred, merged.drafts.keys, merged.scheduled))
        assertEquals(listOf("u.$OPEN"), merged.groups.labels.map { it.tag })
        assertEquals("knowing the inviter would tell of the conversation", setOf(accountKey(second, "!new:example.org")), merged.knownRequests)

        lock.setConversationLocked(ROOM, false)
        lock.setConversationLocked(theirs, true)
        assertEquals(emptySet<String>(), AppLock.rules(first).lockedRooms)
        assertEquals(setOf(ROOM), AppLock.rules(work).lockedRooms)
        assertEquals(listOf(ROOM), mergeInboxes(listOf(inbox(FIRST_ACCOUNT, SECRET), inbox(second, OPEN)), lock.rules.value.lockedRooms).rooms.map { it.id })
    }

    @Test
    fun theWidgetAsksEachAccountsRules() {
        lock.setConversationLocked(ROOM, true)
        val rooms = listOf(MatrixRoom(ROOM, "Maya", encrypted = true, direct = true, lastTimestampMillis = 1))
        fun rows() = mergeWidgetRows(listOf(first, work).associate { it.accountId to widgetRows(AppLock.rules(it), rooms, emptySet(), emptySet()) })
        assertEquals(listOf(second), rows().map { it.accountId })
        // The picture kept from before it was locked.
        val kept = widgetConversations(rooms, emptySet(), emptySet())
        assertEquals(emptyList<WidgetConversation>(), widgetRows(AppLock.rules(first), kept))
        assertEquals(kept, widgetRows(AppLock.rules(work), kept))
        lock.setAfter(LockAfter.Hour)
        assertEquals("the app lock is for the phone", emptyList<WidgetConversation>(), rows())
        assertEquals(emptyList<WidgetConversation>(), widgetRows(AppLock.rules(work), kept))
    }

    // --- Outside Send

    private fun message(name: String, thread: String? = null) =
        ParsedNotification.Message(ROOM, "\$1", "@$name:example.org", name, "$name room", isGroup = true, body = "$name words", timestampMillis = 1_000, threadRoot = thread)

    private fun call(name: String) =
        ParsedNotification.IncomingCall(ROOM, "\$call", "@$name:example.org", name, "$name room", ring = true, video = false, expiresAtMillis = System.currentTimeMillis() + 60_000)

    /** Everything Send can post about a conversation, by what it is. */
    private val posts: Map<String, (AccountContext, String) -> Unit> = mapOf(
        "message" to { context, name -> MessageNotifier.showMessage(context, message(name), "@me:example.org") },
        "thread reply" to { context, name -> MessageNotifier.showMessage(context, message(name, thread = "\$root"), "@me:example.org") },
        "own reply" to { context, name ->
            MessageNotifier.showMessage(context, message(name), "@me:example.org")
            MessageNotifier.showSentReply(context, ROOM, "$name answer")
        },
        "failed action" to { context, name ->
            MessageNotifier.showMessage(context, message(name), "@me:example.org")
            MessageNotifier.showActionFailed(context, ROOM, "Couldn't send")
        },
        "reminder" to { context, name -> MessageNotifier.showReminder(context, MessageReminder(ROOM, "\$1", name, "$name words", 0)) },
        "request" to { context, name -> MessageNotifier.showRequest(context, ParsedNotification.Request(ROOM, "@$name:example.org", name, "$name room", direct = false)) },
        "failed request" to { context, name ->
            MessageNotifier.showRequest(context, ParsedNotification.Request(ROOM, "@$name:example.org", name, "$name room", direct = true))
            MessageNotifier.showRequestFailed(context, ROOM, "Couldn't accept")
        },
        "snooze return" to { context, name -> SnoozeReturns.showReturned(context, MatrixRoom(ROOM, name, encrypted = true, direct = true, lastMessage = "$name words")) },
        "ring" to { context, name -> IncomingCalls.onIncomingCall(context, call(name)) },
        "group call" to { context, name -> IncomingCalls.onIncomingCall(context, call(name).copy(ring = false)) },
        "missed call" to { context, name -> IncomingCalls.showMissed(context, call(name)) },
    )

    private val shade get() = app.getSystemService(NotificationManager::class.java).activeNotifications.filter { it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }

    /** All that a notification shows, reads out (Android Auto) or hands to the system. */
    private fun said(notification: Notification): String {
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        @Suppress("DEPRECATION") val extras = notification.extras.keySet().map { notification.extras.get(it) }
        return (extras + style?.messages.orEmpty().flatMap { listOf(it.text, it.person?.name, it.person?.key, it.person?.uri) } + style?.conversationTitle + notification.tickerText +
            notification.actions.orEmpty().map { it.title } + notification.publicVersion?.extras?.toString()).joinToString(" | ")
    }

    private fun reset() {
        listOf(first, work).forEach(MessageNotifier::clearAll)
        // A ring that was only shown, and never came in, isn't known to clearAll.
        shade.filter { it.id == IncomingCalls.NOTIFICATION_ID }.forEach { app.getSystemService(NotificationManager::class.java).cancel(it.tag, it.id) }
        assertTrue("${shade.map { it.tag }}", shade.isEmpty())
    }

    @Test
    fun noNotificationNamesALockedConversation() {
        for ((kind, post) in posts) {
            lock.setConversationLocked(ROOM, true)
            post(first, SECRET)
            post(work, OPEN)
            val (own, theirs) = shade.partition { splitAccountKey(it.tag).first == FIRST_ACCOUNT }
            assertEquals("$kind of both", listOf(1, 1), listOf(own.size, theirs.size))
            val hidden = said(own.single().notification)
            assertFalse("$kind: $hidden", SECRET in hidden)
            assertNull("$kind floats", own.single().notification.bubbleMetadata)
            assertNull("$kind has a shortcut", own.single().notification.shortcutId)
            assertTrue("$kind of the other account: ${said(theirs.single().notification)}", OPEN in said(theirs.single().notification))
            assertTrue("shortcuts after $kind", ShortcutManagerCompat.getDynamicShortcuts(app).all { splitAccountKey(it.id).first == second })
            reset()

            // The app lock and what notifications may say are for every account.
            lock.setConversationLocked(ROOM, false)
            lock.setNotificationContent(NotificationContent.Name)
            post(work, OPEN)
            assertFalse("$kind with names only", "$OPEN words" in said(shade.single().notification) || "$OPEN answer" in said(shade.single().notification))
            lock.setNotificationContent(NotificationContent.Hidden)
            reset()
            post(work, OPEN)
            assertFalse("$kind with nothing: ${said(shade.single().notification)}", OPEN in said(shade.single().notification))
            reset()
            lock.setNotificationContent(NotificationContent.Full)
            lock.setAfter(LockAfter.Hour)
            post(work, OPEN)
            if (kind != "ring" && kind != "missed call") assertTrue("$kind acts for the user", shade.single().notification.actions.isNullOrEmpty())
            assertNull(shade.single().notification.bubbleMetadata)
            assertEquals(emptyList<Any>(), ShortcutManagerCompat.getDynamicShortcuts(app))
            reset()
            lock.setAfter(LockAfter.Off)
        }
    }

    /** Whoever adds a place that notifies, or that reads the conversations, has to say here how it keeps the locked ones out. */
    @Test
    fun everyPlaceThatCouldTellIsLookedAtHere() {
        val sources = generateSequence(File("").absoluteFile) { it.parentFile }.map { it.resolve("app/src/main/java/dev/send/matrix") }.first { it.isDirectory }
        fun places(what: Regex) = sources.walk().filter { it.extension == "kt" }.associate { it.name to what.findAll(it.readText()).count() }.filterValues { it > 0 }
        assertEquals(
            "Notifications: add yours to `posts`",
            // Of these, the account's summary names no conversation, and LiveLocation.kt has a test below.
            mapOf("IncomingCalls.kt" to 3, "MessageNotifier.kt" to 4, "AccountNotifications.kt" to 1, "LiveLocation.kt" to 1, "SnoozeReturns.kt" to 1),
            places(Regex("""\.notify\((?!All)""")),
        )
        assertEquals(
            "Conversations: leave the locked ones out (unlockedConversations, AppLock.rules)",
            // CallActivity.kt names only the call that was started or answered.
            // People.kt leaves out whom a locked conversation is with; newChatAndSharingDoNotOfferThem looks at it.
            // SharedRooms.kt names accounts, not conversations; its test is below.
            setOf("MatrixRepository.kt", "MainActivity.kt", "ConversationWidget.kt", "AccountsUi.kt", "UnifiedInbox.kt", "CallActivity.kt", "SharedRooms.kt", "People.kt"),
            places(Regex("""\bjoinedRooms\b""")).keys,
        )
    }

    @Test
    fun theComposerDoesNotSayThatAnotherAccountHasTheRoomLocked() {
        val accounts = listOf(first, work).map { MatrixRepository.forAccount(app, it.accountId) }
        val lists = accounts.map { account ->
            @Suppress("UNCHECKED_CAST")
            (MatrixRepository::class.java.getDeclaredField("_joinedRooms").apply { isAccessible = true }.get(account) as MutableStateFlow<List<MatrixRoom>>)
        }
        lists.forEach { it.value = listOf(MatrixRoom(ROOM, OPEN, encrypted = true, direct = false)) }
        fun offered() = kotlinx.coroutines.runBlocking { accountsInRoom(accounts, ROOM, lock.rules.value.lockedRooms, current = FIRST_ACCOUNT).first() }
        assertEquals(listOf(FIRST_ACCOUNT, second), offered())
        lock.setConversationLocked(accountKey(second, ROOM), true)
        assertEquals(listOf(FIRST_ACCOUNT), offered())
        lists.forEach { it.value = emptyList() }
    }

    @Test
    fun liveLocationGoesByTheSharingAccountsRules() {
        lock.setConversationLocked(ROOM, true)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        fun shown(context: AccountContext, name: String): String {
            val shares = LiveLocationSharing::class.java.getDeclaredField("_shares").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST") val flow = shares.get(LiveLocationSharing.get(context)) as MutableStateFlow<List<OwnLiveShare>>
            flow.value = listOf(OwnLiveShare(ROOM, name, now + 3_600_000))
            val service = Robolectric.buildService(LiveLocationService::class.java).create().startCommand(0, 1)
            val text = said(shadowOf(service.get()).lastForegroundNotification)
            service.destroy()
            flow.value = emptyList()
            return text
        }
        assertTrue(shown(first, SECRET).let { SECRET !in it && "In a conversation" in it })
        assertTrue(OPEN in shown(work, OPEN))
    }

    @Test
    fun lockingTakesAwayWhatShowsOfThatAccountOnly() {
        val lasting = posts - "ring" - "own reply" - "failed action" - "failed request" - "snooze return"
        for (account in listOf(first, work)) lasting.values.forEach { it(account, OPEN) }
        assertEquals(12, shade.size)
        lock.setConversationLocked(ROOM, true)
        assertEquals("the message, thread, reminder, request, group call and missed call of the other", List(6) { second }, shade.map { splitAccountKey(it.tag).first })
        assertEquals(listOf(accountKey(second, ROOM)), ShortcutManagerCompat.getDynamicShortcuts(app).map { it.id })
    }

    @Test
    fun newRulesClearEveryAccountButLetItRing() {
        for (account in listOf(first, work)) (posts - "own reply" - "failed action" - "failed request" - "snooze return").values.forEach { it(account, OPEN) }
        lock.setAfter(LockAfter.AtOnce)
        assertEquals(setOf(IncomingCalls.NOTIFICATION_ID), shade.map { it.id }.toSet())
        assertEquals(setOf(ROOM, accountKey(second, ROOM)), IncomingCalls.ringing.value.keys)
        reset()
    }

    // --- Calls

    @Test
    fun aCallToALockedConversationIsAnsweredAloneAndByItsAccount() {
        lock.setConversationLocked(accountKey(second, ROOM), true)
        fun answer(context: AccountContext): Intent {
            IncomingCalls.show(context, call(OPEN), 60_000)
            return shadowOf(shade.single { it.tag == context.accountKey(ROOM) }.notification.actions.last().actionIntent).savedIntent
        }
        assertEquals("its conversation may show", MainActivity::class.java.name, answer(first).component?.className)
        val alone = answer(work)
        assertEquals(CallActivity::class.java.name, alone.component?.className)
        assertEquals(second, alone.getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID))
        reset()

        // An Answer from before it was locked, which leads to Send.
        fillBoth()
        withSend { activity ->
            generateSequence { shadowOf(app).nextStartedActivity }.toList()
            Robolectric.buildActivity(MainActivity::class.java, IncomingCalls.answerIntent(work, call(OPEN))).use { controller ->
                controller.create()
                val started = generateSequence { shadowOf(app).nextStartedActivity }.last()
                assertEquals(CallActivity::class.java.name, started.component?.className)
                assertEquals(second, started.getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID))
                assertNull(controller.get().pendingConversation.value)
                assertEquals("nothing of that account shows behind it", FIRST_ACCOUNT, controller.get().shownAccountId)
            }
            assertNotNull(activity)
        }
    }

    @Test
    fun theRunningCallsNotificationDoesNotNameIt() = kotlinx.coroutines.runBlocking {
        val sdk = object : ElementCallRoomContextProvider {
            override fun roomContext(roomId: RoomId): Flow<ElementCallRoomContext> = flowOf(ElementCallRoomContext("$SECRET room", true, emptyMap()))
        }
        suspend fun name(context: AccountContext) = QuietRoomContext(context, sdk).roomContext(RoomId(ROOM)).first().displayName
        lock.setConversationLocked(ROOM, true)
        assertEquals("Samtal call", name(first))
        assertEquals("$SECRET room", name(work))
        lock.setNotificationContent(NotificationContent.Hidden)
        assertEquals("Samtal call", name(work))
    }

    // --- Signing out

    @Test
    fun signingOutForgetsOnlyThatAccountsLocks() {
        lock.setAfter(LockAfter.Hour)
        for (id in listOf(FIRST_ACCOUNT, second)) lock.setConversationLocked(accountKey(id, ROOM), true)
        lock.onSignedOut(second)
        assertEquals(setOf(ROOM), lock.rules.value.lockedRooms)
        lock.setConversationLocked(accountKey(second, ROOM), true)
        lock.onSignedOut(FIRST_ACCOUNT)
        assertEquals(setOf(accountKey(second, ROOM)), AppLock(app).rules.value.lockedRooms)
        assertEquals("the phone's", LockAfter.Hour, AppLock(app).after.value)
    }

    @Test
    fun anInterruptedSignOutForgetsThemToo() {
        for (id in listOf(FIRST_ACCOUNT, second)) lock.setConversationLocked(accountKey(id, ROOM), true)
        registry.leaving(second)
        // The process ended there; the next one finishes it.
        wipeAccount(app, second)
        assertEquals(setOf(ROOM), AppLock(app).rules.value.lockedRooms)
        lock.setAfter(LockAfter.Hour)
        wipeAccount(app, FIRST_ACCOUNT)
        assertEquals(emptySet<String>(), AppLock(app).rules.value.lockedRooms)
        assertEquals(LockAfter.Hour, AppLock(app).after.value)
    }

    private companion object {
        const val ROOM = "!shared:example.org"
        const val SECRET = "Secretive"
        const val OPEN = "Openly"
    }
}
