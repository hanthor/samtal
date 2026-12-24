package dev.send.matrix

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Turns a voice message into text; [DeviceTranscriber] does it with the phone's own speech recognition. */
internal interface Transcriber {
    /** Whether this phone can do it at all; nothing about transcripts shows when it can't. */
    val available: Boolean
    /** Android wants the microphone permission for any speech recognition, also of a file. */
    val permitted: Boolean
    /** The words in [clip]; throws with a message to show when there is no transcript. */
    suspend fun transcribe(clip: File): String
}

/** Where the transcript of one voice message is. */
internal sealed interface Transcript {
    data object Working : Transcript
    data class Ready(val text: String, val shown: Boolean = true) : Transcript
    data class Failed(val reason: String) : Transcript
}

/** The transcripts of the open conversation. They are kept in memory only and go when it closes. */
internal class Transcripts(private val transcriber: Transcriber, private val scope: CoroutineScope) {
    private val byMessage = mutableStateMapOf<String, Transcript>()
    val available: Boolean = transcriber.available
    val permitted: Boolean get() = transcriber.permitted

    operator fun get(messageId: String): Transcript? = byMessage[messageId]

    fun start(messageId: String, clip: suspend () -> File) {
        if (byMessage[messageId].let { it is Transcript.Working || it is Transcript.Ready }) return
        byMessage[messageId] = Transcript.Working
        scope.launch {
            byMessage[messageId] = try {
                Transcript.Ready(transcriber.transcribe(clip()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Transcript.Failed(failure.message ?: str(R.string.this_voice_message_couldnt_be_transcribed))
            }
        }
    }

    fun toggle(messageId: String) {
        (byMessage[messageId] as? Transcript.Ready)?.let { byMessage[messageId] = it.copy(shown = !it.shown) }
    }

    fun refused(messageId: String) {
        byMessage[messageId] = Transcript.Failed(str(R.string.android_needs_the_microphone_permission_for_this))
    }
}

/** Null when this phone can't transcribe on its own. */
@Composable
internal fun rememberTranscripts(transcriber: Transcriber?): Transcripts? {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    return remember(transcriber) { Transcripts(transcriber ?: DeviceTranscriber(context), scope).takeIf { it.available } }
}

/** Which language to listen for, and whether the phone has to download it first. */
internal data class SpeechLanguage(val tag: String, val installed: Boolean)

/** The best match for [wanted] (a language tag such as "en-GB"): installed before downloadable, same country before any. */
internal fun speechLanguage(wanted: String, installed: List<String>, supported: List<String>): SpeechLanguage? {
    fun language(tag: String) = Locale.forLanguageTag(tag.replace('_', '-')).language
    fun match(tags: List<String>) = tags.firstOrNull { it.replace('_', '-').equals(wanted, ignoreCase = true) } ?: tags.firstOrNull { language(it) == language(wanted) }
    return match(installed)?.let { SpeechLanguage(it, true) } ?: match(supported)?.let { SpeechLanguage(it, false) }
}

/**
 * Android's on-device speech recognition. [SpeechRecognizer.createOnDeviceSpeechRecognizer] never sends the audio
 * anywhere, unlike the phone's default recognizer, so there is deliberately no falling back to that one.
 */
internal class DeviceTranscriber(private val context: Context) : Transcriber {
    /** The phone's recognizer does one thing at a time. */
    private val turn = Mutex()

    override val available: Boolean get() = SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    override val permitted: Boolean get() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override suspend fun transcribe(clip: File): String = turn.withLock {
        val audio = File(context.cacheDir.resolve("transcripts").apply { mkdirs() }, "${UUID.randomUUID()}.pcm")
        try {
            val rate = withContext(Dispatchers.IO) { decodeSpeech(clip, audio) }
            val seconds = audio.length() / 2 / rate
            withContext(Dispatchers.Main) {
                try {
                    // Phones are faster than the clip; twice its length is one that stopped answering.
                    withTimeout(30_000 + seconds * 2_000) { recognize(audio, rate) }
                } catch (_: TimeoutCancellationException) {
                    error(str(R.string.transcribing_took_too_long_try_again))
                }
            }
        } finally {
            audio.delete()
        }
    }

    internal suspend fun recognize(audio: File, rate: Int): String {
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        try {
            val wanted = Locale.getDefault().toLanguageTag()
            val support = withTimeoutOrNull(5_000) { recognizer.support(request(wanted)) }
            // A recognizer that doesn't say what it supports is simply asked for the phone's language.
            val language = if (support == null) SpeechLanguage(wanted, true) else {
                speechLanguage(wanted, support.installedOnDeviceLanguages, support.supportedOnDeviceLanguages + support.pendingOnDeviceLanguages)
                    ?: error(str(R.string.this_phone_cant_transcribe, Locale.getDefault().displayLanguage))
            }
            if (!language.installed) {
                recognizer.triggerModelDownload(request(language.tag))
                error(str(R.string.your_phone_is_downloading_speech_recognition_for, Locale.forLanguageTag(language.tag).displayLanguage))
            }
            return ParcelFileDescriptor.open(audio, ParcelFileDescriptor.MODE_READ_ONLY).use { source ->
                recognizer.listen(
                    request(language.tag)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, rate)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        // To the end of the clip, not to the first pause.
                        .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE),
                )
            }
        } finally {
            recognizer.destroy()
        }
    }

