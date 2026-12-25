package dev.send.matrix

import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.icu.lang.UCharacter
import android.os.SystemClock
import android.text.format.DateUtils
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.net.toUri
import androidx.emoji2.emojipicker.R as EmojiLists
import io.element.android.call.api.audio.CallAudioDevice
import io.element.android.call.api.audio.CallAudioDeviceType
import io.element.android.call.api.rtc.MatrixRtcTileId
import io.element.android.call.api.rtc.MatrixRtcTileKind
import java.util.Locale

// What the screens in shared/ need from Android; web/app has its own (shared/README.md).

/** A picture as the Matrix SDK's media loader hands it out. */
internal typealias Picture = Bitmap

internal fun Picture.shown(): ImageBitmap = asImageBitmap()

internal fun note(tag: String, message: String) {
    Log.i(tag, message)
}

/** When a conversation's last message came, for its row. */
internal fun listTimestamp(timestampMillis: Long): String = conversationTimestamp(AppText.context, timestampMillis)

/** How long ago that was, in words. */
internal fun howLongAgo(timestampMillis: Long): String =
    DateUtils.getRelativeTimeSpanString(timestampMillis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()

/** The time of day alone. */
internal fun clockTime(timestampMillis: Long): String = DateUtils.formatDateTime(AppText.context, timestampMillis, DateUtils.FORMAT_SHOW_TIME)

/** Milliseconds on a clock that nobody sets, for measuring how long something has been on. */
internal fun sinceBoot(): Long = SystemClock.elapsedRealtime()

/** Opens a web page over the app. */
@Composable
internal fun rememberPageOpener(): (String) -> Unit {
    val context = LocalContext.current
    return { address -> CustomTabsIntent.Builder().build().launchUrl(context, address.toUri()) }
}

internal val ThisDeviceIcon: ImageVector = Icons.Outlined.PhoneAndroid

@Composable
internal fun OnBack(enabled: Boolean = true, onBack: () -> Unit) = BackHandler(enabled, onBack)

/** Calls are dark whatever the app is. */
@Composable
internal fun CallTheme(content: @Composable () -> Unit) = SendTheme(ThemeChoice.Dark, content = content)

internal typealias CallSound = CallAudioDevice
internal typealias CallSoundKind = CallAudioDeviceType
internal typealias CallTileId = MatrixRtcTileId
internal typealias CallTileKind = MatrixRtcTileKind

internal fun keptText(file: String, key: String): String? = AppText.context.getSharedPreferences(file, Context.MODE_PRIVATE).getString(key, null)

internal fun keepText(file: String, key: String, value: String) =
    AppText.context.getSharedPreferences(file, Context.MODE_PRIVATE).edit().putString(key, value).apply()

internal suspend fun emojiSource(): EmojiSource = PhoneEmoji

/** The lists that come with AndroidX's emoji picker, and Android's own names. */
private object PhoneEmoji : EmojiSource {
    private val paint = Paint()

    override val categories: List<List<String>> by lazy {
        listOf(
            EmojiLists.raw.emoji_category_emotions,
            EmojiLists.raw.emoji_category_people_gender_inclusive,
            EmojiLists.raw.emoji_category_animals_nature,
            EmojiLists.raw.emoji_category_food_drink,
            EmojiLists.raw.emoji_category_travel_places,
            EmojiLists.raw.emoji_category_activity,
            EmojiLists.raw.emoji_category_objects,
            EmojiLists.raw.emoji_category_symbols,
            EmojiLists.raw.emoji_category_flags,
        ).map { list -> AppText.context.resources.openRawResource(list).bufferedReader().useLines { it.toList() } }
    }

    override fun drawn(emoji: String): Boolean = paint.hasGlyph(emoji)

    /** Lowercase search words from ICU character names, plus country names for flags. */
    override fun words(emoji: String): List<String> {
        val name = StringBuilder()
        val regional = StringBuilder()
        val tag = StringBuilder()
        var i = 0
        while (i < emoji.length) {
            val codePoint = emoji.codePointAt(i)
            i += Character.charCount(codePoint)
            when (codePoint) {
                in 0x1F1E6..0x1F1FF -> regional.append('a' + (codePoint - 0x1F1E6))
                in 0xE0061..0xE007A -> tag.append('a' + (codePoint - 0xE0061))
                in 0xE0020..0xE007F, in 0x1F3FB..0x1F3FF, 0x200D, 0xFE0E, 0xFE0F -> Unit
                0x20E3 -> name.append(" keycap")
                else -> UCharacter.getName(codePoint)?.let { name.append(' ').append(it) }
            }
        }
        val region = when {
            regional.length == 2 -> regional.toString()
            tag.length >= 2 -> tag.substring(0, 2)
            else -> null
        }
        if (region != null) {
            name.append(" flag ").append(region)
            val locale = runCatching { Locale.Builder().setRegion(region.uppercase(Locale.ROOT)).build() }.getOrNull()
            if (locale != null) {
                name.append(' ').append(locale.getDisplayCountry(Locale.getDefault()))
                name.append(' ').append(locale.getDisplayCountry(Locale.ENGLISH))
            }
        }
        return name.toString()
            .lowercase(Locale.ROOT)
            .split(' ', '-', ',', '(', ')', '.')
            .filter { it.isNotEmpty() }
            .distinct()
    }
}

/** Whether the ring may move: Settings → Show expressive animations, and Android's own animations on. */
@Composable
internal fun ringMoves(): Boolean {
    val context = LocalContext.current
    val expressive by remember(context) { SendSettings.get(context) }.expressiveAnimations.collectAsState()
    return expressive && remember { ValueAnimator.areAnimatorsEnabled() }
}
