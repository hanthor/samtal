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
