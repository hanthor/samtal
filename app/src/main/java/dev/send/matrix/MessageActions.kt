package dev.send.matrix

import androidx.compose.ui.zIndex
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NoiseAware
import androidx.compose.material.icons.outlined.NoiseControlOff
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Messages' quick reactions, shown above a long-pressed message. */
internal val QuickReactions = listOf("👍", "❤️", "😂", "😮", "😢", "😡", "👎")

/** The floating emoji row over a selected message, spread across its width; the trailing button opens the full emoji picker. */
@Composable
internal fun ReactionRow(onReact: (String) -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier, allowed: List<String>? = null) {
    Surface(
        shape = RoundedCornerShape(32.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = 3.dp,
        modifier = modifier,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            quickReactions(allowed).forEach { emoji ->
                Box(
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
                        .clickable(onClickLabel = str(R.string.react), role = androidx.compose.ui.semantics.Role.Button) { onReact(emoji) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(emoji, fontSize = 26.sp)
                }
            }
            IconButton(onClick = onMore, modifier = Modifier.weight(1f).height(48.dp)) {
                Icon(Icons.Outlined.AddReaction, contentDescription = str(R.string.more_reactions), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The row's emoji: the usual ones, or as many of those the network takes, its own order filling up. */
internal fun quickReactions(allowed: List<String>?): List<String> {
    if (allowed == null) return QuickReactions
    fun bare(emoji: String) = emoji.replace("\uFE0F", "")
    val usual = QuickReactions.mapNotNull { emoji -> allowed.firstOrNull { bare(it) == bare(emoji) } }
    return (usual + allowed).distinct().take(QuickReactions.size)
}

/** What can be done with a long-pressed message. */
internal data class MessageActionSet(
    val reply: Boolean,
    val copy: Boolean,
    val edit: Boolean,
    val delete: Boolean,
    val forward: Boolean,
    val react: Boolean,
    /** Star / Unstar (needs an event ID; the screen hides it when starring isn't wired). */
    val star: Boolean,
)

internal fun actionsFor(message: MatrixMessage, features: RoomFeatures? = null, now: Long = System.currentTimeMillis()): MessageActionSet {
    val readable = !message.deleted && message.decryptionFailure == null && message.call == null
    val onServer = message.status == DeliveryStatus.Sent && message.id.startsWith("$")
    return MessageActionSet(
        reply = readable && onServer && features?.canReply != false,
        copy = readable && message.text.isNotBlank(),
        edit = readable && message.own && message.editable && message.attachment == null && message.poll == null && message.unshown == null &&
            (!onServer || features?.canEdit(now - message.timestampMillis, message.edited) != false),
        // What never reached the server can be taken back whatever the network says.
        delete = message.own && !message.deleted && message.call == null && (!onServer || features?.canDelete(now - message.timestampMillis) != false),
        forward = readable && onServer && message.poll == null && message.viewOnce == null && (message.text.isNotBlank() || message.attachment != null),
        react = readable && onServer && features?.canReact != false,
        star = readable && onServer,
    )
}

/** On-screen bounds of a laid-out element, comparable across the app window and popups. */
internal fun LayoutCoordinates.screenBounds(): Rect =
    Rect(localToScreen(Offset.Zero), localToScreen(Offset(size.width.toFloat(), size.height.toFloat())))

private object FullWindowPosition : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) = IntOffset.Zero
}

/**
 * Messages' long-press treatment: everything but the pressed bubble (at [bubbles], screen bounds) dims, the
 * reaction pill floats just above it and the action menu card sits just below. Tap outside or back dismisses.
 */
@Composable
internal fun MessageActionsOverlay(
    bubbles: List<Rect>,
    alignEnd: Boolean,
    actions: MessageActionSet,
    onDismiss: () -> Unit,
    onReact: (String) -> Unit,
    onMoreReactions: () -> Unit,
    onReply: () -> Unit,
    onForward: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onInfo: () -> Unit,
    /** Whether the message is starred: the Star action then reads Unstar. */
    starred: Boolean = false,
    onStar: () -> Unit = {},
    /** Starts multi-select with this message; null hides "Select more". */
    onSelectMore: (() -> Unit)? = null,
    /** Sets a reminder, or takes away the one that is set ([reminded]); null hides it. */
    onRemind: (() -> Unit)? = null,
    reminded: Boolean = false,
    /** Reads the message out; null hides it. */
    onReadAloud: (() -> Unit)? = null,
    /** Translates the message on the phone; null hides it. */
    onTranslate: (() -> Unit)? = null,
    /** Pins the message for everyone here, or unpins it ([pinned]); null hides it. */
    onPin: (() -> Unit)? = null,
    pinned: Boolean = false,
    /** The only reactions the network takes; null for any. */
    allowedReactions: List<String>? = null,
) {
    val density = LocalDensity.current
    val anchor = bubbles.reduce { a, b -> Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }
    val progress = remember { Animatable(0f) }
    val fade = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        launch { fade.animateTo(1f, SendMotion.effectsDefault()) }
        progress.animateTo(1f, SendMotion.spatialDefault())
    }
    Popup(
        popupPositionProvider = FullWindowPosition,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true, clippingEnabled = false),
    ) {
        var origin by remember { mutableStateOf<Offset?>(null) }
        val corner = with(density) { 20.dp.toPx() }
        Layout(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { origin = it.localToScreen(Offset.Zero) }
                .pointerInput(Unit) { detectTapGestures { onDismiss() } }
                .drawBehind {
                    val o = origin ?: return@drawBehind
                    val holes = Path().apply { bubbles.forEach { addRoundRect(RoundRect(it.translate(-o), CornerRadius(corner))) } }
                    clipPath(holes, ClipOp.Difference) { drawRect(Color.Black.copy(alpha = 0.4f * fade.value)) }
                },
            content = {
                val pillOrigin = TransformOrigin(if (alignEnd) 1f else 0f, 1f)
                val menuOrigin = TransformOrigin(if (alignEnd) 1f else 0f, 0f)
                Box(Modifier.popIn(progress.value, fade.value, pillOrigin)) {
                    if (actions.react) ReactionRow(onReact = onReact, onMore = onMoreReactions, modifier = Modifier.fillMaxWidth(), allowed = allowedReactions)
                }
                Box(Modifier.popIn(progress.value, fade.value, menuOrigin)) {
                    MessageActionMenu(actions, onReply, onForward, onCopy, onEdit, onDelete, onInfo, starred, onStar, onSelectMore, onRemind, reminded, onReadAloud, onTranslate, onPin, pinned)
                }
            },
        ) { measurables, constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            // Messages' pill spans the screen less a small margin.
            val pillWidth = (constraints.maxWidth - 2 * 8.dp.roundToPx()).coerceAtLeast(0)
            val pill = measurables[0].measure(loose.copy(minWidth = pillWidth, maxWidth = pillWidth))
            val menu = measurables[1].measure(loose)
            layout(constraints.maxWidth, constraints.maxHeight) {
                val o = origin ?: return@layout
                val hole = anchor.translate(-o)
                val gap = 8.dp.roundToPx()
                val margin = 12.dp.roundToPx()
                fun x(width: Int) = (if (alignEnd) hole.right.toInt() - width else hole.left.toInt())
                    .coerceIn(margin, (constraints.maxWidth - width - margin).coerceAtLeast(margin))
                // Menu below the bubble when it fits; otherwise above it, with the pill above the menu.
                val below = hole.bottom.toInt() + gap
                val menuBelow = below + menu.height <= constraints.maxHeight - margin
                val menuY = if (menuBelow) below else (hole.top.toInt() - gap - menu.height).coerceAtLeast(margin)
                val pillY = ((if (menuBelow) hole.top.toInt() else menuY) - gap - pill.height).coerceAtLeast(0)
                pill.place((constraints.maxWidth - pill.width) / 2, pillY)
                menu.place(x(menu.width), menuY)
            }
        }
    }
}

private fun Modifier.popIn(scale: Float, alpha: Float, origin: TransformOrigin) = graphicsLayer {
    val s = 0.8f + 0.2f * scale
    scaleX = s
    scaleY = s
    this.alpha = alpha
    transformOrigin = origin
}

/** Messages' rounded popup menu of message actions, each with a leading icon. */
@Composable
private fun MessageActionMenu(
    actions: MessageActionSet,
    onReply: () -> Unit,
    onForward: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onInfo: () -> Unit,
    starred: Boolean,
    onStar: () -> Unit,
    onSelectMore: (() -> Unit)?,
    onRemind: (() -> Unit)?,
    reminded: Boolean,
    onReadAloud: (() -> Unit)?,
    onTranslate: (() -> Unit)?,
    onPin: (() -> Unit)?,
    pinned: Boolean,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = 3.dp,
        modifier = Modifier.width(IntrinsicSize.Max).widthIn(min = 208.dp),
    ) {
        // Scrolls where it is taller than the screen, as in landscape.
        Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
            if (actions.reply) MessageActionItem(Icons.AutoMirrored.Filled.Reply, str(R.string.reply), onReply)
            if (actions.forward) MessageActionItem(Icons.AutoMirrored.Filled.Forward, str(R.string.forward), onForward)
            if (actions.copy) MessageActionItem(Icons.Outlined.ContentCopy, str(R.string.copy), onCopy)
            if (actions.star) MessageActionItem(if (starred) Icons.Filled.Star else Icons.Outlined.StarOutline, if (starred) str(R.string.unstar) else str(R.string.star), onStar)
            if (onPin != null) MessageActionItem(if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, if (pinned) str(R.string.unpin) else str(R.string.pin), onPin)
            if (onRemind != null) MessageActionItem(Icons.Outlined.Alarm, if (reminded) str(R.string.remove_reminder) else str(R.string.remind_me), onRemind)
            if (onTranslate != null) MessageActionItem(Icons.Outlined.Translate, str(R.string.translate), onTranslate)
            if (onReadAloud != null) MessageActionItem(Icons.AutoMirrored.Outlined.VolumeUp, str(R.string.read_aloud), onReadAloud)
            if (actions.edit) MessageActionItem(Icons.Outlined.Edit, str(R.string.edit), onEdit)
            if (actions.delete) MessageActionItem(Icons.Outlined.Delete, str(R.string.delete), onDelete)
            if (onSelectMore != null) MessageActionItem(Icons.Outlined.CheckCircle, str(R.string.select_more), onSelectMore)
            MessageActionItem(Icons.Outlined.Info, str(R.string.info), onInfo)
        }
    }
}

