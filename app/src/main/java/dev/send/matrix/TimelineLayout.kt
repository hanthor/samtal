package dev.send.matrix

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The local calendar day of a message; the timeline has a header wherever it changes. */
internal fun messageDay(timestampMillis: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
    Instant.ofEpochMilli(timestampMillis).atZone(zone).toLocalDate()

/**
 * Whether two neighbouring messages share a bubble cluster: same person, same day, and neither is a call row (those
 * stand alone). [firstUnreadId] starts a new cluster, because the "Unread" line sits above it.
 */
internal fun sameCluster(older: MatrixMessage?, newer: MatrixMessage?, firstUnreadId: String? = null, zone: ZoneId = ZoneId.systemDefault()): Boolean {
    if (older == null || newer == null || older.call != null || newer.call != null) return false
    if (older.own != newer.own || (!older.own && older.sender != newer.sender)) return false
    if (newer.id == firstUnreadId) return false
    return messageDay(older.timestampMillis, zone) == messageDay(newer.timestampMillis, zone)
}

/**
 * The oldest of the [unread] messages waiting when the conversation was opened, or null while there is none or it
 * isn't loaded yet. [messages] are oldest first; own messages never count as unread.
 */
internal fun firstUnreadId(messages: List<MatrixMessage>, unread: Int): String? {
    if (unread <= 0) return null
    val incoming = messages.filter { !it.own }
    return incoming.getOrNull(incoming.size - unread)?.id
}

/** What a group shows for someone: their display name, else the local part of their Matrix ID. */
internal fun senderLabel(message: MatrixMessage): String =
    message.senderName?.takeIf { it.isNotBlank() } ?: message.sender.removePrefix("@").substringBefore(':')

/** Messages' line above the first message that was unread when the conversation opened. */
@Composable
internal fun UnreadDivider(modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.primary
    Row(modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = color)
        Text("Unread", style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.padding(horizontal = 4.dp))
        HorizontalDivider(Modifier.weight(1f), color = color)
    }
}

/** Messages' red line under a message that couldn't be sent; tapping it offers to send it again or delete it. */
@Composable
internal fun NotSentLabel(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.error
    val style = MaterialTheme.typography.bodySmall
    Row(
        modifier.clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(Icons.Filled.Error, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
        Text("Not sent.", style = style, color = color)
        Text("Check options", style = style, color = color, textDecoration = TextDecoration.Underline)
    }
}

@Composable
internal fun NotSentDialog(onResend: (() -> Unit)?, onDelete: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Message not sent") },
        text = { Text("Check your connection, then send it again. Deleting it removes it from this device; nobody has received it.") },
        confirmButton = { if (onResend != null) TextButton(onClick = onResend) { Text("Send again") } },
        dismissButton = { TextButton(onClick = onDelete) { Text("Delete") } },
    )
}
