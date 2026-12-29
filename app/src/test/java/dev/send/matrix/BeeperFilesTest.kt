package dev.send.matrix

import java.io.File
import java.security.GeneralSecurityException
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class BeeperFilesTest {
    @get:Rule val folder = TemporaryFolder()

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
        // Animated pictures play from the original.
        assertFalse(useServerThumbnail(attachment(mimetype = "image/gif")))
        assertFalse(useServerThumbnail(attachment(mimetype = "image/webp")))
        assertFalse(useServerThumbnail(attachment(kind = AttachmentKind.Sticker, mimetype = "image/gif")))
        // A still sticker previews from a thumbnail far below a photo's floor: the grid never opens it.
        assertTrue(useServerThumbnail(attachment(kind = AttachmentKind.Sticker, mimetype = "image/png", sizeBytes = 400_000)))
        assertTrue(useServerThumbnail(attachment(kind = AttachmentKind.Sticker, mimetype = "image/webp", sizeBytes = null)))
        assertFalse(useServerThumbnail(attachment(kind = AttachmentKind.Sticker, mimetype = "image/png", sizeBytes = 32_768)))
        // A JPEG thumbnail of an alpha-capable sticker flattened it and is refused; PNG keeps the alpha,
        // and a JPEG source had none to lose.
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        assertTrue(thumbnailFlattensAlpha("image/png", jpeg))
        assertTrue(thumbnailFlattensAlpha("image/webp", jpeg))
        assertFalse(thumbnailFlattensAlpha("image/png", png))
        assertFalse(thumbnailFlattensAlpha("image/jpeg", jpeg))
        assertFalse(thumbnailFlattensAlpha(null, jpeg))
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

    /** The same files, opened from disk a segment at a time as a large attachment is. */
    @Test
    fun filesOpenFromDiskSegmentBySegment() = runBlocking {
        for (sample in samples) {
            val encrypted = folder.newFile().apply { writeBytes(sample.bytes()) }
            val plain = File(folder.root, "plain-${sample.getInt("size")}")
            beeperFile(JSONObject().put("file", file(sample, sample.getString("sha256"))).toString())!!.decryptTo(encrypted, plain)
            assertArrayEquals(ByteArray(sample.getInt("size")) { (it * 7 % 251).toByte() }, plain.readBytes())
        }
        val sample = samples.last()
        var refusedAt = 0
        suspend fun refused(data: ByteArray, hash: String? = null) {
            val encrypted = folder.newFile().apply { writeBytes(data) }
            val plain = File(folder.root, "refused-${refusedAt++}")
            val failure = runCatching {
                beeperFile(JSONObject().put("file", file(sample, hash)).toString())!!.decryptTo(encrypted, plain)
            }.exceptionOrNull()
            assertTrue(failure is GeneralSecurityException)
            // Unverified plaintext is not left behind, whichever check refused it.
            assertFalse(plain.exists())
        }
        refused(sample.bytes().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() })
        refused(sample.bytes().copyOf(sample.bytes().size - 1))
        refused(sample.bytes(), samples.first().getString("sha256"))
    }

    /** However a downloaded Beeper file ends, its ciphertext — and any refused plaintext — is gone. */
    @Test
    fun aDownloadedFileLeavesNoCiphertextBehind() = runBlocking {
        val sample = samples.last()
        fun beeper(hash: String? = sample.getString("sha256")) =
            beeperFile(JSONObject().put("file", file(sample, hash)).toString())!!

        val plain = File(folder.root, "opened.part")
        beeper().decryptDownloadedTo(plain) { it.writeBytes(sample.bytes()) }
        assertArrayEquals(ByteArray(sample.getInt("size")) { (it * 7 % 251).toByte() }, plain.readBytes())
        assertFalse(File(folder.root, "opened.part.floe").exists())

        // A hash that differs: neither the ciphertext nor the plaintext it opened to stays.
        val wrongHash = File(folder.root, "wrong-hash.part")
        assertTrue(runCatching {
            beeper(samples.first().getString("sha256")).decryptDownloadedTo(wrongHash) { it.writeBytes(sample.bytes()) }
        }.exceptionOrNull() is GeneralSecurityException)
        assertFalse(wrongHash.exists())
        assertFalse(File(folder.root, "wrong-hash.part.floe").exists())

        // A download that fails part-way, and a caller who leaves during it, likewise.
        val failed = File(folder.root, "failed.part")
        assertTrue(runCatching {
            beeper().decryptDownloadedTo(failed) { it.writeBytes(sample.bytes()); error("offline") }
        }.exceptionOrNull() is IllegalStateException)
        assertFalse(failed.exists())
        assertFalse(File(folder.root, "failed.part.floe").exists())

        val left = File(folder.root, "left.part")
        val opening = async {
            beeper().decryptDownloadedTo(left) {
                it.writeBytes(sample.bytes())
                currentCoroutineContext()[Job]!!.cancel()
            }
        }
        assertTrue(runCatching { opening.await() }.exceptionOrNull() is CancellationException)
        assertFalse(left.exists())
        assertFalse(File(folder.root, "left.part.floe").exists())
    }

    @Test
    fun segmentCountsHoldAtTheEdges() {
        assertEquals(1, beeperSegments(32))
        assertEquals(1, beeperSegments(4096))
        assertEquals(2, beeperSegments(4096 + 32))
        assertEquals(Int.MAX_VALUE, beeperSegments(Int.MAX_VALUE.toLong() * 4096))
        // Cut short, and larger than a segment count can hold, are refused before anything is read.
        for (size in listOf(0L, 31L, 4097L, 4096L + 31, (Int.MAX_VALUE.toLong() + 1) * 4096, Long.MAX_VALUE)) {
            assertThrows(GeneralSecurityException::class.java) { beeperSegments(size) }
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
