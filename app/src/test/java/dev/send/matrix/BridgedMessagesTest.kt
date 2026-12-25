package dev.send.matrix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
class BridgedMessagesTest {
    @get:Rule
    val compose = createComposeRule()

    private val bot = "@whatsappbot:bridges.example.org"
    private fun event(content: String) = """{"type":"m.room.message","content":$content}"""
    private fun extras(content: String) = parseMessageExtras(event(content))
    private fun message(id: String = "\$a", text: String = "Hello", own: Boolean = false, attachment: MatrixAttachment? = null) =
        MatrixMessage(id = id, sender = bot, text = text, own = own, timestampMillis = 1_760_000_000_000, reactions = emptyList(), senderName = "WhatsApp bridge", senderAvatarUrl = "mxc://example.org/bot", attachment = attachment)
    private fun photo(kind: AttachmentKind = AttachmentKind.Image) = MatrixAttachment(
        kind = kind, filename = "photo.jpg", mimetype = "image/jpeg", sizeBytes = 1, durationMillis = null, width = 40, height = 30,
        sourceJson = """{"url":"mxc://example.org/photo"}""", thumbnailSourceJson = null,
    )

    @Test
    fun aRelayedMessageIsTheWritersOwn() {
        val read = extras("""{"body":"Maya: Hello there","com.beeper.per_message_profile":{"id":"u1","displayname":"Maya","avatar_url":"mxc://example.org/maya","has_fallback":true}}""")
        val shown = withExtras(message(text = "Maya: Hello there").copy(spans = listOf(TextSpan(0, 6, TextLook.Bold), TextSpan(12, 17, TextLook.Italic))), read)
        assertEquals("Maya", shown.senderName)
        assertEquals("mxc://example.org/maya", shown.senderAvatarUrl)
        assertEquals("Hello there", shown.text)
        assertEquals(listOf(TextSpan(6, 11, TextLook.Italic)), shown.spans)
        assertEquals(bot, shown.sender)
        // Without a picture of their own they don't get the bridge's.
        val plain = withExtras(message(text = "Bo: hi"), extras("""{"com.beeper.per_message_profile":{"id":"u2","displayname":"Bo"}}"""))
        assertNull(plain.senderAvatarUrl)
        assertEquals("the name isn't said to be in the text", "Bo: hi", plain.text)
        // Two people behind one account don't share a cluster.
        assertFalse(sameCluster(shown, plain))
        assertTrue(sameCluster(shown, shown.copy(id = "\$b")))
    }

    @Test
    fun anEncryptedPictureBringsItsKey() {
        val file = """{"url":"mxc://example.org/secret","key":{"k":"abc"},"iv":"iv","hashes":{"sha256":"h"},"v":"v2"}"""
        val profile = extras("""{"com.beeper.per_message_profile":{"id":"u1","displayname":"Maya","avatar_url":"mxc://example.org/plain","avatar_file":$file}}""").profile!!
        assertEquals("abc", JSONObject(profile.avatar!!).getJSONObject("file").getJSONObject("key").getString("k"))
        // Half a file is no file.
        assertEquals("mxc://example.org/plain", extras("""{"com.beeper.per_message_profile":{"id":"u1","avatar_url":"mxc://example.org/plain","avatar_file":{"url":"mxc://example.org/x"}}}""").profile!!.avatar)
    }

    @Test
    fun onlyTheBridgeIsBelieved() {
        assertTrue(fromBridge(bot, bot))
        assertTrue(fromBridge("@whatsapp_467:bridges.example.org", bot))
        assertFalse(fromBridge("@mallory:example.org", bot))
        assertFalse(fromBridge("@mallory:example.org", null))
        assertFalse(fromBridge("mallory", "bot"))
        val read = extras("""{"com.beeper.per_message_profile":{"id":"u1","displayname":"Maya"},"com.beeper.action_message":{"type":"call"},"com.beeper.view_limited":{"type":"count","count":1},"com.beeper.unresolved_media":{},"com.beeper.linkpreviews":[]}""")
        assertEquals(MessageExtras(linkPreviews = emptyList()), read.believed(false))
        assertEquals(read, read.believed(true))
        // A bridge is one when its own bot says so, not when somebody with the rights for it does.
        val content = JSONObject("""{"bridgebot":"$bot","protocol":{"id":"whatsapp"},"channel":{"id":"1","fi.mau.receiver":"467"}}""")
        assertEquals(bot, parseBridge(content, bot)!!.trustedBot)
        assertNull(parseBridge(content, "@mallory:example.org")!!.trustedBot)
        assertEquals("467", bridgeFromJson(parseBridge(content, bot)!!.toJson()).login)
    }

