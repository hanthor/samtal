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
    private val results = mutableListOf<MessageHit?>()
    private var resultsHandle: TaskHandle? = null
    private var pagesHandle: TaskHandle? = null
    private val _state = MutableStateFlow(MessageSearchState())
    override val state: StateFlow<MessageSearchState> = _state.asStateFlow()

    private suspend fun listen() {
        resultsHandle = service.subscribeToResults(object : SearchServiceResultsListener {
            override fun onUpdate(updates: List<SearchServiceResultsUpdate>) {
                val hits = synchronized(results) {
                    updates.forEach { results.applyUpdate(it) }
                    results.filterNotNull().distinctBy { it.roomId to it.eventId }
                }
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
    private fun MutableList<MessageHit?>.applyUpdate(update: SearchServiceResultsUpdate) {
        when (update) {
            is SearchServiceResultsUpdate.Append -> addAll(update.values.map(::hit))
            is SearchServiceResultsUpdate.Reset -> { clear(); addAll(update.values.map(::hit)) }
            is SearchServiceResultsUpdate.PushBack -> add(hit(update.value))
            is SearchServiceResultsUpdate.PushFront -> add(0, hit(update.value))
            is SearchServiceResultsUpdate.Insert -> add(update.index.toInt().coerceIn(0, size), hit(update.value))
            is SearchServiceResultsUpdate.Set -> if (update.index.toInt() in indices) this[update.index.toInt()] = hit(update.value)
            is SearchServiceResultsUpdate.Remove -> if (update.index.toInt() in indices) removeAt(update.index.toInt())
            is SearchServiceResultsUpdate.Truncate -> while (size > update.length.toInt()) removeAt(lastIndex)
            SearchServiceResultsUpdate.PopBack -> if (isNotEmpty()) removeAt(lastIndex)
            SearchServiceResultsUpdate.PopFront -> if (isNotEmpty()) removeAt(0)
            SearchServiceResultsUpdate.Clear -> clear()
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
