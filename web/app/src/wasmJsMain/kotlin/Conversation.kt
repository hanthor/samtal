package dev.send.matrix

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val TYPING = "typing"

/** A typing notice lapses after this long without a change, as on the phone. */
private const val TYPING_IDLE_MILLIS = 5_000L

private val canRecord by lazy { VoiceScript.possible() }

/** Neighbours in one cluster of bubbles: the same person on the same day, as in the phone's `sameCluster`. */
private fun together(older: CoreMessage?, newer: CoreMessage?): Boolean =
    older != null && newer != null && older.sender == newer.sender && isSameDay(older.at, newer.at)

/** What is being written, and what it is about. */
private class Writing {
    val draft = TextFieldState()
    var replyTo by mutableStateOf<CoreMessage?>(null)
        private set
    var editing by mutableStateOf<CoreMessage?>(null)
        private set
    var files by mutableStateOf<List<Picked>>(emptyList())
    /** Asks for the cursor back after a choice in a menu. */
    var asks by mutableStateOf(0)
        private set
    private var beforeEdit = ""

    fun reply(message: CoreMessage) {
        if (editing != null) cancel()
        replyTo = message
        asks++
    }

    fun edit(message: CoreMessage) {
        if (editing == null) beforeEdit = draft.text.toString()
        replyTo = null
        editing = message
        draft.setTextAndPlaceCursorAtEnd(message.words)
        asks++
    }

    fun ask() { asks++ }

    /** Leaves the reply or the edit; what was being written before an edit comes back. */
    fun cancel() {
        if (editing != null) draft.setTextAndPlaceCursorAtEnd(beforeEdit)
        editing = null
        replyTo = null
        asks++
    }

    fun add(more: List<Picked>) {
        if (more.isEmpty()) return
        if (editing != null) cancel()
        files = files + more
        asks++
    }

    /** What couldn't be sent comes back, unless something else is being written by now. */
    fun takeBack(text: String, left: List<Picked>, answered: CoreMessage?) {
        if (draft.text.isNotEmpty() || files.isNotEmpty() || editing != null) return
        draft.setTextAndPlaceCursorAtEnd(text)
        files = left
        replyTo = answered
    }

    fun replyDone() { replyTo = null }

    fun clear() {
        draft.clearText()
        files = emptyList()
        editing = null
        replyTo = null
    }
}

/** What the core can pass on; not a poll, for one, which belongs to where it was asked. */
private val FORWARDABLE = setOf("text", "emote", "image", "video", "audio", "voice", "file", "location", "sticker")

private fun actionsFor(message: CoreMessage) = MessageActionSet(
    reply = message.readable && message.sent, copy = message.words.isNotBlank(),
    edit = message.own && message.editable && message.sent && (message.kind == "text" || message.kind == "emote"),
    delete = message.own && !message.deleted && message.kind != "call", forward = message.sent && message.kind in FORWARDABLE, react = message.readable && message.sent, star = false,
)

