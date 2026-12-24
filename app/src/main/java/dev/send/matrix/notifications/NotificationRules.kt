package dev.send.matrix.notifications

import dev.send.matrix.splitAccountKey

/** Settings → Privacy: what Send's notifications say. */
enum class NotificationContent(val label: String) {
    Full("Name and message"),
    Name("Name only"),
    Hidden("Neither"),
}

/** What Send may show outside its own screens. */
internal data class NotificationRules(
    val content: NotificationContent = NotificationContent.Full,
    /** The app lock is on, whether or not Send is unlocked right now. */
    val appLock: Boolean = false,
    /** Locked conversations: nothing outside Send names them. By their account's key for the whole phone, by room ID in [of]. */
    val lockedRooms: Set<String> = emptySet(),
) {
    /** The rules as [accountId] has them, asked by its room IDs. */
    fun of(accountId: String): NotificationRules =
        copy(lockedRooms = lockedRooms.map(::splitAccountKey).filter { it.first == accountId }.mapTo(HashSet()) { it.second })

    fun contentFor(roomId: String): NotificationContent = if (roomId in lockedRooms) NotificationContent.Hidden else content

    /** Reply, Mark as read, Accept and Decline act as the user, so with the app lock on they are left to Send itself. */
    val allowsActions: Boolean get() = !appLock

    /** Whether answering a call shows only the call: the conversation behind it would ask to be unlocked. */
    fun answersAlone(roomId: String): Boolean = appLock || roomId in lockedRooms

    /** Whether [roomId] may be named by the launcher and the share sheet, and float as a bubble. */
    fun allowsShortcut(roomId: String): Boolean = !appLock && contentFor(roomId) != NotificationContent.Hidden

    fun apply(message: ParsedNotification.Message): ParsedNotification.Message = when (contentFor(message.roomId)) {
        NotificationContent.Full -> message
        NotificationContent.Name -> message.copy(body = HIDDEN_BODY)
        NotificationContent.Hidden -> message.copy(body = HIDDEN_BODY, senderId = HIDDEN_ID, senderName = "Samtal", roomName = "Samtal", isGroup = false)
    }

    /** The user's own reply, as it is added to its conversation's notification. */
    fun ownText(roomId: String, text: String): String = if (contentFor(roomId) == NotificationContent.Full) text else "Reply sent"

    /** A call still rings and can be answered; [HIDDEN_CALLER] stands in for who it is until then. */
    fun apply(call: ParsedNotification.IncomingCall): ParsedNotification.IncomingCall =
        if (contentFor(call.roomId) != NotificationContent.Hidden) call else call.copy(callerId = HIDDEN_ID, callerName = HIDDEN_CALLER, roomName = "")

    companion object {
        const val HIDDEN_BODY = "New message"
        const val HIDDEN_CALLER = "Someone"
        const val HIDDEN_ID = "hidden"
    }
}
