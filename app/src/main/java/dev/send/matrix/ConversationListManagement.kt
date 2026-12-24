package dev.send.matrix

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the conversation list can do to conversations: swipe, the selection bar and its confirmations. */
internal class ConversationListActions(
    val setArchived: (rooms: List<MatrixRoom>, archived: Boolean) -> Unit,
    val setPinned: (rooms: List<MatrixRoom>, pinned: Boolean) -> Unit,
    val setUnread: (rooms: List<MatrixRoom>, unread: Boolean) -> Unit,
    val setMuted: (rooms: List<MatrixRoom>, muted: Boolean) -> Unit,
    /** Deletes the conversations (after the user confirmed): to the Trash in the lists, for good from the Trash. */
    val delete: (rooms: List<MatrixRoom>) -> Unit,
    /** Blocks the other person of a DM (after the user confirmed). */
    val block: (userId: String) -> Unit,
    /** Reports a DM as spam to the homeserver and blocks the sender (after the user confirmed). */
    val reportSpam: (room: MatrixRoom) -> Unit = {},
    /** Silences message notifications until then ("Mute for…"); null ends that. */
    val setMutedUntil: (rooms: List<MatrixRoom>, untilMillis: Long?) -> Unit = { _, _ -> },
    /** Takes the conversations out of the list until a time; null brings them back now. */
    val snooze: (rooms: List<MatrixRoom>, choice: SnoozeFor?) -> Unit = { _, _ -> },
    /** Labels in the selection bar's menu and what the label screen does; without them there are none. */
    val labels: LabelActions? = null,
    /** Stops nudging about the conversation's newest message. */
    val dismissNudge: (room: MatrixRoom) -> Unit = {},
    /** In place of [block] where the list holds several accounts: only the one in that conversation blocks. */
    val blockIn: ((room: MatrixRoom, userId: String) -> Unit)? = null,
)

/** Unread for the list: new messages, or marked unread by the user. */
internal val MatrixRoom.isUnread: Boolean get() = unreadCount > 0 || markedUnread

private fun MatrixRoom.blockedBy(blockedUserIds: Set<String>): Boolean = dmUserId != null && dmUserId in blockedUserIds

/**
 * The main list: not archived or snoozed, no blocked person's DM; pinned first, otherwise the SDK's recency order.
 * What a label hides is left out unless [withHidden], and what is snoozed unless [withSnoozed], for search and filters.
 * Of a conversation that moved only the new one is listed; a search finds the old one [withMoved].
 */
internal fun inboxConversations(
    rooms: List<MatrixRoom>, blockedUserIds: Set<String>, trashedRoomIds: Set<String> = emptySet(), withHidden: Boolean = false, withSnoozed: Boolean = false, withMoved: Boolean = false,
): List<MatrixRoom> = rooms.filter {
    !it.archived && (withMoved || !it.replaced) && (withHidden || !it.hiddenByLabel) && (withSnoozed || it.snoozedUntilMillis == null) && !it.blockedBy(blockedUserIds) && it.id !in trashedRoomIds
}.sortedByDescending { it.pinned }

/** The Archived screen's list, in the SDK's recency order. */
internal fun archivedConversations(rooms: List<MatrixRoom>, blockedUserIds: Set<String>, trashedRoomIds: Set<String> = emptySet()): List<MatrixRoom> =
    rooms.filter { it.archived && !it.replaced && !it.blockedBy(blockedUserIds) && it.id !in trashedRoomIds }

/** The Trash screen's list: most recently trashed first. */
internal fun trashedConversations(rooms: List<MatrixRoom>, trashed: Map<String, TrashEntry>): List<MatrixRoom> =
    rooms.filter { it.id in trashed }.sortedByDescending { trashed.getValue(it.id).trashedAtMillis }

