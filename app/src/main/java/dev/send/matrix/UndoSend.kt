package dev.send.matrix

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Settings → Undo send: for how many seconds a message can be taken back; 0 sends at once. */
internal val UNDO_SEND_CHOICES = listOf(0, 5, 10, 30)

internal fun undoSendLabel(seconds: Int): String = if (seconds == 0) str(R.string.off) else plural(R.plurals.seconds, seconds)

/** Undo send in one conversation. */
internal class UndoSendActions(
    /** Messages waiting out their seconds, first to go first. */
    val held: List<ScheduledMessage>,
    /** Holds the message in place of sending it; null when Undo send is off. */
    val hold: ((HeldDraft) -> Unit)?,
    /** Takes a held message back; null when it is already on its way. */
    val undo: (id: String) -> HeldDraft?,
)

/** Whole seconds until [atMillis], rounded up, so that the last one shown is 1. */
internal fun secondsUntil(atMillis: Long, nowMillis: Long): Int = ((atMillis - nowMillis).coerceAtLeast(0L) + 999L).div(1_000L).toInt()

/** A message that hasn't been sent yet: what it says, how long it still waits, and Undo. */
@Composable
internal fun HeldBubble(message: ScheduledMessage, onUndo: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    var left by remember(message.id) { mutableIntStateOf(secondsUntil(message.sendAtMillis, System.currentTimeMillis())) }
    LaunchedEffect(message.id, message.sendAtMillis) {
        while (left > 0) {
            delay(200)
            left = secondsUntil(message.sendAtMillis, System.currentTimeMillis())
        }
    }
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalAlignment = Alignment.End) {
        if (message.attachments.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                message.attachments.take(3).forEach { StagedFileTile(it.asShared(), Modifier.size(88.dp)) }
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
            border = BorderStroke(1.dp, colors.primary),
            modifier = Modifier.widthIn(max = 280.dp),
        ) {
            // It stands outside the scrolling messages: a long one must leave room for them.
            Text(message.text, style = MaterialTheme.typography.bodyLarge, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (left > 0) str(R.string.sending_in_s, left) else str(R.string.sending),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                // Said once, not every second.
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = if (message.undoable) str(R.string.not_sent_yet_can_be_undone) else str(R.string.sending_2)
                },
            )
            if (message.undoable) TextButton(onClick = onUndo) { Text(str(R.string.undo)) } else androidx.compose.foundation.layout.Spacer(Modifier.size(16.dp, 48.dp))
        }
    }
}