    @Test
    fun theLatestTextCountsAndNonsenseIsLeftOut() {
        assertEquals("New", extras("""{"com.beeper.per_message_profile":{"id":"o","displayname":"Old"},"m.new_content":{"com.beeper.per_message_profile":{"id":"n","displayname":"New"}}}""").profile!!.name)
        val read = extras("""{"com.beeper.per_message_profile":{"displayname":5},"com.beeper.view_limited":{"type":"count","count":0},"com.beeper.linkpreviews":"x","com.beeper.action_message":{"type":"dance"},"com.beeper.unresolved_media":{"media_type":"video"}}""")
        assertNull(read.profile)
        assertNull(read.viewLimit)
        assertNull(read.linkPreviews)
        assertNull(read.videoCall)
        assertEquals("video", read.unfetched!!.type)
        assertEquals(MessageExtras.NONE, extras("""{"body":"Hello"}"""))
        assertEquals(MessageExtras.NONE, parseMessageExtras("com.beeper.linkpreviews but not JSON"))
    }

    @Test
    fun previewsComeWithTheMessage() {
        val read = extras(
            """{"com.beeper.linkpreviews":[
                {"matched_url":"javascript:alert(1)","og:title":"No"},
                {"matched_url":"https://example.org/a","og:title":" Title ","og:description":"Words","og:image":"mxc://example.org/i","og:image:width":"640"},
                {"matched_url":"https://example.org/b"},
                {"og:url":"https://example.org/c","og:title":"C","og:image":"mxc://example.org/c","beeper:image:encryption":{"key":{},"iv":"i","hashes":{}}},
                7]}""",
        ).linkPreviews!!
        assertEquals(listOf("https://example.org/a", "https://example.org/c"), read.map { it.url })
        assertEquals(SentLinkPreview("https://example.org/a", "Title", "Words", read[0].imageSource), read[0])
        assertEquals("mxc://example.org/i", JSONObject(read[0].imageSource!!).getString("url"))
        assertEquals("mxc://example.org/c", JSONObject(read[1].imageSource!!).getJSONObject("file").getString("url"))
    }

    @Test
    fun aMissedCallIsACallRow() {
        val read = extras("""{"body":"Missed video call","com.beeper.action_message":{"type":"call","call_type":"video"}}""")
        val call = withExtras(message(text = "Missed video call"), read).call!!
        assertTrue(call.video)
        assertEquals("Missed video call", call.label)
        assertFalse("nobody can call back from here", call.missed)
    }

    @Test
    fun mediaForOneLookIsntAnAttachment() {
        val read = extras("""{"com.beeper.view_limited":{"type":"count","count":1}}""")
        val shown = withExtras(message(text = "", attachment = photo()), read)
        assertNull(shown.attachment)
        assertEquals(1, shown.viewOnce!!.limit.times)
        assertFalse(actionsFor(shown).forward)
        assertEquals("View-once photo", messagePreviewText(shown))
        // One's own is one's own to see.
        assertEquals(photo(), withExtras(message(own = true, attachment = photo()), read).attachment)
        assertEquals(4_000L, extras("""{"com.beeper.view_limited":{"type":"time","time":4000}}""").viewLimit!!.millis)
    }

    @Test
    fun theBridgesNotesAreRead() {
        fun note(type: String, content: String, sender: String = bot) = JSONObject().put("type", type).put("sender", sender).put("content", JSONObject(content))
        fun words(target: String, said: String) = """{"m.text":[{"body":"<b>$said</b>","mimetype":"text/html"},{"body":"$said"}],"com.beeper.relates_to":{"event_id":"$target"}}"""
        fun left(count: String) = """{"remaining_count":$count,"m.relates_to":{"event_id":"${'$'}p"}}"""
        val notes = parseBridgeNotes(
            JSONArray(listOf(
                note(TRANSCRIPTION, words("\$v", "See you at six")), note(TRANSCRIPTION, words("\$w", "Lies"), "@mallory:example.org"), note(TRANSCRIPTION, "{}"),
                note(VIEW_LIMITED, left("0")), note(VIEW_LIMITED, left("2")), note(VIEW_LIMITED, left("\"3\"")),
            )),
            bot,
        )
        assertEquals(BridgeNotes(mapOf("\$v" to "See you at six"), mapOf("\$p" to 0)), notes)
        val shown = withBridgeNotes(listOf(message("\$v"), message("\$p"), message("\$x")), notes)
        assertEquals(listOf("See you at six", null, null), shown.map { it.transcript })
        assertEquals(listOf(null, 0, null), shown.map { it.viewsLeft })
    }