/** Selection, pending confirmations and the undo snackbar of one conversation list. */
@Stable
internal class ConversationListState(private val scope: CoroutineScope, /** The Trash screen: Delete is for good. */ val forever: Boolean = false) {
    val snackbar = SnackbarHostState()
    /** Selected conversation IDs, in the order they were picked. */
    var selectedIds by mutableStateOf<List<String>>(emptyList())
    var confirmDelete by mutableStateOf<List<MatrixRoom>?>(null)
    var confirmBlock by mutableStateOf<MatrixRoom?>(null)
    /** Conversations being asked about: how long to mute them, until when to snooze them. */
    var mutingFor by mutableStateOf<List<MatrixRoom>?>(null)
    var snoozing by mutableStateOf<List<MatrixRoom>?>(null)
    var labelling by mutableStateOf<List<MatrixRoom>?>(null)
    val selecting: Boolean get() = selectedIds.isNotEmpty()

    fun toggle(room: MatrixRoom) {
        selectedIds = if (room.id in selectedIds) selectedIds - room.id else selectedIds + room.id
    }

    fun clearSelection() {
        selectedIds = emptyList()
    }

    /** Archives (or unarchives) [rooms] and offers Undo, which also re-pins what archiving unpinned. */
    fun archive(rooms: List<MatrixRoom>, archived: Boolean, actions: ConversationListActions) {
        if (rooms.isEmpty()) return
        clearSelection()
        actions.setArchived(rooms, archived)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(
                if (archived) plural(R.plurals.conversations_archived, rooms.size)
                else plural(R.plurals.conversations_unarchived, rooms.size),
                actionLabel = str(R.string.undo),
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) {
                actions.setArchived(rooms, !archived)
                if (archived) rooms.filter { it.pinned }.takeIf { it.isNotEmpty() }?.let { actions.setPinned(it, true) }
            }
        }
    }

    /** Snoozes [rooms] and offers Undo; [until] says until when. */
    fun snooze(rooms: List<MatrixRoom>, choice: SnoozeFor, until: String, actions: ConversationListActions) {
        clearSelection()
        actions.snooze(rooms, choice)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val said = if (rooms.size == 1) str(R.string.snoozed_until, until) else plural(R.plurals.conversations_snoozed_until, rooms.size, until)
            if (snackbar.showSnackbar(said, actionLabel = str(R.string.undo), duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) actions.snooze(rooms, null)
        }
    }
}

@Composable
internal fun rememberConversationListState(forever: Boolean = false): ConversationListState {
    val scope = rememberCoroutineScope()
    return remember(scope, forever) { ConversationListState(scope, forever) }
}

/**
 * Scroll state for a conversation list that stays at the top while rows move up (a new message, a pin, a new
 * conversation) and the user left it at the top, as in Messages; LazyColumn would otherwise keep its first visible
 * row in place and push the new one above the viewport. [topKey] is the first row's key.
 *
 * Where the user left the list is recorded when a scroll ends (row insertions don't scroll), and the list returns
 * to the top after layout. Requesting the position during composition isn't safe here: the list is subcomposed
 * inside Scaffold's measure pass, and `requestScrollToItem` forces a remeasure. [kept] is a state that outlives the list.
 */
