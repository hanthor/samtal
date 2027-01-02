package dev.send.matrix

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineFocus

/** A conversation's threads and what its screens do with them. */
internal class ThreadActions(
    /** Last answered first. */
    val threads: List<ConversationThread>,
    /** Root events of the threads with unread replies. */
    val unread: Set<String>,
    val open: (rootId: String) -> Unit,
    /** Loads more of a long list. */
    val more: () -> Unit = {},
    val markAllRead: () -> Unit = {},
)

/**
 * The open conversation's threads, following [room] and the loaded [messages]. [recheck] changing
 * (the app coming back to the front) asks every thread's receipt again; between those, see
 * [ThreadReceiptGate].
 */
@Composable
internal fun rememberThreadActions(repository: MatrixRepository, room: Room?, timeline: Timeline?, roomId: String, messages: List<MatrixMessage>, recheck: Int = 0, open: (rootId: String) -> Unit): ThreadActions {
    val scope = rememberCoroutineScope()
    var list by remember(room) { mutableStateOf<RoomThreads?>(null) }
    LaunchedEffect(room) {
        val current = room ?: return@LaunchedEffect
        val opened = withContext(NonCancellable) { repository.openRoomThreads(current) }
        try {
            list = opened
            opened.more()
            awaitCancellation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Threads under loaded messages still show.
            android.util.Log.w("Send", "The list of threads is unavailable", failure)
            awaitCancellation()
        } finally {
            opened.close()
        }
    }
    LaunchedEffect(timeline) {
        val current = timeline ?: return@LaunchedEffect
        delay(500)
        // This device may only have the newest messages, and all of those in threads: then the page before them is wanted.
        if (repository.messages.value.isNotEmpty()) return@LaunchedEffect
        try {
            repository.paginateOlder(current)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("Send", "Older messages could not be loaded", failure)
        }
    }
    val listed by (list?.threads ?: remember { MutableStateFlow(emptyList()) }).collectAsState()
    // A publish that changes no thread (a reaction elsewhere) hands back the same list, so what
    // follows it — the receipt check, the list screen — isn't run again for nothing.
    val shownThreads = remember(room) { arrayOfNulls<List<ConversationThread>>(1) }
    val threads = remember(listed, messages) {
        val next = currentThreads(listed, messages)
        val shown = shownThreads[0]
        if (shown != null && shown == next) shown else next.also { shownThreads[0] = it }
    }
    val read by repository.threadReads.read.collectAsState()
    val waiting by repository.threadReads.waiting.collectAsState()
    // A reply just made a thread of a message that is neither loaded nor listed.
    val unlisted = waiting[roomId].orEmpty().keys - threads.mapTo(HashSet()) { it.rootId }
    LaunchedEffect(list, unlisted) {
        val current = list ?: return@LaunchedEffect
        if (unlisted.isEmpty()) return@LaunchedEffect
        try {
            current.reload()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("Send", "The list of threads is unavailable", failure)
        }
    }
    var unread by remember(room) { mutableStateOf<Set<String>>(emptySet()) }
    val receipts = remember(room) { ThreadReceiptGate() }
    // Only somebody else's newest reply can wait, and one this device already read needs no receipt asked for.
    // Keyed on the candidates themselves, not the thread list: a publish that changes none of them
    // (a reaction elsewhere) doesn't run this at all, and the gate keeps the rest to the threads
    // whose newest reply is new. See [ThreadReceiptGate].
    val candidates = remember(threads, read) {
        threads.mapNotNull { thread ->
            val latest = thread.thread.latest
            if (latest != null && !latest.own && latest.timestampMillis > (read[thread.rootId] ?: 0L)) thread.rootId to latest.timestampMillis else null
        }
    }
    LaunchedEffect(room, candidates, waiting[roomId], recheck) {
        val current = room ?: return@LaunchedEffect
        val ask = receipts.askFor(candidates, waiting[roomId].orEmpty().keys, recheck)
        val asked = if (ask.isEmpty()) emptyMap() else repository.threadReadAt(current, ask)
        unread = candidates.filterTo(ArrayList()) { (rootId, latest) ->
            val readAt = asked[rootId] ?: receipts.readAt(rootId, latest) ?: 0L
            val waits = latest > readAt
            receipts.remember(rootId, latest, readAt, waits)
            // The list has to know as well: the SDK doesn't tell it that a conversation's newest message is in a thread.
            if (waits && waiting[roomId]?.get(rootId).let { it == null || it < latest }) repository.noteThreadReply(roomId, rootId, latest)
            waits
        }.mapTo(HashSet()) { it.first }
    }
    return ThreadActions(
        threads = threads,
        unread = unread,
        open = open,
        more = {
            scope.launch {
                try {
                    list?.more()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    android.util.Log.w("Send", "More threads could not be loaded", failure)
                }
            }
        },
        markAllRead = {
            val picked = threads.filter { it.rootId in unread }
            scope.launch {
                try {
                    if (room != null) picked.forEach { repository.markThreadRead(room, it) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    android.util.Log.w("Send", "Threads could not be marked as read", failure)
                }
            }
        },
    )
}

/** The thread [rootId] over its conversation, on a timeline of its own; nothing while [rootId] is null. */
@Composable
internal fun ThreadOverlay(
    /** Set where the conversation around it has moved; nothing can be written in its threads either. */
    moved: MovedActions?,
    rootId: String?,
    repository: MatrixRepository,
    room: Room?,
    roomId: String,
    title: String,
    isDirect: Boolean,
    dmUserId: String?,
    encrypted: Boolean,
    /** Runs what has to outlive the screen, such as an upload. */
    scope: CoroutineScope,
    /** The thread is in front and Send is on screen, so what arrives has been read. */
    onScreen: Boolean,
    jumpToEventId: String?,
    onJumped: () -> Unit,
    onForward: (Timeline, List<MatrixMessage>) -> Unit,
    decryptionActionLabel: String?,
    onDecryptionAction: () -> Unit,
    details: ConversationDetailsActions?,
    pins: PinActions?,
    starredIds: Set<String>,
    remindedIds: Set<String>,
    ownUserId: String?,
    chatSettings: ChatSettings,
    textZoom: Float,
    onTextZoom: ((Float) -> Unit)?,
    linkPreviews: Boolean,
    sounds: Boolean,
    expressive: Boolean,
    suggestReplies: Boolean,
    largeRoom: Boolean,
    /** What waits on this device; of it the thread shows its own held messages. */
    scheduled: List<ScheduledMessage>,
    /** Undo send's wait; 0 when it is off. */
    holdSeconds: Int,
    onClose: () -> Unit,
) {
    // The last thread and room, for the way out.
    val shown = remember { arrayOfNulls<Pair<Room, String>>(1) }
    if (rootId != null && room != null) shown[0] = room to rootId
    AnimatedVisibility(visible = rootId != null && room != null, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
        val (openRoom, root) = shown[0] ?: return@AnimatedVisibility
        key(openRoom, root) {
            val context = LocalContext.current
            val draftKey = threadDraftKey(roomId, root)
            var draft by remember { mutableStateOf(repository.drafts.value[draftKey].orEmpty()) }
            var error by remember { mutableStateOf("") }
            var uploads by remember { mutableIntStateOf(0) }
            var hasOlder by remember { mutableStateOf(false) }
            var side by remember { mutableStateOf<SideTimeline?>(null) }
            var readBefore by remember { mutableStateOf(0L) }
            LaunchedEffect(Unit) {
                val opened = try {
                    readBefore = repository.threadReadAt(openRoom, root)
                    withContext(NonCancellable) { repository.openSideTimeline(openRoom, TimelineFocus.Thread(root)) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = failure.message ?: str(R.string.this_thread_could_not_be_opened)
                    return@LaunchedEffect
                }
                try {
                    side = opened
                    // What this device has of a thread may be nothing yet.
                    hasOlder = !repository.paginateOlder(opened.timeline)
                    awaitCancellation()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = failure.message ?: str(R.string.this_thread_could_not_be_loaded)
                    awaitCancellation()
                } finally {
                    opened.close()
                }
            }
            val messages by (side?.messages ?: remember { MutableStateFlow(emptyList()) }).collectAsState()
            val newest = messages.lastOrNull()
            LaunchedEffect(onScreen, side, newest?.id) {
                val current = side ?: return@LaunchedEffect
                if (!onScreen || newest == null) return@LaunchedEffect
                try {
                    // Leaving at once must not cancel the receipt.
                    withContext(NonCancellable) { repository.markThreadRead(current.timeline, roomId, root, newest.timestampMillis) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    android.util.Log.w("Send", "Read receipt for a thread could not be sent", failure)
                }
            }
            /** Runs [action] on the thread's timeline; what goes wrong shows above the composer. */
            fun act(failure: String, upload: Boolean = false, failed: () -> Unit = {}, action: suspend (SideTimeline) -> Unit) {
                val current = side ?: return failed()
                scope.launch {
                    error = ""
                    if (upload) uploads += 1
                    try {
                        action(current)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (problem: Exception) {
                        error = problem.message ?: failure
                        failed()
                    } finally {
                        if (upload) uploads -= 1
                    }
                }
            }
            fun keep(text: String) = repository.setDraft(draftKey, text)
            ConversationScreen(
                threadOf = title,
                features = repository.roomMarks.marks.collectAsState().value.features(roomId),
                moved = moved,
                title = title,
                encrypted = encrypted,
                isDirect = isDirect,
                dmUserId = dmUserId,
                draft = draft,
                onDraft = { draft = it },
                onKeepDraft = ::keep,
                messages = messages,
                unreadCount = if (readBefore == 0L) 0 else messages.count { !it.own && it.timestampMillis > readBefore },
                onBack = onClose,
                onSend = {},
                onSendMentioning = { replyTo, mentions ->
                    val text = draft
                    if (text.isNotBlank()) {
                        // Taken now, not once it is sent, as the captioned-photo path already did.
                        draft = ""
                        keep("")
                        act(str(R.string.message_could_not_be_sent), failed = {
                            val restored = draftAfterFailedSend(draft, text)
                            draft = restored
                            keep(restored)
                        }) {
                            repository.sendText(it.timeline, openRoom, text, replyTo?.id, mentions)
                        }
                    }
                },
                onSendCaptioned = { staged, replyTo, mentions ->
                    val caption = draft
                    draft = ""
                    keep("")
                    act(str(R.string.attachment_could_not_be_sent), upload = true, failed = {
                        // What was written isn't lost with the photo.
                        if (repository.drafts.value[draftKey].isNullOrBlank()) {
                            draft = caption
                            keep(caption)
                        }
                    }) { repository.sendStaged(it.timeline, openRoom, staged, caption, mentions, replyTo?.id) }
                },
                onSendAttachment = { staged -> act(str(R.string.attachment_could_not_be_sent), upload = true) { repository.sendStaged(it.timeline, openRoom, staged) } },
                onSendVoice = { recording ->
                    if (side == null) recording.file.delete()
                    else act(str(R.string.voice_message_could_not_be_sent), upload = true) { repository.sendVoiceMessage(it.timeline, openRoom, recording) }
                },
                polls = PollActions(
                    create = null,
                    vote = { pollId, answers -> act(str(R.string.your_vote_could_not_be_sent)) { it.timeline.vote(openRoom, pollId, answers) } },
                    end = { pollId -> act(str(R.string.the_poll_could_not_be_ended)) { openRoom.finishPoll(pollId) } },
                ),
                onSendLocation = { place -> act(str(R.string.your_location_could_not_be_sent)) { repository.sendLocation(it.timeline, openRoom, place) } },
                stickers = remember(repository, roomId) {
                    StickerActions(
                        loadPacks = { repository.imagePacks(roomId) },
                        send = { image, asGif ->
                            val relation = threadRelation(root, side?.messages?.value?.lastOrNull { it.id.startsWith("$") }?.id ?: root)
                            if (asGif) repository.sendGif(openRoom, image, relation) else repository.sendSticker(openRoom, image, relation)
                        },
                        add = { uri -> repository.addToUserPack(uri) },
                        remove = { shortcode -> repository.removeFromUserPack(shortcode) },
                    )
                },
                onEdit = { message, text -> act(str(R.string.message_could_not_be_edited)) { repository.editText(it.timeline, openRoom, message.id, text) } },
                onDelete = { message -> act(str(R.string.message_could_not_be_deleted)) { repository.redact(it.timeline, openRoom, message.id) } },
                onResend = { message -> act(str(R.string.message_could_not_be_sent)) { repository.resend(openRoom, it, message.id) } },
                onReact = { eventId, emoji -> act(str(R.string.reaction_could_not_be_sent)) { repository.react(it.timeline, openRoom, eventId, emoji) } },
                onForward = { picked -> side?.let { onForward(it.timeline, picked) } },
                onOlder = {
                    val current = side
                    if (current != null) scope.launch {
                        try {
                            if (repository.paginateOlder(current.timeline)) hasOlder = false
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            android.util.Log.w("Send", "Older replies could not be loaded", failure)
                        }
                    }
                },
                hasOlder = hasOlder,
                jumpToEventId = jumpToEventId.takeIf { messages.isNotEmpty() },
                onJumped = onJumped,
                onLoadUntil = { eventId -> act(str(R.string.the_original_message_isnt_available)) { if (!it.loadUntil(eventId)) error = str(R.string.the_original_message_isnt_available) } },
                onCall = {},
                loadMedia = repository::mediaFile,
                loadLinkPreview = if (linkPreviews) repository::linkPreview else null,
                uploading = uploads > 0,
                error = error,
                decryptionActionLabel = decryptionActionLabel,
                onDecryptionAction = onDecryptionAction,
                // Names the people for mentions; a thread has no details of its own.
                details = details,
                pins = pins,
                starredIds = starredIds,
                onToggleStar = { eventId, star -> act(if (star) str(R.string.message_could_not_be_starred) else str(R.string.message_could_not_be_unstarred)) { repository.setStarred(roomId, eventId, star) } },
                remindedIds = remindedIds,
                onRemind = { message, at ->
                    val store = MessageReminders.get(context)
                    if (at == null) store.remove(message.id) else store.set(MessageReminder(roomId, message.id, title, messagePreviewText(message), at))
                },
                chatSettings = chatSettings,
                ownUserId = ownUserId,
                textZoom = textZoom,
                onTextZoom = onTextZoom,
                sounds = sounds,
                expressive = expressive,
                suggestReplies = suggestReplies,
                largeRoom = largeRoom,
                undoSend = threadUndoSend(ScheduledMessages.get(context), scheduled, roomId, root, holdSeconds) { keep("") },
            )
        }
    }
}

/** Undo send in one thread: its messages wait in the same queue, and stay out of the conversation's own. */
internal fun threadUndoSend(store: ScheduledMessages, scheduled: List<ScheduledMessage>, roomId: String, root: String, holdSeconds: Int, onHeld: () -> Unit) = UndoSendActions(
    held = scheduled.filter { it.roomId == roomId && it.threadRoot == root && it.held && !it.failed },
    hold = if (holdSeconds == 0) null else ({ draft ->
        store.hold(roomId, draft.copy(threadRoot = root), holdSeconds * 1_000L)
        onHeld()
    }),
    undo = store::undo,
)

/** A thread's header: what it is, and which conversation it belongs to. */
@Composable
internal fun ThreadTitle(conversation: String) {
    Column {
        Text(str(R.string.thread), style = MaterialTheme.typography.titleLarge, maxLines = 1)
        Text(listOfNotNull(conversation, writtenFrom()).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** "3 replies" under a message with a thread; opens the thread. */
@Composable
internal fun ThreadPill(thread: MessageThread, unread: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    // At least as tall to the finger as Android asks for; the pill itself is smaller.
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(16.dp),
        color = if (unread) colors.primaryContainer else colors.surfaceContainer,
        contentColor = if (unread) colors.onPrimaryContainer else colors.primary,
        modifier = modifier.semantics { contentDescription = listOfNotNull(str(R.string.thread), repliesLabel(thread.replies), if (unread) str(R.string.unread_3) else null).joinToString() },
    ) {
        Row(Modifier.heightIn(min = 32.dp).padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Forum, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(repliesLabel(thread.replies), style = MaterialTheme.typography.labelLarge, fontWeight = if (unread) FontWeight.Bold else null)
            thread.latest?.let { latest ->
                val time = if (DateUtils.isToday(latest.timestampMillis)) DateUtils.formatDateTime(context, latest.timestampMillis, DateUtils.FORMAT_SHOW_TIME)
                else conversationTimestamp(context, latest.timestampMillis)
                Text(" · $time", style = MaterialTheme.typography.bodySmall, color = if (unread) colors.onPrimaryContainer else colors.onSurfaceVariant)
            }
        }
    }
}

/** Above the messages while threads have unread replies, which don't show among the messages themselves. */
@Composable
internal fun UnreadThreadsBar(actions: ThreadActions?, onList: () -> Unit, modifier: Modifier = Modifier) {
    val unread = actions?.threads.orEmpty().filter { it.rootId in actions?.unread.orEmpty() }
    // What it showed last, for its way out.
    var last by remember { mutableStateOf(unread) }
    if (unread.isNotEmpty()) last = unread
    AnimatedVisibility(
        visible = unread.isNotEmpty(),
        enter = fadeIn(SendMotion.effectsDefault()) + expandVertically(SendMotion.snappy()),
        exit = fadeOut(SendMotion.effectsFast()) + shrinkVertically(SendMotion.snappy()),
        modifier = modifier,
    ) {
        val newest = last.firstOrNull() ?: return@AnimatedVisibility
        val colors = MaterialTheme.colorScheme
        Surface(
            color = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
        ) {
            Row(
                Modifier.clickable(role = Role.Button, onClickLabel = str(R.string.open)) { if (last.size == 1) actions?.open?.invoke(newest.rootId) else onList() }
                    .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Forum, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (last.size == 1) str(R.string.new_replies_in_a_thread) else plural(R.plurals.new_replies_in_threads, last.size), style = MaterialTheme.typography.titleSmall)
                    newest.thread.latest?.let {
                        Text("${it.sender}: ${it.text}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Conversation ⋮ → Threads: every thread, last answered first. */
@Composable
internal fun ThreadsScreen(actions: ThreadActions, onOpen: (rootId: String) -> Unit, onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val leaving = rememberPredictiveBack(onBack = onBack)
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = colors.surfaceContainer,
        topBar = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { ListScreenTopBar(str(R.string.threads), onBack) }
                if (actions.unread.isNotEmpty()) TextButton(
                    onClick = actions.markAllRead,
                    modifier = Modifier.padding(end = 8.dp).statusBarsPadding(),
                ) { Text(str(R.string.mark_all_as_read)) }
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).padding(horizontal = 16.dp),
            contentPadding = sheetContentPadding(padding),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (actions.threads.isEmpty()) item(key = "empty") { EmptyListText(str(R.string.there_are_no_threads_here)) }
            itemsIndexed(actions.threads, key = { _, thread -> thread.rootId }) { index, thread ->
                if (index == actions.threads.lastIndex) LaunchedEffect(actions.threads.size) { actions.more() }
                val unread = thread.rootId in actions.unread
                val sender = if (thread.root.own) str(R.string.you) else thread.root.sender
                Row(
                    sendItemPlacement().fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surface)
                        .clickable(onClickLabel = str(R.string.open_thread)) { onOpen(thread.rootId) }.padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Avatar(name = sender, size = 40.dp)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(sender, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(
                                conversationTimestamp(context, thread.thread.latest?.timestampMillis ?: thread.root.timestampMillis),
                                style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1, modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                        Text(thread.root.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                            val weight = if (unread) FontWeight.Bold else null
                            Text(repliesLabel(thread.thread.replies), style = MaterialTheme.typography.bodySmall, color = colors.primary, fontWeight = weight)
                            Text(
                                thread.thread.latest?.let { " · ${if (it.own) str(R.string.you) else it.sender}: ${it.text}" }.orEmpty(),
                                style = MaterialTheme.typography.bodySmall, color = if (unread) colors.onSurface else colors.onSurfaceVariant, fontWeight = weight,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                            )
                            if (unread) Box(Modifier.padding(start = 8.dp).size(10.dp).background(colors.primary, CircleShape).semantics { contentDescription = str(R.string.unread_2) })
                        }
                    }
                }
            }
        }
    }
}
