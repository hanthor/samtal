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
            assertEquals(BridgedNetwork(id, name, "mxc://maunium.net/$protocol", botId = "@${protocol}bot:example.org", roomType = "dm", channel = "1234", title = "Maya"), parseBridge(mautrix(protocol, name)))
        }
        assertEquals("Acme", parseBridge(mautrix("slackgo", "Slack", "Acme"))?.part)
        assertEquals("WhatsApp", parseBridge(mautrix("whatsapp", null))?.name)
        assertEquals("Newnet", parseBridge(mautrix("newnet", null))?.name)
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
        // The SDK leaves the bot out of the members it names but counts it.
        assertEquals("Maya", name(listOf(maya), 1))
        assertEquals("From the SDK", name(listOf(maya, bot), 1, botId = null))
        assertEquals("From the SDK", name(listOf(bot), 0))
    }

    @Test
    fun aBridgedConversationWithOnePersonIsTheirs() {
        // As mautrix's bridgev2 writes it: `com.beeper.room_type` is "dm" for group DMs too, `.v2` tells them apart.
        fun bridge(type: String?, v2: String? = null, channel: String = "abc") = checkNotNull(
            parseBridge(
                JSONObject().put("bridgebot", "@signalbot:beeper.local").put("protocol", JSONObject().put("id", "signal"))
                    .put("channel", JSONObject().put("id", channel)).apply {
                        type?.let { put("com.beeper.room_type", it) }
                        v2?.let { put("com.beeper.room_type.v2", it) }
                    },
            ),
        )
        val bot = NamedMember("@signalbot:beeper.local", "Signal bridge bot")
        val alex = NamedMember("@signal_abc:beeper.local", "Alex")
        val self = NamedMember("@signal_me:beeper.local", "Me")
        // Me, Alex and a bot the server doesn't name: the SDK says "Alex, and 2 others".
        assertEquals(alex, bridgedContact(listOf(alex), 3, bridge("dm", "dm")))
        assertEquals(alex, bridgedContact(listOf(bot, alex), 3, bridge("dm")))
        assertEquals(alex, bridgedContact(listOf(self, alex), 4, bridge("dm")))
        assertEquals(alex, bridgedContact(listOf(alex), 3, bridge(null)))
        assertNull(bridgedContact(listOf(alex), 3, bridge("dm", "group_dm")))
        assertNull(bridgedContact(listOf(alex), 9, bridge(null)))
        assertNull(bridgedContact(listOf(self, alex), 4, bridge("dm", channel = "other")))
        assertNull(bridgedContact(emptyList(), 2, bridge("dm")))
        val kept = bridge("dm", "group_dm")
        assertEquals(kept, bridgeFromJson(JSONObject(kept.toJson().toString())))
    }

    @Test
    fun onlyTheAccountsOwnBridgeMakesARoomSomeonesDirectChat() {
        fun bridge(bot: String, sender: String?) = checkNotNull(
            parseBridge(JSONObject().put("bridgebot", bot).put("protocol", JSONObject().put("id", "signal")).put("com.beeper.room_type", "dm"), sender),
        )
        val bot = "@signalbot:beeper.local"
        val alex = "@signal_abc:beeper.local"
        val own = bridge(bot, bot)
        assertTrue(saysDirect(own, alex, beeper = true))
        assertTrue(saysDirect(bridgeFromJson(JSONObject(own.toJson().toString())), alex, beeper = true))
        // The room's admin says so in the bot's name, or names an account of their own as the bot.
        assertFalse(saysDirect(bridge(bot, "@mallory:example.org"), alex, beeper = true))
        assertFalse(saysDirect(bridge(bot, null), alex, beeper = true))
        assertFalse(saysDirect(bridge("@mallory:example.org", "@mallory:example.org"), alex, beeper = true))
        // Someone who isn't on the network at all, and an account elsewhere.
        assertFalse(saysDirect(own, "@alex:example.org", beeper = true))
        assertFalse(saysDirect(own, alex, beeper = false))
    }

    @Test
    fun aBotAnyoneCanRegisterDoesNotMakeAStrangersRoomYourChatWithSomeone() {
        val john = "@john_doe:matrix.org"
        val bot = "@johnbot:matrix.org"
        // All of it sent by the bot itself, which is the attacker's own account.
        val bridge = checkNotNull(
            parseBridge(JSONObject().put("bridgebot", bot).put("protocol", JSONObject().put("id", "john")).put("com.beeper.room_type.v2", "dm"), bot),
        )
        assertFalse(saysDirect(bridge, john, beeper = false))
        assertFalse(saysDirect(bridge, john, beeper = true))
    }

    @Test
    fun someoneTheSummaryDoesntNameIsNotShownByTheirId() {
        val id = "@telegram_1000000001:beeper.local"
        assertEquals("Alex", contactTitle(id, "Alex", "Other", "x", null))
        assertEquals("Alex", contactTitle(id, null, "Alex", "x, and 2 others", null))
        assertEquals("Alex", contactTitle(id, null, null, "Alex, and 2 others", null))
        assertEquals("+1 555 0100", contactTitle(id, "", null, "+1 555 0100", null))
        // Nothing the SDK says names a person: the bridge's word for the conversation.
        for (sdk in listOf(", and 3 others", "Empty Room", "3 people", id, "telegram_1000000001, and 2 others", "!room:beeper.local")) {
            assertEquals(sdk, "Alex", contactTitle(id, null, "telegram_1000000001", sdk, "Alex"))
            assertNull(sdk, contactTitle(id, id, null, sdk, null))
        }
        // In a group too, rather the SDK's name than an ID.
        val bot = NamedMember("@telegrambot:beeper.local", "Telegram bridge bot")
        assertEquals("Alex and Sam", nameWithoutBot("Alex and Sam", false, listOf(bot, NamedMember(id, null)), 2, bot.userId))
    }

    @Test
    fun membersTheRoomCallsServiceMembersAreNobodyToTalkTo() {
        val bridge = BridgedNetwork(id = "telegram", name = "Telegram", avatarUrl = null, botId = "@telegrambot:example.org", roomType = "dm")
        val members = listOf(NamedMember("@helper:example.org", "Helper"), NamedMember("@telegram_1:example.org", "Alex"))
        assertEquals("Alex", bridgedContact(members, 2, bridge, listOf("@helper:example.org"))?.name)
        assertNull(bridgedContact(members, 3, bridge))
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
        // Pictures of this test's own, so a mark another test kept does not answer for it.
        val whatsapp = network("whatsapp", "WhatsApp").copy(avatarUrl = "mxc://example.org/mark-picture")
        val signal = network("signal", "Signal").copy(avatarUrl = "mxc://example.org/mark-missing")
        val asked = mutableListOf<String>()
        val shown = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalAvatarLoader provides { url, size ->
                asked += url
                if ("missing" in url) error("not there") else Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            }) {
                if (shown.value) Column { NetworkMark(whatsapp, 18.dp); NetworkMark(signal, 18.dp) }
            }
        }
        compose.waitForIdle()
        assertEquals(setOf("mxc://example.org/mark-picture", "mxc://example.org/mark-missing"), asked.toSet())
        compose.onNodeWithText("W", useUnmergedTree = true).assertDoesNotExist()
        compose.onAllNodesWithContentDescription("WhatsApp").assertCountEquals(1)
        compose.onAllNodesWithContentDescription("Signal").assertCountEquals(1)
        // The rows scroll away and back, as a thousand bridged rows do: the mark that was
        // fetched is kept and not fetched or decoded again, while the one that failed is
        // asked for again, as before.
        asked.clear()
        shown.value = false
        compose.waitForIdle()
        shown.value = true
        compose.waitForIdle()
        assertEquals(listOf("mxc://example.org/mark-missing"), asked)
        compose.onAllNodesWithContentDescription("WhatsApp").assertCountEquals(1)
        println("network mark re-entry: 2 marks shown again, loader asked ${asked.size} time(s) (the failed one only)")
    }

    @Test
    fun theMarkOnPicturesCanBeTurnedOff() {
        val settings = SendSettings.get(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val room = MatrixRoom(id = "!a", name = "Maya", encrypted = true, direct = true, bridge = network("whatsapp", "WhatsApp"))
        try {
            compose.setContent {
                CompositionLocalProvider(LocalAvatarLoader provides { _, size -> Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888) }) {
                    SendTheme(ThemeChoice.Light) { RowAvatar(room) }
                }
            }
            compose.waitForIdle()
            compose.onAllNodesWithContentDescription("WhatsApp").assertCountEquals(1)
            settings.setNetworkMarks(false)
            compose.waitForIdle()
            compose.onAllNodesWithContentDescription("WhatsApp").assertCountEquals(0)
            settings.setNetworkMarks(true)
            compose.waitForIdle()
            compose.onAllNodesWithContentDescription("WhatsApp").assertCountEquals(1)
        } finally {
            settings.setNetworkMarks(true)
        }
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

    @Test
    fun callsAreOfferedOnlyWhereSomeoneCanHearThem() {
        val whatsapp = network("whatsapp", "WhatsApp")
        val chat = MatrixRoom("!a", "Maya", encrypted = true, direct = true)
        assertTrue(chat.callsReach)
        assertTrue(chat.copy(bridgedAccount = true).callsReach)
        assertFalse(chat.copy(bridge = whatsapp).callsReach)
        assertFalse(chat.copy(bridge = whatsapp, direct = false, bridgedAccount = true).callsReach)
        // A bridged group on an ordinary server may have Matrix users in it.
        assertTrue(chat.copy(bridge = whatsapp, direct = false).callsReach)
    }

    @Test fun bridgeIdentifiersComeFromProfileMetadata() {
        val profile = JSONObject().put("com.beeper.bridge.identifiers", JSONArray(listOf("tel:+15551234567", "@maya", "@x:beeper.local")))
        assertEquals(listOf("+15551234567", "@maya"), bridgeIdentifiers(profile))
        assertEquals(listOf("12345"), bridgeIdentifiers(JSONObject().put("com.beeper.bridge.remote_id", "12345")))
        assertEquals(emptyList<String>(), bridgeIdentifiers(null))
    }
}