    private var messages by mutableStateOf(emptyList<MatrixMessage>())
    private val asked = mutableListOf<String>()

    private fun conversation(bridge: BridgeActions?, vararg shown: MatrixMessage, loadMedia: MediaLoader = { _, _ -> error("No media here.") }) {
        messages = shown.toList()
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                ConversationScreen(
                    title = "Maya", isDirect = false, draft = "", onDraft = {}, messages = messages, onBack = {}, onSend = {}, onOlder = {}, onReact = { _, _ -> }, onCall = {},
                    onSendAttachment = {}, onSendVoice = {}, loadMedia = loadMedia, uploading = false, error = "", decryptionActionLabel = null, onDecryptionAction = {},
                    loadLinkPreview = { url -> asked += "preview $url"; null }, bridge = bridge,
                )
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun mediaForOneLookOpensWhenTheBridgeAgrees() {
        val once = withExtras(message("\$once", text = "", attachment = photo()), extras("""{"com.beeper.view_limited":{"type":"count","count":1}}"""))
        var refuse = true
        conversation(
            BridgeActions(
                "WhatsApp",
                view = { asked += it.id; if (refuse) error("The network didn’t allow that.") },
                viewed = { asked += "closed"; messages = listOf(once.copy(viewsLeft = 0)) },
            ),
            once,
        )
        compose.onNodeWithText("View-once photo").assertIsDisplayed()
        compose.onNodeWithText("Can be opened 1 time").assertIsDisplayed()
        saveScreenshot(compose, "bridge-view-once")
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithText("The network didn’t allow that.").assertIsDisplayed()
        compose.onNodeWithTag(MEDIA_VIEWER_TAG).assertDoesNotExist()
        refuse = false
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithTag(MEDIA_VIEWER_TAG).assertExists()
        assertEquals(listOf("\$once", "\$once"), asked)
        // Spent, it can't be opened again.
        compose.runOnIdle { messages = listOf(once.copy(viewsLeft = 0)) }
        compose.onNodeWithText("Opened").assertExists()
        compose.onNodeWithText("Open").assertDoesNotExist()
    }

    @Test
    fun withoutAWayToAskItIsSaidWhereToOpenIt() {
        conversation(BridgeActions("WhatsApp"), withExtras(message(text = "", attachment = photo()), extras("""{"com.beeper.view_limited":{"type":"count","count":1}}""")))
        compose.onNodeWithText("Open it in the WhatsApp app").assertIsDisplayed()
        compose.onNodeWithText("Open").assertDoesNotExist()
    }

    @Test
    fun whatTheBridgeAddsShowsInTheConversation() {
        val relayed = withExtras(message("\$1", text = "Have a look https://example.org/a"), extras("""{"com.beeper.per_message_profile":{"id":"u1","displayname":"Astrid"},"com.beeper.linkpreviews":[{"matched_url":"https://example.org/a","og:title":"A cabin by the lake","og:site_name":"Your bank"}]}"""))
        val none = withExtras(message("\$2", text = "https://example.org/b"), extras("""{"com.beeper.linkpreviews":[],"com.beeper.per_message_profile":{"id":"u2","displayname":"Olle"}}"""))
        val call = withExtras(message("\$3", text = "Missed voice call"), extras("""{"com.beeper.action_message":{"type":"call","call_type":"voice"}}"""))
        val left = withExtras(message("\$4", text = "Photo"), extras("""{"com.beeper.unresolved_media":{"media_type":"image"}}"""))
        val voice = message("\$5", text = "", attachment = photo(AttachmentKind.Voice).copy(durationMillis = 3000)).copy(transcript = "See you at six")
        conversation(BridgeActions("WhatsApp", fetch = { asked += "fetch ${it.id}" }), relayed, none, call, left, voice)
        saveScreenshot(compose, "bridge-messages")
        compose.onNodeWithText("Astrid").assertExists()
        compose.onNodeWithText("Olle").assertExists()
        compose.onNodeWithText("A cabin by the lake").assertExists()
        // Where the link leads, not what the sender calls it.
        compose.onNodeWithText("example.org").assertExists()
        compose.onNodeWithText("Your bank").assertDoesNotExist()
        compose.onNodeWithText("Missed voice call").assertExists()
        compose.onNodeWithText("Load photo").performClick()
        compose.onNodeWithText("View transcript").performClick()
        compose.onNodeWithText("See you at six").assertExists()
        assertEquals("the sender's app has looked for previews already", listOf("fetch \$4"), asked)
    }
}
