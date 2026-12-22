package dev.send.matrix

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.text.BreakIterator
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

// ---- What is read ----------------------------------------------------------------------------------------------

/** A message as it is read out; [speaker] is named first where it isn't clear who writes. */
internal data class SpokenMessage(val id: String, val text: String, val speaker: String? = null)

/** What can be read of [messages], in order; in a group ([nameSpeakers]) each change of sender is announced. */
internal fun spokenMessages(messages: List<MatrixMessage>, nameSpeakers: Boolean): List<SpokenMessage> {
    var last: String? = null
    return messages.filter { !it.deleted && it.decryptionFailure == null && it.call == null }.map { message ->
        val speaker = senderLabel(message).takeIf { nameSpeakers && message.sender != last }
        last = message.sender
        SpokenMessage(message.id, messagePreviewText(message), speaker)
    }
}

/** [text] in pieces that a speech engine takes, one sentence each: reading goes on from the sentence it was paused in. */
internal fun spokenSentences(text: String, locale: Locale, limit: Int = 3_000): List<String> {
    // Nobody wants an address spelled out: its site is enough.
    var plain = text
    findLinks(text).asReversed().forEach { link ->
        val site = Uri.parse(link.url).host?.removePrefix("www.") ?: return@forEach
        plain = plain.replaceRange(link.start, link.end, site)
    }
    val breaks = BreakIterator.getSentenceInstance(locale).apply { setText(plain) }
    return buildList {
        var start = breaks.first()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            addAll(plain.substring(start, end).trim().chunked(limit).filter { it.isNotBlank() })
            start = end
            end = breaks.next()
        }
    }
}

// ---- The voice -------------------------------------------------------------------------------------------------

/** One of the voices of the phone's speech engine. */
internal data class SpeechVoice(val name: String, val language: String, val online: Boolean, val installed: Boolean = true, val quality: Int = 0)

/** The voice something is read with. Without a [name] the engine picks it, and whether it is online isn't known. */
internal data class VoiceChoice(val name: String?, val language: String, val online: Boolean)

/**
 * The voice for a text in [wanted]: one that works without a network before any other, then the one chosen in
 * Android's settings ([preferred]), then one from the same country, then the best sounding.
 */
internal fun readingVoice(wanted: String, voices: List<SpeechVoice>, preferred: String?): VoiceChoice? =
    voices.filter { it.installed && sameLanguage(it.language, wanted) }.minWithOrNull(
        compareBy<SpeechVoice> { it.online }
            .thenBy { it.name != preferred }
            .thenBy { !it.language.replace('_', '-').equals(wanted, ignoreCase = true) }
            .thenByDescending { it.quality }
            .thenBy { it.name },
    )?.let { VoiceChoice(it.name, it.language, it.online) }

/** Says things out loud; [DeviceVoice] does it with the phone's own text-to-speech. */
internal interface ReadingVoice {
    /** Whether the phone has a speech engine at all; Read aloud doesn't show when it hasn't. */
    val available: Boolean
    /** Gets the engine ready; throws with a message to show when it can't be used. */
    suspend fun connect()
    /** The name of the engine, once connected. */
    val engine: String
    /** The voice for a text in [language], or null when there is none. */
    fun choose(language: String): VoiceChoice?
    /** Returns when [text] has been said; falls silent when cancelled. */
    suspend fun say(text: String, voice: VoiceChoice)
    fun close()
}

/** Android's text-to-speech engine, whichever is chosen in the phone's settings. */
internal class DeviceVoice(private val context: Context) : ReadingVoice {
    private var speech: TextToSpeech? = null
    private var voices: List<SpeechVoice> = emptyList()

