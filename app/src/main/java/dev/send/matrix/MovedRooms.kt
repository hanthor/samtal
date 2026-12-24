package dev.send.matrix

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// A Matrix room can be closed and point to another that takes its place (a "tombstone"); see RFC 0002.

/** [rooms] with those marked [MatrixRoom.replaced] whose new room this account is in, so that the list shows only that. */
internal fun withReplaced(rooms: List<MatrixRoom>): List<MatrixRoom> {
    if (rooms.none { it.movedTo != null || it.replaced }) return rooms
    val byId = rooms.associateBy { it.id }
    /**
     * Whoever may close a room chooses where it points, which could be any other conversation: it counts only when the
     * new one names the old one too, and is no less private.
     */
    fun next(room: MatrixRoom) = room.movedTo?.let(byId::get)?.takeIf { it.movedFrom == room.id && (it.encrypted || !room.encrypted) }
    return rooms.map { room ->
        // Rooms that point at each other in a circle would all be gone from the list.
        val seen = hashSetOf(room.id)
        var at = next(room)
        while (at != null && seen.add(at.id)) at = next(at)
        val replaced = at == null && seen.size > 1
        if (room.replaced == replaced) room else room.copy(replaced = replaced)
    }
}

/** Servers to ask about a room this account isn't in: those of [roomIds], then those most of [userIds] are on. */
internal fun serversOf(roomIds: List<String>, userIds: List<String>, limit: Int = 5): List<String> {
    // Newer rooms have an ID without a server.
    fun server(id: String) = id.substringAfter(':', "").takeIf { it.isNotBlank() }
    val people = userIds.mapNotNull(::server).groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
    return (roomIds.mapNotNull(::server) + people).distinct().take(limit)
}

/** What a conversation that has moved offers in place of the composer. */
internal class MovedActions(/** On the way there. */ val going: Boolean, val onGo: () -> Unit)

@Composable
internal fun MovedCard(moved: MovedActions, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(28.dp), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(str(R.string.this_conversation_has_moved), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Text(
                str(R.string.nobody_writes_here_any_more_it_goes), color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            Button(onClick = moved.onGo, enabled = !moved.going) {
                if (moved.going) CircularProgressIndicator(Modifier.size(18.dp).semantics { contentDescription = str(R.string.joining) }, strokeWidth = 2.dp)
                else Text(str(R.string.go_to_the_new_one))
            }
        }
    }
}

/** Above the first message of a conversation that took another's place. */
@Composable
internal fun EarlierMessagesRow(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(20.dp), modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp)) {
        Row(
            Modifier.clickable(onClickLabel = str(R.string.open_the_old_conversation), role = Role.Button, onClick = onOpen).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.History, contentDescription = null, tint = colors.primary, modifier = Modifier.size(20.dp))
            Text(str(R.string.earlier_messages_are_in_the_old_conversation), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 16.dp))
        }
    }
}
