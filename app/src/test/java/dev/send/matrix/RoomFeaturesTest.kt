package dev.send.matrix

import java.io.StringReader
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class RoomFeaturesTest {
    private val content = """{
        "reply": 2, "edit": 2, "edit_max_count": 1, "edit_max_age": 900, "delete": -1,
        "reaction": 2, "allowed_reactions": ["👍", "❤️", "🔥"], "max_text_length": 10,
        "file": {"m.image": {"mime_types": {"image/*": 2, "image/webp": -2}, "max_size": 100}, "m.file": {"mime_types": {"*/*": 1}}}
    }"""
    private val features = parseRoomFeatures(JSONObject(content))!!
    private val message = MatrixMessage(id = "\$1", sender = "@me:x", text = "hi", own = true, timestampMillis = 0, reactions = emptyList(), editable = true)

    @Test
    fun actionsFollowWhatTheNetworkSays() {
        val soon = actionsFor(message, features, now = 60_000)
        assertTrue(soon.reply && soon.edit && soon.react)
        assertFalse(soon.delete)
        assertFalse(actionsFor(message, features, now = 901_000).edit)
        assertFalse(actionsFor(message.copy(edited = true), features, now = 60_000).edit)
        // Nothing said, nothing held back.
        assertTrue(actionsFor(message, null, now = 901_000).let { it.edit && it.delete })
        // Not yet on the server: it can still be taken back.
        assertTrue(actionsFor(message.copy(id = "local", status = DeliveryStatus.Sending), features).delete)
    }

    @Test
    fun whatIsNotListedIsNotSupported() {
        val none = parseRoomFeatures(JSONObject("""{"id": "x"}"""))!!
        assertFalse(none.canReply || none.canReact || none.canPoll || none.canSendLocation || none.canSend("m.image"))
        assertNull(parseRoomFeatures(JSONObject()))
    }

    @Test
    fun reactionsUseTheNetworksSpelling() {
        assertEquals("❤️", features.reactionKey("❤"))
        assertNull(features.reactionKey("😂"))
        assertEquals(listOf("👍", "❤️", "🔥"), quickReactions(features.allowedReactions))
        assertEquals(QuickReactions, quickReactions(null))
    }

    @Test
    fun filesAreCheckedByTypeAndSize() {
        assertEquals(FileCheck.Ok, features.checkFile("m.image", "image/png", 100))
        assertEquals(FileCheck.TooLarge(100), features.checkFile("m.image", "image/png", 101))
        assertEquals(FileCheck.Unsupported, features.checkFile("m.image", "image/webp", 1))
        assertEquals(FileCheck.Unsupported, features.checkFile("m.video", "video/mp4", 1))
        assertEquals(FileCheck.Ok, features.checkFile("m.file", "audio/ogg; codecs=opus", 1))
        val shortcuts = attachmentShortcuts(stickers = true, schedule = false, location = true, poll = true, features = features)
        assertTrue(AttachmentShortcut.Gallery in shortcuts && AttachmentShortcut.Files in shortcuts)
        assertFalse(AttachmentShortcut.Stickers in shortcuts || AttachmentShortcut.Poll in shortcuts || AttachmentShortcut.Location in shortcuts)
    }

    @Test
    fun classicSyncKeepsThemThroughSavingAndForgetsThem() {
        fun sync(event: String) = """{"next_batch": "n", "rooms": {"join": {
            "!a:x": {"state": {"events": [$event]}}, "!b:x": {"state": {"events": [$event]}}}}}"""
        fun event(body: String) = """{"type": "com.beeper.room_features", "state_key": "@bot:x", "content": $body}"""
        val marks = RoomMarks().updatedBy(readClassicMarks(StringReader(sync(event(content))), first = true).marks)
        assertEquals(features, marks.features("!a:x"))
        assertEquals(1, marks.toJson().getJSONArray("feature_sets").length())
        assertEquals(marks, RoomMarks.fromJson(marks.toJson()))
        val gone = marks.updatedBy(readClassicMarks(StringReader(sync(event("{}"))), first = false).marks)
        assertNull(gone.features("!a:x"))
    }
}
