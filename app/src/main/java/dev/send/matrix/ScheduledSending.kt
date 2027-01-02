package dev.send.matrix

import android.content.Context
import dev.send.matrix.notifications.MessageNotifier
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.matrix.rustcomponents.sdk.EventSendState
import org.matrix.rustcomponents.sdk.EventTimelineItem
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.matrix.rustcomponents.sdk.TimelineListener

/** One Matrix event of a scheduled message: a file, a text, or a photo with its caption. */
internal data class ScheduledPart(val file: ScheduledAttachment?, val text: String?)

/**
 * Where [ScheduledMessages] puts what is due. The SDK's own send queue is kept in its store: once a part is in there it
 * goes out exactly once, whatever becomes of this process, so a part must get there exactly once.
 */
internal interface ScheduledSender {
    /** Puts [part] of [message] into the send queue; returns once it is stored there. */
    suspend fun enqueue(message: ScheduledMessage, part: ScheduledPart)

    /**
     * Whether an [enqueue] that began at [ScheduledMessage.startedAtMillis] got [part] into the queue after all,
     * although the process ended, or something failed, before that was noted.
     */
    suspend fun wasEnqueued(message: ScheduledMessage, part: ScheduledPart): Boolean

    /** Waits a while until nothing waits in the conversation's send queue any more; false when something still does. */
    suspend fun awaitSent(message: ScheduledMessage): Boolean
}

/** Sends through the encrypted paths of [MatrixRepository], restoring the session first when the process was cold. */
internal class MatrixScheduledSender(private val context: Context) : ScheduledSender {
    private val repository get() = MatrixRepository.get(context)

    override suspend fun enqueue(message: ScheduledMessage, part: ScheduledPart) = inRoom(message) { room, timeline ->
        if (part.file == null) {
            repository.sendText(timeline, room, part.text.orEmpty(), message.replyToEventId, message.mentions)
        } else {
            val file = File(part.file.path)
            val workDir = checkNotNull(file.parentFile).resolve("work").apply { mkdirs() }
            // As when sending at once: a reply is the text's, or the caption's.
            val captioned = part.text != null
            try {
                repository.sendFileAttachment(
                    timeline, file, part.file.mimeType, workDir, part.text,
                    if (captioned) message.mentions else emptyList(), message.replyToEventId.takeIf { captioned }, room.id(),
                )
            } finally {
                workDir.deleteRecursively()
            }
        }
        Unit
    }

    override suspend fun wasEnqueued(message: ScheduledMessage, part: ScheduledPart): Boolean = inRoom(message) { _, timeline ->
        following(timeline) { events ->
            fun List<EventTimelineItem>.holdIt() = any { it.isOwn && startedSince(it, message.startedAtMillis) && matches(it, part) }
            // What still waits to be sent is there from the start; what was sent may be a page back.
            events.first().holdIt() || run {
                timeline.paginateBackwards(RECENT_EVENTS.toUShort())
                withTimeoutOrNull(SETTLE_MS) { events.first { it.holdIt() } } != null
            }
        }
    }

    override suspend fun awaitSent(message: ScheduledMessage): Boolean = inRoom(message) { room, timeline ->
        following(timeline) { events ->
            withTimeoutOrNull(SEND_TIMEOUT_MS + message.attachments.size * ATTACHMENT_TIMEOUT_MS) {
                var retries = 0
                while (true) {
                    // An error such as a lost connection switches the queue off. Switching it back on at
                    // once keeps a due message going out promptly, but doing so every few seconds for the
                    // whole wait bypassed the send queues' own retry backoff ([SendQueueRetries], 5 s
                    // doubling to 5 minutes) and kept a dead connection being retried at that rate. The
                    // checks below now wait [sendRetryDelay] between them, the same schedule; noticing
                    // that everything settled is not delayed, as the events themselves end the wait.
                    if (!room.isSendQueueEnabled()) room.enableSendQueue(true)
                    val settled = withTimeoutOrNull(sendRetryDelay(retries++)) { events.first { all -> all.none(::waiting) } } ?: continue
                    // The conversation shows it as not sent, but nobody may be looking at it.
                    if (settled.any { it.localSendState is EventSendState.SendingFailed && it.localCreatedAt != null && startedSince(it, message.sendAtMillis) }) {
                        MessageNotifier.showActionFailed(context, message.roomId, str(R.string.message_not_sent))
                    }
                    break
                }
                true
            } ?: false
        }
    }

    private suspend fun <T> inRoom(message: ScheduledMessage, block: suspend (Room, Timeline) -> T): T = withContext(Dispatchers.IO) {
        check(repository.restore()) { str(R.string.sign_in_to_a_matrix_account_first) }
        repository.openRoom(message.roomId).use { room ->
            (if (message.threadRoot == null) repository.timeline(room) else repository.threadTimeline(room, message.threadRoot)).use { timeline -> block(room, timeline) }
        }
    }

    /** The timeline's events while [block] runs; the first list has everything this device knows without asking. */
    private suspend fun <T> following(timeline: Timeline, block: suspend (Flow<List<EventTimelineItem>>) -> T): T {
        val events = mutableListOf<EventTimelineItem?>()
        val state = MutableStateFlow<List<EventTimelineItem>?>(null)
        val handle = timeline.addListener(object : TimelineListener {
            override fun onUpdate(diff: List<TimelineDiff>) {
                diff.forEach { change -> events.applyDiff(change) { it.asEvent() } }
                state.value = events.filterNotNull()
            }
        })
        return try { block(state.filterNotNull()) } finally { handle.close() }
    }

    /** Still to be sent, now or once a connection is back. What failed for good says so in the conversation. */
    private fun waiting(event: EventTimelineItem): Boolean = when (val state = event.localSendState) {
        is EventSendState.NotSentYet -> true
        is EventSendState.SendingFailed -> state.isRecoverable
        else -> false
    }

    /** A sent event has the homeserver's time, which may be a little behind this phone's. */
    private fun startedSince(event: EventTimelineItem, millis: Long): Boolean =
        event.localCreatedAt?.let { it.toLong() >= millis } ?: (event.timestamp.toLong() >= millis - CLOCK_DIFFERENCE_MS)

    private fun matches(event: EventTimelineItem, part: ScheduledPart): Boolean {
        val message = ((event.content as? TimelineItemContent.MsgLike)?.content?.kind as? MsgLikeKind.Message)?.content ?: return false
        fun file(name: String, caption: String?) =
            // A photo made smaller goes out as a .jpg.
            part.file != null && name.substringBeforeLast('.') == part.file.name.substringBeforeLast('.') && caption.orEmpty() == part.text.orEmpty()
        return when (val type = message.msgType) {
            is MessageType.Text -> part.file == null && type.content.body == part.text
            is MessageType.Image -> file(type.content.filename, type.content.caption)
            is MessageType.Video -> file(type.content.filename, type.content.caption)
            is MessageType.Audio -> file(type.content.filename, type.content.caption)
            is MessageType.File -> file(type.content.filename, type.content.caption)
            else -> false
        }
    }

    private companion object {
        const val RECENT_EVENTS = 30
        const val SETTLE_MS = 2_000L
        const val CLOCK_DIFFERENCE_MS = 10_000L
        const val SEND_TIMEOUT_MS = 30_000L
        const val ATTACHMENT_TIMEOUT_MS = 120_000L
    }
}