@Composable
private fun MessageActionItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 8.dp))
    }
}

@Composable
internal fun DeleteMessageDialog(onDelete: () -> Unit, onDismiss: () -> Unit, count: Int = 1) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (count == 1) str(R.string.delete_message) else plural(R.plurals.delete_messages, count)) },
        text = {
            Text(
                if (count == 1) str(R.string.this_message_will_be_deleted_for_everyone)
                else str(R.string.these_messages_will_be_deleted_for_everyone),
            )
        },
        confirmButton = { TextButton(onClick = onDelete) { Text(str(R.string.delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) } },
    )
}

/**
 * Top bar while several messages are selected ("Select more"): close, the count, and Copy, Forward and Delete when
 * they apply to every selected message.
 */
@Composable
internal fun MessageSelectionBar(
    count: Int,
    onClose: () -> Unit,
    onCopy: (() -> Unit)?,
    onForward: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = str(R.string.close)) }
            Text(count.toString(), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp).weight(1f))
            if (onCopy != null) IconButton(onClick = onCopy) { Icon(Icons.Outlined.ContentCopy, contentDescription = str(R.string.copy)) }
            if (onForward != null) IconButton(onClick = onForward) { Icon(Icons.AutoMirrored.Filled.Forward, contentDescription = str(R.string.forward)) }
            if (onDelete != null) IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = str(R.string.delete)) }
        }
    }
}

