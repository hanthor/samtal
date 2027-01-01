@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.send.matrix

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.await
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// What the screens in shared/ need from a browser; the phone app's are in SharedPlatform.kt and where the names say.

internal typealias Picture = ImageBitmap

internal fun Picture.shown(): ImageBitmap = this

internal fun note(tag: String, message: String) = println("$tag: $message")

private fun byteView(bytes: JsAny): JsAny = js("new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)")
private fun byteLength(bytes: JsAny): Int = js("bytes.length")
private fun wordAt(view: JsAny, at: Int): Int = js("view.getInt32(at, true)")
private fun byteAtView(view: JsAny, at: Int): Byte = js("view.getInt8(at)")

/**
 * The bytes of a typed array from the page or the core, copied four at a time: asking for them one by one
 * crosses into JavaScript for every byte of every font, avatar and preview.
 */
internal fun bulkBytes(bytes: JsAny): ByteArray {
    val length = byteLength(bytes)
    val view = byteView(bytes)
    val out = ByteArray(length)
    var at = 0
    while (at + 4 <= length) {
        val word = wordAt(view, at)
        out[at] = word.toByte()
        out[at + 1] = (word ushr 8).toByte()
        out[at + 2] = (word ushr 16).toByte()
        out[at + 3] = (word ushr 24).toByte()
        at += 4
    }
    while (at < length) {
        out[at] = byteAtView(view, at)
        at++
    }
    return out
}

/** Set before anything is drawn ([main]). */
internal var webFont: FontFamily = FontFamily.Default
internal val GoogleSans: FontFamily get() = webFont

// ---- Texts ------------------------------------------------------------------------------------------------------

@Serializable
internal class TextFile(val string: List<String>, val plurals: List<Map<String, String>>)

internal val lenient = Json { ignoreUnknownKeys = true }

/** The languages there is a texts/<language>.json for; "zh-CN" stands for every Chinese that is read simplified. */
internal val LANGUAGES = listOf("en", "de", "fr", "ru", "sv", "zh-CN")
internal var language = "en"
internal lateinit var texts: TextFile

/** The first of the browser's languages that Samtal speaks. */
internal fun pickLanguage(wanted: List<String>): String = wanted.firstNotNullOfOrNull { tag ->
    LANGUAGES.firstOrNull { it == tag || it.substringBefore('-') == tag.substringBefore('-').lowercase() }
} ?: "en"

private val PLACEHOLDER = Regex("%(\\d+)\\$[sd]")
private fun fill(text: String, args: Array<out Any>): String =
    if (args.isEmpty()) text else PLACEHOLDER.replace(text) { args.getOrNull(it.groupValues[1].toInt() - 1)?.toString() ?: it.value }

internal fun str(id: Int, vararg args: Any): String = fill(texts.string[id], args)

internal fun plural(id: Int, count: Int, vararg args: Any): String {
    val forms = texts.plurals[id]
    return fill(forms[pluralForm(language, count)] ?: forms.getValue("other"), arrayOf(count, *args))
}

/** resources/intl.js, which start.js loads before this: the browser's formats, each made once and kept. */
@JsName("samtalIntl")
internal external object IntlFormats {
    fun pluralForm(language: String, count: Int): String
    fun time(language: String, at: Double): String
    fun weekday(language: String, at: Double): String
    fun date(language: String, at: Double, year: Boolean): String
    fun longDate(language: String, at: Double): String
    fun ago(language: String, count: Double, unit: String): String
    fun size(language: String, value: Double, unit: String): String
    fun regionName(language: String, region: String): String
    fun emojiCount(text: String): Int
}

private fun pluralForm(language: String, count: Int): String = IntlFormats.pluralForm(language, count)

// ---- Times ------------------------------------------------------------------------------------------------------

internal fun now(): Double = js("Date.now()")
private fun sameDay(a: Double, b: Double): Boolean = js("new Date(a).toDateString() === new Date(b).toDateString()")
private fun sameYear(a: Double, b: Double): Boolean = js("new Date(a).getFullYear() === new Date(b).getFullYear()")
private fun time(language: String, at: Double): String = IntlFormats.time(language, at)
private fun weekday(language: String, at: Double): String = IntlFormats.weekday(language, at)
private fun date(language: String, at: Double, year: Boolean): String = IntlFormats.date(language, at, year)
private fun longDate(language: String, at: Double): String = IntlFormats.longDate(language, at)

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR

/** As the phone's `conversationTimestamp`, in the browser's own formats. */
internal fun listTimestamp(timestampMillis: Long): String {
    val now = now()
    val at = timestampMillis.toDouble()
    val age = now.toLong() - timestampMillis
    return when {
        age in -MINUTE until MINUTE -> str(R.string.now)
        age in 0 until HOUR -> str(R.string.min, age / MINUTE)
        sameDay(at, now) -> time(language, at)
        age in 0 until 6 * DAY -> weekday(language, at)
        else -> date(language, at, year = !sameYear(at, now))
    }
}

private fun ago(language: String, count: Double, unit: String): String = IntlFormats.ago(language, count, unit)

internal fun howLongAgo(timestampMillis: Long): String {
    val age = (now().toLong() - timestampMillis).coerceAtLeast(0)
    return when {
        age < HOUR -> ago(language, (age / MINUTE).toDouble(), "minute")
        age < DAY -> ago(language, (age / HOUR).toDouble(), "hour")
        age < 7 * DAY -> ago(language, (age / DAY).toDouble(), "day")
        else -> date(language, timestampMillis.toDouble(), year = !sameYear(timestampMillis.toDouble(), now()))
    }
}

internal fun clockTime(timestampMillis: Long): String = time(language, timestampMillis.toDouble())

