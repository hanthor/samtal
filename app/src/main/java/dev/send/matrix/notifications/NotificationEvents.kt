package dev.send.matrix.notifications

import android.content.Context
import android.util.Log
import dev.send.matrix.BridgedContacts
import dev.send.matrix.OLD_CALL_LINE
import dev.send.matrix.R
import dev.send.matrix.messageSummary
import dev.send.matrix.pollSummary
import dev.send.matrix.str
import org.json.JSONException
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.MessageLikeEventContent
import org.matrix.rustcomponents.sdk.NotificationEvent
import org.matrix.rustcomponents.sdk.NotificationItem
import org.matrix.rustcomponents.sdk.RtcCallIntent
import org.matrix.rustcomponents.sdk.RtcNotificationType
import org.matrix.rustcomponents.sdk.TimelineEventContent

/** What a notification-worthy event turned out to be, copied out of the SDK's [NotificationItem]. */
internal sealed interface ParsedNotification {
    val roomId: String
    val eventId: String

    data class Message(
        override val roomId: String,
        override val eventId: String,
        val senderId: String,
        val senderName: String,
        val roomName: String,
        /** Not a 1:1 conversation: the notification shows the room name as its conversation title. */
        val isGroup: Boolean,
        val body: String,
        val timestampMillis: Long,
        /** The first message of the thread this is a reply in; null outside threads. */
        val threadRoot: String? = null,
        /** Whether it mentions this account (or a keyword of its push rules); null when the SDK doesn't say. */
        val mention: Boolean? = null,
        /** The sender's picture (`mxc://`), as they have it in this conversation. */
        val senderAvatarUrl: String? = null,
    ) : ParsedNotification

    /** Sync delivered the event before its room key; [undecrypted] is what to show if decryption still fails. */
    data class Encrypted(val undecrypted: Message) : ParsedNotification {
        override val roomId get() = undecrypted.roomId
        override val eventId get() = undecrypted.eventId
    }

    /** Someone invites this account to a conversation. Such events come without an ID of their own. */
    data class Request(
        override val roomId: String,
        val inviterId: String,
        val inviterName: String,
        val roomName: String,
        val direct: Boolean,
    ) : ParsedNotification {
        override val eventId get() = requestKey(roomId)
    }

    /** An `m.rtc.notification` (MatrixRTC ring or call-started notice); see [IncomingCalls]. */
    data class IncomingCall(
        override val roomId: String,
        override val eventId: String,
        val callerId: String,
        val callerName: String,
        val roomName: String,
        /** RING asks the device to ring; NOTIFICATION only announces a (group) call. */
        val ring: Boolean,
        val video: Boolean,
        /** Sender's timestamp plus the event's lifetime; a ring past this is stale. */
        val expiresAtMillis: Long,
        /** When the call was placed. */
        val sentAtMillis: Long = expiresAtMillis,
        /** The caller's picture (`mxc://`), for the ring. */
        val callerAvatarUrl: String? = null,
    ) : ParsedNotification
}

/** What an invitation to [roomId] is remembered under once it has notified. */
internal fun requestKey(roomId: String) = "invite:$roomId"

internal val UNDECRYPTED_BODY: String get() = str(R.string.encrypted_message)

/**
 * Copies the routing data out of [item] and releases its event. Other event kinds return null:
 * Send notifies for messages and invitations, and hands calls to [IncomingCalls].
 */
