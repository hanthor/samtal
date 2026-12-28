package dev.send.matrix

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import org.json.JSONObject

/** What was chosen for a snooze: until when, and whether new messages leave it alone. */
internal data class SnoozeFor(val untilMillis: Long, val keep: Boolean = false)

/**
 * A conversation out of the list until later, as Gmail snoozes mail. Kept in the account data beside its chat theme,
 * so every device with Send hides it and brings it back. ("Mute for…" is the other one: quiet, but in the list.)
 */
data class Snooze(
    val untilMillis: Long,
    /** The newest message when it was snoozed, in the homeserver's time: a later one brings it back early. */
    val lastMessageMillis: Long,
    /** Stays away until its time, whatever arrives; its messages don't notify. */
    val keep: Boolean = false,
    /** A device has marked it unread again; the others don't repeat that. */
    val returned: Boolean = false,
) {
    fun endedEarly(newestMessageMillis: Long?): Boolean = !keep && newestMessageMillis != null && newestMessageMillis > lastMessageMillis

    fun hides(newestMessageMillis: Long?, nowMillis: Long): Boolean = nowMillis < untilMillis && !endedEarly(newestMessageMillis)

    fun holdsBackAt(nowMillis: Long): Boolean = keep && nowMillis < untilMillis

    /** Once it is over it is remembered a little longer, for its place at the top of the list. */
    fun keptAt(nowMillis: Long): Boolean = nowMillis < untilMillis + SNOOZE_REMEMBERED_MS

    fun writeTo(entry: JSONObject) {
        entry.put("hidden_until", untilMillis).put("hidden_after", lastMessageMillis)
        if (keep) entry.put("hidden_keep", true)
        if (returned) entry.put("hidden_returned", true)
    }
}

private const val SNOOZE_REMEMBERED_MS = 7 * DateUtils.DAY_IN_MILLIS

internal fun parseSnooze(entry: JSONObject, nowMillis: Long): Snooze? =
    entry.optLong("hidden_until", 0L).takeIf { it > 0 }?.let {
        Snooze(it, entry.optLong("hidden_after", 0L), entry.optBoolean("hidden_keep"), entry.optBoolean("hidden_returned"))
    }?.takeIf { it.keptAt(nowMillis) }

/** The snooze of [room] that [choice] asks for. */
internal fun snoozeOf(room: MatrixRoom?, choice: SnoozeFor, nowMillis: Long = System.currentTimeMillis()): Snooze {
    val newest = room?.lastTimestampMillis ?: nowMillis
    // The homeserver will give a message that is still being sent a slightly later time than this phone did.
    return Snooze(choice.untilMillis, if (room?.lastMessageSending == true) newest + OWN_MESSAGE_LEEWAY_MS else newest, choice.keep)
}

private const val OWN_MESSAGE_LEEWAY_MS = 10_000L

/**
 * Leaves out the snoozes that a new message has ended. Only the snoozed conversations' times are looked up,
 * however many conversations there are, and [settings] itself comes back where none has ended.
 */
internal fun withoutEndedSnoozes(settings: Map<String, ChatSettings>, rooms: List<MatrixRoom>): Map<String, ChatSettings> {
    val snoozed = settings.filterValues { it.snooze != null }.keys
    if (snoozed.isEmpty()) return settings
    val newest = HashMap<String, Long?>(snoozed.size)
    for (room in rooms) if (room.id in snoozed) newest[room.id] = room.lastTimestampMillis
    var ended: MutableMap<String, ChatSettings>? = null
    for ((id, chat) in settings) {
        if (chat.snooze?.endedEarly(newest[id]) == true) {
            if (ended == null) ended = LinkedHashMap(settings)
            ended[id] = chat.copy(snooze = null)
        }
    }
    return ended ?: settings
}

/**
 * The list as [settings] have it: snoozed conversations are marked, and one whose time has come stands where a message
 * of that time would put it, above everything older.
 */
internal fun withSnoozes(rooms: List<MatrixRoom>, settings: Map<String, ChatSettings>, nowMillis: Long = System.currentTimeMillis()): List<MatrixRoom> {
    if (settings.values.none { it.snooze != null }) return rooms
    val back = mutableListOf<Pair<Long, MatrixRoom>>()
    val list = mutableListOf<MatrixRoom>()
    for (room in rooms) {
        val snooze = settings[room.id]?.snooze
        val newest = room.lastTimestampMillis
        when {
            snooze == null || snooze.endedEarly(newest) -> list += room
            snooze.hides(newest, nowMillis) -> list += room.copy(snoozedUntilMillis = snooze.untilMillis)
            (newest ?: 0L) < snooze.untilMillis -> back += snooze.untilMillis to room
            else -> list += room
        }
    }
    for ((at, room) in back.sortedBy { it.first }) {
        // Not simply above the first older one: a message still being sent stands first, whatever its time.
        list.add(list.indexOfLast { (it.lastTimestampMillis ?: 0L) >= at } + 1, room)
    }
    return list
}