@OptIn(ExperimentalWasmJsInterop::class)
@Composable
internal fun Conversation(account: Account, room: MatrixRoom, onBack: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val messages = account.messages
    val newestFirst = remember(messages) { messages.asReversed() }
    val list = rememberTopAnchoredListState(if (account.typing.isNotEmpty()) TYPING else newestFirst.firstOrNull()?.key)
    val writing = remember(room.id) { Writing() }
    val me = account.session?.userId().orEmpty()
    var timeShown by remember { mutableStateOf<String?>(null) }
    /** Where the messages in view are, for the menu that opens on one of them. */
    val places = remember(room.id) { mutableStateMapOf<String, Rect>() }
    var menuFor by remember(room.id) { mutableStateOf<String?>(null) }
    var deleting by remember(room.id) { mutableStateOf<CoreMessage?>(null) }
    var forwarding by remember(room.id) { mutableStateOf<CoreMessage?>(null) }
    var reactingTo by remember(room.id) { mutableStateOf<CoreMessage?>(null) }
    var asking by remember(room.id) { mutableStateOf(false) }
    /** The poll whose votes are listed, or that is about to end. */
    var pollOpen by remember(room.id) { mutableStateOf<Pair<String, PollTap>?>(null) }
    val player = remember(room.id) { VoicePlayer(account) }
    val recording = remember(room.id) { Recording() }
    DisposableEffect(room.id) {
        Alerts.take(room.id)
        onDispose { player.stop(); recording.leave(); account.setTyping(room.id, false) }
    }
    DroppedFiles(writing::add)
    LaunchedEffect(room.id) {
        snapshotFlow { writing.draft.text.toString() }.drop(1).collectLatest { text ->
            // What an edit puts there wasn't typed.
            val typed = text.isNotBlank() && text != writing.editing?.words
            account.setTyping(room.id, typed)
            if (typed) {
                delay(TYPING_IDLE_MILLIS)
                account.setTyping(room.id, false)
            }
        }
    }
    LaunchedEffect(newestFirst.firstOrNull()?.key) {
        if (newestFirst.isEmpty()) return@LaunchedEffect
        // What one writes oneself comes into view from anywhere.
        if (newestFirst.first().own && newestFirst.first().state == "sending") list.animateScrollToItem(0)
        account.markRead()
    }
    LaunchedEffect(room.id) {
        snapshotFlow { list.layoutInfo.run { visibleItemsInfo.lastOrNull()?.index to totalItemsCount } }.collect { (last, count) ->
            if (last != null && count > 0 && last >= count - 8) account.older()
        }
    }
    /** Whether it was found. */
    suspend fun goTo(id: String, pages: Int = PAGES_TO_SEARCH): Boolean {
        repeat(pages) {
            // While it opens, or somebody scrolls, that is on its way already.
            snapshotFlow { (account.messages.isNotEmpty() || account.reachedStart) && !account.loadingOlder }.first { it }
            val at = account.messages.asReversed().indexOfFirst { it.id == id }
            if (at >= 0) {
                list.animateScrollToItem(if (account.typing.isNotEmpty()) at + 1 else at)
                return true
            }
            account.older()
        }
        return false
    }
    LaunchedEffect(room.id, account.wanted) {
        val id = account.wanted ?: return@LaunchedEffect
        // Its time shows which one it is.
        if (goTo(id, PAGES_TO_FOUND)) timeShown = account.messages.firstOrNull { it.id == id }?.key
        account.wanted = null
    }
    Box(Modifier.fillMaxSize()) {
    Scaffold(
        containerColor = colors.surfaceContainer,
        snackbarHost = { Hints(account, Modifier.padding(bottom = 72.dp)) },
        topBar = {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back)) } else Spacer(Modifier.width(8.dp))
                Box(Modifier.sendSharedElement(sharedAvatarKey(room.id))) { Avatar(room.name, 40.dp, room.avatarUrl) }
                Text(
                    room.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 12.dp).weight(1f).sendSharedBounds(sharedTitleKey(room.id)),
                )
                // As on the phone, only where the call is as private as the conversation.
                if (room.encrypted) {
                    IconButton(onClick = { account.calls.call(room, video = true) }) { Icon(Icons.Outlined.Videocam, contentDescription = str(R.string.video_call)) }
                    IconButton(onClick = { account.calls.call(room, video = false) }) { Icon(Icons.Outlined.Call, contentDescription = str(R.string.voice_call)) }
                }
            }
        },
    ) { padding ->
        ContentSheet(padding) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                val people = account.onCall[room.id]
                if (people != null && account.calls.current?.room?.id != room.id) {
                    val video = account.callEvents.values.lastOrNull()?.video == true
                    RoomCallBannerRow(RoomCallBanner(people, video)) { account.calls.join(room, video) }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (messages.isEmpty() && !account.reachedStart) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingShapes() }
                    LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true, contentPadding = PaddingValues(vertical = 12.dp)) {
                        if (account.typing.isNotEmpty()) item(key = TYPING) { TypingBubble(account.typing, Modifier.animateItem(placementSpec = SendMotion.placement())) }
                        itemsIndexed(newestFirst, key = { _, message -> message.key }) { at, message ->
                            val older = newestFirst.getOrNull(at + 1)
                            val newer = newestFirst.getOrNull(at - 1)
                            val call = account.callEvent(message, room.id)
                            if (call != null) {
                                Column(Modifier.animateItem(placementSpec = SendMotion.placement())) {
                                    if (older == null || !isSameDay(older.at, message.at)) DayHeader(message.at)
                                    CallEventRow(
                                        call, message.at, onJoin = { account.calls.join(room, call.video) },
                                        onCallBack = if (room.direct && room.encrypted) ({ account.calls.call(room, call.video) }) else null,
                                    )
                                }
                                return@itemsIndexed
                            }
                            TimelineRow(
                                message, me = me, first = !together(older, message), last = !together(message, newer), group = !room.direct,
                                header = older == null || !isSameDay(older.at, message.at),
                                showTime = timeShown == message.key,
                                onClick = {
                                    if (message.state == "failed") scope.launch { account.retry(room.id, message.id) }
                                    else timeShown = if (timeShown == message.key) null else message.key
                                },
                                onMenu = { menuFor = message.key }, onPlace = { places[message.key] = it },
                                onQuote = { id -> scope.launch { goTo(id) } }, onReact = { emoji -> scope.launch { account.react(room.id, message.id, emoji) } },
                                player = player, room = room.id, loadPreview = { account.preview(message) }, onOpen = { account.openAttachment(room.id, message) },
                                onPoll = { tap -> if (tap is PollTap.Vote) account.sending.launch { account.vote(room.id, message.id, tap.optionIds) } else pollOpen = message.id to tap },
                                modifier = Modifier.animateItem(placementSpec = SendMotion.placement()),
                            )
                        }
                    }
                }
                if (recording.running != null) RecordingBar(recording) {
                    val replyTo = writing.replyTo
                    account.sending.launch {
                        val clip = recording.finish()
                        if (clip == null) account.error = str(R.string.voice_message_too_short)
                        else if (account.sendVoice(room.id, clip, fewer(recording.levels), replyTo?.id) && writing.replyTo === replyTo) writing.replyDone()
                    }
                } else Composer(
                    writing, onRecord = if (canRecord) ({ scope.launch { recording.start(account) } }) else null,
                    onSend = {
                        val text = writing.draft.text.trim().toString()
                        val (files, replyTo, editing) = Triple(writing.files, writing.replyTo, writing.editing)
                        if (text.isEmpty() && files.isEmpty()) return@Composer
                        if (editing != null) {
                            writing.cancel()
                            if (text != editing.words) account.sending.launch { account.edit(room.id, editing.id, text) }
                        } else {
                            writing.clear()
                            account.sending.launch {
                                val left = if (files.isEmpty()) emptyList() else account.sendFiles(room.id, files, text, replyTo?.id)
                                val lost = if (files.isEmpty()) !account.send(room.id, text, replyTo?.id) else left.isNotEmpty()
                                if (lost) writing.takeBack(text, left, replyTo)
                            }
                        }
                    },
                    onAttach = { scope.launch { writing.add(Files.pick().await<JsArray<JsFile>>().picked()) } },
                    onPoll = { asking = true },
                )
            }
        }
    }
    AnimatedVisibility(asking, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
        PollForm(open = asking, create = { account.startPoll(room.id, it) }, onClose = { asking = false; writing.ask() })
    }
    }
    pollOpen?.let { (id, tap) ->
        val message = messages.firstOrNull { it.id == id }
        val poll = message?.poll?.shown(message.text)
        if (poll == null) pollOpen = null else {
            // Also of those who haven't written anything.
            val names by produceState(messages.associate { it.sender to it.name }, room.id) { value = value + account.names(room.id) }
            PollDialogs(
                poll, tap, me,
                nameOf = { user -> names[user] ?: if (user == room.dmUserId) room.name else nameOf(user, null) },
                onEnd = { pollOpen = null; account.sending.launch { account.endPoll(room.id, id) } }, onDismiss = { pollOpen = null },
            )
        }
    }
    val chosen = menuFor?.let { key -> messages.firstOrNull { it.key == key } }
    val place = chosen?.let { places[it.key] }
    if (chosen != null && place != null) {
        fun then(act: () -> Unit): () -> Unit = { menuFor = null; act() }
        MessageActionsOverlay(
            bubbles = listOf(place), alignEnd = chosen.own, actions = actionsFor(chosen), onDismiss = { menuFor = null },
            onReact = { emoji -> menuFor = null; scope.launch { account.react(room.id, chosen.id, emoji) } }, onMoreReactions = { menuFor = null; reactingTo = chosen },
            onReply = then { writing.reply(chosen) }, onForward = then { forwarding = chosen }, onCopy = then { copyText(chosen.words) },
            onEdit = then { writing.edit(chosen) }, onDelete = then { deleting = chosen }, onInfo = null,
        )
    }
    forwarding?.let { message ->
        ForwardDialog(account, room.id, said(message.kind, message.text, message.name).orEmpty(), onPick = { to ->
            forwarding = null
            account.sending.launch { if (account.forward(room.id, message.id, to.id)) account.open(to.id) }
        }, onDismiss = { forwarding = null })
    }
    reactingTo?.let { message ->
        Dialog(onDismissRequest = { reactingTo = null }) {
            EmojiCard { emoji ->
                reactingTo = null
                // What one reacted with already stays; the pill under the message takes it back.
                if (message.reactions.none { it.emoji == emoji && it.own }) scope.launch { account.react(room.id, message.id, emoji) }
            }
        }
    }
    deleting?.let { message ->
        DeleteMessageDialog(
            onDelete = {
                deleting = null
                if (writing.replyTo?.key == message.key || writing.editing?.key == message.key) writing.cancel()
                scope.launch { account.delete(room.id, message.id) }
            },
            onDismiss = { deleting = null },
        )
    }
}

