package dev.send.matrix

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow

/** A message that matches a search over every conversation. */
internal data class MessageHit(
    val roomId: String,
    val eventId: String,
    /** "You", or the sender's name in that conversation. */
    val sender: String,
    val text: String,
    val timestampMillis: Long,
)

internal data class MessageSearchState(
    val hits: List<MessageHit> = emptyList(),
    val loading: Boolean = false,
    /** Every match was loaded. */
    val complete: Boolean = false,
)

/** One search over the messages of all conversations; close it when the search page closes. */
internal interface MessageSearch : AutoCloseable {
    val state: StateFlow<MessageSearchState>

    /** Starts over with [text]; blank clears the results. */
    suspend fun query(text: String)

    /** Loads the next page of matches, when there is one. */
    suspend fun more()
}

/** Shorter than this, nearly everything matches. */
internal const val MIN_MESSAGE_QUERY = 2

/**
 * [text] on one line, starting near the first of [query]'s words so the match shows, with the matches in bold. The
 * index finds word forms the text needn't contain literally ("walked" for "walk"); then the start of the message shows.
 */
internal fun matchSnippet(text: String, query: String): AnnotatedString {
    val line = text.replace(WHITESPACE, " ").trim()
    val words = query.trim().split(WHITESPACE).filter { it.isNotEmpty() }
    val whole = query.trim()
    val terms = if (words.size > 1 && line.contains(whole, ignoreCase = true)) listOf(whole) else words
    val first = terms.map { line.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: 0
    val from = if (first <= SNIPPET_LEAD) 0 else line.indexOf(' ', first - SNIPPET_LEAD).let { if (it in 0 until first) it + 1 else first }
    val shown = (if (from > 0) "…" else "") + line.substring(from)
    val bold = BooleanArray(shown.length)
    for (term in terms) {
        var at = shown.indexOf(term, ignoreCase = true)
        while (at >= 0) {
            for (i in at until at + term.length) bold[i] = true
            at = shown.indexOf(term, at + term.length, ignoreCase = true)
        }
    }
    return buildAnnotatedString {
        var at = 0
        while (at < shown.length) {
            var end = at
            while (end < shown.length && bold[end] == bold[at]) end++
            if (bold[at]) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(shown, at, end) } else append(shown, at, end)
            at = end
        }
    }
}

private const val SNIPPET_LEAD = 24

/** Compiled once, not per row per recomposition. */
private val WHITESPACE = Regex("\\s+")

/** The "Messages" part of the search page: matches in [rooms], newest first as the index returns them. */
internal fun LazyListScope.messageHitRows(
    state: MessageSearchState,
    rooms: Map<String, MatrixRoom>,
    query: String,
    onMore: () -> Unit,
    onOpen: (MatrixRoom, MessageHit) -> Unit,
) {
    // Two accounts in one room find the same message; the copy whose room shows here is the one kept,
    // which is why this dedupes after the rooms filter and not where the accounts' hits merge.
    val hits = state.hits.filter { it.roomId in rooms }.distinctBy { splitAccountKey(it.roomId).second to it.eventId }
    if (hits.isNotEmpty()) item(key = "message-hits-title") { SearchSectionTitle(str(R.string.messages)) }
    items(hits, key = { "hit-${it.roomId}-${it.eventId}" }) { hit ->
        val room = rooms.getValue(hit.roomId)
        MessageHitRow(room, hit, query) { onOpen(room, hit) }
    }
    if (!state.complete && !state.loading && state.hits.isNotEmpty()) item(key = "message-hits-more") {
        // Reached by scrolling: load on.
        LaunchedEffect(state.hits.size) { onMore() }
        Spacer(Modifier.height(1.dp))
    }
    if (state.loading) item(key = "message-hits-loading") {
        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp).semantics { contentDescription = str(R.string.searching_messages) }, strokeWidth = 2.dp)
        }
    }
}

@Composable
internal fun SearchSectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
    )
}

@Composable
private fun MessageHitRow(room: MatrixRoom, hit: MessageHit, query: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(28.dp)).background(colors.surface)
            .clickable(onClickLabel = str(R.string.open_message), onClick = onClick)
            .padding(start = 8.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowAvatar(room)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(room.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listTimestamp(hit.timestampMillis),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            val you = str(R.string.you)
            Text(
                remember(hit, query, room.direct, you) {
                    buildAnnotatedString {
                        // In a direct chat only your own messages need saying whose they are.
                        if (!room.direct || hit.sender == you) append("${hit.sender}: ")
                        append(matchSnippet(hit.text, query))
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
