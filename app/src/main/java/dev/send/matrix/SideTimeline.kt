package dev.send.matrix

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.DateDividerMode
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineConfiguration
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineFilter
import org.matrix.rustcomponents.sdk.TimelineFocus
import org.matrix.rustcomponents.sdk.TimelineItem
import org.matrix.rustcomponents.sdk.TimelineListener
import uniffi.matrix_sdk_ui.TimelineReadReceiptTracking

/**
 * A timeline beside the conversation's own. [MatrixRepository.messages] mirrors one timeline for whichever window is
 * in front; this one belongs to whoever opened it and mirrors itself, so any number can be open (in the app and in
 * bubbles) without taking the conversation's place. Closing it stops the updates; what is still being sent through
 * [timeline] goes on.
 */
internal class SideTimeline(val timeline: Timeline, private val toMessages: (List<TimelineItem>) -> List<MatrixMessage>) : AutoCloseable {
    private val items = mutableListOf<TimelineItem>()
    private val _messages = MutableStateFlow<List<MatrixMessage>>(emptyList())
    val messages: StateFlow<List<MatrixMessage>> = _messages.asStateFlow()
    private var handle: TaskHandle? = null

    suspend fun follow() {
        handle = timeline.addListener(object : TimelineListener {
            override fun onUpdate(diff: List<TimelineDiff>) {
                _messages.value = synchronized(items) {
                    diff.forEach(items::applyDiff)
                    toMessages(items)
                }
            }
        })
    }

    /** The timeline's own item for [messageId], such as a message that failed to send. */
    fun find(messageId: String): org.matrix.rustcomponents.sdk.EventTimelineItem? = synchronized(items) { items.toList() }.firstNotNullOfOrNull { item ->
        item.asEvent()?.takeIf {
            when (val id = it.eventOrTransactionId) {
                is EventOrTransactionId.EventId -> id.eventId == messageId
                is EventOrTransactionId.TransactionId -> id.transactionId == messageId
            }
        }
    }

    /** Loads older messages until [eventId] is among them; false when the start came first. */
    suspend fun loadUntil(eventId: String, maxPages: Int = 40): Boolean = withContext(Dispatchers.IO) {
        repeat(maxPages) {
            if (messages.value.any { it.id == eventId }) return@withContext true
            if (timeline.paginateBackwards(50u.toUShort())) return@withContext messages.value.any { it.id == eventId }
        }
        messages.value.any { it.id == eventId }
    }

    override fun close() {
        handle?.cancel()
        handle?.close()
        handle = null
    }
}

/** As the SDK's own default timeline, which also follows everyone's read receipts, but looking at [focus]. */
internal fun timelineConfiguration(focus: TimelineFocus) = TimelineConfiguration(
    focus = focus,
    filter = TimelineFilter.All,
    internalIdPrefix = null,
    dateDividerMode = DateDividerMode.DAILY,
    trackReadReceipts = TimelineReadReceiptTracking.ALL_EVENTS,
    reportUtds = false,
)

private fun MutableList<TimelineItem>.applyDiff(diff: TimelineDiff) {
    when (diff) {
        is TimelineDiff.Reset -> {
            clear()
            addAll(diff.values)
        }
        is TimelineDiff.Append -> addAll(diff.values)
        is TimelineDiff.PushBack -> add(diff.value)
        is TimelineDiff.PushFront -> add(0, diff.value)
        is TimelineDiff.Insert -> add(diff.index.toInt().coerceIn(0, size), diff.value)
        is TimelineDiff.Set -> if (diff.index.toInt() in indices) this[diff.index.toInt()] = diff.value
        is TimelineDiff.Remove -> if (diff.index.toInt() in indices) removeAt(diff.index.toInt())
        is TimelineDiff.PopBack -> if (isNotEmpty()) removeAt(lastIndex)
        is TimelineDiff.PopFront -> if (isNotEmpty()) removeAt(0)
        is TimelineDiff.Truncate -> if (diff.length.toInt() < size) subList(diff.length.toInt(), size).clear()
        is TimelineDiff.Clear -> clear()
    }
}
