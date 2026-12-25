package dev.send.matrix

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The message a reply quotes (`m.in_reply_to`), as far as the SDK has loaded it. */
data class ReplyQuote(
    val eventId: String,
    /** Display name (or Matrix ID) of the quoted sender; null while the SDK is still fetching the event. */
    val sender: String?,
    val own: Boolean,
    /** Text or media summary ("Photo", …) of the quoted message; null while it loads or when it is unavailable. */
    val text: String?,
)

/** A preview the message was sent with (MSC4095). The [title] and the rest are the sender's word, not the page's. */
data class SentLinkPreview(val url: String, val title: String?, val description: String?, val imageSource: String?)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(
    text: String,
    isFromMe: Boolean,
    isFirstInGroup: Boolean,
    isLastInGroup: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    /** The message this one replies to, shown as a quote that [onQuoteClick] jumps to. */
    replyTo: ReplyQuote? = null,
    onQuoteClick: (eventId: String) -> Unit = {},
    /** In-conversation search query to highlight. */
    query: String = "",
    loadLinkPreview: (suspend (String) -> LinkPreview?)? = null,
    /** The previews the message was sent with; null when it says nothing about them, and they are looked up. */
    sentPreviews: List<SentLinkPreview>? = null,
    /** The card for one of [sentPreviews], first without its picture and then with it. */
    sentCard: (suspend (SentLinkPreview, withImage: Boolean) -> LinkPreview?)? = null,
    /** Not sent: Messages greys the text of a failed message. */
    faded: Boolean = false,
    /** Names in [text] that mention someone, in bold. */
    mentions: List<String> = emptyList(),
    /** How parts of [text] look. */
    spans: List<TextSpan> = emptyList(),
    /** Links the message was sent with, besides the addresses in its [text]. */
    sentLinks: List<TextLink> = emptyList(),
    /** Applied to the bubble surface itself (not the full-width row). */
    bubbleModifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val content = (if (isFromMe) colors.onPrimaryContainer else colors.onSurface).let { if (faded) it.copy(alpha = 0.7f) else it }
    val links = remember(text, sentLinks) { mergeLinks(sentLinks, findLinks(text)) }
    // Messages marks matches in yellow, whatever the chat's colours.
    val highlight = if (colors.surface.luminance() < 0.5f) Color(0xFF6B5300) else Color(0xFFFDE68A)
    val annotated = remember(text, links, query, content, highlight, mentions, spans) {
        messageText(text, links, query, linkColor = content, highlight = highlight, mentions = mentions, spans = spans)
    }
    val jumbo = remember(text) { jumboEmoji(text) }
    if (jumbo > 0 && replyTo == null) {
        // Messages: one to three emoji on their own are drawn large, without a bubble.
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp),
            contentAlignment = if (isFromMe) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Text(
                text.trim(),
                fontSize = if (jumbo == 1) 56.sp else 44.sp,
                lineHeight = if (jumbo == 1) 68.sp else 54.sp,
                modifier = bubbleModifier.graphicsLayer { alpha = if (faded) 0.6f else 1f }.clip(RoundedCornerShape(20.dp))
                    .combinedClickable(onClickLabel = str(R.string.show_time), onClick = onClick, onLongClickLabel = str(R.string.select_message), onLongClick = onLongPress)
                    .padding(horizontal = 8.dp),
            )
        }
        return
    }
    val previewUrl = links.firstOrNull { it.url.startsWith("http://") || it.url.startsWith("https://") }?.url
    val sent = sentPreviews?.firstOrNull()
    val preview by produceState<LinkPreview?>(null, previewUrl, loadLinkPreview, sentPreviews) {
        value = when {
            // Off in the settings: then none of any kind.
            loadLinkPreview == null -> null
            sent != null -> {
                value = sentCard?.invoke(sent, false)
                sentCard?.invoke(sent, true)
            }
            sentPreviews != null || previewUrl == null -> null
            else -> runCatching { loadLinkPreview(previewUrl) }.getOrNull()
        }
    }
    Box(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp),
        contentAlignment = if (isFromMe) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Surface(
            shape = bubbleShape(isFromMe, isFirstInGroup, isLastInGroup),
            // Messages uses tonal blue for sent bubbles, not a saturated primary fill.
            color = if (isFromMe) colors.primaryContainer else colors.surfaceContainer,
            contentColor = content,
            // Tap reveals the message's time/status (as in Messages); long-press selects it for actions.
            // Clipped before the click, so that the pressed state has the bubble's shape.
            modifier = bubbleModifier.widthIn(max = 280.dp).clip(bubbleShape(isFromMe, isFirstInGroup, isLastInGroup))
                .combinedClickable(onClickLabel = str(R.string.show_time), onClick = onClick, onLongClickLabel = str(R.string.select_message), onLongClick = onLongPress),
        ) {
            Column(Modifier.padding(horizontal = if (replyTo != null || preview != null) 6.dp else 0.dp, vertical = if (replyTo != null || preview != null) 6.dp else 0.dp)) {
                if (replyTo != null) {
                    ReplyQuoteBlock(quote = replyTo, isFromMe = isFromMe, onClick = { onQuoteClick(replyTo.eventId) }, onLongClick = onLongPress)
                }
                Text(
                    text = annotated,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(
                        horizontal = if (replyTo != null || preview != null) 10.dp else 16.dp,
                        vertical = if (replyTo != null || preview != null) 6.dp else 8.dp,
                    ),
                )
                preview?.let { LinkPreviewCard(it, isFromMe) }
            }
        }
    }
}

/** Google Messages grouped corner logic: outer corners 20.dp, adjacent-to-group corners 4.dp. */
internal fun bubbleShape(isFromMe: Boolean, isFirstInGroup: Boolean, isLastInGroup: Boolean): RoundedCornerShape = if (isFromMe) {
    RoundedCornerShape(
        topStart = 20.dp,
        bottomStart = 20.dp,
        topEnd = if (isFirstInGroup) 20.dp else 4.dp,
        bottomEnd = if (isLastInGroup) 20.dp else 4.dp,
    )
} else {
    RoundedCornerShape(
        topStart = if (isFirstInGroup) 20.dp else 4.dp,
        bottomStart = if (isLastInGroup) 20.dp else 4.dp,
        topEnd = 20.dp,
        bottomEnd = 20.dp,
    )
}

/**
 * Messages' quoted message inside a reply bubble: sender and a two-line snippet on a tinted block with an
 * accent bar. Tapping jumps to the original; a long press selects the reply like the rest of the bubble.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReplyQuoteBlock(quote: ReplyQuote, isFromMe: Boolean, onClick: () -> Unit, onLongClick: () -> Unit = {}, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val content = if (isFromMe) colors.onPrimaryContainer else colors.onSurface
    val sender = when {
        quote.own -> str(R.string.you)
        quote.sender != null -> quote.sender
        else -> str(R.string.original_message)
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(content.copy(alpha = 0.08f))
            .combinedClickable(onClickLabel = str(R.string.go_to_original_message), onClick = onClick, onLongClickLabel = str(R.string.select_message), onLongClick = onLongClick)
            .semantics { contentDescription = str(R.string.reply_to, sender) }
            .heightIn(min = 48.dp)
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The accent bar spans the quote however tall large fonts make it.
        Box(Modifier.width(4.dp).fillMaxHeight().background(if (isFromMe) colors.primary else colors.tertiary))
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(sender, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                quote.text ?: if (quote.sender == null) str(R.string.loading) else str(R.string.message_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                // 85% keeps the snippet ≥4.5:1 on the dark own bubble (80% measured 4.48:1).
                color = content.copy(alpha = 0.85f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
