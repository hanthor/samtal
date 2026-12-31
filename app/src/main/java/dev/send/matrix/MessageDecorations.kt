package dev.send.matrix

import android.graphics.Bitmap
import android.text.SpannableString
import android.text.style.URLSpan
import android.text.util.Linkify
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Whether [text] could hold a web link at all. Every link `Linkify.WEB_URLS` finds either carries
 * a scheme (`://`, as in a bare host after one) or a dot with a letter or digit on both sides
 * (the dot before its top-level domain, or inside an address); a sentence's full stop has neither.
 * Most messages are plain words, and this runs for every bubble that scrolls into view, so they
 * skip the `SpannableString` copy and the web-address pattern altogether.
 */
internal fun mayContainLink(text: String): Boolean {
    if ("://" in text) return true
    for (index in 1 until text.lastIndex) {
        if (text[index] in ".。．" && text[index - 1].isLetterOrDigit() && text[index + 1].isLetterOrDigit()) return true
    }
    return false
}

/** Web links in [text], found the way Android's own text views do (`Linkify.WEB_URLS`). */
internal fun findLinks(text: String): List<TextLink> {
    if (text.isBlank() || !mayContainLink(text)) return emptyList()
    val spannable = SpannableString(text)
    if (!Linkify.addLinks(spannable, Linkify.WEB_URLS)) return emptyList()
    return spannable.getSpans(0, spannable.length, URLSpan::class.java)
        .map { TextLink(spannable.getSpanStart(it), spannable.getSpanEnd(it), it.url) }
        .sortedBy { it.start }
}

/** Muted placeholder for a redacted message, as Messages shows deleted RCS messages. */
@Composable
internal fun DeletedBubble(isFromMe: Boolean, shape: Shape, isLastInGroup: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp),
        contentAlignment = if (isFromMe) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Surface(
            shape = shape,
            color = Color.Transparent,
            contentColor = colors.onSurfaceVariant,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Block, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(str(R.string.message_deleted), style = MaterialTheme.typography.bodyLarge, fontStyle = FontStyle.Italic)
            }
        }
    }
}

/** Whether [message] draws a text bubble, which holds its quote; media, polls and places alone don't. */
internal fun hasTextBubble(message: MatrixMessage): Boolean = when {
    message.poll != null || message.unshown != null || message.location != null || message.live != null -> false
    message.attachment != null || message.viewOnce != null -> message.text.isNotBlank()
    else -> true
}

/** The quote of a reply that is only a photo, voice message, poll or place, in a bubble of its own above it. */
@Composable
internal fun StandaloneReplyQuote(quote: ReplyQuote, isFromMe: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp),
        contentAlignment = if (isFromMe) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = if (isFromMe) colors.primaryContainer else colors.surfaceContainer,
            modifier = modifier.widthIn(max = 280.dp),
        ) {
            ReplyQuoteBlock(quote, isFromMe, onClick, onLongClick, Modifier.padding(6.dp))
        }
    }
}

/**
 * Decoded link-preview images, keyed by image path and bounded by bitmap bytes, as media
 * thumbnails are kept in `MediaBitmapCache`. Without this every scroll back to a card decoded
 * its image again: a typical 560×294 preview is 560·294·4 ≈ 0.63 MiB of fresh allocation (and
 * the decode work) per scroll-back, so twenty scroll-backs churned ≈12.6 MiB for a picture
 * already decoded. 8 MiB keeps about a dozen such cards. The path is a digest of the media
 * source (see `MediaFiles`), so one path is one picture.
 */
internal object LinkPreviewBitmapCache : LruCache<String, Bitmap>(8 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
}

/** [file]'s decoded preview if it is already kept, so a card scrolling back shows it at once. */
internal fun cachedLinkPreviewImage(file: File?): ImageBitmap? =
    file?.let { LinkPreviewBitmapCache.get(it.absolutePath) }?.asImageBitmap()

/**
 * [file]'s link preview image at the card's size: the card is 280 dp wide, so 560 px — exactly,
 * where power-of-two sampling kept the 720 px thumbnail whole. Decoded off the main thread on a
 * cache miss only, then kept in [LinkPreviewBitmapCache]; a failure is not kept, so it is
 * retried when the card is next shown, as before.
 */
internal suspend fun linkPreviewImage(file: File): ImageBitmap? {
    cachedLinkPreviewImage(file)?.let { return it }
    val bitmap = withContext(Dispatchers.IO) { decodePreview(file, 560) } ?: return null
    LinkPreviewBitmapCache.put(file.absolutePath, bitmap)
    return bitmap.asImageBitmap()
}

