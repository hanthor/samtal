package dev.send.matrix

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import dev.send.matrix.notifications.MessageNotifier
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The conversation list's filters against the local Synapse. A second device of Alice's, plain REST calls, stands in for
 * another Matrix app: what it sets up has to show in Send, and what Send changes has to be there for it.
 */
@RunWith(AndroidJUnit4::class)
class ZZListFiltersIntegrationTest {
    @get:Rule val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val repository get() = MatrixRepository.get(composeRule.activity)
    private val stamp = System.currentTimeMillis()
    /** Alice's second device. */
    private var token: String? = null
    private var bobToken: String? = null
    private val made = mutableListOf<String>()

    @After
    fun cleanUp() {
        // Later suites look for their conversations near the top of the list.
        made.forEach { room -> runCatching { http("POST", "/_matrix/client/v3/rooms/${encode(room)}/leave", JSONObject()) } }
        listOfNotNull(token, bobToken).forEach { device -> runCatching { http("POST", "/_matrix/client/v3/logout", JSONObject(), device) } }
    }

    @Test
    fun aSpaceIsNoConversationAndFiltersWithItsInnerSpaces() {
        signIn()
        val inside = createRoom("Inside $stamp")
        val nested = createRoom("Nested $stamp")
        createRoom("Outside $stamp")
        val space = createRoom("Space $stamp", space = true)
        val inner = createRoom("Inner $stamp", space = true)
        addChild(space, inside)
        addChild(space, inner)
        addChild(inner, nested)

        waitForUi("the space with what its inner space holds") {
            repository.spaces.value.firstOrNull { it.id == space }?.roomIds?.containsAll(listOf(inside, nested)) == true
        }
        waitForUi("the conversations") { listOf("Inside", "Nested", "Outside").all { has("$it $stamp") } }
        assertTrue(repository.joinedRooms.value.none { it.id == space || it.id == inner })
        composeRule.onNodeWithText("Space $stamp").performClick()
        waitForUi("only the space's conversations") { has("Inside $stamp") && has("Nested $stamp") && !has("Outside $stamp") }
        composeRule.auditShot("live-space-filter")
        composeRule.onNodeWithText("Inner $stamp").performClick()
        waitForUi("only the inner space's conversation") { has("Nested $stamp") && !has("Inside $stamp") }
        composeRule.onNodeWithText("Inner $stamp").performClick()
        waitForUi("everything again") { has("Outside $stamp") }
    }

