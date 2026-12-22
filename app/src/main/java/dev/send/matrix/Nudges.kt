package dev.send.matrix

import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A question left open for days, brought up on its row in the list, as Messages and Gmail do. */
data class Nudge(val kind: Kind, val days: Int) {
    enum class Kind { Reply, FollowUp }

    val text: String get() = when (kind) {
        Kind.Reply -> "Received $days days ago. Reply?"
        Kind.FollowUp -> "Sent $days days ago. Follow up?"
    }
}

/** Which nudges to show, and the newest message each conversation's nudge was last dismissed for. */
data class NudgeSettings(val reply: Boolean = true, val followUp: Boolean = true, val dismissed: Map<String, Long> = emptyMap())

private const val NUDGE_FROM_DAYS = 3L
/** After two weeks a question has settled itself. */
private const val NUDGE_TO_DAYS = 14L
private const val MAX_NUDGES = 3

private val link = Regex("""\S+://\S+""")
private const val QUESTION_MARKS = "?？؟"

/** A link's question mark isn't a question, nor is a mark without a word. */
internal fun asksSomething(text: String): Boolean = link.replace(text, " ").let { words -> words.any { it in QUESTION_MARKS } && words.any(Char::isLetterOrDigit) }

/** The nudge for [room] on [today], from what the list already knows: a chat of two whose last message is a question. */
internal fun nudgeFor(room: MatrixRoom, settings: NudgeSettings, today: LocalDate, zone: ZoneId): Nudge? {
    val at = room.lastTimestampMillis ?: return null
    if (!room.encrypted || !room.direct || room.dmUserId == null || room.archived || room.snoozedUntilMillis != null || room.callActive) return null
    // Unread, it stands out already; not sent, the row says so.
    if (room.isUnread || room.lastMessageFailed) return null
    if (at <= (settings.dismissed[room.id] ?: Long.MIN_VALUE)) return null
    val kind = if (room.lastMessageOwn) Nudge.Kind.FollowUp else Nudge.Kind.Reply
    if (!(if (kind == Nudge.Kind.Reply) settings.reply else settings.followUp)) return null
    val days = ChronoUnit.DAYS.between(Instant.ofEpochMilli(at).atZone(zone).toLocalDate(), today)
    if (days !in NUDGE_FROM_DAYS..NUDGE_TO_DAYS || !asksSomething(room.lastMessage.orEmpty())) return null
    return Nudge(kind, days.toInt())
}

/** The list with its few newest nudges, raised to the top; [skip] are conversations that are muted, gone or taken care of. */
internal fun withNudges(rooms: List<MatrixRoom>, settings: NudgeSettings, skip: Set<String>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<MatrixRoom> {
    val nudged = rooms.filter { it.id !in skip }
        .mapNotNull { room -> nudgeFor(room, settings, today, zone)?.let { room.copy(nudge = it) } }
        .sortedByDescending { it.lastTimestampMillis }
        .take(MAX_NUDGES)
    if (nudged.isEmpty()) return rooms
    val ids = nudged.map { it.id }.toSet()
    return nudged + rooms.filter { it.id !in ids }
}

/** Nudge settings and dismissals, on this phone only. */
internal class NudgeStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("nudges", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(
        NudgeSettings(
            prefs.getBoolean(REPLY, true),
            prefs.getBoolean(FOLLOW_UP, true),
            prefs.all.mapNotNull { (key, at) -> if (key.startsWith(DISMISSED) && at is Long) key.removePrefix(DISMISSED) to at else null }.toMap(),
        ),
    )
    val settings: StateFlow<NudgeSettings> = _settings.asStateFlow()

    fun setKinds(reply: Boolean, followUp: Boolean) = synchronized(this) {
        _settings.value = _settings.value.copy(reply = reply, followUp = followUp)
        prefs.edit().putBoolean(REPLY, reply).putBoolean(FOLLOW_UP, followUp).apply()
    }

    /** No more nudges about [room]'s newest message; a later one may bring a new nudge. */
    fun dismiss(room: MatrixRoom) = synchronized(this) {
        val at = room.lastTimestampMillis ?: return
        _settings.value = _settings.value.run { copy(dismissed = dismissed + (room.id to at)) }
        prefs.edit().putLong(DISMISSED + room.id, at).apply()
    }

    /** Sign-out: the switches stay, as the phone's other settings do. */
    fun clearDismissed() = synchronized(this) {
        val edit = prefs.edit()
        _settings.value.dismissed.keys.forEach { edit.remove(DISMISSED + it) }
        edit.apply()
        _settings.value = _settings.value.copy(dismissed = emptyMap())
    }

    companion object {
        private const val REPLY = "reply"
        private const val FOLLOW_UP = "follow_up"
        private const val DISMISSED = "dismissed:"
        @Volatile private var instance: NudgeStore? = null

        fun get(context: Context): NudgeStore = instance ?: synchronized(this) {
            instance ?: open(context).also { instance = it }
        }

        /** As a new start of Send reads it. */
        internal fun open(context: Context) = NudgeStore(context.applicationContext)
    }
}

/** Today, also once midnight has passed with Send open. */
@Composable
internal fun rememberToday(): LocalDate {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(LocalDate.now(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = LocalDate.now()
                delay(60_000)
            }
        }
    }.value
}

internal fun nudgeSummary(settings: NudgeSettings): String = when {
    settings.reply && settings.followUp -> "Replies and follow-ups"
    settings.reply -> "Replies"
    settings.followUp -> "Follow-ups"
    else -> "Off"
}

/** Settings → Nudges. */
@Composable
internal fun NudgesPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { NudgeStore.get(context) }
    val settings by store.settings.collectAsState()
    SettingsPage("Nudges", onBack) {
        SettingsGroup(Modifier.padding(top = 4.dp)) {
            row { SettingsSwitchRow("Suggest messages to reply to", settings.reply, { store.setKinds(it, settings.followUp) }, summary = "Questions you haven't answered") }
            row { SettingsSwitchRow("Suggest messages to follow up on", settings.followUp, { store.setKinds(settings.reply, it) }, summary = "Questions you haven't had an answer to") }
        }
        Text(
            "After three days, a question in a chat of two comes back to the top of your conversations. Send finds them on this phone.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 28.dp),
        )
    }
}
