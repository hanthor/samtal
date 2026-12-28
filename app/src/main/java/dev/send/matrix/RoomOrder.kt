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

/** When a changed conversation's newest message is read from the store (a whole timeline): now, when its row is shown, or not at all. */
internal enum class NewestCheck { NOW, WHEN_SHOWN, NONE }

/**
 * Which of those a conversation the classic sync changed needs, given what the list showed ([shownTime],
 * [shownUnread], [shownSnippet]; null unread where it wasn't listed) and what re-reading its summary just gave
 * ([refreshedTime], [refreshedUnread], [refreshedSnippet]). The SDK's summary carries no event id, so the time and
 * the snippet together are what say whether it worked the newest message out. [latestEventsLost] is the SDK having
 * stopped doing so for the session; [storeRead] is the snippet shown coming from a store read of our own, which
 * stands over the SDK's summary and can hide an edit or redaction of that message from it.
 *
 * A summary with no time needs the read now, as before, and so does one with a time but no snippet while unread
 * rose, arrived already unread, or lost the snippet it showed: there is a message the summary isn't showing. A summary whose time moved on — including one that had no
 * time and gained one — is the SDK's own newest message, shown as it is. At the same time, a changed snippet is
 * the SDK's own edit, redaction or same-millisecond message, likewise shown; more unread with the snippet standing
 * still is a message the SDK did not work out, read now. What is left explains nothing (a typing notice, a
 * receipt, a name, or a message of one's own from elsewhere, one already read there, or an edit hidden under a
 * store-read snippet): no timeline for it unless the SDK may have missed it or a store read may be hiding it, and
 * then only when the row is shown, where stale would be seen.
 */
internal fun newestCheck(
    shownTime: Long?,
    shownUnread: Int?,
    shownSnippet: String?,
    refreshedTime: Long?,
    refreshedUnread: Int,
    refreshedSnippet: String?,
    latestEventsLost: Boolean,
    storeRead: Boolean,
): NewestCheck = when {
    refreshedTime == null -> NewestCheck.NOW
    // Before the newly-listed case below: a conversation that arrives (or gains a time) with unread
    // messages but no snippet would otherwise keep its blank row for good, nothing later asking again.
    refreshedSnippet == null && refreshedUnread > 0 &&
        (shownUnread == null || refreshedUnread > shownUnread || shownSnippet != null) -> NewestCheck.NOW
    shownUnread == null -> NewestCheck.NONE
    shownTime == null || refreshedTime > shownTime -> NewestCheck.NONE
    refreshedTime < shownTime -> if (latestEventsLost || storeRead) NewestCheck.WHEN_SHOWN else NewestCheck.NONE
    refreshedSnippet != shownSnippet -> NewestCheck.NONE
    refreshedUnread > shownUnread -> NewestCheck.NOW
    latestEventsLost || storeRead -> NewestCheck.WHEN_SHOWN
    else -> NewestCheck.NONE
}
