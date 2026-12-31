package dev.send.matrix

import android.content.Context
import android.content.SharedPreferences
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
import kotlinx.coroutines.flow.update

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
    if (!room.direct || room.dmUserId == null || room.archived || room.snoozedUntilMillis != null || room.callActive) return null
    // Unread, it stands out already; not sent, the row says so.
    if (room.isUnread || room.lastMessageFailed) return null
    if (at <= (settings.dismissed[room.id] ?: Long.MIN_VALUE)) return null
    val kind = if (room.lastMessageOwn) Nudge.Kind.FollowUp else Nudge.Kind.Reply
    if (!(if (kind == Nudge.Kind.Reply) settings.reply else settings.followUp)) return null
    val days = ChronoUnit.DAYS.between(Instant.ofEpochMilli(at).atZone(zone).toLocalDate(), today)
    if (days !in NUDGE_FROM_DAYS..NUDGE_TO_DAYS || !asksSomething(room.lastMessage.orEmpty())) return null
    return Nudge(kind, days.toInt())
}

/**
 * The dismissals that can still hold a nudge back on [today]. A dismissal only ever suppresses a message no
 * newer than itself, and no message older than [NUDGE_TO_DAYS] days is nudged about, so one from before that
 * window can never change anything again — keeping it only grew the preferences file, which Android rewrites
 * whole on every dismissal, without bound. A dismissal dated ahead (a sender's clock) is kept: its message
 * has yet to enter the window.
 */
internal fun prunedDismissed(dismissed: Map<String, Long>, today: LocalDate, zone: ZoneId): Map<String, Long> {
    val from = today.minusDays(NUDGE_TO_DAYS).atStartOfDay(zone).toInstant().toEpochMilli()
    return dismissed.filterValues { it >= from }
}

/** The list with its few newest nudges, raised to the top; [skip] are conversations that are muted, gone or taken care of. */
internal fun withNudges(rooms: List<MatrixRoom>, settings: NudgeSettings, skip: Set<String>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<MatrixRoom> {
    if (!settings.reply && !settings.followUp) return rooms
    // A nudge is about a message of 3 to 14 calendar days ago; outside that window no day need be worked out
    // for a conversation at all, which is nearly all of them on every publish.
    val from = today.minusDays(NUDGE_TO_DAYS).atStartOfDay(zone).toInstant().toEpochMilli()
    val until = today.minusDays(NUDGE_FROM_DAYS - 1).atStartOfDay(zone).toInstant().toEpochMilli()
    val nudged = rooms.mapNotNull { room ->
        val at = room.lastTimestampMillis
        if (room.id in skip || at == null || at < from || at >= until) null
        else nudgeFor(room, settings, today, zone)?.let { room.copy(nudge = it) }
    }
        .sortedByDescending { it.lastTimestampMillis }
        .take(MAX_NUDGES)
    if (nudged.isEmpty()) return rooms
    val ids = nudged.map { it.id }.toSet()
    return nudged + rooms.filter { it.id !in ids }
}

/**
 * Nudge settings and dismissals, on this phone only. What was dismissed is each account's own; the switches are the
 * phone's, like the rest of Settings, and so that the list of all accounts goes by the same ones.
 */
internal class NudgeStore private constructor(context: AccountContext) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    /** The first account's file too, where they have always been. */
    private val switches = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(
        NudgeSettings(
            switches.getBoolean(REPLY, true),
            switches.getBoolean(FOLLOW_UP, true),
            // Dismissals past the nudge window ([prunedDismissed]) and any that aren't a time at all are
            // dropped from the file too, so it holds only what can still matter.
            prunedDismissed(
                prefs.all.mapNotNull { (key, at) -> if (key.startsWith(DISMISSED) && at is Long) key.removePrefix(DISMISSED) to at else null }.toMap(),
                LocalDate.now(), ZoneId.systemDefault(),
            ).also { kept ->
                val stale = prefs.all.keys.filter { it.startsWith(DISMISSED) && it.removePrefix(DISMISSED) !in kept }
                if (stale.isNotEmpty()) prefs.edit().apply { stale.forEach(::remove) }.apply()
            },
        ),
    )
    val settings: StateFlow<NudgeSettings> = _settings.asStateFlow()

    /** For every account. */
    fun setKinds(reply: Boolean, followUp: Boolean) {
        switches.edit().putBoolean(REPLY, reply).putBoolean(FOLLOW_UP, followUp).apply()
        (instances.made() + this).forEach { store -> store._settings.update { it.copy(reply = reply, followUp = followUp) } }
    }

    /** No more nudges about [room]'s newest message; a later one may bring a new nudge. */
    fun dismiss(room: MatrixRoom) = synchronized(this) {
        val at = room.lastTimestampMillis ?: return
        // Pruned as it grows, so a long-lived store that is never reopened stays bounded too.
        val kept = prunedDismissed(_settings.value.dismissed + (room.id to at), LocalDate.now(), ZoneId.systemDefault())
        val stale = _settings.value.dismissed.keys - kept.keys
        _settings.update { it.copy(dismissed = kept) }
        prefs.edit().apply {
            if (room.id in kept) putLong(DISMISSED + room.id, at)
            stale.forEach { remove(DISMISSED + it) }
        }.apply()
    }

    /** Sign-out: the switches stay, as the phone's other settings do. */
    fun clearDismissed() = synchronized(this) {
        prefs.edit().removeDismissed(prefs).apply()
        _settings.update { it.copy(dismissed = emptyMap()) }
    }

    companion object {
        private const val PREFS = "nudges"
        private const val REPLY = "reply"
        private const val FOLLOW_UP = "follow_up"
        private const val DISMISSED = "dismissed:"
        private val instances = PerAccount(::NudgeStore)

        fun get(context: Context): NudgeStore = instances.get(context)

        /** As a new start of Send reads it. */
        internal fun open(context: Context) = NudgeStore(AccountContext.of(context))

        /** Deletes what the first account dismissed from the file it shares with the switches ([wipeAccount]). */
        internal fun wipeFirst(app: Context) {
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.edit().removeDismissed(prefs).commit()
        }

        private fun SharedPreferences.Editor.removeDismissed(prefs: SharedPreferences) = apply { prefs.all.keys.filter { it.startsWith(DISMISSED) }.forEach(::remove) }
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
    settings.reply && settings.followUp -> str(R.string.replies_and_follow_ups)
    settings.reply -> str(R.string.replies)
    settings.followUp -> str(R.string.follow_ups)
    else -> str(R.string.off)
}

/** Settings → Nudges. */
@Composable
internal fun NudgesPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { NudgeStore.get(context) }
    val settings by store.settings.collectAsState()
    SettingsPage(str(R.string.nudges), onBack, large = true) {
        SettingsGroup(Modifier.padding(top = 4.dp)) {
            row { SettingsSwitchRow(str(R.string.suggest_messages_to_reply_to), settings.reply, { store.setKinds(it, settings.followUp) }, summary = str(R.string.questions_you_havent_answered)) }
            row { SettingsSwitchRow(str(R.string.suggest_messages_to_follow_up_on), settings.followUp, { store.setKinds(settings.reply, it) }, summary = str(R.string.questions_you_havent_had_an_answer_to)) }
        }
        Text(
            str(R.string.after_three_days_a_question_in_a),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 28.dp),
        )
    }
}
