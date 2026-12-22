package dev.send.matrix

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONObject

/** What this account chose for one conversation, on all its devices: its colours, how long it is muted, and whether it is snoozed. */
data class ChatSettings(
    /** [ChatTheme] name; kept as text so that a theme added by a newer version survives being written back. */
    val theme: String? = null,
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
internal fun parseChatSettings(json: String?, nowMillis: Long = System.currentTimeMillis()): Map<String, ChatSettings> {
    val rooms = json?.let { runCatching { JSONObject(it) }.getOrNull() }?.optJSONObject("rooms") ?: return emptyMap()
    return rooms.keys().asSequence().mapNotNull { id ->
        val entry = rooms.optJSONObject(id) ?: return@mapNotNull null
        val settings = ChatSettings(
            theme = entry.optString("theme").ifBlank { null },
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
internal enum class MuteForChoice(val label: String, private val millis: Long?) {
    Hour("1 hour", DateUtils.HOUR_IN_MILLIS),
    EightHours("8 hours", 8 * DateUtils.HOUR_IN_MILLIS),
    Day("24 hours", DateUtils.DAY_IN_MILLIS),
    Always("Always", null),
    ;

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
    untilMillis == MUTE_FOREVER -> "Until you turn it off"
    DateUtils.isToday(untilMillis) -> "Until ${DateUtils.formatDateTime(context, untilMillis, DateUtils.FORMAT_SHOW_TIME)}"
    else -> "Until " + DateUtils.formatDateTime(
        context, untilMillis, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_TIME,
    )
}

/** Asks how long to silence [count] conversations. */
@Composable
internal fun MuteForDialog(count: Int = 1, onPick: (untilMillis: Long) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (count == 1) "Mute for…" else "Mute $count chats for…") },
        text = {
            Column {
                Text("You won't get message notifications for this long. The conversation stays in the list, and calls still ring.", Modifier.padding(bottom = 12.dp))
                MuteForChoice.entries.forEach { choice ->
                    Box(
                        Modifier.fillMaxWidth().clip(CircleShape)
                            .selectable(selected = false, role = Role.Button) { onPick(choice.until(System.currentTimeMillis())) }
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                    ) { Text(choice.label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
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
internal enum class ChatTheme(val label: String, private val light: ChatPalette? = null, private val dark: ChatPalette? = null) {
    Default("Default"),
    Rose(
        "Rose",
        light = ChatPalette(0xFF984259, 0xFFFFFFFF, 0xFFFFD9DF, 0xFF3F0018, 0xFFFFD9DF, 0xFF2F131A, 0xFFFFF8F7, 0xFFFFF0F1, 0xFFFBEAEC, 0xFFF5E4E6, 0xFFEFDEE0),
        dark = ChatPalette(0xFFFFB1C2, 0xFF5D132C, 0xFF7A2A42, 0xFFFFD9DF, 0xFF603D45, 0xFFFFD9DF, 0xFF191113, 0xFF22191B, 0xFF261D1F, 0xFF312829, 0xFF3C3234),
    ),
    Coral(
        "Coral",
        light = ChatPalette(0xFF9B4429, 0xFFFFFFFF, 0xFFFFDBD1, 0xFF3A0A00, 0xFFFFDBD1, 0xFF2F140B, 0xFFFFF8F6, 0xFFFFF1ED, 0xFFFCEAE5, 0xFFF7E4E0, 0xFFF1DFDA),
        dark = ChatPalette(0xFFFFB59F, 0xFF5E1701, 0xFF7C2D14, 0xFFFFDBD1, 0xFF623E33, 0xFFFFDBD1, 0xFF1A110F, 0xFF231917, 0xFF271D1B, 0xFF322825, 0xFF3D322F),
    ),
    Amber(
        "Amber",
        light = ChatPalette(0xFF7D5700, 0xFFFFFFFF, 0xFFFFDEAB, 0xFF271900, 0xFFFCDEB1, 0xFF271900, 0xFFFFF8F3, 0xFFFEF2E5, 0xFFF8ECDF, 0xFFF2E6D9, 0xFFECE1D4),
        dark = ChatPalette(0xFFF6BD56, 0xFF422C00, 0xFF5F4100, 0xFFFFDEAB, 0xFF574422, 0xFFFCDEB1, 0xFF17130B, 0xFF201B13, 0xFF241F17, 0xFF2F2921, 0xFF3A342B),
    ),
    Green(
        "Green",
        light = ChatPalette(0xFF376934, 0xFFFFFFFF, 0xFFB8F1AD, 0xFF002203, 0xFFD1E9C9, 0xFF0D200C, 0xFFF7FBF1, 0xFFF2F5EB, 0xFFECEFE6, 0xFFE6E9E0, 0xFFE0E4DA),
        dark = ChatPalette(0xFF9CD593, 0xFF023909, 0xFF1E511E, 0xFFB8F1AD, 0xFF384C34, 0xFFD1E9C9, 0xFF10140F, 0xFF191D17, 0xFF1D211B, 0xFF272B25, 0xFF323630),
    ),
    Teal(
        "Teal",
        light = ChatPalette(0xFF096968, 0xFFFFFFFF, 0xFFA2F0EE, 0xFF00201F, 0xFFCAE8E7, 0xFF02201F, 0xFFF4FBF9, 0xFFEFF5F4, 0xFFE9EFEE, 0xFFE3E9E8, 0xFFDDE4E3),
        dark = ChatPalette(0xFF86D4D1, 0xFF003736, 0xFF00504F, 0xFFA2F0EE, 0xFF304C4B, 0xFFCAE8E7, 0xFF0E1514, 0xFF161D1C, 0xFF1A2120, 0xFF252B2B, 0xFF2F3636),
    ),
    Violet(
        "Violet",
        light = ChatPalette(0xFF6850A0, 0xFFFFFFFF, 0xFFE9DDFF, 0xFF230259, 0xFFE9DDFF, 0xFF1F1730, 0xFFFEF7FF, 0xFFF8F2FA, 0xFFF2ECF4, 0xFFECE6EE, 0xFFE6E0E9),
        dark = ChatPalette(0xFFD0BCFF, 0xFF38206E, 0xFF4F3886, 0xFFE9DDFF, 0xFF4B435D, 0xFFE9DDFF, 0xFF141218, 0xFF1D1B20, 0xFF211F24, 0xFF2B292F, 0xFF36343A),
    ),
    Graphite(
        "Graphite",
        light = ChatPalette(0xFF5D5E63, 0xFFFFFFFF, 0xFFE3E2E7, 0xFF1A1B1F, 0xFFE4E2E4, 0xFF1B1B1D, 0xFFFCF8FA, 0xFFF6F3F4, 0xFFF0EDEE, 0xFFEAE7E9, 0xFFE4E2E3),
        dark = ChatPalette(0xFFC6C6CB, 0xFF2F3035, 0xFF45474B, 0xFFE3E2E7, 0xFF474648, 0xFFE4E2E4, 0xFF131315, 0xFF1B1B1D, 0xFF1F1F21, 0xFF2A2A2B, 0xFF353436),
    ),
    ;

    /** This theme's colours on top of [base], light or dark like it. */
    fun over(base: ColorScheme): ColorScheme = (if (base.surface.luminance() < 0.5f) dark else light)?.over(base) ?: base

    companion object {
        fun of(name: String?): ChatTheme = entries.firstOrNull { it.name == name } ?: Default
    }
}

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

internal const val CHAT_THEME_SHEET_TAG = "chatThemeSheet"

/** Conversation ⋮ → Chat theme: the themes as swatches; tapping one recolours the conversation behind at once. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatThemeSheet(selected: ChatTheme, onSelect: (ChatTheme) -> Unit, onDismiss: () -> Unit) {
    // No dimming: the conversation behind the sheet is the preview.
    ModalBottomSheet(onDismissRequest = onDismiss, scrimColor = Color.Transparent, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        ChatThemePicker(selected, onSelect)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatThemePicker(selected: ChatTheme, onSelect: (ChatTheme) -> Unit) {
    val colors = MaterialTheme.colorScheme
    // Swatches show each theme over the app's own palette, not over the theme now in use.
    val base = if (colors.surface.luminance() < 0.5f) GoogleDarkColors else GoogleLightColors
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp).testTag(CHAT_THEME_SHEET_TAG)) {
        Text("Chat theme", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        Text(
            "Only you see the colors you pick.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 16.dp),
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            maxItemsInEachRow = 4,
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ChatTheme.entries.forEach { theme -> ThemeSwatch(theme.label, theme.over(base), theme == selected) { onSelect(theme) } }
        }
    }
}

/** A theme as a tiny conversation: an incoming and an own bubble on its background. */
@Composable
private fun ThemeSwatch(label: String, palette: ColorScheme, selected: Boolean, onClick: () -> Unit) {
    val ring by animateDpAsState(if (selected) 3.dp else 0.dp, SendMotion.spatialFast(), label = "swatchRing")
    Column(
        Modifier.clip(MaterialTheme.shapes.large).selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            modifier = Modifier.size(68.dp).then(if (ring > 0.dp) Modifier.border(ring, palette.primary, CircleShape) else Modifier),
            shape = CircleShape,
            color = palette.surface,
            border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                Box(Modifier.size(width = 26.dp, height = 12.dp).background(palette.surfaceContainerHighest, CircleShape))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Box(Modifier.size(width = 28.dp, height = 16.dp).background(palette.primary, CircleShape), contentAlignment = Alignment.Center) {
                        if (selected) Icon(Icons.Filled.Check, contentDescription = null, tint = palette.onPrimary, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
        Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp).widthIn(min = 68.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}
