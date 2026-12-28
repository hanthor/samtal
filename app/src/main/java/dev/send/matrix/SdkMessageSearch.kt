package dev.send.matrix

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.SearchServicePaginationStateListener
import org.matrix.rustcomponents.sdk.SearchServiceResult
import org.matrix.rustcomponents.sdk.SearchServiceResultsListener
import org.matrix.rustcomponents.sdk.SearchServiceResultsUpdate
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.TimelineItemContent
import uniffi.matrix_sdk.SearchBackfillStrategy
import uniffi.matrix_sdk_ui.SearchServicePaginationState

/**
 * [MessageSearch] over the SDK's own index of decrypted messages, which stays on this device in an encrypted store.
 * Older history joins the index while the search is open.
 */
internal class SdkMessageSearch private constructor(client: Client, private val ownUserId: String) : MessageSearch {
    private val service = client.searchService()
    private val backfill = client.runSearchBackfill(SearchBackfillStrategy.FOREGROUND)
    private val lock = Mutex()
    private val results = MirroredHits()
    private var resultsHandle: TaskHandle? = null
    private var pagesHandle: TaskHandle? = null
    private val _state = MutableStateFlow(MessageSearchState())
    override val state: StateFlow<MessageSearchState> = _state.asStateFlow()

    private suspend fun listen() {
        resultsHandle = service.subscribeToResults(object : SearchServiceResultsListener {
            override fun onUpdate(updates: List<SearchServiceResultsUpdate>) {
                // A batch that adds no new message (the index also reports conversations and other kinds,
                // kept as nulls) publishes nothing, so the list on screen doesn't recompose for it.
                val hits = synchronized(results) {
                    val before = results.size
                    updates.forEach { results.applyUpdate(it) }
                    if (results.size == before) null else results.hits
                } ?: return
                _state.update { it.copy(hits = hits) }
            }
        })
        pagesHandle = service.subscribeToPaginationStateUpdates(object : SearchServicePaginationStateListener {
            override fun onUpdate(paginationState: SearchServicePaginationState) = onPages(paginationState)
        })
    }

    private fun onPages(pages: SearchServicePaginationState) = _state.update {
        when (pages) {
            is SearchServicePaginationState.Loading -> it.copy(loading = true)
            is SearchServicePaginationState.Idle -> it.copy(loading = false, complete = pages.endReached)
        }
    }

    override suspend fun query(text: String) = lock.withLock {
        service.setQuery(text.trim())
        if (text.isBlank()) return@withLock
        val pages = service.paginationState()
        onPages(pages)
        if (pages is SearchServicePaginationState.Idle && !pages.endReached && _state.value.hits.isEmpty()) service.paginate()
    }

    override suspend fun more() = lock.withLock {
        val pages = service.paginationState()
        if (pages is SearchServicePaginationState.Idle && !pages.endReached) service.paginate()
    }

    override fun close() {
        resultsHandle?.close()
        pagesHandle?.close()
        backfill.cancel()
        backfill.close()
        service.close()
    }

    /** The list mirrors the SDK's index for index, so results that aren't text messages stay as nulls. */
    private fun MirroredHits.applyUpdate(update: SearchServiceResultsUpdate) {
        when (update) {
            is SearchServiceResultsUpdate.Append -> append(update.values.map(::hit))
            is SearchServiceResultsUpdate.Reset -> reset(update.values.map(::hit))
            is SearchServiceResultsUpdate.PushBack -> append(listOf(hit(update.value)))
            SearchServiceResultsUpdate.Clear -> reset(emptyList())
            // Anything that moves or replaces what is there is rare; it rebuilds the deduped list.
            is SearchServiceResultsUpdate.PushFront -> rebuild { it.add(0, hit(update.value)) }
            is SearchServiceResultsUpdate.Insert -> rebuild { it.add(update.index.toInt().coerceIn(0, it.size), hit(update.value)) }
            is SearchServiceResultsUpdate.Set -> rebuild { if (update.index.toInt() in it.indices) it[update.index.toInt()] = hit(update.value) }
            is SearchServiceResultsUpdate.Remove -> rebuild { if (update.index.toInt() in it.indices) it.removeAt(update.index.toInt()) }
            is SearchServiceResultsUpdate.Truncate -> rebuild { while (it.size > update.length.toInt()) it.removeAt(it.lastIndex) }
            SearchServiceResultsUpdate.PopBack -> rebuild { if (it.isNotEmpty()) it.removeAt(it.lastIndex) }
            SearchServiceResultsUpdate.PopFront -> rebuild { if (it.isNotEmpty()) it.removeAt(0) }
        }
    }

    private fun hit(result: SearchServiceResult): MessageHit? {
        // Conversations are matched by name in the list itself.
        val message = result as? SearchServiceResult.Message ?: return null
        val found = message.result
        val kind = (found.content as? TimelineItemContent.MsgLike)?.content?.kind as? MsgLikeKind.Message ?: return null
        return MessageHit(
            roomId = message.roomId,
            eventId = found.eventId,
            sender = if (found.sender == ownUserId) str(R.string.you) else {
                BridgedContacts.name(found.sender, (found.senderProfile as? ProfileDetails.Ready)?.displayName?.takeIf { it.isNotBlank() }) ?: found.sender.removePrefix("@").substringBefore(':')
            },
            text = kind.content.body.ifBlank { messageSummary(kind.content.msgType) },
            timestampMillis = found.timestamp.toLong(),
        )
    }

    companion object {
        suspend fun open(client: Client): SdkMessageSearch {
            val search = SdkMessageSearch(client, client.userId())
            try {
                search.listen()
            } catch (failure: Throwable) {
                search.close()
                throw failure
            }
            return search
        }
    }
}

/**
 * The SDK's result list mirrored index for index (nulls where a result isn't a text message), with the
 * messages it holds deduped by room and event, first occurrence first. Pages arrive by appending, so those
 * only check the new hits against what was seen; re-deduping every hit on every batch made each page cost
 * O(all hits) — and a search that has paged to thousands of hits paid it per batch, while the foreground
 * backfill was competing for the same cores.
 */
internal class MirroredHits {
    private val mirrored = mutableListOf<MessageHit?>()
    private val seen = HashSet<Pair<String, String>>()
    private val deduped = mutableListOf<MessageHit>()

    val size: Int get() = deduped.size
    val hits: List<MessageHit> get() = deduped.toList()

    fun append(values: List<MessageHit?>) {
        mirrored.addAll(values)
        values.forEach(::offer)
    }

    fun reset(values: List<MessageHit?>) {
        mirrored.clear()
        mirrored.addAll(values)
        rebuildSeen()
    }

    /** [change] edits the mirror in a way appending can't account for; the deduped list is rebuilt. */
    fun rebuild(change: (MutableList<MessageHit?>) -> Unit) {
        change(mirrored)
        rebuildSeen()
    }

    private fun rebuildSeen() {
        seen.clear()
        deduped.clear()
        mirrored.forEach(::offer)
    }

    private fun offer(hit: MessageHit?) {
        if (hit != null && seen.add(hit.roomId to hit.eventId)) deduped.add(hit)
    }
}
