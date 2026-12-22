package dev.send.matrix

import android.content.Context
import android.util.Log
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Which language a text is in. */
internal fun interface MessageLanguage {
    /** A language tag such as "de", or null when that isn't clear (a name, an "ok", emoji). */
    suspend fun of(text: String): String?
}

/** Below this the guess is as likely wrong as right, as with single words. */
private const val SURE_ENOUGH = 0.6f

/** Asks the text classifier that Android also uses for text selection; it runs on the phone. */
internal class DeviceMessageLanguage(private val context: Context) : MessageLanguage {
    override suspend fun of(text: String): String? = withContext(Dispatchers.IO) {
        if (text.none(Char::isLetter)) return@withContext null
        try {
            val classifier = context.getSystemService(TextClassificationManager::class.java)?.textClassifier ?: return@withContext null
            val guess = classifier.detectLanguage(TextLanguage.Request.Builder(text.take(1_000)).build())
            if (guess.localeHypothesisCount == 0) return@withContext null
            val best = guess.getLocale(0)
            best.toLanguageTag().takeIf { guess.getConfidenceScore(best) >= SURE_ENOUGH && best.language.isNotEmpty() && best.language != "und" }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("Send", "The language of a message could not be told", failure)
            null
        }
    }
}

/** Whether two language tags are the same language, whatever the country or script. */
internal fun sameLanguage(one: String, other: String): Boolean = languageCode(one) == languageCode(other)

/** The language of a tag in its two-letter form; some speech engines write "eng" or "en_GB". */
private fun languageCode(tag: String): String {
    val language = Locale.forLanguageTag(tag.replace('_', '-')).language
    return if (language.length == 3) shortCodes[language] ?: language else language
}

private val shortCodes: Map<String, String> by lazy {
    Locale.getISOLanguages().mapNotNull { short -> runCatching { Locale.forLanguageTag(short).isO3Language }.getOrNull()?.let { it to short } }.toMap()
}

/** "German" for "de-AT". */
internal fun languageName(tag: String): String = Locale.forLanguageTag(tag).displayLanguage