    @Test
    fun labelsGoBothWaysAndLeaveOtherTagsAlone() {
        signIn()
        val family = createRoom("Family $stamp")
        createRoom("Other $stamp")
        waitForUi("the conversations") { has("Family $stamp") && has("Other $stamp") }
        setTag(family, "im.other.app")

        // Made in Send: the tag is on the homeserver, beside the other app's.
        composeRule.onNodeWithText("Family $stamp").performTouchInput { longClick() }
        waitForUi("the selection bar") { composeRule.onAllNodesWithContentDescription("More options").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.onNodeWithText("Labels").performClick()
        composeRule.onNodeWithTag(NEW_LABEL_TAG).performTextInput("Mine $stamp")
        composeRule.onNodeWithText("Save").performClick()
        waitForUi("the label on the homeserver") { tags(family) == setOf("im.other.app", "u.Mine $stamp") }
        waitForUi("the label's chip") { has("Mine $stamp") }
        composeRule.onNodeWithText("Mine $stamp").performClick()
        waitForUi("only the label's conversation") { has("Family $stamp") && !has("Other $stamp") }
        composeRule.auditShot("live-label-filter")
        composeRule.onNodeWithText("Mine $stamp").performClick()

        // Made on another device, with its setting: Send takes both over within a minute.
        setTag(family, "u.Theirs $stamp")
        http(
            "PUT", "/_matrix/client/v3/user/${encode(ALICE)}/account_data/$LABELS_EVENT_TYPE",
            labelSettingsJson(mapOf("u.Theirs $stamp" to LabelSettings(hidden = true, notifications = NotificationLevel.Off))),
        )
        waitForUi("the other device's label") { has("Theirs $stamp") }
        waitForUi("the hidden conversation gone from the list") { !has("Family $stamp") }

        runBlocking {
            repository.roomMarks.deleteLabel("u.Theirs $stamp")
            repository.roomMarks.deleteLabel("u.Mine $stamp")
        }
        assertEquals(setOf("im.other.app"), tags(family))
        waitForUi("the conversation back") { has("Family $stamp") }
    }

    /** The list used to end at the 20 newest conversations. */
    @Test
    fun theListAndItsFiltersReachPastTheFirstPage() {
        signIn()
        val space = createRoom("Many $stamp", space = true)
        val rooms = List(25) { createRoom("Room $it $stamp").also { room -> addChild(space, room) } }
        waitForUi("all of them in the list") { repository.joinedRooms.value.mapTo(HashSet()) { it.id }.containsAll(rooms) }
        waitForUi("all of them in the space") { repository.spaces.value.firstOrNull { it.id == space }?.roomIds?.containsAll(rooms) == true }
    }

    /**
     * Bob's plain REST device writes to three conversations. He sends in the clear, which another app wouldn't, but what
     * notifies is decided the same way.
     */
    @Test
    fun aLabelDecidesWhatNotifies() {
        signIn()
        val quiet = createRoom("Quiet $stamp", invite = BOB)
        val mentions = createRoom("Mentions $stamp", invite = BOB)
        val loud = createRoom("Loud $stamp", invite = BOB)
        bobToken = login(BOB)
        listOf(quiet, mentions, loud).forEach { http("POST", "/_matrix/client/v3/join/${encode(it)}", JSONObject(), bobToken) }
        waitForUi("the conversations") { repository.joinedRooms.value.map { it.id }.containsAll(listOf(quiet, mentions, loud)) }
        val off = "u.Off $stamp"
        val mentionsOnly = "u.Mentions $stamp"
        runBlocking {
            repository.roomMarks.setLabelSettings(off, LabelSettings(notifications = NotificationLevel.Off))
            repository.roomMarks.setLabelSettings(mentionsOnly, LabelSettings(notifications = NotificationLevel.Mentions))
            repository.roomMarks.setLabels(listOf(quiet), setOf(off), emptySet())
            repository.roomMarks.setLabels(listOf(mentions), setOf(mentionsOnly), emptySet())
        }
        try {
            bobSends(quiet, "Nobody hears this")
            bobSends(mentions, "Nor this")
            bobSends(loud, "But this")
            waitForUi("the unlabelled conversation's notification") { notified(loud) }
            bobSends(mentions, "Alice, look", mention = ALICE)
            waitForUi("the mention's notification") { notified(mentions) }
            // Both came after the messages that must stay silent.
            assertFalse(notified(quiet))
            assertFalse(checkNotNull(notificationText(mentions)).contains("Nor this"))
        } finally {
            runBlocking {
                repository.roomMarks.deleteLabel(off)
                repository.roomMarks.deleteLabel(mentionsOnly)
            }
            listOf(quiet, mentions, loud).forEach { MessageNotifier.cancel(composeRule.activity, it) }
        }
    }

    private fun bobSends(room: String, text: String, mention: String? = null) {
        val content = JSONObject().put("msgtype", "m.text").put("body", text)
            .put("m.mentions", JSONObject().also { if (mention != null) it.put("user_ids", JSONArray().put(mention)) })
        http("PUT", "/_matrix/client/v3/rooms/${encode(room)}/send/m.room.message/${System.nanoTime()}", content, bobToken)
    }

    private fun notification(room: String) = NotificationManagerCompat.from(composeRule.activity).activeNotifications
        .firstOrNull { it.tag == room && it.id == MessageNotifier.NOTIFICATION_ID }?.notification

    private fun notified(room: String) = notification(room) != null

    /** Every message the notification shows. */
    private fun notificationText(room: String): String? = notification(room)?.let { shown ->
        NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(shown)?.messages?.joinToString { it.text.toString() }
    }

    @Test
    fun aBridgedConversationShowsItsNetwork() {
        signIn()
        val bridged = createRoom("Bridged $stamp", invite = BOB)
        createRoom("Plain $stamp")
        val network = "Net $stamp"
        val content = JSONObject().put("bridgebot", BOB).put("protocol", JSONObject().put("id", "net$stamp").put("displayname", network))
        BRIDGE_EVENT_TYPES.forEach { setState(bridged, it, "test://$stamp", content) }
        waitForUi("the network") { repository.joinedRooms.value.firstOrNull { it.id == bridged }?.bridge?.name == network }
        waitForUi("the network's chip") { has(network) }
        composeRule.onAllNodesWithText(network).onFirst().performClick()
        waitForUi("only the network's conversation") { has("Bridged $stamp") && !has("Plain $stamp") }
        composeRule.auditShot("live-network-filter")
        // Bob plays the bridge's bot: invited, yet not one of the people.
        val details = runBlocking { repository.roomDetails(bridged) }
        assertEquals(network, details.bridge?.name)
        assertEquals(listOf(ALICE), details.people.map { it.userId })

        BRIDGE_EVENT_TYPES.forEach { setState(bridged, it, "test://$stamp", JSONObject()) }
        waitForUi("the bridge gone") { repository.joinedRooms.value.firstOrNull { it.id == bridged }?.let { it.bridge == null } == true }
        waitForUi("everything again") { has("Plain $stamp") }
        assertEquals(setOf(ALICE, BOB), runBlocking { repository.roomDetails(bridged) }.people.mapTo(HashSet()) { it.userId })
    }

    private fun setTag(room: String, tag: String) {
        http("PUT", "/_matrix/client/v3/user/${encode(ALICE)}/rooms/${encode(room)}/tags/${encode(tag)}", JSONObject())
    }

    private fun tags(room: String): Set<String> =
        http("GET", "/_matrix/client/v3/user/${encode(ALICE)}/rooms/${encode(room)}/tags", null).getJSONObject("tags").keys().asSequence().toSet()

    private fun signIn() {
        composeRule.signInAsAliceIfNeeded()
        waitForUi("Alice's session") { repository.account.value != null }
        token = login(ALICE)
    }

    private fun login(user: String): String {
        val login = JSONObject()
            .put("type", "m.login.password")
            .put("identifier", JSONObject().put("type", "m.id.user").put("user", user))
            .put("password", DEMO_PASSWORD)
            .put("initial_device_display_name", "Send list filters test (REST)")
        return http("POST", "/_matrix/client/v3/login", login, null).getString("access_token")
    }

    private fun createRoom(name: String, space: Boolean = false, invite: String? = null): String {
        val body = JSONObject().put("name", name).put("preset", "private_chat")
        if (invite != null) body.put("invite", JSONArray().put(invite))
        if (space) body.put("creation_content", JSONObject().put("type", "m.space"))
        else body.put(
            "initial_state",
            JSONArray().put(JSONObject().put("type", "m.room.encryption").put("state_key", "").put("content", JSONObject().put("algorithm", "m.megolm.v1.aes-sha2"))),
        )
        return http("POST", "/_matrix/client/v3/createRoom", body).getString("room_id").also { made += it }
    }

    private fun addChild(space: String, child: String) = setState(space, "m.space.child", child, JSONObject().put("via", JSONArray().put("send.test")))

    private fun setState(room: String, type: String, key: String, content: JSONObject) {
        http("PUT", "/_matrix/client/v3/rooms/${encode(room)}/state/${encode(type)}/${encode(key)}", content)
    }

    private fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun http(method: String, path: String, body: JSONObject?, token: String? = this.token): JSONObject {
        val connection = java.net.URL("$SYNAPSE_URL$path").openConnection() as java.net.HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = connection.responseCode
            val text = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            check(code in 200..299) { "$method $path → $code $text" }
            return JSONObject(text.ifBlank { "{}" })
        } finally {
            connection.disconnect()
        }
    }

    private fun has(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun waitForUi(what: String, timeoutMillis: Long = 90_000, condition: () -> Boolean) {
        try {
            composeRule.waitUntil(timeoutMillis = timeoutMillis, condition = condition)
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Timed out waiting for $what; spaces=${repository.spaces.value} rooms=${repository.joinedRooms.value.map { it.name }}", timeout)
        }
    }
}