/** Messages' "Message details": sender, times, delivery and read receipts. */
@Composable
internal fun MessageInfoDialog(message: MatrixMessage, readers: Map<String, Long>, isDirect: Boolean, encrypted: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    fun time(millis: Long) = DateUtils.formatDateTime(
        context,
        millis,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH,
    )
    val kind = when {
        message.deleted -> str(R.string.deleted_message)
        message.decryptionFailure != null -> str(R.string.encrypted_message_not_decrypted_yet)
        message.attachment?.kind == AttachmentKind.Sticker -> str(R.string.sticker)
        message.attachment?.kind == AttachmentKind.Image -> if (message.attachment?.mimetype == "image/gif") "GIF" else str(R.string.photo)
        message.attachment?.kind == AttachmentKind.Video -> str(R.string.video)
        message.attachment?.kind == AttachmentKind.Voice -> str(R.string.voice_message)
        message.attachment != null -> str(R.string.file)
        else -> str(R.string.text_message)
    }
    val rows = buildList {
        add(str(R.string.type) to kind)
        add(str(R.string.from_sender) to if (message.own) str(R.string.you) else (message.senderName?.let { "$it (${message.sender})" } ?: message.sender))
        add((if (message.own) str(R.string.sent) else str(R.string.received)) to time(message.timestampMillis))
        if (message.own) add(str(R.string.status) to deliveryLabel(message, readers.size, isDirect))
        if (message.edited) add(str(R.string.edited) to str(R.string.yes))
        add(str(R.string.encryption) to if (encrypted) str(R.string.end_to_end_encrypted) else str(R.string.not_encrypted))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(str(R.string.message_details)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { (label, value) ->
                    Column {
                        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (message.own && readers.isNotEmpty()) {
                    Column {
                        Text(str(R.string.read_by), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        readers.forEach { (user, at) ->
                            Text(if (at > 0) "$user · ${time(at)}" else user, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
    )
}

/** Strip above the composer while replying to or editing a message, with a cancel button. */
@Composable
internal fun ComposerContextBar(title: String, text: String, cancelDescription: String, onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    ) {
        Row(
            Modifier.height(IntrinsicSize.Min).padding(start = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(4.dp).heightIn(min = 40.dp).fillMaxHeight().background(colors.primary, RoundedCornerShape(2.dp)))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = colors.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onCancel) { Icon(Icons.Filled.Close, contentDescription = cancelDescription) }
        }
    }
}

/** Short description of a message for reply/edit strips and the forward picker. */
internal fun messagePreviewText(message: MatrixMessage): String = when {
    message.deleted -> str(R.string.message_deleted)
    message.location != null -> str(R.string.location)
    message.poll != null -> pollSummary(message.poll.question)
    message.viewOnce != null -> viewOnceTitle(message.viewOnce)
    message.text.isNotBlank() -> message.text
    message.attachment?.kind == AttachmentKind.Sticker -> str(R.string.sticker)
    message.attachment?.kind == AttachmentKind.Image -> if (message.attachment?.mimetype == "image/gif") "GIF" else str(R.string.photo)
    message.attachment?.kind == AttachmentKind.Video -> str(R.string.video)
    message.attachment?.kind == AttachmentKind.Voice -> str(R.string.voice_message)
    message.attachment?.kind == AttachmentKind.Audio -> str(R.string.audio)
    message.attachment != null -> message.attachment.filename
    message.unshown != null -> message.unshown
    else -> str(R.string.message)
}

/** Top bar of in-conversation search: query field, and under it "1/3 results found" with older/newer match. */
@Composable
internal fun ConversationSearchBar(
    query: String,
    onQuery: (String) -> Unit,
    position: Int,
    count: Int,
    onOlder: () -> Unit,
    onNewer: () -> Unit,
    onClose: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fadeInOnce().statusBarsPadding()) {
        Column {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.close_search)) }
            TextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text(str(R.string.search_messages)) },
                singleLine = true,
                modifier = Modifier.weight(1f).focusRequester(focus),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        }
        if (query.isNotBlank()) Surface(color = MaterialTheme.colorScheme.surface) {
            Column {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when (count) {
                            0 -> str(R.string.no_results)
                            else -> plural(R.plurals.results_found, count, position + 1)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onOlder) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = str(R.string.older_match)) }
                    IconButton(onClick = onNewer, enabled = count > 0 && position > 0) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = str(R.string.newer_match)) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        }
    }
}

