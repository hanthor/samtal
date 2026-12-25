package dev.send.matrix

/** The newest message of a conversation as the list shows it; [encrypted] while it can't be read here. */
internal class NewestMessage(val text: FormattedText, val timeMillis: Long, val own: Boolean, val encrypted: Boolean)

/**
 * [rooms] in the order of the times they show, what is still being sent first and what has no time last: the classic
 * sync tells nothing of when a conversation was active, so the SDK's place for one without a time is by its name.
 */
internal fun newestFirst(rooms: List<MatrixRoom>): List<MatrixRoom> = rooms.sortedWith(
    compareByDescending<MatrixRoom> { it.lastMessageSending || it.lastMessageFailed }.thenByDescending { it.lastTimestampMillis ?: Long.MIN_VALUE },
)
