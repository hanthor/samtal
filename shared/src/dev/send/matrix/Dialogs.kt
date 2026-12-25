package dev.send.matrix

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Confirms blocking someone; for a DM it also offers (ticked, as in Messages) to report the conversation as spam. */
@Composable
internal fun BlockDialog(name: String, userId: String, canReport: Boolean, onConfirm: (reportSpam: Boolean) -> Unit, onDismiss: () -> Unit) {
    var report by remember { mutableStateOf(canReport) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(str(R.string.block, name)) },
        text = {
            Column {
                Text(
                    str(R.string.you_wont_receive_calls_or_messages_from, userId),
                )
                if (canReport) Row(
                    Modifier.fillMaxWidth().padding(top = 16.dp).toggleable(value = report, role = Role.Checkbox, onValueChange = { report = it }),
                ) {
                    Checkbox(checked = report, onCheckedChange = null)
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(str(R.string.report_as_spam), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                        Text(str(R.string.your_homeserver_is_told_that_this_conversation), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(report) }) { Text(str(R.string.yes)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) } },
    )
}

@Composable
internal fun LeaveGroupDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(str(R.string.leave_this_group)) },
        text = { Text(str(R.string.youll_stop_getting_its_messages_and_it)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(str(R.string.leave)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) } },
    )
}
