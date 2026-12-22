package dev.send.matrix

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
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

    @After
    fun cleanUp() {
        // Later suites expect Alice alone.
        bobId?.let { id ->
            runCatching { runBlocking { MatrixRepository.forAccount(context, id).logout() } }
            registry.abandon(id)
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
            bob.passwordLogin(SYNAPSE_URL, BOB, DEMO_PASSWORD)
            bob.startSync()
        }
        assertEquals(listOf(aliceId, id), registry.state.value.accounts.map { it.id })
        waitForUi("Bob's session", 60_000) { bob.account.value?.userId == BOB }
        assertEquals(ALICE, alice.account.value?.userId)
        assertTrue(alice.isSyncStarted && bob.isSyncStarted)
        assertTrue(context.filesDir.resolve("accounts/$id/${MatrixRepository.STORE_DIR}").exists())

        // Each has a group the other is only invited to, and a draft in it.
        val stamp = System.currentTimeMillis()
        val aliceRoom = runBlocking(Dispatchers.IO) { alice.createEncryptedGroup("Alice's own $stamp", listOf(BOB)) }
        val bobRoom = runBlocking(Dispatchers.IO) { bob.createEncryptedGroup("Bob's own $stamp", listOf(ALICE)) }
        waitForUi("each account's own group", 60_000) { alice.joinedRooms.value.any { it.id == aliceRoom } && bob.joinedRooms.value.any { it.id == bobRoom } }
        assertTrue(alice.joinedRooms.value.none { it.id == bobRoom })
        assertTrue(bob.joinedRooms.value.none { it.id == aliceRoom })
        waitForUi("each invited by the other", 60_000) { alice.messageRequests.value.any { it.roomId == bobRoom } && bob.messageRequests.value.any { it.roomId == aliceRoom } }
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

    private fun waitForUi(what: String, timeoutMillis: Long, condition: () -> Boolean) {
        try {
            composeRule.waitUntil(timeoutMillis = timeoutMillis, condition = condition)
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Timed out waiting for $what; accounts=${registry.state.value}", timeout)
        }
    }
}
