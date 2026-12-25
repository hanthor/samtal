package dev.send.matrix

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.app.NotificationCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dev.send.matrix.notifications.MessageNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Alice and Bob signed in to the same Send against the local Synapse, each with a store, a sync and data of their own. */
@RunWith(AndroidJUnit4::class)
class ZZAccountsIntegrationTest {
    @get:Rule val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val registry get() = AccountRegistry.get(context)
    private var bobId: String? = null

    @Before
    fun oneAtATime() = registry.setUnified(false)

    @After
    fun cleanUp() {
        runCatching { runBlocking(Dispatchers.IO) { RestDevice(BOB).use { it.setAvatar("") } } }
        // Later suites expect Alice alone.
        registry.setUnified(false)
        bobId?.let { id ->
            runCatching { runBlocking { MatrixRepository.forAccount(context, id).logout() } }
            registry.abandon(id)
        }
        // Later suites expect no invitations either.
        runCatching {
            val alice = MatrixRepository.forAccount(context, registry.state.value.activeId)
            runBlocking { alice.messageRequests.value.forEach { alice.declineRequest(it.roomId) } }
        }
    }

    @Test
    fun twoAccountsSyncSideBySideAndSignOutApart() {
        composeRule.signInAsAliceIfNeeded()
        val aliceId = registry.state.value.activeId
        val alice = MatrixRepository.forAccount(context, aliceId)
        waitForUi("Alice's session", 60_000) { alice.account.value != null }

        val id = registry.prepare().also { bobId = it }
        val bob = MatrixRepository.forAccount(context, id)
        runBlocking(Dispatchers.IO) {
            RestDevice(BOB).use { it.setAvatar(BOB_PICTURE) }
            bob.passwordLogin(SYNAPSE_URL, BOB, DEMO_PASSWORD)
            bob.startSync()
        }
        assertEquals(listOf(aliceId, id), registry.state.value.accounts.map { it.id })
        waitForUi("Bob's session", 60_000) { bob.account.value?.userId == BOB }
        assertEquals(ALICE, alice.account.value?.userId)
        assertTrue(alice.isSyncStarted && bob.isSyncStarted)
        assertTrue(context.filesDir.resolve("accounts/$id/${MatrixRepository.STORE_DIR}").exists())
        // The list of accounts has the picture Bob set on another device.
        waitForUi("Bob's picture", 30_000) { registry.account(id)?.avatarUrl == BOB_PICTURE && bob.ownProfile.value?.avatarUrl == BOB_PICTURE }

        // Each has a group the other is only invited to, and a draft in it.
        val stamp = System.currentTimeMillis()
        val aliceRoom = runBlocking(Dispatchers.IO) { alice.createEncryptedGroup("Alice's own $stamp", listOf(BOB)) }
        val bobRoom = runBlocking(Dispatchers.IO) { bob.createEncryptedGroup("Bob's own $stamp", listOf(ALICE)) }
        waitForUi("each account's own group", 60_000) { alice.joinedRooms.value.any { it.id == aliceRoom } && bob.joinedRooms.value.any { it.id == bobRoom } }
        assertTrue(alice.joinedRooms.value.none { it.id == bobRoom })
        assertTrue(bob.joinedRooms.value.none { it.id == aliceRoom })
        waitForUi("each invited by the other", 60_000) { alice.messageRequests.value.any { it.roomId == bobRoom } && bob.messageRequests.value.any { it.roomId == aliceRoom } }
        // New chat knows each of them from the other's group, and finds them in the directory.
        val people = runBlocking(Dispatchers.IO) { kotlinx.coroutines.withTimeout(60_000) { knownPeople(context, listOf(alice, bob)).first { found -> found.any { it.userId == BOB && aliceId in it.knownTo } } } }
        assertTrue("$people", people.none { it.userId == BOB && id in it.knownTo })
        assertTrue(runBlocking(Dispatchers.IO) { searchDirectories(listOf(alice), "bob") }.any { it.userId == BOB })
        alice.setDraft(aliceRoom, "from Alice")
        bob.setDraft(bobRoom, "from Bob")
        waitForUi("the drafts kept", 10_000) { alice.loadSealed("drafts").orEmpty().contains("from Alice") && bob.loadSealed("drafts").orEmpty().contains("from Bob") }
        assertFalse(alice.loadSealed("drafts").orEmpty().contains("from Bob"))

        // The same account can't be there twice.
        val twice = registry.prepare()
        val refused = runCatching { runBlocking(Dispatchers.IO) { MatrixRepository.forAccount(context, twice).passwordLogin(SYNAPSE_URL, BOB, DEMO_PASSWORD) } }
        assertTrue("signed in twice", refused.exceptionOrNull()?.message.orEmpty().contains("already"))
        assertTrue(registry.abandon(twice))

        // Bob signs out: Alice goes on, also with a new start of her session.
        runBlocking(Dispatchers.IO) { bob.logout() }
        bobId = null
        assertEquals(listOf(aliceId), registry.state.value.accounts.map { it.id })
        assertFalse(context.filesDir.resolve("accounts/$id").exists())
        assertTrue(alice.isSyncStarted)
        assertEquals("from Alice", alice.drafts.value[aliceRoom])
        runBlocking(Dispatchers.IO) {
            alice.close()
            assertTrue(alice.restore())
            alice.startSync()
        }
        waitForUi("Alice's conversations after a restart", 60_000) { alice.joinedRooms.value.any { it.id == aliceRoom } }
    }

