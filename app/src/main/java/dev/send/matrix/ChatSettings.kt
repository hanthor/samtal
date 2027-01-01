package dev.send.matrix

import android.content.Context
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONObject

/** What this account chose for one conversation, on all its devices: its colours, how long it is muted, and whether it is snoozed. */
data class ChatSettings(
    /** [ChatTheme] name; kept as text so that a theme added by a newer version survives being written back. */
    val theme: String? = null,
    /** What is behind the messages: a [ChatWallpaper] name or, for a photo on one of the devices, its [PHOTO_WALLPAPER] name. */
    val wallpaper: String? = null,
    /** No notifications until then ([MUTE_FOREVER]: until it is turned off); null when not muted for a time. */
    val mutedUntilMillis: Long? = null,
    /** Out of the list until a time ([Snooze]); kept a while after it came back, for its place in the list. */
    val snooze: Snooze? = null,
    /** Whether messages in other languages come with an offer to translate them. */
    val translate: TranslateOffer = TranslateOffer.OnRequest,
) {
    fun mutedAt(nowMillis: Long): Boolean = mutedUntilMillis != null && mutedUntilMillis > nowMillis
}

internal const val MUTE_FOREVER = Long.MAX_VALUE

/** Reads the `dev.send.chats` account data; entries that hold nothing (or something that has expired) are left out. The timed mute keeps the names it had as "snooze". */
internal fun parseChatSettings(json: String?, nowMillis: Long = System.currentTimeMillis()): Map<String, ChatSettings> =
    parseChatSettings(json?.let { runCatching { JSONObject(it) }.getOrNull() }, nowMillis)

/**
 * As above, from account data already parsed: the server's copy arrives as a [JSONObject], and turning it back
 * into text only to parse it again serialised and re-parsed the whole of it (every conversation's settings)
 * on every read.
 */
internal fun parseChatSettings(data: JSONObject?, nowMillis: Long = System.currentTimeMillis()): Map<String, ChatSettings> {
    val rooms = data?.optJSONObject("rooms") ?: return emptyMap()
    return rooms.keys().asSequence().mapNotNull { id ->
        val entry = rooms.optJSONObject(id) ?: return@mapNotNull null
        val settings = ChatSettings(
            theme = entry.optString("theme").ifBlank { null },
            wallpaper = entry.optString("wallpaper").ifBlank { null },
            mutedUntilMillis = when {
                entry.optBoolean("snoozed") -> MUTE_FOREVER
                else -> entry.optLong("snoozed_until", 0L).takeIf { it > nowMillis }
            },
            translate = TranslateOffer.of(entry.optString("translate")),
            snooze = parseSnooze(entry, nowMillis),
        )
        if (settings == ChatSettings()) null else id to settings
    }.toMap()
}

internal fun chatSettingsJson(settings: Map<String, ChatSettings>, nowMillis: Long = System.currentTimeMillis()): String {
    val rooms = JSONObject()
    settings.forEach { (id, chat) ->
        val entry = JSONObject()
        if (chat.theme != null) entry.put("theme", chat.theme)
        if (chat.wallpaper != null) entry.put("wallpaper", chat.wallpaper)
        if (chat.translate.key != null) entry.put("translate", chat.translate.key)
        when {
            chat.mutedUntilMillis == MUTE_FOREVER -> entry.put("snoozed", true)
            chat.mutedAt(nowMillis) -> entry.put("snoozed_until", chat.mutedUntilMillis)
        }
        chat.snooze?.takeIf { it.keptAt(nowMillis) }?.writeTo(entry)
        if (entry.length() > 0) rooms.put(id, entry)
    }
    return JSONObject().put("rooms", rooms).toString()
}

// ---- Mute for… ----------------------------------------------------------------------------------------------------

/** Messages' Snooze choices, here "Mute for…": the conversation stays in the list ([Snooze] takes it out). */
internal enum class MuteForChoice(@StringRes private val labelRes: Int, private val millis: Long?) {
    Hour(R.string.n_1_hour, DateUtils.HOUR_IN_MILLIS),
    EightHours(R.string.n_8_hours, 8 * DateUtils.HOUR_IN_MILLIS),
    Day(R.string.n_24_hours, DateUtils.DAY_IN_MILLIS),
    Always(R.string.always, null),
    ;
    val label: String get() = str(labelRes)

    fun until(nowMillis: Long): Long = if (millis == null) MUTE_FOREVER else nowMillis + millis
}

/** The time for reading [settings]: moves on when a timed mute or a snooze runs out, and now and then besides. */
@Composable
internal fun rememberChatClock(settings: Map<String, ChatSettings>): Long {
    val clock by produceState(System.currentTimeMillis(), settings) {
        val ends = settings.values.flatMap { listOfNotNull(it.mutedUntilMillis, it.snooze?.untilMillis) }.filter { it != MUTE_FOREVER }
        value = System.currentTimeMillis()
        while (true) {
            val now = System.currentTimeMillis()
            if (now < value || now - value >= CLOCK_STEP_MS || ends.any { it > value && it <= now }) value = now
            val next = ends.filter { it > now }.minOrNull()
            // In short steps: a delay doesn't count the time the phone sleeps.
            delay(if (next == null) CLOCK_STEP_MS else (next - now + 50).coerceAtMost(30_000L))
        }
    }
    return clock
}

