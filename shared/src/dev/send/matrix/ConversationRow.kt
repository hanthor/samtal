package dev.send.matrix

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.NotificationsPaused
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ConversationRow(
    room: MatrixRoom,
    muted: Boolean,
    onClick: () -> Unit,
    /** Picked in the list's selection mode: tinted row, check mark in place of the avatar. */
    selected: Boolean = false,
    /** Long-press (starts or extends the selection); null when the list has no selection mode. */
    onLongClick: (() -> Unit)? = null,
    /** Being swiped: Messages lifts the row onto a tinted pill above the archive track. */
    lifted: Boolean = false,
    /** TalkBack's equivalents of the row's gestures (swipe to archive), offered in its actions menu. */
    accessibilityActions: List<CustomAccessibilityAction> = emptyList(),
    /** Open beside the list (two panes): tonal row, announced as selected. */
    open: Boolean = false,
    /** Message notifications are off for a while ("Mute for…"). */
    mutedForNow: Boolean = false,
    /** Dismisses [MatrixRoom.nudge]; null leaves the button out. */
    onDismissNudge: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val unread = room.isUnread
    // Messages: unread conversations get a medium-weight name, snippet and timestamp, and a count badge.
    val emphasis = if (unread) FontWeight.Medium else FontWeight.Normal
    Row(
        // Messages: pressed (and selected) rows show a rounded pill highlight inset from the screen edges.
        modifier = Modifier.fillMaxWidth().padding(horizontal = if (lifted) 0.dp else 8.dp)
            .clip(RoundedCornerShape(if (lifted) 8.dp else 28.dp))
            .background(
                when {
                    selected -> colors.surfaceContainer
                    lifted -> colors.surfaceContainerHigh
                    open -> colors.secondaryContainer
                    else -> colors.surface
                },
            )
            .combinedClickable(
                onClickLabel = if (onLongClick != null && selected) str(R.string.deselect) else null,
                onClick = onClick,
                onLongClickLabel = if (onLongClick != null) (if (selected) str(R.string.deselect) else str(R.string.select)) else null,
                onLongClick = onLongClick,
            )
            .semantics {
                // Picked in selection mode, or (two panes) the conversation open beside the list.
                this.selected = selected || open
                if (accessibilityActions.isNotEmpty()) customActions = accessibilityActions
            }
            // 80dp rows; the text ends 24dp from the screen edge (16dp while the row is lifted off its inset).
            .padding(start = if (lifted) 16.dp else 8.dp, end = if (lifted) 24.dp else 16.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Crossfade(targetState = selected, animationSpec = SendMotion.effectsFast(), label = "rowSelection") { checked ->
            if (checked) {
                Box(
                    Modifier.size(52.dp).background(colors.primary, CircleShape).clearAndSetSemantics { contentDescription = str(R.string.is_selected) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = colors.onPrimary)
                }
            } else {
                RowAvatar(room, Modifier.sendSharedElement(sharedAvatarKey(room.id)))
            }
        }
        Spacer(modifier = Modifier.width(16.dp))
        val largeFont = LocalDensity.current.fontScale >= 1.5f
        val timeLabel = @Composable { timestamp: Long ->
            Text(
                text = listTimestamp(timestamp),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = emphasis,
                color = if (unread) colors.onSurface else colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Text(
                        text = room.name,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = emphasis,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.sendSharedBounds(sharedTitleKey(room.id)),
                    )
                }
                if (!room.encrypted) {
                    Icon(
                        imageVector = Icons.Outlined.LockOpen,
                        contentDescription = str(R.string.not_encrypted),
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp).size(16.dp),
                    )
                }
                if (room.pinned) {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = str(R.string.pinned),
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp).size(16.dp),
                    )
                }
                if (muted) {
                    Icon(
                        imageVector = Icons.Outlined.NotificationsOff,
                        contentDescription = str(R.string.muted),
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp).size(16.dp),
                    )
                }
                if (mutedForNow) {
                    Icon(
                        imageVector = Icons.Outlined.NotificationsPaused,
                        contentDescription = str(R.string.muted_for_now),
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp).size(16.dp),
                    )
                }
                if (room.snoozedUntilMillis != null) {
                    Icon(
                        imageVector = Icons.Outlined.Snooze,
                        contentDescription = str(R.string.snoozed),
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp).size(16.dp),
                    )
                }
                if (room.callActive) {
                    // A MatrixRTC call is running in this conversation (activeRoomCallParticipants).
                    Icon(
                        imageVector = if (room.callVideo) Icons.Filled.Videocam else Icons.Filled.Call,
                        contentDescription = str(R.string.call_in_progress),
                        tint = colors.primary,
                        modifier = Modifier.padding(start = 6.dp).size(16.dp),
                    )
                }
                // Large font sizes: a two-digit time ("12:09 AM") would leave the name no room, so the time moves
                // down beside the snippet, which is ellipsized anyway.
                if (!largeFont) room.lastTimestampMillis?.let { timestamp -> timeLabel(timestamp) }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // Messages: a red mark before a message that couldn't be sent.
                if (room.lastMessageFailed) {
                    Icon(Icons.Outlined.ErrorOutline, contentDescription = str(R.string.not_sent), tint = colors.error, modifier = Modifier.padding(end = 4.dp).size(16.dp))
                }
                Text(
                    text = buildAnnotatedString {
                        append(room.lastMessage ?: room.bridge?.name ?: if (room.encrypted) str(R.string.end_to_end_encrypted) else str(R.string.not_encrypted))
                        if (room.lastMessage != null) addSpans(room.lastMessageSpans)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = emphasis,
                    color = if (unread) colors.onSurface else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (largeFont) room.lastTimestampMillis?.let { timestamp -> timeLabel(timestamp) }
                if (room.unreadCount > 0) {
                    val label = if (room.unreadCount > 99) "99+" else room.unreadCount.toString()
                    Box(
                        modifier = Modifier.padding(start = 8.dp).heightIn(min = 18.dp).widthIn(min = 18.dp)
                            .background(colors.primary, CircleShape)
                            .clearAndSetSemantics { contentDescription = str(R.string.unread, room.unreadCount) }
                            .padding(horizontal = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.onPrimary)
                    }
                } else if (room.markedUnread) {
                    // Marked unread without new messages: Messages' plain dot instead of a count.
                    Box(
                        Modifier.padding(start = 8.dp).size(12.dp).background(colors.primary, CircleShape)
                            .clearAndSetSemantics { contentDescription = str(R.string.marked_unread) },
                    )
                }
            }
            room.nudge?.let { nudge ->
                Text(nudge.text, style = MaterialTheme.typography.labelLarge, color = colors.primary, modifier = Modifier.padding(top = 2.dp))
            }
        }
        if (onDismissNudge != null) {
            IconButton(onClick = onDismissNudge, modifier = Modifier.padding(start = 4.dp).size(48.dp)) {
                Icon(Icons.Filled.Close, contentDescription = str(R.string.dismiss_suggestion), tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
            }
        }
    }
}
