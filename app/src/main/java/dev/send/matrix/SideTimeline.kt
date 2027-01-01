package dev.send.matrix

import kotlinx.coroutines.CancellationException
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
 * What every conversion of a side timeline depends on besides its item, read once per update rather than once
 * per item: this account, the room's trusted bridge bot, the phone's contacts behind bridged people, and the
 * language their texts are in, as the main timeline watches in `publishMessagesLocked`. The contacts are
 * compared by identity, as there: a new map is a change worth reconverting for, and comparing two maps entry
 * by entry on every receipt would cost what converting only what changed saves.
 */
internal class SideTimelineContext(
    val ownUserId: String?,
    private val trustedBot: String?,
    private val contacts: Any?,
    private val locales: String,
) {
    override fun equals(other: Any?): Boolean =
        other is SideTimelineContext && ownUserId == other.ownUserId && trustedBot == other.trustedBot &&
            contacts === other.contacts && locales == other.locales

    override fun hashCode(): Int =
        listOf(ownUserId, trustedBot, System.identityHashCode(contacts), locales).hashCode()
}

/**
 * A side timeline's items and what they converted to, index for index, so a change converts only the items it
 * touched and a change in [context] converts the whole list again. Built on [TimelineMirror], as the main
 * timeline is: a conversion that throws leaves the mirror in step with the SDK, the item still pending, and
 * the rest of the list is still put out; the pending item is tried again at the next change rather than
 * every later index landing on the wrong item or the whole thread freezing on one unreadable message.
 *
 * The context is read before converting and again after: [convert] is handed the snapshot it converts with,
 * so this account is asked once per update, and a context that changed while converting is caught by the
 * second read and converted for at once, instead of being recorded as what the rows were converted with
 * when some of them were not. A change during that second pass is left for the next update to catch, which
 * it does, because what is recorded is the snapshot the pass started with.
 */
internal class SideTimelineMirror<C, M>(
    private val convert: (TimelineItem, C) -> M?,
    private val context: () -> C,
    private val onFailure: (Exception) -> Unit = {},
) {
    /** One item's conversion; [pending] is the one instance no conversion returns. */
    private class Slot<M>(val value: M?)

    private val pending = Slot<M>(null)

    /** The snapshot the conversion running now converts with; only touched under this mirror's lock. */
    private var snapshot: C? = null

    private val mirror = TimelineMirror(
        pending = pending,
        convert = { item -> Slot(convert(item, checkNotNull(snapshot) { "no context read yet" })) },
    )

    /** What the rows as they stand were converted with; null while nothing has been converted for a context. */
    private var convertedContext: C? = null
    private var contextKnown = false

    /** A pass failed part-way with a context the rows do not all stand on, so the next one converts them all. */
    private var contextMixed = false

    /** The SDK's items, index for index, for looking one up by its message. */
    fun items(): List<TimelineItem> = synchronized(this) { mirror.items.toList() }

    /** Applies one batch of changes and returns what shows now, pending and rowless items left out. */
    fun update(diffs: List<TimelineDiff>): List<M> = synchronized(this) {
        val now = readContext()
        snapshot = now ?: convertedContext
        var failure = attempt { mirror.apply(diffs) }
        if (failure == null && now != null && (contextMixed || (contextKnown && now != convertedContext))) {
            // A context the rows were not converted with, or a pass that failed part-way between two,
            // needs the whole list again. The first list needs no such pass: it was converted above, with
            // [now]. Where the context could not be read at all, the rows stand as converted with the last
            // one that could, and the next update tries again.
            failure = attempt { mirror.reconvertAll() }
            if (failure == null) {
                convertedContext = now
                contextKnown = true
                contextMixed = false
            }
        } else if (failure == null && now != null && !contextKnown) {
            convertedContext = now
            contextKnown = true
        }
        if (failure == null && now != null) {
            val after = readContext()
            if (after != null && after != now) {
                snapshot = after
                failure = attempt { mirror.reconvertAll() }
                if (failure == null) {
                    convertedContext = after
                    contextKnown = true
                    contextMixed = false
                }
            }
        }
        if (failure != null && snapshot != convertedContext) contextMixed = true
        failure?.let(onFailure)
        mirror.slots.filter { it !== pending }.mapNotNull { it.value }
    }

    private fun readContext(): C? = try {
        context()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        onFailure(failure)
        null
    }

    private fun attempt(block: () -> Unit): Exception? = try {
        block()
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        failure
    }
}

/**
 * A timeline beside the conversation's own. [MatrixRepository.messages] mirrors one timeline for whichever window is
 * in front; this one belongs to whoever opened it and mirrors itself, so any number can be open (in the app and in
 * bubbles) without taking the conversation's place. Closing it stops the updates; what is still being sent through
 * [timeline] goes on.
 */
internal class SideTimeline(
    val timeline: Timeline,
    convert: (TimelineItem, SideTimelineContext) -> MatrixMessage?,
    context: () -> SideTimelineContext,
) : AutoCloseable {
    private val mirror = SideTimelineMirror(convert, context) { failure ->
        android.util.Log.w("SideTimeline", "A side timeline could not be converted whole", failure)
    }
    private val _messages = MutableStateFlow<List<MatrixMessage>>(emptyList())
    val messages: StateFlow<List<MatrixMessage>> = _messages.asStateFlow()
    private var handle: TaskHandle? = null

    suspend fun follow() {
        handle = timeline.addListener(object : TimelineListener {
            override fun onUpdate(diff: List<TimelineDiff>) {
                _messages.value = mirror.update(diff)
            }
        })
    }

    /** The timeline's own item for [messageId], such as a message that failed to send. */
    fun find(messageId: String): org.matrix.rustcomponents.sdk.EventTimelineItem? = mirror.items().firstNotNullOfOrNull { item ->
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

/**
 * Whose read receipts a timeline at [focus] follows. The conversation and its threads show who has read an
 * own message ("Read", "Seen by N"), so they follow everyone's. The pinned messages show a sender, a
 * preview and a time, never a receipt; tracking them there only turns every receipt in the room into a
 * timeline diff, a reconversion and a new list for a screen that cannot show the change.
 */
internal fun readReceiptTrackingFor(focus: TimelineFocus): TimelineReadReceiptTracking =
    if (focus is TimelineFocus.PinnedEvents) TimelineReadReceiptTracking.DISABLED
    else TimelineReadReceiptTracking.ALL_EVENTS

/** As the SDK's own default timeline, but looking at [focus] and following receipts as [readReceiptTrackingFor] says. */
internal fun timelineConfiguration(focus: TimelineFocus) = TimelineConfiguration(
    focus = focus,
    filter = TimelineFilter.All,
    internalIdPrefix = null,
    dateDividerMode = DateDividerMode.DAILY,
    trackReadReceipts = readReceiptTrackingFor(focus),
    reportUtds = false,
)