@Composable
internal fun rememberTopAnchoredListState(topKey: Any?, kept: LazyListState? = null): LazyListState {
    val state = kept ?: rememberLazyListState()
    // A list that comes back scrolled (another account was shown meanwhile) stays where it was.
    var leftAtTop by remember(state) { mutableStateOf(state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.collect { scrolling ->
            if (!scrolling) leftAtTop = state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0
        }
    }
    LaunchedEffect(topKey) {
        // scrollToItem forgets the remembered first-row key, so this holds whether or not the new layout ran yet.
        if (leftAtTop) state.scrollToItem(0)
    }
    return state
}

/**
 * Conversation rows with Messages' list gestures: swipe either way archives ([archivedView]: unarchives), long-press
 * starts selection and taps then add or remove rows. Without [actions] the rows only open.
 */
internal fun LazyListScope.managedConversationRows(
    rooms: List<MatrixRoom>,
    mutedRoomIds: Set<String>,
    state: ConversationListState,
    actions: ConversationListActions?,
    archivedView: Boolean,
    onOpen: (MatrixRoom) -> Unit,
    /** The conversation open beside the list (two panes), highlighted. */
    openRoomId: String? = null,
    /** Settings → Swipe actions; the Archived screen always unarchives. */
    swipeActions: SwipeActions = SwipeActions(),
    mutedForNowIds: Set<String> = emptySet(),
) {
    items(rooms, key = { it.id }) { room ->
        val selecting = state.selecting
        // Archive flies the row off; delete asks first and read/unread toggles in place, so those spring back.
        fun perform(action: SwipeAction) {
            if (actions == null) return
            when (action) {
                SwipeAction.Archive -> state.archive(listOf(room), archived = !archivedView, actions)
                SwipeAction.Delete -> state.confirmDelete = listOf(room)
                SwipeAction.MarkRead -> actions.setUnread(listOf(room), !room.isUnread)
                SwipeAction.Snooze -> if (room.snoozedUntilMillis != null) actions.snooze(listOf(room), null) else state.snoozing = listOf(room)
                SwipeAction.None -> Unit
            }
        }
        val effective = if (archivedView) SwipeActions(SwipeAction.Archive, SwipeAction.Archive) else swipeActions
        Box(sendItemPlacement()) {
            SwipeConversation(
                enabled = actions != null && !selecting,
                swipeActions = effective,
                unarchive = archivedView,
                unread = room.isUnread,
                onSwiped = ::perform,
            ) { lifted ->
                ConversationRow(
                    room = room,
                    muted = room.allIn(mutedRoomIds),
                    selected = room.id in state.selectedIds,
                    open = room.id == openRoomId,
                    mutedForNow = room.allIn(mutedForNowIds),
                    lifted = lifted,
                    onDismissNudge = if (actions != null && !selecting && room.nudge != null) ({ actions.dismissNudge(room) }) else null,
                    onClick = { if (selecting) state.toggle(room) else onOpen(room) },
                    onLongClick = if (actions != null) ({ state.toggle(room) }) else null,
                    // TalkBack can't swipe the row: the swipe actions are custom actions on it.
                    accessibilityActions = if (actions != null && !selecting) {
                        listOf(effective.start, effective.end).distinct().filter { it != SwipeAction.None }.map { action ->
                            androidx.compose.ui.semantics.CustomAccessibilityAction(swipeActionLabel(action, archivedView, room.isUnread)) {
                                perform(action)
                                true
                            }
                        }
                    } else emptyList(),
                )
            }
        }
    }
}

/** What a swipe action is called on the track and for TalkBack, given the row's state. */
internal fun swipeActionLabel(action: SwipeAction, archivedView: Boolean, unread: Boolean): String = when (action) {
    SwipeAction.Archive -> if (archivedView) str(R.string.unarchive) else str(R.string.archive)
    SwipeAction.Delete -> str(R.string.delete)
    SwipeAction.MarkRead -> if (unread) str(R.string.mark_as_read) else str(R.string.mark_as_unread)
    SwipeAction.Snooze -> str(R.string.snooze)
    SwipeAction.None -> str(R.string.none)
}

/** Keeps the selection to rooms still on screen (another device may archive or delete one meanwhile). */
@Composable
internal fun PruneSelection(state: ConversationListState, rooms: List<MatrixRoom>) {
    LaunchedEffect(rooms) {
        val visible = rooms.mapTo(HashSet()) { it.id }
        if (state.selectedIds.any { it !in visible }) state.selectedIds = state.selectedIds.filter { it in visible }
    }
    BackHandler(enabled = state.selecting) { state.clearSelection() }
}

/**
 * Messages' conversation swipe: the row lifts onto a tinted pill and follows the finger either way over a
 * primary-coloured track whose archive glyph grows in on the uncovered side; a haptic tick marks the threshold.
 * Released past it (or flung), the row springs off-screen and [onSwiped] runs; otherwise it springs back.
 */
@Composable
internal fun SwipeToArchive(enabled: Boolean, unarchive: Boolean, onSwiped: () -> Unit, content: @Composable (lifted: Boolean) -> Unit) =
    SwipeConversation(enabled, SwipeActions(), unarchive, unread = false, onSwiped = { onSwiped() }, content = content)

/**
 * [SwipeToArchive] with Messages' configurable swipe actions: each direction has its own action (none disables
 * that direction), drawn on the track in its own colour. Archive flies the row off; delete and mark read/unread
 * spring the row back once [onSwiped] has been called, because they ask or act in place.
 */
@Composable
internal fun SwipeConversation(
    enabled: Boolean,
    swipeActions: SwipeActions,
    unarchive: Boolean,
    unread: Boolean,
    onSwiped: (SwipeAction) -> Unit,
    content: @Composable (lifted: Boolean) -> Unit,
) {
    val swipeThreshold = rememberSwipeThreshold()
    val density = LocalDensity.current
    var width by remember { mutableIntStateOf(0) }
    var offset by remember { mutableFloatStateOf(0f) }
    val swiped by rememberUpdatedState(onSwiped)
    val threshold = width * ARCHIVE_SWIPE_FRACTION
    val flingVelocity = with(density) { ARCHIVE_FLING_VELOCITY.toPx() }
    val startEnabled = swipeActions.start != SwipeAction.None
    val endEnabled = swipeActions.end != SwipeAction.None
    val dragState = rememberDraggableState { delta ->
        val min = if (endEnabled) -width.toFloat() else 0f
        val max = if (startEnabled) width.toFloat() else 0f
        offset = (offset + delta).coerceIn(min, max)
        swipeThreshold.update(width > 0 && abs(offset) >= threshold)
    }
    val action = if (offset > 0f) swipeActions.start else swipeActions.end
    Box(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { width = it.width }
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                enabled = enabled && (startEnabled || endEnabled),
                onDragStopped = { velocity ->
                    val flung = abs(velocity) > flingVelocity && sign(velocity) == sign(offset) && abs(offset) > threshold / 3f
                    val chosen = if (offset > 0f) swipeActions.start else swipeActions.end
                    val fire = (swipeThreshold.release() || flung) && chosen != SwipeAction.None
                    val target = if (fire && chosen == SwipeAction.Archive) sign(offset) * width else 0f
                    animate(offset, target, initialVelocity = velocity, animationSpec = SendMotion.swipeSettle()) { value, _ -> offset = value }
                    if (fire) swiped(chosen)
                },
            ),
    ) {
        if (offset != 0f) {
            val colors = MaterialTheme.colorScheme
            val progress = if (threshold > 0f) (abs(offset) / threshold).coerceIn(0f, 1f) else 0f
            val (track, onTrack) = when (action) {
                SwipeAction.Delete -> colors.error to colors.onError
                SwipeAction.MarkRead -> colors.tertiary to colors.onTertiary
                SwipeAction.Snooze -> colors.secondary to colors.onSecondary
                else -> colors.primary to colors.onPrimary
            }
            Box(
                Modifier.matchParentSize().background(track),
                contentAlignment = if (offset > 0f) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Icon(
                    when (action) {
                        SwipeAction.Delete -> Icons.Outlined.Delete
                        SwipeAction.MarkRead -> if (unread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread
                        SwipeAction.Snooze -> Icons.Outlined.Snooze
                        else -> if (unarchive) Icons.Outlined.Unarchive else Icons.Outlined.Archive
                    },
                    contentDescription = swipeActionLabel(action, unarchive, unread),
                    tint = onTrack,
                    modifier = Modifier.padding(horizontal = 24.dp).graphicsLayer {
                        val scale = 0.7f + 0.3f * progress
                        scaleX = scale
                        scaleY = scale
                        alpha = 0.4f + 0.6f * progress
                    },
                )
            }
        }
        Box(Modifier.offset { IntOffset(offset.roundToInt(), 0) }) { content(offset != 0f) }
    }
}

/** Fraction of the row width past which a released swipe archives. */
private const val ARCHIVE_SWIPE_FRACTION = 0.35f
private val ARCHIVE_FLING_VELOCITY = 600.dp

/**
 * Messages' contextual top bar while conversations are selected: close, the count, Pin, Snooze, Archive and Delete, with
 * Mark as read/unread, Mute, Mute for… and (for one DM) Block under ⋮ as plain text items. The Archived screen offers
 * Unarchive and no Pin.
 */
@Composable
internal fun ConversationSelectionBar(
    selected: List<MatrixRoom>,
    mutedRoomIds: Set<String>,
    state: ConversationListState,
    actions: ConversationListActions,
    archivedView: Boolean,
    mutedForNowIds: Set<String> = emptySet(),
) {
    val colors = MaterialTheme.colorScheme
    var showMenu by remember { mutableStateOf(false) }
    Surface(color = colors.surfaceContainer, modifier = Modifier.statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = state::clearSelection) { Icon(Icons.Filled.Close, contentDescription = str(R.string.close)) }
            Text(
                selected.size.toString(),
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface,
                modifier = Modifier.padding(start = 8.dp).weight(1f),
            )
            if (!archivedView) {
                val unpin = selected.isNotEmpty() && selected.all { it.pinned }
                IconButton(onClick = { actions.setPinned(selected, !unpin); state.clearSelection() }) {
                    Icon(if (unpin) Icons.Filled.PushPin else Icons.Outlined.PushPin, contentDescription = if (unpin) str(R.string.unpin_conversation) else str(R.string.pin_conversation))
                }
                val unsnooze = selected.isNotEmpty() && selected.all { it.snoozedUntilMillis != null }
                IconButton(onClick = { if (unsnooze) { actions.snooze(selected, null); state.clearSelection() } else state.snoozing = selected }) {
                    Icon(if (unsnooze) Icons.Filled.Snooze else Icons.Outlined.Snooze, contentDescription = if (unsnooze) str(R.string.unsnooze) else str(R.string.snooze))
                }
            }
            IconButton(onClick = { state.archive(selected, archived = !archivedView, actions) }) {
                Icon(
                    if (archivedView) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
                    contentDescription = if (archivedView) str(R.string.unarchive) else str(R.string.archive),
                )
            }
            IconButton(onClick = { state.confirmDelete = selected }) { Icon(Icons.Outlined.Delete, contentDescription = str(R.string.trash)) }
            Box {
                IconButton(onClick = { showMenu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = str(R.string.more_options)) }
                SendDropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    val markRead = selected.any { it.isUnread }
                    SendMenuItem(if (markRead) str(R.string.mark_as_read) else str(R.string.mark_as_unread)) { showMenu = false; actions.setUnread(selected, !markRead); state.clearSelection() }
                    val unmute = selected.isNotEmpty() && selected.all { it.allIn(mutedRoomIds) }
                    SendMenuItem(if (unmute) str(R.string.unmute) else str(R.string.mute)) { showMenu = false; actions.setMuted(selected, !unmute); state.clearSelection() }
                    if (actions.labels != null && !archivedView) SendMenuItem(str(R.string.labels)) { showMenu = false; state.labelling = selected }
                    if (!archivedView) {
                        val mutedForNow = selected.isNotEmpty() && selected.all { it.allIn(mutedForNowIds) }
                        SendMenuItem(if (mutedForNow) str(R.string.turn_notifications_back_on) else str(R.string.mute_for)) {
                            showMenu = false
                            if (mutedForNow) { actions.setMutedUntil(selected, null); state.clearSelection() } else state.mutingFor = selected
                        }
                    }
                    val dm = selected.singleOrNull()?.takeIf { it.dmUserId != null }
                    if (dm != null) {
                        SendMenuItem(str(R.string.block_2)) { showMenu = false; state.confirmBlock = dm }
                    }
                }
            }
        }
    }
}

