package dev.send.matrix

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/*
 * Files encrypted the way Beeper's bridges do it (MSC4571). Media a bridge leaves on its network, such as Signal's, is
 * encrypted while somebody downloads it, so its hash can't be in the message. The Matrix SDK knows neither this
 * encryption nor messages without the hash: it hands over such a photo as a message it couldn't read.
 */

private const val FLOE_VERSION = "com.beeper.floe.v1"
private const val SEGMENT = 4096
private const val NONCE = 12
private const val TAG_BITS = 128
/** The length in front of every segment, its nonce and its tag. */
private const val OVERHEAD = 4 + NONCE + TAG_BITS / 8
/** AES-256-GCM, SHA-384, segments of 4 KiB and an IV of 32 bytes. */
private val PARAMS: ByteArray = ByteBuffer.allocate(10).put(0).put(0).putInt(SEGMENT).putInt(32).array()
/** One key is good for this many segments (as a power of two). */
private const val KEY_ROTATION = 20

/** Where such a file is and what opens it. */
internal class BeeperFile(val url: String, private val key: ByteArray, private val header: ByteArray, private val sha256: ByteArray?) {
    /** The file in [data]; throws when it isn't what was sent, or is cut short. */
    fun decrypt(data: ByteArray): ByteArray {
        if (sha256 != null && !MessageDigest.isEqual(sha256, MessageDigest.getInstance("SHA-256").digest(data))) broken("its hash differs")
        val segments = beeperSegments(data.size.toLong())
        val plain = ByteArray(data.size - segments * OVERHEAD)
        val opener = Opener()
        for (at in 0 until segments) {
            val start = at * SEGMENT
            val length = if (at == segments - 1) data.size - start else SEGMENT
            opener.open(at, segments, data, start, length, plain, at * (SEGMENT - OVERHEAD))
        }
        return plain
    }

    /**
     * The file in [encrypted], written to [plain] a 4 KiB segment at a time, so a video of any size
     * opens in a few kilobytes of heap. Throws when it isn't what was sent, or is cut short, and
     * [plain] is then deleted rather than left holding unverified plaintext (the hash is only known
     * once the last segment is read). Stops between segments when the caller is cancelled, so
     * signing out does not wait for a large file to finish opening. Blocking file work: the caller
     * is on an IO dispatcher.
     */
    suspend fun decryptTo(encrypted: File, plain: File) {
        try {
            val context = currentCoroutineContext()
            val size = encrypted.length()
            val segments = beeperSegments(size)
            val opener = Opener()
            val hash = sha256?.let { MessageDigest.getInstance("SHA-256") }
            val segment = ByteArray(SEGMENT)
            val opened = ByteArray(SEGMENT - OVERHEAD)
            FileInputStream(encrypted).use { input ->
                FileOutputStream(plain).use { output ->
                    for (at in 0 until segments) {
                        context.ensureActive()
                        val length = if (at == segments - 1) (size - at.toLong() * SEGMENT).toInt() else SEGMENT
                        var read = 0
                        while (read < length) {
                            val count = input.read(segment, read, length - read)
                            if (count < 0) broken("it is cut short")
                            read += count
                        }
                        hash?.update(segment, 0, length)
                        output.write(opened, 0, opener.open(at, segments, segment, 0, length, opened, 0))
                    }
                }
            }
            if (sha256 != null && !MessageDigest.isEqual(sha256, hash!!.digest())) broken("its hash differs")
        } catch (failure: Exception) {
            plain.delete()
            throw failure
        }
    }

    /**
     * Downloads this file's ciphertext beside [partial] with [download] and opens it into [partial].
     * The ciphertext is deleted however it ends — opened, refused, or cancelled — and a refused or
     * cancelled opening leaves no plaintext behind either.
     */
    suspend fun decryptDownloadedTo(partial: File, download: suspend (encrypted: File) -> Unit) {
        val encrypted = File(partial.parentFile, "${partial.name}.floe")
        try {
            download(encrypted)
            decryptTo(encrypted, partial)
        } catch (failure: Exception) {
            partial.delete()
            throw failure
        } finally {
            encrypted.delete()
        }
    }

    /** Opens segments under this file's key, after checking the header belongs to it. */
    private inner class Opener {
        private val iv: ByteArray
        private val messageKey: ByteArray
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        private var segmentKey: SecretKeySpec? = null

        init {
            if (key.size != 32 || header.size != PARAMS.size + 32 + 32) broken("its key or header has the wrong length")
            iv = header.copyOfRange(PARAMS.size, PARAMS.size + 32)
            if (!header.copyOf(PARAMS.size).contentEquals(PARAMS)) broken("it uses other parameters")
            if (!MessageDigest.isEqual(derive(key, iv, "HEADER_TAG:".toByteArray(), 32), header.copyOfRange(PARAMS.size + 32, header.size))) broken("its header doesn't belong to its key")
            messageKey = derive(key, iv, "MESSAGE_KEY:".toByteArray(), 48)
        }

        /** Segment [at] of [segments], at [start] in [data] and [length] long, opened into [plain] at [plainAt]; its length. */
        fun open(at: Int, segments: Int, data: ByteArray, start: Int, length: Int, plain: ByteArray, plainAt: Int): Int {
            val last = at == segments - 1
            if (ByteBuffer.wrap(data, start, 4).getInt() != if (last) length else -1) broken("it is cut short")
            if (segmentKey == null || at % (1 shl KEY_ROTATION) == 0) {
                val first = (at shr KEY_ROTATION).toLong() shl KEY_ROTATION
                segmentKey = SecretKeySpec(derive(messageKey, iv, "DEK:".toByteArray() + ByteBuffer.allocate(8).putLong(first).array(), 32), "AES")
            }
            cipher.init(Cipher.DECRYPT_MODE, segmentKey, GCMParameterSpec(TAG_BITS, data, start + 4, NONCE))
            cipher.updateAAD(ByteBuffer.allocate(9).putLong(at.toLong()).put(if (last) 1 else 0).array())
            return cipher.doFinal(data, start + 4 + NONCE, length - 4 - NONCE, plain, plainAt)
        }
    }