private const val CLOCK_STEP_MS = 15 * DateUtils.MINUTE_IN_MILLIS

/** "Until 9:41 PM", with the day when that isn't today. */
internal fun timedMuteSummary(context: Context, untilMillis: Long?): String? = when {
    untilMillis == null || untilMillis <= System.currentTimeMillis() -> null
    untilMillis == MUTE_FOREVER -> str(R.string.until_you_turn_it_off)
    DateUtils.isToday(untilMillis) -> str(R.string.until, DateUtils.formatDateTime(context, untilMillis, DateUtils.FORMAT_SHOW_TIME))
    else -> str(R.string.until, DateUtils.formatDateTime(context, untilMillis, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_TIME))
}

/** Asks how long to silence [count] conversations. */
@Composable
internal fun MuteForDialog(count: Int = 1, onPick: (untilMillis: Long) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (count == 1) str(R.string.mute_for) else plural(R.plurals.mute_chats_for, count)) },
        text = {
            Column {
                Text(str(R.string.you_wont_get_message_notifications_for_this), Modifier.padding(bottom = 12.dp))
                MuteForChoice.entries.forEach { choice ->
                    Box(
                        Modifier.fillMaxWidth().clip(CircleShape)
                            .selectable(selected = false, role = Role.Button) { onPick(choice.until(System.currentTimeMillis())) }
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                    ) { Text(choice.label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) } },
    )
}

// ---- Chat themes -----------------------------------------------------------------------------------------------

/** The colours a chat theme replaces, as tones of one hue (Material's tonal roles, so the contrasts hold). */
internal class ChatPalette(
    primary: Long, onPrimary: Long, primaryContainer: Long, onPrimaryContainer: Long,
    secondaryContainer: Long, onSecondaryContainer: Long,
    surface: Long, surfaceContainerLow: Long, surfaceContainer: Long, surfaceContainerHigh: Long, surfaceContainerHighest: Long,
) {
    private val primary = Color(primary)
    private val onPrimary = Color(onPrimary)
    private val primaryContainer = Color(primaryContainer)
    private val onPrimaryContainer = Color(onPrimaryContainer)
    private val secondaryContainer = Color(secondaryContainer)
    private val onSecondaryContainer = Color(onSecondaryContainer)
    private val surface = Color(surface)
    private val surfaceContainerLow = Color(surfaceContainerLow)
    private val surfaceContainer = Color(surfaceContainer)
    private val surfaceContainerHigh = Color(surfaceContainerHigh)
    private val surfaceContainerHighest = Color(surfaceContainerHighest)

    fun over(base: ColorScheme): ColorScheme = base.copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        // The voice button follows the theme too.
        tertiaryContainer = secondaryContainer,
        onTertiaryContainer = onSecondaryContainer,
        surface = surface,
        background = surface,
        surfaceContainerLow = surfaceContainerLow,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceContainerHigh,
        surfaceContainerHighest = surfaceContainerHighest,
    )
}

