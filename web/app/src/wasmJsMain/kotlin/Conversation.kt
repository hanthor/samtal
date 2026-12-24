package dev.send.matrix

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Neighbours in one cluster of bubbles: the same person on the same day, as in the phone's `sameCluster`. */
private fun together(older: CoreMessage?, newer: CoreMessage?): Boolean =
    older != null && newer != null && older.sender == newer.sender && isSameDay(older.at, newer.at)

@Composable
internal fun Conversation(account: Account, room: MatrixRoom, onBack: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val messages = account.messages
    val newestFirst = remember(messages) { messages.asReversed() }
    val list = rememberLazyListState()
    var timeShown by remember { mutableStateOf<String?>(null) }
    // A message that arrives while the newest are in view stays in view, and is read.
    LaunchedEffect(newestFirst.firstOrNull()?.key) {
        if (newestFirst.isEmpty()) return@LaunchedEffect
        if (newestFirst.first().own || list.firstVisibleItemIndex <= 1) list.animateScrollToItem(0)
        account.markRead()
    }
    LaunchedEffect(room.id) {
        snapshotFlow { list.layoutInfo.run { visibleItemsInfo.lastOrNull()?.index to totalItemsCount } }.collect { (last, count) ->
            if (last != null && count > 0 && last >= count - 8) account.older()
        }
    }
    Scaffold(
        containerColor = colors.surfaceContainer,
        topBar = {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back)) } else Spacer(Modifier.width(8.dp))
                Box(Modifier.sendSharedElement(sharedAvatarKey(room.id))) { Avatar(room.name, 40.dp, room.avatarUrl) }
                Text(
                    room.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 12.dp).weight(1f).sendSharedBounds(sharedTitleKey(room.id)),
                )
            }
        },
    ) { padding ->
        ContentSheet(padding) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (messages.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingShapes() }
                    LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true, contentPadding = PaddingValues(vertical = 12.dp)) {
                        itemsIndexed(newestFirst, key = { _, message -> message.key }) { at, message ->
                            val older = newestFirst.getOrNull(at + 1)
                            val newer = newestFirst.getOrNull(at - 1)
                            TimelineRow(
                                message, first = !together(older, message), last = !together(message, newer), group = !room.direct,
                                header = older == null || !isSameDay(older.at, message.at),
                                showTime = timeShown == message.key, onClick = { timeShown = if (timeShown == message.key) null else message.key },
                                modifier = Modifier.animateItem(placementSpec = SendMotion.placement()),
                            )
                        }
                    }
                }
                Composer(room.id, onSend = { text -> scope.launch { account.send(text) } })
            }
        }
    }
}

@Composable
private fun TimelineRow(message: CoreMessage, first: Boolean, last: Boolean, group: Boolean, header: Boolean, showTime: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(top = if (first) 8.dp else 0.dp)) {
        if (header) Text(
            dayHeader(message.at), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 12.dp),
        )
        val beside = group && !message.own
        if (beside && first) Text(message.name, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 60.dp, bottom = 2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            if (beside) Box(Modifier.padding(start = 8.dp).size(32.dp)) { if (last) Avatar(message.name, 32.dp, message.avatar) }
            Box(Modifier.weight(1f)) {
                MessageBubble(
                    text = said(message.kind, message.text, message.name).orEmpty(), isFromMe = message.own, isFirstInGroup = first, isLastInGroup = last,
                    onClick = onClick, onLongPress = onClick, faded = message.state == "failed",
                )
            }
        }
        val side = Modifier.align(if (message.own) Alignment.End else Alignment.Start).padding(start = if (beside) 52.dp else 20.dp, end = 20.dp)
        if (message.reactions.isNotEmpty()) Row(side.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (reaction in message.reactions) Text(
                reaction, style = MaterialTheme.typography.labelLarge, color = colors.onSecondaryContainer,
                modifier = Modifier.background(colors.secondaryContainer, CircleShape).padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        val state = when {
            message.state == "failed" -> str(R.string.not_sent)
            message.state == "sending" -> str(R.string.sending)
            showTime -> listOfNotNull(listTimestamp(message.at), str(R.string.edited).takeIf { message.edited }).joinToString(" • ")
            message.edited -> str(R.string.edited)
            else -> null
        }
        if (state != null) Text(state, style = MaterialTheme.typography.labelSmall, color = if (message.state == "failed") colors.error else colors.onSurfaceVariant, modifier = side.padding(top = 2.dp))
    }
}

/** The phone's pill; Enter sends and Shift+Enter starts a line, as people expect at a keyboard. */
@Composable
private fun Composer(roomId: String, onSend: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val draft = remember(roomId) { TextFieldState() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(roomId) { focus.requestFocus() }
    fun send() {
        val text = draft.text.trim().toString()
        if (text.isEmpty()) return
        draft.clearText()
        onSend(text)
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(Modifier.weight(1f).heightIn(min = 56.dp), shape = RoundedCornerShape(28.dp), color = colors.surfaceContainer) {
            Box(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), contentAlignment = Alignment.CenterStart) {
                if (draft.text.isEmpty()) Text(str(R.string.message), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                BasicTextField(
                    draft, textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary), lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 8),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { event ->
                        // While an input method is still composing, Enter belongs to it.
                        if (event.key != Key.Enter || event.type != KeyEventType.KeyDown || draft.composition != null) return@onPreviewKeyEvent false
                        if (event.isShiftPressed) draft.edit { replace(selection.min, selection.max, "\n") } else send()
                        true
                    },
                )
            }
        }
        FilledIconButton(onClick = ::send, enabled = draft.text.isNotBlank(), modifier = Modifier.size(56.dp)) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = str(R.string.send)) }
    }
}