private fun sinceOpened(): Double = js("performance.now()")
internal fun sinceBoot(): Long = sinceOpened().toLong()

internal fun isSameDay(a: Long, b: Long): Boolean = sameDay(a.toDouble(), b.toDouble())

/** Above the first message of a day: the time alone today, else the day with it. */
internal fun dayHeader(timestampMillis: Long): String {
    val at = timestampMillis.toDouble()
    return if (sameDay(at, now())) time(language, at) else "${longDate(language, at)} • ${time(language, at)}"
}

// ---- Messages ---------------------------------------------------------------------------------------------------

private val WEB_ADDRESS = Regex("""\b(https?://|www\.)[^\s<>"]+""", RegexOption.IGNORE_CASE)

internal fun findLinks(text: String): List<TextLink> = WEB_ADDRESS.findAll(text).map { found ->
    val address = found.value.trimEnd('.', ',', ';', ':', '!', '?', ')', '\'', '”', '’')
    TextLink(found.range.first, found.range.first + address.length, if (address.startsWith("www.", ignoreCase = true)) "https://$address" else address)
}.toList()

/** How many emoji [text] is made of when it is nothing but one to three of them, else 0. */
internal fun jumboEmoji(text: String): Int = if (text.isBlank() || text.length > 64) 0 else IntlFormats.emojiCount(text)

/** Previews of links aren't in the web app yet. */
class LinkPreview

@Composable
internal fun LinkPreviewCard(preview: LinkPreview, isFromMe: Boolean) = Unit

// ---- Accounts ---------------------------------------------------------------------------------------------------

/** The browser has one account, so a row shows the conversation's picture alone. */
@Composable
internal fun RowAvatar(room: MatrixRoom, pictureModifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Box(pictureModifier) { Avatar(name = room.name, size = 52.dp, url = room.avatarUrl) }
}

// ---- Calls ------------------------------------------------------------------------------------------------------

@Composable
internal fun CallTheme(content: @Composable () -> Unit) = MaterialTheme(PlumDarkColors, typography = SendTypography, content = content)

private fun openTab(address: String): Unit = js("window.open(address, '_blank', 'noopener')")

@Composable
internal fun rememberPageOpener(): (String) -> Unit = ::openTab

internal val ThisDeviceIcon = Icons.Outlined.Computer

private fun onEscape(act: () -> Boolean): Unit = js("addEventListener('keydown', event => { if (event.key === 'Escape' && !event.isComposing && act()) { event.preventDefault(); event.stopImmediatePropagation(); } }, true)")
private val backwards = mutableListOf<() -> Unit>()
private val listening by lazy { onEscape { backwards.lastOrNull()?.also { it() } != null } }

/** Escape goes back, as the phone's gesture does; the last one shown is asked. */
@Composable
internal fun OnBack(enabled: Boolean = true, onBack: () -> Unit) {
    val current by rememberUpdatedState(onBack)
    DisposableEffect(enabled) {
        val mine = { current() }
        listening
        if (enabled) backwards += mine
        onDispose { backwards -= mine }
    }
}

/** Where a call plays; a browser leaves that to the system. */
internal enum class CallSoundKind(val isBuiltIn: Boolean) { EARPIECE(true), SPEAKER(true), WIRED_HEADSET(false), BLUETOOTH(false) }
internal data class CallSound(val id: Int, val type: CallSoundKind, val productName: String?)

internal enum class CallTileKind { PERSON, SCREEN_SHARE }
internal data class CallTileId(val memberId: String, val kind: CallTileKind)

// ---- Kept texts, emoji ------------------------------------------------------------------------------------------

internal fun keptText(file: String, key: String): String? = kept("samtal.$file.$key")
internal fun keepText(file: String, key: String, value: String) = keep("samtal.$file.$key", value)

private fun regionName(language: String, region: String): String = IntlFormats.regionName(language, region)

/** resources/emoji.json, which the build makes: the phone's lists, and Unicode's names as words to search by. */
@Serializable
internal class WebEmoji(override val categories: List<List<String>>, private val names: Map<String, String>) : EmojiSource {
    /** Compose fetches a font that has them all. */
    override fun drawn(emoji: String): Boolean = true

    override fun words(emoji: String): List<String> {
        val words = names[emoji].orEmpty().split(' ')
        val region = words.getOrNull(words.indexOf("flag") + 1)?.takeIf { "flag" in words && it.length == 2 } ?: return words
        return (words + regionName(language, region.uppercase()).lowercase().split(' ', '-') + regionName("en", region.uppercase()).lowercase().split(' ', '-')).filter { it.isNotEmpty() }.distinct()
    }
}

internal suspend fun emojiSource(): EmojiSource = lenient.decodeFromString<WebEmoji>(fetchText("emoji.json").await<JsString>().toString())

// ---- What only the phone has: several accounts in one list, and a gesture that goes back --------------------------

internal fun splitAccountKey(key: String): Pair<String, String> = "" to key

@Composable
internal fun OfAccount(accountId: String, content: @Composable () -> Unit) = content()

@Composable
internal fun RowAccountLine(key: String) = Unit

@Composable
internal fun rememberPredictiveBack(onBack: () -> Unit) = OnBack(onBack = onBack)
internal fun Modifier.predictiveBack(state: Unit): Modifier = this

/** A browser on a computer has nothing to vibrate with. */
internal object Haptics {
    fun toggle(on: Boolean) = Unit
}

internal fun rememberHaptics(): Haptics = Haptics

/** Whether the ring may move: not where the system asks for less motion. */
internal fun ringMoves(): Boolean = !prefersLessMotion()

private fun prefersLessMotion(): Boolean = js("matchMedia('(prefers-reduced-motion: reduce)').matches")