/** Forward (and share) picker: Messages' list rows for the conversations in [rooms]. */
@Composable
internal fun ForwardScreen(
    rooms: List<MatrixRoom>,
    mutedRoomIds: Set<String>,
    preview: String,
    onPick: (MatrixRoom) -> Unit,
    onBack: () -> Unit,
    title: String = str(R.string.forward_to),
    emptyText: String = str(R.string.no_other_conversations),
    /** Above the conversations: whose they are. */
    header: (@Composable () -> Unit)? = null,
) {
    BackHandler(onBack = onBack)
    val colors = MaterialTheme.colorScheme
    Scaffold(
        containerColor = colors.surfaceContainer,
        topBar = {
            Row(
            modifier = Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back)) }
                Column(Modifier.padding(start = 8.dp)) {
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    Text(preview, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
    ) { padding ->
        ContentSheet(padding) {
            LazyColumn(contentPadding = sheetContentPadding(padding)) {
                if (header != null) item(key = "header") { header() }
                if (rooms.isEmpty()) {
                    item {
                        Text(
                            emptyText,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                        )
                    }
                }
                items(rooms, key = { it.id }) { room ->
                    ConversationRow(room = room, muted = room.id in mutedRoomIds, onClick = { onPick(room) })
                }
            }
        }
    }
}

/** What the recorder panel is doing. */
private enum class RecorderState { Ready, Recording, Stopped }

/**
 * Messages' recorder panel under the composer. Opened with a tap it waits for the microphone; while recording (also
 * after sliding up to lock) it shows the time and the level; stopped, the clip can be played. Attach puts the clip in
 * the composer for the round send button.
 */
@Composable
internal fun LockedRecordingPanel(
    recording: Boolean,
    elapsedMillis: Long,
    levels: List<Float>,
    clip: VoiceRecording?,
    playback: VoicePlayback,
    playing: Boolean,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onRestart: () -> Unit,
    onStop: () -> Unit,
    onTogglePlay: () -> Unit,
    onAttach: () -> Unit,
    modifier: Modifier = Modifier,
    /** Whether background noise is taken out; null where the phone can't. */
    noiseCancellation: Boolean? = null,
    onNoiseCancellation: (Boolean) -> Unit = {},
    /** Drops what is being or was recorded and closes the panel. */
    onDiscard: () -> Unit = onCancel,
) {
    val colors = MaterialTheme.colorScheme
    val state = if (clip != null) RecorderState.Stopped else if (recording) RecorderState.Recording else RecorderState.Ready
    LaunchedEffect(playing) {
        while (playing) {
            playback.tick()
            delay(50)
        }
    }
    Column(modifier.fillMaxWidth().padding(top = 16.dp)) {
        Surface(shape = RoundedCornerShape(28.dp), color = colors.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
            // Always in the same corner, whatever the panel shows.
            if (state != RecorderState.Ready) Box(Modifier.zIndex(1f).fillMaxWidth().padding(4.dp), contentAlignment = Alignment.TopEnd) {
                TextButton(onClick = onDiscard) {
                    Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(str(R.string.cancel))
                }
            }
            // One height for all three, so that the panel doesn't jump between them.
            Crossfade(state, Modifier.heightIn(min = 232.dp), animationSpec = SendMotion.effectsDefault(), label = "recorder") { shown ->
                Column(
                    Modifier.fillMaxWidth().heightIn(min = 232.dp).padding(horizontal = 12.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = if (shown == RecorderState.Recording) Arrangement.Top else Arrangement.Center,
                ) {
                    when (shown) {
                        RecorderState.Ready -> {
                            Box(Modifier.size(88.dp).background(colors.tertiaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                                Icon(Icons.Outlined.Mic, contentDescription = null, tint = colors.onTertiaryContainer, modifier = Modifier.size(44.dp))
                            }
                            Text(str(R.string.tap_to_record_your_voice), style = MaterialTheme.typography.titleMedium, color = colors.onSurface, modifier = Modifier.padding(top = 20.dp))
                        }
                        RecorderState.Recording -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(6.dp).background(colors.error, CircleShape))
                                Spacer(Modifier.width(10.dp))
                                Text(recordingClock(elapsedMillis), style = MaterialTheme.typography.headlineSmall, color = colors.onSurface)
                            }
                            Spacer(Modifier.height(16.dp))
                            LevelDots(levels, colors.onSurface, Modifier.fillMaxWidth().height(90.dp).semantics { contentDescription = str(R.string.audio_recording_waveform) })
                            if (noiseCancellation != null) Box(Modifier.padding(top = 16.dp).height(48.dp), contentAlignment = Alignment.Center) {
                                NoiseCancellationChip(noiseCancellation, onNoiseCancellation)
                            }
                        }
                        RecorderState.Stopped -> if (clip != null) ClipPlayer(
                            clip, playback, playing, onTogglePlay, Modifier.padding(horizontal = 4.dp), buttonSize = 56.dp, waveformHeight = 72.dp,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        // Messages: three equal pills in their own row under the panel.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val pill = Modifier.weight(1f).height(56.dp)
            val pillPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)
            val ready = state == RecorderState.Ready
            Button(
                onClick = if (ready) onCancel else onRestart,
                colors = ButtonDefaults.buttonColors(containerColor = colors.surfaceContainerHigh, contentColor = colors.primary),
                modifier = pill,
                contentPadding = pillPadding,
            ) {
                Icon(if (ready) Icons.Filled.Close else Icons.Filled.RestartAlt, contentDescription = null, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(8.dp))
                PillLabel(if (ready) str(R.string.cancel) else str(R.string.restart))
            }
            Button(
                onClick = if (ready) onStart else onStop,
                enabled = state != RecorderState.Stopped,
                colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError),
                modifier = pill,
            ) {
                Crossfade(ready, animationSpec = SendMotion.effectsDefault(), label = "recordStop") { toStart ->
                    if (toStart) Icon(Icons.Filled.Mic, contentDescription = str(R.string.start_recording), modifier = Modifier.size(28.dp))
                    else Icon(Icons.Filled.Stop, contentDescription = str(R.string.stop_recording), modifier = Modifier.size(28.dp))
                }
            }
            Button(onClick = onAttach, enabled = state != RecorderState.Ready, modifier = pill, contentPadding = pillPadding) {
                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(8.dp))
                PillLabel(str(R.string.attach))
            }
        }
    }
}

private fun recordingClock(millis: Long): String = (millis / 1000).let { "%02d:%02d".format(it / 60, it % 60) }

/** A recorded clip to listen to: round play button, waveform and length. */
@Composable
private fun ClipPlayer(
    clip: VoiceRecording,
    playback: VoicePlayback,
    playing: Boolean,
    onTogglePlay: () -> Unit,
    modifier: Modifier,
    buttonSize: androidx.compose.ui.unit.Dp,
    waveformHeight: androidx.compose.ui.unit.Dp,
) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FilledIconButton(onClick = onTogglePlay, modifier = Modifier.size(buttonSize)) {
            Crossfade(playing, animationSpec = SendMotion.effectsDefault(), label = "playPause") { on ->
                Icon(if (on) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (on) str(R.string.pause_recording) else str(R.string.play_recording))
            }
        }
        Waveform(
            samples = clip.waveform,
            progress = if (playing) playback.progress else 0f,
            played = colors.primary,
            pending = colors.outline,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp).height(waveformHeight).semantics { contentDescription = str(R.string.audio_recording_waveform) },
        )
        Text(formatDuration(if (playing) playback.positionMillis else clip.durationMillis), style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
    }
}

