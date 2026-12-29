package dev.send.matrix

import android.app.NotificationManager
import android.service.notification.StatusBarNotification
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationRouter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What needed a real phone to notice: the name a bridged chat notifies under, a notification that stays after its
 * conversation was read elsewhere, a badge that sticks, and messages taken for read below what is on screen. Against the
 * local Synapse, with the other side spoken for over the client-server API (after ZZAccountSecurityIntegrationTest,
 * whose signed-in Alice it continues).
 */
@RunWith(AndroidJUnit4::class)
class ZZReadingAndBridgesIntegrationTest {
    @get:Rule(order = 0)
    val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = MatrixRepository.get(context)
    private val notificationManager get() = context.getSystemService(NotificationManager::class.java)

    @Test
    fun aBridgedChatNotifiesUnderTheNameOfThePersonInIt() {
        signIn()
        val bot = Other("whatsappbot")
        val maya = Other("whatsapp_maya").also { it.named("Maya") }
        val bridge = JSONObject().put("type", "m.bridge").put("state_key", "ci").put(
            "content",
            JSONObject().put("bridgebot", bot.userId).put("protocol", JSONObject().put("id", "whatsapp").put("displayname", "WhatsApp"))
                .put("channel", JSONObject().put("id", "ci-maya")).put("com.beeper.room_type", "dm"),
        )
        val roomId = bot.creates(JSONObject().put("initial_state", JSONArray().put(bridge)), ALICE, maya.userId)
        maya.joins(roomId)
        alice().joins(roomId)
        waitForUi(90_000) { room(roomId)?.name == "Maya" }

        goHome()
        maya.says(roomId, "Over the bridge")
        val style = style(waitForMessage(roomId, "Over the bridge"))
        // Without m.direct it is still laid out as a group outside Beeper, under the name the list gives it.
        assertEquals("Maya", style.conversationTitle?.toString())
    }

    @Test
    fun whatIsReadElsewhereLosesItsNotificationAndItsBadge() {
        signIn()
        val maya = Other("whatsapp_maya")
        val roomId = maya.creates(JSONObject().put("name", "Read elsewhere ${System.currentTimeMillis()}"), ALICE)
        val alice = alice().also { it.joins(roomId) }
        waitFor("the conversation in the list", 90_000, ::roomsState) { room(roomId) != null }

        goHome()
        val root = maya.says(roomId, "Read me on the other device")
        waitForMessage(roomId, "Read me on the other device")
        maya.says(roomId, "A reply in a thread", threadRoot = root)
        // The other device reads the conversation, not the thread: the server goes on counting the reply.
        alice.reads(roomId, root, JSONObject().put("thread_id", "main"))
        comeBack()
        waitForUi(90_000) { notification(roomId) == null && room(roomId)?.unreadCount == 0 }
    }

    @Test
    fun messagesBelowTheScreenStayUnread() {
        signIn()
        val maya = Other("whatsapp_maya")
        val name = "Scroll check ${System.currentTimeMillis()}"
        val roomId = maya.creates(JSONObject().put("name", name), ALICE)
        alice().joins(roomId)
        repeat(MESSAGES) { maya.says(roomId, "Line $it") }
        waitFor("the conversation in the list", 90_000, ::roomsState) { room(roomId)?.lastMessage == "Line ${MESSAGES - 1}" }

        composeRule.onNodeWithText(name).performClick()
        // Not the list's preview of it: the conversation itself, with enough of it loaded to scroll through.
        waitForUi(90_000) { NotificationRouter.visibleRoomId == roomId && repository.messages.value.size > SCROLLED_UP + 5 }
        waitForUi(60_000) { room(roomId)?.unreadCount == 0 }
        composeRule.onNodeWithTag(TIMELINE_TAG).performScrollToIndex(SCROLLED_UP)
        composeRule.waitForIdle()

        maya.says(roomId, "Unseen")
        // It has to reach the open conversation, or staying unread would say nothing.
        waitForUi(60_000) { repository.messages.value.any { it.text == "Unseen" } && (room(roomId)?.unreadCount ?: 0) > 0 }
        // Long enough for a receipt that shouldn't be sent; the app goes on composing meanwhile.
        val until = System.currentTimeMillis() + QUIET_PERIOD_MS
        waitForUi(QUIET_PERIOD_MS * 2) { System.currentTimeMillis() >= until }
        assertTrue(roomsState(), (room(roomId)?.unreadCount ?: 0) > 0)

        composeRule.onNodeWithTag(TIMELINE_TAG).performScrollToIndex(0)
        waitForUi(60_000) { room(roomId)?.unreadCount == 0 }
    }

