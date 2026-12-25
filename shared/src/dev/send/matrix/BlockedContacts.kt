package dev.send.matrix

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Account menu → Spam & blocked: the account's ignored users (blocked or reported as spam), each with Unblock. */
@Composable
internal fun BlockedContactsScreen(userIds: List<String>, onUnblock: (String) -> Unit, onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val leaving = rememberPredictiveBack(onBack = onBack)
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = colors.surfaceContainer,
        topBar = { ListScreenTopBar(str(R.string.spam_blocked), onBack) },
    ) { padding ->
        ContentSheet(padding) {
            LazyColumn(contentPadding = sheetContentPadding(padding)) {
                item(key = "about") {
                    Text(
                        str(R.string.you_wont_receive_calls_or_messages_from_blocked),
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                    )
                }
                if (userIds.isEmpty()) {
                    item(key = "empty") { EmptyListText(str(R.string.no_blocked_contacts_block_or_report_someone)) }
                }
                items(userIds, key = { it }) { userId ->
                    Row(
                        sendItemPlacement().fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val name = userId.removePrefix("@").substringBefore(':')
                        Avatar(name = name, size = 52.dp)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(userId, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = { onUnblock(userId) }) { Text(str(R.string.unblock)) }
                    }
                }
            }
        }
    }
}
