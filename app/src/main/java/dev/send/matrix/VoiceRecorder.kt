package dev.send.matrix

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.Executors

/** What the composer needs from a voice recorder; [VoiceRecorder] records from the microphone. */
internal interface VoiceCapture {
    /** Time since [start], not counting pauses, 0 when not recording. */
    val elapsedMillis: Long
    /**
     * Starts recording; false when it can't (no RECORD_AUDIO). The microphone is readied off the
     * caller's thread, so this returns at once and the timer and waveform can start immediately;
     * a microphone that then fails is reported through [setOnFailure] instead of thrown.
     */
    fun start(): Boolean
    /** Records and returns the peak level since the previous call (0..1). */
    fun sampleAmplitude(): Float
    /** Stops and returns the clip, or null when it was too short to be useful. */
    fun stop(): VoiceRecording?
    /** Stops and discards the recording. */
    fun cancel()
    /** Whether the running recording is paused. */
    val paused: Boolean get() = false
    /** Pauses the running recording; what was recorded so far is kept. */
    fun pause() {}
    /** Carries on recording after [pause], into the same clip. */
    fun resume() {}
    /** Told, with a message to show, when the microphone can't be started after all. */
    fun setOnFailure(handler: (String) -> Unit) {}
    /** Whether the running recording has background noise taken out; null where the phone can't. */
    val noiseCancellation: Boolean? get() = null
    fun setNoiseCancellation(on: Boolean) {}
}

/**
 * The two clocks a recording keeps: how long the person has been recording (from the press, so the
 * timer moves at once, pauses not counted) and how much audio the clip holds (from the microphone
 * actually starting, pauses not counted). [now] is elapsed-realtime milliseconds.
 */
internal class VoiceClock {
    private var requestedAt: Long? = null
    private var segmentAt: Long? = null
    private var started = false
    private var recorded = 0L
    private var pausedAt: Long? = null
    private var pausedTotal = 0L

    fun begin(now: Long) {
        reset()
        requestedAt = now
    }

    fun started(now: Long) {
        started = true
        if (pausedAt == null) segmentAt = now
    }

    fun pause(now: Long) {
        if (requestedAt == null || pausedAt != null) return
        pausedAt = now
        segmentAt?.let { recorded += now - it }
        segmentAt = null
    }

    fun resume(now: Long) {
        val since = pausedAt ?: return
        pausedTotal += now - since
        pausedAt = null
        if (started) segmentAt = now
    }

    val paused: Boolean get() = pausedAt != null

    fun elapsed(now: Long): Long {
        val from = requestedAt ?: return 0L
        return now - from - pausedTotal - (pausedAt?.let { now - it } ?: 0L)
    }

    fun recordedMillis(now: Long): Long = recorded + (segmentAt?.let { now - it } ?: 0L)

    fun reset() {
        requestedAt = null
        segmentAt = null
        started = false
        recorded = 0L
        pausedAt = null
        pausedTotal = 0L
    }
}

/**
 * Hold-to-record voice clips: Ogg/Opus via [MediaRecorder] into the cache, with a coarse amplitude
 * waveform sampled by the caller through [sampleAmplitude]. Readying the microphone ([MediaRecorder.prepare]
 * above all) can take long enough to stall the press animation and the first timer ticks, so it
 * happens on a background thread; stopping or cancelling while it is still readying discards the
 * take when it lands.
 */
internal class VoiceRecorder(private val context: Context) : VoiceCapture {
    private val lock = Any()
    private var recorder: MediaRecorder? = null
    private var output: File? = null
    private var preparing = false
    private var generation = 0
    private val clock = VoiceClock()
    private val amplitudes = ArrayList<Float>()
    private var noiseSuppressor: NoiseSuppressor? = null
    private var onFailure: ((String) -> Unit)? = null

    override val noiseCancellation: Boolean? get() = synchronized(lock) { noiseSuppressor?.enabled }
    override val paused: Boolean get() = synchronized(lock) { clock.paused }

    override fun setNoiseCancellation(on: Boolean) {
        synchronized(lock) { noiseSuppressor?.enabled = on }
    }

    override fun setOnFailure(handler: (String) -> Unit) {
        synchronized(lock) { onFailure = handler }
    }

    /** Android's own noise suppression, on again for each recording as in Messages, on the recording's audio session; without it recording goes on as it is. */
    private fun suppressNoiseOf(recording: MediaRecorder): NoiseSuppressor? = try {
        val session = recording.activeRecordingConfiguration?.clientAudioSessionId
        if (session == null || !NoiseSuppressor.isAvailable()) null
        else NoiseSuppressor.create(session)?.also { it.enabled = true }
    } catch (failure: RuntimeException) {
        Log.w("Send", "Noise can't be suppressed", failure)
        null
    }

    private fun releaseNoiseSuppressor() {
        noiseSuppressor?.release()
        noiseSuppressor = null
    }

    val isRecording: Boolean get() = synchronized(lock) { recorder != null || preparing }