/** The phone's screen, for a keyboard: the cursor starts in the question, and Tab goes round in here, not into the conversation behind it. */
@Composable
private fun PollForm(open: Boolean, create: suspend (PollDraft) -> Unit, onClose: () -> Unit) {
    val focus = LocalFocusManager.current
    val question = remember { FocusRequester() }
    LaunchedEffect(Unit) { question.requestFocus() }
    Box(
        Modifier.onPreviewKeyEvent { event ->
            if (event.key != Key.Tab) return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyDown) focus.moveFocus(if (event.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
            true
        }.focusProperties {
            onExit = { if (open && (requestedFocusDirection == FocusDirection.Next || requestedFocusDirection == FocusDirection.Previous)) question.requestFocus() }
        }.focusGroup(),
    ) { CreatePollScreen(create, onClose, first = Modifier.focusRequester(question)) }
}

@Composable
private fun ColumnScope.DayHeader(at: Long) = Text(
    dayHeader(at), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 12.dp),
)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TimelineRow(
    message: CoreMessage, me: String, first: Boolean, last: Boolean, group: Boolean, header: Boolean, showTime: Boolean, onClick: () -> Unit, onMenu: () -> Unit,
    onPlace: (Rect) -> Unit, onQuote: (id: String) -> Unit, onReact: (emoji: String) -> Unit, player: VoicePlayer, room: String,
    loadPreview: suspend () -> ImageBitmap?, onOpen: suspend () -> Unit, onPoll: (PollTap) -> Unit, modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val has = actionsFor(message)
    val menu = { if (has.reply || has.copy || has.edit || has.delete || has.react || has.forward) onMenu() }
    Column(modifier.fillMaxWidth().padding(top = if (first) 8.dp else 0.dp)) {
        if (header) DayHeader(message.at)
        val beside = group && !message.own
        if (beside && first) Text(message.name, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 60.dp, bottom = 2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            if (beside) Box(Modifier.padding(start = 8.dp).size(32.dp)) { if (last) Avatar(message.name, 32.dp, message.avatar) }
            // A right click does here what holding a finger down does. Not before the button is up: the menu would take that for a click beside it.
            val pressed = Modifier.onPointerEvent(PointerEventType.Release) { event -> if (event.button == PointerButton.Secondary) menu() }
            Column(Modifier.weight(1f)) {
                val attachment = message.attachment
                val quote = message.reply?.shown(me)
                val words = if (attachment == null) said(message.kind, message.text, message.name).orEmpty() else message.words
                if (attachment != null) AttachmentPart(
                    message, attachment, quote, shape = bubbleShape(message.own, first, last && words.isEmpty()), onQuote = onQuote, player = player, room = room, loadPreview = loadPreview, onOpen = onOpen, onMenu = menu,
                    modifier = Modifier.onGloballyPositioned { onPlace(it.screenBounds()) }.then(pressed),
                )
                if (message.poll != null) Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp), contentAlignment = if (message.own) Alignment.CenterEnd else Alignment.CenterStart) {
                    PollBubble(
                        message.poll.shown(message.text), me, message.own, bubbleShape(message.own, first, last), onPoll.takeIf { message.sent }, onTap = onClick, onLongPress = menu,
                        modifier = Modifier.onGloballyPositioned { onPlace(it.screenBounds()) }.then(pressed),
                    )
                } else if (words.isNotEmpty()) MessageBubble(
                    text = words, isFromMe = message.own, isFirstInGroup = first && attachment == null, isLastInGroup = last,
                    onClick = onClick, onLongPress = menu, faded = message.state == "failed" || message.deleted,
                    replyTo = quote.takeIf { attachment == null }, onQuoteClick = onQuote,
                    bubbleModifier = (if (attachment == null) Modifier.onGloballyPositioned { onPlace(it.screenBounds()) } else Modifier).then(pressed),
                )
            }
        }
        val side = Modifier.align(if (message.own) Alignment.End else Alignment.Start).padding(start = if (beside) 52.dp else 20.dp, end = 20.dp)
        if (message.reactions.isNotEmpty()) Row(side.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (reaction in message.reactions) Text(
                if (reaction.count > 1) "${reaction.emoji} ${reaction.count}" else reaction.emoji, style = MaterialTheme.typography.labelLarge,
                color = if (reaction.own) colors.onPrimaryContainer else colors.onSurface,
                modifier = Modifier.clip(CircleShape).background(if (reaction.own) colors.primaryContainer else colors.surfaceContainer)
                    .clickable(onClickLabel = str(R.string.react)) { onReact(reaction.emoji) }.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        val state = when {
            message.state == "failed" -> "${str(R.string.not_sent)} • ${str(R.string.try_again)}"
            message.state == "sending" -> str(R.string.sending)
            showTime -> listOfNotNull(listTimestamp(message.at), str(R.string.edited).takeIf { message.edited }).joinToString(" • ")
            message.edited -> str(R.string.edited)
            else -> null
        }
        if (state != null) Text(
            state, style = MaterialTheme.typography.labelSmall, color = if (message.state == "failed") colors.error else colors.onSurfaceVariant,
            modifier = side.padding(top = 2.dp).then(if (message.state == "failed") Modifier.clickable(onClick = onClick) else Modifier),
        )
    }
}