/** Messages' chat themes: a conversation's own colours, seen only by this account. */
internal enum class ChatTheme(@StringRes private val labelRes: Int, private val light: ChatPalette? = null, private val dark: ChatPalette? = null) {
    Default(R.string.default_text),
    Rose(
        R.string.rose,
        light = ChatPalette(0xFF984259, 0xFFFFFFFF, 0xFFFFD9DF, 0xFF3F0018, 0xFFFFD9DF, 0xFF2F131A, 0xFFFFF8F7, 0xFFFFF0F1, 0xFFFBEAEC, 0xFFF5E4E6, 0xFFEFDEE0),
        dark = ChatPalette(0xFFFFB1C2, 0xFF5D132C, 0xFF7A2A42, 0xFFFFD9DF, 0xFF603D45, 0xFFFFD9DF, 0xFF191113, 0xFF22191B, 0xFF261D1F, 0xFF312829, 0xFF3C3234),
    ),
    Coral(
        R.string.coral,
        light = ChatPalette(0xFF9B4429, 0xFFFFFFFF, 0xFFFFDBD1, 0xFF3A0A00, 0xFFFFDBD1, 0xFF2F140B, 0xFFFFF8F6, 0xFFFFF1ED, 0xFFFCEAE5, 0xFFF7E4E0, 0xFFF1DFDA),
        dark = ChatPalette(0xFFFFB59F, 0xFF5E1701, 0xFF7C2D14, 0xFFFFDBD1, 0xFF623E33, 0xFFFFDBD1, 0xFF1A110F, 0xFF231917, 0xFF271D1B, 0xFF322825, 0xFF3D322F),
    ),
    Amber(
        R.string.amber,
        light = ChatPalette(0xFF7D5700, 0xFFFFFFFF, 0xFFFFDEAB, 0xFF271900, 0xFFFCDEB1, 0xFF271900, 0xFFFFF8F3, 0xFFFEF2E5, 0xFFF8ECDF, 0xFFF2E6D9, 0xFFECE1D4),
        dark = ChatPalette(0xFFF6BD56, 0xFF422C00, 0xFF5F4100, 0xFFFFDEAB, 0xFF574422, 0xFFFCDEB1, 0xFF17130B, 0xFF201B13, 0xFF241F17, 0xFF2F2921, 0xFF3A342B),
    ),
    Green(
        R.string.green,
        light = ChatPalette(0xFF376934, 0xFFFFFFFF, 0xFFB8F1AD, 0xFF002203, 0xFFD1E9C9, 0xFF0D200C, 0xFFF7FBF1, 0xFFF2F5EB, 0xFFECEFE6, 0xFFE6E9E0, 0xFFE0E4DA),
        dark = ChatPalette(0xFF9CD593, 0xFF023909, 0xFF1E511E, 0xFFB8F1AD, 0xFF384C34, 0xFFD1E9C9, 0xFF10140F, 0xFF191D17, 0xFF1D211B, 0xFF272B25, 0xFF323630),
    ),
    Teal(
        R.string.teal,
        light = ChatPalette(0xFF096968, 0xFFFFFFFF, 0xFFA2F0EE, 0xFF00201F, 0xFFCAE8E7, 0xFF02201F, 0xFFF4FBF9, 0xFFEFF5F4, 0xFFE9EFEE, 0xFFE3E9E8, 0xFFDDE4E3),
        dark = ChatPalette(0xFF86D4D1, 0xFF003736, 0xFF00504F, 0xFFA2F0EE, 0xFF304C4B, 0xFFCAE8E7, 0xFF0E1514, 0xFF161D1C, 0xFF1A2120, 0xFF252B2B, 0xFF2F3636),
    ),
    Violet(
        R.string.violet,
        light = ChatPalette(0xFF6850A0, 0xFFFFFFFF, 0xFFE9DDFF, 0xFF230259, 0xFFE9DDFF, 0xFF1F1730, 0xFFFEF7FF, 0xFFF8F2FA, 0xFFF2ECF4, 0xFFECE6EE, 0xFFE6E0E9),
        dark = ChatPalette(0xFFD0BCFF, 0xFF38206E, 0xFF4F3886, 0xFFE9DDFF, 0xFF4B435D, 0xFFE9DDFF, 0xFF141218, 0xFF1D1B20, 0xFF211F24, 0xFF2B292F, 0xFF36343A),
    ),
    Graphite(
        R.string.graphite,
        light = ChatPalette(0xFF5D5E63, 0xFFFFFFFF, 0xFFE3E2E7, 0xFF1A1B1F, 0xFFE4E2E4, 0xFF1B1B1D, 0xFFFCF8FA, 0xFFF6F3F4, 0xFFF0EDEE, 0xFFEAE7E9, 0xFFE4E2E3),
        dark = ChatPalette(0xFFC6C6CB, 0xFF2F3035, 0xFF45474B, 0xFFE3E2E7, 0xFF474648, 0xFFE4E2E4, 0xFF131315, 0xFF1B1B1D, 0xFF1F1F21, 0xFF2A2A2B, 0xFF353436),
    ),
    ;
    val label: String get() = str(labelRes)

    /** This theme's colours on top of [base], light or dark like it. */
    fun over(base: ColorScheme): ColorScheme {
        val isDark = base.surface.luminance() < 0.5f
        if (this == Default) return if (isDark) base else base.withAccentBubbles()
        return (if (isDark) dark else light)?.over(base) ?: base
    }

    companion object {
        fun of(name: String?): ChatTheme = entries.firstOrNull { it.name == name } ?: Default
    }
}

/**
 * Messages fills own bubbles in the light theme with the wallpaper's accent itself (tone 80, which every scheme
 * carries as `inversePrimary`), not the pale `primaryContainer`; the text on it is darkened to stay readable.
 */
private fun ColorScheme.withAccentBubbles(): ColorScheme =
    copy(primaryContainer = inversePrimary, onPrimaryContainer = lerp(onPrimaryContainer, Color.Black, 0.5f))

/** Draws [content] in a conversation's chat theme; a change fades from the old colours to the new ones. */
@Composable
internal fun ChatThemed(theme: ChatTheme, content: @Composable () -> Unit) {
    val target = theme.over(MaterialTheme.colorScheme)
    @Composable fun Color.eased(): Color = animateColorAsState(this, SendMotion.effectsSlow(), label = "chatTheme").value
    MaterialTheme(
        colorScheme = target.copy(
            primary = target.primary.eased(),
            primaryContainer = target.primaryContainer.eased(),
            secondaryContainer = target.secondaryContainer.eased(),
            tertiaryContainer = target.tertiaryContainer.eased(),
            surface = target.surface.eased(),
            surfaceContainer = target.surfaceContainer.eased(),
        ),
        content = content,
    )
}
