package dev.send.matrix

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.Membership
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SqliteStoreBuilder
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.TextMessageContent
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineFocus
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.matrix.rustcomponents.sdk.TimelineListener

/** Disposable Synapse seeded by dev/matrix/seed-demo.sh, reached from the emulator. */
internal const val SYNAPSE_URL = "http://10.0.2.2:8008"
internal const val ALICE = "@alice:send.test"
internal const val BOB = "@bob:send.test"
/** Only [ZZZZIdentityResetIntegrationTest]'s: their identities change. */
internal const val DANA = "@dana:send.test"
internal const val ERIN = "@erin:send.test"
/** Only [BrowserCaller]'s. */
internal const val FRANK = "@frank:send.test"
internal const val DEMO_PASSWORD = "local-dev-password"

internal typealias SendComposeRule<A> = AndroidComposeTestRule<ActivityScenarioRule<A>, A>

/**
 * Joins [roomId] with a test client whose sync is running. The invite has to arrive through that sync first: a sync
 * response computed before the join (typically the slow initial one) but applied after it puts the room back to
 * "invited" for a moment, and a send in that moment fails with `SendQueueError(RoomNotJoined)`. Returns once the
 * client sees itself joined.
 */
internal suspend fun Client.joinWhenSynced(roomId: String): Room {
    withTimeout(60_000) {
        while (getRoom(roomId)?.use { true } != true) delay(100)
    }
    val room = joinRoomById(roomId)
    room.awaitJoined()
    return room
}

/** Waits until the client sees itself joined and goes on doing so: a late response may still say "invited". */
internal suspend fun Room.awaitJoined() = withTimeout(60_000) {
    var steady = 0
    while (steady < 10) {
        if (membership() == Membership.JOINED) steady++ else steady = 0
        delay(100)
    }
}

/** Ends a test client's sync. Closing the service alone leaves it syncing for the rest of the test run. */
internal fun SyncService.stopAndClose() {
    runCatching { runBlocking(Dispatchers.IO) { stop() } }
    close()
}

/** Signs Alice in through the password form unless a session is already showing the conversation list. */
internal fun ComposeTestRule.signInAsAliceIfNeeded() {
    waitUntil(timeoutMillis = 60_000) {
        onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isNotEmpty() ||
            onAllNodesWithText("Get started").fetchSemanticsNodes().isNotEmpty()
    }
    if (onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isEmpty()) signInAsAlice()
}

/** Walks through setup from the welcome page to a filled-in password page, over what an earlier sign-in left there. */
internal fun ComposeTestRule.enterPasswordSignIn(server: String, user: String, password: String) {
    onNodeWithText("Get started").performClick()
    waitForIdle()
    nameServer(server)
    onNode(hasSetTextAction() and hasText("Username")).performScrollTo().performTextReplacement(user)
    onNode(hasSetTextAction() and hasText("Password")).performScrollTo().performTextReplacement(password)
}

/** From the page that asks who is signing in to the password page, once [server] has said that it takes one. */
internal fun ComposeTestRule.nameServer(server: String) {
    onNode(hasSetTextAction()).performScrollTo().performTextReplacement(server)
    onNodeWithText("Next").performClick()
    waitUntil(timeoutMillis = 60_000) {
        onAllNodesWithText("Use username and password").fetchSemanticsNodes().isNotEmpty() || onAllNodesWithText("Enter your password").fetchSemanticsNodes().isNotEmpty()
    }
    waitForIdle()
    // A server that only takes passwords goes straight there.
    if (onAllNodesWithText("Use username and password").fetchSemanticsNodes().isNotEmpty()) {
        onNodeWithText("Use username and password").performScrollTo().performClick()
        waitForIdle()
    }
}

/** The password page's button (the page before it has the same words as its title). */
internal val signInButton = hasText("Sign in") and hasClickAction()

/** Signs Alice in through setup's password page and waits for the conversation list. */
internal fun ComposeTestRule.signInAsAlice() = signInAs(ALICE)

internal fun ComposeTestRule.signInAs(user: String) {
    enterPasswordSignIn(SYNAPSE_URL, user, DEMO_PASSWORD)
    onNode(signInButton).performClick()
    try {
        waitUntil(timeoutMillis = 60_000) { onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isNotEmpty() }
    } catch (timeout: ComposeTimeoutException) {
        throw timedOut("$user signed in", "", timeout)
    }
}

