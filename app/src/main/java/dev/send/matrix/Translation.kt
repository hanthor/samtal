package dev.send.matrix

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.icu.util.ULocale
import android.os.CancellationSignal
import android.util.Log
import android.view.translation.TranslationCapability
import android.view.translation.TranslationContext
import android.view.translation.TranslationManager
import android.view.translation.TranslationRequest
import android.view.translation.TranslationRequestValue
import android.view.translation.TranslationResponse
import android.view.translation.TranslationResponseValue
import android.view.translation.TranslationSpec
import android.view.translation.Translator
import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Whether a conversation offers to translate, kept with its [ChatSettings]. */
enum class TranslateOffer(@StringRes private val labelRes: Int, @StringRes private val summaryRes: Int, internal val key: String?) {
    OnRequest(R.string.when_i_ask, R.string.touch_and_hold_a_message, null),
    Always(R.string.always_offer, R.string.under_every_message_in_another_language, "always"),
    Never(R.string.never, R.string.not_in_this_conversation, "never"),
    ;
    val label: String get() = str(labelRes)
    internal val summary: String get() = str(summaryRes)

    internal companion object {
        fun of(key: String?): TranslateOffer = entries.firstOrNull { it.key != null && it.key == key } ?: OnRequest
    }
}

/** A language the phone can translate from, and whether what it needs for that is there. */
internal data class SourceLanguage(val tag: String, val state: ModelState)

internal enum class ModelState { OnPhone, Downloading, NotDownloaded }

/** Translates into the phone's language; [DeviceTranslator] does it with Android's on-device translation. */
internal interface MessageTranslator {
    /** What this phone can translate from; empty when it can't translate by itself, and then nothing is offered. */
    suspend fun sources(): List<SourceLanguage>
    /** [text] in the phone's language; throws with a message to show when that fails. */
    suspend fun translate(text: String, from: String): String
    /** Where Android downloads languages, if the phone has such a page. */
    fun settings(): PendingIntent?
}

/** Where the translation of one message is. */
internal sealed interface Translation {
    data object Working : Translation
    data class Ready(val text: String, val from: String, val shown: Boolean = true) : Translation
    /** [download]: the language has to be downloaded in Android's settings first. */
    data class Failed(val reason: String, val download: Boolean = false) : Translation
}

/** The translations of the open conversation. They are kept in memory only and go when it closes. */
internal class Translations(private val translator: MessageTranslator, private val language: MessageLanguage, private val scope: CoroutineScope) {
    private var sources by mutableStateOf<List<SourceLanguage>>(emptyList())
    private val languages = mutableStateMapOf<String, String>()
    private val looked = HashSet<String>()
    private val byText = mutableStateMapOf<String, Translation>()
    val available: Boolean get() = sources.isNotEmpty()

    /** An edited message is another text to translate. */
    private fun key(message: MatrixMessage) = "${message.id}\n${message.text}"

    operator fun get(message: MatrixMessage): Translation? = byText[key(message)]

    /** What to show in place of the message's own text, if anything. */
    fun shown(message: MatrixMessage): String? = (this[message] as? Translation.Ready)?.takeIf { it.shown }?.text

    suspend fun load() {
        // Android not answering once is no reason to take the translations away again.
        sources = translator.sources().ifEmpty { sources }
    }

    /** Finds out which language [message] is in, once. */
    suspend fun look(message: MatrixMessage) {
        if (!available || message.own || message.location != null || !actionsFor(message).copy) return
        val key = key(message)
        if (key in looked) return
        val found = language.of(message.text)
        looked += key
        if (found != null) languages[key] = found
    }

    /** The language [message] can be translated from; null for the phone's own, an unknown one or one the phone can't do. */
    fun from(message: MatrixMessage): String? {
        val found = languages[key(message)] ?: return null
        return found.takeIf { !sameLanguage(it, Locale.getDefault().toLanguageTag()) && source(it) != null }
    }

    /** The model for a language; the exact tag matters for the two ways of writing Chinese. */
    private fun source(tag: String): SourceLanguage? {
        val matching = sources.filter { sameLanguage(it.tag, tag) }
        return matching.firstOrNull { it.tag.equals(tag, ignoreCase = true) } ?: matching.minByOrNull { it.state }
    }

