package dev.send.matrix

import androidx.compose.ui.zIndex
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.NoiseAware
import androidx.compose.material.icons.outlined.NoiseControlOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.flowOf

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

/**
 * Forward (and share) picker: Messages' list rows for the conversations in [rooms], and a search over them. With
 * [people] it also finds those one has no conversation with yet.
 */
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
    people: PeopleSource? = null,
    /** People the search doesn't offer. */
    hiddenPeople: Set<String> = emptySet(),
    onPickPerson: (KnownPerson) -> Unit = {},
    /** The conversation list is still arriving: skeleton rows, never "no conversations yet". */
    loading: Boolean = false,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val typed = query.trim()
    BackHandler(onBack = onBack)
    BackHandler(enabled = query.isNotEmpty()) { query = "" }
    // Finding people reads the members of every group, so only once something is searched for.
    var searched by remember { mutableStateOf(false) }
    LaunchedEffect(typed) { if (typed.isNotEmpty()) searched = true }
    val known by remember(people, searched) { people?.known?.takeIf { searched } ?: flowOf(emptyList()) }.collectAsState(emptyList())
    val contacts by PhoneContacts.people.collectAsState()
    val directory = rememberDirectorySearch(people, typed)
    // The hash structures over every conversation and known person, built once searching starts and
    // kept across keystrokes; without people to offer they aren't built at all.
    val recipientIndex = remember(rooms, known, hiddenPeople, people != null, typed.isEmpty()) {
        if (people == null || typed.isEmpty()) null else RecipientIndex(rooms, known, hiddenPeople)
    }
    val found = remember(typed, rooms, people, known, contacts, directory.found, hiddenPeople, recipientIndex) {
        findRecipients(typed, rooms, known, contacts?.values.orEmpty(), directory.found, hiddenPeople, recipientIndex, withPeople = people != null)
    }
    val list = rememberLazyListState()
    val colors = MaterialTheme.colorScheme
    Scaffold(
        containerColor = colors.surfaceContainer,
        topBar = {
            Column {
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
                if (rooms.isNotEmpty() || people != null) ListSearchField(
                    query,
                    onValue = {
                        query = it
                        // The best matches are on top, wherever the list was.
                        list.requestScrollToItem(0)
                    },
                    placeholder = str(if (people == null) R.string.search_conversations else R.string.search_conversations_and_people),
                    modifier = Modifier.testTag("recipient-search"),
                )
            }
        },
    ) { padding ->
        ContentSheet(padding) {
            LazyColumn(Modifier.imePadding(), state = list, contentPadding = sheetContentPadding(padding)) {
                if (header != null) item(key = "header") { header() }
                if (found.isEmpty && loading && typed.isEmpty()) {
                    item(key = "loading") { ConversationSkeletonRows() }
                } else if (found.isEmpty) {
                    item(key = "empty") {
                        Text(
                            when {
                                typed.isEmpty() -> emptyText
                                directory.searching || loading -> str(R.string.searching)
                                people != null -> str(R.string.nobody_found_by_that_name_a_full)
                                else -> str(R.string.no_conversations_match, typed)
                            },
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                        )
                    }
                }
                items(found.rooms, key = { it.id }) { room ->
                    ConversationRow(room = room, muted = room.id in mutedRoomIds, onClick = { onPick(room) })
                }
                val inset = Modifier.padding(horizontal = 12.dp)
                found.typedId?.let { person ->
                    item(key = "typed id") {
                        PersonRow(person.name, person.userId, enabled = true, onClick = { onPickPerson(person) }, inset) { Avatar(name = person.name, size = 48.dp) }
                    }
                }
                peopleSection(str(R.string.people_you_know), found.people, enabled = true, from = { null }, onPick = onPickPerson, modifier = inset)
                peopleSection(str(R.string.from_the_directory), found.directory, enabled = true, from = { null }, onPick = onPickPerson, modifier = inset)
                if (loading && found.rooms.isNotEmpty()) {
                    item(key = "loading-more") { ConversationListLoadingFooter() }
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
    /** Gets the emoji chosen to go with the clip, if any. */
    onAttach: (effect: String?) -> Unit,
    modifier: Modifier = Modifier,
    /** Whether background noise is taken out; null where the phone can't. */
    noiseCancellation: Boolean? = null,
    onNoiseCancellation: (Boolean) -> Unit = {},
    /** Drops what is being or was recorded and closes the panel. */
    onDiscard: () -> Unit = onCancel,
    /** The running recording is paused; the third pill resumes it instead of attaching. */
    paused: Boolean = false,
    onPauseResume: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val state = if (clip != null) RecorderState.Stopped else if (recording) RecorderState.Recording else RecorderState.Ready
    var effect by remember(clip?.file) { mutableStateOf<String?>(null) }
    // Playback is ticked centrally (see rememberVoicePlayback); no second ticker here.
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
            // One height with or without the emoji row under it, so that the panel doesn't jump between states.
            Crossfade(state, animationSpec = SendMotion.effectsDefault(), label = "recorder") { shown ->
                Column(
                    Modifier.fillMaxWidth().heightIn(min = if (shown == RecorderState.Stopped) 160.dp else 232.dp).padding(horizontal = 12.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = if (shown == RecorderState.Recording) Arrangement.Top else Arrangement.Center,
                ) {
                    when (shown) {
                        RecorderState.Ready -> {
                            RecorderIllustration()
                            Text(str(R.string.tap_to_record_your_voice), style = MaterialTheme.typography.titleMedium, color = colors.onSurface, modifier = Modifier.padding(top = 20.dp))
                        }
                        RecorderState.Recording -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(12.dp).background(if (paused) colors.onSurfaceVariant else colors.error, CircleShape))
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
                            clip, playback, playing, onTogglePlay, Modifier.padding(horizontal = 4.dp), buttonSize = 56.dp, waveformHeight = 72.dp, time = ::recordingClock,
                        )
                    }
                }
            }
        }
        if (state == RecorderState.Stopped) VoiceEffectRow(effect, { effect = it }, Modifier.padding(top = 8.dp))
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
                colors = ButtonDefaults.buttonColors(containerColor = if (ready) colors.onSurfaceVariant else colors.error, contentColor = if (ready) colors.surface else colors.onError),
                modifier = pill,
            ) {
                Crossfade(ready, animationSpec = SendMotion.effectsDefault(), label = "recordStop") { toStart ->
                    if (toStart) Icon(Icons.Filled.Mic, contentDescription = str(R.string.start_recording), modifier = Modifier.size(28.dp))
                    else Icon(Icons.Filled.Stop, contentDescription = str(R.string.stop_recording), modifier = Modifier.size(28.dp))
                }
            }
            // While recording there is nothing to attach yet, so the third pill pauses and resumes
            // the take instead of sitting disabled.
            if (state == RecorderState.Recording) Button(onClick = onPauseResume, modifier = pill, contentPadding = pillPadding) {
                Icon(if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, contentDescription = null, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(8.dp))
                PillLabel(if (paused) str(R.string.resume) else str(R.string.pause))
            } else Button(onClick = { onAttach(effect) }, enabled = state == RecorderState.Stopped, modifier = pill, contentPadding = pillPadding) {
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
    time: (Long) -> String = ::formatDuration,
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
            progress = { if (playing) playback.progress else 0f },
            played = colors.primary,
            pending = colors.outline,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp).height(waveformHeight).semantics { contentDescription = str(R.string.audio_recording_waveform) },
        )
        Text(time(if (playing) playback.positionMillis else clip.durationMillis), style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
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

/** A finished clip attached to the composer, sent with the round send button. */
@Composable
internal fun AttachedRecordingBar(clip: VoiceRecording, playback: VoicePlayback, playing: Boolean, onDelete: () -> Unit, onTogglePlay: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    // Playback is ticked centrally (see rememberVoicePlayback); no second ticker here.
    Row(modifier.padding(start = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerHighest, modifier = Modifier.weight(1f)) {
            ClipPlayer(clip, playback, playing, onTogglePlay, Modifier.padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), buttonSize = 40.dp, waveformHeight = 32.dp)
        }
        clip.effect?.let { Text(it, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = 8.dp)) }
        IconButton(onClick = onDelete) { Icon(Icons.Filled.Close, contentDescription = str(R.string.delete_recording), tint = colors.onSurfaceVariant) }
    }
}
