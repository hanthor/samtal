package dev.send.matrix

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Sends that only say how things stand now (a read receipt for the newest message), coalesced: the first after a
 * quiet spell goes at once, so opening a conversation still clears its badge straight away, and any that follow
 * while more keep arriving are held for one trailing send — after [quietMillis] without another, and never held
 * longer than [maxWaitMillis]. Only the latest value per key is ever sent. A busy conversation watched on screen
 * otherwise sends one receipt (and re-reads and re-publishes the whole conversation list) per arriving message.
 */
internal class CoalescedSends<K, V>(
    private val quietMillis: Long,
    private val maxWaitMillis: Long,
    private val now: () -> Long,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val send: suspend (K, V) -> Unit,
) {
    private class Entry<V> {
        var lastSentAt: Long? = null
        var pending: V? = null
        var pendingSince = 0L
        var lastOfferAt = 0L
        var sending = false
        var flushWhenDone = false
        var timer: Job? = null
    }

    private val entries = HashMap<K, Entry<V>>()

    /** Offers [value] as the latest for [key]; sends it now, or holds it for the trailing send. */
    fun offer(key: K, value: V) {
        var toSend: V? = null
        synchronized(entries) {
            val entry = entries.getOrPut(key) { Entry() }
            val at = now()
            entry.lastOfferAt = at
            val last = entry.lastSentAt
            if (entry.pending == null && !entry.sending && (last == null || at - last >= quietMillis)) {
                entry.sending = true
                entry.lastSentAt = at
                toSend = value
            } else {
                if (entry.pending == null) entry.pendingSince = at
                entry.pending = value
                scheduleLocked(key, entry)
            }
        }
        toSend?.let { launchSend(key, it) }
    }

    /** Sends whatever is held for [key] now (leaving the conversation), or as soon as the send in flight lands. */
    fun flush(key: K) {
        var toSend: V? = null
        synchronized(entries) {
            val entry = entries[key] ?: return
            entry.timer?.cancel()
            entry.timer = null
            if (entry.sending) {
                entry.flushWhenDone = entry.pending != null
            } else if (entry.pending != null) {
                toSend = entry.pending
                entry.pending = null
                entry.sending = true
                entry.lastSentAt = now()
            }
        }
        toSend?.let { launchSend(key, it) }
    }

    /** [flush] for every key but [except]: moving to another conversation settles the one left behind. */
    fun flushOthers(except: K) {
        val keys = synchronized(entries) { entries.keys.filter { it != except } }
        keys.forEach(::flush)
    }

    /** Drops everything held (the session is closing); a send already in flight finishes. */
    fun cancelAll() = synchronized(entries) {
        entries.values.forEach { it.timer?.cancel(); it.pending = null; it.flushWhenDone = false }
        entries.clear()
    }

    private fun scheduleLocked(key: K, entry: Entry<V>) {
        entry.timer?.cancel()
        val deadline = minOf(entry.lastOfferAt + quietMillis, entry.pendingSince + maxWaitMillis)
        val wait = (deadline - now()).coerceAtLeast(0)
        entry.timer = scope.launch {
            delay(wait)
            var toSend: V? = null
            synchronized(entries) {
                val current = entries[key]
                if (current === entry && !entry.sending && entry.pending != null) {
                    toSend = entry.pending
                    entry.pending = null
                    entry.sending = true
                    entry.lastSentAt = now()
                    entry.timer = null
                }
            }
            toSend?.let { launchSend(key, it) }
        }
    }

    private fun launchSend(key: K, value: V) {
        scope.launch {
            try {
                send(key, value)
            } finally {
                var toSend: V? = null
                synchronized(entries) {
                    val entry = entries[key]
                    if (entry != null) {
                        entry.sending = false
                        if (entry.pending != null) {
                            if (entry.flushWhenDone || now() >= minOf(entry.lastOfferAt + quietMillis, entry.pendingSince + maxWaitMillis)) {
                                toSend = entry.pending
                                entry.pending = null
                                entry.flushWhenDone = false
                                entry.sending = true
                                entry.lastSentAt = now()
                                entry.timer?.cancel()
                                entry.timer = null
                            } else {
                                scheduleLocked(key, entry)
                            }
                        }
                    }
                }
                toSend?.let { launchSend(key, it) }
            }
        }
    }
}

/**
 * Which typing notices are worth handing to the SDK. The composer asks on every keystroke; the SDK itself only
 * sends when the state changes or the last notice is about to expire, but each ask is still a coroutine and an
 * FFI call. One conversation is typed in at a time, so only the last room asked about is remembered: a change of
 * state (or of room) always goes through, a repeated "typing" only once [refreshMillis] has passed — well inside
 * the notice's lifetime, so it is renewed before it can lapse — and a repeated "stopped" never needs sending.
 */
internal class TypingNotices(
    private val refreshMillis: Long,
    private val now: () -> Long,
) {
    private var room: java.lang.ref.WeakReference<Any>? = null
    private var typing = false
    private var sentAt = 0L

    @Synchronized
    fun shouldSend(room: Any, typing: Boolean): Boolean {
        val at = now()
        if (this.room?.get() === room && this.typing == typing && (!typing || at - sentAt < refreshMillis)) return false
        this.room = java.lang.ref.WeakReference(room)
        this.typing = typing
        sentAt = at
        return true
    }
}

/**
 * Whether sending a read receipt for a conversation is worth re-reading its summary and re-publishing the
 * whole conversation list for. That refresh exists to clear the badge without waiting for the next list
 * diff; where the list already shows the conversation read — no unread count, no marked-unread — there is
 * no badge to clear, and the refresh only re-converts the room and puts the whole list together again
 * (several passes over every conversation, and a new list for every collector) to publish what already
 * shows. A conversation the list does not show at all still refreshes: unknown is not read. What the
 * refresh would also have brought forward early — a newer snippet, a changed name — arrives with the list
 * diff sync already owes, behind the open conversation where it cannot be seen yet.
 */
internal fun receiptRefreshNeeded(shownUnreadCount: Int?, shownMarkedUnread: Boolean): Boolean =
    shownUnreadCount == null || shownUnreadCount > 0 || shownMarkedUnread
