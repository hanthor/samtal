package dev.send.matrix

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What speech recognition gets to hear of a voice message, decoded by Android's own codecs. */
@RunWith(AndroidJUnit4::class)
class TranscriptionDecodingTest {
    /** Two seconds of a 440 Hz tone in Ogg/Opus, the format of Matrix voice messages. */
    @Test
    fun aVoiceMessageBecomesSpeechAudio() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val clip = File(instrumentation.targetContext.cacheDir, "voice-tone.ogg")
        val audio = File(instrumentation.targetContext.cacheDir, "voice-tone.pcm")
        try {
            instrumentation.context.assets.open("voice-tone.ogg").use { from -> clip.outputStream().use(from::copyTo) }
            assertEquals(16_000, runBlocking { decodeSpeech(clip, audio) })
            val samples = ShortArray((audio.length() / 2).toInt()).also { ByteBuffer.wrap(audio.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
            assertTrue("two seconds: ${samples.size}", samples.size in 31_000..33_000)
            // The tone crosses zero upwards 440 times a second, whatever its loudness.
            val middle = samples.sliceArray(8_000 until 24_000)
            val crossings = (1 until middle.size).count { middle[it - 1] < 0 && middle[it] >= 0 }
            assertTrue("440 Hz: $crossings", abs(crossings - 440) < 10)
        } finally {
            clip.delete()
            audio.delete()
        }
    }
}