/** Polls off the main thread, for when the activity may be stopped; [waitUntilShown] is for when the app's UI has to run. */
internal fun waitUntil(what: String, state: () -> String, timeoutMillis: Long = 60_000, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMillis
    while (!condition()) {
        if (System.currentTimeMillis() > deadline) throw AssertionError("Timed out waiting for $what; ${state()}")
        Thread.sleep(250)
    }
}

/**
 * Sends what is in the composer, and sees it leave. The keyboard opens while a test types, and with animations off it
 * moves the composer at once: a tap aimed just before that lands beside Send. So this presses the button wherever it is;
 * [ConversationActionsUiTest] taps it.
 */
internal fun ComposeTestRule.sendDraft() {
    onNodeWithContentDescription("Send").performSemanticsAction(SemanticsActions.OnClick)
    waitUntilShown("the composer empty again", { "Send is still there" }, 30_000) {
        onAllNodesWithContentDescription("Send").fetchSemanticsNodes().isEmpty()
    }
}

/**
 * Compose's waitUntil (which keeps the app's UI composing), saying what it waited for and [state] on timeout.
 * While Android replaces the activity there is no UI to look at, which counts as not yet.
 */
internal fun ComposeTestRule.waitUntilShown(what: String, state: () -> String, timeoutMillis: Long = 60_000, condition: () -> Boolean) {
    try {
        waitUntil(timeoutMillis = timeoutMillis) {
            try {
                condition()
            } catch (error: IllegalStateException) {
                if (error.message?.startsWith("No compose hierarchies found") != true) throw error
                false
            }
        }
    } catch (timeout: ComposeTimeoutException) {
        throw timedOut(what, state(), timeout)
    }
}

/** The failure of a wait for [what], with a picture of the screen as it was among CI's screenshots. */
internal fun ComposeTestRule.timedOut(what: String, state: String, timeout: ComposeTimeoutException): AssertionError {
    val failure = AssertionError("Timed out waiting for $what; $state", timeout)
    runCatching { auditShot("failed-" + what.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60)) }.onFailure(failure::addSuppressed)
    return failure
}

/** Leaves Send for the home screen and waits until its activity has stopped. */
internal fun <A : androidx.activity.ComponentActivity> SendComposeRule<A>.leaveApp() {
    UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressHome()
    fun state() = runCatching { activityRule.scenario.state }.getOrNull()
    waitUntil("the activity to stop", { "state=${state()}" }, 10_000) { state() == Lifecycle.State.CREATED }
}

/** Runs [command] as the shell user and returns what it printed. */
internal fun shellCommand(command: String): String =
    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use { descriptor ->
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().readText()
    }

/** Fires an intent that opens a screen as the system does for a tap on a notification: also from the background. */
internal fun PendingIntent.tap(context: Context) {
    val options: Bundle = ActivityOptions.makeBasic()
        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        .toBundle()
    send(context, 0, null, null, null, null, options)
}

private const val CONNECT_ATTEMPTS = 3

/**
 * A new connection, set up by [setUp] and connected. A connect that fails is tried again on another one: nothing of
 * the request has been sent yet, and the emulator now and then loses a connect to its host.
 */
private fun connect(what: String, open: () -> HttpURLConnection, setUp: HttpURLConnection.() -> Unit): HttpURLConnection {
    var attempt = 1
    while (true) {
        val connection = open()
        try {
            connection.setUp()
            connection.connect()
            return connection
        } catch (failure: IOException) {
            connection.disconnect()
            val retry = failure is SocketTimeoutException || failure is ConnectException
            if (!retry || attempt == CONNECT_ATTEMPTS) throw failure
            Log.w("SendTest", "$what: connect attempt $attempt of $CONNECT_ATTEMPTS failed, trying again", failure)
            attempt++
        }
    }
}

/**
 * Signs a test client in. The SDK first asks for the server's versions and, unlike for most requests, gives up when
 * that one connect is lost; nothing has been sent yet then, so it is safe to start over, as in [connect].
 */
internal suspend fun Client.signInToSynapse(user: String, deviceName: String) {
    var attempt = 1
    while (true) {
        try {
            return login(user, DEMO_PASSWORD, deviceName, null)
        } catch (failure: ClientException) {
            val lost = "error sending request for url" in failure.message.orEmpty() && "/_matrix/client/versions" in failure.message.orEmpty()
            if (!lost || attempt == CONNECT_ATTEMPTS) throw failure
            Log.w("SendTest", "Signing in $user: attempt $attempt of $CONNECT_ATTEMPTS failed, trying again", failure)
            attempt++
        }
    }
}