    @Test
    fun anAccountOffScreenNotifiesAndAnswersAsItself() {
        composeRule.signInAsAliceIfNeeded()
        val aliceId = registry.state.value.activeId
        val alice = MatrixRepository.forAccount(context, aliceId)
        waitForUi("Alice's session", 60_000) { alice.account.value != null }
        val id = registry.prepare().also { bobId = it }
        val bob = MatrixRepository.forAccount(context, id)
        runBlocking(Dispatchers.IO) {
            bob.passwordLogin(SYNAPSE_URL, BOB, DEMO_PASSWORD)
            bob.startSync()
        }
        composeRule.runOnUiThread { composeRule.activity.showAccount(aliceId) }
        val stamp = System.currentTimeMillis()
        val roomId = runBlocking(Dispatchers.IO) { alice.createEncryptedGroup("Both of us $stamp", listOf(BOB)) }
        waitForUi("Bob's invitation", 60_000) { bob.messageRequests.value.any { it.roomId == roomId } }
        runBlocking(Dispatchers.IO) { bob.acceptRequest(roomId) }
        waitForUi("Bob in the group", 60_000) { bob.joinedRooms.value.any { it.id == roomId } }

        runBlocking(Dispatchers.IO) { alice.sendNotificationReply(roomId, "To Bob $stamp") }
        waitForUi("Bob's notification", 60_000) { notification("$id|$roomId")?.let { "To Bob $stamp" in texts(it) } == true }
        assertTrue("Alice was told of her own message", notification(roomId) == null)

        // The inline reply goes out as Bob, and notifies Alice in the same room.
        val reply = checkNotNull(notification("$id|$roomId")).notification.actions.first { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
        val fillIn = Intent().also { RemoteInput.addResultsToIntent(reply.remoteInputs, it, Bundle().apply { putCharSequence(MessageNotifier.REMOTE_INPUT_REPLY, "From Bob $stamp") }) }
        reply.actionIntent.send(context, 0, fillIn)
        waitForUi("Alice's notification", 60_000) { notification(roomId)?.let { "From Bob $stamp" in texts(it) } == true }
        assertTrue("two accounts, two notifications", notification("$id|$roomId") != null)
    }

    @Test
    fun oneListShowsBothAccountsAndSwitchingKeepsWhatWasTyped() {
        composeRule.signInAsAliceIfNeeded()
        val aliceId = registry.state.value.activeId
        val alice = MatrixRepository.forAccount(context, aliceId)
        waitForUi("Alice's session", 60_000) { alice.account.value != null }
        val id = registry.prepare().also { bobId = it }
        val bob = MatrixRepository.forAccount(context, id)
        runBlocking(Dispatchers.IO) {
            bob.passwordLogin(SYNAPSE_URL, BOB, DEMO_PASSWORD)
            bob.startSync()
        }
        composeRule.runOnUiThread { composeRule.activity.showAccount(aliceId) }
        val stamp = System.currentTimeMillis()
        val aliceRoom = runBlocking(Dispatchers.IO) { alice.createEncryptedGroup("Hers $stamp", listOf(BOB)) }
        val bobRoom = runBlocking(Dispatchers.IO) { bob.createEncryptedGroup("His $stamp", listOf(ALICE)) }
        waitForUi("each account's group", 60_000) { alice.joinedRooms.value.any { it.id == aliceRoom } && bob.joinedRooms.value.any { it.id == bobRoom } }
        waitForUi("Alice's list alone", 60_000) { has("Hers $stamp") && !has("His $stamp") }

        composeRule.onNodeWithContentDescription("Account").performClick()
        composeRule.onNodeWithText("All accounts").performScrollTo().performClick()
        // Only the rows on screen exist, and how many fit depends on what stands above them (a session to verify, say).
        waitForUi("both in one list", 60_000) { scrolledTo("His $stamp") && scrolledTo("Hers $stamp") }
        composeRule.auditShot("live-unified")

        // Alice's conversation, with something typed in it; then Bob's, each saying who writes.
        // The row itself: at the bottom edge the Start chat button lies over it.
        composeRule.onNodeWithText("Hers $stamp").performSemanticsAction(SemanticsActions.OnClick)
        waitForUi("Alice's conversation", 60_000) { has("From ", substring = true) && composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNode(hasSetTextAction()).performTextInput("not sent $stamp")
        waitForUi("the text in the composer", 10_000) { has("not sent $stamp") }
        composeRule.runOnUiThread { composeRule.activity.openConversationOf(id, bobRoom) }
        waitForUi("Bob's conversation", 60_000) { composeRule.activity.shownAccountId == id && has("His $stamp") && composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        assertFalse("Alice's text shows in Bob's conversation", has("not sent $stamp"))
        composeRule.onNode(hasSetTextAction()).performTextInput("from Bob $stamp")
        composeRule.onNodeWithContentDescription("Send").performClick()
        waitForUi("Bob's message kept by his account", 60_000) { bob.joinedRooms.value.first { it.id == bobRoom }.lastMessage.orEmpty().contains("from Bob $stamp") }
        composeRule.runOnUiThread { composeRule.activity.showAccount(aliceId) }
        waitForUi("what Alice typed", 60_000) { has("not sent $stamp") }

        // Off again: one account at a time.
        composeRule.runOnUiThread {
            registry.setUnified(false)
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        waitForUi("Alice's list alone again", 60_000) { has("Hers $stamp") && !has("His $stamp") }
    }

    /** Both are in the group; what Bob does with it on his homeserver account leaves Alice's as it is. */
    @Test
    fun oneSnoozesAndLabelsASharedConversationTheOtherKeepsIt() {
        composeRule.signInAsAliceIfNeeded()
        val aliceId = registry.state.value.activeId
        val alice = MatrixRepository.forAccount(context, aliceId)
        waitForUi("Alice's session", 60_000) { alice.account.value != null }
        val id = registry.prepare().also { bobId = it }
        val bob = MatrixRepository.forAccount(context, id)
        runBlocking(Dispatchers.IO) {
            bob.passwordLogin(SYNAPSE_URL, BOB, DEMO_PASSWORD)
            bob.startSync()
        }
        composeRule.runOnUiThread { composeRule.activity.showAccount(aliceId) }
        val stamp = System.currentTimeMillis()
        val roomId = runBlocking(Dispatchers.IO) { alice.createEncryptedGroup("Shared $stamp", listOf(BOB)) }
        waitForUi("Bob's invitation", 60_000) { bob.messageRequests.value.any { it.roomId == roomId } }
        runBlocking(Dispatchers.IO) { bob.acceptRequest(roomId) }
        waitForUi("Bob in the group", 60_000) { bob.joinedRooms.value.any { it.id == roomId } }

        composeRule.runOnUiThread { registry.setUnified(true) }
        /** One row for the group, which says whether both accounts are in it. */
        fun listed(both: Boolean): Boolean {
            val rows = composeRule.onAllNodes(hasText("Shared $stamp")).fetchSemanticsNodes().size
            val shared = composeRule.onAllNodes(hasText("Shared $stamp") and hasContentDescription(" and ", substring = true)).fetchSemanticsNodes().size
            return rows == 1 && shared == (if (both) 1 else 0)
        }
        waitForUi("one row for both", 60_000) { listed(both = true) }
        runBlocking(Dispatchers.IO) {
            bob.snooze(listOf(roomId), SnoozeFor(System.currentTimeMillis() + 3_600_000))
            bob.roomMarks.setLabels(listOf(roomId), setOf("u.Bobs"), emptySet())
        }
        waitForUi("the group for Alice only", 60_000) { listed(both = false) }
        assertTrue(alice.chatSettings.value?.get(roomId)?.snooze == null)
        assertTrue(alice.roomMarks.current().labels[roomId].orEmpty().isEmpty())
        runBlocking(Dispatchers.IO) { bob.snooze(listOf(roomId), null) }
        waitForUi("the group for both again", 60_000) { listed(both = true) }

        // Written by Alice, sent by Bob: the picture in the composer changes the account and the text goes along.
        composeRule.onNodeWithText("Shared $stamp").performClick()
        waitForUi("the group open for Alice", 60_000) { composeRule.activity.shownAccountId == aliceId && composeRule.onAllNodesWithContentDescription("Change account", substring = true).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNode(hasSetTextAction()).performTextInput("From whom $stamp")
        composeRule.onNodeWithContentDescription("Change account", substring = true).performClick()
        waitForUi("Bob in the menu", 30_000) { has(BOB) }
        composeRule.onNodeWithText(BOB).performClick()
        waitForUi("the group open for Bob", 60_000) { composeRule.activity.shownAccountId == id && has("From whom $stamp") && composeRule.onAllNodesWithContentDescription("Send").fetchSemanticsNodes().isNotEmpty() }
        composeRule.auditShot("live-sender")
        composeRule.onNodeWithContentDescription("Send").performClick()
        waitForUi("the message as Bob's", 60_000) { bob.joinedRooms.value.first { it.id == roomId }.run { lastMessageOwn && "From whom $stamp" in lastMessage.orEmpty() } }
        assertTrue("nothing stays behind", alice.drafts.value[roomId].isNullOrEmpty())
    }

    private fun notification(tag: String): StatusBarNotification? =
        context.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.tag == tag && it.id == MessageNotifier.NOTIFICATION_ID }

    private fun texts(notification: StatusBarNotification): List<String> =
        NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification.notification)?.messages.orEmpty().map { it.text.toString() }

    @Test
    fun addsSwitchesAndSignsOutOnScreen() {
        composeRule.signInAsAliceIfNeeded()
        val aliceId = registry.state.value.activeId
        val alice = MatrixRepository.forAccount(context, aliceId)
        waitForUi("Alice's session", 60_000) { alice.account.value != null }

        composeRule.onNodeWithContentDescription("Account").performClick()
        composeRule.onNodeWithText("Add account").performScrollTo().performClick()
        waitForUi("the first sign-in page", 30_000) { has("Add another account") }
        composeRule.nameServer(SYNAPSE_URL)
        composeRule.onNode(hasSetTextAction() and hasText("Username")).performScrollTo().performTextInput(BOB)
        composeRule.onNode(hasSetTextAction() and hasText("Password")).performScrollTo().performTextInput(DEMO_PASSWORD)
        composeRule.onNode(signInButton).performClick()
        waitForUi("Bob's list", 60_000) { registry.state.value.active.userId == BOB && composeRule.onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isNotEmpty() }
        bobId = registry.state.value.activeId
        assertEquals(2, registry.state.value.accounts.size)

        // Back to Alice from the account page: her session never stopped.
        composeRule.onNodeWithContentDescription("Account").performClick()
        waitForUi("both accounts on the page", 30_000) { has(ALICE) && has(BOB) }
        composeRule.auditShot("live-accounts")
        composeRule.onNodeWithText(ALICE).performScrollTo().performClick()
        waitForUi("Alice shown", 30_000) { registry.state.value.activeId == aliceId && composeRule.activity.shownAccountId == aliceId }
        assertTrue(alice.isSyncStarted)

        // Bob's own page signs only him out.
        composeRule.runOnUiThread { composeRule.activity.showAccount(checkNotNull(bobId)) }
        waitForUi("Bob shown", 30_000) { composeRule.onAllNodesWithContentDescription("Account").fetchSemanticsNodes().isNotEmpty() && registry.state.value.activeId == bobId }
        composeRule.onNodeWithContentDescription("Account").performClick()
        // "bob" until his profile, with his name "Bob", has come.
        waitForUi("Bob's options", 30_000) { composeRule.onAllNodesWithContentDescription("Options for bob", ignoreCase = true).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithContentDescription("Options for bob", ignoreCase = true).performScrollTo().performClick()
        composeRule.onNodeWithText("Sign out").performClick()
        waitForUi("the question", 30_000) { has("Sign out anyway") || has("Sign out?") }
        composeRule.onNodeWithText(if (has("Sign out anyway")) "Sign out anyway" else "Sign out").performClick()
        waitForUi("Alice alone", 90_000) { registry.state.value.accounts.map { it.id } == listOf(aliceId) && composeRule.activity.shownAccountId == aliceId }
        bobId = null
        waitForUi("Alice's list", 30_000) { composeRule.onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(alice.isSyncStarted)
    }

    /** Brings the conversation list's row [text] on screen; false while the list has none. */
    private fun scrolledTo(text: String): Boolean = try {
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text))
        has(text)
    } catch (missing: AssertionError) {
        false
    }

    private fun has(text: String, substring: Boolean = false) = composeRule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()

    private fun waitForUi(what: String, timeoutMillis: Long, condition: () -> Boolean) {
        try {
            composeRule.waitUntil(timeoutMillis = timeoutMillis, condition = condition)
        } catch (timeout: ComposeTimeoutException) {
            throw composeRule.timedOut(what, "accounts=${registry.state.value} drafts=${registry.state.value.accounts.associate { it.id to MatrixRepository.forAccount(context, it.id).drafts.value }}", timeout)
        }
    }
}

private const val BOB_PICTURE = "mxc://send.test/bobspicture"