/** Delete and Block confirmations for a conversation list. */
@Composable
internal fun ConversationListDialogs(state: ConversationListState, actions: ConversationListActions) {
    state.confirmDelete?.let { rooms ->
        val confirm = {
            state.confirmDelete = null
            state.clearSelection()
            actions.delete(rooms)
        }
        val dismiss = { state.confirmDelete = null }
        if (!state.forever) TrashDialog(rooms.size, onConfirm = confirm, onDismiss = dismiss) else AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(plural(R.plurals.delete_conversations, rooms.size)) },
            text = {
                Text(
                    if (rooms.size == 1) str(R.string.youll_leave_this_conversation_for_good_and)
                    else str(R.string.youll_leave_these_conversations_for_good_and),
                )
            },
            confirmButton = { TextButton(onClick = confirm) { Text(str(R.string.delete)) } },
            dismissButton = { TextButton(onClick = dismiss) { Text(str(R.string.cancel)) } },
        )
    }
    state.confirmBlock?.let { room ->
        val userId = room.dmUserId ?: return@let
        BlockDialog(room.name, userId, canReport = true, onConfirm = { report ->
            state.confirmBlock = null
            state.clearSelection()
            if (report) actions.reportSpam(room) else actions.blockIn?.invoke(room, userId) ?: actions.block(userId)
        }, onDismiss = { state.confirmBlock = null })
    }
    state.mutingFor?.let { rooms ->
        MuteForDialog(rooms.size, onPick = { until ->
            state.mutingFor = null
            state.clearSelection()
            actions.setMutedUntil(rooms, until)
        }, onDismiss = { state.mutingFor = null })
    }
    state.snoozing?.let { rooms ->
        val context = LocalContext.current
        SnoozeSheet(rooms.size, onPick = { choice ->
            state.snoozing = null
            state.snooze(rooms, choice, snoozeTime(context, choice.untilMillis), actions)
        }, onDismiss = { state.snoozing = null })
    }
}

