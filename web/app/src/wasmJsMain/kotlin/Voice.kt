@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.send.matrix

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.js.Promise
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** resources/voice.js, which start.js loads before this. */
@JsName("samtalVoice")
internal external object VoiceScript {
    fun possible(): Boolean
    fun record(): Promise<RunningRecording>
    fun play(data: JsAny, mime: String?, ended: () -> Unit): Promise<Playing>
}

internal external interface RunningRecording : JsAny {
    fun level(): Double
    fun millis(): Double
    fun stop(): Promise<VoiceClip>
    fun cancel()
}

internal external interface VoiceClip : JsAny {
    val name: String
    val mime: String
    val millis: Double
    val bytes: JsAny
}

internal external interface Playing : JsAny {
    fun millis(): Double
    fun pause()
    fun resume()
    fun stop()
}

private const val SHORTEST = 700
private const val KEPT_LEVELS = 40

/** The loudest of each stretch, as the phone sends them. */
internal fun fewer(levels: List<Float>, count: Int = KEPT_LEVELS): List<Float> =
    if (levels.size <= count) levels.toList() else List(count) { at -> levels.subList(at * levels.size / count, (at + 1) * levels.size / count).max() }

/** A voice message being recorded in the open conversation. */
internal class Recording {
    var running by mutableStateOf<RunningRecording?>(null)
        private set
    private var asking = false
    val levels = mutableStateListOf<Float>()
    var millis by mutableStateOf(0L)
        private set
    private var left = false

    suspend fun start(account: Account) {
        if (running != null || asking) return
        asking = true
        try {
            val started = VoiceScript.record().await<RunningRecording>()
            levels.clear()
            millis = 0
            if (left) started.cancel() else running = started
        } catch (failure: Throwable) {
            account.error = if ("NotAllowedError" in failure.toString() || "Permission" in failure.toString()) str(R.string.microphone_access_is_needed_to_record_voice) else str(R.string.the_microphone_could_not_be_started)
        } finally {
            asking = false
        }
    }

    suspend fun listen(recording: RunningRecording) {
        while (running === recording) {
            levels += recording.level().toFloat()
            millis = recording.millis().toLong()
            delay(50)
        }
    }

    /** The finished clip; null when it was too short to be one. */
    suspend fun finish(): VoiceClip? {
        val recording = running ?: return null
        running = null
        return recording.stop().await<VoiceClip>().takeIf { it.millis >= SHORTEST }
    }

    fun drop() {
        running?.cancel()
        running = null
    }

    /** The conversation is left: whatever the browser still asks comes too late. */
    fun leave() {
        left = true
        drop()
    }
}

private fun clock(millis: Long): String = (millis.coerceAtLeast(0) / 1000).let { "${it / 60}:${(it % 60).toString().padStart(2, '0')}" }

/** In the composer's place while recording: throw it away, how long and how loud it is, and send. */
@Composable
internal fun RecordingBar(recording: Recording, onSend: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val running = recording.running ?: return
    LaunchedEffect(running) { recording.listen(running) }
    OnBack { recording.drop() }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(Modifier.weight(1f).heightIn(min = 56.dp), shape = RoundedCornerShape(28.dp), color = colors.surfaceContainer) {
            Row(Modifier.padding(start = 4.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = recording::drop) { Icon(Icons.Outlined.Delete, contentDescription = str(R.string.delete_recording), tint = colors.onSurfaceVariant) }
                Box(Modifier.padding(start = 4.dp, end = 8.dp).size(8.dp).background(colors.error, CircleShape))
                Text(clock(recording.millis), style = MaterialTheme.typography.titleMedium, modifier = Modifier.widthIn(min = 44.dp))
                LevelDots(recording.levels.takeLast(LIVE_LEVELS), colors.onSurface, Modifier.weight(1f).padding(start = 12.dp).height(32.dp).semantics { contentDescription = str(R.string.audio_recording_waveform) })
            }
        }
        FilledIconButton(onClick = onSend, modifier = Modifier.padding(start = 8.dp).size(56.dp)) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = str(R.string.send_voice_message)) }
    }
}

/** The one voice message that plays. */
internal class VoicePlayer(private val account: Account) {
    var key by mutableStateOf<String?>(null)
        private set
    var millis by mutableStateOf(0L)
        private set
    var paused by mutableStateOf(false)
        private set
    private var playing: Playing? = null

    suspend fun toggle(room: String, message: CoreMessage) {
        val current = playing
        if (key == message.key) {
            if (current == null) return
            if (paused) current.resume() else current.pause()
            paused = !paused
            return
        }
        stop()
        key = message.key
        val bytes = account.recording(room, message)
        if (key != message.key) return
        try {
            val started = VoiceScript.play(bytes ?: return stop(), message.attachment?.mime) { if (key == message.key) stop() }.await<Playing>()
            if (key == message.key) playing = started else started.stop()
        } catch (failure: Throwable) {
            if (key == message.key) stop()
            account.error = str(R.string.this_audio_clip_could_not_be_played)
        }
    }

    suspend fun follow() {
        while (key != null) {
            playing?.let { millis = it.millis().toLong() }
            delay(50)
        }
    }

    val loading: Boolean get() = key != null && millis == 0L && !paused

    fun stop() {
        playing?.stop()
        playing = null
        key = null
        millis = 0
        paused = false
    }
}

@Composable
internal fun VoicePart(player: VoicePlayer, room: String, message: CoreMessage, attachment: CoreAttachment, shape: Shape, container: Color, content: Color, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val mine = player.key == message.key
    if (mine) LaunchedEffect(Unit) { player.follow() }
    val length = attachment.duration ?: 0.0
    Surface(modifier, shape = shape, color = container, contentColor = content) {
        Row(Modifier.widthIn(max = 280.dp).padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val on = mine && !player.paused
            FilledIconButton(onClick = { scope.launch { player.toggle(room, message) } }, modifier = Modifier.size(40.dp)) {
                if (mine && player.loading) CircularProgressIndicator(Modifier.size(20.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp)
                else Icon(if (on) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (on) str(R.string.pause_voice_message) else str(R.string.play_voice_message))
            }
            Waveform(
                attachment.levels.orEmpty(), progress = { if (mine && length > 0) (player.millis / length).toFloat() else 0f }, played = content, pending = content.copy(alpha = 0.4f),
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp).height(28.dp),
            )
            Text(clock(if (mine) player.millis else length.toLong() + 500), style = MaterialTheme.typography.labelLarge)
        }
    }
}
