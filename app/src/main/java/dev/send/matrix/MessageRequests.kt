package dev.send.matrix

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** An invitation to a conversation that this account hasn't answered yet. */
data class MessageRequest(
    val roomId: String,
    /** The conversation's name; for a direct one, whoever invites. */
    val name: String,
    val direct: Boolean,
    /** False only when the homeserver says so: Send can't show such a conversation. */
    val encrypted: Boolean,
    /** Null when the homeserver didn't say who it was. */
    val inviterId: String?,
    val inviterName: String,
    val inviterAvatarUrl: String? = null,
    /** People in the conversation, as far as the homeserver tells before joining. */
    val memberCount: Int = 0,
)

/** What to do with a [MessageRequest]. */
internal class MessageRequestActions(
    val accept: (MessageRequest) -> Unit,
    val decline: (MessageRequest) -> Unit,
    /** Blocks whoever invites and declines; [reportSpam] also tells the homeserver. */
    val block: (request: MessageRequest, reportSpam: Boolean) -> Unit,
)

/** Requests to show: none from people this account blocked. */
internal fun openRequests(requests: List<MessageRequest>, blockedUserIds: Set<String>): List<MessageRequest> =
    requests.filter { it.inviterId == null || it.inviterId !in blockedUserIds }

/** "Maya", "Maya and Sam", "Maya and 2 others". */
internal fun requestSenders(requests: List<MessageRequest>): String {
    val names = requests.map { it.inviterName }.distinct()
    return when (names.size) {
        0 -> ""
        1 -> names[0]
        2 -> "${names[0]} and ${names[1]}"
        else -> "${names[0]} and ${names.size - 1} others"
    }
}

/** What a request asks for, in words. */
internal fun requestText(request: MessageRequest): String =
    if (request.direct) "Wants to chat with you" else "Invites you to “${request.name}”"

/** The way to the requests, above the conversations. */
@Composable
internal fun MessageRequestsRow(requests: List<MessageRequest>, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, color = androidx.compose.ui.graphics.Color.Transparent, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = colors.tertiaryContainer, contentColor = colors.onTertiaryContainer, modifier = Modifier.size(52.dp)) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.PersonAdd, contentDescription = null) }
            }
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(if (requests.size == 1) "Message request" else "Message requests", style = MaterialTheme.typography.bodyLarge)
                Text(requestSenders(requests), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Badge(containerColor = colors.primary, contentColor = colors.onPrimary) { Text("${requests.size}") }
        }
    }
}

/** Invitations waiting for an answer. Seeing them tells nobody; whoever invites can see an answer. */
@Composable
internal fun MessageRequestsScreen(
    requests: List<MessageRequest>,
    /** People this account already has a conversation with; only their pictures are loaded. */
    knownUserIds: Set<String>,
    actions: MessageRequestActions,
    onBack: () -> Unit,
    /** Why the last answer didn't go through. */
    error: String = "",
    known: (MessageRequest) -> Boolean = { it.inviterId in knownUserIds },
) {
    val leaving = rememberPredictiveBack(onBack = onBack)
    var blocking by remember { mutableStateOf<MessageRequest?>(null) }
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = { ListScreenTopBar("Message requests", onBack) },
    ) { padding ->
        ContentSheet(padding) {
            LazyColumn(contentPadding = sheetContentPadding(padding)) {
                if (error.isNotBlank()) item(key = "error") {
                    Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                }
                if (requests.isEmpty()) {
                    item(key = "empty") {
                        Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) { EmptyListText("Invitations from others appear here") }
                    }
                } else {
                    item(key = "about") {
                        Text(
                            "They can't tell that you've seen this until you accept or decline.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        )
                    }
                }
                items(requests, key = { it.roomId }) { request ->
                    RequestCard(request, known = known(request), actions, onBlock = { blocking = request }, modifier = sendItemPlacement())
                }
            }
        }
    }
    blocking?.let { request ->
        val userId = request.inviterId ?: return@let
        BlockDialog(request.inviterName, userId, canReport = true, onConfirm = { report ->
            blocking = null
            actions.block(request, report)
        }, onDismiss = { blocking = null })
    }
}

@Composable
private fun RequestCard(request: MessageRequest, known: Boolean, actions: MessageRequestActions, onBlock: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainer, modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OfAccount(splitAccountKey(request.roomId).first) { Avatar(request.inviterName, 48.dp, request.inviterAvatarUrl.takeIf { known }) }
                Column(Modifier.padding(start = 16.dp)) {
                    Text(request.inviterName, style = MaterialTheme.typography.titleMedium)
                    // Names can be anything; the Matrix ID can't.
                    if (request.inviterId != null && request.inviterId != request.inviterName) {
                        Text(request.inviterId, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }
            Text(requestText(request), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 12.dp))
            val about = listOfNotNull(
                "${request.memberCount} people".takeIf { !request.direct && request.memberCount > 1 },
                if (known) "You already have a conversation with them" else "You have no conversation with them yet",
            ).joinToString(" · ")
            Text(about, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            RowAccountLine(request.roomId)
            if (!request.encrypted) {
                Text(
                    "This conversation isn't end-to-end encrypted, so Send can't show it. Accept it in another Matrix app.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (request.inviterId != null) TextButton(onClick = onBlock) { Text("Block") }
                TextButton(onClick = { actions.decline(request) }) { Text("Decline") }
                if (request.encrypted) Button(onClick = { actions.accept(request) }) { Text("Accept") }
            }
        }
    }
}