/** A picture or video as a rounded thumbnail, and anything else as a row with its name, as on the phone. */
@Composable
private fun AttachmentPart(
    message: CoreMessage, attachment: CoreAttachment, quote: ReplyQuote?, shape: Shape, onQuote: (id: String) -> Unit, player: VoicePlayer, room: String,
    loadPreview: suspend () -> ImageBitmap?, onOpen: suspend () -> Unit, onMenu: () -> Unit, modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val press = Modifier.combinedClickable(
        onClick = {
            if (!busy) scope.launch {
                busy = true
                try { onOpen() } finally { busy = false }
            }
        },
        onLongClickLabel = str(R.string.select_message), onLongClick = onMenu,
    )
    val container = if (message.own) colors.primaryContainer else colors.surfaceContainer
    val content = if (message.own) colors.onPrimaryContainer else colors.onSurface
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp), horizontalAlignment = if (message.own) Alignment.End else Alignment.Start) {
        if (quote != null) Box(Modifier.padding(bottom = 2.dp).widthIn(max = 280.dp)) { ReplyQuoteBlock(quote, message.own, onClick = { onQuote(quote.eventId) }) }
        if (message.kind == "image" || message.kind == "video" || message.kind == "sticker") {
            var failed by remember(message.key) { mutableStateOf(false) }
            val picture by produceState<ImageBitmap?>(null, message.key, attachment.preview) {
                if (value == null && attachment.preview) value = loadPreview()
                failed = value == null
            }
            val shown = picture
            val aspect = when {
                attachment.width != null && attachment.height != null && attachment.width > 0 && attachment.height > 0 -> (attachment.width / attachment.height).toFloat()
                shown != null -> shown.width.toFloat() / shown.height
                else -> 4f / 3f
            }.coerceIn(0.6f, 1.8f)
            val sticker = message.kind == "sticker"
            val width = if (sticker) 160.dp else 240.dp
            val name = said(message.kind, null, null).orEmpty()
            Box(
                modifier.size(width, width / aspect).clip(shape).then(if (sticker) Modifier else Modifier.background(colors.surfaceContainerHighest)).then(press).semantics { contentDescription = name },
                contentAlignment = Alignment.Center,
            ) {
                when {
                    shown != null -> Image(shown, contentDescription = null, contentScale = if (sticker) ContentScale.Fit else ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    failed -> Icon(Icons.Outlined.Image, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(40.dp))
                }
                if (message.kind == "video") Box(Modifier.size(48.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) {
                    if (!busy) Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(30.dp))
                }
                if (busy || shown == null && !failed) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp, color = if (message.kind == "video") Color.White else colors.primary)
            }
        } else if (message.kind == "voice") VoicePart(player, room, message, attachment, shape, container, content, modifier.clip(shape).combinedClickable(onLongClick = onMenu, onClick = {}))
        else Surface(modifier.widthIn(max = 280.dp).clip(shape).then(press), shape = shape, color = container, contentColor = content) {
            Row(Modifier.padding(start = 10.dp, end = 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).background(content.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
                    if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else if (message.kind == "audio") Icon(Icons.Outlined.MusicNote, contentDescription = str(R.string.audio))
                    else Icon(Icons.AutoMirrored.Outlined.InsertDriveFile, contentDescription = str(R.string.file))
                }
                Column(Modifier.padding(start = 12.dp)) {
                    Text(attachment.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    attachment.size?.let { Text(fileSize(it), style = MaterialTheme.typography.bodySmall, color = content.copy(alpha = 0.75f)) }
                }
            }
        }
    }
}

