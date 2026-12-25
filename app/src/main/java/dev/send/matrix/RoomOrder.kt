package dev.send.matrix

/**
 * [rooms] in the order of the times they show, what is still being sent first. A conversation without a time stays
 * behind the one it came after.
 */
internal fun newestFirst(rooms: List<MatrixRoom>): List<MatrixRoom> {
    var time = Long.MAX_VALUE
    return rooms.map { room ->
        time = room.lastTimestampMillis ?: time
        Triple(room.lastMessageSending || room.lastMessageFailed, time, room)
    }.sortedWith(compareByDescending<Triple<Boolean, Long, MatrixRoom>> { it.first }.thenByDescending { it.second }).map { it.third }
}