    private fun signIn() {
        composeRule.signInAsAliceIfNeeded()
        waitFor("Alice's session", 60_000, { "account=${repository.account.value}" }) { repository.account.value != null }
    }

    private fun goHome() {
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    }

    private fun comeBack() {
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    /**
     * For waits with the app on screen: its effects run on the test's clock, which stands still while a test only
     * sleeps.
     */
    private fun waitForUi(timeoutMillis: Long, condition: () -> Boolean) {
        try {
            composeRule.waitUntil(timeoutMillis = timeoutMillis, condition = condition)
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Timed out; ${roomsState()} ${notifications()}", timeout)
        }
    }

    private fun room(roomId: String): MatrixRoom? = repository.joinedRooms.value.firstOrNull { it.id == roomId }

    private fun roomsState(): String = "rooms=${repository.joinedRooms.value.map { "${it.name}:${it.unreadCount}:${it.lastMessage}" }}"

    private fun notification(roomId: String): StatusBarNotification? =
        notificationManager.activeNotifications.firstOrNull { it.tag == roomId && it.id == MessageNotifier.NOTIFICATION_ID }

    private fun notifications(): String = "active=${notificationManager.activeNotifications.map { "${it.tag}/${it.id}" }}"

    private fun style(notification: StatusBarNotification): NotificationCompat.MessagingStyle =
        checkNotNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification.notification))

    private fun waitForMessage(roomId: String, body: String): StatusBarNotification {
        waitFor("a notification showing \"$body\"", 90_000, ::notifications) {
            notification(roomId)?.let { style(it).messages.lastOrNull()?.text.toString() == body } == true
        }
        return checkNotNull(notification(roomId))
    }

    private fun waitFor(what: String, timeoutMillis: Long, state: () -> String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("Timed out waiting for $what; ${state()}")
            Thread.sleep(250)
        }
    }

    private fun alice() = Other("alice")

    /** Someone signed in on the homeserver over its client-server API, without an app of their own. */
    private class Other(user: String) {
        val userId = "@$user:send.test"
        private val token = JSONObject(
            call(
                "POST", "/_matrix/client/v3/login", null,
                JSONObject().put("type", "m.login.password").put("identifier", JSONObject().put("type", "m.id.user").put("user", user)).put("password", DEMO_PASSWORD),
            ),
        ).getString("access_token")

        fun named(name: String) {
            call("PUT", "/_matrix/client/v3/profile/${encoded(userId)}/displayname", token, JSONObject().put("displayname", name))
        }

        fun creates(options: JSONObject, vararg invited: String): String {
            val body = options.put("preset", "private_chat").put("invite", JSONArray(invited.toList()))
            return JSONObject(call("POST", "/_matrix/client/v3/createRoom", token, body)).getString("room_id")
        }

        fun joins(roomId: String) {
            call("POST", "/_matrix/client/v3/join/${encoded(roomId)}", token, JSONObject())
        }

        /** Sends [body] and returns its event ID. */
        fun says(roomId: String, body: String, threadRoot: String? = null): String {
            val content = JSONObject().put("msgtype", "m.text").put("body", body)
            if (threadRoot != null) content.put("m.relates_to", JSONObject().put("rel_type", "m.thread").put("event_id", threadRoot))
            val path = "/_matrix/client/v3/rooms/${encoded(roomId)}/send/m.room.message/ci${System.nanoTime()}"
            return JSONObject(call("PUT", path, token, content)).getString("event_id")
        }

        fun reads(roomId: String, eventId: String, receipt: JSONObject) {
            call("POST", "/_matrix/client/v3/rooms/${encoded(roomId)}/receipt/m.read/${encoded(eventId)}", token, receipt)
        }

        private fun encoded(part: String) = URLEncoder.encode(part, "UTF-8")

        private companion object {
            fun call(method: String, path: String, token: String?, body: JSONObject): String {
                val connection = URL("$SYNAPSE_URL$path").openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = method
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 15_000
                    if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toString().toByteArray()) }
                    val code = connection.responseCode
                    val text = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                    check(code in 200..299) { "$method $path → $code $text" }
                    return text
                } finally {
                    connection.disconnect()
                }
            }
        }
    }

    private companion object {
        const val MESSAGES = 40
        const val SCROLLED_UP = 25
        const val QUIET_PERIOD_MS = 6_000L
    }
}
