package dev.send.matrix

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.NotificationManagerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.CreateRoomParameters
import org.matrix.rustcomponents.sdk.RoomPreset
import org.matrix.rustcomponents.sdk.RoomVisibility
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SqliteStoreBuilder

/**
 * Message requests against the local Synapse: Bob, an independent SDK client, invites Alice; she sees it in the app,
 * is notified, and accepts, declines or blocks. What became of each invitation is read from Synapse as Bob.
 */
@RunWith(AndroidJUnit4::class)
class ZZMessageRequestsIntegrationTest {
    @get:Rule val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = MatrixRepository.get(context)
    private var bob: Client? = null

    @After
    fun cleanUp() {
        // Later suites message Bob: never leave him blocked.
        runCatching { runBlocking { if (BOB in repository.refreshIgnoredUsers()) repository.unblockUser(BOB) } }
        runCatching { runBlocking(Dispatchers.IO) { bob?.logout() } }
        bob?.close()
    }

    @Test
    fun acceptDeclineAndBlockReachTheHomeserver() {
        composeRule.signInAsAliceIfNeeded()
        waitForUi("Alice's session", 60_000) { repository.account.value != null }
        startBob()
        val stamp = System.currentTimeMillis()

        // Accept: the request shows without a restart and notifies; the conversation opens.
        val accepted = bobInvites("Accept $stamp")
        openRequest("Accept $stamp", accepted)
        waitForUi("the invitation's notification", 30_000) { notified(accepted) }
        composeRule.auditShot("live-requests")
        composeRule.onNodeWithText("Accept").performClick()
        waitForUi("Alice joined on the homeserver", 60_000) { membership(accepted) == "join" }
        waitForUi("the accepted conversation open", 60_000) { NotificationRouter.visibleRoomId == accepted }
        waitForUi("the notification gone", 30_000) { !notified(accepted) }
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        waitForUi("the list", 30_000) { composeRule.onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isNotEmpty() }

        // Decline.
        val declined = bobInvites("Decline $stamp")
        openRequest("Decline $stamp", declined)
        composeRule.onNodeWithText("Decline").performClick()
        waitForUi("Alice declined on the homeserver", 60_000) { membership(declined) == "leave" }
        waitForUi("no request left", 30_000) { repository.messageRequests.value.none { it.roomId == declined } }
        assertTrue(repository.joinedRooms.value.none { it.id == declined })

        // Block, without a report.
        val blocked = bobInvites("Block $stamp")
        waitForUi("the third request", 60_000) { has("Invites you to “Block $stamp”") }
        composeRule.onNodeWithText("Block").performClick()
        composeRule.onNodeWithText("Report as spam").performClick()
        composeRule.onNodeWithText("Yes").performClick()
        waitForUi("Bob blocked", 60_000) { BOB in runBlocking { repository.refreshIgnoredUsers() } }
        waitForUi("Alice left on the homeserver", 60_000) { membership(blocked) == "leave" }
        waitForUi("the request gone", 30_000) { !has("Invites you to “Block $stamp”") }
    }

    private fun openRequest(name: String, roomId: String) {
        waitForUi("the request for $name", 60_000) { repository.messageRequests.value.any { it.roomId == roomId && it.inviterId == BOB && it.encrypted } }
        // One row, however many requests other tests left.
        waitForUi("the row above the list", 30_000) { has("Message request") || has("Message requests") }
        composeRule.onNodeWithText(if (has("Message request")) "Message request" else "Message requests").performClick()
        waitForUi("the request on its screen", 30_000) { has("Invites you to “$name”") }
    }

    private fun has(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun notified(roomId: String) =
        NotificationManagerCompat.from(context).activeNotifications.any { it.id == MessageNotifier.REQUEST_ID && it.tag == roomId }

    private fun waitForUi(what: String, timeoutMillis: Long, condition: () -> Boolean) {
        try {
            composeRule.waitUntil(timeoutMillis = timeoutMillis, condition = condition)
        } catch (timeout: ComposeTimeoutException) {
            throw composeRule.timedOut(what, "requests=${repository.messageRequests.value} ignored=${repository.ignoredUsers.value} sync=${repository.roomListServiceState.value}", timeout)
        }
    }

    private fun startBob() {
        val root = context.filesDir.resolve("matrix-requests-bob")
        root.deleteRecursively()
        root.mkdirs()
        bob = runBlocking(Dispatchers.IO) {
            ClientBuilder()
                .homeserverUrl(SYNAPSE_URL)
                .slidingSyncVersionBuilder(SlidingSyncVersionBuilder.UNSTABLE)
                .sqliteStore(SqliteStoreBuilder(root.resolve("store.db").absolutePath, "").key(ByteArray(32)))
                .sessionPaths(root.resolve("cache").absolutePath, root.resolve("crypto").absolutePath)
                .build()
                .also { it.login(BOB, DEMO_PASSWORD, "Send message requests test", null) }
        }
    }

    private fun bobInvites(name: String): String = runBlocking(Dispatchers.IO) {
        checkNotNull(bob).createRoom(
            CreateRoomParameters(
                name = name, topic = null, isEncrypted = true, isDirect = false, visibility = RoomVisibility.Private,
                preset = RoomPreset.PRIVATE_CHAT, invite = listOf(ALICE), avatar = null, powerLevelContentOverride = null,
                joinRuleOverride = null, historyVisibilityOverride = null, canonicalAlias = null, isSpace = false,
            ),
        )
    }

    /** Alice's membership of [roomId] as Synapse tells Bob. */
    private fun membership(roomId: String): String? = runCatching {
        fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8")
        val url = java.net.URL("$SYNAPSE_URL/_matrix/client/v3/rooms/${encode(roomId)}/state/m.room.member/${encode(ALICE)}")
        val connection = url.openConnection() as java.net.HttpURLConnection
        try {
            connection.setRequestProperty("Authorization", "Bearer ${checkNotNull(bob).session().accessToken}")
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            org.json.JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).getString("membership")
        } finally {
            connection.disconnect()
        }
    }.getOrNull()
}