/** Messages' Archived screen (account menu → Archived): swipe or select to unarchive, tap to open. */
@Composable
internal fun ArchivedScreen(
    rooms: List<MatrixRoom>,
    mutedRoomIds: Set<String>,
    actions: ConversationListActions,
    onOpen: (MatrixRoom) -> Unit,
    onBack: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val state = rememberConversationListState()
    val leaving = rememberPredictiveBack(onBack = onBack)
    PruneSelection(state, rooms)
    val selected = state.selectedIds.mapNotNull { id -> rooms.firstOrNull { it.id == id } }
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = colors.surfaceContainer,
        snackbarHost = { SnackbarHost(state.snackbar) },
        topBar = {
            if (state.selecting) {
                ConversationSelectionBar(selected, mutedRoomIds, state, actions, archivedView = true)
            } else {
                ListScreenTopBar(str(R.string.archived), onBack)
            }
        },
    ) { padding ->
        ContentSheet(padding) {
            LazyColumn(state = rememberTopAnchoredListState(rooms.firstOrNull()?.id), contentPadding = sheetContentPadding(padding)) {
                if (rooms.isEmpty()) {
                    // Messages centres this line on the empty sheet.
                    item(key = "empty") {
                        Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                            EmptyListText(str(R.string.archived_conversations_appear_here))
                        }
                    }
                }
                managedConversationRows(rooms, mutedRoomIds, state, actions, archivedView = true, onOpen = onOpen)
            }
        }
    }
    ConversationListDialogs(state, actions)
}

