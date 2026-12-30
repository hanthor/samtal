package dev.send.matrix

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

/** "10:00 PM", or "22:00" where the phone shows 24 hours. */
internal fun minuteLabel(context: Context, minute: Int): String {
    val locale = Locale.getDefault()
    val pattern = DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(context)) "Hm" else "hm")
    return LocalTime.of(minute / 60, minute % 60).format(DateTimeFormatter.ofPattern(pattern, locale))
}

internal fun quietHoursSummary(context: Context, quiet: QuietHours): String = when {
    !quiet.enabled -> str(R.string.off)
    quiet.days.isEmpty() -> str(R.string.no_days_chosen)
    else -> {
        val times = "${minuteLabel(context, quiet.startMinute)} – ${minuteLabel(context, quiet.endMinute)}"
        if (quiet.days.size == DayOfWeek.entries.size) times else "$times · ${dayNames(quiet.days, Locale.getDefault())}"
    }
}

/** The week in the order of the phone's language: Sunday comes first in some. */
private fun week(locale: Locale): List<DayOfWeek> = WeekFields.of(locale).firstDayOfWeek.let { first -> List(7) { first.plus(it.toLong()) } }

private fun dayNames(days: Set<DayOfWeek>, locale: Locale) = week(locale).filter { it in days }.joinToString { it.getDisplayName(TextStyle.SHORT, locale) }

/** [accountId]'s quiet hours among the settings. */
@Composable
internal fun QuietHoursRow(accountId: String, onClick: () -> Unit) {
    val context = LocalContext.current
    val schedules by remember { QuietHoursStore.get(context) }.schedules.collectAsState()
    SettingsRow(str(R.string.quiet_hours), quietHoursSummary(context, schedules[accountId] ?: QuietHours()), icon = Icons.Outlined.Bedtime, onClick = onClick)
}

/** Settings → Quiet hours, for [accountId]. */
@Composable
internal fun QuietHoursPage(accountId: String, conversations: List<MatrixRoom>, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { QuietHoursStore.get(context) }
    val schedules by store.schedules.collectAsState()
    QuietHoursPage(schedules[accountId] ?: QuietHours(), conversations, onChange = { store.set(accountId, it) }, onBack = onBack)
}

@Composable
internal fun QuietHoursPage(quiet: QuietHours, conversations: List<MatrixRoom>, onChange: (QuietHours) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var choosingAllowed by rememberSaveable { mutableStateOf(false) }
    var settingStart by rememberSaveable { mutableStateOf(false) }
    var settingEnd by rememberSaveable { mutableStateOf(false) }
    if (choosingAllowed) {
        StillAlertPage(quiet, conversations, onChange, onBack = { choosingAllowed = false })
        return
    }
    SettingsPage(str(R.string.quiet_hours), onBack) {
        AccountHeading(Modifier.padding(top = 8.dp, bottom = 12.dp))
        SettingsGroup(Modifier.padding(top = 4.dp)) {
            row { SettingsSwitchRow(str(R.string.use_quiet_hours), quiet.enabled, { onChange(quiet.copy(enabled = it)) }) }
        }
        Text(
            str(R.string.messages_still_arrive_and_show_without_a),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 28.dp),
        )
        if (quiet.enabled) {
            SettingsGroup {
                row { SettingsRow(str(R.string.from_3), minuteLabel(context, quiet.startMinute), onClick = { settingStart = true }) }
                row {
                    val end = minuteLabel(context, quiet.endMinute)
                    SettingsRow(str(R.string.to_3), if (quiet.endMinute <= quiet.startMinute) str(R.string.the_next_day, end) else end, onClick = { settingEnd = true })
                }
                row { StartDays(quiet.days) { onChange(quiet.copy(days = it)) } }
            }
            SettingsGroup {
                row { SettingsRow(str(R.string.still_alert), allowedSummary(quiet, conversations), onClick = { choosingAllowed = true }) }
                row { SettingsSwitchRow(str(R.string.calls_still_ring), quiet.callsRing, { onChange(quiet.copy(callsRing = it)) }, summary = if (quiet.callsRing) null else str(R.string.only_for_those_who_still_alert)) }
            }
        }
    }
    if (settingStart) ClockDialog(str(R.string.from_3), quiet.startMinute, onDismiss = { settingStart = false }) { settingStart = false; onChange(quiet.copy(startMinute = it)) }
    if (settingEnd) ClockDialog(str(R.string.to_3), quiet.endMinute, onDismiss = { settingEnd = false }) { settingEnd = false; onChange(quiet.copy(endMinute = it)) }
}