/** A pill's label, smaller where a narrow phone or large text leaves no room. */
@Composable
private fun PillLabel(text: String) = Text(
    text, maxLines = 1, softWrap = false,
    autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize),
)

@Composable
private fun NoiseCancellationChip(on: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        checked = on,
        onCheckedChange = onChange,
        shape = CircleShape,
        color = colors.surface,
        contentColor = colors.onSurface,
        modifier = Modifier.height(32.dp),
    ) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (on) Icons.Outlined.NoiseControlOff else Icons.Outlined.NoiseAware, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(
                buildAnnotatedString {
                    append(str(R.string.noise_cancellation) + " ")
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(if (on) str(R.string.on) else str(R.string.off_2)) }
                },
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}

/** The live microphone level as Messages' dotted line: one dot per slot, stretched into a bar by louder samples, newest on the right. */
@Composable
private fun LevelDots(levels: List<Float>, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val dot = 3.dp.toPx()
        val step = size.width / LIVE_LEVELS
        val mid = size.height / 2f
        val offset = LIVE_LEVELS - levels.size
        for (slot in 0 until LIVE_LEVELS) {
            val level = levels.getOrNull(slot - offset) ?: 0f
            val height = (size.height * level.coerceIn(0f, 1f)).coerceAtLeast(dot)
            val x = step * slot + (step - dot) / 2f
            drawRoundRect(color, topLeft = Offset(x, mid - height / 2f), size = Size(dot, height), cornerRadius = CornerRadius(dot / 2f))
        }
    }
}

/** How many recent levels [LevelDots] shows across its width. */
internal const val LIVE_LEVELS = 53

/** A finished clip attached to the composer, sent with the round send button. */
@Composable
internal fun AttachedRecordingBar(clip: VoiceRecording, playback: VoicePlayback, playing: Boolean, onDelete: () -> Unit, onTogglePlay: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(playing) {
        while (playing) {
            playback.tick()
            delay(50)
        }
    }
    Row(modifier.padding(start = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerHighest, modifier = Modifier.weight(1f)) {
            ClipPlayer(clip, playback, playing, onTogglePlay, Modifier.padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), buttonSize = 40.dp, waveformHeight = 32.dp)
        }
        IconButton(onClick = onDelete) { Icon(Icons.Filled.Close, contentDescription = str(R.string.delete_recording), tint = colors.onSurfaceVariant) }
    }
}
