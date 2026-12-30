package dev.send.matrix

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.NotificationsPaused
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** The list item that holds the pinned pictures. */
internal const val PINNED_TILES_KEY = "pinned-tiles"

/** As many as Messages pins. More can come in as favourites from other Matrix clients; they all show and stay. */
internal const val MAX_PINNED = 6

private const val TILES_PER_ROW = 3

/** Whether pinning [selected] as well stays within [MAX_PINNED], with [pinned] conversations pinned already. */
internal fun canPinMore(selected: List<MatrixRoom>, pinned: Int): Boolean = selected.count { !it.pinned }.let { more -> more == 0 || pinned + more <= MAX_PINNED }

/** How many conversations count against [MAX_PINNED]: snoozed and label-hidden ones too, as they come back. */
internal fun pinnedCount(rooms: List<MatrixRoom>, blockedUserIds: Set<String>, trashedRoomIds: Set<String>): Int =
    inboxConversations(rooms, blockedUserIds, trashedRoomIds, withHidden = true, withSnoozed = true).count { it.pinned }

private val TILE_PICTURE = 96.dp

/** [rooms] as the pictures above the list and the rows in it, each in one of them. Without [showTiles] everything is a row. */
internal fun splitPinned(rooms: List<MatrixRoom>, showTiles: Boolean): Pair<List<MatrixRoom>, List<MatrixRoom>> =
    if (!showTiles || rooms.none { it.pinned }) emptyList<MatrixRoom>() to rooms else rooms.partition { it.pinned }

/** The conversations on screen, going by the [keys] of the list's visible items: the rows, and those pictured above them. */
internal fun shownRooms(keys: List<Any>, rowIds: Set<String>, tileIds: List<String>): List<String> =
    keys.flatMap { key -> if (key == PINNED_TILES_KEY) tileIds else listOfNotNull((key as? String)?.takeIf { it in rowIds }) }

