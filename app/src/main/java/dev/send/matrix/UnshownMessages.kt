package dev.send.matrix

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.EventSendState
import org.matrix.rustcomponents.sdk.EventTimelineItem
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.TimelineItem
import org.matrix.rustcomponents.sdk.TimelineItemContent
import uniffi.ruma_events.MessageLikeEventType

/** A call of the kind before MatrixRTC (`m.call.invite`), which some apps still place. */
internal val OLD_CALL_LINE: String get() = str(R.string.call_that_samtal_cant_answer)

/**
 * The line that stands for something a person sent and Send can't show, so that it doesn't go missing unnoticed.
 * Null for what Send shows, and for events nobody would miss: changes to the conversation, reactions, call signalling,
 * other apps' own data.
 */
internal fun unshownLine(content: TimelineItemContent): String? = when (content) {
    is TimelineItemContent.CallInvite -> OLD_CALL_LINE
    is TimelineItemContent.FailedToParseMessageLike -> when (content.eventType) {
        "m.room.message", "m.room.encrypted" -> str(R.string.message_that_samtal_cant_read)
        "m.sticker" -> str(R.string.sticker_that_samtal_cant_show)
        "m.poll.start", "org.matrix.msc3381.poll.start" -> str(R.string.poll_that_samtal_cant_show)
        else -> null
    }
    is TimelineItemContent.MsgLike -> (content.content.kind as? MsgLikeKind.Other)?.let { unshownLine(it.eventType) }
    else -> null
}

private fun unshownLine(type: MessageLikeEventType): String? = when (type) {
    is MessageLikeEventType.CallInvite -> OLD_CALL_LINE
    is MessageLikeEventType.PollStart, is MessageLikeEventType.UnstablePollStart -> str(R.string.poll_that_samtal_cant_show)
    is MessageLikeEventType.Message, is MessageLikeEventType.Emote, is MessageLikeEventType.Encrypted,
    is MessageLikeEventType.RoomMessage, is MessageLikeEventType.RoomEncrypted -> str(R.string.message_that_samtal_cant_show)
    is MessageLikeEventType.Image -> str(R.string.photo_that_samtal_cant_show)
    is MessageLikeEventType.Video -> str(R.string.video_that_samtal_cant_show)
    is MessageLikeEventType.Voice -> str(R.string.voice_message_that_samtal_cant_show)
    is MessageLikeEventType.Audio -> str(R.string.audio_that_samtal_cant_show)
    is MessageLikeEventType.File -> str(R.string.file_that_samtal_cant_show)
    is MessageLikeEventType.Location -> str(R.string.location_that_samtal_cant_show)
    is MessageLikeEventType.Sticker -> str(R.string.sticker_that_samtal_cant_show)
    else -> null
}

/** An album (`m.gallery`, MSC4274) shows its caption only: this says what else is in it. */
internal fun unshownAlbumLine(type: MessageType): String? =
    (type as? MessageType.Gallery)?.content?.itemtypes?.size?.let { albumLine(it) }

internal fun albumLine(count: Int): String = when (count) {
    0 -> str(R.string.album_that_samtal_cant_show)
    else -> plural(R.plurals.album_with_items_that_samtal_cant_show, count)
}

/**
 * A message's reactions and who left each, gathered in one pass: listing the keys and then walking the
 * reactions again for their senders traversed them twice for every message converted. Most messages have
 * none, and those allocate neither list nor map.
 */
internal fun reactionsOf(event: EventTimelineItem): Pair<List<String>, Map<String, List<String>>> {
    if (event.reactions.isEmpty()) return emptyList<String>() to emptyMap()
    val keys = ArrayList<String>(event.reactions.size)
    val senders = LinkedHashMap<String, List<String>>(event.reactions.size)
    for (reaction in event.reactions) {
        keys += reaction.key
        senders[reaction.key] = reaction.senders.map { it.senderId }
    }
    return keys to senders
}

/** The parts of a message that don't depend on what it says. */
internal fun messageFrame(item: TimelineItem, event: EventTimelineItem, ownUserId: String?): MatrixMessage {
    val profile = event.senderProfile as? ProfileDetails.Ready
    val (reactions, reactionSenders) = reactionsOf(event)
    return MatrixMessage(
        id = when (val identifier = event.eventOrTransactionId) {
            is EventOrTransactionId.EventId -> identifier.eventId
            is EventOrTransactionId.TransactionId -> identifier.transactionId
        },
        sender = event.sender,
        text = "",
        own = event.isOwn,
        timestampMillis = event.timestamp.toLong(),
        reactions = reactions,
        reactionSenders = reactionSenders,
        status = when (event.localSendState) {
            is EventSendState.NotSentYet -> DeliveryStatus.Sending
            is EventSendState.SendingFailed -> DeliveryStatus.Failed
            else -> DeliveryStatus.Sent
        },
        senderName = BridgedContacts.name(event.sender, profile?.displayName?.takeIf { it.isNotBlank() }),
        senderAvatarUrl = BridgedContacts.picture(event.sender, profile?.avatarUrl),
        readBy = event.readReceipts.filterKeys { it != ownUserId && it != event.sender }.mapValues { (_, receipt) -> receipt.timestamp?.toLong() ?: 0L },
        key = item.uniqueId().id,
    )
}

/** Stands for a message Send can't show, with the [text] that came with it, if any. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun UnshownBubble(line: String, text: String, shape: Shape, onTap: () -> Unit, onLongPress: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = shape,
        color = Color.Transparent,
        contentColor = colors.onSurfaceVariant,
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = modifier.widthIn(max = 280.dp).clip(shape)
            .combinedClickable(onClickLabel = str(R.string.show_time), onClick = onTap, onLongClickLabel = str(R.string.select_message), onLongClick = onLongPress),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(line, style = MaterialTheme.typography.bodyLarge, fontStyle = FontStyle.Italic)
            }
        }
    }
}
