package dev.send.matrix

import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem

/** Applies one change of an SDK timeline to a list that mirrors it index for index, each item put through [convert] once. */
internal fun <T> MutableList<T>.applyDiff(diff: TimelineDiff, convert: (TimelineItem) -> T) {
    when (diff) {
        is TimelineDiff.Reset -> { clear(); addAll(diff.values.map(convert)) }
        is TimelineDiff.Append -> addAll(diff.values.map(convert))
        is TimelineDiff.PushBack -> add(convert(diff.value))
        is TimelineDiff.PushFront -> add(0, convert(diff.value))
        is TimelineDiff.Insert -> add(diff.index.toInt().coerceIn(0, size), convert(diff.value))
        is TimelineDiff.Set -> if (diff.index.toInt() in indices) this[diff.index.toInt()] = convert(diff.value)
        is TimelineDiff.Remove -> if (diff.index.toInt() in indices) removeAt(diff.index.toInt())
        is TimelineDiff.Truncate -> while (size > diff.length.toInt()) removeAt(lastIndex)
        is TimelineDiff.PopBack -> if (isNotEmpty()) removeAt(lastIndex)
        is TimelineDiff.PopFront -> if (isNotEmpty()) removeAt(0)
        is TimelineDiff.Clear -> clear()
    }
}

/**
 * A timeline mirrored index for index, each item put through [convert] once — when it arrives, or is set in place
 * of another — instead of the whole list being converted again for every change: one new message in a conversation
 * of thousands converts that message, not the thousands. Publishing still copies the converted values into a new
 * list, so what is saved is the conversion, not the copy.
 *
 * Most converted values stand on their own. Where some depend on their neighbours (a call row on the call
 * memberships around it), [affectsContextual] says whether a value coming or going can change those, and
 * [refreshContextual] then puts them right: once per batch of changes, and only when such a value came or went.
 * [pending] marks a value not converted yet, so [convert] must never return it.
 *
 * Not thread-safe: the caller holds its lock, as it did for the list this replaces.
 */
internal class TimelineMirror<T>(
    private val pending: T,
    private val convert: (TimelineItem) -> T,
    private val affectsContextual: (old: T?, new: T?) -> Boolean = { _, _ -> false },
    private val refreshContextual: (MutableList<T>) -> Unit = {},
) {
    /** The SDK's items, index for index. */
    val items = mutableListOf<TimelineItem>()

    /** What each item converted to, at the same index; [pending] while it hasn't been converted yet. */
    val slots = mutableListOf<T>()

    /** A neighbour-dependent value came or went since [refreshContextual] last ran. */
    private var contextualStale = false

    fun clear() {
        items.clear()
        slots.clear()
        contextualStale = false
    }

    /** Converts everything again, for a change outside the timeline that every value depends on. */
    fun reconvertAll() {
        slots.fill(pending)
        convertPending()
    }

    /**
     * Converts whatever is still [pending]. Conversion waits until a whole batch has been applied to [items], so
     * a conversion that throws leaves the mirror in step with the SDK and is tried again at the next change,
     * rather than every later index landing on the wrong item.
     */
    fun convertPending() {
        for (index in slots.indices) {
            if (slots[index] !== pending) continue
            val slot = convert(items[index])
            slots[index] = slot
            if (affectsContextual(null, slot)) contextualStale = true
        }
        if (contextualStale) {
            refreshContextual(slots)
            contextualStale = false
        }
    }

    fun apply(diffs: List<TimelineDiff>) {
        fun leaving(slot: T) {
            if (slot !== pending && affectsContextual(slot, null)) contextualStale = true
        }
        fun insert(index: Int, values: List<TimelineItem>) {
            items.addAll(index, values)
            slots.addAll(index, List(values.size) { pending })
        }
        fun removeAt(index: Int) {
            leaving(slots[index])
            items.removeAt(index)
            slots.removeAt(index)
        }
        for (diff in diffs) {
            when (diff) {
                is TimelineDiff.Reset -> { clear(); insert(0, diff.values) }
                is TimelineDiff.Append -> insert(items.size, diff.values)
                is TimelineDiff.PushBack -> insert(items.size, listOf(diff.value))
                is TimelineDiff.PushFront -> insert(0, listOf(diff.value))
                is TimelineDiff.Insert -> insert(diff.index.toInt().coerceIn(0, items.size), listOf(diff.value))
                is TimelineDiff.Set -> {
                    val index = diff.index.toInt()
                    if (index in items.indices) {
                        leaving(slots[index])
                        items[index] = diff.value
                        slots[index] = pending
                    }
                }
                is TimelineDiff.Remove -> if (diff.index.toInt() in items.indices) removeAt(diff.index.toInt())
                is TimelineDiff.PopBack -> if (items.isNotEmpty()) removeAt(items.lastIndex)
                is TimelineDiff.PopFront -> if (items.isNotEmpty()) removeAt(0)
                is TimelineDiff.Truncate -> {
                    val length = diff.length.toInt().coerceAtLeast(0)
                    if (length < items.size) {
                        for (index in length until items.size) leaving(slots[index])
                        items.subList(length, items.size).clear()
                        slots.subList(length, slots.size).clear()
                    }
                }
                is TimelineDiff.Clear -> clear()
            }
        }
        convertPending()
    }
}
