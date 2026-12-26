package dev.send.matrix

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomListEntriesUpdate

private const val FIRST_STEP = 40
private const val AT_ONCE = 8

/**
 * Turns the elements into what [convert] makes of them, a few at a time, and hands them to [step] in their order: few
 * first, so that there is something to show at once, then twice as many each time. [step] is told whether more follow.
 */
internal suspend fun <A, B> List<A>.convertInSteps(convert: suspend (A) -> B, step: (converted: List<B>, more: Boolean) -> Unit) {
    var from = 0
    var size = FIRST_STEP
    while (from < this.size) {
        val until = minOf(from + size, this.size)
        val converted = ArrayList<B>(until - from)
        for (some in subList(from, until).chunked(AT_ONCE)) converted += coroutineScope { some.map { async { convert(it) } }.awaitAll() }
        step(converted, until < this.size)
        from = until
        size *= 2
    }
}

/**
 * Applies the SDK's changes to a list of rooms, turning each into what the list holds with [convert]. [grown] is called
 * now and then while many are being added.
 */
internal suspend fun <T> MutableList<T>.applyUpdates(updates: List<RoomListEntriesUpdate>, grown: () -> Unit = {}, convert: suspend (Room) -> T) {
    suspend fun addRooms(rooms: List<Room>) = rooms.convertInSteps(convert) { converted, more ->
        addAll(converted)
        if (more) grown()
    }
    for (update in updates) {
        when (update) {
            is RoomListEntriesUpdate.Reset -> {
                clear()
                addRooms(update.values)
            }
            is RoomListEntriesUpdate.Append -> addRooms(update.values)
            is RoomListEntriesUpdate.PushBack -> add(convert(update.value))
            is RoomListEntriesUpdate.PushFront -> add(0, convert(update.value))
            is RoomListEntriesUpdate.Insert -> add(update.index.toInt().coerceIn(0, size), convert(update.value))
            is RoomListEntriesUpdate.Set -> {
                val index = update.index.toInt()
                if (index in indices) this[index] = convert(update.value)
            }
            is RoomListEntriesUpdate.Remove -> {
                val index = update.index.toInt()
                if (index in indices) removeAt(index)
            }
            is RoomListEntriesUpdate.PopBack -> if (isNotEmpty()) removeAt(lastIndex)
            is RoomListEntriesUpdate.PopFront -> if (isNotEmpty()) removeAt(0)
            is RoomListEntriesUpdate.Truncate -> {
                val length = update.length.toInt().coerceAtLeast(0)
                if (length < size) subList(length, size).clear()
            }
            RoomListEntriesUpdate.Clear -> clear()
        }
    }
}
