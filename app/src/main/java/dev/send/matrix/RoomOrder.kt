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

/**
 * Whether a conversation the classic sync changed still needs its newest message read from the store (a whole
 * timeline), given what the list showed ([shownTime], [shownUnread]; null unread where it wasn't listed) and what
 * re-reading its summary just gave ([refreshedTime], [refreshedUnread]).
 *
 * A summary with no time needs the read, as before. A summary whose time moved on is the SDK's own newest message,
 * so it is shown as it is. What is left is a change the summary does not explain: more unread than before with the
 * time standing still is a message the SDK did not work out, and that needs the read. A change with neither (a
 * typing notice, a receipt, a name) needs none; the caller keeps such a conversation in mind and checks it when
 * its row is shown, in case the message was one's own from elsewhere or already read there.
 */
internal fun needsNewestRead(shownTime: Long?, shownUnread: Int?, refreshedTime: Long?, refreshedUnread: Int): Boolean = when {
    refreshedTime == null -> true
    shownTime != null && refreshedTime > shownTime -> false
    else -> shownUnread != null && refreshedUnread > shownUnread
}
