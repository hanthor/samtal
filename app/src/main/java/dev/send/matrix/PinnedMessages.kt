package dev.send.matrix

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomInfo
import org.matrix.rustcomponents.sdk.RoomInfoListener
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineFocus

/** What is pinned in a conversation (`m.room.pinned_events`), for everyone in it. */
internal data class PinnedMessages(
    val ids: Set<String> = emptySet(),
    /** The pinned messages this device could load, last pinned first. */
    val messages: List<MatrixMessage> = emptyList(),
    /** This account's role allows pinning here. */
    val canPin: Boolean = false,
)

/** A conversation's pins, and [set] to pin or unpin a message. */
internal class PinActions(val pinned: PinnedMessages, val set: (eventId: String, pin: Boolean) -> Unit)

/** The [loaded] pins in the order of [ids], which has the last one pinned at its end; deleted messages are left out. */
internal fun newestPinFirst(ids: List<String>, loaded: List<MatrixMessage>): List<MatrixMessage> {
    val byId = loaded.filterNot { it.deleted }.associateBy { it.id }
    return ids.distinct().asReversed().mapNotNull(byId::get)
}

/** What is pinned in [room] and whether this account may pin, as they change. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun MatrixRepository.pinnedMessages(room: Room): Flow<PinnedMessages> = channelFlow {
    val ids = MutableStateFlow(emptyList<String>())
    val canPin = MutableStateFlow(false)
    val changes = Channel<Unit>(Channel.CONFLATED).apply { trySend(Unit) }
    val roomId = room.id()
    followRoom(roomId)
    val handle = room.subscribeToRoomInfoUpdates(object : RoomInfoListener {
        override fun call(roomInfo: RoomInfo) {
            ids.value = roomInfo.pinnedEventIds
            changes.trySend(Unit)
        }
    })
    try {
        ids.value = room.roomInfo().pinnedEventIds
        launch {
            // The rules of a room joined a moment ago may still be on their way: they come with a later change.
            for (change in changes) canPin.value = runCatching { room.getPowerLevels().use { it.canOwnUserPinUnpin() } }.getOrDefault(false)
        }
        val loaded = ids.map { it.isNotEmpty() }.distinctUntilChanged().flatMapLatest { any ->
            if (any) flow { openSideTimeline(room, TimelineFocus.PinnedEvents).use { emitAll(it.messages) } } else flowOf(emptyList())
        }
        combine(ids, loaded, canPin) { pinned, messages, allowed -> PinnedMessages(pinned.toSet(), newestPinFirst(pinned, messages), allowed) }
            .distinctUntilChanged()
            .collect { send(it) }
    } finally {
        unfollowRoom(roomId)
        handle.cancel()
        handle.close()
    }
}.flowOn(Dispatchers.IO)

/** The open conversation's pins, following [room]; null until they are known. */
@Composable
internal fun rememberPinActions(repository: MatrixRepository, room: Room?, timeline: Timeline?, onError: (String) -> Unit): PinActions? {
    val scope = rememberCoroutineScope()
    var pinned by remember(room) { mutableStateOf<PinnedMessages?>(null) }
    LaunchedEffect(room) {
        val current = room ?: return@LaunchedEffect
        try {
            repository.pinnedMessages(current).collect { pinned = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("Send", "Pinned messages are unavailable", failure)
        }
    }
    val shown = pinned ?: return null
    if (timeline == null) return null
    return PinActions(shown) { eventId, pin ->
        scope.launch {
            try {
                withContext(Dispatchers.IO) { if (pin) timeline.pinEvent(eventId) else timeline.unpinEvent(eventId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                onError(failure.message ?: if (pin) str(R.string.message_could_not_be_pinned) else str(R.string.message_could_not_be_unpinned))
            }
        }
    }
}

private fun pinPreview(message: MatrixMessage) = if (message.decryptionFailure != null) str(R.string.encrypted_message) else messagePreviewText(message)

/** Under the conversation's title: one pinned message, the last one pinned to begin with. Tapping goes to it and moves on to the next. */
@Composable
internal fun PinnedMessageBar(messages: List<MatrixMessage>, onOpen: (eventId: String) -> Unit, modifier: Modifier = Modifier) {
    // What it showed last, for its way out.
    var last by remember { mutableStateOf(messages) }
    if (messages.isNotEmpty()) last = messages
    var position by remember(messages.map { it.id }) { mutableIntStateOf(0) }
    AnimatedVisibility(
        visible = messages.isNotEmpty(),
        enter = fadeIn(SendMotion.effectsDefault()) + expandVertically(SendMotion.snappy()),
        exit = fadeOut(SendMotion.effectsFast()) + shrinkVertically(SendMotion.snappy()),
        modifier = modifier,
    ) {
        val message = last.getOrNull(position) ?: last.firstOrNull() ?: return@AnimatedVisibility
        val colors = MaterialTheme.colorScheme
        Surface(
            color = colors.surfaceContainer,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
        ) {
            Row(
                Modifier.clickable(onClickLabel = str(R.string.go_to_message), role = Role.Button) {
                    position = (position + 1) % last.size
                    onOpen(message.id)
                }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.PushPin, contentDescription = null, tint = colors.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (last.size > 1) str(R.string.pinned_message_of, last.indexOf(message) + 1, last.size) else str(R.string.pinned_message),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.primary,
                    )
                    Text(pinPreview(message), style = MaterialTheme.typography.bodyMedium, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Details → Pinned messages: all of them, last pinned first. Tapping one goes to it; the pin unpins it where that is allowed. */
@Composable
internal fun PinnedMessagesScreen(title: String, isDirect: Boolean, pins: PinActions, onOpen: (eventId: String) -> Unit, onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val leaving = rememberPredictiveBack(onBack = onBack)
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = colors.surfaceContainer,
        topBar = { ListScreenTopBar(str(R.string.pinned_messages), onBack) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).padding(horizontal = 16.dp),
            contentPadding = sheetContentPadding(padding),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (pins.pinned.messages.isEmpty()) item(key = "empty") {
                EmptyListText(if (pins.pinned.canPin) str(R.string.nothing_is_pinned_touch_and_hold_a) else str(R.string.nothing_is_pinned))
            }
            items(pins.pinned.messages, key = { it.id }) { message ->
                val sender = when {
                    message.own -> str(R.string.you)
                    isDirect -> title
                    else -> message.senderName ?: message.sender
                }
                Row(
                    sendItemPlacement().fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surface)
                        .clickable(onClickLabel = str(R.string.go_to_message)) { onOpen(message.id) }.padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(name = sender, size = 40.dp, url = message.senderAvatarUrl)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(sender, style = MaterialTheme.typography.titleMedium)
                        Text(pinPreview(message), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(end = if (pins.pinned.canPin) 0.dp else 12.dp)) {
                        Text(conversationTimestamp(context, message.timestampMillis), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1)
                        if (pins.pinned.canPin) IconButton(onClick = { pins.set(message.id, false) }) {
                            Icon(Icons.Filled.PushPin, contentDescription = str(R.string.unpin), tint = colors.primary)
                        }
                    }
                }
            }
        }
    }
}