    private fun request(language: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        .putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)

    private suspend fun SpeechRecognizer.support(request: Intent): RecognitionSupport? = suspendCancellableCoroutine { waiting ->
        checkRecognitionSupport(request, ContextCompat.getMainExecutor(context), object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) { if (waiting.isActive) waiting.resume(support) }
            override fun onError(error: Int) { if (waiting.isActive) waiting.resume(null) }
        })
    }

    private suspend fun SpeechRecognizer.listen(request: Intent): String = suspendCancellableCoroutine { waiting ->
        val heard = mutableListOf<String>()
        fun add(results: Bundle?) {
            results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let(heard::add)
        }
        fun finish() {
            if (!waiting.isActive) return
            if (heard.isEmpty()) waiting.resumeWithException(IllegalStateException(NO_WORDS)) else waiting.resume(heard.joinToString(" "))
        }
        setRecognitionListener(object : RecognitionListener {
            override fun onSegmentResults(segmentResults: Bundle) = add(segmentResults)
            override fun onEndOfSegmentedSession() = finish()
            // From recognizers that don't do segments.
            override fun onResults(results: Bundle?) { add(results); finish() }
            override fun onError(error: Int) {
                // Silence after the last words is no reason to lose them; anything else would leave half a transcript.
                val silence = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (silence) finish() else if (waiting.isActive) waiting.resumeWithException(IllegalStateException(speechError(error)))
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        startListening(request)
    }

    private fun speechError(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> str(R.string.android_needs_the_microphone_permission_for_this)
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> str(R.string.this_phone_cant_transcribe_yet, Locale.getDefault().displayLanguage)
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> str(R.string.speech_recognition_is_busy_try_again_in)
        else -> str(R.string.this_voice_message_couldnt_be_transcribed)
    }

    private companion object {
        val NO_WORDS: String get() = str(R.string.no_words_were_recognized)
    }
}

/** Speech recognizers expect 16 kHz. */
private const val SPEECH_RATE = 16_000

/** Decodes [clip] into [output] as one channel of 16-bit samples, at most [SPEECH_RATE]; returns the rate. */
internal suspend fun decodeSpeech(clip: File, output: File): Int = withContext(Dispatchers.IO) {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(clip.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
            ?: error(str(R.string.there_is_no_sound_in_this_voice))
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val decoder = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME))).also { codec = it }
        decoder.configure(format, null, null, 0)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        var fed = false
        var speech: SpeechWriter? = null
        output.outputStream().buffered().use { out ->
            while (true) {
                ensureActive()
                if (!fed) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val size = extractor.readSampleData(checkNotNull(decoder.getInputBuffer(index)), 0)
                        fed = size < 0
                        decoder.queueInputBuffer(index, 0, size.coerceAtLeast(0), extractor.sampleTime.coerceAtLeast(0), if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!fed) extractor.advance()
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 10_000)
                if (index < 0) continue
                if (info.size > 0) {
                    val decoded = decoder.getOutputFormat(index)
                    val writer = speech ?: SpeechWriter(decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE), decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT), out).also { speech = it }
                    val samples = checkNotNull(decoder.getOutputBuffer(index))
                    samples.position(info.offset).limit(info.offset + info.size)
                    writer.write(samples)
                }
                decoder.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            speech?.finish()
        }
        speech?.rate ?: error(str(R.string.there_is_no_sound_in_this_voice))
    } finally {
        codec?.release()
        extractor.release()
    }
}

/** Mixes 16-bit samples down to one channel and at most [SPEECH_RATE], each new sample the average of those it replaces. */
internal class SpeechWriter(private val sourceRate: Int, private val channels: Int, private val out: OutputStream) {
    val rate = minOf(sourceRate, SPEECH_RATE)
    private var frame = 0L
    private var sum = 0L
    private var count = 0

    fun write(samples: ByteBuffer) {
        val shorts = samples.order(ByteOrder.nativeOrder()).asShortBuffer()
        while (shorts.remaining() >= channels) {
            var mixed = 0
            repeat(channels) { mixed += shorts.get() }
            sum += mixed / channels
            count++
            // The next frame belongs to another new sample: this one is complete.
            if ((frame + 1) * rate / sourceRate != frame * rate / sourceRate) finish()
            frame++
        }
    }

    fun finish() {
        if (count == 0) return
        val sample = (sum / count).toInt()
        out.write(sample and 0xFF)
        out.write(sample shr 8 and 0xFF)
        sum = 0
        count = 0
    }
}