internal fun httpJson(
    method: String,
    url: String,
    token: String?,
    body: JSONObject? = null,
    readTimeoutMillis: Int = 15_000,
    open: () -> HttpURLConnection = { URL(url).openConnection() as HttpURLConnection },
): JSONObject {
    val connection = connect("$method $url", open) {
        requestMethod = method
        connectTimeout = 15_000
        readTimeout = readTimeoutMillis
        if (token != null) setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
    }
    try {
        if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = connection.responseCode
        val text = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        check(code in 200..299) { "$method $url → $code $text" }
        return JSONObject(text.ifBlank { "{}" })
    } finally {
        connection.disconnect()
    }
}

/** Another device of [user], over the client-server API alone: what the homeserver itself holds, without the app's or an SDK's view of it. */
internal class RestDevice(private val user: String) : AutoCloseable {
    private val login = httpJson(
        "POST", "$SYNAPSE_URL/_matrix/client/v3/login", null,
        JSONObject()
            .put("type", "m.login.password")
            .put("identifier", JSONObject().put("type", "m.id.user").put("user", user))
            .put("password", DEMO_PASSWORD)
            .put("initial_device_display_name", "Send integrations test (REST)"),
    )
    private val token = login.getString("access_token")
    private val deviceId = login.getString("device_id")
    private val memberKey = "_${user}_${deviceId}_m.call"

    private fun request(method: String, path: String, body: JSONObject? = null) = httpJson(method, "$SYNAPSE_URL/_matrix/client/v3$path", token, body)

    /** Sets [user]'s picture; an empty [url] takes it away. */
    fun setAvatar(url: String) { request("PUT", "/profile/${user.encoded()}/avatar_url", JSONObject().put("avatar_url", url)) }

    /** The event as the homeserver has it. */
    fun event(roomId: String, eventId: String): JSONObject = request("GET", "/rooms/${roomId.encoded()}/event/${eventId.encoded()}")

    /** The thread [user]'s receipt on [eventId] is for ("main" outside threads), or null while there is none. */
    fun receiptThread(roomId: String, eventId: String): String? {
        // Synapse's first /v3/sync of a device leaves receipts out.
        val list = JSONObject().put("ranges", JSONArray().put(JSONArray().put(0).put(99))).put("required_state", JSONArray()).put("timeline_limit", 1)
        val body = JSONObject().put("lists", JSONObject().put("all", list))
            .put("extensions", JSONObject().put("receipts", JSONObject().put("enabled", true)))
        val event = httpJson("POST", "$SYNAPSE_URL/_matrix/client/unstable/org.matrix.simplified_msc3575/sync", token, body)
            .optJSONObject("extensions")?.optJSONObject("receipts")?.optJSONObject("rooms")?.optJSONObject(roomId)
            ?.optJSONObject("content")?.optJSONObject(eventId) ?: return null
        return listOf("m.read", "m.read.private").firstNotNullOfOrNull { event.optJSONObject(it)?.optJSONObject(user) }?.optString("thread_id", "none")
    }

    /** A room anyone may join, end-to-end encrypted, with [invited] asked in; returns its ID. */
    fun createOpenRoom(name: String, invited: String): String = request(
        "POST", "/createRoom",
        JSONObject().put("name", name).put("preset", "public_chat").put("room_version", "10").put("invite", JSONArray().put(invited)).put(
            "initial_state",
            JSONArray().put(JSONObject().put("type", "m.room.encryption").put("state_key", "").put("content", JSONObject().put("algorithm", "m.megolm.v1.aes-sha2"))),
        ),
    ).getString("room_id")

    /** Closes [roomId] and returns the room that takes its place. */
    fun upgrade(roomId: String): String = request("POST", "/rooms/${roomId.encoded()}/upgrade", JSONObject().put("new_version", "11")).getString("replacement_room")

    /** Says that [roomId] is bridged to [network], as its bridge would. */
    fun bridge(roomId: String, network: String) {
        request("PUT", "/rooms/${roomId.encoded()}/state/m.bridge/test", JSONObject().put("protocol", JSONObject().put("id", network)))
    }