    fun translate(message: MatrixMessage) {
        val from = from(message) ?: return
        val key = key(message)
        when (val now = byText[key]) {
            is Translation.Working -> return
            is Translation.Ready -> {
                byText[key] = now.copy(shown = true)
                return
            }
            else -> Unit
        }
        byText[key] = Translation.Working
        scope.launch {
            byText[key] = try {
                // The language may have been downloaded, or removed, since the conversation opened.
                load()
                val source = source(from)
                val name = languageName(from)
                when (source?.state) {
                    ModelState.OnPhone -> Translation.Ready(translator.translate(message.text, source.tag), from)
                    ModelState.Downloading -> Translation.Failed(str(R.string.your_phone_is_still_downloading_try_again, name))
                    ModelState.NotDownloaded -> Translation.Failed(str(R.string.isnt_on_this_phone_yet_download_it, name), download = true)
                    null -> Translation.Failed(str(R.string.this_phone_cant_translate, name))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Translation.Failed(failure.message ?: FAILED)
            }
        }
    }

    /** Between the translation and the original. */
    fun toggle(message: MatrixMessage) {
        val key = key(message)
        (byText[key] as? Translation.Ready)?.let { byText[key] = it.copy(shown = !it.shown) }
    }

    fun settings(): PendingIntent? = translator.settings()
}

private val FAILED: String get() = str(R.string.this_message_couldnt_be_translated)

/** Null when the phone can't translate by itself, and until it has said that it can. */
@Composable
internal fun rememberTranslations(translator: MessageTranslator?, language: MessageLanguage): Translations? {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val translations = remember(translator, language) { Translations(translator ?: DeviceTranslator(context), language, scope) }
    LaunchedEffect(translations) { translations.load() }
    return translations.takeIf { it.available }
}

/**
 * Android's on-device translation. [TranslationManager] has no online counterpart that Send could use, and there is
 * deliberately no other way: the text of an encrypted message stays on the phone.
 */
internal class DeviceTranslator(private val context: Context) : MessageTranslator {
    private val manager: TranslationManager? get() = context.getSystemService(TranslationManager::class.java)

    override suspend fun sources(): List<SourceLanguage> = withContext(Dispatchers.IO) {
        try {
            sourceLanguages(manager?.getOnDeviceTranslationCapabilities(TranslationSpec.DATA_FORMAT_TEXT, TranslationSpec.DATA_FORMAT_TEXT).orEmpty(), Locale.getDefault().toLanguageTag())
        } catch (failure: Exception) {
            Log.w("Send", "On-device translation is not available", failure)
            emptyList()
        }
    }

    override fun settings(): PendingIntent? = runCatching { manager?.onDeviceTranslationSettingsActivityIntent }.getOrNull()

    override suspend fun translate(text: String, from: String): String = withContext(Dispatchers.IO) {
        try {
            withTimeout(30_000) {
                val used = checkNotNull(manager) { FAILED }
                // Into the variety the phone has a model for, which needn't name the same country as the phone.
                val pair = used.getOnDeviceTranslationCapabilities(TranslationSpec.DATA_FORMAT_TEXT, TranslationSpec.DATA_FORMAT_TEXT)
                    .filter { it.sourceSpec.locale.toLanguageTag() == from }.firstInto(Locale.getDefault().toLanguageTag()) ?: error(FAILED)
                val translator = used.translator(TranslationContext.Builder(pair.sourceSpec, pair.targetSpec).build()) ?: error(str(R.string.your_phones_translation_is_busy_try_again))
                try {
                    translatedText(translator.answer(text)) ?: error(FAILED)
                } finally {
                    translator.destroy()
                }
            }
        } catch (_: TimeoutCancellationException) {
            error(str(R.string.translating_took_too_long_try_again))
        }
    }

    private suspend fun TranslationManager.translator(wanted: TranslationContext): Translator? = suspendCancellableCoroutine { waiting ->
        createOnDeviceTranslator(wanted, Runnable::run) { made: Translator? ->
            if (waiting.isActive) waiting.resume(made) else made?.destroy()
        }
    }