/** The Snoozed screen's list: whichever comes back first is first. */
internal fun snoozedConversations(rooms: List<MatrixRoom>, blockedUserIds: Set<String>, trashedRoomIds: Set<String>): List<MatrixRoom> =
    inboxConversations(rooms, blockedUserIds, trashedRoomIds, withSnoozed = true).filter { it.snoozedUntilMillis != null }.sortedBy { it.snoozedUntilMillis }

/** One of the times offered, in the phone's time zone. */
internal data class SnoozeOption(val label: String, val at: ZonedDateTime)

/**
 * Gmail's times: later today, tomorrow morning, the weekend and next week, each only while it says something the ones
 * before it don't. Before dawn "tomorrow" is a day away, so this morning is offered too.
 */
internal fun snoozeOptions(now: ZonedDateTime = ZonedDateTime.now()): List<SnoozeOption> {
    val today = now.toLocalDate()
    // A time that the clocks skip that day moves to the first one after it.
    fun at(day: LocalDate, hour: Int) = ZonedDateTime.of(day, LocalTime.of(hour, 0), now.zone)
    val evening = when {
        now.hour < 17 -> at(today, 18)
        now.hour < 20 -> at(today, 21)
        else -> null
    }
    return listOfNotNull(
        SnoozeOption(str(R.string.this_morning), at(today, MORNING)).takeIf { now.hour < 5 },
        evening?.let { SnoozeOption(str(R.string.later_today), it) },
        SnoozeOption(str(R.string.tomorrow), at(today.plusDays(1), MORNING)),
        SnoozeOption(str(R.string.this_weekend), at(today.with(TemporalAdjusters.next(DayOfWeek.SATURDAY)), MORNING)).takeIf { today.dayOfWeek < DayOfWeek.FRIDAY },
        SnoozeOption(str(R.string.next_week), at(today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)), MORNING)).takeIf { today.dayOfWeek != DayOfWeek.SUNDAY },
    )
}

private const val MORNING = 8

/** "tomorrow, 8:00 AM", to follow "until". */
internal fun snoozeTime(context: Context, untilMillis: Long): String {
    val label = scheduleLabel(context, untilMillis)
    return if (label.startsWith(str(R.string.today)) || label.startsWith(str(R.string.tomorrow))) label.replaceFirstChar { it.lowercase() } else label
}

/** Asks until when to snooze [count] conversations, with the times and pickers of Schedule send. */
@Composable
internal fun SnoozeSheet(count: Int, onPick: (SnoozeFor) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var comesBack by rememberSaveable { mutableStateOf(true) }
    val options = remember {
        val now = ZonedDateTime.now()
        snoozeOptions(now).map { option ->
            val at = option.at.toInstant().toEpochMilli()
            val farther = option.at.toLocalDate() > now.toLocalDate().plusDays(1)
            val time = DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_TIME or if (farther) DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY else 0)
            ScheduleOption("${option.label}, $time", at)
        }
    }
    ScheduleSendSheet(
        onPick = { at -> onPick(SnoozeFor(at, keep = !comesBack)) },
        onDismiss = onDismiss,
        title = if (count == 1) str(R.string.snooze_until) else plural(R.plurals.snooze_conversations_until, count),
        confirm = str(R.string.snooze),
        options = options,
        footer = {
            Box(Modifier.padding(horizontal = 8.dp)) {
                SettingsSwitchRow(str(R.string.bring_it_back_early_for_a_new), comesBack, { comesBack = it }, summary = if (comesBack) null else str(R.string.new_messages_wont_notify_you_until_then))
            }
        },
    )
}

/** Account menu → Snoozed: what is out of the list, and when it comes back. */
@Composable
internal fun SnoozedScreen(
    rooms: List<MatrixRoom>,
    mutedRoomIds: Set<String>,
    /** Null brings the conversation back now. */
    snooze: (room: MatrixRoom, choice: SnoozeFor?) -> Unit,
    onOpen: (MatrixRoom) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val leaving = rememberPredictiveBack(onBack = onBack)
    var changing by remember { mutableStateOf<MatrixRoom?>(null) }
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = { ListScreenTopBar(str(R.string.snoozed), onBack) },
    ) { padding ->
        ContentSheet(padding) {
            LazyColumn(contentPadding = sheetContentPadding(padding)) {
                if (rooms.isEmpty()) {
                    item(key = "empty") {
                        Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) { EmptyListText(str(R.string.conversations_you_snooze_wait_here_until_their)) }
                    }
                }
                items(rooms, key = { it.id }) { room ->
                    Column(sendItemPlacement()) {
                        // The line below says that it is snoozed.
                        ConversationRow(room = room.copy(snoozedUntilMillis = null), muted = room.allIn(mutedRoomIds), onClick = { onOpen(room) })
                        FlowRow(
                            Modifier.fillMaxWidth().padding(start = 84.dp, end = 12.dp, bottom = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                str(R.string.until, snoozeTime(context, room.snoozedUntilMillis ?: 0L)),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            FlowRow {
                                TextButton(onClick = { changing = room }) { Text(str(R.string.change)) }
                                TextButton(onClick = { snooze(room, null) }) { Text(str(R.string.unsnooze)) }
                            }
                        }
                    }
                }
            }
        }
    }
    changing?.let { room -> SnoozeSheet(1, onPick = { changing = null; snooze(room, it) }, onDismiss = { changing = null }) }
}