@Composable
private fun EmojiCard(onEmoji: (String) -> Unit) = Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 6.dp) {
    EmojiPickerPanel(onEmoji, Modifier.size(360.dp, 400.dp).padding(8.dp))
}

/** The phone's pill; Enter sends, Shift+Enter starts a line and Escape leaves a reply or an edit, as people expect at a keyboard. */
@Composable
private fun Composer(writing: Writing, onRecord: (() -> Unit)?, onSend: () -> Unit, onAttach: () -> Unit, onPoll: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val draft = writing.draft
    val focus = remember { FocusRequester() }
    LaunchedEffect(writing, writing.asks) { focus.requestFocus() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        val about = writing.editing ?: writing.replyTo
        if (about != null) ComposerContextBar(
            if (writing.editing != null) str(R.string.editing_message) else str(R.string.replying_to, if (about.own) str(R.string.you) else about.name),
            said(about.kind, about.text, about.name).orEmpty(),
            if (writing.editing != null) str(R.string.cancel_edit) else str(R.string.cancel_reply), writing::cancel,
        )
        if (writing.files.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (file in writing.files) Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerHigh) {
                Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (file.picture) Icons.Outlined.Image else Icons.AutoMirrored.Outlined.InsertDriveFile, contentDescription = null, tint = colors.onSurfaceVariant)
                    Column(Modifier.padding(start = 10.dp).widthIn(max = 200.dp)) {
                        Text(file.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(file.size, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    IconButton(onClick = { writing.files = writing.files - file }) { Icon(Icons.Outlined.Close, contentDescription = str(R.string.remove, file.name)) }
                }
            }
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(Modifier.weight(1f).heightIn(min = 56.dp), shape = RoundedCornerShape(28.dp), color = colors.surfaceContainer) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.padding(4.dp)) {
                        var adding by remember { mutableStateOf(false) }
                        IconButton(onClick = { adding = true }) { Icon(Icons.Outlined.AddCircleOutline, contentDescription = str(R.string.attach), tint = colors.onSurfaceVariant) }
                        SendDropdownMenu(adding, onDismissRequest = { adding = false; writing.ask() }) {
                            SendMenuItem(str(R.string.files)) { adding = false; onAttach() }
                            // A poll answers nothing and isn't an edit.
                            if (about == null) SendMenuItem(str(R.string.poll)) { adding = false; onPoll() }
                        }
                    }
                    Box(Modifier.weight(1f).padding(top = 16.dp, bottom = 16.dp), contentAlignment = Alignment.CenterStart) {
                        if (draft.text.isEmpty()) Text(str(R.string.message), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                        BasicTextField(
                            draft, textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary), lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 8),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { event ->
                                // While an input method is still composing, the keys belong to it.
                                if (event.type != KeyEventType.KeyDown || draft.composition != null) return@onPreviewKeyEvent false
                                when {
                                    event.key == Key.Escape && about != null -> writing.cancel()
                                    event.key != Key.Enter -> return@onPreviewKeyEvent false
                                    event.isShiftPressed -> draft.edit { replace(selection.min, selection.max, "\n") }
                                    else -> onSend()
                                }
                                true
                            },
                        )
                    }
                    Box(Modifier.padding(4.dp)) {
                        var picking by remember { mutableStateOf(false) }
                        IconButton(onClick = { picking = true }) { Icon(Icons.Outlined.EmojiEmotions, contentDescription = str(R.string.emoji), tint = colors.onSurfaceVariant) }
                        if (picking) Popup(Alignment.BottomEnd, IntOffset(0, with(LocalDensity.current) { -56.dp.roundToPx() }), onDismissRequest = { picking = false; writing.ask() }, properties = PopupProperties(focusable = true)) {
                            EmojiCard { emoji -> draft.edit { replace(selection.min, selection.max, emoji) } }
                        }
                    }
                }
            }
            val empty = draft.text.isBlank() && writing.files.isEmpty()
            if (empty && onRecord != null && writing.editing == null) {
                FilledTonalIconButton(onClick = onRecord, modifier = Modifier.size(56.dp)) { Icon(Icons.Outlined.Mic, contentDescription = str(R.string.record_a_voice_message)) }
            } else FilledIconButton(onClick = onSend, enabled = !empty, modifier = Modifier.size(56.dp)) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = str(R.string.send)) }
        }
    }
}