/**
 * Messages' Trash (account menu → Trash): deleted conversations wait here for 30 days. Each row shows when it was
 * deleted and restores on tap of Restore; long-press selects for Delete forever; ⋮ empties the Trash.
 */
@Composable
internal fun TrashScreen(
    rooms: List<MatrixRoom>,
    trashed: Map<String, TrashEntry>,
    mutedRoomIds: Set<String>,
    onRestore: (List<MatrixRoom>) -> Unit,
    /** Leaves and forgets the conversations (after the user confirmed). */
    onDeleteForever: (List<MatrixRoom>) -> Unit,
    onBack: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val state = rememberConversationListState(forever = true)
    val leaving = rememberPredictiveBack(onBack = onBack)
    PruneSelection(state, rooms)
    val selected = state.selectedIds.mapNotNull { id -> rooms.firstOrNull { it.id == id } }
    var showMenu by remember { mutableStateOf(false) }
    var confirmEmpty by remember { mutableStateOf(false) }
    val actions = remember(onRestore, onDeleteForever) {
        ConversationListActions(
            setArchived = { picked, _ -> onRestore(picked) },
            setPinned = { _, _ -> },
            setUnread = { _, _ -> },
            setMuted = { _, _ -> },
            delete = onDeleteForever,
            block = {},
        )
    }
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = colors.surfaceContainer,
        snackbarHost = { SnackbarHost(state.snackbar) },
        topBar = {
            if (state.selecting) {
                TrashSelectionBar(
                    count = selected.size,
                    onClose = { state.clearSelection() },
                    onRestore = { state.clearSelection(); onRestore(selected) },
                    onDelete = { state.confirmDelete = selected },
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back)) }
                    Text(str(R.string.trash), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 8.dp))
                    if (rooms.isNotEmpty()) Box {
                        IconButton(onClick = { showMenu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = str(R.string.more_options)) }
                        SendDropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            SendMenuItem(str(R.string.empty_trash)) { showMenu = false; confirmEmpty = true }
                        }
                    }
                }
            }
        },
    ) { padding ->
        ContentSheet(padding) {
            LazyColumn(state = rememberTopAnchoredListState(rooms.firstOrNull()?.id), contentPadding = sheetContentPadding(padding)) {
                item(key = "about") {
                    Text(
                        str(R.string.conversations_in_the_trash_are_deleted_for),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    )
                }
                if (rooms.isEmpty()) {
                    item(key = "empty") { EmptyListText(str(R.string.the_trash_is_empty)) }
                }
                items(rooms, key = { it.id }) { room ->
                    val selecting = state.selecting
                    val entry = trashed[room.id]
                    Column(sendItemPlacement()) {
                        ConversationRow(
                            room = room,
                            muted = room.allIn(mutedRoomIds),
                            selected = room.id in state.selectedIds,
                            onClick = { if (selecting) state.toggle(room) else onRestore(listOf(room)) },
                            onLongClick = { state.toggle(room) },
                            accessibilityActions = listOf(
                                androidx.compose.ui.semantics.CustomAccessibilityAction(str(R.string.restore)) { onRestore(listOf(room)); true },
                            ),
                        )
                        if (entry != null) {
                            val deletedOn = android.text.format.DateUtils.getRelativeTimeSpanString(
                                entry.trashedAtMillis,
                                System.currentTimeMillis(),
                                android.text.format.DateUtils.DAY_IN_MILLIS,
                            )
                            Row(Modifier.padding(start = 88.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(str(R.string.deleted, deletedOn), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                                TextButton(onClick = { onRestore(listOf(room)) }) { Text(str(R.string.restore)) }
                            }
                        }
                    }
                }
            }
        }
    }
    ConversationListDialogs(state, actions)
    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text(str(R.string.empty_trash_2)) },
            text = { Text(plural(R.plurals.the_conversations_in_the_trash_will_be, rooms.size)) },
            confirmButton = { TextButton(onClick = { confirmEmpty = false; onDeleteForever(rooms) }) { Text(str(R.string.empty_trash)) } },
            dismissButton = { TextButton(onClick = { confirmEmpty = false }) { Text(str(R.string.cancel)) } },
        )
    }
}

