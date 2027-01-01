package dev.send.matrix

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.EmbeddedEventDetails
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.EventTimelineItem
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.ThreadListEntriesListener
import org.matrix.rustcomponents.sdk.ThreadListItemEvent
import org.matrix.rustcomponents.sdk.ThreadListUpdate
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.matrix.rustcomponents.sdk.TimelineItemContent.MsgLike

/** One message of a thread, as far as a preview needs it. */
data class ThreadReply(val eventId: String?, val sender: String, val own: Boolean, val text: String, val timestampMillis: Long)

/** The thread under a message: how many replies, and the newest of them when it is known. */
data class MessageThread(val replies: Int, val latest: ThreadReply?)

/** A thread as listed for its conversation; [root] is the message it is under. */
internal data class ConversationThread(val root: ThreadReply, val thread: MessageThread) {
    val rootId: String get() = root.eventId.orEmpty()
}

/** "1 reply", "3 replies". */
internal fun repliesLabel(replies: Int) = plural(R.plurals.replies_2, replies)

/** Where a thread's unsent text is kept among the conversations' drafts. */
internal fun threadDraftKey(roomId: String, rootId: String) = "$roomId/$rootId"

/** The relation that puts an event sent as raw JSON into a thread; apps without threads show it as a reply to [latestId]. */
internal fun threadRelation(rootId: String, latestId: String): org.json.JSONObject = org.json.JSONObject()
    .put("rel_type", "m.thread")
    .put("event_id", rootId)
    .put("is_falling_back", true)
    .put("m.in_reply_to", org.json.JSONObject().put("event_id", latestId))

private fun nameOf(profile: ProfileDetails, userId: String) = BridgedContacts.name(userId, (profile as? ProfileDetails.Ready)?.displayName?.takeIf { it.isNotBlank() }) ?: userId