    /** Joins the call in [roomId] as an Element Call on this device would, without media. */
    fun joinCall(roomId: String) = setMembership(roomId, callMembership(user, deviceId, roomId, video = false))

    fun leaveCall(roomId: String) = setMembership(roomId, JSONObject())

    private fun setMembership(roomId: String, content: JSONObject) {
        request("PUT", "/rooms/${roomId.encoded()}/state/$CALL_MEMBER_EVENT/${memberKey.encoded()}", content)
    }

    override fun close() {
        runCatching { request("POST", "/logout", JSONObject()) }
    }

    private fun String.encoded() = URLEncoder.encode(this, "UTF-8").replace("+", "%20")
}

private const val CALL_MEMBER_EVENT = "org.matrix.msc3401.call.member"
private const val LIVEKIT_JWT_SERVICE = "http://10.0.2.2:8090"

/** Longer than Element Call's 30 s so a slow emulator still sees the ring live. */
private const val TEST_RING_LIFETIME_MS = 60_000L

/** Element Call's room-state call membership (MSC3401) for one device. */
private fun callMembership(userId: String, deviceId: String, roomId: String, video: Boolean) = JSONObject()
    .put("application", "m.call")
    .put("call_id", "")
    .put("scope", "m.room")
    .put("device_id", deviceId)
    .put("membershipID", "$userId:$deviceId")
    .put("created_ts", System.currentTimeMillis())
    .put("expires", 14_400_000)
    .put("focus_active", JSONObject().put("type", "livekit").put("focus_selection", "multi_sfu"))
    .put("foci_preferred", JSONArray().put(JSONObject().put("type", "livekit").put("livekit_service_url", LIVEKIT_JWT_SERVICE).put("livekit_alias", roomId)))
    .put("m.call.intent", if (video) "video" else "audio")

/**
 * Bob on a phone of their own: an independent SDK client in this process, with a store in [storeName]. Follows the
 * rooms given to [join], writes there, and calls the way Element Call does (membership, then an encrypted
 * MSC4075 notification), without a media stack.
 */
internal class TestBob(context: Context, storeName: String) : AutoCloseable {
    data class Seen(val roomId: String, val eventId: String, val sender: String, val body: String, val threadRoot: String?)

    private val rooms = ConcurrentHashMap<String, Room>()
    private val timelines = ConcurrentHashMap<String, Timeline>()
    private val handles = mutableListOf<TaskHandle>()
    private val calling = ConcurrentHashMap.newKeySet<String>()
    /** Every text message this client could read, by event ID. */
    val seen = ConcurrentHashMap<String, Seen>()
    /** Calls and announcements of calls in the timelines: event ID → sender. */
    val ringsSeen = ConcurrentHashMap<String, String>()
    /** Declines: ring event ID → who declined. */
    val declines = ConcurrentHashMap<String, String>()

    private val client: Client
    private val sync: SyncService

    init {
        val root = context.filesDir.resolve(storeName)
        root.deleteRecursively()
        root.mkdirs()
        client = runBlocking(Dispatchers.IO) {
            ClientBuilder()
                .homeserverUrl(SYNAPSE_URL)
                .slidingSyncVersionBuilder(SlidingSyncVersionBuilder.UNSTABLE)
                .sqliteStore(SqliteStoreBuilder(root.resolve("store.db").absolutePath, "").key(ByteArray(32)))
                .sessionPaths(root.resolve("cache").absolutePath, root.resolve("crypto").absolutePath)
                .build()
        }
        sync = runBlocking(Dispatchers.IO) {
            client.signInToSynapse(BOB, "Send integrations test")
            client.syncService().finish().also { it.start() }
        }
    }

    fun join(vararg roomIds: String) = runBlocking(Dispatchers.IO) {
        for (roomId in roomIds) {
            val room = client.joinWhenSynced(roomId)
            rooms[roomId] = room
            timelines[roomId] = room.timeline().also { follow(roomId, it) }
        }
    }

    fun room(roomId: String): Room = checkNotNull(rooms[roomId]) { "Bob didn't join $roomId" }

    /** Bob's view of [body], once there is one. */
    fun saw(body: String): Seen? = seen.values.firstOrNull { it.body == body }

    override fun toString() = "bob=${seen.values.map { "${it.sender}:${it.body}:${it.threadRoot}" }} rings=$ringsSeen declines=$declines"