/** The Trash's contextual bar while conversations are selected: close, the count, Restore and Delete forever. */
@Composable
private fun TrashSelectionBar(count: Int, onClose: () -> Unit, onRestore: () -> Unit, onDelete: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().background(colors.surfaceContainer).statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = str(R.string.close)) }
        Text(count.toString(), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 8.dp))
        TextButton(onClick = onRestore) { Text(str(R.string.restore)) }
        IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = str(R.string.delete_forever)) }
    }
}

/** Account menu → Spam & blocked: the account's ignored users (blocked or reported as spam), each with Unblock. */
@Composable
internal fun BlockedContactsScreen(userIds: List<String>, onUnblock: (String) -> Unit, onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val leaving = rememberPredictiveBack(onBack = onBack)
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = colors.surfaceContainer,
        topBar = { ListScreenTopBar(str(R.string.spam_blocked), onBack) },
    ) { padding ->
        ContentSheet(padding) {
            LazyColumn(contentPadding = sheetContentPadding(padding)) {
                item(key = "about") {
                    Text(
                        str(R.string.you_wont_receive_calls_or_messages_from_blocked),
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                    )
                }
                if (userIds.isEmpty()) {
                    item(key = "empty") { EmptyListText(str(R.string.no_blocked_contacts_block_or_report_someone)) }
                }
                items(userIds, key = { it }) { userId ->
                    Row(
                        sendItemPlacement().fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val name = userId.removePrefix("@").substringBefore(':')
                        Avatar(name = name, size = 52.dp)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(userId, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = { onUnblock(userId) }) { Text(str(R.string.unblock)) }
                    }
                }
            }
        }
    }
}

