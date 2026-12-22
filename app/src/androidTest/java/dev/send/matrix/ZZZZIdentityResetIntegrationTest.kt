package dev.send.matrix

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.AuthData
import org.matrix.rustcomponents.sdk.AuthDataPasswordDetails
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.CrossSigningResetAuthType
import org.matrix.rustcomponents.sdk.IdentityStatusChange
import org.matrix.rustcomponents.sdk.IdentityStatusChangeListener
import org.matrix.rustcomponents.sdk.RecoveryState
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SqliteStoreBuilder
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.VerificationState
import uniffi.matrix_sdk_crypto.IdentityState as SdkIdentityState

/**
 * A new recovery key and a new identity against Synapse, and what each side sees of the other's. Dana (the app) and Erin
 * (an SDK client) exist for this class alone and it signs Dana out again, so no other test's identity or key changes.
 */
@RunWith(AndroidJUnit4::class)
class ZZZZIdentityResetIntegrationTest {
    @get:Rule(order = 0)
    val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = MatrixRepository.get(context)
    private val clients = mutableListOf<Pair<Client, SyncService>>()
    private var erinRoom: Room? = null
    private var watching: TaskHandle? = null
    private val seenByErin = ConcurrentHashMap<String, SdkIdentityState>()

    @After
    fun leaveNothingBehind() {
        watching?.close()
        erinRoom?.close()
        clients.forEach { (client, sync) -> sync.stopAndClose(); client.close() }
        runBlocking { runCatching { repository.logout() } }
    }