    /** Sends [body], in the thread of [threadRoot] if given, and returns its event ID once the homeserver has it. */
    fun send(roomId: String, body: String, threadRoot: String? = null): String {
        runBlocking(Dispatchers.IO) {
            if (threadRoot == null) checkNotNull(timelines[roomId]).say(body)
            // Its own events come back through the conversation's timeline as well, but only this one tells them at once.
            else room(roomId).timelineWithConfiguration(timelineConfiguration(TimelineFocus.Thread(threadRoot))).also { thread ->
                threads += thread
                follow(roomId, thread)
                thread.say(body)
            }
        }
        waitUntil("Bob's message to be sent", ::toString) { saw(body) != null }
        return checkNotNull(saw(body)).eventId
    }

    /** Puts [bytes] on the homeserver as they are; returns their `mxc://` address. */
    fun upload(bytes: ByteArray): String = runBlocking(Dispatchers.IO) { client.uploadMedia("application/octet-stream", bytes, null) }

    private val threads = mutableListOf<Timeline>()

    private suspend fun Timeline.say(body: String) {
        send(checkNotNull(createMessageContent(MessageType.Text(TextMessageContent(body, null)))))
    }

    private suspend fun follow(roomId: String, timeline: Timeline) {
        handles += timeline.addListener(object : TimelineListener {
            override fun onUpdate(diffs: List<TimelineDiff>) {
                for (item in diffs.flatMap(::timelineDiffItems)) {
                    val event = item.asEvent() ?: continue
                    val eventId = (event.eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId ?: continue
                    when (val content = event.content) {
                        is TimelineItemContent.RtcNotification -> {
                            ringsSeen[eventId] = event.sender
                            content.declinedBy.forEach { declines[eventId] = it }
                        }
                        is TimelineItemContent.MsgLike -> {
                            val message = content.content.kind as? MsgLikeKind.Message ?: continue
                            seen[eventId] = Seen(roomId, eventId, event.sender, message.content.body, content.content.threadRoot)
                        }
                        else -> Unit
                    }
                }
            }
        })
    }

    /** Joins the call in [roomId] and rings everyone there, or only announces it; returns the notification's event ID. */
    fun call(roomId: String, video: Boolean = false, ring: Boolean = true): String = runBlocking(Dispatchers.IO) {
        val room = room(roomId)
        val device = client.deviceId()
        val member = room.sendStateEventRaw(CALL_MEMBER_EVENT, memberKey(), callMembership(BOB, device, roomId, video).toString())
        calling += roomId
        val now = System.currentTimeMillis()
        val type = if (ring) "ring" else "notification"
        val intent = if (video) "video" else "audio"
        val content = JSONObject()
            .put(
                "application",
                JSONObject().put("type", "m.call").put("notification_type", type).put("sender_ts", now)
                    .put("lifetime", TEST_RING_LIFETIME_MS).put("device_id", device).put("m.call.intent", intent),
            )
            .put("notification_type", type)
            .put("sender_ts", now)
            .put("lifetime", TEST_RING_LIFETIME_MS)
            .put("m.call.intent", intent)
            .put("m.text", JSONArray().put(JSONObject().put("body", "Session started by $BOB")))
            // By name as well: only some members of a group may mention everyone.
            .put("m.mentions", JSONObject().put("user_ids", JSONArray().put(ALICE)).put("room", true))
            .put("m.relates_to", JSONObject().put("rel_type", "m.reference").put("event_id", member))
        room.sendRaw("org.matrix.msc4075.rtc.notification", content.toString())
    }

    fun leaveCall(roomId: String) {
        if (!calling.remove(roomId)) return
        runBlocking(Dispatchers.IO) { room(roomId).sendStateEventRaw(CALL_MEMBER_EVENT, memberKey(), "{}") }
    }

    private fun memberKey() = "_${BOB}_${client.deviceId()}_m.call"

    override fun close() {
        calling.toList().forEach { runCatching { leaveCall(it) } }
        handles.forEach { it.close() }
        (threads + timelines.values).forEach { it.close() }
        rooms.values.forEach { it.close() }
        sync.stopAndClose()
        runCatching { runBlocking(Dispatchers.IO) { client.logout() } }
        client.close()
    }
}

/**
 * Frank in Element's own web app, in a browser beside the emulator (dev/matrix/caller/caller.mjs): somebody who really
 * sends sound (a beep each second) and a moving picture, and tells what reaches them.
 */
internal object BrowserCaller {
    private const val URL = "http://10.0.2.2:8092"