/**
 * Conversation ⋮ → Starred: this conversation's starred messages, most recently starred first. Tapping one jumps to
 * it in the thread; the star unstars it.
 */
@Composable
internal fun StarredMessagesScreen(
    title: String,
    isDirect: Boolean,
    /** Starred event IDs; the list reloads when they change. */
    starredIds: Set<String>,
    load: suspend () -> List<StarredMessage>,
    onOpen: (eventId: String) -> Unit,
    onUnstar: (eventId: String) -> Unit,
    onBack: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val leaving = rememberPredictiveBack(onBack = onBack)
    val loaded by produceState<Result<List<StarredMessage>>?>(null, starredIds) {
        value = runCatching { load() }
    }
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = colors.surfaceContainer,
        // Messages shows starred messages as a search: a pill with the filter as a chip in it.
        topBar = {
            Surface(shape = CircleShape, color = colors.surface, modifier = Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back)) }
                    Box(Modifier.background(colors.surfaceContainer, CircleShape).padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(str(R.string.starred), style = MaterialTheme.typography.labelLarge)
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onBack) { Icon(Icons.Filled.Close, contentDescription = str(R.string.close)) }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
            val result = loaded
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                when {
                    result == null -> item(key = "loading") { EmptyListText(str(R.string.loading_starred_messages)) }
                    result.isFailure -> item(key = "error") {
                        EmptyListText(result.exceptionOrNull()?.message ?: str(R.string.starred_messages_could_not_be_loaded))
                    }
                    result.getOrThrow().isEmpty() -> item(key = "empty") {
                        EmptyListText(str(R.string.no_starred_messages_touch_and_hold_a))
                    }
                    else -> items(result.getOrThrow(), key = { it.eventId }) { starred ->
                        val sender = when {
                            starred.own -> str(R.string.you)
                            isDirect -> title
                            else -> starred.sender.ifBlank { title }
                        }
                        Row(
                            sendItemPlacement().fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surface)
                                .clickable { onOpen(starred.eventId) }.padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(name = sender, size = 40.dp)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(sender, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    starred.text ?: str(R.string.message_unavailable),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            starred.timestampMillis?.let { time ->
                                Text(conversationTimestamp(context, time), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1)
                            }
                            IconButton(onClick = { onUnstar(starred.eventId) }) {
                                Box(Modifier.size(24.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Filled.Star, contentDescription = str(R.string.unstar), tint = colors.onPrimary, modifier = Modifier.size(16.dp))
                                }
                            }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Back arrow and title, as on Messages' secondary list screens. */
@Composable
internal fun ListScreenTopBar(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back)) }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
internal fun EmptyListText(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
    )
}
