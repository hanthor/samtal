package dev.send.matrix

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.service.notification.StatusBarNotification
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationRouter
import dev.send.matrix.notifications.ParsedNotification
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Snooze, quiet hours, labels, nudges, Undo send and threads with two accounts that are in the same conversation. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class AccountFeaturesTest {
    @get:Rule val compose = createComposeRule()

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val registry get() = AccountRegistry.get(app)
    private lateinit var second: String
    private val first get() = AccountContext(app, FIRST_ACCOUNT)
    private val work get() = AccountContext(app, second)
    private val both get() = listOf(first, work)
    private val now = System.currentTimeMillis()
    private val scopes = mutableListOf<CoroutineScope>()

    @Before
    fun twoAccounts() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // What was notified outlives a test, with the process.
        NotificationRouter.onSignedOut(first)
        registry.signedIn(FIRST_ACCOUNT, "@alice:example.org")
        registry.setProfile(FIRST_ACCOUNT, "Alice", null)
        second = registry.prepare()
        registry.signedIn(second, "@a.moreau:work.example.com")
        registry.setProfile(second, "Alice at work", null)
        registry.activate(FIRST_ACCOUNT)
    }

    @After
    fun end() {
        scopes.forEach { it.cancel() }
        BrowserSignIns.waiting?.let(BrowserSignIns::ended)
        NotificationRouter.openRoomId = null
        NotificationRouter.openAccountId = FIRST_ACCOUNT
        NotificationRouter.activityResumed = false
    }

    private fun room(id: String = ROOM, name: String = "Climbing", at: Long? = now - 60_000) =
        MatrixRoom(id, name, encrypted = true, direct = false, lastMessage = "See you there", lastTimestampMillis = at)

    private fun shown(id: Int = MessageNotifier.NOTIFICATION_ID): Map<String, StatusBarNotification> =
        app.getSystemService(NotificationManager::class.java).activeNotifications.filter { it.id == id }.associateBy { it.tag }

    private fun summaries() = app.getSystemService(NotificationManager::class.java).activeNotifications.filter { it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 }.map { it.tag }.toSet()
    private fun StatusBarNotification.subText() = notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()

    private fun message(eventId: String, thread: String? = null) = ParsedNotification.Message(ROOM, eventId, "@maya:example.org", "Maya", "Climbing", isGroup = true, body = "Hi", timestampMillis = 1, threadRoot = thread)

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "$what: ${shown().mapValues { it.value.subText() }}" }
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    // --- Snooze

    private val snoozed get() = mapOf(ROOM to ChatSettings(snooze = Snooze(now + 60_000, now)))

    @Test
    fun aConversationSnoozedInOneAccountStaysInTheOthersList() {
        val merged = mergeInboxes(listOf(AccountInbox(FIRST_ACCOUNT, listOf(room())), AccountInbox(second, listOf(room(), room("!new:example.org", "Newer", now)), settings = snoozed)))
        fun list(at: Long) = withSnoozes(merged.rooms, merged.settings, at)
        assertEquals(listOf("$second|!new:example.org", ROOM), inboxConversations(list(now), emptySet()).map { it.id })
        assertEquals(listOf("$second|$ROOM"), snoozedConversations(list(now), emptySet(), emptySet()).map { it.id })
        assertEquals("back at the top", listOf("$second|$ROOM", "$second|!new:example.org", ROOM), inboxConversations(list(now + 60_000), emptySet()).map { it.id })

        // The widget keeps to it as well, also once another account's rows are put in between.
        fun widget(account: AccountInbox, at: Long) = widgetConversations(withSnoozes(account.rooms, account.settings, at), emptySet(), emptySet())
        val theirs = AccountInbox(second, listOf(room("!new:example.org", "Newer", now), room()), settings = snoozed)
        assertEquals(listOf(second to "!new:example.org", FIRST_ACCOUNT to ROOM), mergeWidgetRows(mapOf(FIRST_ACCOUNT to widget(AccountInbox(FIRST_ACCOUNT, listOf(room())), now), second to widget(theirs, now))).map { it.accountId to it.roomId })
        // Both accounts are in it: one row, which opens in the first.
        assertEquals(FIRST_ACCOUNT to ROOM, mergeWidgetRows(mapOf(FIRST_ACCOUNT to widget(AccountInbox(FIRST_ACCOUNT, listOf(room())), now), second to widget(theirs, now + 60_000))).first().let { it.accountId to it.roomId })
    }

    private fun waiting(context: AccountContext) = WorkManager.getInstance(app).getWorkInfosByTag(SnoozeReturns.workTag(context)).get().count { !it.state.isFinished }

    @Test
    fun eachAccountsSnoozesHaveJobsOfTheirOwn() {
        both.forEach { SnoozeReturns.schedule(it, snoozed) }
        assertEquals("at the same minute", listOf(1, 1), both.map(::waiting))
        assertEquals("as an older Samtal named it", 1, WorkManager.getInstance(app).getWorkInfosForUniqueWork("snooze-return-${now + 60_000}").get().size)
        SnoozeReturns.clear(first)
        assertEquals(listOf(0, 1), both.map(::waiting))
        SnoozeReturns.clear(work)
        assertEquals(listOf(0, 0), both.map(::waiting))
    }

    private inner class Due : SnoozedAccount {
        var unread = emptyList<String>()
        var ended = emptyMap<String, Pair<Snooze, Snooze?>>()
        override suspend fun chatSettings() = mapOf(ROOM to ChatSettings(snooze = Snooze(now, now)))
        override suspend fun trashed() = emptySet<String>()
        override suspend fun blocked() = emptySet<String>()
        override suspend fun conversation(roomId: String) = room()
        override suspend fun markUnread(roomIds: List<String>) { unread = roomIds }
        override suspend fun endSnoozes(ended: Map<String, Pair<Snooze, Snooze?>>) { this.ended = ended }
    }

    @Test
    fun aSnoozeOfTheAccountNotOnScreenComesBackAsItsOwn() = runBlocking {
        // The first account has that very conversation open.
        NotificationRouter.openRoomId = ROOM
        NotificationRouter.activityResumed = true
        val theirs = Due()
        SnoozeReturns.bringBack(work, theirs, now)
        val back = shown().getValue("$second|$ROOM")
        assertEquals(setOf("$second|$ROOM"), shown().keys)
        assertEquals("Snoozed until now · Alice at work", back.subText())
        assertEquals(setOf(second), summaries())
        assertEquals(second, shadowOf(back.notification.contentIntent).savedIntent.getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID))
        assertEquals(listOf(ROOM), theirs.unread)
        assertTrue(theirs.ended.getValue(ROOM).second!!.returned)
        // Its own is in front of the user already; and each account says it once.
        val mine = Due()
        SnoozeReturns.bringBack(first, mine, now)
        assertEquals(setOf("$second|$ROOM"), shown().keys)
        assertTrue(mine.unread.isEmpty())
        NotificationRouter.openRoomId = null
        SnoozeReturns.bringBack(first, Due(), now)
        assertEquals(setOf(ROOM, "$second|$ROOM"), shown().keys)
        // Opening it takes its notification away, with the group's.
        MessageNotifier.cancel(work, ROOM)
        assertEquals(setOf(ROOM), shown().keys)
        assertEquals(setOf(FIRST_ACCOUNT), summaries())
    }

    @Test
    fun aSnoozeOfAnAccountKeptQuietComesBackWithoutANotification() = runBlocking {
        registry.setNotifies(second, false)
        val theirs = Due()
        SnoozeReturns.bringBack(work, theirs, now)
        assertTrue(shown().isEmpty())
        assertEquals(listOf(ROOM), theirs.unread)
    }

    @Test
    fun aNotificationIsSnoozedByItsAccount() {
        both.forEach { MessageNotifier.showMessage(it, message("\$1"), "@me") }
        val intents = both.map { SnoozeActivity.intent(it, ROOM) }
        assertEquals("two intents, not one that changes", 2, intents.map { it.data }.toSet().size)
        val snooze = shown().getValue("$second|$ROOM").notification.actions.first { it.title == "Snooze" }
        Robolectric.buildActivity(SnoozeActivity::class.java, shadowOf(snooze.actionIntent).savedIntent).use { controller ->
            controller.setup()
            compose.onNodeWithText("Tomorrow", substring = true).performClick()
            compose.waitForIdle()
        }
        // Nobody is signed in here, so it fails; which account says so shows who tried.
        await("the account that snoozes") { shown().getValue("$second|$ROOM").subText() == "Couldn't snooze · Alice at work" }
        assertEquals("Alice", shown().getValue(ROOM).subText())
    }

    // --- Quiet hours

    @Test
    fun quietHoursOfOneAccountLeaveTheOtherAlone() {
        val always = QuietHours(enabled = true, startMinute = 0, endMinute = 0)
        QuietHoursStore.get(work).set("@a.moreau:work.example.com", always)
        fun quiet(context: AccountContext, user: String) = NotificationRouter.isQuiet(context, user, message("\$1"))
        assertTrue(quiet(work, "@a.moreau:work.example.com"))
        assertFalse(quiet(first, "@alice:example.org"))
        // What it decides is how each account's notification shows.
        MessageNotifier.showMessage(first, message("\$1"), "@alice:example.org", silent = quiet(first, "@alice:example.org"))
        MessageNotifier.showMessage(work, message("\$1"), "@a.moreau:work.example.com", silent = quiet(work, "@a.moreau:work.example.com"))
        assertEquals(Notification.GROUP_ALERT_CHILDREN, shown().getValue(ROOM).notification.groupAlertBehavior)
        assertEquals("silent, in its account's group", Notification.GROUP_ALERT_SUMMARY, shown().getValue("$second|$ROOM").notification.groupAlertBehavior)
        assertEquals("account-$second", shown().getValue("$second|$ROOM").notification.group)
        QuietHoursStore.get(first).set("@alice:example.org", always)
        QuietHoursStore.get(first).clear()
        assertTrue("signing out one leaves the other's", quiet(work, "@a.moreau:work.example.com"))
    }

    // --- Labels, spaces and networks

    private val signal = BridgedNetwork("signal", "Signal")

    @Test
    fun aLabelHidesAndSilencesOnlyInItsAccount() {
        val marks = RoomMarks(mapOf(ROOM to setOf("u.Fun")), mapOf("u.Fun" to LabelSettings(hidden = true, notifications = NotificationLevel.Off)))
        val mine = RoomMarks(mapOf(ROOM to setOf("u.Fun")))
        assertFalse(marks.allowNotification(ROOM, mention = true))
        assertTrue(mine.allowNotification(ROOM, mention = null))
        val merged = mergeInboxes(
            listOf(
                AccountInbox(FIRST_ACCOUNT, listOf(mine.applyTo(room())), labelSettings = mine.labelSettings),
                AccountInbox(second, listOf(marks.applyTo(room())), labelSettings = marks.labelSettings),
            ),
        )
        assertEquals(listOf(ROOM), inboxConversations(merged.rooms, emptySet()).map { it.id })
        val label = merged.groups.labels.single()
        assertEquals("one label, both conversations", "u.Fun" to 2, label.tag to label.conversations)
    }

    /** Each account's marks as they are kept for a cold start, asked for while nothing can be reached. */
    @Test
    fun eachAccountKeepsItsOwnMarks() {
        val saved = both.associate { context -> context.accountId to RoomMarks(labelSettings = mapOf("u.Fun" to LabelSettings(hidden = context.accountId == second)), labels = mapOf(ROOM to setOf("u.Fun"))) }
        val stores = both.map { context ->
            RoomMarkStore({ "@same:example.org" }, { _, _, _ -> error("offline") }, load = { org.json.JSONObject().put("marks", saved.getValue(context.accountId).toJson()).toString() }, save = { })
        }
        assertEquals(listOf(false, true), stores.map { it.current().applyTo(room()).hiddenByLabel })
        stores.last().close()
        assertEquals(listOf("u.Fun"), stores.first().current().labels.getValue(ROOM).toList())
        assertFalse(MatrixRepository.forAccount(app, second).roomMarks === MatrixRepository.forAccount(app, FIRST_ACCOUNT).roomMarks)
    }

    @Test
    fun spacesLabelsAndNetworksOfAllAccountsAreOneSetOfFilters() {
        val merged = mergeInboxes(
            listOf(
                AccountInbox(FIRST_ACCOUNT, listOf(room().copy(bridge = signal), room("!own", "Own", 5)), spaces = listOf(JoinedSpace("!s", "Club", setOf(ROOM), parentId = "!outer"), JoinedSpace("!outer", "Everything", setOf(ROOM, "!own")))),
                AccountInbox(second, listOf(room().copy(bridge = signal.copy(botId = "@bot")), room("!own", "Another", 4)), spaces = listOf(JoinedSpace("!s", "Club", setOf(ROOM)))),
            ),
        )
        assertEquals(listOf("!s", "!outer"), merged.groups.spaces.map { it.id })
        val club = merged.groups.spaces.first()
        assertEquals(setOf(ROOM, "$second|$ROOM"), club.roomIds)
        assertNull("not only inside a space the other account isn't in", club.parentId)
        assertEquals("a room of one account that has the same ID in the other", setOf(ROOM, "!own"), merged.groups.spaces.last().roomIds)
        assertEquals(1, merged.groups.networks.size)
    }

    // --- Nudges

    private fun question(id: String) = room(id, "Maya", now - 5 * 86_400_000L).copy(direct = true, dmUserId = "@maya:example.org", lastMessage = "Coming on Sunday?")

    @Test
    fun aNudgeIsDismissedInItsOwnAccountAndSwitchedOffInAll() {
        NudgeStore.get(work).dismiss(question(ROOM))
        assertTrue(NudgeStore.get(first).settings.value.dismissed.isEmpty())
        val merged = mergeInboxes(both.map { AccountInbox(it.accountId, listOf(question(ROOM)), dismissedNudges = NudgeStore.get(it).settings.value.dismissed) })
        fun nudged() = withNudges(merged.rooms, NudgeStore.get(first).settings.value.copy(dismissed = merged.dismissedNudges), emptySet(), LocalDate.now(), ZoneId.systemDefault()).filter { it.nudge != null }.map { it.id }
        assertEquals(listOf(ROOM), nudged())

        NudgeStore.get(work).setKinds(reply = false, followUp = true)
        assertFalse("the switches are the phone's", NudgeStore.get(first).settings.value.reply)
        assertEquals(emptyList<String>(), nudged())
        assertEquals("also after a restart", listOf(false, false), both.map { NudgeStore.open(it).settings.value.reply })
        assertEquals(listOf(0, 1), both.map { NudgeStore.open(it).settings.value.dismissed.size })
        NudgeStore.get(first).clearDismissed()
        assertEquals(1, NudgeStore.open(work).settings.value.dismissed.size)
        assertFalse(NudgeStore.open(first).settings.value.reply)
    }

    @Test
    fun whatOneAccountHasMutedOrScheduledSkipsOnlyItsNudge() {
        val merged = mergeInboxes(listOf(AccountInbox(FIRST_ACCOUNT, listOf(question(ROOM))), AccountInbox(second, listOf(question(ROOM), question("!b")), muted = setOf(ROOM), scheduled = setOf("!b"))))
        val nudged = withNudges(merged.rooms, NudgeSettings(), merged.muted + merged.scheduled, LocalDate.now()).filter { it.nudge != null }
        assertEquals(listOf(ROOM), nudged.map { it.id })
    }

    // --- Undo send

    private class Queue : ScheduledSender {
        val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
        override suspend fun enqueue(message: ScheduledMessage, part: ScheduledPart) { sent += part.text.orEmpty() }
        override suspend fun wasEnqueued(message: ScheduledMessage, part: ScheduledPart) = false
        override suspend fun awaitSent(message: ScheduledMessage) = true
    }

    @Test
    fun aMessageHeldInOneAccountGoesOutThereWhileTheOtherIsOnScreen() = runBlocking {
        var clock = now
        val queues = both.map { Queue() }
        val stores = both.zip(queues) { context, queue -> ScheduledMessages(context, queue, CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }) { clock } }
        val (mine, theirs) = stores
        val held = theirs.hold(ROOM, HeldDraft("from work", emptyList(), null, emptyList(), threadRoot = "\$root"), 600_000)
        // The first account shows; nothing of it is there, and it can't take it back or send it.
        assertTrue(mine.forRoom(ROOM).isEmpty())
        assertNull(mine.undo(held.id))
        clock += 600_000
        mine.sendDue()
        assertTrue(queues.all { it.sent.isEmpty() })
        theirs.sendDue()
        assertEquals(listOf(emptyList(), listOf("from work")), queues.map { it.sent.toList() })

        // Taken back in time where it was written; the other's own goes on.
        val again = theirs.hold(ROOM, HeldDraft("not this", emptyList(), null, emptyList()), 600_000)
        val own = mine.hold(ROOM, HeldDraft("mine", emptyList(), null, emptyList()), 600_000)
        assertEquals("not this", theirs.undo(again.id)?.text)
        assertNotNull(mine.find(own.id))
    }

    @Test
    fun aHeldMessagesJobAsksItsOwnAccount() = runBlocking {
        val held = ScheduledMessages.get(work).hold(ROOM, HeldDraft("from work", emptyList(), null, emptyList()), 0)
        val job = WorkManager.getInstance(app).getWorkInfosForUniqueWork("scheduled-send-${held.id}").get().single()
        assertEquals("waits for a connection", WorkInfo.State.ENQUEUED, job.state)
        suspend fun run(vararg input: Pair<String, Any?>) = TestListenableWorkerBuilder<ScheduledSendWorker>(app, workDataOf(ScheduledMessages.KEY_ID to held.id, *input)).setRunAttemptCount(ScheduledMessages.MAX_ATTEMPTS).build().doWork()
        assertEquals("the first account knows nothing of it", ListenableWorker.Result.success(), run())
        // Nobody is signed in here: the account that tried has it marked as not sent.
        assertEquals(ListenableWorker.Result.failure(), run(WORK_ACCOUNT to second))
        assertTrue(ScheduledMessages.get(work).find(held.id)!!.failed)
    }

    // --- Threads

    @Test
    fun theSameThreadNotifiesInEachAccount() {
        both.forEach {
            MessageNotifier.showMessage(it, message("\$1"), "@me")
            MessageNotifier.showMessage(it, message("\$2", thread = "\$root"), "@me")
        }
        val thread = MessageNotifier.tag(ROOM, "\$root")
        assertEquals(setOf(ROOM, thread, "$second|$ROOM", "$second|$thread"), shown().keys)
        val theirs = shown().getValue("$second|$thread")
        assertEquals("Thread · Alice at work", theirs.subText())
        val intents = theirs.notification.actions.filter { it.title != "Snooze" }.map { shadowOf(it.actionIntent).savedIntent } + shadowOf(theirs.notification.contentIntent).savedIntent
        assertTrue(intents.all { it.getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID) == second && it.getStringExtra(MessageNotifier.EXTRA_THREAD_ROOT) == "\$root" })
        // Read in one account: the other's thread, and this one's conversation, are still new.
        MessageNotifier.cancelThread(work, ROOM, "\$root")
        assertEquals(setOf(ROOM, thread, "$second|$ROOM"), shown().keys)
        MessageNotifier.cancel(first, ROOM)
        assertEquals(setOf("$second|$ROOM"), shown().keys)
        assertEquals(setOf(second), summaries())
    }

    // --- Signing out

    private fun use(context: AccountContext) {
        SnoozeReturns.schedule(context, snoozed)
        ScheduledMessages.get(context).hold(ROOM, HeldDraft("held", emptyList(), null, emptyList()), 600_000)
        NudgeStore.get(context).dismiss(question(ROOM))
        QuietHoursStore.get(context).set("@me", QuietHours(enabled = true, allowedPeople = setOf("@maya:example.org")))
        MessageReminders.get(context).set(MessageReminder(ROOM, "\$1", "Climbing", "Rope", now + 600_000))
    }

    /** Signing out deletes the account's key; Robolectric has no Android Keystore to delete it from. */
    private suspend fun withKeystore(action: suspend () -> Unit) {
        val provider = object : java.security.Provider("AndroidKeyStore", 1.0, "for tests") {}
        provider["KeyStore.AndroidKeyStore"] = "sun.security.provider.JavaKeyStore\$JKS"
        java.security.Security.addProvider(provider)
        try {
            action()
        } finally {
            java.security.Security.removeProvider(provider.name)
        }
    }

    /** How many of each thing [use] made the account still has. */
    private fun left(context: AccountContext) = listOf(
        waiting(context), ScheduledMessages.get(context).messages.value.size, NudgeStore.open(context).settings.value.dismissed.size,
        if (QuietHoursStore.get(context).of("@me").enabled) 1 else 0, MessageReminders.get(context).reminders.value.size,
        context.getSharedPreferences("quiet_hours", 0).all.size,
    )

    @Test
    fun signingOutOneAccountForgetsOnlyItsOwn() = runBlocking {
        both.forEach(::use)
        assertEquals(List(2) { List(6) { 1 } }, both.map(::left))
        withKeystore { MatrixRepository.forAccount(app, second).logout() }
        assertEquals(listOf(List(6) { 1 }, List(6) { 0 }), both.map(::left))
        assertEquals(listOf(FIRST_ACCOUNT), registry.state.value.accounts.map { it.id })
    }

    @Test
    fun signingOutTheFirstAccountLeavesTheOthersToo() = runBlocking {
        both.forEach(::use)
        NudgeStore.get(first).setKinds(reply = false, followUp = true)
        withKeystore { MatrixRepository.forAccount(app, FIRST_ACCOUNT).logout() }
        assertEquals(listOf(List(6) { 0 }, List(6) { 1 }), both.map(::left))
        assertFalse("a setting of the phone", NudgeStore.open(work).settings.value.reply)
        assertEquals(listOf(second), registry.state.value.accounts.map { it.id })
    }

    // --- Signing in through the browser

    private val callback = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("$OAUTH_REDIRECT_URI?code=abc&state=xyz"))

    /** No homeserver here, so the sign-in that takes the callback ends by saying so. */
    private fun tookTheCallback() = compose.onAllNodesWithText("This SSO sign-in has expired", substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theBrowserComesBackToTheAccountBeingAdded() {
        val joining = registry.prepare()
        BrowserSignIns.began(joining)
        // Meanwhile a notification opened another account.
        Robolectric.buildActivity(MainActivity::class.java).use { controller ->
            controller.setup()
            assertEquals(FIRST_ACCOUNT, controller.get().shownAccountId)
            controller.newIntent(callback)
            assertEquals(joining, controller.get().shownAccountId)
            compose.waitUntil(20_000) { shadowOf(android.os.Looper.getMainLooper()).idle(); tookTheCallback() }
            assertNull("taken once", controller.get().ssoCallback.value)
            assertNull("the account that asked took it", BrowserSignIns.waiting)
            assertEquals("still there to try again", joining, controller.get().shownAccountId)
        }
    }

    @Test
    fun theBrowserComesBackToAClosedWindow() {
        val joining = registry.prepare()
        BrowserSignIns.began(joining)
        Robolectric.buildActivity(MainActivity::class.java, callback).use { controller ->
            controller.create()
            assertEquals(joining, controller.get().shownAccountId)
            assertEquals(callback.data, controller.get().ssoCallback.value)
        }
        // Given up: an old page in the browser changes nothing.
        MatrixRepository.forAccount(app, joining).cancelSsoLogin()
        assertNull(BrowserSignIns.waiting)
        Robolectric.buildActivity(MainActivity::class.java, callback).use { controller ->
            controller.create()
            assertEquals(FIRST_ACCOUNT, controller.get().shownAccountId)
            assertNull(controller.get().ssoCallback.value)
        }
    }

    // --- How it shows

    private val calls = mutableListOf<String>()

    private fun show(dark: Boolean = false, content: @Composable () -> Unit) = compose.setContent {
        val choice = AccountChoice(
            listOf(AccountEntry(FIRST_ACCOUNT, "@alice:example.org", "Alice", unread = 0), AccountEntry(second, "@a.moreau:work.example.com", "Alice at work", unread = 1)),
            FIRST_ACCOUNT, onPick = {}, onAdd = {}, unified = true, onAll = {}, onOnly = {},
        )
        SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) { CompositionLocalProvider(LocalAccountChoice provides choice, LocalRowAccounts provides choice, content = content) }
    }

    private val actions = ConversationListActions(
        { _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }, {}, {},
        labels = LabelActions(set = { rooms, add, _ -> calls += "${rooms.map { it.id }} $add" }, change = { _, _ -> }, rename = { _, _ -> }, delete = {}),
        dismissNudge = { calls += "dismiss ${it.id}" },
    )

    private fun everything(): Pair<List<MatrixRoom>, ListGroups> {
        val hidden = RoomMarks(mapOf("!party" to setOf("u.Fun")), mapOf("u.Fun" to LabelSettings(hidden = true)))
        val merged = mergeInboxes(
            listOf(
                AccountInbox(FIRST_ACCOUNT, listOf(room().copy(bridge = signal, unreadCount = 2), room("!fun", "Quiz night", now - 90_000).copy(labels = setOf("u.Fun"))), spaces = listOf(JoinedSpace("!s", "Club", setOf(ROOM)))),
                AccountInbox(second, listOf(hidden.applyTo(room("!party", "Office party", now - 100_000)), room("!ask", "Lena", now).copy(bridge = signal, markedUnread = true), question("!maya")), spaces = listOf(JoinedSpace("!s", "Club", setOf("!maya")))),
            ),
        )
        return withNudges(merged.rooms, NudgeSettings(), emptySet(), LocalDate.now()) to merged.groups
    }

    @Composable
    private fun Inbox() {
        val (rooms, groups) = everything()
        HomeScreen(
            rooms = rooms, onOpen = { calls += "open ${it.id}" }, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> },
            onAccount = {}, onVerifyDevice = null, listActions = actions, groups = groups,
        )
    }

    @Test
    fun theOneListHasNudgesNetworksAndFiltersOfAllAccounts() {
        show { Inbox() }
        saveScreenshot(compose, "unified-features")
        compose.onNode(hasText("Received 5 days ago. Reply?", substring = true) and hasContentDescription("In Alice at work")).assertIsDisplayed()
        assertEquals("hidden by its account's label", 0, compose.onAllNodesWithText("Office party").fetchSemanticsNodes().size)
        compose.onNodeWithText("Quiz night").assertIsDisplayed()
        assertEquals("labels are changed in their account's list", 0, compose.onAllNodesWithContentDescription("Edit labels").fetchSemanticsNodes().size)

        compose.onNodeWithText("Fun").performScrollTo().performClick()
        compose.onNodeWithText("Office party").assertIsDisplayed()
        compose.onNodeWithText("Quiz night").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Lena").fetchSemanticsNodes().size)
        compose.onNodeWithText("Office party").performClick()
        assertEquals("open $second|!party", calls.last())
        compose.onNodeWithText("Fun").performClick()
        compose.onNodeWithText("Club").performScrollTo().performClick()
        compose.onNodeWithText("Climbing").assertIsDisplayed()
        compose.onNodeWithText("Maya").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Quiz night").fetchSemanticsNodes().size)
    }

    @Test
    @Config(fontScale = 2f)
    fun itFitsLargeTextInTheDark() {
        show(dark = true) { Inbox() }
        saveScreenshot(compose, "unified-features-large-dark")
        compose.onNodeWithText("Climbing").assertIsDisplayed()
    }

    @Test
    fun conversationsOfBothAccountsAreLabelledTogether() {
        val (rooms, groups) = everything()
        val picked = rooms.filter { it.name == "Quiz night" || it.name == "Lena" }
        val edits = LabelEdits(picked, groups.labels)
        assertEquals("on one of the two", androidx.compose.ui.state.ToggleableState.Indeterminate, edits.state(groups.labels.single()))
        edits.toggle(groups.labels.single())
        assertEquals(setOf("u.Fun"), edits.add)
        // A label that only one account has made, and put nowhere yet, is offered too.
        val unused = mergeInboxes(listOf(AccountInbox(FIRST_ACCOUNT), AccountInbox(second, labelSettings = mapOf("u.Later" to LabelSettings(hidden = true)))))
        assertEquals(listOf("u.Later"), unused.groups.labels.map { it.tag })
    }

    @Test
    fun theSnoozedPageSaysWhoseItIs() {
        val until = SnoozeFor(now + 3_600_000)
        show {
            SnoozedScreen(listOf(room("$second|$ROOM").copy(snoozedUntilMillis = until.untilMillis), room("!b", "Quiz night").copy(snoozedUntilMillis = until.untilMillis)), emptySet(), snooze = { room, choice -> calls += "${room.id} $choice" }, onOpen = { calls += "open ${it.id}" }, onBack = {})
        }
        saveScreenshot(compose, "unified-snoozed")
        compose.onNode(hasText("Climbing") and hasContentDescription("In Alice at work")).performClick()
        assertEquals(listOf("open $second|$ROOM"), calls)
    }

    @Test
    fun quietHoursSayWhoseTheyAre() {
        show { QuietHoursPage("@alice:example.org", emptyList(), onBack = {}) }
        saveScreenshot(compose, "accounts-quiet-hours")
        compose.onNodeWithText("@alice:example.org").assertIsDisplayed()
    }

    private companion object {
        const val ROOM = "!climbing:example.org"
    }
}
