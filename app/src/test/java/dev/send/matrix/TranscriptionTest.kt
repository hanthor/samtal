package dev.send.matrix

import android.Manifest
import android.app.Application
import android.os.Bundle
import android.speech.RecognitionSupport
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.io.File

/** Transcripts of voice messages, with a stand-in for the phone's recognizer. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class TranscriptionTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val locale = Locale.getDefault()

    @Before fun english() = Locale.setDefault(Locale.UK)
    @After fun restore() = Locale.setDefault(locale)

    private fun words(vararg text: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(*text)) }

    /** Runs a recognition up to where the phone listens; [then] plays the phone. */
    private fun recognized(installed: List<String> = listOf("en-US"), supported: List<String> = listOf("de-DE"), then: (ShadowSpeechRecognizer) -> Unit): Result<String> {
        var result: Result<String>? = null
        val pcm = File.createTempFile("speech", ".pcm").apply { writeBytes(ByteArray(320)) }
        val scope = TestScope(UnconfinedTestDispatcher())
        val work = scope.async { runCatching { DeviceTranscriber(context).recognize(pcm, 16_000) } }
        ShadowLooper.idleMainLooper()
        val phone = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        phone.triggerSupportResult(RecognitionSupport.Builder().setInstalledOnDeviceLanguages(installed).setSupportedOnDeviceLanguages(supported).build())
        ShadowLooper.idleMainLooper()
        then(phone)
        ShadowLooper.idleMainLooper()
        assertTrue("finished", work.isCompleted)
        result = work.getCompleted()
        assertTrue("the recognizer is let go", phone.isDestroyed)
        return result
    }

    @Test
    fun theWholeClipIsTranscribedOnThePhone() {
        val text = recognized { phone ->
            val request = phone.lastRecognizerIntent
            assertEquals("en-US", request.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
            assertTrue(request.hasExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE))
            assertEquals(16_000, request.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 0))
            phone.triggerOnSegmentResults(words("See you at eight.", "See you at ate."))
            phone.triggerOnSegmentResults(words("Bring the tent."))
            phone.triggerOnEndOfSegmentedSession()
        }
        assertEquals("See you at eight. Bring the tent.", text.getOrThrow())
    }

    @Test
    fun aRecognizerWithoutSegmentsWorksToo() {
        assertEquals("Hello", recognized { it.triggerOnResults(words("Hello")) }.getOrThrow())
    }

    @Test
    fun silenceAndFailuresSayWhatHappened() {
        assertEquals("No words were recognized.", recognized { it.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH) }.exceptionOrNull()?.message)
        val half = recognized { it.triggerOnSegmentResults(words("Half of")); it.triggerOnError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED) }
        assertEquals("half a transcript isn't shown as all of it", "This voice message couldn't be transcribed.", half.exceptionOrNull()?.message)
        assertEquals("Before the pause", recognized { it.triggerOnSegmentResults(words("Before the pause")); it.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }.getOrThrow())
    }

    @Test
    fun aLanguageThePhoneLacksIsDownloadedFirst() {
        val result = recognized(installed = listOf("de-DE"), supported = listOf("en-GB")) { phone ->
            assertNull("nothing is listened to", phone.lastRecognizerIntent)
            assertEquals("en-GB", phone.latestModelDownloadIntent?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        }
        assertTrue(result.exceptionOrNull()?.message.orEmpty().startsWith("Your phone is downloading speech recognition for English."))
    }

    @Test
    fun theClosestLanguageIsUsed() {
        assertEquals(SpeechLanguage("en-GB", true), speechLanguage("en-GB", listOf("en-US", "en-GB"), emptyList()))
        assertEquals("one that is there beats a download", SpeechLanguage("en-US", true), speechLanguage("en-GB", listOf("en-US"), listOf("en-GB")))
        assertEquals(SpeechLanguage("en-GB", false), speechLanguage("en-GB", listOf("de-DE"), listOf("en-US", "en-GB")))
        assertNull(speechLanguage("nl-NL", listOf("de-DE"), listOf("en-GB")))
    }

    @Test
    fun phonesWithoutOnDeviceRecognitionDoNotOfferIt() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false)
        assertFalse(DeviceTranscriber(context).available)
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        assertTrue(DeviceTranscriber(context).available)
        assertFalse(DeviceTranscriber(context).permitted)
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        assertTrue(DeviceTranscriber(context).permitted)
    }

    @Test
    fun audioIsMixedDownForSpeechRecognition() {
        fun converted(rate: Int, channels: Int, vararg samples: Short): ShortArray {
            val out = ByteArrayOutputStream()
            val writer = SpeechWriter(rate, channels, out)
            // In pieces, as a decoder gives them.
            samples.toList().chunked(2 * channels).forEach { piece ->
                writer.write(ByteBuffer.allocate(piece.size * 2).order(ByteOrder.nativeOrder()).apply { piece.forEach(::putShort); flip() })
            }
            writer.finish()
            val bytes = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            return ShortArray(bytes.remaining()).also(bytes::get)
        }
        assertArrayEquals("three samples at 48 kHz are one at 16", shortArrayOf(200, -500), converted(48_000, 1, 100, 200, 300, -400, -500, -600))
        assertArrayEquals("both ears", shortArrayOf(200, 300), converted(16_000, 2, 100, 300, 200, 400))
        assertArrayEquals("never made up", shortArrayOf(1, 2, 3), converted(8_000, 1, 1, 2, 3))
        assertEquals(16_000, converted(44_100, 1, *ShortArray(44_100) { 7 }).size)
    }

    @Test
    fun aClipIsTranscribedOnceAndCanBeTriedAgain() = runTest(UnconfinedTestDispatcher()) {
        var asked = 0
        var answer = CompletableDeferred<String>()
        val transcripts = Transcripts(
            object : Transcriber {
                override val available = true
                override val permitted = true
                override suspend fun transcribe(clip: File): String { asked++; return answer.await() }
            },
            backgroundScope,
        )
        val clip: suspend () -> File = { File("clip.ogg") }
        transcripts.start("a", clip)
        transcripts.start("a", clip)
        assertEquals(1, asked)
        assertEquals(Transcript.Working, transcripts["a"])
        answer.completeExceptionally(IllegalStateException("Busy"))
        assertEquals(Transcript.Failed("Busy"), transcripts["a"])
        answer = CompletableDeferred("Hello")
        transcripts.start("a", clip)
        assertEquals(Transcript.Ready("Hello"), transcripts["a"])
        transcripts.start("a", clip)
        assertEquals(2, asked)
        transcripts.toggle("a")
        assertEquals(Transcript.Ready("Hello", shown = false), transcripts["a"])
        assertNull(transcripts["b"])
    }
}
