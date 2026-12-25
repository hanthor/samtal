package dev.send.matrix

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Whom New call offers: the people one has an encrypted conversation of two with, the latest first. A bridge's people
 * can't be called on Matrix.
 */
internal fun callable(rooms: List<MatrixRoom>, blockedUserIds: Set<String>, trashedRoomIds: Set<String>): List<MatrixRoom> =
    inboxConversations(rooms, blockedUserIds, trashedRoomIds, withHidden = true, withSnoozed = true)
        .filter { it.dmUserId != null && it.encrypted && it.bridge == null }
        .sortedByDescending { it.lastTimestampMillis ?: 0L }

/**
 * Whether a MatrixRTC call here would reach anyone. The people a bridge stands in for never hear one; only a bridged
 * group on an ordinary server may have Matrix users besides them.
 */
internal val MatrixRoom.callsReach: Boolean get() = bridge == null || !(direct || bridgedAccount)

/** Everyone in [rooms] with a voice and a video call button each. */
@Composable
internal fun NewCallScreen(rooms: List<MatrixRoom>, onCall: (room: MatrixRoom, video: Boolean) -> Unit, onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accounts = LocalRowAccounts.current
    var typed by rememberSaveable { mutableStateOf("") }
    val shown = rooms.filter { it.name.contains(typed.trim(), ignoreCase = true) || it.dmUserId.orEmpty().contains(typed.trim(), ignoreCase = true) }
    Scaffold(
        containerColor = colors.surfaceContainer,
        topBar = {
            Column {
                ListScreenTopBar(str(R.string.new_call), onBack)
                if (rooms.isNotEmpty()) Surface(shape = CircleShape, color = colors.surface, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                    TextField(
                        value = typed,
                        onValueChange = { typed = it },
                        placeholder = { Text(str(R.string.search_people)) },
                        trailingIcon = if (typed.isEmpty()) null else ({ IconButton(onClick = { typed = "" }) { Icon(Icons.Filled.Close, contentDescription = str(R.string.clear)) } }),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        ContentSheet(innerPadding) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = sheetContentPadding(innerPadding)) {
                if (shown.isEmpty()) item {
                    EmptyListText(if (rooms.isEmpty()) str(R.string.people_you_have_an_encrypted_chat_with) else str(R.string.nobody_matches, typed.trim()))
                }
                items(shown, key = { it.id }) { room ->
                    // The whole row places a voice call; video is the smaller button.
                    Row(
                        Modifier.fillMaxWidth().clickable(onClickLabel = str(R.string.voice_call_2, room.name)) { onCall(room, false) }
                            .heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RowAvatar(room)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(room.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            // The same person may be in the list of two accounts.
                            if (accounts != null) Text(
                                str(R.string.from, accounts.labelOf(splitAccountKey(room.id).first)), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        IconButton(onClick = { onCall(room, true) }) { Icon(Icons.Outlined.Videocam, contentDescription = str(R.string.video_call_2, room.name)) }
                        FilledTonalIconButton(onClick = { onCall(room, false) }) { Icon(Icons.Outlined.Call, contentDescription = str(R.string.voice_call_2, room.name)) }
                    }
                }
            }
        }
    }
}
