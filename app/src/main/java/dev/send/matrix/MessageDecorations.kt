package dev.send.matrix

import android.graphics.BitmapFactory
import android.text.SpannableString
import android.text.style.URLSpan
import android.text.util.Linkify
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Web links in [text], found the way Android's own text views do (`Linkify.WEB_URLS`). */
internal fun findLinks(text: String): List<TextLink> {
    if (text.isBlank()) return emptyList()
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

/** Messages' incoming "typing" bubble: three dots pulsing in sequence. */
@Composable
internal fun TypingBubble(names: List<String>, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "typing")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(tween(1_200, easing = LinearEasing), RepeatMode.Restart),
        label = "typingPhase",
    )
    val description = when (names.size) {
        0 -> str(R.string.typing)
        1 -> str(R.string.is_typing, names[0])
        2 -> str(R.string.and_are_typing, names[0], names[1])
        else -> plural(R.plurals.people_are_typing, names.size)
    }
    Box(modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), contentAlignment = Alignment.CenterStart) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = colors.surfaceContainer,
            modifier = Modifier.semantics { contentDescription = description },
        ) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(3) { dot ->
                    // Each dot rises and brightens in turn.
                    val distance = ((phase - dot + 3f) % 3f)
                    val lift = if (distance < 1f) kotlin.math.sin(distance * Math.PI).toFloat() else 0f
                    Box(
                        Modifier
                            .size(8.dp)
                            .graphicsLayer { translationY = -lift * 4.dp.toPx() }
                            .background(colors.onSurfaceVariant.copy(alpha = 0.4f + 0.5f * lift), CircleShape),
                    )
                }
            }
        }
    }
}

/** Decodes a link preview image at a small size off the main thread. */
private suspend fun decodePreviewImage(file: File): ImageBitmap? = withContext(Dispatchers.IO) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, 560) }
    BitmapFactory.decodeFile(file.absolutePath, options)?.asImageBitmap()
}

/** Messages' rich link card under the text: image, title, description and site; tapping opens the link. */
@Composable
internal fun LinkPreviewCard(preview: LinkPreview, isFromMe: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    val content = if (isFromMe) colors.onPrimaryContainer else colors.onSurface
    val image by produceState<ImageBitmap?>(null, preview.image) {
        value = preview.image?.let { runCatching { decodePreviewImage(it) }.getOrNull() }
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
