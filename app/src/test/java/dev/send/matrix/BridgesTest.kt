package dev.send.matrix

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import dev.send.matrix.calls.CallPhase
import dev.send.matrix.calls.startingCallState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import io.element.android.call.api.rtc.MatrixRtcCallIntent
import io.element.android.call.api.rtc.id.RoomId
import io.element.android.call.api.ElementCallSnapshot
import io.element.android.call.api.ElementCallData
import io.element.android.call.api.ElementCallConnection
import dev.send.matrix.calls.callScreenState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class BridgesTest {
    private companion object {
        val dm = BridgedNetwork("whatsapp", "WhatsApp", botId = "@whatsappbot:x", oneToOne = true)
    }

    @get:Rule val compose = createComposeRule()

    /** What a mautrix bridge writes into the rooms it makes. */
    private fun mautrix(id: String, name: String?, network: String? = null) = JSONObject()
        .put("bridgebot", "@${id}bot:example.org")
        .put("creator", "@${id}bot:example.org")
        .put("protocol", JSONObject().put("id", id).put("displayname", name).put("avatar_url", "mxc://maunium.net/$id").put("external_url", "https://example.org/"))
        .put("network", network?.let { JSONObject().put("id", "T1").put("displayname", it) })
        .put("channel", JSONObject().put("id", "1234").put("displayname", "Maya"))
        .put("com.beeper.room_type", "dm")

    private fun network(id: String, name: String?) = checkNotNull(parseBridge(mautrix(id, name)))

    @Test
    fun readsTheCommonMautrixBridges() {
        val bridges = listOf(
            Triple("whatsapp", "WhatsApp", "whatsapp"), Triple("signal", "Signal", "signal"), Triple("telegram", "Telegram", "telegram"),
            Triple("discordgo", "Discord", "discord"), Triple("slackgo", "Slack", "slack"), Triple("facebook", "Facebook Messenger", "facebook"),
            Triple("instagram", "Instagram", "instagram"), Triple("gmessages", "Google Messages", "googlemessages"), Triple("googlechat", "Google Chat", "googlechat"),
        )
        for ((protocol, name, id) in bridges) {
            assertEquals(BridgedNetwork(id, name, "mxc://maunium.net/$protocol", botId = "@${protocol}bot:example.org", oneToOne = true), parseBridge(mautrix(protocol, name)))
        }
        assertEquals("Acme", parseBridge(mautrix("slackgo", "Slack", "Acme"))?.part)
        assertEquals("WhatsApp", parseBridge(mautrix("whatsapp", null))?.name)
        assertEquals("Newnet", parseBridge(mautrix("newnet", null))?.name)
    }

    @Test
    fun readsWhetherTheBridgeCallsItAChatOfTwo() {
        fun oneToOne(old: String?, v2: String?) = checkNotNull(
            parseBridge(mautrix("whatsapp", "WhatsApp").apply { remove("com.beeper.room_type"); put("com.beeper.room_type", old); put("com.beeper.room_type.v2", v2) }),
        ).oneToOne
        assertTrue(oneToOne("dm", "dm"))
        // The older field says "dm" for a group DM as well.
        assertFalse(oneToOne("dm", "group_dm"))
        assertTrue(oneToOne("dm", null))
        assertFalse(oneToOne(null, null))
    }

    @Test
    fun theChatOfTwoIsKept() {
        val marks = RoomMarks().updatedBy(answer("!a", true, event("m.bridge", mautrix("whatsapp", "WhatsApp"))))
        assertEquals(true, RoomMarks.fromJson(JSONObject(marks.toJson().toString())).bridge("!a")?.oneToOne)
    }

    /** [directChat] over plain user IDs, with what it asked the server for. */
    private class Room(val stored: List<String>, val onServer: List<String>? = null, val count: Int = (onServer ?: stored).size) {
        var reads = 0
        var asks = 0

        fun chat(bridge: BridgedNetwork? = dm, matrix: Boolean = false) = runBlocking {
            directChat<String>(matrix, bridge, "@me:x", count.toLong(), { it }, { reads++; stored }, { asks++; onServer })
        }
    }

    @Test
    fun aBridgedChatOfTwoIsDirect() {
        fun other(vararg members: String) = Room(members.toList()).chat().bridged
        assertEquals("@whatsapp_maya:x", other("@me:x", "@whatsapp_maya:x"))
        assertEquals("@whatsapp_maya:x", other("@whatsappbot:x", "@whatsapp_maya:x", "@me:x"))
        // Only the old field, which a group DM carries too.
        assertNull(other("@me:x", "@whatsapp_maya:x", "@sam:x"))
        assertNull(other("@me:x", "@whatsapp_maya:x", "@sam:x", "@whatsappbot:x"))
        assertNull(other("@me:x", "@whatsappbot:x"))
        assertNull(other("@me:x"))
        assertNull(Room(listOf("@me:x", "@whatsapp_maya:x")).chat(dm.copy(oneToOne = false)).bridged)
        assertNull(Room(listOf("@me:x", "@whatsapp_maya:x")).chat(null).bridged)
    }

    @Test
    fun matrixAndTheBridgeAreToldApart() {
        val matrix = Room(listOf("@me:x", "@whatsapp_maya:x")).apply { assertEquals(DirectChat<String>(true), chat(matrix = true)) }
        assertEquals(0, matrix.reads + matrix.asks)
        val bridged = Room(listOf("@me:x", "@whatsapp_maya:x")).chat()
        assertTrue(bridged.direct && bridged.byBridge)
        assertFalse(Room(listOf("@me:x", "@whatsapp_maya:x")).chat(null).direct)
    }

    @Test
    fun theServerIsAskedWhereNotEveryoneIsStored() {
        // A named room comes without heroes, and lazy loading may have stored only who spoke.
        val named = Room(stored = listOf("@me:x"), onServer = listOf("@me:x", "@whatsappbot:x", "@whatsapp_maya:x"))
        assertEquals("@whatsapp_maya:x", named.chat().bridged)
        assertEquals(1, named.asks)
        val complete = Room(listOf("@me:x", "@whatsapp_maya:x"))
        complete.chat()
        assertEquals(0, complete.asks)
        // Unanswered: two in the room are this account and one other, three may hold anyone.
        assertEquals("@whatsapp_maya:x", Room(listOf("@whatsapp_maya:x"), count = 2).chat().bridged)
        assertNull(Room(listOf("@me:x", "@whatsapp_maya:x"), count = 3).chat().bridged)
    }

    @Test
    fun whoWasThereBeforeDoesNotMakeABiggerRoomAChatOfTwo() {
        val grown = Room(listOf("@me:x", "@whatsapp_maya:x"), count = 4)
        assertNull(grown.chat().bridged)
        // The count settles it: nobody's members are read.
        assertEquals(0, grown.reads + grown.asks)
    }

    @Test
    fun aBotCannotPassSomeoneElseOffAsItsContact() {
        fun other(bot: String?, member: String) = Room(listOfNotNull("@me:x", bot, member)).chat(dm.copy(botId = bot)).bridged
        // Whoever makes a room writes its bridge state, and may name themself as the bot.
        assertNull(other("@whatsappbot:evil.example", "@whatsapp_1:x"))
        assertNull(other("@evil:x", "@maya:x"))
        assertNull(other("@whatsappbot:x", "@maya:x"))
        assertNull(other("@bot:x", "@_maya:x"))
        assertNull(other(null, "@maya:x"))
        // As mautrix names them, also when run beside Beeper.
        assertEquals("@sh-signal_2:x", other("@sh-signalbot:x", "@sh-signal_2:x"))
        assertEquals("@whatsapp_1:x:8448", other("@whatsappbot:x:8448", "@whatsapp_1:x:8448"))
    }

    @Test(timeout = 10_000)
    fun theRowDoesNotWaitForTheMembers() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val reads = LaterReads(scope, parallel = 2)
        val answers = List(3) { CompletableDeferred<Boolean>() }
        val started = mutableListOf<Int>()
        val done = mutableListOf<Int>()
        fun ask(room: Int) = reads.later<List<String>>("!$room", read = { started += room; answers[room].await() }, done = { done += room })
        // Nobody answers, and the row is there all the same.
        val chat = directChat<String>(false, dm, "@me:x", 3, { it }, { listOf("@me:x") }, { ask(0) })
        assertFalse(chat.direct)
        ask(0)
        ask(1)
        ask(2)
        yield()
        // Once for each room, and only so many at once.
        assertEquals(listOf(0, 1), started)
        answers[0].complete(true)
        answers[1].complete(false)
        repeat(10) { yield() }
        assertEquals(listOf(0, 1, 2), started)
        // The row is read anew only for an answer, which isn't asked for again; a failure is.
        assertEquals(listOf(0), done)
        ask(0)
        ask(1)
        repeat(10) { yield() }
        answers[2].complete(true)
        repeat(10) { yield() }
        assertEquals(listOf(0, 1, 2, 1), started)
        scope.cancel()
    }

    @Test
    fun theListIsReadAnewWhenAChatTurnsOutToBeOfTwo() = runBlocking {
        fun sync(batch: String, type: String) = 200 to """{"next_batch":"$batch","rooms":{"join":{"!a":{"state":{"events":[
            {"type":"m.bridge","state_key":"x","content":{"bridgebot":"@bot:x","protocol":{"id":"whatsapp"},"com.beeper.room_type.v2":"$type"}}]}}}}}"""
        val answers = ArrayDeque(listOf(sync("s1", "group_dm"), sync("s2", "dm")))
        val renamed = mutableListOf<Set<String>>()
        val store = RoomMarkStore({ "@me:x" }, { _, _, _ -> answers.removeFirst() }, { null }, {}, changed = { renamed += it }, classic = { true })
        store.refresh()
        store.refresh()
        assertEquals(listOf(setOf("!a"), setOf("!a")), renamed)
    }

    @Test
    fun theCallScreenGoesByWhatMatrixSays() {
        val room = MatrixRoom(id = "!a", name = "Maya", encrypted = true, direct = true, directByBridge = true)
        val call = PendingCall("!a", video = false, outgoing = true)
        assertFalse(room.matrixDirect)
        assertTrue(room.copy(directByBridge = false).matrixDirect)
        assertFalse(room.copy(direct = false, directByBridge = false).matrixDirect)
        assertFalse(startingCallState(call, room).direct)
        assertEquals(CallPhase.Connecting, startingCallState(call, room).phase)
        // And once the call is running, whatever the call itself makes of the room.
        val snapshot = ElementCallSnapshot(callData = ElementCallData(RoomId("!a:x"), intent = MatrixRtcCallIntent.AUDIO, isStartingCall = false, isDm = true), connection = ElementCallConnection.Connected, isDm = true)
        assertFalse(callScreenState(snapshot, room).direct)
        assertTrue(callScreenState(snapshot, room.copy(directByBridge = false)).direct)
    }

    @Test
    fun otherStateIsNoBridge() {
        assertNull(parseBridge(null))
        assertNull(parseBridge(JSONObject()))
        assertNull(parseBridge(JSONObject().put("protocol", "whatsapp")))
        assertNull(parseBridge(JSONObject().put("protocol", JSONObject().put("displayname", "  "))))
        val odd = mautrix("irc", "x".repeat(500)).apply { getJSONObject("protocol").put("avatar_url", "https://example.org/track.png") }
        assertEquals(40, parseBridge(odd)?.name?.length)
        assertNull(parseBridge(odd)?.avatarUrl)
    }

    private fun answer(room: String, initial: Boolean, vararg state: JSONObject) = JSONObject().put(
        "rooms", JSONObject().put(room, JSONObject().put("initial", initial).put("required_state", JSONArray(state.toList()))),
    )

    private fun event(type: String, content: JSONObject) = JSONObject().put("type", type).put("state_key", "net.maunium://1").put("content", content)

    @Test
    fun followsWhatTheRoomSays() {
        val whatsapp = mautrix("whatsapp", "WhatsApp")
        val bridged = RoomMarks().updatedBy(answer("!a", true, event("m.bridge", whatsapp), event("uk.half-shot.bridge", whatsapp), event("m.room.topic", JSONObject())))
        assertEquals("whatsapp", bridged.bridge("!a")?.id)
        assertEquals(bridged, RoomMarks.fromJson(JSONObject(bridged.toJson().toString())))
        // Nothing about the bridge in a later answer leaves it; emptied state, or a new start without it, ends it.
        assertEquals("whatsapp", bridged.updatedBy(answer("!a", false)).bridge("!a")?.id)
        assertNull(bridged.updatedBy(answer("!a", false, event("m.bridge", JSONObject()), event("uk.half-shot.bridge", JSONObject()))).bridge("!a"))
        assertNull(bridged.updatedBy(answer("!a", true)).bridge("!a"))
        val room = MatrixRoom("!b", "Maya", encrypted = true, direct = true)
        assertEquals(room, bridged.applyTo(room))
    }

    @Test
    fun theBotIsNotPartOfTheName() {
        val bot = NamedMember("@whatsappbot:example.org", "WhatsApp bridge bot")
        val maya = NamedMember("@whatsapp_1:example.org", "Maya")
        val sam = NamedMember("@whatsapp_2:example.org", "Sam")
        fun name(members: List<NamedMember>, others: Int, own: Boolean = false, botId: String? = bot.userId) = nameWithoutBot("From the SDK", own, members, others, botId)
        assertEquals("Maya", name(listOf(maya, bot), 1))
        assertEquals("Maya and Sam", name(listOf(maya, bot, sam), 2))
        assertEquals("Maya, Sam and 3 others", name(listOf(maya, bot, sam), 5))
        assertEquals("From the SDK", name(listOf(maya, bot), 1, own = true))
        assertEquals("From the SDK", name(listOf(maya), 1))
        assertEquals("From the SDK", name(listOf(maya, bot), 1, botId = null))
        assertEquals("From the SDK", name(listOf(bot), 0))
    }

    @Test
    fun theListMarksAndFiltersNetworks() {
        val rooms = listOf(
            MatrixRoom("!a", "Maya", encrypted = true, direct = true, lastMessage = "See you there", bridge = network("whatsapp", "WhatsApp")),
            MatrixRoom("!b", "Sam", encrypted = true, direct = true, bridge = network("signal", "Signal")),
            MatrixRoom("!c", "Camping", encrypted = true, direct = false, lastMessage = "Bring a torch"),
            MatrixRoom("!e", "Desktop testers", encrypted = false, direct = false, lastMessage = "Thanks", bridge = network("irc", "Internet Relay Chat").copy(avatarUrl = null)),
            MatrixRoom("!d", "Alex", encrypted = true, direct = true, lastMessage = "Thanks!", unreadCount = 1, bridge = network("whatsapp", "WhatsApp")),
        )
        compose.setContent {
            CompositionLocalProvider(LocalAvatarLoader provides { _, size -> Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888) }) { SendTheme(ThemeChoice.Light) {
                HomeScreen(
                    rooms = rooms, onOpen = {}, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> },
                    onAccount = {}, onVerifyDevice = null, groups = ListGroups(networks = listNetworks(rooms)),
                )
            } }
        }
        compose.waitForIdle()
        saveScreenshot(compose, "bridges-list")
        // One bridge gives a picture and one doesn't; no row gets a letter that could be somebody's.
        compose.onAllNodesWithContentDescription("WhatsApp", useUnmergedTree = true).assertCountEquals(2)
        compose.onAllNodesWithContentDescription("Internet Relay Chat", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithText("I", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("End-to-end encrypted").assertDoesNotExist()
        compose.onNodeWithText("WhatsApp").performClick()
        compose.onNodeWithText("Alex").assertIsDisplayed()
        compose.onNodeWithText("Camping").assertDoesNotExist()
        compose.onNodeWithText("Sam").assertDoesNotExist()
    }

    @Test
    fun theMarkIsTheNetworksPictureOrItsLetter() {
        val asked = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalAvatarLoader provides { url, size ->
                asked += url
                if ("signal" in url) error("not there") else Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            }) {
                Column { NetworkMark(network("whatsapp", "WhatsApp"), 18.dp); NetworkMark(network("signal", "Signal"), 18.dp) }
            }
        }
        compose.waitForIdle()
        assertEquals(setOf("mxc://maunium.net/whatsapp", "mxc://maunium.net/signal"), asked.toSet())
        compose.onNodeWithText("W", useUnmergedTree = true).assertDoesNotExist()
        compose.onAllNodesWithContentDescription("WhatsApp").assertCountEquals(1)
        compose.onAllNodesWithContentDescription("Signal").assertCountEquals(1)
    }

    @Test
    fun aConversationWithoutABridgeKeepsItsDetails() {
        val details = RoomDetails(
            roomId = "!c", name = "Camping", topic = null, avatarUrl = null, direct = false, encrypted = true,
            people = listOf(RoomPerson("@alice:example.org", "Alice", null, isMe = true), RoomPerson("@sam:example.org", "Sam", null)),
            notifications = NotificationLevel.All, canInvite = false, canRename = false, canSetTopic = false, canSetAvatar = false, dmUserId = null, dmIdentity = null,
        )
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                ConversationDetailsScreen(
                    title = "Camping", isDirect = false, avatarUrl = null, refreshKey = null, muted = false, shared = SharedContentHolder(SharedContentState(emptyList(), true)), loadMedia = { _, _ -> error("unused") },
                    actions = ConversationDetailsActions(
                        load = { details }, setNotifications = {}, invite = {}, rename = {}, setTopic = {}, setAvatar = {}, archive = {}, delete = {}, block = {}, message = {},
                    ),
                    onCall = {}, onSearch = {}, onStarred = null, onMedia = {}, onOpenMedia = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithTag(DETAILS_LIST_TAG).performScrollToNode(hasText("End-to-end encrypted"))
        compose.onNodeWithText("End-to-end encrypted").assertIsDisplayed()
        compose.onNodeWithText("Network").assertDoesNotExist()
    }

    @Test
    fun detailsSayWhoCanReadIt() {
        val slack = checkNotNull(parseBridge(mautrix("slackgo", "Slack", "Acme")))
        val details = RoomDetails(
            roomId = "!a", name = "Maya", topic = null, avatarUrl = null, direct = true, encrypted = true,
            people = listOf(RoomPerson("@alice:example.org", "Alice", null, isMe = true), RoomPerson("@slack_1:example.org", "Maya", null)),
            notifications = NotificationLevel.All, canInvite = false, canRename = false, canSetTopic = false, canSetAvatar = true,
            dmUserId = "@slack_1:example.org", dmIdentity = IdentityState.NotVerified, bridge = slack,
        )
        val actions = ConversationDetailsActions(
            load = { details }, setNotifications = {}, invite = {}, rename = {}, setTopic = {}, setAvatar = {}, archive = {}, delete = {}, block = {}, message = {},
        )
        compose.setContent {
            SendTheme(ThemeChoice.Dark) {
                ConversationDetailsScreen(
                    title = "Maya", isDirect = true, avatarUrl = null, actions = actions, refreshKey = null, muted = false, shared = SharedContentHolder(SharedContentState(emptyList(), true)), loadMedia = { _, _ -> error("unused") },
                    onCall = {}, onSearch = {}, onStarred = null, onMedia = {}, onOpenMedia = {}, onBack = {},
                )
            }
        }
        saveScreenshot(compose, "bridges-details-top")
        compose.onNodeWithTag(DETAILS_LIST_TAG).performScrollToNode(hasText("Encrypted to the bridge"))
        saveScreenshot(compose, "bridges-details")
        compose.onNodeWithText("Slack · Acme").assertIsDisplayed()
        compose.onNodeWithText("whoever runs it can read them", substring = true).assertIsDisplayed()
        compose.onNodeWithText("End-to-end encrypted").assertDoesNotExist()
    }

    @Test
    fun aChatOfTwoOnlyToItsBridgeOffersNoMatrixGroup() {
        val details = RoomDetails(
            roomId = "!a", name = "Maya", topic = null, avatarUrl = null, direct = true, encrypted = true,
            people = listOf(RoomPerson("@alice:example.org", "Alice", null, isMe = true), RoomPerson("@whatsapp_1:example.org", "Maya", null)),
            notifications = NotificationLevel.All, canInvite = true, canRename = false, canSetTopic = false, canSetAvatar = false,
            dmUserId = "@whatsapp_1:example.org", dmIdentity = null, bridge = network("whatsapp", "WhatsApp"), directByBridge = true,
        )
        var shown = false
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                ConversationDetailsScreen(
                    title = "Maya", isDirect = true, avatarUrl = null, refreshKey = null, muted = false, shared = SharedContentHolder(SharedContentState(emptyList(), true)), loadMedia = { _, _ -> error("unused") },
                    actions = ConversationDetailsActions(
                        load = { details }, setNotifications = {}, invite = {}, rename = {}, setTopic = {}, setAvatar = {}, archive = {}, delete = {}, block = {}, message = {},
                    ),
                    onCall = {}, onSearch = {}, onStarred = null, onMedia = {}, onOpenMedia = {}, onBack = {},
                    addPeople = true, onAddPeopleShown = { shown = true },
                )
            }
        }
        compose.waitForIdle()
        assertTrue(shown)
        compose.onNodeWithTag(ADD_PEOPLE_INPUT_TAG).assertDoesNotExist()
        compose.onNodeWithTag(DETAILS_LIST_TAG).performScrollToNode(hasText("1 other person"))
        compose.onNodeWithText("Create group").assertDoesNotExist()
    }
}