    override val available: Boolean get() = context.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0).isNotEmpty()

    override val engine: String get() = speech?.let { ready -> ready.engines.firstOrNull { it.name == ready.defaultEngine }?.label } ?: "the speech engine"

    override suspend fun connect() {
        if (speech != null) return
        val started = CompletableDeferred<Int>()
        val connecting = TextToSpeech(context) { started.complete(it) }
        var ready = false
        try {
            if (withTimeoutOrNull(10_000) { started.await() } != TextToSpeech.SUCCESS) error("This phone's text-to-speech isn't working.")
            connecting.setAudioAttributes(READING)
            // Engines without voices of their own answer null.
            voices = withContext(Dispatchers.IO) { connecting.voices }.orEmpty().map {
                SpeechVoice(it.name, it.locale.toLanguageTag(), it.isNetworkConnectionRequired, TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty(), it.quality)
            }
            speech = connecting
            ready = true
        } finally {
            if (!ready) connecting.shutdown()
        }
    }

    override fun choose(language: String): VoiceChoice? {
        val engine = speech ?: return null
        if (voices.isNotEmpty()) return readingVoice(language, voices, engine.voice?.name)
        return if (engine.isLanguageAvailable(Locale.forLanguageTag(language)) >= TextToSpeech.LANG_AVAILABLE) VoiceChoice(null, language, online = true) else null
    }

    override suspend fun say(text: String, voice: VoiceChoice) {
        val engine = checkNotNull(speech) { FAILED }
        val chosen = voice.name?.let { name -> engine.voices?.firstOrNull { it.name == name } }
        if (voice.name != null && (chosen == null || engine.setVoice(chosen) != TextToSpeech.SUCCESS)) error(FAILED)
        if (voice.name == null && engine.setLanguage(Locale.forLanguageTag(voice.language)) < TextToSpeech.LANG_AVAILABLE) error(FAILED)
        try {
            // An engine that was killed never answers: far longer than the slowest voice takes.
            withTimeout(30_000 + text.length * 400L) { engine.speakAll(text) }
        } catch (_: TimeoutCancellationException) {
            error(FAILED)
        }
    }

    private suspend fun TextToSpeech.speakAll(text: String) = suspendCancellableCoroutine { waiting ->
        val id = UUID.randomUUID().toString()
        fun failed() { if (waiting.isActive) waiting.resumeWithException(IllegalStateException(FAILED)) }
        setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { if (utteranceId == id && waiting.isActive) waiting.resume(Unit) }
            @Deprecated("Android still wants it")
            override fun onError(utteranceId: String?) { if (utteranceId == id) failed() }
            override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == id) failed() }
            // Another app may not stop it, only the engine itself.
            override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == id) failed() }
        })
        waiting.invokeOnCancellation { stop() }
        if (speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id) != TextToSpeech.SUCCESS) failed()
    }

    override fun close() {
        speech?.shutdown()
        speech = null
        voices = emptyList()
    }

    private companion object {
        const val FAILED = "This message couldn't be read aloud."
    }
}

private val READING: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

// ---- The phone's sound -----------------------------------------------------------------------------------------

/** What the rest of the phone wants of the reading. */
internal enum class SoundChange {
    /** Something else speaks for a moment, such as directions. */
    Wait,
    /** It has finished. */
    GoOn,
    /** Another app plays, a call comes in or the headphones are gone. */
    Stop,
}

internal interface ReadingSound {
    /** Claims the phone's sound; false when a call or something else has it. [changed] hears what happens until [release]. */
    fun take(changed: (SoundChange) -> Unit): Boolean
    fun release()
}

/** Audio focus, calls and headphones. */
internal class DeviceSound(private val context: Context) : ReadingSound {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var letGo: (() -> Unit)? = null

    override fun take(changed: (SoundChange) -> Unit): Boolean {
        release()
        // Anything but normal is a phone or video call, also one that rings.
        if (audio.mode != AudioManager.MODE_NORMAL) return false
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(READING)
            // Two voices at once can't be understood, however quiet one of them is.
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_GAIN -> changed(SoundChange.GoOn)
                    AudioManager.AUDIOFOCUS_LOSS -> changed(SoundChange.Stop)
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> changed(SoundChange.Wait)
                }
            }
            .build()
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        val calls = AudioManager.OnModeChangedListener { mode -> if (mode != AudioManager.MODE_NORMAL) changed(SoundChange.Stop) }
        audio.addOnModeChangedListener(ContextCompat.getMainExecutor(context), calls)
        val unplugged = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = changed(SoundChange.Stop)
        }
        ContextCompat.registerReceiver(context, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        letGo = {
            context.unregisterReceiver(unplugged)
            audio.removeOnModeChangedListener(calls)
            audio.abandonAudioFocusRequest(request)
        }
        return true
    }

    override fun release() {
        letGo?.invoke()
        letGo = null
    }
}

