package dev.send.matrix

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** [MessageSearch] over what this browser has and, where nothing is encrypted, what the server has (web/core's search.rs). */
internal class CoreMessageSearch(private val session: CoreSession) : MessageSearch {
    private val _state = MutableStateFlow(MessageSearchState())
    override val state: StateFlow<MessageSearchState> = _state.asStateFlow()
    private var query = ""

    init {
        session.openSearch { json ->
            val found = lenient.decodeFromString<CoreFound>(json)
            if (found.query == query) _state.value = MessageSearchState(found.hits.map(::hit), loading = found.loading, complete = true)
        }
    }

    override suspend fun query(text: String) {
        query = text.trim()
        _state.value = MessageSearchState(loading = query.isNotEmpty())
        session.search(query)
    }

    /** All of them come at once. */
    override suspend fun more() = Unit

    override fun close() = session.closeSearch()

    private fun hit(hit: CoreHit) = MessageHit(
        hit.room, hit.id, sender = if (hit.sender == session.userId()) str(R.string.you) else nameOf(hit.sender, hit.name), text = hit.text, timestampMillis = hit.timestamp.toLong(),
    )
}