    /** Accepts the invitation to [roomId]. */
    fun join(roomId: String) {
        httpJson("POST", "$URL/join", null, JSONObject().put("room", roomId))
    }

    /** Joins the call in [roomId], which Frank has to be in already; with [ring] the others' phones ring. */
    fun call(roomId: String, video: Boolean, ring: Boolean) {
        httpJson("POST", "$URL/call", null, JSONObject().put("room", roomId).put("video", video).put("ring", ring), readTimeoutMillis = 120_000)
    }

    fun setMicrophone(on: Boolean) = turn("microphone", on)

    fun setCamera(on: Boolean) = turn("camera", on)

    fun hangUp() {
        httpJson("POST", "$URL/hangup", null, JSONObject(), readTimeoutMillis = 30_000)
    }

    fun state() = State(httpJson("GET", "$URL/state", null))

    private fun turn(what: String, on: Boolean) {
        httpJson("POST", "$URL/$what", null, JSONObject().put("on", on), readTimeoutMillis = 30_000)
    }

    /** What the browser has received since the call began, all of it decrypted. */
    class State(private val json: JSONObject) {
        val inCall = json.optBoolean("inCall")
        /** Everyone the call shows, Frank included. */
        val people = json.optInt("tiles")
        val soundEnergy = json.optDouble("soundEnergy", 0.0)
        val pictures = json.optLong("pictures")

        override fun toString() = json.toString()
    }
}

/** The media server's own view of its calls, through its server API with the disposable key from dev/matrix/livekit.yaml. */
internal object LiveKitServer {
    private const val URL = "http://10.0.2.2:7880/twirp/livekit.RoomService"
    private const val KEY = "sendci"
    private const val SECRET = "send-ci-livekit-secret-0123456789abcdef"

    /** Everyone in any call, as LiveKit's `ParticipantInfo`: `state` is ACTIVE once their media connection stands. */
    fun participants(): List<JSONObject> = calls().flatten()

    /** The same, call by call. */
    fun calls(): List<List<JSONObject>> {
        val rooms = request("ListRooms", JSONObject(), JSONObject().put("roomList", true)).objects("rooms").map { it.getString("name") }
        return rooms.map { room ->
            // A call that ended in between is gone.
            runCatching { request("ListParticipants", JSONObject().put("room", room), JSONObject().put("roomAdmin", true).put("room", room)).objects("participants") }
                .getOrDefault(emptyList())
        }
    }

    /** Those whose microphone reaches the server. */
    fun speaking(): List<JSONObject> = participants().filter { it.optString("state") == "ACTIVE" && it.objects("tracks").any { track -> track.optString("type") == "AUDIO" } }

    /**
     * Waits until Alice is in no call as the server sees it, which a call left on her phone alone wouldn't show.
     * [settle] gives a connection still being made when she hung up the time to come up first.
     */
    fun waitUntilAliceLeft(settle: Long = 0) {
        Thread.sleep(settle)
        waitUntil("Alice to leave the media server", ::state, 30_000) { participants().none { it.optString("identity").startsWith(ALICE) } }
    }

    /** Every microphone and camera in any call; `encryption` is what its sender declares ("NONE" when absent). */
    fun tracks(): List<JSONObject> = participants().flatMap { it.objects("tracks") }

    fun state(): String = runCatching {
        participants().map { "${it.optString("identity")}/${it.optString("state")}/${it.objects("tracks").map { track -> "${track.optString("type")} muted=${track.optBoolean("muted")}" }}" }
    }.toString()

    private fun request(method: String, body: JSONObject, grant: JSONObject): JSONObject = httpJson("POST", "$URL/$method", token(grant), body)

    private fun token(grant: JSONObject): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val claims = JSONObject().put("iss", KEY).put("exp", System.currentTimeMillis() / 1000 + 600).put("video", grant)
        val unsigned = listOf("""{"alg":"HS256","typ":"JWT"}""", claims.toString()).joinToString(".") { encoder.encodeToString(it.toByteArray()) }
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(SECRET.toByteArray(), "HmacSHA256")) }
        return unsigned + "." + encoder.encodeToString(mac.doFinal(unsigned.toByteArray()))
    }

    private fun JSONObject.objects(name: String): List<JSONObject> = optJSONArray(name)?.let { array -> List(array.length()) { array.getJSONObject(it) } }.orEmpty()
}
