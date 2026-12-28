package dev.send.matrix

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomListEntriesUpdate

private const val FIRST_STEP = 40
private const val AT_ONCE = 8

/** Pages of conversations asked for beyond the ones shown, while the homeserver hasn't said how many there are. */
private const val PAGES_AHEAD = 9

/** Most pages asked for in one go, so a huge account (or a homeserver claiming one) can't tie up the list asking. */
private const val PAGES_AT_ONCE = 50

/**
 * How many conversations the list should be allowed to hold: all of them once the homeserver has said how many there
 * are ([roomsOnServer], spaces included), and well ahead of the [shown] ones until then. Asking one page at a time
 * instead made a large account's list arrive in page-sized pieces, each shown and laid out anew, long after the SDK
 * already had the conversations on the phone. A count of none (or less, if the SDK's unsigned count overflowed on its
 * way here) is taken as not known yet, so the list keeps asking ahead rather than stopping short.
 */
internal fun roomListTarget(shown: Int, roomsOnServer: Int?, pageSize: Int): Int {
    // A page size of none (or less) is a caller gone wrong, not a reason to divide by it.
    val page = pageSize.coerceAtLeast(1)
    fun pagesFor(count: Int): Int {
        val rounded = (count.toLong().coerceAtLeast(0) + page - 1) / page * page
        return rounded.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    val known = roomsOnServer?.takeIf { it > 0 }
    if (known != null) return pagesFor(known)
    val ahead = pagesFor(shown.coerceAtLeast(1)).toLong() + PAGES_AHEAD.toLong() * page
    return ahead.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/**
 * Pages still to ask for to reach [target] from [limit], at most [PAGES_AT_ONCE] of them: the rest are asked for as
 * those conversations arrive and the list grows, or a little later if they are slow coming.
 */
internal fun roomListPagesToAsk(target: Int, limit: Int, pageSize: Int): Int =
    ((target.toLong() - limit) / pageSize.coerceAtLeast(1)).coerceIn(0, PAGES_AT_ONCE.toLong()).toInt()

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