    @Test
    fun aNewRecoveryKeyAndANewIdentity() {
        // Whoever an earlier test left signed in.
        composeRule.waitUntil(60_000) { shows("Get started") || listShown() }
        if (!shows("Get started")) signOut()
        composeRule.signInAs(DANA)
        waitForSecurity("Dana's first device", VerificationState.VERIFIED, RecoveryState.DISABLED)

        // 1. Recovery, then another key for it.
        openSecurity()
        composeRule.onNodeWithText("Set up recovery").performScrollTo().performClick()
        val firstKey = saveShownKey()
        waitForSecurity("recovery", VerificationState.VERIFIED, RecoveryState.ENABLED)
        composeRule.onNodeWithText("Change recovery key").performScrollTo().performClick()
        composeRule.onNodeWithText("Make a new key").performScrollTo().performClick()
        val secondKey = saveShownKey()
        assertNotEquals(firstKey, secondKey)
        closeSecurity()

        // The homeserver's backup opens with the new key only, on a device that knows neither.
        val otherDevice = signIn(DANA, "dana-second")
        otherDevice.encryption().use { encryption ->
            assertTrue("The old key should be refused", runBlocking(Dispatchers.IO) { runCatching { encryption.recover(firstKey) } }.isFailure)
            runBlocking(Dispatchers.IO) { encryption.recover(secondKey) }
            waitFor("the new key to verify the second device", 60_000) { encryption.verificationState() == VerificationState.VERIFIED }
        }

        // 2. Erin resets hers: Dana is told in the conversation, and OK goes on with the new one.
        val erin = signIn(ERIN, "erin")
        val name = "Identities ${System.currentTimeMillis()}"
        val roomId = runBlocking { repository.createEncryptedGroup(name, listOf(ERIN)) }
        erinRoom = runBlocking(Dispatchers.IO) { erin.joinWhenSynced(roomId) }
        waitFor("the conversation", 60_000) { shows(name) }
        composeRule.onNodeWithText(name).performClick()
        waitFor("Dana to know Erin's identity", 60_000) { runBlocking { runCatching { identityFor(ERIN) }.getOrNull() } != null }
        runBlocking(Dispatchers.IO) {
            erin.encryption().use { encryption ->
                val handle = checkNotNull(encryption.resetIdentity()) { "Synapse should want Erin's password" }
                handle.use {
                    val type = it.authType() as CrossSigningResetAuthType.Uiaa
                    it.reset(AuthData.Password(AuthDataPasswordDetails(ERIN, DEMO_PASSWORD, type.info.session)))
                }
            }
        }
        waitFor("the notice about Erin", 90_000) { composeRule.onAllNodesWithText("identity changed", substring = true).fetchSemanticsNodes().isNotEmpty() }
        composeRule.auditShot("identity-changed")
        composeRule.onNodeWithText("OK").performClick()
        waitFor("the notice to go", 60_000) { composeRule.onAllNodesWithText("identity changed", substring = true).fetchSemanticsNodes().isEmpty() }

        // 3. Dana signs in on a new device with nothing left to verify it, and starts over.
        val oldIdentity = runBlocking(Dispatchers.IO) { checkNotNull(erin.encryption().use { it.userIdentity(DANA, true) }).use { it.masterKey() } }
        watching = runBlocking(Dispatchers.IO) {
            checkNotNull(erinRoom).subscribeToIdentityStatusChanges(object : IdentityStatusChangeListener {
                override fun call(identityStatusChange: List<IdentityStatusChange>) = identityStatusChange.forEach { seenByErin[it.userId] = it.changedTo }
            })
        }
        signOut()
        composeRule.signInAs(DANA)
        waitForSecurity("Dana's new device", VerificationState.UNVERIFIED, RecoveryState.INCOMPLETE)
        openSecurity()
        composeRule.onNodeWithText("Reset identity").performScrollTo().performClick()
        composeRule.onNode(isToggleable()).performScrollTo().performClick()
        composeRule.onNodeWithText("Delete backup and reset").performScrollTo().performClick()
        waitFor("the password page", 60_000) { composeRule.onAllNodesWithTag(RESET_PASSWORD_TAG).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag(RESET_PASSWORD_TAG).performTextInput("not the password")
        composeRule.onNodeWithText("Reset identity").performScrollTo().performClick()
        waitFor("the wrong password to be refused", 60_000) { shows("That password isn't right.") }
        composeRule.onNodeWithTag(RESET_PASSWORD_TAG).performTextReplacement(DEMO_PASSWORD)
        composeRule.onNodeWithText("Reset identity").performScrollTo().performClick()
        waitFor("the new identity", 90_000) { composeRule.onAllNodesWithText("You have a new identity", substring = true).fetchSemanticsNodes().isNotEmpty() }
        waitForSecurity("the reset device", VerificationState.VERIFIED, RecoveryState.DISABLED)

        // Erin sees another identity, and is told so.
        waitFor("Erin to be told", 90_000) { seenByErin[DANA] == SdkIdentityState.PIN_VIOLATION }
        val newIdentity = runBlocking(Dispatchers.IO) { checkNotNull(erin.encryption().use { it.userIdentity(DANA, true) }).use { it.masterKey() } }
        assertNotEquals(oldIdentity, newIdentity)

        // The key from before opens nothing any more, and recovery can be set up again.
        val third = signIn(DANA, "dana-third")
        third.encryption().use { encryption -> assertTrue(runBlocking(Dispatchers.IO) { runCatching { encryption.recover(secondKey) } }.isFailure) }
        composeRule.onNodeWithText("Set up recovery").performScrollTo().performClick()
        assertNotEquals(secondKey, saveShownKey())
        waitForSecurity("recovery for the new identity", VerificationState.VERIFIED, RecoveryState.ENABLED)
        assertEquals(DANA, repository.account.value?.userId)
    }

    private suspend fun identityFor(userId: String): String? = repository.requireEncryption().userIdentity(userId, true)?.use { it.masterKey() }

    private fun shows(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun listShown() = composeRule.onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isNotEmpty()

    /** As after a lost phone: this device's store is gone. */
    private fun signOut() {
        runBlocking { repository.logout() }
        composeRule.activityRule.scenario.recreate()
        // Setup goes on where the server was chosen, as after a session that ended elsewhere.
        waitFor("setup", 60_000) { shows("Get started") || shows("Use username and password") }
        while (!shows("Get started")) {
            composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitForIdle()
        }
    }

    private fun openSecurity() {
        composeRule.onNodeWithContentDescription("Account").performClick()
        composeRule.onNodeWithText("Security").performClick()
        waitFor("the Security page", 30_000) { shows("This device") }
    }

    private fun closeSecurity() {
        composeRule.onAllNodesWithContentDescription("Back").onLast().performClick()
        waitFor("the list", 30_000) { !shows("This device") }
    }

    /** Reads the key on screen, says it was saved, and leaves its page. */
    private fun saveShownKey(): String {
        waitFor("a recovery key", 120_000) { composeRule.onAllNodesWithTag(RECOVERY_KEY_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val key = composeRule.onNodeWithTag(RECOVERY_KEY_TAG, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }
        assertTrue(key.isNotBlank())
        composeRule.onNodeWithText("I've saved my recovery key").performScrollTo().performClick()
        composeRule.onNodeWithText("Done").performScrollTo().performClick()
        waitFor("the key to be gone", 30_000) { !shows("Save your recovery key") }
        return key
    }

    private fun waitForSecurity(what: String, verification: VerificationState, recovery: RecoveryState) =
        waitFor(what, 120_000) { repository.verificationState.value == verification && repository.recoveryState.value == recovery }

    private fun waitFor(what: String, timeoutMillis: Long, condition: () -> Boolean) {
        try {
            composeRule.waitUntil(timeoutMillis = timeoutMillis, condition = condition)
        } catch (timeout: ComposeTimeoutException) {
            throw composeRule.timedOut(what, "verification=${repository.verificationState.value} recovery=${repository.recoveryState.value} seenByErin=$seenByErin", timeout)
        }
    }

    private fun signIn(user: String, folder: String): Client {
        val root = context.filesDir.resolve("matrix-reset-$folder")
        root.deleteRecursively()
        root.mkdirs()
        return runBlocking(Dispatchers.IO) {
            val client = ClientBuilder()
                .homeserverUrl(SYNAPSE_URL)
                .slidingSyncVersionBuilder(SlidingSyncVersionBuilder.UNSTABLE)
                .sqliteStore(SqliteStoreBuilder(root.resolve("store.db").absolutePath, "").key(ByteArray(32)))
                .sessionPaths(root.resolve("cache").absolutePath, root.resolve("crypto").absolutePath)
                .autoEnableCrossSigning(true)
                .build()
            client.login(user, DEMO_PASSWORD, "Send identity reset test", null)
            val sync = client.syncService().finish()
            clients += client to sync
            sync.start()
            client.encryption().use { it.waitForE2eeInitializationTasks() }
            client
        }
    }
}