/** Messages' rich link card under the text: image, title, description and site; tapping opens the link. */
@Composable
internal fun LinkPreviewCard(preview: LinkPreview, isFromMe: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    val content = if (isFromMe) colors.onPrimaryContainer else colors.onSurface
    val image by produceState<ImageBitmap?>(cachedLinkPreviewImage(preview.image), preview.image) {
        val kept = cachedLinkPreviewImage(preview.image)
        if (kept != null) {
            value = kept
            return@produceState
        }
        value = preview.image?.let { runCatching { linkPreviewImage(it) }.getOrNull() }
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceContainerLowest.copy(alpha = if (isFromMe) 0.55f else 0.8f))
            .clickable(onClickLabel = str(R.string.open_link)) { runCatching { uriHandler.openUri(preview.url) } }
            .semantics { contentDescription = str(R.string.link_preview, preview.title ?: preview.url) },
    ) {
        image?.let { bitmap ->
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().height(140.dp),
            )
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            preview.title?.let {
                Text(it, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = content, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            preview.description?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = content.copy(alpha = 0.8f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val site = preview.siteName ?: runCatching { java.net.URI(preview.url).host?.removePrefix("www.") }.getOrNull()
            site?.let {
                Spacer(Modifier.height(2.dp))
                Text(it, style = MaterialTheme.typography.labelSmall, color = content.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * Messages' swipe-to-reply: the bubble follows the finger to the right with resistance, a reply arrow fades in
 * behind it, a haptic tick marks the threshold, and the bubble springs back on release.
 */
@Composable
internal fun SwipeToReply(enabled: Boolean, onReply: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val threshold = rememberSwipeThreshold()
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val thresholdPx = with(density) { REPLY_SWIPE_THRESHOLD.toPx() }
    val maxPx = with(density) { 104.dp.toPx() }
    val reply by androidx.compose.runtime.rememberUpdatedState(onReply)
    Box(
        modifier = Modifier.fillMaxWidth().pointerInput(enabled) {
            if (!enabled) return@pointerInput
            var dragged = 0f
            detectHorizontalDragGestures(
                onDragStart = { dragged = 0f },
                onDragEnd = {
                    if (threshold.release()) reply()
                    scope.launch { offset.animateTo(0f, SendMotion.swipeSettle()) }
                },
                onDragCancel = {
                    threshold.release()
                    scope.launch { offset.animateTo(0f, SendMotion.swipeSettle()) }
                },
            ) { change, dragAmount ->
                dragged = (dragged + dragAmount).coerceAtLeast(0f)
                // Past the threshold the bubble moves at a third of the finger's speed.
                val shown = if (dragged <= thresholdPx) dragged else thresholdPx + (dragged - thresholdPx) / 3f
                change.consume()
                scope.launch { offset.snapTo(shown.coerceAtMost(maxPx)) }
                threshold.update(dragged >= thresholdPx)
            }
        },
    ) {
        val progress = (offset.value / thresholdPx).coerceIn(0f, 1f)
        if (offset.value > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 20.dp)
                    .size(32.dp)
                    .graphicsLayer {
                        alpha = progress
                        scaleX = 0.6f + 0.4f * progress
                        scaleY = 0.6f + 0.4f * progress
                    }
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(18.dp))
            }
        }
        Box(Modifier.fillMaxWidth().offset { IntOffset(offset.value.roundToInt(), 0) }) { content() }
    }
}

internal val REPLY_SWIPE_THRESHOLD = 64.dp

/**
 * Who has read up to [messages][index]: receipts on that event or any later one (the SDK keeps each person's
 * receipt on the newest event they read), plus anyone who sent a later message.
 */
internal fun readersFrom(messages: List<MatrixMessage>, index: Int): Map<String, Long> {
    if (index !in messages.indices) return emptyMap()
    val readers = LinkedHashMap<String, Long>()
    for (message in messages.subList(index, messages.size)) {
        for ((user, time) in message.readBy) readers.putIfAbsent(user, time)
        if (!message.own && message.call == null) readers.putIfAbsent(message.sender, message.timestampMillis)
    }
    return readers
}

/** Delivery label for an own message: Sending…/Not sent/Not delivered/Read/Seen by N/Delivered/Sent, Messages' wording. */
internal fun deliveryLabel(message: MatrixMessage, readers: Int, isDirect: Boolean): String = when {
    message.status == DeliveryStatus.Sending -> str(R.string.sending)
    message.status == DeliveryStatus.Failed -> str(R.string.not_sent)
    message.bridged == BridgeDelivery.Failed -> str(R.string.not_delivered)
    readers > 0 && isDirect -> str(R.string.read)
    readers > 0 -> str(R.string.seen_by, readers)
    message.bridged == BridgeDelivery.Delivered -> str(R.string.delivered)
    else -> str(R.string.sent)
}