    private suspend fun Translator.answer(text: String): TranslationResponse = suspendCancellableCoroutine { waiting ->
        val signal = CancellationSignal()
        waiting.invokeOnCancellation { signal.cancel() }
        val request = TranslationRequest.Builder().setTranslationRequestValues(listOf(TranslationRequestValue.forText(text))).build()
        try {
            translate(request, signal, Runnable::run) { response -> if (response.isFinalResponse && waiting.isActive) waiting.resume(response) }
        } catch (failure: IllegalStateException) {
            if (waiting.isActive) waiting.resumeWithException(IllegalStateException(FAILED, failure))
        }
    }
}

/** The pair that translates into [phone]'s language, rather its own variety than another. */
private fun List<TranslationCapability>.firstInto(phone: String): TranslationCapability? {
    val into = filter { it.state != TranslationCapability.STATE_NOT_AVAILABLE && sameLanguage(it.targetSpec.locale.toLanguageTag(), phone) }
    return into.minByOrNull { if (it.targetSpec.locale == ULocale.forLanguageTag(phone)) 0 else 1 }
}

/** What [capabilities] allow to be translated into the language [phone]. */
internal fun sourceLanguages(capabilities: Collection<TranslationCapability>, phone: String): List<SourceLanguage> =
    capabilities.groupBy { it.sourceSpec.locale.toLanguageTag() }.mapNotNull { (tag, pairs) ->
        if (sameLanguage(tag, phone)) return@mapNotNull null
        val state = when (pairs.firstInto(phone)?.state) {
            null -> return@mapNotNull null
            TranslationCapability.STATE_ON_DEVICE -> ModelState.OnPhone
            TranslationCapability.STATE_DOWNLOADING -> ModelState.Downloading
            else -> ModelState.NotDownloaded
        }
        SourceLanguage(tag, state)
    }

/** The one text in an answer, or null when the phone reports a failure. */
internal fun translatedText(response: TranslationResponse): String? {
    if (response.translationStatus != TranslationResponse.TRANSLATION_STATUS_SUCCESS) return null
    val values = response.translationResponseValues
    val value = if (values.size() == 0) return null else values.valueAt(0)
    return value.text?.toString()?.takeIf { value.statusCode == TranslationResponseValue.STATUS_SUCCESS && it.isNotBlank() }
}

/** Opens Android's page for downloading languages. */
private fun openTranslationSettings(page: PendingIntent) {
    // Android 14 wants the app that is in front to say that it means it.
    @Suppress("DEPRECATION")
    val options = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
    try {
        page.send(options.toBundle())
    } catch (failure: PendingIntent.CanceledException) {
        Log.w("Send", "The translation settings could not be opened", failure)
    }
}

/** Under a message in another language: the offer to translate it ([offer]), then the way back to the original. */
@Composable
internal fun TranslationPart(translations: Translations, message: MatrixMessage, offer: Boolean) {
    LaunchedEffect(translations, message.id, message.text) { translations.look(message) }
    val from = translations.from(message) ?: return
    val state = translations[message]
    if (state == null && !offer) return
    val colors = MaterialTheme.colorScheme
    val padding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
    Column(Modifier.padding(horizontal = 12.dp).widthIn(max = 280.dp).animateContentSize()) {
        if (state is Translation.Failed) Text(
            state.reason,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
        // Below each other where large text leaves no room.
        FlowRow {
            val settings = remember(state) { if (state is Translation.Failed && state.download) translations.settings() else null }
            if (settings != null) TextButton(onClick = { openTranslationSettings(settings) }, contentPadding = padding, modifier = Modifier.heightIn(min = 48.dp)) { Text(str(R.string.open_settings)) }
            TextButton(
                onClick = { if (state is Translation.Ready) translations.toggle(message) else translations.translate(message) },
                enabled = state !is Translation.Working,
                contentPadding = padding,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    when (state) {
                        null -> str(R.string.translate_from, languageName(from))
                        Translation.Working -> str(R.string.translating)
                        is Translation.Failed -> str(R.string.try_again)
                        is Translation.Ready -> if (state.shown) str(R.string.translated_from_show_original, languageName(from)) else str(R.string.show_translation)
                    },
                )
            }
        }
    }
}
