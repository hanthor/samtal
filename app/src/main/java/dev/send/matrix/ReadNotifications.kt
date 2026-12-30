package dev.send.matrix

/**
 * When it is worth asking Android which message notifications are up, to take away the ones read since
 * ([MatrixRepository.clearReadNotifications]).
 *
 * That ask is an IPC that parcels every notification up, a `MessagingStyle` extraction per message
 * notification, and then a room lookup and up to four receipt reads in the SDK per one shown — and it was
 * made on every publish of the conversation list while Send was on screen, which a sync burst or a busy
 * account brings many times over with nothing read in between. At twenty notifications up, a hundred
 * publishes were a hundred IPCs and up to eight thousand receipt reads to learn the same thing.
 *
 * What a check can find new is a conversation becoming read, which the list itself usually shows: its
 * unread count or marked-unread flag going, or a newer message arriving in one still unread. So a check
 * runs when the unread conversations have changed since the last one, and otherwise at most once in
 * [recheckMillis]. The bound covers what the list can't show — a conversation marked unread by hand and
 * read on another device (its flag stays), or a thread whose conversation was read elsewhere while the
 * thread itself stays unread in the list — and the caller waits it out ([recheckInMillis]) rather than
 * hoping for another publish, as none may come. Walking the list for this is a field read per
 * conversation, no list built.
 */
internal class ReadNotificationGate(private val recheckMillis: Long = RECHECK_MS) {
    private var lastFingerprint: Long? = null
    private var lastCheckedAtMillis = 0L

    /** Whether to check now, for the list as [rooms] shows it at [nowMillis]; a yes is remembered. */
    @Synchronized
    fun shouldCheck(rooms: List<MatrixRoom>, nowMillis: Long): Boolean {
        val fingerprint = unreadFingerprint(rooms)
        if (fingerprint == lastFingerprint && nowMillis - lastCheckedAtMillis < recheckMillis) return false
        lastFingerprint = fingerprint
        lastCheckedAtMillis = nowMillis
        return true
    }

    /** How long after a no from [shouldCheck] until the bound lets a check run anyway. */
    @Synchronized
    fun recheckInMillis(nowMillis: Long): Long = (lastCheckedAtMillis + recheckMillis - nowMillis).coerceAtLeast(0)

    private companion object {
        const val RECHECK_MS = 30_000L
    }
}

/**
 * The unread conversations of [rooms] as one number: which they are, how much is unread in each, whether
 * they are marked unread, and when their newest message came. Order-independent, as the list reorders
 * for reasons that have nothing to do with what is unread.
 */
internal fun unreadFingerprint(rooms: List<MatrixRoom>): Long {
    var sum = 0L
    var xor = 0L
    for (room in rooms) {
        if (!room.isUnread) continue
        var hash = room.id.hashCode().toLong()
        hash = hash * 31 + room.unreadCount
        hash = hash * 31 + if (room.markedUnread) 1 else 0
        hash = hash * 31 + (room.lastTimestampMillis ?: 0L)
        sum += hash
        xor = xor xor hash
    }
    return sum * 31 + xor
}
