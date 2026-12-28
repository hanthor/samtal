package dev.send.matrix

import java.security.GeneralSecurityException
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class BeeperFilesTest {
    /** Made with the FLOE code of the bridges themselves (mautrix-go 0.34.0): byte i of each file is i * 7 % 251. */
    private val samples = JSONArray(checkNotNull(javaClass.getResource("/floe.json")).readText()).let { all -> (0 until all.length()).map(all::getJSONObject) }

    private fun file(sample: JSONObject, hash: String? = null) = JSONObject().put("v", "com.beeper.floe.v1").put("url", "mxc://signal.example.org/photo")
        .put("floe_key", sample.getString("key")).put("floe_header", sample.getString("header")).apply { if (hash != null) put("hashes", JSONObject().put("sha256", hash)) }
    private fun JSONObject.bytes() = Base64.getDecoder().decode(getString("data"))
    private fun opened(sample: JSONObject, hash: String? = null, data: ByteArray = sample.bytes()) = beeperFile(JSONObject().put("file", file(sample, hash)).toString())!!.decrypt(data)
    private fun event(content: String, type: String = "m.room.message") = """{"type":"$type","content":$content}"""

    @Test
    fun onlyAPictureTheServerHoldsInTheClearHasAThumbnailToAskFor() {
        assertEquals("mxc://example.org/photo", plainMediaUrl("""{"url":"mxc://example.org/photo"}"""))
        // An encrypted file and a Beeper file: the server holds a blob, so the preview fetches the picture itself.
        assertNull(plainMediaUrl("""{"file":{"url":"mxc://example.org/photo","key":{},"iv":"x"}}"""))
        assertNull(plainMediaUrl(JSONObject().put("file", file(samples.first())).toString()))
        assertNull(plainMediaUrl("not json"))
        assertNull(plainMediaUrl("""{"url":"https://example.org/photo"}"""))
        // Nothing a thumbnail could be asked for: no server, no media id, or whitespace to guess at.
        assertNull(plainMediaUrl("""{"url":"mxc://"}"""))
        assertNull(plainMediaUrl("""{"url":"mxc://example.org"}"""))
        assertNull(plainMediaUrl("""{"url":"mxc://example.org/"}"""))
        assertNull(plainMediaUrl("""{"url":"mxc:///photo"}"""))
        assertNull(plainMediaUrl("""{"url":"mxc://example.org/ph oto"}"""))
    }

    @Test
    fun onlyAStillPhotoWithoutItsOwnThumbnailIsPreviewedFromTheServer() {
        fun attachment(
            kind: AttachmentKind = AttachmentKind.Image,
            mimetype: String? = "image/jpeg",
            sizeBytes: Long? = 3_000_000,
            thumbnailSourceJson: String? = null,
        ) = MatrixAttachment(kind, "photo.jpg", mimetype, sizeBytes, null, 4000, 3000, """{"url":"mxc://example.org/photo"}""", thumbnailSourceJson)
        assertTrue(useServerThumbnail(attachment()))
        assertTrue(useServerThumbnail(attachment(sizeBytes = null)))
        // Small enough that opening it reuses the original, or a thumbnail already came with it.
        assertFalse(useServerThumbnail(attachment(sizeBytes = 200_000)))
        assertFalse(useServerThumbnail(attachment(thumbnailSourceJson = """{"url":"mxc://example.org/thumb"}""")))
        // Animated pictures play from the original; a sticker's transparency may not survive a thumbnail.
        assertFalse(useServerThumbnail(attachment(mimetype = "image/gif")))
        assertFalse(useServerThumbnail(attachment(mimetype = "image/webp")))
        assertFalse(useServerThumbnail(attachment(kind = AttachmentKind.Sticker, mimetype = "image/png")))
        assertFalse(useServerThumbnail(attachment(kind = AttachmentKind.Video, mimetype = "video/mp4")))
        assertFalse(useServerThumbnail(attachment(kind = AttachmentKind.File, mimetype = "image/jpeg")))
    }

    @Test
    fun filesOfTheBridgesOpen() {
        assertEquals(listOf(0, 11, 4064, 4065, 8128, 10000), samples.map { it.getInt("size") })
        for (sample in samples) {
            val expected = ByteArray(sample.getInt("size")) { (it * 7 % 251).toByte() }
            assertArrayEquals(expected, opened(sample))
            assertArrayEquals(expected, opened(sample, sample.getString("sha256")))
        }
    }

    @Test
    fun aFileThatIsntWhatWasSentDoesntOpen() {
        val sample = samples.last()
        val data = sample.bytes()
        fun refused(open: () -> Unit) { assertThrows(GeneralSecurityException::class.java) { open() } }
        for (at in listOf(0, 5, 20, 4096, data.lastIndex)) refused { opened(sample, data = data.clone().also { it[at] = (it[at] + 1).toByte() }) }
        for (length in listOf(0, 10, 4096, 8192, data.size - 1)) refused { opened(sample, data = data.copyOf(length)) }
        refused { opened(sample, data = data.copyOfRange(4096, 8192) + data.copyOf(4096) + data.copyOfRange(8192, data.size)) }
        refused { opened(sample, hash = samples.first().getString("sha256")) }
        refused { beeperFile(JSONObject().put("file", file(sample).put("floe_key", samples.first().getString("key"))).toString())!!.decrypt(data) }
        refused { beeperFile("""{"file":{"v":"com.beeper.floe.v1","url":"mxc://a/b"}}""") }
    }

    @Test
    fun theSdkKeepsTheFilesItCanRead() {
        assertNull(beeperFile("""{"url":"mxc://example.org/com.beeper.floe.v1"}"""))
        assertNull(beeperFile("""{"file":{"v":"v2","url":"mxc://example.org/a","key":{},"iv":"","hashes":{}}}"""))
        assertNull(parseBeeperMedia(event("""{"msgtype":"m.image","body":"a.jpg","url":"mxc://example.org/a"}""")))
        assertNull(parseBeeperMedia(event("""{"msgtype":"m.text","body":"com.beeper.floe.v1"}""")))
        assertNull(parseBeeperMedia(event("""{"msgtype":"m.image","body":"a.jpg"}""")))
    }

    @Test
    fun aSignalPhotoIsReadFromTheMessage() {
        val source = file(samples[1])
        val photo = parseBeeperMedia(event("""{"msgtype":"m.image","body":"image.jpg","info":{"mimetype":"image/jpeg","w":1200,"h":900,"size":11},"file":$source}"""))!!
        assertEquals(AttachmentKind.Image, photo.attachment.kind)
        assertEquals(listOf<Any?>("image.jpg", "image/jpeg", 1200, 900, 11L, null), photo.attachment.run { listOf(filename, mimetype, width, height, sizeBytes, thumbnailSourceJson) })
        assertEquals("", photo.caption)
        assertEquals(11, beeperFile(photo.attachment.sourceJson)!!.decrypt(samples[1].bytes()).size)

        val said = parseBeeperMedia(event("""{"msgtype":"m.video","body":"The *lake*","filename":"video.mp4","format":"org.matrix.custom.html","formatted_body":"The <em>lake</em>","file":$source}"""))!!
        assertEquals(listOf<Any?>(AttachmentKind.Video, "video.mp4", "The *lake*", "The <em>lake</em>", false), listOf(said.attachment.kind, said.attachment.filename, said.caption, said.captionHtml, said.edited))

        val voice = parseBeeperMedia(event("""{"msgtype":"m.audio","body":"Voice message.ogg","org.matrix.msc3245.voice":{},"org.matrix.msc1767.audio":{"duration":2000,"waveform":[0,512,1024]},"file":$source}"""))!!
        assertEquals(listOf<Any?>(AttachmentKind.Voice, 2000L, listOf(0f, 0.5f, 1f)), voice.attachment.run { listOf(kind, durationMillis, waveform) })

        val sticker = parseBeeperMedia(event("""{"body":"😺","info":{"w":200,"h":200},"file":$source}""", "m.sticker"))!!
        assertEquals(listOf<Any?>(AttachmentKind.Sticker, "😺", ""), listOf(sticker.attachment.kind, sticker.attachment.filename, sticker.caption))

        val edited = parseBeeperMedia(event("""{"msgtype":"m.image","body":"* a","file":$source,"m.new_content":{"msgtype":"m.image","body":"Later","filename":"a.jpg","file":$source}}"""))!!
        assertEquals(listOf<Any?>("Later", true), listOf(edited.caption, edited.edited))
    }
}