@Composable
private fun StartDays(days: Set<DayOfWeek>, onChange: (Set<DayOfWeek>) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(str(R.string.starts_on), style = MaterialTheme.typography.bodyLarge)
        if (days.isEmpty()) Text(str(R.string.choose_at_least_one_day), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            week(locale).forEach { day ->
                val name = day.getDisplayName(TextStyle.FULL, locale)
                FilterChip(
                    selected = day in days,
                    onClick = { onChange(if (day in days) days - day else days + day) },
                    label = { Text(day.getDisplayName(TextStyle.SHORT, locale), Modifier.semantics { contentDescription = name }) },
                    shape = CircleShape,
                )
            }
        }
    }
}

/** What a conversation is chosen by: its person, whose rooms are one entry, or else itself. */
private val MatrixRoom.alertKey get() = dmUserId ?: id

/** The rooms of [key], by their own ID: a chat allowed as a group stays allowed when it turns out to have a person. */
private fun List<MatrixRoom>.roomsOf(key: String): Set<String> = filter { it.alertKey == key }.mapTo(HashSet()) { it.id }

private fun MatrixRoom.stillAlerts(quiet: QuietHours, all: List<MatrixRoom>) =
    dmUserId in quiet.allowedPeople || all.roomsOf(alertKey).any { it in quiet.allowedRooms }

private fun allowedSummary(quiet: QuietHours, conversations: List<MatrixRoom>): String {
    val keys = conversations.associate { it.id to it.alertKey }
    val count = (quiet.allowedPeople + quiet.allowedRooms.map { keys[it] ?: it }).size
    val names = conversations.filter { it.stillAlerts(quiet, conversations) }.distinctBy { it.alertKey }.map { it.name }
    return when {
        count == 0 -> str(R.string.nobody)
        names.isEmpty() -> plural(R.plurals.chosen, count)
        count <= 3 && names.size == count -> names.joinToString()
        else -> plural(R.plurals.and_more, count - 1, names.first())
    }
}

/** Whom quiet hours let through: people wherever they write, and groups. */
@Composable
private fun StillAlertPage(quiet: QuietHours, conversations: List<MatrixRoom>, onChange: (QuietHours) -> Unit, onBack: () -> Unit) {
    val leaving = rememberPredictiveBack(onBack = onBack)
    // Those chosen come first, but don't move while choosing.
    val rows = remember(conversations) { conversations.distinctBy { it.alertKey }.sortedByDescending { it.stillAlerts(quiet, conversations) } }
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = { ListScreenTopBar(str(R.string.still_alert), onBack) },
    ) { padding ->
        ContentSheet(padding) {
            LazyColumn(contentPadding = sheetContentPadding(padding)) {
                item(key = "about") {
                    Text(
                        if (rows.isEmpty()) str(R.string.you_have_no_conversations_yet) else str(R.string.people_alert_you_in_every_conversation_groups),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                items(rows, key = { it.id }) { room ->
                    val chosen = room.stillAlerts(quiet, conversations)
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp)
                            .toggleable(value = chosen, role = Role.Checkbox) { on ->
                                onChange(
                                    when {
                                        // Both ways it may have been saved.
                                        !on -> quiet.copy(allowedPeople = quiet.allowedPeople - setOfNotNull(room.dmUserId), allowedRooms = quiet.allowedRooms - conversations.roomsOf(room.alertKey))
                                        room.dmUserId != null -> quiet.copy(allowedPeople = quiet.allowedPeople + room.dmUserId)
                                        else -> quiet.copy(allowedRooms = quiet.allowedRooms + room.id)
                                    },
                                )
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(room.name, 40.dp, room.avatarUrl)
                        Text(room.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 16.dp))
                        Checkbox(checked = chosen, onCheckedChange = null)
                    }
                }
            }
        }
    }
}

/** A time of day on a clock face, or typed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClockDialog(title: String, minute: Int, onDismiss: () -> Unit, onSet: (Int) -> Unit) {
    val time = rememberTimePickerState(initialHour = minute / 60, initialMinute = minute % 60, is24Hour = DateFormat.is24HourFormat(LocalContext.current))
    var typing by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { if (typing) TimeInput(time) else TimePicker(time) } },
        confirmButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { typing = !typing }) {
                    Icon(if (typing) Icons.Outlined.Schedule else Icons.Outlined.Keyboard, contentDescription = if (typing) str(R.string.use_the_clock) else str(R.string.type_the_time))
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { onSet(time.hour * 60 + time.minute) }) { Text(str(R.string.set)) }
            }
        },
    )
}
