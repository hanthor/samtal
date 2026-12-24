package dev.send.matrix.calls

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject

/**
 * A ringback of one's own: a short clip its owner names in their profile (MSC4133), which whoever calls them may hear
 * while it rings. It is public, like a profile picture.
 *
 * Both ends make the same of it with [prepare]: ten seconds at most, mono, and no louder than the usual ringback's
 * neighbourhood. The caller doesn't take the other end's word for any of that.
 */
internal object Ringback {
    const val FIELD = "dev.send.ringback"
    const val MIME_TYPE = "audio/wav"
    const val RATE = 22_050
    const val MAX_SECONDS = 10
    /** What is downloaded at most: ten seconds as [prepare] writes them, and some. */
    const val MAX_BYTES = 512 * 1024
    /** A file picked to make a clip of, before it is cut. */
    const val MAX_PICKED_BYTES = 20 * 1024 * 1024

    /** The clip [field] (the profile field's value) names, if it is one to fetch. */
    fun url(field: JSONObject?): String? {
        val url = field?.optString("url").orEmpty()
        if (!url.startsWith("mxc://") || url.removePrefix("mxc://").split('/').let { it.size != 2 || it.any(String::isBlank) }) return null
        return url.takeIf { field!!.optLong("size", 0) <= MAX_BYTES }
    }

    fun field(url: String, size: Int): JSONObject = JSONObject()
        .put("url", url)
        .put("mimetype", MIME_TYPE)
        .put("size", size)
        .put("duration_ms", (size - WAV_HEADER) * 1000L / (RATE * 2))

    /** All of [input], or null when it is longer than [max] bytes. */
    fun readAtMost(input: InputStream, max: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return out.toByteArray()
            if (out.size() + read > max) return null
            out.write(buffer, 0, read)
        }
    }

    /** [source] (any audio Android can play) as the clip to upload or to loop; null when it holds no sound. */
    fun prepare(source: File): ByteArray? = decode(source)?.takeIf { it.isNotEmpty() }?.let { wav(level(it)) }

    /** Turned down (or a little up) to about -20 dBFS on average, peaks no higher than -6 dBFS. */
    fun level(samples: ShortArray): ShortArray {
        var peak = 0
        var squares = 0.0
        for (sample in samples) {
            peak = maxOf(peak, kotlin.math.abs(sample.toInt()))
            squares += sample.toDouble() * sample
        }
        if (peak == 0) return samples
        val gain = minOf(AVERAGE / kotlin.math.sqrt(squares / samples.size), PEAK / peak, MOST_GAIN)
        return ShortArray(samples.size) { (samples[it] * gain).toInt().toShort() }
    }

    fun wav(samples: ShortArray): ByteArray {
        val data = samples.size * 2
        val out = ByteBuffer.allocate(WAV_HEADER + data).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray())
        out.putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
        out.put("data".toByteArray()).putInt(data)
        samples.forEach { out.putShort(it) }
        return out.array()
    }

    /** The first [MAX_SECONDS] of [source] as mono [RATE] samples. */
    private fun decode(source: File): ShortArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(source.path)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val out = ShortArray(RATE * MAX_SECONDS)
            var written = 0
            var read = 0L
            var fed = false
            val info = MediaCodec.BufferInfo()
            val deadline = System.nanoTime() + DECODE_LIMIT_NS
            while (written < out.size && System.nanoTime() < deadline) {
                if (!fed) {
                    val index = decoder.dequeueInputBuffer(WAIT_US)
                    if (index >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            fed = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, WAIT_US)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val now = decoder.outputFormat
                    rate = now.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = now.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    // Anything but 16-bit would be read as noise.
                    if (now.containsKey(MediaFormat.KEY_PCM_ENCODING) && now.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT) return null
                }
                if (index < 0) continue
                val samples = decoder.getOutputBuffer(index)!!.apply { position(info.offset); limit(info.offset + info.size) }.order(ByteOrder.nativeOrder()).asShortBuffer()
                val frames = samples.remaining() / channels
                // The nearest sample is near enough for a ringback.
                var frame = (written.toLong() * rate / RATE - read).coerceAtLeast(0)
                while (frame < frames && written < out.size) {
                    var sum = 0
                    for (channel in 0 until channels) sum += samples.get(frame.toInt() * channels + channel)
                    out[written++] = (sum / channels).toShort()
                    frame = written.toLong() * rate / RATE - read
                }
                read += frames
                decoder.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            return out.copyOf(written)
        } catch (failure: Exception) {
            android.util.Log.w("Ringback", "A ringback clip could not be read", failure)
            return null
        } finally {
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    private const val WAV_HEADER = 44
    private const val AVERAGE = 0.1 * Short.MAX_VALUE
    private const val PEAK = 0.5 * Short.MAX_VALUE
    private const val MOST_GAIN = 4.0
    private const val WAIT_US = 10_000L
    private const val DECODE_LIMIT_NS = 5_000_000_000L
}