// ---- Reading ---------------------------------------------------------------------------------------------------

/** What is being read right now. */
internal data class Reading(val messageId: String, val playing: Boolean)

/** Asks before anything is read with a voice that needs the network. */
internal data class OnlineVoiceQuestion(val engine: String, val messages: List<SpokenMessage>)

/** Reads messages of the open conversation, sentence by sentence. Everything happens on the main thread. */
internal class ReadAloud(
    private val voice: ReadingVoice,
    private val sound: ReadingSound,
    private val language: MessageLanguage,
    private val scope: CoroutineScope,
) {
    private class Passage(val messageId: String, val text: String, val voice: VoiceChoice)

    var reading by mutableStateOf<Reading?>(null)
        private set
    /** Why nothing, or not everything, was read. */
    var problem by mutableStateOf("")
        private set
    var question by mutableStateOf<OnlineVoiceQuestion?>(null)
        private set

    private var job: Job? = null
    private var passages: List<Passage> = emptyList()
    private var position = 0
    private var onlineAllowed = false
    /** Paused by the phone rather than by hand: goes on by itself. */
    private var waiting = false
    /** The languages that were left out for want of a voice. */
    private var missing: Set<String> = emptySet()

    fun start(messages: List<SpokenMessage>) {
        stop()
        val first = messages.firstOrNull() ?: return
        reading = Reading(first.id, playing = true)
        job = scope.launch {
            try {
                voice.connect()
                prepare(messages)
                when {
                    passages.isEmpty() -> fail(noVoice().ifEmpty { "There is nothing to read here." })
                    !onlineAllowed && passages.any { it.voice.online } -> {
                        stop()
                        question = OnlineVoiceQuestion(voice.engine, messages)
                    }
                    else -> read()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                fail(failure.message ?: "This message couldn't be read aloud.")
            }
        }
    }

    private suspend fun prepare(messages: List<SpokenMessage>) {
        val phone = Locale.getDefault().toLanguageTag()
        val left = LinkedHashSet<String>()
        passages = messages.flatMap { message ->
            // The phone's own language keeps its country, which a guess doesn't know.
            val spoken = language.of(message.text)?.takeUnless { sameLanguage(it, phone) } ?: phone
            val chosen = voice.choose(spoken)
            if (chosen == null) {
                left += languageName(spoken)
                emptyList()
            } else (listOfNotNull(message.speaker) + spokenSentences(message.text, Locale.forLanguageTag(spoken))).map { Passage(message.id, it, chosen) }
        }
        missing = left
    }

    private fun noVoice(): String =
        if (missing.isEmpty()) "" else "This phone has no voice for ${missing.joinToString(" or ")}. Android's text-to-speech settings can add one."

    private suspend fun read() {
        if (!sound.take(::soundChanged)) return fail("Something else is using the phone's sound. Try again after it.")
        while (position < passages.size) {
            val passage = passages[position]
            reading = Reading(passage.messageId, playing = true)
            voice.say(passage.text, passage.voice)
            position++
        }
        val left = noVoice()
        stop()
        problem = left
    }

    private fun soundChanged(change: SoundChange) {
        when (change) {
            SoundChange.Stop -> stop()
            SoundChange.Wait -> if (reading?.playing == true) {
                hush()
                waiting = true
            }
            SoundChange.GoOn -> if (waiting) resume()
        }
    }

    /** Silence, with the place kept. */
    private fun hush() {
        job?.cancel()
        reading = reading?.copy(playing = false)
    }

    fun pause() {
        if (reading == null) return
        // Nothing has been said yet: there is no place to keep.
        if (passages.isEmpty()) return stop()
        hush()
        waiting = false
        sound.release()
    }

    fun resume() {
        val paused = reading ?: return
        if (paused.playing) return
        waiting = false
        problem = ""
        reading = paused.copy(playing = true)
        job = scope.launch {
            try {
                read()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                fail(failure.message ?: "This message couldn't be read aloud.")
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        sound.release()
        reading = null
        passages = emptyList()
        position = 0
        waiting = false
        problem = ""
        question = null
    }

    private fun fail(reason: String) {
        stop()
        problem = reason
    }

    /** The answer to [question]; a yes holds until the conversation closes. */
    fun answer(allow: Boolean) {
        val asked = question ?: return
        question = null
        if (!allow) return
        onlineAllowed = true
        start(asked.messages)
    }

    fun close() {
        stop()
        voice.close()
    }
}

/**
 * Null where messages can't be read aloud: without a speech engine, and while TalkBack is on, which reads the
 * messages itself and would be talked over.
 */
@Composable
internal fun rememberReadAloud(voice: ReadingVoice?, language: MessageLanguage): ReadAloud? {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val readAloud = remember(voice, language) {
        val used = voice ?: DeviceVoice(context)
        if (used.available) ReadAloud(used, DeviceSound(context), language, scope) else null
    } ?: return null
    val owner = LocalLifecycleOwner.current
    DisposableEffect(readAloud, owner) {
        // In another app Android may freeze Send in the middle of a word. With the screen off it doesn't.
        val left = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && context.getSystemService(PowerManager::class.java).isInteractive) readAloud.pause()
        }
        owner.lifecycle.addObserver(left)
        onDispose {
            owner.lifecycle.removeObserver(left)
            readAloud.close()
        }
    }
    val talkBack = rememberTalkBackOn()
    LaunchedEffect(talkBack) { if (talkBack) readAloud.stop() }
    return readAloud.takeUnless { talkBack }
}

@Composable
private fun rememberTalkBackOn(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager.addTouchExplorationStateChangeListener(listener)
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

/** Over the messages while they are read: pause, stop, and a tap to see the one being read. */
@Composable
internal fun ReadAloudBar(readAloud: ReadAloud?, modifier: Modifier = Modifier, onOpen: (messageId: String) -> Unit) {
    val reading = readAloud?.reading
    // What it showed last, for its way out.
    val last = remember { arrayOfNulls<Reading>(1) }
    if (reading != null) last[0] = reading
    val colors = MaterialTheme.colorScheme
    AnimatedVisibility(
        visible = reading != null,
        modifier = modifier,
        enter = fadeIn(SendMotion.effectsDefault()) + expandVertically(SendMotion.spatialDefault(), expandFrom = Alignment.Top),
        exit = fadeOut(SendMotion.effectsFast()) + shrinkVertically(SendMotion.snappy(), shrinkTowards = Alignment.Top),
    ) {
        val shown = last[0] ?: return@AnimatedVisibility
        Surface(
            onClick = { onOpen(shown.messageId) },
            shape = RoundedCornerShape(28.dp),
            color = colors.secondaryContainer,
            contentColor = colors.onSecondaryContainer,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(Modifier.heightIn(min = 56.dp).padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Outlined.VolumeUp, contentDescription = null, modifier = Modifier.size(20.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(if (shown.playing) "Reading aloud" else "Reading paused", style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { if (shown.playing) readAloud?.pause() else readAloud?.resume() }) {
                    Icon(if (shown.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (shown.playing) "Pause reading" else "Go on reading")
                }
                IconButton(onClick = { readAloud?.stop() }) { Icon(Icons.Filled.Stop, contentDescription = "Stop reading") }
            }
        }
    }
}

/** Before an online voice gets to see decrypted text. */
@Composable
internal fun OnlineVoiceDialog(engine: String, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text("Read with an online voice?") },
        text = {
            Text(
                "There is no voice on this phone for this language that is sure to work offline. $engine may send the text of these messages to its servers, " +
                    "outside their encryption.\n\nYou can download a voice in Android's text-to-speech settings instead.",
            )
        },
        confirmButton = { TextButton(onClick = { onAnswer(true) }) { Text("Read aloud") } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text("Cancel") } },
    )
}
