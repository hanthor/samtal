package dev.send.matrix

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.launch

/** Messages' quick reactions, shown above a long-pressed message. */
internal val QuickReactions = listOf("👍", "❤️", "😂", "😮", "😢", "😡", "👎")

/** The floating emoji row over a selected message, spread across its width; the trailing button opens the full emoji picker. */
@Composable
internal fun ReactionRow(onReact: (String) -> Unit, onMore: (() -> Unit)?, modifier: Modifier = Modifier, allowed: List<String>? = null) {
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
            if (onMore != null) IconButton(onClick = onMore, modifier = Modifier.weight(1f).height(48.dp)) {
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
    onMoreReactions: (() -> Unit)?,
    onReply: () -> Unit,
    onForward: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onInfo: (() -> Unit)?,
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
            // Messages' pill spans the screen less a small margin; where there is more room, it stays with the message.
            val widest = (constraints.maxWidth - 2 * 8.dp.roundToPx()).coerceAtLeast(0)
            val pillWidth = minOf(widest, 420.dp.roundToPx())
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
                pill.place(if (pillWidth == widest) (constraints.maxWidth - pill.width) / 2 else x(pill.width), pillY)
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
    onInfo: (() -> Unit)?,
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
            if (onInfo != null) MessageActionItem(Icons.Outlined.Info, str(R.string.info), onInfo)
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
 * What is being replied to or edited, with a cancel button: the top of the composer's pill, which squares its top
 * corners to meet it.
 */
@Composable
internal fun ComposerContextBar(title: String, text: String, cancelDescription: String, onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomStart = 6.dp, bottomEnd = 6.dp),
        color = colors.surfaceContainer,
        // As wide as the pill below, which leaves room for the round button beside it.
        modifier = Modifier.fillMaxWidth().padding(end = 64.dp, bottom = 2.dp),
    ) {
        Row(
            Modifier.padding(start = 20.dp, top = 8.dp, end = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(title, style = MaterialTheme.typography.labelLarge, color = colors.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onCancel) { Icon(Icons.Filled.Close, contentDescription = cancelDescription) }
        }
    }
}

/** Most distinct reactions a pill draws; the rest are a "+N" into the same sheet a tap opens. */
internal const val REACTION_PILL_SHOWN = 6

/** Distinct reactions past the pill's cap, for its "+N"; 0 when all of them are drawn. */
internal fun reactionPillOverflow(reactions: List<String>): Int = (reactions.size - REACTION_PILL_SHOWN).coerceAtLeast(0)

/**
 * The reactions on a bubble's corner, each emoji with a count once several people left it. New
 * ones pop in. Past [REACTION_PILL_SHOWN] distinct reactions the pill stops growing — five
 * hundred of them composed five hundred animated texts wider than the bubble — and says "+N"
 * instead; the tap, the sheet and everyone in it are unchanged.
 */
@Composable
internal fun ReactionPill(key: String, reactions: List<String>, count: (emoji: String) -> Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val shown = reactions.take(REACTION_PILL_SHOWN)
    val overflow = reactionPillOverflow(reactions)
    // Reactions there when the row first appears don't pop.
    val settled = remember(key) { shown.toMutableSet() }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerLow,
        // A rim in the sheet's colour keeps the badge apart from the bubble it overlaps.
        border = BorderStroke(2.dp, colors.surface),
        modifier = modifier.clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = str(R.string.see_who_reacted), onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = str(R.string.reactions) },
    ) {
        // One reaction makes a round badge, as in Messages.
        Row(Modifier.defaultMinSize(minWidth = 28.dp, minHeight = 28.dp).padding(horizontal = 6.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            shown.forEach { emoji ->
                androidx.compose.runtime.key(emoji) {
                    val pop = remember { Animatable(if (emoji in settled) 1f else 0f) }
                    LaunchedEffect(Unit) {
                        settled += emoji
                        pop.animateTo(1f, spring(dampingRatio = .45f, stiffness = 500f))
                    }
                    val count = count(emoji)
                    Text(
                        if (count > 1) "$emoji $count" else emoji,
                        fontSize = 14.sp,
                        modifier = Modifier.graphicsLayer {
                            scaleX = pop.value
                            scaleY = pop.value
                        },
                    )
                }
            }
            if (overflow > 0) Text("+$overflow", fontSize = 14.sp, color = colors.onSurfaceVariant)
        }
    }
}
