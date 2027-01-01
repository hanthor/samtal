package dev.send.matrix

import java.util.concurrent.atomic.AtomicBoolean
import androidx.annotation.StringRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.matrix.rustcomponents.sdk.DateDividerMode
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.EventTimelineItem
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomMessageEventMessageType
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineConfiguration
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineFilter
import org.matrix.rustcomponents.sdk.TimelineFocus
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.matrix.rustcomponents.sdk.TimelineListener
import uniffi.matrix_sdk_ui.TimelineReadReceiptTracking

/** The tabs of what a conversation shared. */
internal enum class SharedKind(@StringRes private val labelRes: Int) { Photos(R.string.photos_2), Files(R.string.files), Links(R.string.links),
    ;

    val label: String get() = str(labelRes)
}

/** A web address in [message]. */
internal data class SharedLink(val message: MatrixMessage, val url: String, val index: Int)

/** A message with something for one of the tabs: an attachment, addresses in its text, or both. */
internal class SharedItem private constructor(val message: MatrixMessage, val links: List<SharedLink>) {
    companion object {
        /** Null for a message that shares nothing, was deleted, or isn't on the homeserver yet. */
        fun of(message: MatrixMessage): SharedItem? {
            if (message.deleted || message.status != DeliveryStatus.Sent) return null
            // matrix.to addresses mention people and conversations; they aren't pages.
            val links = findLinks(message.text).map { it.url }.distinct().filterNot { it.contains("//matrix.to/") }
                .mapIndexed { index, url -> SharedLink(message, url, index) }
            val kind = message.attachment?.kind
            val listed = kind == AttachmentKind.Image || kind == AttachmentKind.Video || kind == AttachmentKind.File || kind == AttachmentKind.Audio
            return if (listed || links.isNotEmpty()) SharedItem(message, links) else null
        }
    }
}

/**
 * What was found so far, newest first. Voice messages and stickers are part of the talk and stay
 * out. [items] is newest first unless [oldestFirst], with null for what shares nothing; the three
 * tabs are split out in one pass over it — this is rebuilt on every timeline change while paging,
 * and map/filter per tab walked the whole list five times (plus a reversed, filtered copy) each time.
 */
internal class SharedContentState(items: List<SharedItem?>, /** The start of the conversation was reached. */ val complete: Boolean, oldestFirst: Boolean = false) {
    val photos: List<MatrixMessage>
    val files: List<MatrixMessage>
    val links: List<SharedLink>

    init {
        val photos = mutableListOf<MatrixMessage>()
        val files = mutableListOf<MatrixMessage>()
        val links = mutableListOf<SharedLink>()
        for (index in if (oldestFirst) items.indices.reversed() else items.indices) {
            val item = items[index] ?: continue
            when (item.message.attachment?.kind) {
                AttachmentKind.Image, AttachmentKind.Video -> photos += item.message
                AttachmentKind.File, AttachmentKind.Audio -> files += item.message
                else -> Unit
            }
            links += item.links
        }
        this.photos = photos
        this.files = files
        this.links = links
    }

    fun count(kind: SharedKind): Int = when (kind) {
        SharedKind.Photos -> photos.size
        SharedKind.Files -> files.size
        SharedKind.Links -> links.size
    }

    companion object {
        /** From [messages] as a conversation has them, oldest first. */
        fun of(messages: List<MatrixMessage>, complete: Boolean) =
            SharedContentState(messages.map(SharedItem::of), complete, oldestFirst = true)
    }
}

/** Photos, videos, files and links of one conversation, looked up further and further back. */
internal interface SharedContent : AutoCloseable {
    val state: StateFlow<SharedContentState>
    /** Looks through older messages until there is a screenful more of [kind], or for so many messages that it is time to ask. */
    suspend fun more(kind: SharedKind)
}

/** The paging under [SharedContent]: [page] loads one page of older messages and says whether the start was reached. */
internal class SharedPaging(private val page: suspend () -> Boolean) {
    private val items = mutableListOf<SharedItem?>()
    private val _state = MutableStateFlow(SharedContentState(emptyList(), false))
    val state: StateFlow<SharedContentState> = _state.asStateFlow()

    private var restarts = 0

    /**
     * Changes the list that mirrors the timeline, oldest first, with null for what shares nothing. [restarted] when it
     * begins again from its newest messages, as after a gap in the sync: the older ones have to be looked up once more.
     */
    fun update(restarted: Boolean = false, change: MutableList<SharedItem?>.() -> Unit) = synchronized(items) {
        items.change()
        if (restarted) restarts++
        publish(_state.value.complete && !restarted)
    }

    /** Called with [items] held, as [update] and the end of [more] do. */
    private fun publish(complete: Boolean) {
        _state.value = SharedContentState(items, complete, oldestFirst = true)
    }