    override val elapsedMillis: Long get() = synchronized(lock) { clock.elapsed(SystemClock.elapsedRealtime()) }

    /** Starts recording; returns false when RECORD_AUDIO has not been granted. */
    override fun start(): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        cancel()
        val mine = synchronized(lock) {
            preparing = true
            amplitudes.clear()
            clock.begin(SystemClock.elapsedRealtime())
            ++generation
        }
        readying.execute { ready(mine) }
        return true
    }

    /** Readies and starts the microphone for take [mine], unless it was already stopped or discarded. */
    private fun ready(mine: Int) {
        val file = File(context.cacheDir.resolve("voice").apply { mkdirs() }, "voice-${System.currentTimeMillis()}.ogg")
        val mediaRecorder = MediaRecorder(context)
        try {
            mediaRecorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            mediaRecorder.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            mediaRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            mediaRecorder.setAudioChannels(1)
            mediaRecorder.setAudioSamplingRate(48_000)
            mediaRecorder.setAudioEncodingBitRate(32_000)
            mediaRecorder.setOutputFile(file)
            mediaRecorder.prepare()
            mediaRecorder.start()
        } catch (failure: Exception) {
            mediaRecorder.release()
            file.delete()
            val handler = synchronized(lock) {
                if (mine != generation) null else {
                    preparing = false
                    clock.reset()
                    onFailure
                }
            }
            handler?.invoke(str(R.string.the_microphone_could_not_be_started))
            return
        }
        val suppressor = suppressNoiseOf(mediaRecorder)
        synchronized(lock) {
            if (mine != generation) {
                // Stopped or discarded while readying: this take is nobody's.
                suppressor?.release()
                runCatching { mediaRecorder.stop() }
                mediaRecorder.release()
                file.delete()
                return
            }
            recorder = mediaRecorder
            output = file
            noiseSuppressor = suppressor
            preparing = false
            clock.started(SystemClock.elapsedRealtime())
            if (clock.paused) runCatching { mediaRecorder.pause() }
        }
    }

    override fun pause() {
        synchronized(lock) {
            if (recorder == null && !preparing) return
            clock.pause(SystemClock.elapsedRealtime())
            recorder?.let { runCatching { it.pause() } }
        }
    }

    override fun resume() {
        synchronized(lock) {
            if (!clock.paused) return
            clock.resume(SystemClock.elapsedRealtime())
            recorder?.let { runCatching { it.resume() } }
        }
    }

    /** Records the peak amplitude since the previous call (0..1). */
    override fun sampleAmplitude(): Float = synchronized(lock) {
        val running = recorder
        if (running == null || clock.paused) return@synchronized 0f
        val level = (running.maxAmplitude / 32_767f).coerceIn(0f, 1f)
        amplitudes.add(level)
        level
    }

    /** Stops and returns the clip, or null when it was too short to be useful. */
    override fun stop(): VoiceRecording? = synchronized(lock) {
        if (preparing) {
            // Released before the microphone was even ready: nothing was captured.
            generation++
            preparing = false
            clock.reset()
            return@synchronized null
        }
        val mediaRecorder = recorder ?: return@synchronized null
        val file = output
        val duration = clock.recordedMillis(SystemClock.elapsedRealtime())
        recorder = null
        releaseNoiseSuppressor()
        output = null
        clock.reset()
        val stopped = try {
            mediaRecorder.stop()
            true
        } catch (_: RuntimeException) {
            // MediaRecorder throws when no audio frames were captured yet.
            false
        } finally {
            mediaRecorder.release()
        }
        if (file == null) return@synchronized null
        if (!stopped || duration < MIN_DURATION_MILLIS || file.length() == 0L) {
            file.delete()
            return@synchronized null
        }
        VoiceRecording(file, duration, downsample(amplitudes, WAVEFORM_SAMPLES))
    }

    override fun cancel() {
        synchronized(lock) {
            generation++
            preparing = false
            val mediaRecorder = recorder
            recorder = null
            releaseNoiseSuppressor()
            clock.reset()
            if (mediaRecorder != null) {
                try {
                    mediaRecorder.stop()
                } catch (_: RuntimeException) {
                } finally {
                    mediaRecorder.release()
                }
            }
            output?.delete()
            output = null
        }
    }

    companion object {
        const val MIN_DURATION_MILLIS = 700L
        private const val WAVEFORM_SAMPLES = 40

        /** One thread readies every microphone, so two takes never ready at once. */
        private val readying = Executors.newSingleThreadExecutor { task ->
            Thread(task, "voice-readying").apply { isDaemon = true }
        }

        /** Buckets the polled peaks into [count] samples, keeping each bucket's maximum. */
        fun downsample(values: List<Float>, count: Int): List<Float> {
            if (values.isEmpty()) return emptyList()
            if (values.size <= count) return values.toList()
            return List(count) { bucket ->
                val from = bucket * values.size / count
                val to = ((bucket + 1) * values.size / count).coerceAtLeast(from + 1)
                values.subList(from, to).max()
            }
        }
    }
}