/** The SDK's summary of the thread under [event]; null when it has none. */
internal fun threadUnder(event: EventTimelineItem, ownUserId: String?, describe: (TimelineItemContent) -> String?): MessageThread? {
    val summary = (event.content as? MsgLike)?.content?.threadSummary ?: return null
    val replies = summary.numReplies().toInt()
    if (replies <= 0) return null
    val latest = summary.latestEvent() as? EmbeddedEventDetails.Ready
    return MessageThread(
        replies,
        latest?.let {
            ThreadReply(
                eventId = (it.eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId,
                sender = nameOf(it.senderProfile, it.sender),
                own = it.sender == ownUserId,
                text = describe(it.content) ?: str(R.string.message),
                timestampMillis = it.timestamp.toLong(),
            )
        },
    )
}

/**
 * The conversation's threads, last answered first: those the homeserver [listed], brought up to date by the loaded
 * [messages], which know of new threads and replies first.
 */
internal fun currentThreads(listed: List<ConversationThread>, messages: List<MatrixMessage>): List<ConversationThread> {
    val threads = listed.associateByTo(LinkedHashMap()) { it.rootId }
    for (message in messages) {
        val thread = message.thread ?: continue
        val known = threads[message.id]?.thread
        val newer = known == null || (thread.latest?.timestampMillis ?: 0) >= (known.latest?.timestampMillis ?: 0)
        if (newer) {
            // The list shows two lines of the root; keeping a whole long message for it is waste.
            val root = ThreadReply(message.id, message.senderName ?: message.sender, message.own, messagePreviewText(message).take(PREVIEW_TEXT_CHARS), message.timestampMillis)
            threads[message.id] = ConversationThread(root, thread)
        }
    }
    return threads.values.sortedByDescending { it.thread.latest?.timestampMillis ?: it.root.timestampMillis }
}

/**
 * Which threads' read receipts still have to be asked for. Asking is two store calls per thread
 * (read and read-private), and the open conversation republishes on every event in it, a reaction
 * elsewhere included: five hundred never-opened threads were a thousand calls per publish. A
 * thread whose newest reply is the one already checked keeps its answer; only a new reply in it,
 * its waiting mark being cleared elsewhere (read on another device), or a fresh [recheck] token
 * (the conversation opened, the app resumed) asks again, and then only for the threads that need it.
 */
internal class ThreadReceiptGate {
    private var lastRecheck: Int? = null
    /** Root to its newest reply's time and when it was read then. */
    private val checked = HashMap<String, Pair<Long, Long>>()
    /** Threads last found waiting, so a waiting mark cleared elsewhere is noticed. */
    private val noted = HashSet<String>()

    /** Of [candidates] (root to newest reply's time), the roots to ask about now. */
    fun askFor(candidates: List<Pair<String, Long>>, waiting: Set<String>, recheck: Int): List<String> {
        if (lastRecheck != recheck) {
            checked.clear()
            lastRecheck = recheck
        }
        val roots = candidates.mapTo(HashSet()) { it.first }
        checked.keys.retainAll(roots)
        noted.retainAll(roots)
        return candidates.filter { (root, latest) ->
            val known = checked[root]
            known == null || known.first != latest || (root in noted && root !in waiting && known.second < latest)
        }.map { it.first }
    }

    /** Keeps what asking about [root] said: read up to [readAt], and whether it waits. */
    fun remember(root: String, latest: Long, readAt: Long, waits: Boolean) {
        checked[root] = latest to readAt
        if (waits) noted += root else noted -= root
    }

    /** When [root] was read, for the newest reply at [latest] already checked; null when it wasn't. */
    fun readAt(root: String, latest: Long): Long? = checked[root]?.takeIf { it.first == latest }?.second
}

/**
 * Threads already described for the list, by root. Every update of the list re-described every
 * thread in it (root and newest reply parsed as previews: two hundred parses for a hundred
 * threads when one reply arrived); one whose key says nothing changed is handed back as it was.
 * The key carries the events' contents, so an edit still shows, and the resolved names, so a
 * bridged contact renamed still shows.
 */
internal class DescribedThreads {
    private val kept = HashMap<String, Pair<Any, ConversationThread>>()

    fun thread(rootId: String, key: Any, make: () -> ConversationThread): ConversationThread {
        kept[rootId]?.let { (keptKey, thread) -> if (keptKey == key) return thread }
        // Bounded: a list paged far enough starts over rather than holding every preview.
        if (kept.size >= MAX_KEPT) kept.clear()
        return make().also { kept[rootId] = key to it }
    }

    /** Forgets threads the list no longer has. */
    fun retain(rootIds: Collection<String>) = kept.keys.retainAll(rootIds.toSet())

    private companion object {
        const val MAX_KEPT = 512
    }
}

/** A conversation's threads as the homeserver lists them, a page at a time; new replies to those listed come in by themselves. */
internal class RoomThreads(room: Room, private val describe: (TimelineItemContent) -> String?) : AutoCloseable {
    private val service = room.threadListService()
    private val described = DescribedThreads()
    private val _threads = MutableStateFlow<List<ConversationThread>>(emptyList())
    val threads: StateFlow<List<ConversationThread>> = _threads.asStateFlow()
    private val handle: TaskHandle = service.subscribeToItemsUpdates(object : ThreadListEntriesListener {
        override fun onUpdate(diff: List<ThreadListUpdate>) = publish()
    })

    private fun publish() {
        val items = service.items()
        described.retain(items.map { it.rootEvent.eventId })
        _threads.value = items.map { item ->
            val key = listOf(
                item.rootEvent.eventId, item.rootEvent.sender, nameOf(item.rootEvent.senderProfile, item.rootEvent.sender),
                item.rootEvent.isOwn, item.rootEvent.timestamp, item.rootEvent.content, item.numReplies,
                item.latestEvent?.eventId, item.latestEvent?.sender,
                item.latestEvent?.let { nameOf(it.senderProfile, it.sender) },
                item.latestEvent?.isOwn, item.latestEvent?.timestamp, item.latestEvent?.content,
            )
            described.thread(item.rootEvent.eventId, key) {
                ConversationThread(reply(item.rootEvent), MessageThread(item.numReplies.toInt(), item.latestEvent?.let(::reply)))
            }
        }
    }

    private fun reply(event: ThreadListItemEvent) =
        ThreadReply(event.eventId, nameOf(event.senderProfile, event.sender), event.isOwn, event.content?.let(describe) ?: str(R.string.message), event.timestamp.toLong())

    /** Loads the next page; does nothing once all are there. */
    suspend fun more() = withContext(Dispatchers.IO) {
        service.paginate()
        publish()
    }

    /** Asks again from the start, for a thread the list doesn't know yet. */
    suspend fun reload() = withContext(Dispatchers.IO) {
        service.reset()
        more()
    }

    override fun close() {
        handle.cancel()
        handle.close()
        service.close()
    }
}

/**
 * What has been read in threads. The SDK's unread count of a conversation leaves threads out, so a reply in one is
 * remembered here until the thread is read (here or elsewhere) and marks the conversation unread meanwhile. Kept
 * over a restart with [load] and [save].
 *
 * A read receipt says when something was read, and a reply counts as read when it is older than that.
 */
internal class ThreadReads(private val load: () -> String?, private val save: (String) -> Unit) {
    /** The newest reply of somebody else in each unread thread, by room and thread; null until loaded. */
    private var kept: MutableMap<String, Map<String, Long>>? = null
    /** Whether [waiting] already shows [kept], so a change that changes nothing needn't copy it out anew. */
    private var published = false
    private val _waiting = MutableStateFlow<Map<String, Map<String, Long>>>(emptyMap())
    val waiting: StateFlow<Map<String, Map<String, Long>>> = _waiting.asStateFlow()
    private val _read = MutableStateFlow<Map<String, Long>>(emptyMap())
    /** Up to when each thread was read on this device since the app started: ahead of the receipt coming back. */
    val read: StateFlow<Map<String, Long>> = _read.asStateFlow()

    private fun change(roomId: String, change: (Map<String, Long>) -> Map<String, Long>) = synchronized(this) {
        val all = kept ?: parse(load()).also { kept = it }
        val before = all[roomId].orEmpty()
        val after = change(before)
        if (after === before || after == before) {
            // Asked through here so that what was kept is loaded ([anyUnread], for every conversation the
            // list converts): that first load still has to be shown, after it a no-op copies nothing.
            if (!published) {
                published = true
                _waiting.value = all.toMap()
            }
            return@synchronized
        }
        if (after.isEmpty()) all.remove(roomId) else all[roomId] = after
        // The whole of it is serialised, sealed and rewritten, so callers that clear many threads at once
        // ([markAllRead], [anyUnread]) come through here once for all of them, not once per thread.
        save(org.json.JSONObject(all.mapValues { org.json.JSONObject(it.value) }).toString())
        published = true
        _waiting.value = all.toMap()
    }

    /** The conversation's newest message is in the thread [rootId]; an own one means that the thread was read. */
    fun note(roomId: String, rootId: String, timestampMillis: Long, own: Boolean) = change(roomId) { threads ->
        // The newest message is looked at again and again: a note that says nothing new hands the map
        // itself back, rather than a copy of it for [change] to find equal and throw away.
        when {
            own -> if (rootId in threads) threads - rootId else threads
            rootId !in threads || timestampMillis > threads.getValue(rootId) -> threads + (rootId to maxOf(timestampMillis, threads[rootId] ?: 0))
            else -> threads
        }
    }

    fun markRead(roomId: String, rootId: String, upToMillis: Long) {
        synchronized(this) { if (upToMillis > (_read.value[rootId] ?: 0)) _read.value += rootId to upToMillis }
        change(roomId) { threads ->
            if (threads[rootId]?.let { it <= upToMillis } == true) threads.filterNot { (root, at) -> root == rootId && at <= upToMillis } else threads
        }
    }

    /** Everything in the conversation was marked as read. */
    fun markAllRead(roomId: String, upToMillis: Long) {
        val roots = _waiting.value[roomId].orEmpty().keys.toSet()
        if (roots.isEmpty()) return
        synchronized(this) {
            val ahead = roots.filter { upToMillis > (_read.value[it] ?: 0) }
            if (ahead.isNotEmpty()) _read.value += ahead.associateWith { upToMillis }
        }
        change(roomId) { threads ->
            if (threads.any { (root, at) -> root in roots && at <= upToMillis }) {
                threads.filterNot { (root, at) -> root in roots && at <= upToMillis }
            } else {
                threads
            }
        }
    }

    /** Whether a thread of [roomId] waits to be read; [readAt] tells when a thread was last read according to its receipts. */
    suspend fun anyUnread(roomId: String, readAt: suspend (rootId: String) -> Long): Boolean {
        change(roomId) { it }
        val seen = HashMap<String, Long>()
        for ((root, at) in _waiting.value[roomId].orEmpty()) {
            val read = maxOf(readAt(root), _read.value[root] ?: 0)
            if (read >= at) seen[root] = read
        }
        if (seen.isNotEmpty()) change(roomId) { threads -> threads.filterNot { (id, newest) -> seen[id]?.let { newest <= it } == true } }
        return _waiting.value[roomId].orEmpty().isNotEmpty()
    }

    fun clear() = synchronized(this) {
        kept = null
        published = false
        _waiting.value = emptyMap()
        _read.value = emptyMap()
    }

    private fun parse(json: String?): MutableMap<String, Map<String, Long>> = runCatching {
        val rooms = org.json.JSONObject(json.orEmpty())
        rooms.keys().asSequence().associateWithTo(HashMap<String, Map<String, Long>>()) { room ->
            val threads = rooms.getJSONObject(room)
            threads.keys().asSequence().associateWith(threads::getLong)
        }
    }.getOrDefault(HashMap())
}
