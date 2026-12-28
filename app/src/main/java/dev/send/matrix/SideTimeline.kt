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
internal class SideTimeline(
    val timeline: Timeline,
    private val convert: (TimelineItem) -> MatrixMessage?,
    /** What every conversion depends on besides its item; a change converts the whole list again, as the main timeline does. */
    private val context: () -> Any? = { null },
) : AutoCloseable {
    private val items = mutableListOf<TimelineItem>()
    /** What each of [items] converted to, index for index, so a change converts only the items it touched. */
    private val converted = mutableListOf<MatrixMessage?>()
    private var convertedContext: Any? = null
    private var contextKnown = false
    private val _messages = MutableStateFlow<List<MatrixMessage>>(emptyList())
    val messages: StateFlow<List<MatrixMessage>> = _messages.asStateFlow()
    private var handle: TaskHandle? = null

    suspend fun follow() {
        handle = timeline.addListener(object : TimelineListener {
            override fun onUpdate(diff: List<TimelineDiff>) {
                _messages.value = synchronized(items) {
                    for (change in diff) {
                        items.applyDiff(change) { it }
                        converted.applyDiff(change, convert)
                    }
                    val now = context()
                    if (!contextKnown || now != convertedContext) {
                        // The first list was converted above already; only a later change of context needs it all again.
                        if (contextKnown) for (index in items.indices) converted[index] = convert(items[index])
                        convertedContext = now
                        contextKnown = true
                    }
                    converted.filterNotNull()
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

