package dev.send.matrix

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.NotificationManagerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dev.send.matrix.notifications.MessageNotifier
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Snooze against the local Synapse: the app's snooze is in Alice's account data, one that another of her devices sets
 * (played by REST calls with a login of its own) hides the conversation here too, and it comes back on time, marked
 * unread for every device and with a notification.
 */
@RunWith(AndroidJUnit4::class)
class ZZSnoozeIntegrationTest {
    @get:Rule val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = MatrixRepository.get(context)
    private var token: String? = null

    private val bob by lazy { BobClient(context, "matrix-snooze-bob") }

    @After
    fun cleanUp() {
        bob.close()
        token?.let { runCatching { http("POST", "/_matrix/client/v3/logout", "{}") } }
    }

    @Test
    fun hidesOnEveryDeviceAndComesBackOnTime() {
        composeRule.signInAsAliceIfNeeded()
        waitForUi("Alice's session", 60_000) { repository.account.value != null }
        otherDeviceSignsIn()
        val name = "Snooze me ${System.currentTimeMillis()}"
        val roomId = runBlocking { repository.createEncryptedGroup(name, emptyList()) }
        waitForUi("the conversation in the list", 60_000) { listed(name) }

        // From here: out of the list, and in the account data for the other devices.
        composeRule.onNodeWithText(name).performTouchInput { longClick() }
        composeRule.onNodeWithContentDescription("Snooze").performClick()
        waitForUi("the times to choose from", 10_000) { listed("Snooze until") }
        composeRule.onNodeWithText("Tomorrow", substring = true).performClick()
        waitForUi("the snooze on the homeserver", 60_000) { (onServer(roomId)?.snooze?.untilMillis ?: 0L) > System.currentTimeMillis() }
        waitForUi("the row gone", 30_000) { !listed(name) }

        // The other device ends it, then snoozes it again for a short while.
        otherDeviceSnoozes(roomId, null)
        waitForUi("the row back", 60_000) { listed(name) }
        val until = System.currentTimeMillis() + 45_000
        otherDeviceSnoozes(roomId, Snooze(until, System.currentTimeMillis()))
        waitForUi("the row gone again", 40_000) { !listed(name) }

        // On time: back, unread on the homeserver, with a notification.
        waitForUi("the row back on time", 60_000) { listed(name) }
        assertEquals("not before its time", true, System.currentTimeMillis() >= until)
        waitForUi("the notification", 60_000) {
            NotificationManagerCompat.from(context).activeNotifications.any { it.tag == roomId && it.id == MessageNotifier.NOTIFICATION_ID }
        }
        waitForUi("the unread mark on the homeserver", 60_000) { markedUnreadOnServer(roomId) }
        waitForUi("the return noted for the other devices", 60_000) { onServer(roomId)?.snooze?.returned == true }
    }

    @Test
    fun aMessageBringsItBackUnlessItShouldStay() {
        composeRule.signInAsAliceIfNeeded()
        waitForUi("Alice's session", 60_000) { repository.account.value != null }
        otherDeviceSignsIn()
        val stamp = System.currentTimeMillis()
        val comesBack = runBlocking { repository.createEncryptedGroup("Comes back $stamp", listOf(BOB)) }
        val stays = runBlocking { repository.createEncryptedGroup("Stays $stamp", listOf(BOB)) }
        bob.start(comesBack, stays)
        waitForUi("both conversations", 60_000) { listed("Comes back $stamp") && listed("Stays $stamp") }
        val tomorrow = System.currentTimeMillis() + 86_400_000
        runBlocking {
            repository.snooze(listOf(comesBack), SnoozeFor(tomorrow))
            repository.snooze(listOf(stays), SnoozeFor(tomorrow, keep = true))
        }
        waitForUi("both gone", 30_000) { !listed("Comes back $stamp") && !listed("Stays $stamp") }
        assertEquals(listOf(false, true), listOf(comesBack, stays).map { onServer(it)?.snooze?.keep })

        bob.sends(stays, "Not now $stamp")
        waitForUi("the message in the one that stays", 60_000) { repository.joinedRooms.value.any { it.id == stays && it.lastMessage?.contains("Not now $stamp") == true } }
        bob.sends(comesBack, "Now $stamp")
        waitForUi("the other one back", 60_000) { listed("Comes back $stamp") }
        assertEquals("still away", false, listed("Stays $stamp"))
        assertEquals("and quiet", false, NotificationManagerCompat.from(context).activeNotifications.any { it.tag == stays })
        runBlocking { repository.snooze(listOf(stays), null) }
        waitForUi("unsnoozed", 30_000) { listed("Stays $stamp") }
        waitForUi("the snooze gone from the homeserver", 30_000) { onServer(stays)?.snooze == null }
    }

    private fun listed(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun waitForUi(what: String, timeoutMillis: Long, condition: () -> Boolean) {
        try {
            composeRule.waitUntil(timeoutMillis = timeoutMillis, condition = condition)
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Timed out waiting for $what; settings=${repository.chatSettings.value}", timeout)
        }
    }

    private fun otherDeviceSignsIn() {
        val body = JSONObject().put("type", "m.login.password").put("identifier", JSONObject().put("type", "m.id.user").put("user", ALICE))
            .put("password", DEMO_PASSWORD).put("initial_device_display_name", "Send snooze test (REST)")
        token = JSONObject(checkNotNull(http("POST", "/_matrix/client/v3/login", body.toString()))).getString("access_token")
    }

    private val chats get() = "/_matrix/client/v3/user/${encode(ALICE)}/account_data/${encode(MatrixRepository.CHAT_SETTINGS_EVENT_TYPE)}"

    private fun onServer(roomId: String): ChatSettings? = parseChatSettings(http("GET", chats, null))[roomId]

    private fun otherDeviceSnoozes(roomId: String, snooze: Snooze?) {
        val settings = parseChatSettings(http("GET", chats, null))
        checkNotNull(http("PUT", chats, chatSettingsJson(settings + (roomId to (settings[roomId] ?: ChatSettings()).copy(snooze = snooze)))))
    }

    /** `m.marked_unread`, or its unstable name. */
    private fun markedUnreadOnServer(roomId: String) = listOf("m.marked_unread", "com.famedly.marked_unread").any { type ->
        http("GET", "/_matrix/client/v3/user/${encode(ALICE)}/rooms/${encode(roomId)}/account_data/${encode(type)}", null)?.let { JSONObject(it).optBoolean("unread") } == true
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** The answer of a request that went well, otherwise null. */
    private fun http(method: String, path: String, body: String?): String? {
        val connection = URL("$SYNAPSE_URL$path").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = method
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            if (connection.responseCode in 200..299) connection.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            connection.disconnect()
        }
    }
}