    /** HKDF-Expand with SHA-384. */
    private fun derive(from: ByteArray, iv: ByteArray, purpose: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA384").apply { init(SecretKeySpec(from, "HmacSHA384")) }
        // One block is 48 bytes, the most that is asked for.
        return mac.doFinal(PARAMS + iv + purpose + byteArrayOf(1)).copyOf(length)
    }

    private fun broken(why: String): Nothing = throw GeneralSecurityException("Encrypted file unreadable: $why")
}

/** How many 4 KiB segments a ciphertext of [size] bytes holds; throws when it is cut short, or too large to count. */
internal fun beeperSegments(size: Long): Int {
    // Counted this way so a size near Long.MAX_VALUE cannot wrap the count back to small.
    val segments = if (size <= 0) 1L else (size - 1) / SEGMENT + 1
    if (segments > Int.MAX_VALUE) throw GeneralSecurityException("Encrypted file unreadable: it is too large")
    if (size < (segments - 1) * SEGMENT + OVERHEAD) throw GeneralSecurityException("Encrypted file unreadable: it is cut short")
    return segments.toInt()
}

/** The file of the media source [sourceJson], if it is one of these; null for every other, which the SDK reads. */
internal fun beeperFile(sourceJson: String): BeeperFile? {
    if (FLOE_VERSION !in sourceJson) return null
    val file = JSONObject(sourceJson).optJSONObject("file")?.takeIf { it.opt("v") == FLOE_VERSION } ?: return null
    fun bytes(from: JSONObject?, name: String) = (from?.opt(name) as? String)?.let { Base64.getDecoder().decode(it) }
    return BeeperFile(
        url = file.getString("url"),
        key = bytes(file, "floe_key") ?: throw GeneralSecurityException("Encrypted file without a key"),
        header = bytes(file, "floe_header") ?: throw GeneralSecurityException("Encrypted file without a header"),
        sha256 = bytes(file.optJSONObject("hashes"), "sha256"),
    )
}

/** What a message with such a file holds; [caption] is empty without one. */
internal class BeeperMedia(val attachment: MatrixAttachment, val caption: String, val captionHtml: String?, val edited: Boolean)

/** Reads the message [event] (its JSON), which the SDK couldn't; null unless it carries a file of this kind. */
internal fun parseBeeperMedia(event: String): BeeperMedia? {
    if (FLOE_VERSION !in event) return null
    val whole = runCatching { JSONObject(event) }.getOrNull() ?: return null
    val sent = whole.optJSONObject("content") ?: return null
    val content = sent.optJSONObject("m.new_content") ?: sent
    val info = content.optJSONObject("info")
    val source = content.source("file", "url") ?: return null
    val thumbnail = info?.source("thumbnail_file", "thumbnail_url")
    if (FLOE_VERSION !in source && FLOE_VERSION !in thumbnail.orEmpty()) return null
    val kind = when {
        whole.opt("type") == "m.sticker" -> AttachmentKind.Sticker
        else -> when (content.opt("msgtype")) {
            "m.image" -> AttachmentKind.Image
            "m.video" -> AttachmentKind.Video
            "m.audio" -> if (content.has("org.matrix.msc3245.voice")) AttachmentKind.Voice else AttachmentKind.Audio
            "m.file" -> AttachmentKind.File
            else -> return null
        }
    }
    val body = content.optString("body")
    val filename = (content.opt("filename") as? String)?.ifBlank { null }
    // As the Matrix specification has it: the text is a caption only beside a file name that differs.
    val caption = body.takeIf { filename != null && filename != body && kind != AttachmentKind.Sticker }.orEmpty()
    val audio = content.optJSONObject("org.matrix.msc1767.audio")
    fun number(name: String) = (info?.opt(name) as? Number)?.toLong()?.takeIf { it > 0 }
    return BeeperMedia(
        MatrixAttachment(
            kind = kind,
            filename = filename ?: body.ifBlank { str(if (kind == AttachmentKind.Sticker) R.string.sticker else R.string.file) },
            mimetype = info?.opt("mimetype") as? String,
            sizeBytes = number("size"),
            durationMillis = number("duration") ?: (audio?.opt("duration") as? Number)?.toLong(),
            width = number("w")?.toInt(),
            height = number("h")?.toInt(),
            sourceJson = source,
            thumbnailSourceJson = thumbnail,
            waveform = audio?.optJSONArray("waveform")?.let { levels -> (0 until levels.length()).map { (levels.optInt(it) / 1024f).coerceIn(0f, 1f) } }.orEmpty(),
        ),
        caption = caption,
        captionHtml = (content.opt("formatted_body") as? String)?.takeIf { caption.isNotEmpty() && content.opt("format") == "org.matrix.custom.html" },
        edited = content !== sent,
    )
}

/** A media source as the SDK writes it, of the encrypted [file] or else the plain [url] of a message. */
private fun JSONObject.source(file: String, url: String): String? =
    optJSONObject(file)?.takeIf { (it.opt("url") as? String)?.startsWith("mxc://") == true }?.let { JSONObject().put("file", it).toString() }
        ?: (opt(url) as? String)?.takeIf { it.startsWith("mxc://") }?.let { JSONObject().put("url", it).toString() }
