package dev.send.matrix.notifications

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
    /** Locked conversations: nothing outside Send names them. */
    val lockedRooms: Set<String> = emptySet(),
) {
    fun contentFor(roomId: String): NotificationContent = if (roomId in lockedRooms) NotificationContent.Hidden else content

    /** Reply, Mark as read, Accept and Decline act as the user, so with the app lock on they are left to Send itself. */
    val allowsActions: Boolean get() = !appLock

    /** Whether [roomId] may be named by the launcher and the share sheet, and float as a bubble. */
    fun allowsShortcut(roomId: String): Boolean = !appLock && contentFor(roomId) != NotificationContent.Hidden

    fun apply(message: ParsedNotification.Message): ParsedNotification.Message = when (contentFor(message.roomId)) {
        NotificationContent.Full -> message
        NotificationContent.Name -> message.copy(body = HIDDEN_BODY)
        NotificationContent.Hidden -> message.copy(body = HIDDEN_BODY, senderId = HIDDEN_ID, senderName = "Send", roomName = "Send", isGroup = false)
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
