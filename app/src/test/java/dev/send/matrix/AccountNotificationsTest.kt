package dev.send.matrix

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.service.notification.StatusBarNotification
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.NotificationCompat
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import dev.send.matrix.calls.SystemCall
import dev.send.matrix.calls.SystemCallEnd
import dev.send.matrix.calls.TelecomCalls
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.MessagePictures
import dev.send.matrix.notifications.NotificationActionReceiver
import dev.send.matrix.notifications.NotificationRouter
import dev.send.matrix.notifications.NotificationsDialog
import dev.send.matrix.notifications.ParsedNotification
import dev.send.matrix.notifications.PushLog
import dev.send.matrix.notifications.PushRegistration
import dev.send.matrix.notifications.PushedEvent
import dev.send.matrix.notifications.accountLabel
import dev.send.matrix.notifications.accountNotifies
import dev.send.matrix.notifications.accountTag
import dev.send.matrix.notifications.asListed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What tells two accounts apart once a message or a call has left Send's own window. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class AccountNotificationsTest {
    @get:Rule val compose = createComposeRule()

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val registry get() = AccountRegistry.get(app)
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private lateinit var second: String

    @Before
    fun twoAccounts() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registry.signedIn(FIRST_ACCOUNT, "@alice:example.org")
        registry.setProfile(FIRST_ACCOUNT, "Alice", null)
        second = registry.prepare()
        registry.signedIn(second, "@a.moreau:work.example.com")
        registry.setProfile(second, "Alice at work", null)
        // Published shortcuts are remembered for the whole process, which the tests share, while the
        // system's side of them is reset between tests.
        MessageNotifier.clearAll(first)
    }

    private val first get() = AccountContext(app, FIRST_ACCOUNT)
    private val work get() = AccountContext(app, second)

    private fun message(eventId: String) = ParsedNotification.Message(ROOM, eventId, "@maya:example.org", "Maya", "Climbing", isGroup = true, body = "Hi", timestampMillis = 1)

    private fun shown(): List<StatusBarNotification> = manager.activeNotifications.toList()
    private fun messages() = shown().filter { it.id == MessageNotifier.NOTIFICATION_ID }.associateBy { it.tag }
    private fun summaries() = shown().filter { it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 }.map { it.tag }

    @Test
    fun theSameRoomInTwoAccountsNotifiesTwice() {
        MessageNotifier.showMessage(first, message("\$1"), "@alice:example.org")
        MessageNotifier.showMessage(work, message("\$1"), "@a.moreau:work.example.com")
        val both = messages()
        // The first account's keep the name they had before there were several.
        assertEquals(setOf(ROOM, "$second|$ROOM"), both.keys)
        val own = both.getValue(ROOM).notification
        val other = both.getValue("$second|$ROOM").notification
        // Neither says which account it is of, nor does what stands for each group.
        assertTrue(shown().all { it.subText() == null })
        assertNotEquals(own.group, other.group)
        assertNotEquals(own.shortcutId, other.shortcutId)
        assertEquals(setOf(FIRST_ACCOUNT, second), summaries().toSet())

        // Everything on it is for its account.
        val intents = other.actions.map { shadowOf(it.actionIntent).savedIntent } + shadowOf(other.contentIntent).savedIntent + shadowOf(other.bubbleMetadata!!.intent).savedIntent
        assertEquals("read, reply, snooze, open and the bubble", 5, intents.size)
        assertTrue(intents.all { it.getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID) == second && it.getStringExtra(MessageNotifier.EXTRA_ROOM_ID) == ROOM })

        MessageNotifier.cancel(work, ROOM)
        assertEquals(setOf(ROOM), messages().keys)
        assertEquals("the group goes with its last notification", listOf(FIRST_ACCOUNT), summaries())
    }

    private fun arrives(context: AccountContext, eventId: String) = NotificationRouter.showOnce(context, message(eventId), if (context.accountId == second) "@a.moreau:work.example.com" else "@alice:example.org")

    @Test
    fun aMessageInBothAccountsIsToldOnce() {
        arrives(first, "\$1")
        arrives(work, "\$1")
        assertEquals(setOf(ROOM), messages().keys)
        // Dismissed, then the other account's push comes late, and the same one again.
        MessageNotifier.cancel(first, ROOM)
        arrives(work, "\$1")
        arrives(first, "\$1")
        assertTrue(messages().isEmpty())
        // What only one of them gets is told as ever.
        arrives(work, "\$2")
        assertEquals(setOf("$second|$ROOM"), messages().keys)
        // Read as the other: read.
        MessageNotifier.cancelInAllAccounts(first, ROOM, null)
        assertTrue(messages().isEmpty())
    }

    @Test
    fun theNotificationIsOfTheAccountThatWritesThere() {
        val settings = SendSettings.get(app)
        settings.setSendAs(ROOM, second)
        try {
            arrives(first, "\$3")
            arrives(work, "\$3")
            assertEquals(setOf("$second|$ROOM"), messages().keys)
            assertTrue("told with a sound already", messages().values.single().notification.groupAlertBehavior != Notification.GROUP_ALERT_ALL)
            arrives(work, "\$4")
            arrives(first, "\$4")
            assertEquals(setOf("$second|$ROOM"), messages().keys)
        } finally {
            settings.forgetSender(second)
        }
    }

    @Test
    fun signingOutTakesOnlyItsOwnNotifications() {
        MessageNotifier.showMessage(first, message("\$1"), "@alice:example.org")
        MessageNotifier.showMessage(work, message("\$1"), "@a.moreau:work.example.com")
        MessageNotifier.showRequest(work, ParsedNotification.Request("!new:example.org", "@sam:example.org", "Sam", "Sam", direct = true))
        MessageNotifier.clearAll(work)
        assertEquals(setOf(ROOM, FIRST_ACCOUNT), shown().map { it.tag }.toSet())
    }

    @Test
    fun anActionIsCarriedOutByTheAccountItWasShownFor() {
        MessageNotifier.showMessage(first, message("\$1"), "@alice:example.org")
        MessageNotifier.showMessage(work, message("\$1"), "@a.moreau:work.example.com")
        val read = messages().getValue("$second|$ROOM").notification.actions.first { it.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ }
        NotificationActionReceiver().onReceive(app, shadowOf(read.actionIntent).savedIntent)
        // Nobody is signed in here, so it fails; which account says so shows who tried.
        await { messages().getValue("$second|$ROOM").subText() == "Couldn't mark as read" }
        assertNull(messages().getValue(ROOM).subText())
    }

    @Test
    fun aQuietAccountSaysNothingAndTheOtherStillDoes() = runBlocking {
        val request = ParsedNotification.Request("!new:example.org", "@sam:example.org", "Sam", "Sam", direct = true)
        registry.setNotifies(second, false)
        NotificationRouter.route(work, request)
        assertTrue(shown().isEmpty())
        NotificationRouter.route(first, request)
        assertEquals(listOf("!new:example.org"), shown().filter { it.id == MessageNotifier.REQUEST_ID }.map { it.tag })
        // What one account has shown is new to the other.
        registry.setNotifies(second, true)
        NotificationRouter.route(work, request)
        assertEquals(2, shown().count { it.id == MessageNotifier.REQUEST_ID })
        // And once is enough for each.
        MessageNotifier.clearAll(work)
        NotificationRouter.route(work, request)
        assertEquals(1, shown().count { it.id == MessageNotifier.REQUEST_ID })
    }

    @Test
    fun aThreadReplyWaitsAlsoWhileItsConversationIsOpen() = runBlocking {
        val threads = MatrixRepository.forAccount(app, second).threadReads
        fun reply(id: String, root: String) = message(id).copy(threadRoot = root, timestampMillis = System.currentTimeMillis() + 1_000)
        NotificationRouter.openRoomId = ROOM
        NotificationRouter.activityResumed = true
        NotificationRouter.openAccountId = second
        try {
            NotificationRouter.route(work, reply("\$1", "\$root"))
            assertTrue("it is on screen there", messages().isEmpty())
            assertEquals(setOf("\$root"), threads.waiting.value[ROOM].orEmpty().keys)
            NotificationRouter.openThreadRoot = "\$open"
            NotificationRouter.route(work, reply("\$2", "\$open"))
            assertEquals("the open thread is read", setOf("\$root"), threads.waiting.value[ROOM].orEmpty().keys)
        } finally {
            NotificationRouter.openRoomId = null
            NotificationRouter.activityResumed = false
            NotificationRouter.openThreadRoot = null
            NotificationRouter.openAccountId = FIRST_ACCOUNT
        }
    }

    private fun StatusBarNotification.subText() = notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()

    private fun await(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { shown().map { it.tag to it.subText() } }
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Test
    fun oneNotificationOfOneAccountHasNoSummary() {
        registry.left(second)
        MessageNotifier.showMessage(first, message("\$1"), "@alice:example.org")
        assertNull(messages().getValue(ROOM).notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertTrue(summaries().isEmpty())
    }

    private fun solid(color: Int) = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun senderPicture(tag: String = ROOM): Int {
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(messages().getValue(tag).notification)!!
        return (style.messages.last().person!!.icon!!.loadDrawable(app) as BitmapDrawable).bitmap.getPixel(72, 72)
    }

    @Test
    fun theSendersPictureIsOnTheirMessage() {
        registry.left(second)
        MessageNotifier.showMessage(first, message("\$1"), "@alice:example.org", pictures = MessagePictures(sender = solid(Color.RED), conversation = solid(Color.BLUE)))
        assertEquals(Color.RED, senderPicture())
        // Posted again without loading anything, it keeps what it had.
        MessageNotifier.showSentReply(first, ROOM, "On my way")
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(messages().getValue(ROOM).notification)!!
        assertEquals(Color.RED, (style.messages.first().person!!.icon!!.loadDrawable(app) as BitmapDrawable).bitmap.getPixel(72, 72))
    }

    private fun tapped(account: String = FIRST_ACCOUNT): Intent =
        shadowOf(shown().single { it.tag == account && it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 }.notification.contentIntent).savedIntent

    private fun from(room: String, eventId: String) = message(eventId).copy(roomId = room)

    @Test
    fun theGroupOfSeveralRoomsOpensTheListAndOfOneRoomThatRoom() {
        registry.left(second)
        MessageNotifier.showMessage(first, message("\$1"), "@alice:example.org")
        // A thread is of the same room.
        MessageNotifier.showMessage(first, message("\$2").copy(threadRoot = "\$root"), "@alice:example.org")
        assertEquals(MessageNotifier.ACTION_OPEN_CONVERSATION, tapped().action)
        assertEquals(ROOM, tapped().getStringExtra(MessageNotifier.EXTRA_ROOM_ID))

        MessageNotifier.showMessage(first, from(OTHER, "\$3"), "@alice:example.org")
        assertEquals(MainActivity.ACTION_OPEN_CHATS, tapped().action)
        assertNull(tapped().getStringExtra(MessageNotifier.EXTRA_ROOM_ID))
        // Each notification still opens its own.
        assertEquals(mapOf(ROOM to ROOM, "$ROOM thread \$root" to ROOM, OTHER to OTHER), messages().mapValues { shadowOf(it.value.notification.contentIntent).savedIntent.getStringExtra(MessageNotifier.EXTRA_ROOM_ID) })

        MessageNotifier.cancel(first, OTHER)
        assertEquals("one room is left", ROOM, tapped().getStringExtra(MessageNotifier.EXTRA_ROOM_ID))
        MessageNotifier.cancel(first, ROOM)
        assertTrue(shown().isEmpty())
    }

    @Test
    fun anInvitationWithAMessageOpensTheList() {
        registry.left(second)
        MessageNotifier.showMessage(first, message("\$1"), "@alice:example.org")
        MessageNotifier.showRequest(first, ParsedNotification.Request(OTHER, "@sam:example.org", "Sam", "Sam", direct = true))
        assertEquals(MainActivity.ACTION_OPEN_CHATS, tapped().action)
    }

    @Test
    fun eachAccountsGroupOpensItsOwnList() {
        MessageNotifier.showMessage(work, message("\$1"), "@a.moreau:work.example.com")
        assertEquals(ROOM, tapped(second).getStringExtra(MessageNotifier.EXTRA_ROOM_ID))
        MessageNotifier.showMessage(work, from(OTHER, "\$2"), "@a.moreau:work.example.com")
        assertEquals(MainActivity.ACTION_OPEN_CHATS, tapped(second).action)
        assertEquals(second, tapped(second).getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID))
    }

    @Test
    fun accountsAreToldApartByTheirServerAndByTheirIdOnTheSameOne() {
        // The same first name everywhere says nothing; the server does.
        registry.setProfile(second, "Alice", null)
        assertEquals("work.example.com", work.accountLabel())
        assertEquals("example.org", first.accountLabel())
        assertEquals("@alice:example.org", accountTag("@alice:example.org", listOf("@a.moreau:example.org"), "Alice"))
        // Until an account's ID is known, its name is all there is.
        assertEquals("Alice", accountTag(null, listOf("@a.moreau:work.example.com"), "Alice"))
    }

    @Test
    fun aBridgedChatIsNotifiedUnderTheNameTheListGivesIt() {
        val sdk = message("\$1").copy(roomName = "Maya, and 2 others", isGroup = true)
        val listed = sdk.asListed("Maya" to true)
        assertEquals("Maya", listed.roomName)
        assertFalse(listed.isGroup)
        assertTrue(sdk.asListed("Climbing" to false).isGroup)
        assertSame(sdk, sdk.asListed(null))
    }

    @Test
    fun theNotificationsThatAreUpAreKnownPerAccountAndThread() {
        MessageNotifier.showMessage(first, message("\$1"), "@alice:example.org")
        MessageNotifier.showMessage(work, message("\$2").copy(threadRoot = "\$root"), "@a.moreau:work.example.com")
        await { messages().size == 2 }
        assertEquals(listOf(ROOM to null), MessageNotifier.shown(first).map { it.roomId to it.threadRoot })
        assertEquals(listOf(ROOM to "\$root"), MessageNotifier.shown(work).map { it.roomId to it.threadRoot })
        assertEquals(message("\$1").timestampMillis, MessageNotifier.shown(first).single().newestMillis)
    }

    @Test
    fun aPushThatCannotBeReadStillNotifiesOnce() {
        runBlocking { NotificationRouter.notifyUnfetched(first, PushedEvent(ROOM, "\$lost")) }
        await { ROOM in messages() }
        val told = messages().getValue(ROOM).notification
        assertEquals("New message", NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(told)!!.messages.single().text.toString())
        assertTrue(PushLog.lines(first).last().endsWith("shown without its text"))
    }

    @Test
    fun thePushHistorySaysHowOldAMessageWas() {
        val sent = message("\$1")
        assertEquals(", sent 90 s ago", NotificationRouter.sentAgo(sent, sent.timestampMillis + 90_500))
        // A phone's clock behind the server's doesn't make a message from the future.
        assertEquals(", sent 0 s ago", NotificationRouter.sentAgo(sent, sent.timestampMillis - 5_000))
    }

    @Test
    fun thePushHistoryKeepsTheLatest() {
        repeat(70) { PushLog.add(first, "push $it") }
        val lines = PushLog.lines(first)
        assertEquals(60, lines.size)
        assertTrue(lines.last().endsWith(" push 69"))
    }

    // On 35 the calling library asks this unprocessed build for a field that Android doesn't have; it rings without it.
    @Test
    @Config(sdk = [35, 36])
    fun aCallRingsForEitherAccount() {
        fun ring(eventId: String) = ParsedNotification.IncomingCall(ROOM, eventId, "@maya:example.org", "Maya", "Climbing", ring = true, video = false, expiresAtMillis = System.currentTimeMillis() + 60_000)
        IncomingCalls.onIncomingCall(first, ring("\$a"))
        IncomingCalls.onIncomingCall(work, ring("\$b"))
        assertEquals(setOf(ROOM, "$second|$ROOM"), IncomingCalls.ringing.value.keys)
        val notification = shown().first { it.id == IncomingCalls.NOTIFICATION_ID && it.tag == "$second|$ROOM" }.notification
        assertEquals("Climbing", notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        val answer = IncomingCalls.answerIntent(work, ring("\$b"))
        assertEquals(second, answer.getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID))
        assertEquals(second, IncomingCalls.putCall(Intent(), ring("\$b"), second).getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID))

        // Declining is one account's business; answering takes the call, whoever else is in the room.
        IncomingCalls.stop(work, ROOM, SystemCallEnd.Rejected)
        assertEquals(setOf(ROOM), IncomingCalls.ringing.value.keys)
        IncomingCalls.onIncomingCall(work, ring("\$c"))
        IncomingCalls.stop(work, ROOM, end = null)
        assertTrue(IncomingCalls.ringing.value.isEmpty())
        assertTrue(shown().none { it.id == IncomingCalls.NOTIFICATION_ID })
    }

    @Test
    fun signingOutEndsOnlyItsOwnRingsMissedCallsAndShortcuts() {
        val here = listOf(first, work)
        fun ring(room: String, lifetime: Long) = ParsedNotification.IncomingCall(room, "\$$room", "@maya:example.org", "Maya", "Climbing", ring = true, video = false, expiresAtMillis = System.currentTimeMillis() + lifetime)
        here.forEach { IncomingCalls.onIncomingCall(it, ring("!missed:example.org", 200)) }
        await { shown().count { it.id == IncomingCalls.MISSED_NOTIFICATION_ID } == 2 }
        here.forEach {
            IncomingCalls.onIncomingCall(it, ring(ROOM, 60_000))
            MessageNotifier.showMessage(it, message("\$1"), "@me")
        }
        fun left() = here.map { context ->
            fun mine(key: String?) = key != null && splitAccountKey(key).first == context.accountId
            listOf(
                IncomingCalls.ringing.value.keys.count(::mine), shown().count { it.id == IncomingCalls.NOTIFICATION_ID && mine(it.tag) }, shown().count { it.id == IncomingCalls.MISSED_NOTIFICATION_ID && mine(it.tag) },
                androidx.core.content.pm.ShortcutManagerCompat.getDynamicShortcuts(app).count { mine(it.id) },
            )
        }
        assertEquals(List(2) { List(4) { 1 } }, left())
        MessageNotifier.clearAll(work)
        assertEquals(listOf(List(4) { 1 }, List(4) { 0 }), left())
        MessageNotifier.clearAll(first)
        assertEquals(List(2) { List(4) { 0 } }, left())
    }

    @Test
    fun telecomKeepsTheAccountsCallsApart() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val over = CompletableDeferred<Unit>()
        val calls = TelecomCalls({ _, _, _, _ -> over.await() }, scope, object : dev.send.matrix.calls.SystemCallRequests {
            override fun onAnswer(call: SystemCall) = Unit
            override fun onDisconnect(call: SystemCall, ringing: Boolean) = Unit
            override fun onMuted(call: SystemCall, muted: Boolean) = Unit
        })
        val call = SystemCall(ROOM, "Maya", null, video = false, incoming = true)
        calls.ring(call)
        assertFalse(calls.contains("$second|$ROOM"))
        calls.ring(call.copy(accountId = second))
        calls.end(ROOM, SystemCallEnd.Remote)
        assertFalse(calls.contains(ROOM))
        assertTrue(calls.contains("$second|$ROOM"))
        scope.cancel()
    }

    @Test
    fun eachAccountHasAPushInstance() {
        assertEquals("the registration of an older Samtal", "default", PushRegistration.instanceOf(FIRST_ACCOUNT))
        assertEquals(second, PushRegistration.accountOf(app, PushRegistration.instanceOf(second))?.accountId)
        assertEquals(FIRST_ACCOUNT, PushRegistration.accountOf(app, "default")?.accountId)
        registry.left(second)
        assertNull("a push for an account that signed out", PushRegistration.accountOf(app, second))
    }

    @Test
    fun anAccountCanBeKeptQuiet() {
        compose.setContent { SendTheme { NotificationsDialog(onDismiss = {}) } }
        System.getProperty("send.screenshots")?.takeIf { it.isNotBlank() }?.let { folder ->
            java.io.File(folder, "accounts-notifications.png").outputStream().use { compose.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        val switch = compose.onNode(isToggleable() and hasText("Alice at work"))
        switch.performScrollTo().assertIsOn().performClick()
        switch.assertIsOff()
        assertFalse(work.accountNotifies())
        assertTrue(first.accountNotifies())
        compose.onNodeWithText("Notify for").assertExists()
    }

    @Test
    fun theCallScreenNamesTheAccount() {
        compose.setContent { SendTheme { IncomingCallScreen("Maya", null, video = false, onAnswer = {}, onDecline = {}, account = "Alice at work") } }
        saveScreenshot(compose, "accounts-incoming-call")
        compose.onNodeWithText("To Alice at work").assertExists()
    }

    private companion object {
        const val ROOM = "!climbing:example.org"
        const val OTHER = "!baking:example.org"
    }
}