internal fun parseNotification(item: NotificationItem, roomId: String): ParsedNotification? {
    (item.event as? NotificationEvent.Invite)?.let { invite ->
        val inviterName = item.senderInfo.displayName?.takeIf { it.isNotBlank() } ?: invite.sender
        return ParsedNotification.Request(
            roomId = roomId,
            inviterId = invite.sender,
            inviterName = inviterName,
            roomName = item.roomInfo.displayName.takeUnless { it.isNullOrBlank() } ?: inviterName,
            direct = item.roomInfo.isDm,
        )
    }
    val timelineEvent = (item.event as? NotificationEvent.Timeline)?.event ?: return null
    return try {
        val eventId = timelineEvent.eventId()
        val senderId = timelineEvent.senderId()
        val timestamp = timelineEvent.timestamp().toLong()
        val threadRoot = timelineEvent.threadRootEventId()
        val senderName = item.senderInfo.displayName?.takeIf { it.isNotBlank() } ?: senderId
        val roomName = item.roomInfo.displayName.takeUnless { it.isNullOrBlank() } ?: senderName
        fun message(body: String) = ParsedNotification.Message(
            roomId = roomId,
            eventId = eventId,
            senderId = senderId,
            senderName = senderName,
            roomName = roomName,
            isGroup = !item.roomInfo.isDm,
            body = body,
            timestampMillis = timestamp,
            threadRoot = threadRoot,
            mention = item.hasMention,
            senderAvatarUrl = item.senderInfo.avatarUrl,
        )
        when (val content = (timelineEvent.content() as? TimelineEventContent.MessageLike)?.content) {
            is MessageLikeEventContent.RoomEncrypted -> ParsedNotification.Encrypted(message(UNDECRYPTED_BODY))
            is MessageLikeEventContent.RtcNotification -> ParsedNotification.IncomingCall(
                roomId = roomId,
                eventId = eventId,
                callerId = senderId,
                callerName = senderName,
                roomName = roomName,
                ring = content.notificationType == RtcNotificationType.RING,
                video = content.callIntent == RtcCallIntent.VIDEO,
                expiresAtMillis = content.expirationTs.toLong(),
                sentAtMillis = timestamp,
                callerAvatarUrl = item.senderInfo.avatarUrl,
            )
            else -> content?.let(::notificationText)?.let(::message)
        }
    } catch (error: Exception) {
        Log.w(TAG, "Notification event in $roomId could not be read", error)
        null
    } finally {
        timelineEvent.close()
    }
}

/** With the name the sender has in the phone's contacts, where that is how Send shows them. Not for the main thread. */
internal fun ParsedNotification.Message.withContactName(context: Context): ParsedNotification.Message =
    BridgedContacts.find(context, senderId)?.let { copy(senderName = it.name, roomName = if (isGroup) roomName else it.name) } ?: this

/** What a notification says of an event that reads as a message; null for everything else, which doesn't notify. */
internal fun notificationText(content: MessageLikeEventContent): String? = when (content) {
    is MessageLikeEventContent.RoomMessage -> messageSummary(content.messageType)
    is MessageLikeEventContent.Sticker -> str(R.string.sticker)
    is MessageLikeEventContent.Poll -> pollSummary(content.question)
    is MessageLikeEventContent.CallInvite -> OLD_CALL_LINE
    else -> null
}

/** The event a Matrix push gateway forwarded (`event_id_only` pusher format). */
internal data class PushedEvent(val roomId: String, val eventId: String)

/**
 * Reads a push payload as delivered through a UnifiedPush Matrix gateway: the homeserver's
 * `{"notification": {...}}` body, or the notification object itself. Pushes without an event (badge-only
 * count updates) return null.
 */
internal fun parsePushPayload(content: ByteArray): PushedEvent? = try {
    val root = JSONObject(String(content, Charsets.UTF_8))
    val notification = root.optJSONObject("notification") ?: root
    val roomId = notification.optString("room_id")
    val eventId = notification.optString("event_id")
    if (roomId.startsWith("!") && eventId.startsWith("$")) PushedEvent(roomId, eventId) else null
} catch (_: JSONException) {
    null
}

internal const val TAG = "SendNotifications"

/** [this] under the name the chat list gives its bridged conversation ([MatrixRepository.listedAs]); unchanged without one. */
internal fun ParsedNotification.Message.asListed(listed: Pair<String, Boolean>?): ParsedNotification.Message =
    listed?.let { (name, direct) -> copy(roomName = name, isGroup = !direct) } ?: this

internal fun ParsedNotification.IncomingCall.asListed(listed: Pair<String, Boolean>?): ParsedNotification.IncomingCall =
    listed?.let { (name, _) -> copy(roomName = name) } ?: this
