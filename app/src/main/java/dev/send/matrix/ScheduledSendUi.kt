package dev.send.matrix

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Brightness6
import androidx.compose.material.icons.outlined.Brightness4
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Calendar

/** What the user asked for on a scheduled message's sheet. */
sealed interface ScheduledAction {
    data object SendNow : ScheduledAction
    data object Delete : ScheduledAction
    /** Replace the text and time (Messages' "Update message"). */
    data class Update(val text: String, val sendAtMillis: Long) : ScheduledAction
}

/** A quick choice on the Schedule send sheet. */
internal data class ScheduleOption(val label: String, val sendAtMillis: Long)

/**
 * Messages' quick times: later today at 5 PM and tonight at 9 PM while they are still at least a few minutes
 * away, then tomorrow morning at 8 (times in the device's time zone).
 */
internal fun scheduleOptions(context: Context, nowMillis: Long = System.currentTimeMillis()): List<ScheduleOption> {
    fun at(dayOffset: Int, hour: Int): Long = Calendar.getInstance().apply {
        timeInMillis = nowMillis
        add(Calendar.DAY_OF_YEAR, dayOffset)
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val soonest = nowMillis + MIN_SCHEDULE_LEAD_MS
    fun option(day: String, at: Long) = ScheduleOption("$day, ${DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_TIME)}", at)
    return listOfNotNull(
        option(str(R.string.later_today), at(0, 17)).takeIf { it.sendAtMillis >= soonest },
        option(str(R.string.later_tonight), at(0, 21)).takeIf { it.sendAtMillis >= soonest },
        option(str(R.string.tomorrow), at(1, 8)),
    )
}

/** A schedule must be at least this far ahead. */
internal const val MIN_SCHEDULE_LEAD_MS = 60_000L

/** "Today, 6:00 PM", "Tomorrow, 8:00 AM", "Tuesday, 8:00 AM" within the week, otherwise "Oct 30, 8:00 AM". */
internal fun scheduleLabel(context: Context, sendAtMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
    val time = DateUtils.formatDateTime(context, sendAtMillis, DateUtils.FORMAT_SHOW_TIME)
    val dayDelta = dayNumber(sendAtMillis) - dayNumber(nowMillis)
    val day = when {
        dayDelta == 0L -> str(R.string.today)
        dayDelta == 1L -> str(R.string.tomorrow)
        dayDelta in 2..6 -> DateUtils.formatDateTime(context, sendAtMillis, DateUtils.FORMAT_SHOW_WEEKDAY)
        else -> DateUtils.formatDateTime(context, sendAtMillis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR)
    }
    return "$day, $time"
}

/** Counts on over New Year, so that January 1 is tomorrow on December 31. */
private fun dayNumber(millis: Long): Long = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()

/**
 * A sheet of quick times, or "Pick date and time" through the Material date and time pickers, for reminders and
 * snoozing. [onPick] gets the chosen time; a time less than a minute away is refused in place.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScheduleSendSheet(
    onPick: (sendAtMillis: Long) -> Unit,
    onDismiss: () -> Unit,
    title: String = str(R.string.schedule_send),
    confirm: String = str(R.string.schedule),
    options: List<ScheduleOption> = LocalContext.current.let { context -> remember { scheduleOptions(context) } },
    /** Below the times: something else to choose with them. */
    footer: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    var pickingDate by remember { mutableStateOf(false) }
    var tooSoon by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            options.forEach { option ->
                SheetRow(Icons.Outlined.Schedule, option.label) { onPick(option.sendAtMillis) }
            }
            SheetRow(Icons.Outlined.CalendarMonth, str(R.string.pick_date_and_time)) { pickingDate = true }
            if (tooSoon) {
                Text(
                    str(R.string.choose_a_time_at_least_a_minute),
                    color = colors.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                )
            }
            footer()
        }
    }
    if (pickingDate) PickDateAndTime(confirm, onPick, onTooSoon = { tooSoon = true }, onDone = { pickingDate = false })
}

/** "CST", or "GMT+1": the phone's time zone as it is named now. */
internal fun timeZoneName(zone: java.util.TimeZone = java.util.TimeZone.getDefault(), nowMillis: Long = System.currentTimeMillis()): String =
    zone.getDisplayName(zone.inDaylightTime(java.util.Date(nowMillis)), java.util.TimeZone.SHORT)

/** Messages' "Schedule send" dialog (long-press Send, or its attachment tile). */
@Composable
internal fun ScheduleSendDialog(
    onPick: (sendAtMillis: Long) -> Unit,
    onDismiss: () -> Unit,
    options: List<ScheduleOption> = LocalContext.current.let { context -> remember { scheduleOptions(context) } },
) {
    var pickingDate by remember { mutableStateOf(false) }
    var tooSoon by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(str(R.string.schedule_send_in_zone, timeZoneName())) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // Nothing is stored on the server: this phone has to send it.
                Text(str(R.string.schedule_send_note), modifier = Modifier.padding(bottom = 16.dp))
                options.forEach { option ->
                    val hour = remember(option) { Calendar.getInstance().apply { timeInMillis = option.sendAtMillis }.get(Calendar.HOUR_OF_DAY) }
                    val icon = when {
                        hour >= 20 -> Icons.Outlined.Brightness4
                        hour >= 12 -> Icons.Outlined.Brightness6
                        else -> Icons.Outlined.DarkMode
                    }
                    DialogRow(icon, option.label) { onPick(option.sendAtMillis) }
                }
                HorizontalDivider()
                DialogRow(Icons.Outlined.Event, str(R.string.pick_date_and_time)) { pickingDate = true }
                if (tooSoon) Text(str(R.string.choose_a_time_at_least_a_minute), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) } },
    )
    if (pickingDate) PickDateAndTime(str(R.string.schedule), onPick, onTooSoon = { tooSoon = true }, onDone = { pickingDate = false })
}