/**
 * Messages' pinned contacts: large round pictures with names on the tinted background, ending in the rounded top of
 * the card that the rows are on. Tap opens, long-press selects, as with a row.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PinnedConversations(
    rooms: List<MatrixRoom>,
    mutedRoomIds: Set<String>,
    mutedForNowIds: Set<String>,
    state: ConversationListState,
    /** Whether the list can pin: the free place says how. */
    canPin: Boolean,
    openRoomId: String?,
    onOpen: (MatrixRoom) -> Unit,
    onDismissNudge: ((MatrixRoom) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainer)) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp)) {
            val tile = ((maxWidth - 16.dp) / TILES_PER_ROW).coerceIn(TILE_PICTURE + 8.dp, 144.dp)
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), maxItemsInEachRow = TILES_PER_ROW) {
                rooms.forEach { room ->
                    PinnedTile(
                        room = room,
                        width = tile,
                        muted = room.allIn(mutedRoomIds),
                        mutedForNow = room.allIn(mutedForNowIds),
                        selected = room.id in state.selectedIds,
                        open = room.id == openRoomId,
                        onClick = { if (state.selecting) state.toggle(room) else onOpen(room) },
                        onLongClick = if (canPin) ({ state.toggle(room) }) else null,
                        onDismissNudge = if (onDismissNudge != null && !state.selecting && room.nudge != null) ({ onDismissNudge(room) }) else null,
                    )
                }
                if (canPin && rooms.size < MAX_PINNED) FreePlace(tile, state)
            }
        }
        Box(Modifier.fillMaxWidth().height(28.dp).background(colors.surface, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PinnedTile(
    room: MatrixRoom,
    width: Dp,
    muted: Boolean,
    mutedForNow: Boolean,
    selected: Boolean,
    open: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onDismissNudge: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val unread = room.isUnread
    val largeFont = LocalDensity.current.fontScale >= 1.5f
    Column(
        Modifier.width(width).clip(RoundedCornerShape(24.dp))
            .background(if (selected || open) colors.secondaryContainer else colors.surfaceContainer)
            .combinedClickable(
                onClickLabel = if (onLongClick != null && selected) str(R.string.deselect) else null,
                onClick = onClick,
                onLongClickLabel = if (onLongClick != null) (if (selected) str(R.string.deselect) else str(R.string.select)) else null,
                onLongClick = onLongClick,
            )
            .semantics { this.selected = selected || open }
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(TILE_PICTURE)) {
            if (selected) {
                Box(
                    Modifier.size(TILE_PICTURE).background(colors.primary, CircleShape).clearAndSetSemantics { contentDescription = str(R.string.is_selected) },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.Check, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(40.dp)) }
            } else {
                ConversationAvatar(room, Modifier.sendSharedElement(sharedAvatarKey(room.id)), size = TILE_PICTURE, mark = 28.dp)
            }
            // Messages: what just came in, in a small bubble over the picture.
            val incoming = tilePreview(room)
            if (incoming != null && !selected) {
                Text(
                    incoming,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.TopCenter).widthIn(max = TILE_PICTURE)
                        .background(colors.surface, RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomEnd = 12.dp, bottomStart = 4.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            if (room.unreadCount > 0) {
                val label = if (room.unreadCount > 99) "99+" else room.unreadCount.toString()
                Box(
                    Modifier.align(Alignment.BottomStart).heightIn(min = 24.dp).widthIn(min = 24.dp).background(colors.primary, CircleShape)
                        .clearAndSetSemantics { contentDescription = str(R.string.unread, room.unreadCount) }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onPrimary) }
            } else if (room.markedUnread) {
                Box(
                    Modifier.align(Alignment.BottomStart).padding(4.dp).size(14.dp).background(colors.primary, CircleShape)
                        .clearAndSetSemantics { contentDescription = str(R.string.marked_unread) },
                )
            }
        }
        // TalkBack hears that it is pinned, as with a row; to the eye its place says so.
        Box(Modifier.size(1.dp).semantics { contentDescription = str(R.string.pinned) })
        Text(
            room.name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (unread) FontWeight.Medium else FontWeight.Normal,
            color = colors.onSurface,
            textAlign = TextAlign.Center,
            maxLines = if (largeFont) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(top = 7.dp).sendSharedBounds(sharedTitleKey(room.id)),
        )
        // What a row would say beside the name.
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!room.encrypted) TileMark(Icons.Outlined.LockOpen, str(R.string.not_encrypted))
            if (muted) TileMark(Icons.Outlined.NotificationsOff, str(R.string.muted))
            if (mutedForNow) TileMark(Icons.Outlined.NotificationsPaused, str(R.string.muted_for_now))
            if (room.lastMessageFailed) TileMark(Icons.Outlined.ErrorOutline, str(R.string.not_sent))
            if (room.callActive) TileMark(if (room.callVideo) Icons.Filled.Videocam else Icons.Filled.Call, str(R.string.call_in_progress))
        }
        val draft = room.lastMessage.takeIf { room.hasDraft }
        if (draft != null) {
            Text(draft, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        room.nudge?.let { nudge ->
            Text(nudge.text, style = MaterialTheme.typography.labelMedium, color = colors.primary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            if (onDismissNudge != null) {
                IconButton(onClick = onDismissNudge) {
                    Icon(Icons.Filled.Close, contentDescription = str(R.string.dismiss_suggestion), tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun TileMark(icon: ImageVector, description: String) {
    Icon(icon, contentDescription = description, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp).size(16.dp))
}

/** The new incoming message a pinned picture shows; null once read, and for what was written here. */
internal fun tilePreview(room: MatrixRoom): String? = room.lastMessage.takeIf { room.unreadCount > 0 && !room.lastMessageOwn && !room.hasDraft }

/** The dashed circle with a pin where the next pinned conversation goes; tapping it says how to put one there. */
@Composable
private fun FreePlace(width: Dp, state: ConversationListState) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    Box(Modifier.width(width).padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(TILE_PICTURE).clip(CircleShape).background(colors.surfaceContainerHigh)
                .clickable(role = Role.Button) { scope.launch { state.snackbar.showSnackbar(str(R.string.how_to_pin_a_conversation)) } },
            contentAlignment = Alignment.Center,
        ) {
            val outline = colors.outline
            Canvas(Modifier.size(TILE_PICTURE)) {
                val line = 1.dp.toPx()
                drawCircle(outline, radius = (size.minDimension - line) / 2, style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))))
            }
            Icon(Icons.Outlined.PushPin, contentDescription = str(R.string.pin_a_conversation), tint = colors.onSurface, modifier = Modifier.size(28.dp))
        }
    }
}

/** Messages' floating pills over the list: search, and "Start chat", which [expanded] shows with its words. */
@Composable
internal fun HomeFabs(expanded: Boolean, onSearch: () -> Unit, onStartChat: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        FloatingActionButton(
            onClick = onSearch,
            shape = CircleShape,
            containerColor = colors.surfaceContainerHigh,
            contentColor = colors.onSurface,
        ) { Icon(Icons.Filled.Search, contentDescription = str(R.string.search_conversations)) }
        CollapsingExtendedFab(
            expanded = expanded,
            onClick = onStartChat,
            containerColor = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
            shape = CircleShape,
            icon = { Icon(StartChatGlyph, contentDescription = null) },
            text = { Text(str(R.string.start_chat), style = MaterialTheme.typography.titleMedium, maxLines = 1) },
        )
    }
}