    // One look back at a time: the grid, a tab switch and the card can all ask at once, and
    // without this each ran its own paginateBackwards loop over the same pages. A caller that
    // waits re-reads the counts when its turn comes, so it pages only for what is still missing.
    private val paging = Mutex()

    suspend fun more(kind: SharedKind): Unit = paging.withLock { moreLocked(kind) }

    private suspend fun moreLocked(kind: SharedKind) {
        val before = state.value.count(kind)
        var pages = 0
        var start = state.value.complete
        var known = synchronized(items) { restarts }
        while (!start && pages < MAX_PAGES && state.value.count(kind) < before + SCREENFUL) {
            known = synchronized(items) { restarts }
            start = page()
            pages++
        }
        // The last page may still be on its way to the listener; "nothing here" must not flash up before it.
        if (pages > 0 && state.value.count(kind) == before) withTimeoutOrNull(SETTLE_MS) { state.first { it.count(kind) != before } }
        if (start) synchronized(items) { if (restarts == known) publish(true) }
    }

    companion object {
        const val MAX_PAGES = 10
        const val SCREENFUL = 24
        private const val SETTLE_MS = 500L
    }
}

/**
 * A timeline of its own, with only the messages that can hold something. The homeserver can't search an encrypted
 * conversation, so this pages back through it; the SDK keeps what it went through in its encrypted store on this
 * device, and takes deleted messages out of there, so a second look needs neither the homeserver nor a list of our own.
 */
internal class SdkSharedContent private constructor(
    private val room: Room,
    private val timeline: Timeline,
    private val attachmentOf: (MessageType) -> MatrixAttachment?,
) : SharedContent {
    private val paging = SharedPaging { timeline.paginateBackwards(PAGE.toUShort()) }
    override val state: StateFlow<SharedContentState> get() = paging.state
    private var listener: TaskHandle? = null
    private val closed = AtomicBoolean()

    private suspend fun listen() {
        listener = timeline.addListener(object : TimelineListener {
            override fun onUpdate(diff: List<TimelineDiff>) = paging.update(restarted = diff.any { it is TimelineDiff.Clear || it is TimelineDiff.Reset }) {
                diff.forEach { change -> applyDiff(change) { item -> item.asEvent()?.let(::sharedItem) } }
            }
        })
    }

    override suspend fun more(kind: SharedKind) = withContext(Dispatchers.IO) { paging.more(kind) }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        listener?.close()
        timeline.close()
        room.close()
    }

    private fun sharedItem(event: EventTimelineItem): SharedItem? {
        val eventId = (event.eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId ?: return null
        // A deleted message has no message content any more.
        val type = ((event.content as? TimelineItemContent.MsgLike)?.content?.kind as? MsgLikeKind.Message)?.content?.msgType ?: return null
        // What may be opened once isn't for browsing.
        if (type !is MessageType.Text && event.lazyProvider.latestJson()?.contains("\"$VIEW_LIMITED\"") == true) return null
        val text = when (type) {
            is MessageType.Text -> type.content.body
            is MessageType.Notice -> type.content.body
            is MessageType.Emote -> type.content.body
            is MessageType.Image -> type.content.caption
            is MessageType.Video -> type.content.caption
            is MessageType.Audio -> type.content.caption
            is MessageType.File -> type.content.caption
            else -> null
        }
        return SharedItem.of(
            MatrixMessage(
                id = eventId,
                sender = event.sender,
                text = text.orEmpty(),
                own = event.isOwn,
                timestampMillis = event.timestamp.toLong(),
                reactions = emptyList(),
                attachment = attachmentOf(type),
                senderName = BridgedContacts.name(event.sender, (event.senderProfile as? ProfileDetails.Ready)?.displayName?.takeIf { it.isNotBlank() }),
            ),
        )
    }

    companion object {
        private const val PAGE = 100
        private val TYPES = listOf(
            RoomMessageEventMessageType.IMAGE, RoomMessageEventMessageType.VIDEO, RoomMessageEventMessageType.FILE, RoomMessageEventMessageType.AUDIO,
            RoomMessageEventMessageType.TEXT, RoomMessageEventMessageType.NOTICE, RoomMessageEventMessageType.EMOTE,
        )

        /** Takes over [room], also when it fails. */
        suspend fun open(room: Room, attachmentOf: (MessageType) -> MatrixAttachment?): SdkSharedContent {
            val timeline = try {
                room.timelineWithConfiguration(
                    TimelineConfiguration(TimelineFocus.Live(false), TimelineFilter.OnlyMessage(TYPES), "shared-", DateDividerMode.MONTHLY, TimelineReadReceiptTracking.DISABLED, false),
                )
            } catch (failure: Throwable) {
                room.close()
                throw failure
            }
            val content = SdkSharedContent(room, timeline, attachmentOf)
            try {
                content.listen()
            } catch (failure: Throwable) {
                content.close()
                throw failure
            }
            return content
        }
    }
}