@Composable
private fun DialogRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null)
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** The day, then the time; [onDone] once either was dismissed or a time chosen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickDateAndTime(confirm: String, onPick: (Long) -> Unit, onTooSoon: () -> Unit, onDone: () -> Unit) {
    var pickedDay by remember { mutableStateOf<Long?>(null) }
    val day = pickedDay
    if (day == null) {
        val dateState = rememberDatePickerState(initialSelectedDateMillis = utcMidnightOfToday())
        DatePickerDialog(
            onDismissRequest = onDone,
            confirmButton = {
                TextButton(onClick = { pickedDay = dateState.selectedDateMillis }, enabled = dateState.selectedDateMillis != null) { Text(str(R.string.next)) }
            },
            dismissButton = { TextButton(onClick = onDone) { Text(str(R.string.cancel)) } },
        ) { DatePicker(state = dateState) }
    } else {
        val now = Calendar.getInstance()
        val timeState = rememberTimePickerState(initialHour = (now.get(Calendar.HOUR_OF_DAY) + 1) % 24, initialMinute = 0)
        AlertDialog(
            onDismissRequest = onDone,
            title = { Text(str(R.string.pick_a_time)) },
            text = { TimePicker(state = timeState) },
            confirmButton = {
                TextButton(onClick = {
                    val chosen = localDateTime(day, timeState.hour, timeState.minute)
                    onDone()
                    if (chosen < System.currentTimeMillis() + MIN_SCHEDULE_LEAD_MS) onTooSoon() else onPick(chosen)
                }) { Text(confirm) }
            },
            dismissButton = { TextButton(onClick = onDone) { Text(str(R.string.cancel)) } },
        )
    }
}

/** The date picker works in UTC days; today's date as that UTC midnight. */
private fun utcMidnightOfToday(): Long {
    val local = Calendar.getInstance()
    return Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
    }.timeInMillis
}

/** Combines a UTC-midnight day from the date picker with a local wall-clock time. */
private fun localDateTime(utcDayMillis: Long, hour: Int, minute: Int): Long {
    val utc = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcDayMillis }
    return Calendar.getInstance().apply {
        clear()
        set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH), hour, minute, 0)
    }.timeInMillis
}

/** The sheet on a scheduled message: Send now, Update message, Delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScheduledMessageSheet(message: ScheduledMessage, onAction: (ScheduledAction) -> Unit, onUpdate: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                if (message.failed) str(R.string.not_sent) else str(R.string.scheduled_for, scheduleLabel(context, message.sendAtMillis)),
                style = MaterialTheme.typography.titleMedium,
                color = if (message.failed) colors.error else colors.onSurface,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            SheetRow(Icons.AutoMirrored.Outlined.Send, str(R.string.send_now)) { onAction(ScheduledAction.SendNow) }
            SheetRow(Icons.Outlined.Edit, str(R.string.update_message), onUpdate)
            SheetRow(Icons.Outlined.Delete, str(R.string.delete)) { onAction(ScheduledAction.Delete) }
        }
    }
}

@Composable
private fun SheetRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        leadingContent = { Icon(icon, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/**
 * A scheduled message in the timeline: an outlined own-side bubble (nothing has been sent) with a clock line
 * saying when it goes — "Not sent" in red once every attempt failed. Tapping opens [ScheduledMessageSheet].
 */
@Composable
internal fun ScheduledBubble(message: ScheduledMessage, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val status = if (message.failed) str(R.string.not_sent) else str(R.string.scheduled_for, scheduleLabel(context, message.sendAtMillis))
    val described = listOfNotNull(
        message.attachments.takeIf { it.isNotEmpty() }?.let { files -> plural(R.plurals.attachments, files.size) },
        message.text.takeIf { it.isNotBlank() },
    ).joinToString(", ")
    Column(
        modifier.fillMaxWidth().clickable(onClickLabel = str(R.string.scheduled_message_options), onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .semantics(mergeDescendants = true) { contentDescription = str(R.string.scheduled_message, described, status) },
        horizontalAlignment = Alignment.End,
    ) {
        // Messages: the photos sit above the caption; files show as tiles with their name.
        if (message.attachments.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                message.attachments.take(3).forEach { attachment ->
                    StagedFileTile(attachment.asShared(), Modifier.size(if (message.attachments.size == 1) 150.dp else 88.dp))
                }
                if (message.attachments.size > 3) {
                    Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerHighest, modifier = Modifier.size(88.dp)) {
                        Text("+${message.attachments.size - 3}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(8.dp))
                    }
                }
            }
        }
        if (message.text.isNotBlank()) Surface(
            shape = bubbleShape(isFromMe = true, isFirstInGroup = true, isLastInGroup = true),
            color = colors.surface,
            contentColor = colors.onSurface,
            border = BorderStroke(1.dp, if (message.failed) colors.error else colors.primary),
            modifier = Modifier.widthIn(max = 280.dp),
        ) {
            Text(message.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
        Spacer(Modifier.height(2.dp))
        Row(Modifier.padding(end = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Schedule,
                contentDescription = null,
                tint = if (message.failed) colors.error else colors.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(status, style = MaterialTheme.typography.bodySmall, color = if (message.failed) colors.error else colors.onSurfaceVariant)
        }
    }
}
