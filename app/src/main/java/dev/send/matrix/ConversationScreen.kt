package dev.send.matrix

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Playback id of a locked recording being previewed before it is sent. */
private const val RECORDED_CLIP_ID = "composer-recording"
/** How many photos and videos can be picked at once. */
private const val MAX_PICKED_MEDIA = 20
/** Test tag of the conversation's timeline list. */
internal const val TIMELINE_TAG = "conversation-timeline"
/** Older history is requested when the oldest loaded message is within this many rows of the top. */
private const val OLDER_PREFETCH_ROWS = 8
/** A page that changed nothing visible may be followed by another request after this long at the top. */
private const val OLDER_RETRY_MILLIS = 4_000L
/** How long an open conversation may stay empty before older messages are asked for. */
private const val FIRST_MESSAGES_MILLIS = 500L

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun ConversationScreen(
    title: String,
    isDirect: Boolean,
    draft: String,
    onDraft: (String) -> Unit,
    messages: List<MatrixMessage>,
    onBack: () -> Unit,
    /** Sends the draft, as a reply to the given message when it isn't null. */
    onSend: (replyTo: MatrixMessage?) -> Unit,
    /** Loads the next page of older history; called by itself on scrolling up while [hasOlder], and by search. */
    onOlder: () -> Unit,
    onReact: (String, String) -> Unit,
    /** Starts a MatrixRTC call here: false for voice, true for video. */
    onCall: (video: Boolean) -> Unit,
    /** False where a bridge stands between, so a call would ring nobody ([callsReach]). */
    callsReach: Boolean = true,
    /** Sends a photo, video or file the composer staged (a cache copy; the sender deletes it). */
    onSendAttachment: (SharedFile) -> Unit,
    onSendVoice: (VoiceRecording) -> Unit,
    loadMedia: MediaLoader,
    uploading: Boolean,
    error: String,
    /** Label of the fix offered on undecryptable messages ("Verify this device", …), or null when none applies. */
    decryptionActionLabel: String?,
    onDecryptionAction: () -> Unit,
    /** Whether this conversation is muted; with [onToggleMute] the ⋮ menu offers Mute / Unmute. */
    muted: Boolean = false,
    onToggleMute: (() -> Unit)? = null,
    /** A call running in this conversation that this device isn't in, with [onJoinCall] to join it. */
    callBanner: RoomCallBanner? = null,
    /** Says over the messages that someone's encryption identity changed; see [IdentityNoticeRow]. */
    identityNotice: (@Composable () -> Unit)? = null,
    onJoinCall: () -> Unit = {},
    /** Replaces the text of an own message. */
    onEdit: (message: MatrixMessage, text: String) -> Unit = { _, _ -> },
    /** Deletes an own message for everyone (after the user confirmed). */
    onDelete: (MatrixMessage) -> Unit = {},
    /** Opens the conversation picker to forward messages (one from the long-press menu, several from "Select more"). */
    onForward: (List<MatrixMessage>) -> Unit = {},
    /** Loads older history until the event is in [messages] (the original of a quoted reply). */
    onLoadUntil: (eventId: String) -> Unit = {},
    /** A message to scroll to and flash (picked from a search); [onJumped] once it was taken. */
    jumpToEventId: String? = null,
    onJumped: () -> Unit = {},
    /** Other people typing here right now. */
    typingUsers: List<String> = emptyList(),
    /** Homeserver URL preview for a link in a message; null disables previews. */
    loadLinkPreview: (suspend (String) -> LinkPreview?)? = null,
    /** What the conversation's bridge can be asked to do. */
    bridge: BridgeActions? = null,
    /** Voice recorder for the composer; the microphone recorder when null. */
    voiceCapture: VoiceCapture? = null,
    /** Transcribes voice messages; the phone's own speech recognition when null. */
    transcriber: Transcriber? = null,
    /** Event IDs starred in this conversation (account data); their bubbles show a star. */
    starredIds: Set<String> = emptySet(),
    /** Stars or unstars an event; null hides Star from the long-press menu. */
    onToggleStar: ((eventId: String, starred: Boolean) -> Unit)? = null,
    /** Loads this conversation's starred messages for ⋮ → Starred; null hides the entry. */
    loadStarred: (suspend () -> List<StarredMessage>)? = null,
    /** The conversation's avatar (`mxc://`) for the header and details. */
    avatarUrl: String? = null,
    /** Conversation details (⋮ → Details, or tapping the header); null hides them. */
    details: ConversationDetailsActions? = null,
    /** Changes when the room changes on the server, so open details reload. */
    detailsRefreshKey: Any? = null,
    /** Play Messages' sent/received sounds while this conversation is open (Settings). */
    sounds: Boolean = false,
    /** The room ID when opened from the list: the header's avatar and name continue the row's (shared elements). */
    sharedKey: String? = null,
    /** Messages scheduled for this conversation, shown under the newest message until they send. */
    scheduled: List<ScheduledMessage> = emptyList(),
    /** Schedules the draft and the staged attachments (long-press Send → Schedule send); null hides scheduling. */
    onSchedule: ((text: String, sendAtMillis: Long, attachments: List<SharedFile>) -> Unit)? = null,
    /** Send now, update or delete a scheduled message. */
    onScheduledAction: (ScheduledMessage, ScheduledAction) -> Unit = { _, _ -> },
    /**
     * Whether history older than [messages] may exist: scrolling up near the oldest loaded message then calls
     * [onOlder] by itself, with a spinner above it meanwhile (Messages has no "load more" control). False once
     * the start of the conversation is loaded — and for fixtures, which have nothing older.
     */
    hasOlder: Boolean = false,
    /** GIF and sticker tabs for the composer panel (image packs); null leaves the emoji picker alone. */
    stickers: StickerActions? = null,
    /** Unread messages when the conversation was opened: an "Unread" line marks the first of them. */
    unreadCount: Int = 0,
    /** The other person of a DM, whom ⋮ → Block blocks. */
    dmUserId: String? = null,
    /** [isDirect] is only the bridge's word: nothing that needs the other person on Matrix is offered. */
    directByBridge: Boolean = false,
    /** Sends a message that failed ("Not sent. Check options") again; null offers only deleting it. */
    onResend: ((MatrixMessage) -> Unit)? = null,
    /** This account's chat theme, timed mute and snooze for the conversation (the caller applies the theme, [ChatThemed]). */
    chatSettings: ChatSettings = ChatSettings(),
    ownUserId: String? = null,
    /** Text size pinched to; [onTextZoom] saves a new one, null turns pinching off. */
    textZoom: Float = 1f,
    onTextZoom: ((Float) -> Unit)? = null,
    /** Full-screen effects for festive messages (Settings). */
    expressive: Boolean = false,
    /** Suggested answers to the newest message (Settings). */
    suggestReplies: Boolean = false,
    /** So many people are here ([isLargeRoom]) that only what is meant for this account gets suggested answers. */
    largeRoom: Boolean = false,
    /** Sends this device's place; null leaves Location out of the attachments. */
    onSendLocation: ((SharedLocation) -> Unit)? = null,
    /** Live locations here; null leaves them out. */
    live: LiveLocationActions? = null,
    /** In place of [onSend]: also says whom the text mentions. */
    onSendMentioning: ((replyTo: MatrixMessage?, mentions: List<RoomPerson>) -> Unit)? = null,
    /** Sends a photo or video with the text as its caption; null sends the text on its own after it. */
    onSendCaptioned: ((photo: SharedFile, replyTo: MatrixMessage?, mentions: List<RoomPerson>) -> Unit)? = null,
    /** Gets the text to keep for next time; not a text that is there only to be edited. */
    onKeepDraft: ((String) -> Unit)? = null,
    /** Messages with a reminder set, and [onRemind] to set one, or with null to remove it. */
    remindedIds: Set<String> = emptySet(),
    onRemind: ((message: MatrixMessage, atMillis: Long?) -> Unit)? = null,
    /** Voting, ending and creating polls; null shows them without. */
    polls: PollActions? = null,
    /** Reads messages aloud; the phone's own text-to-speech when null. */
    readingVoice: ReadingVoice? = null,
    /** Tells the language of a message; the phone's own text classifier when null. */
    messageLanguage: MessageLanguage? = null,
    /** Translates messages; the phone's own on-device translation when null. */
    translator: MessageTranslator? = null,
    /** What is pinned here; null while that isn't known. */
    pins: PinActions? = null,
    /** Threads under the messages here; null leaves them out. */
    threads: ThreadActions? = null,
    /** Set when this is a thread: the name of the conversation it belongs to. A thread has no calls or settings of its own. */
    threadOf: String? = null,
    /** What the bridge says this conversation can do; null offers everything. */
    features: RoomFeatures? = null,
    /** Undo send: what waits here before it goes, and holding what is sent next. */
    undoSend: UndoSendActions? = null,
    /** Whether what is written here is end-to-end encrypted; the composer says so when it isn't, and no call is started. */
    encrypted: Boolean = true,
    /** The accounts in this room to write from; null with only one, or where it can't be changed. */
    senders: SenderChoice? = null,
    /** Set when the conversation has moved: nothing can be written here, and this leads to the new one. */
    moved: MovedActions? = null,
    /** A call here wasn't answered, and a message is left instead: true for video, false for voice. [onLeavingMessage] once that began. */
    leaveMessage: Boolean? = null,
    onLeavingMessage: () -> Unit = {},
    /** Opens the conversation this one took the place of; null when there was none, or this account isn't in it. */
    onEarlier: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = selectedId?.let { id -> messages.firstOrNull { it.id == id } }
    var expandedTimeId by remember { mutableStateOf<String?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var replyingTo by remember { mutableStateOf<MatrixMessage?>(null) }
    var editing by remember { mutableStateOf<MatrixMessage?>(null) }
    var draftBeforeEdit by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<MatrixMessage?>(null) }
    var infoFor by remember { mutableStateOf<MatrixMessage?>(null) }
    var viewing by remember { mutableStateOf<MatrixMessage?>(null) }
    var viewingOnce by remember { mutableStateOf<MatrixMessage?>(null) }
    var reactionPickerFor by remember { mutableStateOf<String?>(null) }
    /** What is open under the composer in place of the keyboard. */
    var panel by remember { mutableStateOf<ComposerPane?>(null) }
    var notSent by remember { mutableStateOf<MatrixMessage?>(null) }
    var menuDialog by remember { mutableStateOf<ConversationMenuDialog?>(null) }
    var addPeople by remember { mutableStateOf(false) }
    var choosingTheme by remember { mutableStateOf(false) }
    var sharingLocation by remember { mutableStateOf(false) }
    /** The sheet shares the place for a while rather than once. */
    var sharingLive by remember { mutableStateOf(false) }
    var liveMap by remember { mutableStateOf(false) }
    var creatingPoll by rememberSaveable { mutableStateOf(false) }
    /** The poll whose votes are listed, or that is about to end. */
    var pollOpen by remember { mutableStateOf<Pair<String, PollTap>?>(null) }
    /** The message whose reactions are listed. */
    var reactionsFor by remember { mutableStateOf<String?>(null) }
    /** The text size while pinching; saved when the fingers lift. */
    var zoom by remember { mutableFloatStateOf(textZoom) }
    LaunchedEffect(textZoom) { zoom = textZoom }
    /** The first message that was unread on opening; stays put while the conversation is open. */
    var firstUnread by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(messages) { if (firstUnread == null) firstUnread = firstUnreadId(messages, unreadCount) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var matchPosition by remember { mutableIntStateOf(0) }
    var flashId by remember { mutableStateOf<String?>(null) }
    var pendingJump by remember { mutableStateOf<String?>(null) }
    /** Messages picked after "Select more", in the order they were picked; non-empty means selection mode. */
    var multiSelected by remember { mutableStateOf<List<String>>(emptyList()) }
    var confirmDeleteMany by remember { mutableStateOf<List<MatrixMessage>?>(null) }
    var showStarred by remember { mutableStateOf(false) }
    var showPinned by remember { mutableStateOf(false) }
    var showThreads by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    var showMediaGrid by remember { mutableStateOf(false) }
    var showSchedulePicker by remember { mutableStateOf(false) }
    var scheduledSheetFor by remember { mutableStateOf<ScheduledMessage?>(null) }
    /** A scheduled message whose text is back in the composer (Update message); Send re-schedules it. */
    var updatingScheduled by remember { mutableStateOf<ScheduledMessage?>(null) }
    var draftBeforeUpdate by remember { mutableStateOf("") }
    if (onKeepDraft != null) LaunchedEffect(draft, editing, updatingScheduled) {
        if (editing == null && updatingScheduled == null) onKeepDraft(draft)
    }
    /** The composer's text with its cursor; text put there from outside ends with the cursor behind it. */
    var composed by remember { mutableStateOf(TextFieldValue(draft, TextRange(draft.length))) }
    val field = if (composed.text == draft) composed else TextFieldValue(draft, TextRange(draft.length))
    SideEffect { if (composed != field) composed = field }
    /** People picked from the @ list for this text. */
    var mentioned by remember { mutableStateOf<List<RoomPerson>>(emptyList()) }
    val mentioning = if (isDirect || details == null || !field.selection.collapsed) null else mentionQuery(field.text, field.selection.end)
    var people by remember { mutableStateOf<List<RoomPerson>>(emptyList()) }
    /** Whose picture was tapped, and who is about to be blocked from there. */
    var person by remember { mutableStateOf<RoomPerson?>(null) }
    var blocking by remember { mutableStateOf<RoomPerson?>(null) }
    LaunchedEffect(mentioning != null) {
        if (mentioning == null) return@LaunchedEffect
        try {
            people = checkNotNull(details).load().people
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("Send", "The people here could not be loaded", failure)
        }
    }
    fun mention(person: RoomPerson) {
        val query = mentioning ?: return
        val label = mentionLabel(person) + " "
        val text = field.text.replaceRange(query.start, field.selection.end, label)
        composed = TextFieldValue(text, TextRange(query.start + label.length))
        mentioned = mentioned + person
        onDraft(text)
    }
    /** Changes the text where the cursor is, for the panels under the composer. */
    fun compose(value: TextFieldValue) {
        composed = value
        if (value.text != draft) onDraft(value.text)
    }
    var remindOf by remember { mutableStateOf<MatrixMessage?>(null) }
    /** Photos, videos and files picked for the next message (Messages' composer tray), staged in the cache. */
    val attachments = rememberSaveable(saver = SharedFilesSaver) { mutableStateListOf<SharedFile>() }
    var staging by remember { mutableIntStateOf(0) }
    var editingPhoto by remember { mutableStateOf<SharedFile?>(null) }
    PlayConversationSounds(messages, sounds)
    val composerFocus = remember { FocusRequester() }
    val haptics = rememberHaptics()

    val playback = rememberVoicePlayback()
    val transcripts = rememberTranscripts(transcriber)
    val languages = remember(messageLanguage) { messageLanguage ?: DeviceMessageLanguage(context.applicationContext) }
    val readAloud = rememberReadAloud(readingVoice, languages)
    /** Null on phones that can't translate by themselves. */
    val phoneTranslations = rememberTranslations(translator, languages)
    val translations = phoneTranslations.takeUnless { chatSettings.translate == TranslateOffer.Never }
    val recorder = remember(voiceCapture) { voiceCapture ?: VoiceRecorder(context.applicationContext) }
    var recording by remember { mutableStateOf(false) }
    var recordingLocked by remember { mutableStateOf(false) }
    /** The locked recording was attached to the composer (panel closed); the round button sends it. */
    var recordingAttached by remember { mutableStateOf(false) }
    val liveLevels = remember { mutableStateListOf<Float>() }
    var recordedClip by remember { mutableStateOf<VoiceRecording?>(null) }
    var recordingElapsed by remember { mutableLongStateOf(0L) }
    var cancellingRecording by remember { mutableStateOf(false) }
    var cancelSlide by remember { mutableFloatStateOf(0f) }
    var noiseCancellation by remember { mutableStateOf<Boolean?>(null) }
    var composerHint by remember { mutableStateOf("") }
    // One sound at a time, and none of it in a recording.
    LaunchedEffect(playback.activeId, recording, viewing) {
        if (playback.activeId != null || recording || viewing?.attachment?.kind == AttachmentKind.Video) readAloud?.stop()
    }
    LaunchedEffect(readAloud?.problem) { readAloud?.problem?.takeIf { it.isNotEmpty() }?.let { composerHint = it } }
    fun startReading(what: List<MatrixMessage>, nameSpeakers: Boolean) {
        playback.stop()
        composerHint = ""
        // What is on the screen is what is read.
        readAloud?.start(spokenMessages(what.map { message -> translations?.shown(message)?.let { message.copy(text = it) } ?: message }, nameSpeakers))
    }
    val clipToDiscard by rememberUpdatedState(recordedClip)
    DisposableEffect(recorder) {
        onDispose {
            recorder.cancel()
            clipToDiscard?.file?.delete()
        }
    }
    LaunchedEffect(recording) {
        while (recording) {
            liveLevels.add(recorder.sampleAmplitude())
            if (liveLevels.size > LIVE_LEVELS) liveLevels.removeAt(0)
            recordingElapsed = recorder.elapsedMillis
            delay(100)
        }
    }
    // A selection, edit or reply whose message left the timeline (redacted elsewhere, history reset) ends.
    LaunchedEffect(messages) {
        if (selectedId != null && selected == null) selectedId = null
        if (multiSelected.isNotEmpty()) {
            val present = messages.mapTo(HashSet()) { it.id }
            if (multiSelected.any { it !in present }) multiSelected = multiSelected.filter { it in present }
        }
    }
    fun toggleMulti(message: MatrixMessage) {
        haptics.tick()
        multiSelected = if (message.id in multiSelected) multiSelected - message.id else multiSelected + message.id
    }
    /** Copies picked items into the cache and adds them to the tray; Send (or Schedule send) then sends it. */
    fun stage(uris: List<Uri>, done: () -> Unit = {}) {
        scope.launch {
            staging += 1
            try {
                composerHint = ""
                // One after the other, so that they stay in the order they were picked in.
                uris.forEach { uri ->
                    try {
                        val dir = context.cacheDir.resolve("composer/${java.util.UUID.randomUUID()}")
                        attachments += withContext(Dispatchers.IO) { copyToCache(context, uri, dir) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        composerHint = failure.message ?: str(R.string.the_selected_file_could_not_be_read)
                    }
                }
            } finally {
                done()
                staging -= 1
            }
        }
    }
    fun unstage(shared: SharedFile) {
        attachments.remove(shared)
        scope.launch(Dispatchers.IO) {
            shared.file.delete()
            shared.file.parentFile?.delete()
        }
    }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) stage(uris)
    }
    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PICKED_MEDIA)) { uris ->
        if (uris.isNotEmpty()) stage(uris)
    }
    // The camera app writes into a file of ours; its path survives this process being killed meanwhile.
    var cameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = cameraPath?.let(::File) ?: return@rememberLauncherForActivityResult
        cameraPath = null
        if (taken && file.length() > 0) attachments += SharedFile(file, file.name, "image/jpeg")
        else {
            file.delete()
            file.parentFile?.delete()
        }
    }
    val videoCamera = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { taken ->
        val file = cameraPath?.let(::File) ?: return@rememberLauncherForActivityResult
        cameraPath = null
        if (taken && file.length() > 0) attachments += SharedFile(file, file.name, "video/mp4")
        else {
            file.delete()
            file.parentFile?.delete()
        }
    }
    fun recordVideo() {
        try {
            val file = newCameraFile(context, video = true)
            cameraPath = file.absolutePath
            videoCamera.launch(cameraUri(context, file))
        } catch (failure: android.content.ActivityNotFoundException) {
            composerHint = str(R.string.no_camera_app_is_available)
        }
    }
    val videoPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) recordVideo() else composerHint = str(R.string.camera_access_is_needed_to_record_a)
    }
    fun takePhoto() {
        try {
            val file = newCameraFile(context)
            cameraPath = file.absolutePath
            camera.launch(cameraUri(context, file))
        } catch (failure: android.content.ActivityNotFoundException) {
            composerHint = str(R.string.no_camera_app_is_available)
        }
    }
    // Send declares CAMERA (for calls and QR sign-in), so Android wants it granted before opening the camera app.
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) takePhoto() else composerHint = str(R.string.camera_access_is_needed_to_take_photos)
    }
    val contactPicker = rememberLauncherForActivityResult(PickPhoneNumber()) { picked ->
        if (picked != null) scope.launch {
            try {
                attachments += withContext(Dispatchers.IO) { contactCard(context, picked) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                composerHint = failure.message ?: str(R.string.this_contact_couldnt_be_read)
            }
        }
    }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        // "Approximate" is enough.
        if (granted.values.any { it }) sharingLocation = true else composerHint = str(R.string.location_access_is_needed_to_send_where)
    }
    fun askWhere(live: Boolean) {
        sharingLive = live
        if (LOCATION_PERMISSIONS.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) sharingLocation = true
        else locationPermission.launch(LOCATION_PERMISSIONS)
    }
    fun pickShortcut(shortcut: AttachmentShortcut) {
        when (shortcut) {
            AttachmentShortcut.Gallery -> mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            AttachmentShortcut.Camera ->
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) takePhoto()
                else cameraPermission.launch(Manifest.permission.CAMERA)
            AttachmentShortcut.Files -> documentPicker.launch(arrayOf("*/*"))
            AttachmentShortcut.Gifs -> panel = ComposerPane.Gifs
            AttachmentShortcut.Stickers -> panel = ComposerPane.Stickers
            AttachmentShortcut.LiveLocation -> askWhere(live = true)
            AttachmentShortcut.Location -> askWhere(live = false)
            AttachmentShortcut.Poll -> { keyboard?.hide(); creatingPoll = true }
            AttachmentShortcut.Contacts -> try {
                contactPicker.launch(Unit)
            } catch (_: android.content.ActivityNotFoundException) {
                composerHint = str(R.string.no_contacts_app_is_available)
            }
            AttachmentShortcut.Schedule ->
                if (draft.isBlank() && attachments.isEmpty()) composerHint = str(R.string.write_a_message_first_then_schedule_it)
                else showSchedulePicker = true
        }
        if (shortcut != AttachmentShortcut.Gifs && shortcut != AttachmentShortcut.Stickers) panel = null
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        composerHint = if (granted) "" else str(R.string.microphone_access_is_needed_to_record_voice)
        if (granted) recordingLocked = true
    }

    // Newest first, as the list is laid out bottom-up; the typing bubble sits below the newest message.
    val reversed = messages.asReversed()
    val typingShown = typingUsers.isNotEmpty()
    // At the newest message (the list's start) a new bubble or typing dots scroll into view as they arrive.
    val listState = rememberTopAnchoredListState(if (typingShown) "typing" else reversed.firstOrNull()?.key)
    val bubbleEntries = rememberBubbleEntries()

    // Messages loads older history as you scroll up, without a control: when the oldest loaded message comes
    // within a few rows of the top, the next page is requested once per loaded size (and again after a pause,
    // in case a page held nothing that renders). A spinner sits above the oldest message while a page loads.
    val messageCount by rememberUpdatedState(messages.size)
    val requestOlder by rememberUpdatedState(onOlder)
    var olderRequestedFor by remember { mutableIntStateOf(-1) }
    var olderRequestedAt by remember { mutableLongStateOf(0L) }
    val loadingOlder = hasOlder && olderRequestedFor == messages.size
    LaunchedEffect(hasOlder) {
        if (!hasOlder) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: -1) to info.totalItemsCount
        }.collect { (lastVisible, total) ->
            if (lastVisible < 0 || total == 0) return@collect
            val nearOldest = lastVisible >= total - OLDER_PREFETCH_ROWS
            val now = android.os.SystemClock.elapsedRealtime()
            val fresh = olderRequestedFor == messageCount && now - olderRequestedAt < OLDER_RETRY_MILLIS
            if (nearOldest && !fresh) {
                olderRequestedFor = messageCount
                olderRequestedAt = now
                requestOlder()
            }
        }
    }
    // The newest page may hold nothing that shows, only replies in threads or changes to the room, as where a
    // conversation moved: there is nothing to scroll then, and older pages are asked for until something does.
    val nothingYet = hasOlder && messages.isEmpty()
    var waitingForFirst by remember { mutableStateOf(false) }
    LaunchedEffect(nothingYet) {
        waitingForFirst = false
        if (!nothingYet) return@LaunchedEffect
        // Most conversations are there at once.
        delay(FIRST_MESSAGES_MILLIS)
        waitingForFirst = true
        var pause = OLDER_RETRY_MILLIS
        while (true) {
            requestOlder()
            delay(pause)
            pause = (pause * 2).coerceAtMost(60_000L)
        }
    }
    // Messages' round "jump to newest" button: shows once the newest message scrolls out of view, counting
    // the messages that arrive meanwhile. Sending a message yourself returns to the newest, as in Messages.
    val awayFromNewest by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    var newestWhenLeft by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(awayFromNewest) { newestWhenLeft = if (awayFromNewest) reversed.firstOrNull()?.id else null }
    val newSinceLeft = newestWhenLeft?.let { anchor ->
        val newer = reversed.indexOfFirst { it.id == anchor }
        if (newer <= 0) 0 else reversed.subList(0, newer).count { !it.own && it.call == null }
    } ?: 0
    val newestOwnId = reversed.firstOrNull { it.own }?.id
    var lastOwnId by remember { mutableStateOf(newestOwnId) }
    LaunchedEffect(newestOwnId) {
        if (newestOwnId != lastOwnId) {
            lastOwnId = newestOwnId
            if (newestOwnId != null && reversed.firstOrNull()?.id == newestOwnId && awayFromNewest) listState.animateScrollToItem(0)
        }
    }
    fun listIndexOf(id: String): Int? {
        val index = reversed.indexOfFirst { it.id == id }
        return if (index < 0) null else index + if (typingShown) 1 else 0
    }
    /** Brings a message to around the middle of the conversation and flashes it. */
    fun show(eventId: String, index: Int) {
        scope.launch { listState.animateScrollToItem(index, -listState.layoutInfo.viewportSize.height / 3) }
        flashId = eventId
    }
    fun jumpTo(eventId: String) {
        val index = listIndexOf(eventId)
        if (index != null) {
            show(eventId, index)
        } else {
            pendingJump = eventId
            onLoadUntil(eventId)
        }
    }
    LaunchedEffect(jumpToEventId) {
        jumpToEventId?.let {
            jumpTo(it)
            onJumped()
        }
    }
    LaunchedEffect(pendingJump, messages) {
        val id = pendingJump ?: return@LaunchedEffect
        val index = listIndexOf(id) ?: return@LaunchedEffect
        pendingJump = null
        show(id, index)
    }
    LaunchedEffect(flashId) {
        if (flashId != null) {
            delay(1_600)
            flashId = null
        }
    }

    // In-conversation search over the loaded timeline, newest match first.
    val matches = if (searching && query.isNotBlank()) {
        reversed.filter { !it.deleted && it.call == null && it.text.contains(query, ignoreCase = true) }.map { it.id }
    } else emptyList()
    val currentMatch = matches.getOrNull(matchPosition)
    LaunchedEffect(query) { matchPosition = 0 }
    LaunchedEffect(currentMatch) {
        val id = currentMatch ?: return@LaunchedEffect
        listIndexOf(id)?.let { listState.animateScrollToItem(it) }
    }

    fun closeSearch() {
        searching = false
        query = ""
    }
    fun react(eventId: String, emoji: String) {
        val own = messages.firstOrNull { it.id == eventId }?.reactionSenders?.get(emoji)?.contains(ownUserId) == true
        val key = if (own || features == null) emoji else features.reactionKey(emoji)
        if (key != null) onReact(eventId, key) else composerHint = str(R.string.reaction_not_supported_here)
    }
    fun startReply(message: MatrixMessage) {
        selectedId = null
        if (editing != null) {
            onDraft(draftBeforeEdit)
            editing = null
        }
        replyingTo = message
        runCatching { composerFocus.requestFocus() }
    }
    fun startEdit(message: MatrixMessage) {
        selectedId = null
        replyingTo = null
        if (editing == null) draftBeforeEdit = draft
        editing = message
        onDraft(message.typed ?: message.text)
        runCatching { composerFocus.requestFocus() }
    }
    fun cancelEdit() {
        onDraft(draftBeforeEdit)
        editing = null
    }
    fun cancelUpdateScheduled() {
        onDraft(draftBeforeUpdate)
        updatingScheduled = null
    }
    /** Messages' "Update message": the scheduled text comes back to the composer; Send re-schedules it. */
    fun startUpdateScheduled(message: ScheduledMessage) {
        scheduledSheetFor = null
        selectedId = null
        replyingTo = null
        if (editing != null) cancelEdit()
        if (updatingScheduled == null) draftBeforeUpdate = draft
        updatingScheduled = message
        onDraft(message.text)
        runCatching { composerFocus.requestFocus() }
    }
    fun scheduleDraft(sendAtMillis: Long) {
        showSchedulePicker = false
        val text = draft
        val updating = updatingScheduled
        if (updating != null) {
            if (text.isBlank() && updating.attachments.isEmpty()) return
            onScheduledAction(updating, ScheduledAction.Update(text, sendAtMillis))
            updatingScheduled = null
            onDraft(draftBeforeUpdate)
        } else {
            if (text.isBlank() && attachments.isEmpty()) return
            onSchedule?.invoke(text, sendAtMillis, attachments.toList())
            attachments.clear()
            onDraft("")
        }
        replyingTo = null
    }
    fun sendDraft() {
        val target = editing
        val updating = updatingScheduled
        if (target != null) {
            if (draft.isNotBlank() && draft != target.text) onEdit(target, draft)
            cancelEdit()
        } else if (updating != null) {
            // Keeps the scheduled time; long-press Send to change it.
            scheduleDraft(maxOf(updating.sendAtMillis, System.currentTimeMillis() + MIN_SCHEDULE_LEAD_MS))
        } else if (undoSend?.hold != null) {
            if (draft.isBlank() && attachments.isEmpty()) return
            try {
                undoSend.hold.invoke(HeldDraft(draft, attachments.toList(), replyingTo?.id, mentionsIn(draft, mentioned)))
            } catch (failure: Exception) {
                composerHint = failure.message ?: str(R.string.message_could_not_be_sent)
                return
            }
            attachments.clear()
            onDraft("")
            composerHint = ""
            mentioned = emptyList()
            replyingTo = null
        } else {
            // Messages: the tray's photos go first, the text under them; under a single photo it is the caption.
            val captioned = if (onSendCaptioned == null) null else captionedPhoto(attachments, draft)
            if (captioned != null) onSendCaptioned?.invoke(captioned, replyingTo, mentionsIn(draft, mentioned)) else attachments.toList().forEach(onSendAttachment)
            attachments.clear()
            if (draft.isNotBlank() && captioned == null) onSendMentioning?.invoke(replyingTo, mentionsIn(draft, mentioned)) ?: onSend(replyingTo)
            mentioned = emptyList()
            replyingTo = null
        }
    }
    /** Puts a held message back into the composer, before what was begun since. */
    fun undo(message: ScheduledMessage) {
        val back = undoSend?.undo?.invoke(message.id)
        if (back == null) {
            composerHint = str(R.string.too_late_to_undo_it_was_already)
            return
        }
        val begun = if (editing != null) draftBeforeEdit else if (updatingScheduled != null) draftBeforeUpdate else draft
        editing = null
        updatingScheduled = null
        onDraft(listOf(back.text, begun).filter { it.isNotBlank() }.joinToString("\n"))
        attachments.addAll(0, back.files)
        mentioned = mentioned + back.mentions
        if (replyingTo == null) replyingTo = back.replyToEventId?.let { id -> messages.firstOrNull { it.id == id } }
        composerHint = ""
        runCatching { composerFocus.requestFocus() }
    }
    fun discardRecording(hint: String) {
        playback.stop()
        recorder.cancel()
        recordedClip?.file?.delete()
        recordedClip = null
        recording = false
        recordingLocked = false
        recordingAttached = false
        cancellingRecording = false
        composerHint = hint
    }
    fun startRecording(): Boolean = try {
        playback.stop()
        recorder.start().also { started ->
            recording = started
            cancellingRecording = false
            recordingElapsed = 0L
            liveLevels.clear()
            noiseCancellation = recorder.noiseCancellation
            composerHint = ""
        }
    } catch (failure: Exception) {
        composerHint = failure.message ?: str(R.string.the_microphone_could_not_be_started)
        false
    }
    /** [startRecording], asking for the microphone first where that is still needed. */
    fun startRecordingIfAllowed(): Boolean =
        if (voiceCapture == null && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            false
        } else startRecording()
    /** The panel with its big microphone, for recording without holding. */
    fun openRecorder() {
        keyboard?.hide()
        panel = null
        composerHint = ""
        recordingLocked = true
    }
    LaunchedEffect(leaveMessage) {
        val video = leaveMessage ?: return@LaunchedEffect
        when {
            moved != null -> Unit
            !video -> openRecorder()
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> recordVideo()
            else -> videoPermission.launch(Manifest.permission.CAMERA)
        }
        onLeavingMessage()
    }
    fun closeRecorder() = discardRecording(if (recording || recordedClip != null) str(R.string.voice_message_discarded) else "")
    fun togglePlayRecording() {
        val clip = recordedClip
        if (playback.activeId == RECORDED_CLIP_ID) {
            playback.stop()
        } else if (clip != null) {
            runCatching { playback.play(RECORDED_CLIP_ID, clip.file) }
                .onFailure { composerHint = it.message ?: str(R.string.this_recording_could_not_be_played) }
        }
    }
    /** Stops a locked recording, keeping the clip; false (and back to the composer) when it was too short. */
    fun stopLockedRecording(): Boolean {
        val clip = recorder.stop()
        recording = false
        if (clip != null) {
            recordedClip = clip
            return true
        }
        recordingLocked = false
        composerHint = str(R.string.voice_message_too_short)
        return false
    }

    // Composer, selection and search states close first; with none left back leaves with predictive back.
    val nestedBack = selectedId != null || multiSelected.isNotEmpty() || panel != null || searching || recordingLocked ||
        editing != null || replyingTo != null || updatingScheduled != null
    BackHandler(enabled = nestedBack) {
        when {
            selectedId != null -> selectedId = null
            multiSelected.isNotEmpty() -> multiSelected = emptyList()
            panel != null -> panel = null
            searching -> closeSearch()
            recordingLocked -> closeRecorder()
            editing != null -> cancelEdit()
            updatingScheduled != null -> cancelUpdateScheduled()
            replyingTo != null -> replyingTo = null
        }
    }
    val leaving = rememberPredictiveBack(enabled = !nestedBack, onBack = onBack)

    var selectedBubbles by remember { mutableStateOf<List<Rect>>(emptyList()) }
    LaunchedEffect(selectedId) { if (selectedId == null) selectedBubbles = emptyList() }
    if (selected != null && selectedBubbles.isNotEmpty()) {
        MessageActionsOverlay(
            bubbles = selectedBubbles,
            allowedReactions = features?.allowedReactions,
            alignEnd = selected.own,
            actions = actionsFor(selected, features).let { it.copy(star = it.star && onToggleStar != null, reply = it.reply && moved == null, edit = it.edit && moved == null, react = it.react && moved == null) },
            onDismiss = { selectedId = null },
            onReact = { emoji ->
                selectedId = null
                haptics.confirm()
                react(selected.id, emoji)
            },
            onMoreReactions = {
                selectedId = null
                reactionPickerFor = selected.id
            },
            onReply = { startReply(selected) },
            onForward = {
                selectedId = null
                onForward(listOf(selected))
            },
            starred = selected.id in starredIds,
            onStar = {
                selectedId = null
                onToggleStar?.invoke(selected.id, selected.id !in starredIds)
            },
            onSelectMore = {
                selectedId = null
                multiSelected = listOf(selected.id)
            },
            reminded = selected.id in remindedIds,
            onRemind = if (onRemind == null || !actionsFor(selected, features).star) null else ({
                selectedId = null
                if (selected.id in remindedIds) {
                    onRemind(selected, null)
                    composerHint = str(R.string.reminder_removed)
                } else remindOf = selected
            }),
            onTranslate = if (translations?.from(selected) == null || translations.shown(selected) != null) null else ({
                selectedId = null
                translations.translate(selected)
            }),
            onReadAloud = if (readAloud == null || recording || !actionsFor(selected, features).copy || selected.location != null) null else ({
                selectedId = null
                startReading(listOf(selected), nameSpeakers = false)
            }),
            pinned = pins != null && selected.id in pins.pinned.ids,
            onPin = if (pins == null || !pins.pinned.canPin || !actionsFor(selected, features).star) null else ({
                selectedId = null
                pins.set(selected.id, selected.id !in pins.pinned.ids)
            }),
            onCopy = {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(str(R.string.message), translations?.shown(selected) ?: selected.text))
                selectedId = null
            },
            onEdit = { startEdit(selected) },
            onDelete = {
                confirmDelete = selected
                selectedId = null
            },
            onInfo = {
                infoFor = selected
                selectedId = null
            },
        )
    }

    // Messages blurs what's behind the long-press overlay (API 31+; dimming alone below). The selected bubble stays sharp.
    val backdropBlur by animateDpAsState(if (selected != null) 6.dp else 0.dp, SendMotion.effectsDefault(), label = "backdropBlur")
    val backdrop = if (backdropBlur > 0.dp) Modifier.blur(backdropBlur) else Modifier
    Scaffold(
        modifier = Modifier.predictiveBack(leaving).takesDrops(enabled = moved == null && editing == null && !recording && !recordingLocked) { what, done ->
            what.text?.let { compose(field.typed(it)) }
            if (what.files.isEmpty()) done() else stage(what.files, done)
            if (what.refused > 0) composerHint = str(R.string.some_of_this_cant_be_added_here)
        },
        containerColor = colors.surfaceContainer,
        topBar = { Box(backdrop) {
            when {
                multiSelected.isNotEmpty() -> {
                    val picked = messages.filter { it.id in multiSelected }
                    val pickedActions = picked.map { actionsFor(it, features) }
                    MessageSelectionBar(
                        count = picked.size,
                        onClose = { multiSelected = emptyList() },
                        onCopy = if (pickedActions.any { it.copy }) ({
                            val text = picked.filter { actionsFor(it, features).copy }.joinToString("\n") { it.text }
                            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(str(R.string.messages), text))
                            multiSelected = emptyList()
                        }) else null,
                        onForward = if (picked.isNotEmpty() && pickedActions.all { it.forward }) ({
                            multiSelected = emptyList()
                            onForward(picked)
                        }) else null,
                        onDelete = if (picked.isNotEmpty() && pickedActions.all { it.delete }) ({ confirmDeleteMany = picked }) else null,
                    )
                }
                searching -> ConversationSearchBar(
                    query = query,
                    onQuery = { query = it },
                    position = matchPosition,
                    count = matches.size,
                    onOlder = {
                        // Past the oldest loaded match, older history is loaded and searched too.
                        if (matchPosition + 1 < matches.size) matchPosition += 1 else onOlder()
                    },
                    onNewer = { if (matchPosition > 0) matchPosition -= 1 },
                    onClose = ::closeSearch,
                )
                // Messages: back, avatar, title only, call, overflow. Body is a rounded sheet below.
                else -> Surface(color = colors.surfaceContainer, modifier = Modifier.statusBarsPadding()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back))
                        }
                        // Messages: tapping the contact's avatar or name opens the conversation's details.
                        Row(
                            modifier = Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(28.dp))
                                .clickable(enabled = details != null && threadOf == null, onClickLabel = str(R.string.details)) {
                                    panel = null
                                    showDetails = true
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Spacer(Modifier.width(8.dp))
                            if (threadOf != null) ThreadTitle(threadOf) else {
                            // At large font sizes the avatar gives its room to the name, which may also take two lines.
                            val largeText = LocalDensity.current.fontScale >= 1.5f
                            if (!largeText) {
                                val avatarModifier = if (sharedKey != null) Modifier.sendSharedElement(sharedAvatarKey(sharedKey)) else Modifier
                                // A chat of two: the picture shows the person, the name beside it the details.
                                val other = dmUserId?.takeIf { isDirect && details != null && threadOf == null }
                                Box(
                                    if (other == null) avatarModifier
                                    else avatarModifier.clip(CircleShape).clickable(onClickLabel = str(R.string.show, title)) { person = RoomPerson(other, title, avatarUrl) }.testTag(HEADER_AVATAR_TAG),
                                ) { Avatar(name = title, size = 40.dp, url = avatarUrl) }
                                Spacer(modifier = Modifier.width(12.dp))
                            }
                            Column {
                                Text(
                                    title,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp),
                                    color = colors.onSurface,
                                    maxLines = if (largeText) 2 else 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = if (sharedKey != null) Modifier.sendSharedBounds(sharedTitleKey(sharedKey)) else Modifier,
                                )
                                WrittenFrom()
                            }
                            }
                        }
                        // Messages: video and voice call buttons; both start a MatrixRTC call through Element Call.
                        if (threadOf == null && encrypted && moved == null && callsReach) IconButton(onClick = { onCall(true) }) {
                            Icon(imageVector = Icons.Outlined.Videocam, contentDescription = str(R.string.video_call))
                        }
                        if (threadOf == null && encrypted && moved == null && callsReach) IconButton(onClick = { onCall(false) }) {
                            Icon(imageVector = Icons.Outlined.Call, contentDescription = str(R.string.voice_call))
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(imageVector = Icons.Filled.MoreVert, contentDescription = str(R.string.more_options))
                            }
                            SendDropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                fun choose(action: () -> Unit): () -> Unit = {
                                    showMenu = false
                                    panel = null
                                    action()
                                }
                                // All but Search is about the conversation.
                                if (threadOf != null) {
                                    SendMenuItem(str(R.string.search), choose { searching = true })
                                    return@SendDropdownMenu
                                }
                                // In a chat of two it starts a group with the other person, which a bridge's contact can't be in.
                                if (details != null && !(isDirect && directByBridge)) SendMenuItem(str(R.string.add_people), choose { addPeople = true; showDetails = true })
                                if (details != null) SendMenuItem(str(R.string.details), choose { showDetails = true })
                                if (loadStarred != null) SendMenuItem(str(R.string.starred), choose { showStarred = true })
                                if (!threads?.threads.isNullOrEmpty()) SendMenuItem(str(R.string.threads), choose { showThreads = true })
                                SendMenuItem(str(R.string.search), choose { searching = true })
                                if (readAloud != null && firstUnread != null && !recording) SendMenuItem(str(R.string.read_unread_aloud), choose {
                                    startReading(messages.dropWhile { it.id != firstUnread }.filter { !it.own }, nameSpeakers = !isDirect)
                                })
                                if (details != null) SendMenuItem(str(R.string.chat_theme), choose { choosingTheme = true })
                                if (onToggleMute != null) SendMenuItem(if (muted) str(R.string.unmute) else str(R.string.mute), choose(onToggleMute))
                                if (details != null) {
                                    SendMenuItem(str(R.string.archive), choose(details.archive))
                                    SendMenuItem(str(R.string.trash), choose { menuDialog = ConversationMenuDialog.Delete })
                                    if (!isDirect) SendMenuItem(str(R.string.leave_group), choose { menuDialog = ConversationMenuDialog.Leave })
                                    if (isDirect && dmUserId != null) SendMenuItem(str(R.string.block_report_spam), choose { menuDialog = ConversationMenuDialog.Block })
                                }
                            }
                        }
                    }
                }
            }
        } },
        bottomBar = {
            val barsShare by animateFloatAsState(if (panel == null) 1f else 0f, SendMotion.snappy(), label = "composerBottom")
            // Not a Surface, which would cut off the voice button's lock where it rises over the messages.
            CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides colors.onSurface) {
                Column(backdrop.imePadding().background(colors.surface).pointerInput(Unit) {}) {
                    Column(
                        modifier = Modifier.padding(horizontal = 8.dp).padding(top = 6.dp, bottom = 8.dp)
                            // The panel reaches the screen's bottom edge itself; the composer settles as the panel comes and goes.
                            .windowInsetsPadding(WindowInsets.navigationBars.scaledBottom { barsShare }),
                    ) {
                        if (error.isNotBlank()) {
                            Text(error, color = colors.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 6.dp))
                        }
                        if (moved != null) {
                            MovedCard(moved)
                            return@Column
                        }
                        val status = if (uploading) str(R.string.sending_attachment) else if (staging > 0) str(R.string.adding_attachment) else composerHint
                        if (status.isNotBlank()) {
                            Text(status, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 16.dp, bottom = 6.dp))
                        }
                        if (!encrypted) NotEncryptedLine()
                        val editTarget = editing
                        val replyTarget = replyingTo
                        val updateTarget = updatingScheduled
                        if (editTarget != null) {
                            ComposerContextBar(str(R.string.editing_message), messagePreviewText(editTarget), str(R.string.cancel_edit), ::cancelEdit)
                        } else if (updateTarget != null) {
                            ComposerContextBar(
                                str(R.string.updating_scheduled_message),
                                str(R.string.scheduled_for_hold_send_to_change, scheduleLabel(context, updateTarget.sendAtMillis)),
                                str(R.string.cancel_update),
                                ::cancelUpdateScheduled,
                            )
                        } else if (replyTarget != null) {
                            val name = when {
                                replyTarget.own -> "yourself"
                                replyTarget.senderName != null -> replyTarget.senderName
                                isDirect -> title
                                else -> replyTarget.sender
                            }
                            ComposerContextBar(str(R.string.replying_to, name), messagePreviewText(replyTarget), str(R.string.cancel_reply)) { replyingTo = null }
                        }
                        val newest = messages.lastOrNull()
                        val suggested = remember(newest, suggestReplies, largeRoom) {
                            if (suggestReplies) smartReplies(newest, System.currentTimeMillis(), largeRoom) else emptyList()
                        }
                        val idle = draft.isBlank() && attachments.isEmpty() && editing == null && updatingScheduled == null &&
                            replyingTo == null && !recording && !recordingLocked && !searching
                        MentionChoices(mentioning?.let { mentionMatches(people, it.typed) }.orEmpty(), onPick = ::mention)
                        SmartReplyRow(if (idle) suggested else emptyList(), onPick = onDraft)
                        if (attachments.isNotEmpty() && editing == null) {
                            ComposerAttachmentTray(attachments, onRemove = ::unstage, onEdit = { editingPhoto = it }, modifier = Modifier.padding(bottom = 8.dp))
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                            // While recording is held the pill runs on under the button.
                            val pillEnd by animateDpAsState(if (recording && !recordingLocked) 0.dp else 28.dp, SendMotion.effectsFast(), label = "pillEnd")
                            // Messages composer: 56dp pill with attach, field, emoji and gallery actions.
                            Surface(
                                modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                                shape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp, topEnd = pillEnd, bottomEnd = pillEnd),
                                color = colors.surfaceContainer,
                            ) {
                                val clip = recordedClip
                                if (recordingLocked && recordingAttached && clip != null) {
                                    AttachedRecordingBar(
                                        clip = clip,
                                        playback = playback,
                                        playing = playback.activeId == RECORDED_CLIP_ID,
                                        onDelete = { discardRecording(str(R.string.voice_message_discarded)) },
                                        onTogglePlay = ::togglePlayRecording,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                } else if (recording && !recordingLocked) {
                                    RecordingIndicator(
                                        elapsedMillis = recordingElapsed,
                                        cancelling = cancellingRecording,
                                        modifier = Modifier.fillMaxWidth().height(56.dp).fadeInOnce(),
                                        slide = { cancelSlide },
                                    )
                                } else {
                                    val attachButton = @Composable {
                                        val open = panel == ComposerPane.Attachments
                                        IconButton(
                                            onClick = {
                                                if (open) panel = null else {
                                                    keyboard?.hide()
                                                    panel = ComposerPane.Attachments
                                                }
                                            },
                                        ) {
                                            // Messages turns the + into a filled × as the panel opens.
                                            val turn by animateFloatAsState(if (open) 45f else 0f, SendMotion.spatialFast(), label = "attachTurn")
                                            Icon(
                                                imageVector = if (open) Icons.Filled.AddCircle else Icons.Outlined.AddCircleOutline,
                                                contentDescription = if (open) str(R.string.close_attachments) else str(R.string.attach_file),
                                                tint = colors.onSurfaceVariant,
                                                modifier = Modifier.graphicsLayer { rotationZ = turn },
                                            )
                                        }
                                    }
                                    val senderPicker = @Composable {
                                        if (senders != null && editing == null && updatingScheduled == null) SenderPicker(senders, typed = draft, mayPick = {
                                            // They are kept with this account's conversation and would be lost.
                                            val stuck = attachments.isNotEmpty() || staging > 0 || replyingTo != null
                                            if (stuck) composerHint =
                                                if (replyingTo != null) str(R.string.send_this_first_or_remove_the_reply)
                                                else str(R.string.send_this_first_or_remove_the_attachments)
                                            !stuck
                                        })
                                    }
                                    // Same decoration as TextField but with Messages' tight inner padding so the
                                    // placeholder stays on one line next to three inline actions.
                                    val composerInteraction = remember { MutableInteractionSource() }
                                    LaunchedEffect(composerInteraction) {
                                        // Tapping the field brings the keyboard back in place of the emoji panel.
                                        composerInteraction.interactions.collect { if (it is PressInteraction.Press) panel = null }
                                    }
                                    val composerColors = TextFieldDefaults.colors(
                                        focusedContainerColor = Color.Transparent,
                                        unfocusedContainerColor = Color.Transparent,
                                        focusedIndicatorColor = Color.Transparent,
                                        unfocusedIndicatorColor = Color.Transparent,
                                    )
                                    // With several accounts, whose message it will be.
                                    val writer = LocalAccountChoice.current?.takeIf { it.several }?.run { labelOf(currentId) }
                                    val textField = @Composable { fieldModifier: Modifier ->
                                        KeyboardImages(onImage = if (editing == null) ({ uri, done -> stage(listOf(uri), done) }) else null) { BasicTextField(
                                            value = field,
                                            onValueChange = ::compose,
                                            // Enter sends where the keyboard has keys, as in Messages on a tablet with one.
                                            modifier = fieldModifier.focusRequester(composerFocus).onPreviewKeyEvent { event ->
                                                val sends = sendsMessage(event.nativeKeyEvent)
                                                if (sends && event.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN && event.nativeKeyEvent.repeatCount == 0 &&
                                                    (draft.isNotBlank() || attachments.isNotEmpty())
                                                ) sendDraft()
                                                sends
                                            },
                                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                            maxLines = 4,
                                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                                            cursorBrush = SolidColor(colors.primary),
                                            interactionSource = composerInteraction,
                                        ) { innerTextField ->
                                            TextFieldDefaults.DecorationBox(
                                                value = draft,
                                                innerTextField = innerTextField,
                                                enabled = true,
                                                singleLine = false,
                                                visualTransformation = VisualTransformation.None,
                                                interactionSource = composerInteraction,
                                                placeholder = { Text(writer?.let { str(R.string.message_as, it) } ?: str(R.string.message), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
                                                colors = composerColors,
                                                contentPadding = PaddingValues(vertical = 16.dp),
                                                container = {},
                                            )
                                        } }
                                    }
                                    // Messages swaps the keyboard for its emoji panel; the button then switches back.
                                    val emojiOpen = panel != null && panel != ComposerPane.Attachments
                                    val emojiButton = @Composable {
                                        IconButton(
                                            onClick = {
                                                if (emojiOpen) {
                                                    panel = null
                                                    runCatching { composerFocus.requestFocus() }
                                                    keyboard?.show()
                                                } else {
                                                    keyboard?.hide()
                                                    panel = ComposerPane.Emoji
                                                }
                                            },
                                        ) {
                                            // Messages fills the glyph while its panel is open; tapping it again brings the keyboard back.
                                            Icon(
                                                if (emojiOpen) Icons.Filled.EmojiEmotions else Icons.Outlined.EmojiEmotions,
                                                contentDescription = if (emojiOpen) str(R.string.keyboard) else str(R.string.emoji),
                                                tint = colors.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    val galleryButton = @Composable {
                                        IconButton(onClick = { mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }) {
                                            Icon(imageVector = Icons.Outlined.Image, contentDescription = str(R.string.gallery), tint = colors.onSurfaceVariant)
                                        }
                                    }
                                    if (LocalDensity.current.fontScale >= 1.5f) {
                                        // Large font sizes: the field gets the pill's full width, the actions go under it.
                                        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                                            textField(Modifier.fillMaxWidth().padding(horizontal = 12.dp))
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                attachButton()
                                                senderPicker()
                                                Spacer(Modifier.weight(1f))
                                                emojiButton()
                                                galleryButton()
                                            }
                                        }
                                    } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        attachButton()
                                        senderPicker()
                                        textField(Modifier.weight(1f))
                                        emojiButton()
                                        galleryButton()
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            // Send, record and close swap with a small pop.
                            val action = when {
                                recordingLocked -> if (recordingAttached) 1 else 2
                                draft.isNotBlank() || (attachments.isNotEmpty() && editing == null) || updatingScheduled?.attachments?.isNotEmpty() == true -> 3
                                else -> 0
                            }
                            Box(Modifier.popOnChange(action)) {
                            // Messages' 56dp circular action: Send with a draft (or an attached recording), hold-to-record otherwise;
                            // while the locked recorder is open it closes it, discarding the take.
                            val sendColors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.primary, contentColor = colors.onPrimary)
                            if (recordingLocked && recordingAttached) {
                                FilledIconButton(
                                    onClick = {
                                        val clip = recordedClip
                                        playback.stop()
                                        recordedClip = null
                                        recordingLocked = false
                                        recordingAttached = false
                                        if (clip != null) onSendVoice(clip) else composerHint = str(R.string.voice_message_too_short)
                                    },
                                    modifier = Modifier.size(56.dp),
                                    colors = sendColors,
                                ) {
                                    Icon(imageVector = Icons.AutoMirrored.Filled.Send, contentDescription = str(R.string.send_voice_message))
                                }
                            } else if (recordingLocked) {
                                FilledIconButton(
                                    onClick = ::closeRecorder,
                                    modifier = Modifier.size(56.dp),
                                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.tertiaryContainer, contentColor = colors.onTertiaryContainer),
                                ) {
                                    Icon(imageVector = Icons.Filled.Mic, contentDescription = str(R.string.hide_voice_recorder))
                                }
                            } else if (draft.isNotBlank() || (attachments.isNotEmpty() && editing == null) || (updatingScheduled?.attachments?.isNotEmpty() == true)) {
                                // Messages: tap sends, hold opens "Schedule send" (while updating a scheduled message
                                // the button shows a clock and re-schedules).
                                val canSchedule = onSchedule != null && editing == null
                                Box(
                                    modifier = Modifier.size(56.dp).clip(androidx.compose.foundation.shape.CircleShape).background(colors.primary)
                                        .combinedClickable(
                                            onClickLabel = str(R.string.send),
                                            onClick = {
                                                haptics.confirm()
                                                sendDraft()
                                            },
                                            onLongClickLabel = if (canSchedule) str(R.string.schedule_send) else null,
                                            onLongClick = if (canSchedule) ({ showSchedulePicker = true }) else null,
                                        )
                                        .semantics { contentDescription = if (updatingScheduled != null) str(R.string.schedule) else str(R.string.send) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (updatingScheduled != null) Icons.Outlined.Schedule else Icons.AutoMirrored.Filled.Send,
                                        contentDescription = null,
                                        tint = colors.onPrimary,
                                    )
                                }
                            } else {
                                VoiceRecordButton(
                                    recording = recording,
                                    onStart = {
                                        if (features?.canSend(FEATURE_VOICE) != false) startRecordingIfAllowed()
                                        else {
                                            composerHint = str(R.string.voice_messages_not_supported_here)
                                            false
                                        }
                                    },
                                    onSlideOutside = { cancellingRecording = it },
                                    onSlide = { cancelSlide = it },
                                    level = { liveLevels.lastOrNull() ?: 0f },
                                    onFinish = { send ->
                                        recording = false
                                        cancellingRecording = false
                                        if (send) {
                                            val clip = recorder.stop()
                                            if (clip != null) onSendVoice(clip) else openRecorder()
                                        } else {
                                            recorder.cancel()
                                            composerHint = str(R.string.voice_message_discarded)
                                        }
                                    },
                                    onTap = ::openRecorder,
                                    onLock = {
                                        recordingLocked = true
                                        cancellingRecording = false
                                        composerHint = ""
                                    },
                                )
                            }
                            }
                        }
                        // What the panel showed last, for its way out.
                        val panelClip = remember { arrayOfNulls<VoiceRecording>(1) }
                        if (recordingLocked) panelClip[0] = recordedClip
                        AnimatedVisibility(
                            visible = recordingLocked && !recordingAttached,
                            enter = fadeIn(SendMotion.effectsDefault()) + expandVertically(SendMotion.snappy(), expandFrom = Alignment.Top),
                            exit = fadeOut(SendMotion.effectsFast()) + shrinkVertically(SendMotion.snappy(), shrinkTowards = Alignment.Top),
                        ) {
                            LockedRecordingPanel(
                                recording = recording,
                                onStart = { startRecordingIfAllowed() },
                                onCancel = ::closeRecorder,
                                onDiscard = ::closeRecorder,
                                elapsedMillis = recordingElapsed,
                                levels = liveLevels,
                                clip = panelClip[0],
                                playback = playback,
                                playing = playback.activeId == RECORDED_CLIP_ID,
                                onRestart = {
                                    playback.stop()
                                    recorder.cancel()
                                    recordedClip?.file?.delete()
                                    recordedClip = null
                                    recording = false
                                    if (!startRecording()) {
                                        recordingLocked = false
                                    }
                                },
                                noiseCancellation = noiseCancellation,
                                onNoiseCancellation = {
                                    recorder.setNoiseCancellation(it)
                                    noiseCancellation = recorder.noiseCancellation
                                },
                                onStop = { stopLockedRecording() },
                                onTogglePlay = ::togglePlayRecording,
                                onAttach = {
                                    if (recordedClip != null || stopLockedRecording()) {
                                        playback.stop()
                                        recordingAttached = true
                                    }
                                },
                            )
                        }
                    }
                    // The panels take the keyboard's place: full width, down to the bottom edge of the screen.
                    AnimatedContent(
                        targetState = panel,
                        transitionSpec = {
                            (fadeIn(SendMotion.effectsDefault()) togetherWith fadeOut(SendMotion.effectsFast()))
                                .using(SizeTransform(clip = true) { _, _ -> SendMotion.snappy() })
                        },
                        contentAlignment = Alignment.TopCenter,
                        label = "composerPanel",
                    ) { open -> when (open) {
                        null -> Spacer(Modifier.fillMaxWidth())
                        ComposerPane.Attachments -> ComposerPanelSurface {
                            AttachmentPanel(
                                shortcuts = attachmentShortcuts(stickers = stickers != null, schedule = onSchedule != null && editing == null, location = onSendLocation != null, liveLocation = live?.onShare != null, poll = polls?.create != null, features = features),
                                onPick = ::pickShortcut,
                                modifier = Modifier.heightIn(max = 320.dp),
                            )
                        }
                        else -> ComposerPanelSurface {
                            // Keyed by how it was opened: the GIFs and Stickers shortcuts land on their own tab.
                            androidx.compose.runtime.key(open) {
                                ComposerPanel(
                                    onEmoji = { emoji -> compose(field.typed(emoji)) },
                                    stickers = stickers,
                                    loadMedia = loadMedia,
                                    onError = { composerHint = it },
                                    modifier = Modifier.fillMaxWidth().height(320.dp),
                                    initialTab = open.tab,
                                    onBackspace = { compose(field.backspaced()) },
                                )
                            }
                        }
                    } }
                }
            }
        },
    ) { innerPadding ->
        // The composer below has the sheet's colour, so the sheet ends where the composer starts.
        Surface(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            // Under the search results bar the sheet has no corners of its own.
            shape = if (searching && query.isNotBlank()) RectangleShape else RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = colors.surface,
        ) {
            WallpaperBackdrop(chatSettings.wallpaper, details?.wallpaperPhotos, Modifier.fillMaxSize().then(backdrop))
            Column(modifier = Modifier.fillMaxSize()) {
                if (callBanner != null) Box(backdrop) { RoomCallBannerRow(callBanner, onJoin = onJoinCall) }
                if (identityNotice != null) Box(backdrop) { identityNotice() }
                if (live != null) LiveLocationBanner(live, backdrop) { liveMap = true }
                ReadAloudBar(readAloud, backdrop, onOpen = ::jumpTo)
                if (threadOf == null) PinnedMessageBar(pins?.pinned?.messages.orEmpty(), onOpen = ::jumpTo, modifier = backdrop)
                UnreadThreadsBar(threads, onList = { showThreads = true }, modifier = backdrop)
                // "Read" / "Seen by N" belongs under the newest own message.
                val newestOwnIndex = messages.indexOfLast { it.own && it.call == null && !it.deleted }
                val newestOwnReaders = remember(messages, newestOwnIndex) { readersFrom(messages, newestOwnIndex) }
                val density = LocalDensity.current
                Box(
                    Modifier.weight(1f).fillMaxWidth().pinchTextZoom(
                        enabled = onTextZoom != null,
                        onZoom = { factor -> zoom = (zoom * factor).coerceIn(TEXT_ZOOM_RANGE) },
                        onEnd = { onTextZoom?.invoke(zoom) },
                    ),
                ) {
                if (waitingForFirst && messages.isEmpty()) LoadingShapes(Modifier.align(Alignment.Center).semantics { contentDescription = str(R.string.loading_messages) })
                CompositionLocalProvider(LocalDensity provides if (zoom == 1f) density else ZoomedTextDensity(density, zoom)) { LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().testTag(TIMELINE_TAG),
                    reverseLayout = true,
                ) {
                    if (typingShown) {
                        item(key = "typing") { Box(sendItemPlacement().then(backdrop)) { TypingBubble(typingUsers) } }
                    }
                    items(reversed.size, key = { reversed[it].key }) { index ->
                        val message = reversed[index]
                        // Grouping is computed in chronological order: neighbours are the adjacent
                        // items in the non-reversed list, i.e. reversed neighbours flipped.
                        val chronoIndex = messages.lastIndex - index
                        val older = messages.getOrNull(chronoIndex - 1)
                        val isFirstInGroup = !sameCluster(older, message, firstUnread)
                        val isLastInGroup = !sameCluster(message, messages.getOrNull(chronoIndex + 1), firstUnread)
                        // Centered section header whenever the calendar day changes.
                        val newDay = older == null || messageDay(older.timestampMillis) != messageDay(message.timestampMillis)
                        // Groups name each cluster's sender and put their picture beside its last bubble.
                        val fromMember = !isDirect && !message.own && message.call == null
                        // New bubbles enter themselves (bubbleEntry); older ones slide up to make room.
                        Column(
                            modifier = sendItemPlacement(fadeIn = false).fillMaxWidth().bubbleEntry(bubbleEntries, message)
                                .then(if (selectedId == message.id) Modifier else backdrop),
                            horizontalAlignment = if (message.call != null) Alignment.CenterHorizontally else if (message.own) Alignment.End else Alignment.Start,
                        ) {
                            if (loadingOlder && index == reversed.lastIndex) {
                                // Part of the oldest loaded message's row, so it is on screen whenever that row is,
                                // rather than a separate item the list would compose only once scrolled to.
                                Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(24.dp).semantics { contentDescription = str(R.string.loading_older_messages) },
                                        strokeWidth = 2.5.dp,
                                        color = colors.primary,
                                    )
                                }
                            }
                            if (newDay) {
                                Text(
                                    text = dayHeaderLabel(context, message.timestampMillis),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                )
                            }
                            if (message.id == firstUnread) UnreadDivider()
                            if (fromMember && isFirstInGroup) {
                                Text(
                                    senderLabel(message),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = GROUP_AVATAR_INDENT + 24.dp, end = 24.dp, top = 4.dp, bottom = 4.dp),
                                )
                            }
                            val call = message.call
                            if (call != null) {
                                CallEventRow(
                                    call = call,
                                    timestampMillis = message.timestampMillis,
                                    onJoin = onJoinCall,
                                    onCallBack = if (isDirect && !directByBridge && encrypted && callsReach && call.note == null) ({ onCall(call.video) }) else null,
                                )
                            } else {
                                val selecting = multiSelected.isNotEmpty()
                                var bubbleWidth by remember(message.key) { mutableStateOf(0.dp) }
                                val picked = message.id in multiSelected
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (selecting) SelectionCheck(picked, onToggle = { toggleMulti(message) })
                                    Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
                                        if (fromMember) Box(Modifier.width(GROUP_AVATAR_INDENT).padding(start = 8.dp, bottom = 1.dp)) {
                                            if (isLastInGroup) Box(
                                                Modifier.clip(CircleShape).clickable(enabled = details != null && !selecting, onClickLabel = str(R.string.show, senderLabel(message))) {
                                                    person = people.firstOrNull { it.userId == message.sender } ?: RoomPerson(message.sender, senderLabel(message), message.senderAvatarUrl)
                                                }.testTag(SENDER_AVATAR_TAG),
                                            ) { Avatar(name = senderLabel(message), size = 32.dp, url = message.senderAvatarUrl) }
                                        }
                                        Box(Modifier.weight(1f)) { MessageItem(
                                            message = message,
                                            isFirstInGroup = isFirstInGroup,
                                            isLastInGroup = isLastInGroup,
                                            selected = selectedId == message.id,
                                            highlighted = flashId == message.id || currentMatch == message.id || readAloud?.reading?.messageId == message.id,
                                            swipeEnabled = moved == null && selectedId == null && multiSelected.isEmpty() && editing == null && !recordingLocked,
                                            query = if (searching) query else "",
                                            loadMedia = loadMedia,
                                            playback = playback,
                                            transcripts = transcripts,
                                            translations = translations,
                                            offerTranslation = chatSettings.translate == TranslateOffer.Always,
                                            loadLinkPreview = loadLinkPreview,
                                            network = bridge?.network,
                                            openOnce = bridge?.view?.let { view ->
                                                { shown ->
                                                    // Not in the bubble's own scope: its button goes away as soon as the bridge has counted the view.
                                                    scope.async { runCatching { view(shown) }.onSuccess { viewingOnce = shown } }.await().getOrThrow()
                                                }
                                            },
                                            fetchMedia = bridge?.fetch,
                                            decryptionActionLabel = decryptionActionLabel,
                                            onDecryptionAction = onDecryptionAction,
                                            onTap = {
                                                when {
                                                    multiSelected.isNotEmpty() -> toggleMulti(message)
                                                    selectedId != null -> selectedId = null
                                                    else -> expandedTimeId = if (expandedTimeId == message.id) null else message.id
                                                }
                                            },
                                            onLongPress = {
                                                if (multiSelected.isNotEmpty()) {
                                                    toggleMulti(message)
                                                } else {
                                                    keyboard?.hide()
                                                    panel = null
                                                    selectedId = message.id
                                                }
                                            },
                                            onReply = { startReply(message) },
                                            onQuote = { eventId -> if (multiSelected.isEmpty()) jumpTo(eventId) else toggleMulti(message) },
                                            me = live?.me ?: OwnProfile(null, null),
                                            ownUserId = ownUserId,
                                            onPoll = if (polls == null || message.status != DeliveryStatus.Sent) null else ({ tap ->
                                                when {
                                                    multiSelected.isNotEmpty() -> toggleMulti(message)
                                                    selectedId != null -> selectedId = null
                                                    tap is PollTap.Vote -> polls.vote(message.id, tap.optionIds)
                                                    else -> pollOpen = message.id to tap
                                                }
                                            }),
                                            onOpenLive = if (live?.shares.isNullOrEmpty()) null else ({ liveMap = true }),
                                            onOpenVisual = {
                                                when {
                                                    multiSelected.isNotEmpty() -> toggleMulti(message)
                                                    selectedId != null -> selectedId = null
                                                    else -> viewing = message
                                                }
                                            },
                                            reportBounds = if (selectedId == message.id) ({ selectedBubbles = it }) else null,
                                            features = features,
                                            onBubbleWidth = { bubbleWidth = it },
                                        ) }
                                    }
                                }
                                // Incoming bubbles move over for the senders' pictures and the check circles; what sits under them follows.
                                val indent = (if (fromMember) GROUP_AVATAR_INDENT else 0.dp) + (if (selecting && !message.own) SELECTION_WIDTH else 0.dp)
                                val starred = message.id in starredIds
                                if (message.reactions.isNotEmpty() || starred) Row(
                                    Modifier.padding(start = 20.dp + indent, end = 20.dp).offset(
                                        // Without reactions the star sits at the bubble's inner corner, like Messages.
                                        x = if (message.reactions.isEmpty()) (bubbleWidth - 48.dp).coerceAtLeast(0.dp) * (if (message.own) -1 else 1) else 0.dp,
                                        y = (-8).dp,
                                    ),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    // Overlapping rounded reaction pill at the bubble's bottom corner.
                                    if (message.reactions.isNotEmpty()) {
                                        ReactionPill(message, onClick = { if (selecting) toggleMulti(message) else reactionsFor = message.id })
                                    }
                                    // Messages: a star in a filled circle on the bubble's edge.
                                    if (starred) Box(
                                        Modifier.size(24.dp).background(colors.primary, CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) { Icon(Icons.Filled.Star, contentDescription = str(R.string.starred), tint = colors.onPrimary, modifier = Modifier.size(16.dp)) }
                                }
                                val thread = message.thread
                                if (thread != null && threads != null) {
                                    ThreadPill(
                                        thread,
                                        unread = message.id in threads.unread,
                                        onOpen = { if (selecting) toggleMulti(message) else threads.open(message.id) },
                                        modifier = Modifier.padding(start = 12.dp + indent, end = 12.dp),
                                    )
                                }
                                // Messages: time under every cluster (or a tapped message), delivery/read state for own
                                // messages and "Edited" on replaced ones; a failed message offers what to do about it.
                                val labelPadding = Modifier.padding(start = 24.dp + indent, end = 24.dp, top = 4.dp, bottom = 12.dp)
                                val showTime = isLastInGroup || expandedTimeId == message.id
                                if (message.own && message.status == DeliveryStatus.Failed) {
                                    NotSentLabel(onClick = { if (selecting) toggleMulti(message) else notSent = message }, modifier = labelPadding)
                                } else {
                                    // A message the bridge gave up on says so wherever it is; sending it again isn't ours to do.
                                    val undelivered = message.own && message.bridged == BridgeDelivery.Failed &&
                                        message.status == DeliveryStatus.Sent && !message.deleted
                                    if (showTime || message.edited || undelivered) {
                                        val time = DateUtils.formatDateTime(context, message.timestampMillis, DateUtils.FORMAT_SHOW_TIME)
                                        val label = if (message.own && message.status == DeliveryStatus.Sending) {
                                            str(R.string.sending)
                                        } else {
                                            val readers = if (chronoIndex == newestOwnIndex) newestOwnReaders.size else 0
                                            listOfNotNull(
                                                time.takeIf { showTime },
                                                str(R.string.edited).takeIf { message.edited },
                                                deliveryLabel(message, readers, isDirect).takeIf { message.own && (showTime || undelivered) && !message.deleted },
                                            ).joinToString(" · ")
                                        }
                                        Text(label, style = MaterialTheme.typography.bodySmall, color = if (undelivered) colors.error else colors.onSurfaceVariant, modifier = labelPadding)
                                    }
                                }
                            }
                        }
                    }
                    if (onEarlier != null && !hasOlder) item(key = "earlier") { EarlierMessagesRow(onEarlier, backdrop) }
                }
                }
                ScreenEffects(messages, enabled = expressive)
                // Messages: a small round button at the bottom end once the newest message is off screen; a count
                // of messages that arrived meanwhile sits on it. Tapping returns to the newest message.
                JumpToNewestButton(
                    visible = awayFromNewest && selectedId == null,
                    newCount = newSinceLeft,
                    onClick = { scope.launch { listState.animateScrollToItem(0) } },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 12.dp),
                )
                }
                // Messages keeps scheduled messages under the thread, above the composer, until they send: a
                // plain column, so they stay in view whatever the timeline's scroll position.
                scheduled.forEach { pending ->
                    ScheduledBubble(pending, onClick = { scheduledSheetFor = pending }, modifier = backdrop)
                }
                undoSend?.held?.forEach { waiting -> androidx.compose.runtime.key(waiting.id) { HeldBubble(waiting, onUndo = { undo(waiting) }, modifier = backdrop) } }
            }
        }
    }

    confirmDelete?.let { message ->
        DeleteMessageDialog(
            onDelete = {
                confirmDelete = null
                if (replyingTo?.id == message.id) replyingTo = null
                if (editing?.id == message.id) cancelEdit()
                onDelete(message)
            },
            onDismiss = { confirmDelete = null },
        )
    }
    notSent?.let { failed ->
        NotSentDialog(
            onResend = onResend?.let { resend -> { notSent = null; resend(failed) } },
            onDelete = { notSent = null; onDelete(failed) },
            onDismiss = { notSent = null },
        )
    }
    if (details != null) when (menuDialog) {
        ConversationMenuDialog.Leave -> LeaveGroupDialog(onConfirm = { menuDialog = null; details.leave() }, onDismiss = { menuDialog = null })
        ConversationMenuDialog.Delete -> TrashDialog(onConfirm = { menuDialog = null; details.delete() }, onDismiss = { menuDialog = null })
        ConversationMenuDialog.Block -> if (dmUserId != null) {
            BlockDialog(title, dmUserId, canReport = true, onConfirm = { report ->
                menuDialog = null
                if (report) details.reportSpam(dmUserId) else details.block(dmUserId)
            }, onDismiss = { menuDialog = null })
        }
        null -> Unit
    }
    confirmDeleteMany?.let { picked ->
        DeleteMessageDialog(
            count = picked.size,
            onDelete = {
                confirmDeleteMany = null
                multiSelected = emptyList()
                if (picked.any { it.id == replyingTo?.id }) replyingTo = null
                if (picked.any { it.id == editing?.id }) cancelEdit()
                picked.forEach(onDelete)
            },
            onDismiss = { confirmDeleteMany = null },
        )
    }
    if (details != null) {
        val shared = rememberSharedContent(showDetails || showMediaGrid, messages, details.openShared)
        // Photos and videos open in the viewer; files and audio in the app that handles them.
        fun openMedia(message: MatrixMessage) {
            val attachment = message.attachment ?: return
            if (attachment.kind == AttachmentKind.Image || attachment.kind == AttachmentKind.Video || attachment.kind == AttachmentKind.Sticker) {
                viewing = message
            } else scope.launch {
                try {
                    openMediaExternally(context, loadMedia(attachment.sourceJson, attachment.filename), attachment.mimetype ?: "application/octet-stream")
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    android.widget.Toast.makeText(context, failure.message ?: str(R.string.this_file_couldnt_be_opened), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
        AnimatedVisibility(visible = showDetails, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
            ConversationDetailsScreen(
                title = title,
                isDirect = isDirect,
                avatarUrl = avatarUrl,
                actions = details,
                refreshKey = detailsRefreshKey,
                muted = muted,
                shared = shared,
                loadMedia = loadMedia,
                onCall = { video -> showDetails = false; onCall(video) },
                callsReach = callsReach,
                onSearch = {
                    showDetails = false
                    searching = true
                },
                onStarred = if (loadStarred != null) ({ showStarred = true }) else null,
                starredCount = starredIds.size,
                onPinned = if (pins?.pinned?.messages.isNullOrEmpty()) null else ({ showPinned = true }),
                pinnedCount = pins?.pinned?.messages.orEmpty().size,
                onMedia = { showMediaGrid = true },
                onOpenMedia = { message -> openMedia(message) },
                onBack = { showDetails = false },
                addPeople = addPeople,
                onAddPeopleShown = { addPeople = false },
                settings = chatSettings,
                canTranslate = phoneTranslations != null,
                onChatTheme = { choosingTheme = true },
            )
        }
        AnimatedVisibility(visible = showMediaGrid, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
            SharedContentScreen(
                shared = shared,
                nameOf = { message -> if (message.own) str(R.string.you) else message.senderName ?: if (isDirect) title else message.sender },
                loadMedia = loadMedia,
                onOpen = { message -> openMedia(message) },
                onShowInConversation = { message -> showMediaGrid = false; showDetails = false; jumpTo(message.id) },
                onBack = { showMediaGrid = false },
            )
        }
    }
    if (threads != null) {
        AnimatedVisibility(visible = showThreads, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
            ThreadsScreen(threads, onOpen = { root -> showThreads = false; threads.open(root) }, onBack = { showThreads = false })
        }
    }
    if (pins != null) {
        AnimatedVisibility(visible = showPinned, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
            PinnedMessagesScreen(
                title = title,
                isDirect = isDirect,
                pins = pins,
                onOpen = { eventId ->
                    showPinned = false
                    showDetails = false
                    jumpTo(eventId)
                },
                onBack = { showPinned = false },
            )
        }
    }
    if (loadStarred != null) {
        AnimatedVisibility(visible = showStarred, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
            StarredMessagesScreen(
                title = title,
                isDirect = isDirect,
                starredIds = starredIds,
                load = loadStarred,
                onOpen = { eventId ->
                    showStarred = false
                    showDetails = false
                    jumpTo(eventId)
                },
                onUnstar = { eventId -> onToggleStar?.invoke(eventId, false) },
                onBack = { showStarred = false },
            )
        }
    }
    readAloud?.question?.let { asked -> OnlineVoiceDialog(asked.engine, onAnswer = readAloud::answer) }
    AnimatedVisibility(visible = choosingTheme && details != null, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
        if (details != null) ChatThemeScreen(
            current = ChatLook.of(chatSettings),
            photos = details.wallpaperPhotos,
            onApply = { look -> choosingTheme = false; details.setTheme(look) },
            onBack = { choosingTheme = false },
        )
    }
    if (sharingLocation && onSendLocation != null) {
        ShareLocationSheet(
            find = { currentLocation(context) },
            onSend = { place -> sharingLocation = false; onSendLocation(place) },
            onDismiss = { sharingLocation = false },
            onShareLive = live?.onShare?.takeIf { sharingLive }?.let { share -> { place, duration -> sharingLocation = false; share(place, duration) } },
            me = live?.me ?: OwnProfile(null, null),
        )
    }
    if (liveMap && live != null) {
        LiveLocationSheet(
            live,
            onShareBack = if (live.onShare == null) null else ({ liveMap = false; askWhere(live = true) }),
            onDismiss = { liveMap = false },
        )
    }
    pollOpen?.let { (id, tap) ->
        val message = messages.firstOrNull { it.id == id }
        if (message?.poll == null) pollOpen = null else {
            val names = remember(messages) { messages.filter { it.senderName != null && it.relayedFrom == null }.associate { it.sender to senderLabel(it) } }
            PollDialogs(
                message, tap, ownUserId,
                nameOf = { user -> names[user] ?: if (user == dmUserId) title else user.removePrefix("@").substringBefore(':') },
                onEnd = { pollOpen = null; polls?.end?.invoke(id) },
                onDismiss = { pollOpen = null },
            )
        }
    }
    polls?.create?.let { create -> AnimatedVisibility(visible = creatingPoll, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
        CreatePollScreen(create = create, onClose = { creatingPoll = false })
    } }
    reactionsFor?.let { id ->
        val reacted = messages.firstOrNull { it.id == id }
        if (reacted == null) reactionsFor = null else {
            val names = remember(messages) { messages.filter { it.senderName != null && it.relayedFrom == null }.associate { it.sender to senderLabel(it) } }
            ReactionsSheet(
                message = reacted,
                ownUserId = ownUserId,
                nameOf = { user -> names[user] ?: if (user == dmUserId) title else user.removePrefix("@").substringBefore(':') },
                onRemove = { emoji -> react(id, emoji) },
                onDismiss = { reactionsFor = null },
            )
        }
    }
    if (details != null) person?.let { shown ->
        PersonPopup(shown, onMessage = { person = null; details.message(shown.userId) }, onBlock = { blocking = shown }, onDismiss = { person = null })
    }
    if (details != null) blocking?.let { target ->
        BlockDialog(target.name, target.userId, canReport = isDirect, onConfirm = { report ->
            blocking = null
            person = null
            if (report) details.reportSpam(target.userId) else details.block(target.userId)
        }, onDismiss = { blocking = null })
    }
    infoFor?.let { message ->
        val index = messages.indexOfFirst { it.id == message.id }
        MessageInfoDialog(
            message = messages.getOrNull(index) ?: message,
            readers = remember(messages, index) { readersFrom(messages, index) },
            isDirect = isDirect,
            encrypted = encrypted,
            onDismiss = { infoFor = null },
        )
    }
    viewingOnce?.let { message ->
        val media = message.viewOnce ?: return@let
        fun close() {
            viewingOnce = null
            bridge?.viewed?.invoke(message)
        }
        MediaViewer(
            attachment = media.attachment,
            senderName = message.senderName ?: if (isDirect) title else message.sender,
            timestampMillis = message.timestampMillis,
            loadMedia = loadMedia,
            onDismiss = ::close,
            once = true,
            closesAfterMillis = media.limit.millis,
        )
    }
    viewing?.let { message ->
        val attachment = message.attachment
        if (attachment != null) {
            MediaViewer(
                attachment = attachment,
                senderName = if (message.own) str(R.string.you) else message.senderName ?: if (isDirect) title else message.sender,
                timestampMillis = message.timestampMillis,
                loadMedia = loadMedia,
                onDismiss = { viewing = null },
                onShowInConversation = if (showDetails || showMediaGrid) ({ viewing = null; showMediaGrid = false; showDetails = false; jumpTo(message.id) }) else null,
            )
        }
    }
    editingPhoto?.let { photo ->
        PhotoEditor(
            photo,
            newDir = { context.cacheDir.resolve("composer/${java.util.UUID.randomUUID()}") },
            onDone = { edited ->
                val index = attachments.indexOf(photo)
                if (index >= 0) attachments.add(index, edited)
                unstage(photo)
                editingPhoto = null
            },
            onDismiss = { editingPhoto = null },
        )
    }
    remindOf?.let { message ->
        ScheduleSendSheet(
            title = str(R.string.remind_me),
            confirm = str(R.string.set),
            onPick = { at ->
                remindOf = null
                onRemind?.invoke(message, at)
                composerHint = str(R.string.reminder_set_for, scheduleLabel(context, at))
            },
            onDismiss = { remindOf = null },
        )
    }
    if (showSchedulePicker) {
        ScheduleSendSheet(onPick = ::scheduleDraft, onDismiss = { showSchedulePicker = false })
    }
    scheduledSheetFor?.let { pending ->
        ScheduledMessageSheet(
            message = pending,
            onAction = { action ->
                scheduledSheetFor = null
                if (updatingScheduled?.id == pending.id) cancelUpdateScheduled()
                onScheduledAction(pending, action)
            },
            onUpdate = { startUpdateScheduled(pending) },
            onDismiss = { scheduledSheetFor = null },
        )
    }
    reactionPickerFor?.let { eventId ->
        ModalBottomSheet(onDismissRequest = { reactionPickerFor = null }) {
            val pick = { emoji: String ->
                reactionPickerFor = null
                react(eventId, emoji)
            }
            val allowed = features?.allowedReactions
            if (allowed != null) AllowedReactions(allowed, pick, Modifier.fillMaxWidth().heightIn(max = 420.dp))
            else EmojiPickerPanel(onEmoji = pick, modifier = Modifier.fillMaxWidth().height(420.dp))
        }
    }
}

/** Width taken by the sender's picture beside bubbles in a group. */
private val GROUP_AVATAR_INDENT = 40.dp

/** Width taken by the check circles while several messages are being picked. */
private val SELECTION_WIDTH = 52.dp

/** Under the composer in place of the keyboard: the attachment shortcuts, or the emoji panel on one of its tabs. */
private enum class ComposerPane(val tab: ComposerTab = ComposerTab.Emoji) { Attachments, Emoji, Gifs(ComposerTab.Gifs), Stickers(ComposerTab.Stickers) }

private enum class ConversationMenuDialog { Delete, Leave, Block }

/** [text] without its last character as the user sees it: an emoji sequence goes as a whole. */
internal fun dropLastGrapheme(text: String): String {
    val breaks = android.icu.text.BreakIterator.getCharacterInstance().apply { setText(text) }
    breaks.last()
    val previous = breaks.previous()
    return if (previous == android.icu.text.BreakIterator.DONE) "" else text.substring(0, previous)
}

/** Messages' circle beside every message while several are being picked. */
@Composable
private fun SelectionCheck(picked: Boolean, onToggle: () -> Unit) {
    Box(
        Modifier.padding(start = 4.dp).size(48.dp)
            .toggleable(value = picked, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = { onToggle() })
            .semantics { contentDescription = str(R.string.select_message) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (picked) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * One message in the timeline: swipe-to-reply wrapper, selection highlight, the bubble for its kind (deleted,
 * undecryptable, media, text with quote/links/preview).
 */
@Composable
private fun MessageItem(
    message: MatrixMessage,
    isFirstInGroup: Boolean,
    isLastInGroup: Boolean,
    selected: Boolean,
    highlighted: Boolean,
    swipeEnabled: Boolean,
    query: String,
    loadMedia: MediaLoader,
    playback: VoicePlayback,
    transcripts: Transcripts?,
    translations: Translations?,
    /** Offers to translate under the message, not only on a long press. */
    offerTranslation: Boolean,
    loadLinkPreview: (suspend (String) -> LinkPreview?)?,
    /** Where a bridge brought it from. */
    network: String?,
    /** Shows media that can't be opened as often as one likes. */
    openOnce: (suspend (MatrixMessage) -> Unit)?,
    /** Has the bridge fetch media it left on its network. */
    fetchMedia: (suspend (MatrixMessage) -> Unit)?,
    decryptionActionLabel: String?,
    onDecryptionAction: () -> Unit,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onReply: () -> Unit,
    onQuote: (String) -> Unit,
    onOpenLive: (() -> Unit)?,
    me: OwnProfile,
    ownUserId: String?,
    onPoll: ((PollTap) -> Unit)?,
    onOpenVisual: () -> Unit,
    /** Non-null while selected: receives the on-screen bounds of the bubble's pieces. */
    reportBounds: ((List<Rect>) -> Unit)?,
    /** The width of the (lowest) bubble, for the star on its corner. */
    onBubbleWidth: (androidx.compose.ui.unit.Dp) -> Unit,
    features: RoomFeatures? = null,
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val actions = actionsFor(message, features)
    val parts = remember { mutableStateMapOf<Int, Rect>() }
    // While selected, report where each piece of the bubble is on screen, for the long-press overlay.
    fun Modifier.part(key: Int): Modifier = if (reportBounds == null) this else onGloballyPositioned {
        parts[key] = it.screenBounds()
        reportBounds(parts.values.toList())
    }
    val shape = bubbleShape(message.own, isFirstInGroup, isLastInGroup)
    val replyEnabled = swipeEnabled && actions.reply
    // TalkBack can't swipe a bubble: Reply is also a custom action on it (long-press opens the full action bar).
    val a11yActions = if (replyEnabled) {
        Modifier.semantics { customActions = listOf(CustomAccessibilityAction(str(R.string.reply)) { onReply(); true }) }
    } else Modifier
    SwipeToReply(enabled = replyEnabled, onReply = onReply) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(if (highlighted) colors.primary.copy(alpha = 0.12f) else Color.Transparent),
        ) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = if (message.own) Alignment.End else Alignment.Start) {
                val attachment = message.attachment
                val decryptionFailure = message.decryptionFailure
                when {
                    message.deleted -> Box(Modifier.combinedClickableCompat(onTap, onLongPress).part(0)) {
                        DeletedBubble(isFromMe = message.own, shape = shape, isLastInGroup = isLastInGroup)
                    }
                    decryptionFailure != null -> Box(Modifier.part(0)) { UndecryptableBubble(
                        failure = decryptionFailure,
                        isFromMe = message.own,
                        shape = shape,
                        isLastInGroup = isLastInGroup,
                        actionLabel = decryptionActionLabel?.takeIf { decryptionFailure.fixableOnThisDevice },
                        onAction = onDecryptionAction,
                    ) }
                    else -> {
                        if (attachment != null) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp),
                                contentAlignment = if (message.own) Alignment.CenterEnd else Alignment.CenterStart,
                            ) {
                                Box(Modifier.part(1).onSizeChanged { if (message.text.isBlank()) onBubbleWidth(with(density) { it.width.toDp() }) }) { AttachmentBubble(
                                    messageId = message.id,
                                    attachment = attachment,
                                    isFromMe = message.own,
                                    shape = shape,
                                    loadMedia = loadMedia,
                                    playback = playback,
                                    transcripts = transcripts,
                                    onLongPress = onLongPress,
                                    onOpenVisual = onOpenVisual.takeIf { attachment.kind == AttachmentKind.Image || attachment.kind == AttachmentKind.Video || attachment.kind == AttachmentKind.Sticker },
                                    modifier = a11yActions,
                                    transcript = message.transcript,
                                ) }
                            }
                        }
                        val once = message.viewOnce
                        if (once != null) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                ViewOnceBubble(
                                    message, once, network, openOnce, shape, onTap, onLongPress,
                                    Modifier.part(1).onSizeChanged { if (message.text.isBlank()) onBubbleWidth(with(density) { it.width.toDp() }) }.then(a11yActions),
                                )
                            }
                        }
                        val location = message.location
                        if (message.poll != null || message.unshown != null) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp),
                                contentAlignment = if (message.own) Alignment.CenterEnd else Alignment.CenterStart,
                            ) {
                                val bubble = Modifier.part(1).onSizeChanged { onBubbleWidth(with(density) { it.width.toDp() }) }.then(a11yActions)
                                if (message.poll != null) PollBubble(message.poll, ownUserId, message.own, shape, onPoll, onTap, onLongPress, bubble)
                                else UnshownBubble(message.unshown.orEmpty(), message.text, shape, onTap, onLongPress, bubble)
                            }
                        } else if (location != null || message.live != null) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp),
                                contentAlignment = if (message.own) Alignment.CenterEnd else Alignment.CenterStart,
                            ) {
                                LocationBubble(
                                    location, message.own, shape, onLongPress,
                                    Modifier.part(1).onSizeChanged { onBubbleWidth(with(density) { it.width.toDp() }) }.then(a11yActions),
                                    live = message.live,
                                    senderName = message.senderName.takeUnless { message.own },
                                    onOpenLive = onOpenLive,
                                    me = me,
                                )
                            }
                        } else if ((attachment == null && once == null) || message.text.isNotBlank()) {
                            // A search looks through, and marks, what was written.
                            val translated = translations?.shown(message)?.takeIf { query.isBlank() }
                            MessageBubble(
                                text = translated ?: message.text,
                                spans = if (translated == null) message.spans else emptyList(),
                                sentLinks = if (translated == null) message.links else emptyList(),
                                isFromMe = message.own,
                                isFirstInGroup = isFirstInGroup,
                                isLastInGroup = isLastInGroup,
                                onClick = onTap,
                                onLongPress = onLongPress,
                                replyTo = message.replyTo,
                                onQuoteClick = onQuote,
                                query = query,
                                loadLinkPreview = loadLinkPreview,
                                sentPreviews = message.sentPreviews,
                                loadMedia = loadMedia,
                                faded = message.status == DeliveryStatus.Failed,
                                mentions = message.mentions,
                                bubbleModifier = Modifier.part(2).onSizeChanged { onBubbleWidth(with(density) { it.width.toDp() }) }.then(a11yActions),
                            )
                            if (translations != null && !message.own) TranslationPart(translations, message, offerTranslation)
                        }
                        if (message.unfetched != null && fetchMedia != null) UnfetchedMediaPart(message, message.unfetched, fetchMedia)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit, onLongClick: () -> Unit): Modifier =
    combinedClickable(onClickLabel = str(R.string.show_time), onClick = onClick, onLongClickLabel = str(R.string.select_message), onLongClick = onLongClick)

private fun dayHeaderLabel(context: android.content.Context, timestampMillis: Long): String {
    // Messages: time only for today, otherwise "Tuesday, Oct 6 • 4:46 PM".
    val time = DateUtils.formatDateTime(context, timestampMillis, DateUtils.FORMAT_SHOW_TIME)
    if (DateUtils.isToday(timestampMillis)) return time
    val day = DateUtils.formatDateTime(
        context,
        timestampMillis,
        DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH,
    )
    return "$day • $time"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(
    text: String,
    isFromMe: Boolean,
    isFirstInGroup: Boolean,
    isLastInGroup: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    /** The message this one replies to, shown as a quote that [onQuoteClick] jumps to. */
    replyTo: ReplyQuote? = null,
    onQuoteClick: (eventId: String) -> Unit = {},
    /** In-conversation search query to highlight. */
    query: String = "",
    loadLinkPreview: (suspend (String) -> LinkPreview?)? = null,
    /** The previews the message was sent with; null when it says nothing about them, and they are looked up. */
    sentPreviews: List<SentLinkPreview>? = null,
    loadMedia: MediaLoader? = null,
    /** Not sent: Messages greys the text of a failed message. */
    faded: Boolean = false,
    /** Names in [text] that mention someone, in bold. */
    mentions: List<String> = emptyList(),
    /** How parts of [text] look. */
    spans: List<TextSpan> = emptyList(),
    /** Links the message was sent with, besides the addresses in its [text]. */
    sentLinks: List<TextLink> = emptyList(),
    /** Applied to the bubble surface itself (not the full-width row). */
    bubbleModifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val content = (if (isFromMe) colors.onPrimaryContainer else colors.onSurface).let { if (faded) it.copy(alpha = 0.7f) else it }
    val links = remember(text, sentLinks) { mergeLinks(sentLinks, findLinks(text)) }
    // Messages marks matches in yellow, whatever the chat's colours.
    val highlight = if (colors.surface.luminance() < 0.5f) Color(0xFF6B5300) else Color(0xFFFDE68A)
    val annotated = remember(text, links, query, content, highlight, mentions, spans) {
        messageText(text, links, query, linkColor = content, highlight = highlight, mentions = mentions, spans = spans)
    }
    val jumbo = remember(text) { jumboEmoji(text) }
    if (jumbo > 0 && replyTo == null) {
        // Messages: one to three emoji on their own are drawn large, without a bubble.
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp),
            contentAlignment = if (isFromMe) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Text(
                text.trim(),
                fontSize = if (jumbo == 1) 56.sp else 44.sp,
                lineHeight = if (jumbo == 1) 68.sp else 54.sp,
                modifier = bubbleModifier.graphicsLayer { alpha = if (faded) 0.6f else 1f }.clip(RoundedCornerShape(20.dp))
                    .combinedClickable(onClickLabel = str(R.string.show_time), onClick = onClick, onLongClickLabel = str(R.string.select_message), onLongClick = onLongPress)
                    .padding(horizontal = 8.dp),
            )
        }
        return
    }
    val previewUrl = links.firstOrNull { it.url.startsWith("http://") || it.url.startsWith("https://") }?.url
    val sent = sentPreviews?.firstOrNull()
    val preview by produceState<LinkPreview?>(null, previewUrl, loadLinkPreview, sentPreviews) {
        value = when {
            // Off in the settings: then none of any kind.
            loadLinkPreview == null -> null
            sent != null -> {
                // The site under it is the link's own; the sender could have written anything there.
                val card = LinkPreview(sent.url, sent.title, sent.description, siteName = null, image = null)
                value = card
                val image = sent.imageSource?.let { source -> loadMedia?.let { load -> runCatching { load(source, "link-preview") }.getOrNull() } }
                card.copy(image = image)
            }
            sentPreviews != null || previewUrl == null -> null
            else -> runCatching { loadLinkPreview(previewUrl) }.getOrNull()
        }
    }
    Box(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp),
        contentAlignment = if (isFromMe) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Surface(
            shape = bubbleShape(isFromMe, isFirstInGroup, isLastInGroup),
            // Messages uses tonal blue for sent bubbles, not a saturated primary fill.
            color = if (isFromMe) colors.primaryContainer else colors.surfaceContainer,
            contentColor = content,
            // Tap reveals the message's time/status (as in Messages); long-press selects it for actions.
            // Clipped before the click, so that the pressed state has the bubble's shape.
            modifier = bubbleModifier.widthIn(max = 280.dp).clip(bubbleShape(isFromMe, isFirstInGroup, isLastInGroup))
                .combinedClickable(onClickLabel = str(R.string.show_time), onClick = onClick, onLongClickLabel = str(R.string.select_message), onLongClick = onLongPress),
        ) {
            Column(Modifier.padding(horizontal = if (replyTo != null || preview != null) 6.dp else 0.dp, vertical = if (replyTo != null || preview != null) 6.dp else 0.dp)) {
                if (replyTo != null) {
                    ReplyQuoteBlock(quote = replyTo, isFromMe = isFromMe, onClick = { onQuoteClick(replyTo.eventId) }, onLongClick = onLongPress)
                }
                Text(
                    text = annotated,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(
                        horizontal = if (replyTo != null || preview != null) 10.dp else 16.dp,
                        vertical = if (replyTo != null || preview != null) 6.dp else 8.dp,
                    ),
                )
                preview?.let { LinkPreviewCard(it, isFromMe) }
            }
        }
    }
}

/** Messages' round "jump to newest" button with a badge for the messages that arrived while scrolled up. */
@Composable
private fun JumpToNewestButton(visible: Boolean, newCount: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = scaleIn(SendMotion.spatialFast(), initialScale = 0.6f) + fadeIn(SendMotion.effectsFast()),
        exit = scaleOut(SendMotion.spatialFast(), targetScale = 0.6f) + fadeOut(SendMotion.effectsFast()),
    ) {
        val label = when (newCount) {
            0 -> str(R.string.jump_to_newest_message)
            else -> plural(R.plurals.new_messages_jump_to_newest, newCount)
        }
        BadgedBox(
            badge = {
                if (newCount > 0) {
                    Badge(containerColor = colors.primary, contentColor = colors.onPrimary) {
                        Text(if (newCount > 99) "99+" else newCount.toString())
                    }
                }
            },
        ) {
            FilledTonalIconButton(
                onClick = onClick,
                modifier = Modifier.size(48.dp).semantics { contentDescription = label },
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = colors.surfaceContainerHighest,
                    contentColor = colors.onSurface,
                ),
            ) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null)
            }
        }
    }
}

/**
 * Messages' composer tray: the photos, videos and files picked for the next message as 72dp tiles, each with a
 * remove button; Send sends them (then the text), long-press Send schedules them together.
 */
@Composable
internal fun ComposerAttachmentTray(
    attachments: List<SharedFile>,
    onRemove: (SharedFile) -> Unit,
    modifier: Modifier = Modifier,
    /** Opens a photo for editing before it is sent. */
    onEdit: ((SharedFile) -> Unit)? = null,
) {
    LazyRow(modifier.fillMaxWidth().testTag(COMPOSER_TRAY_TAG), horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
        items(attachments, key = { it.file.absolutePath }) { shared ->
            Box(Modifier.size(72.dp)) {
                val editable = onEdit != null && canEditPhoto(shared.mimeType)
                StagedFileTile(
                    shared,
                    Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp))
                        .then(if (editable) Modifier.clickable(onClickLabel = str(R.string.edit_photo)) { onEdit?.invoke(shared) } else Modifier),
                )
                androidx.compose.material3.FilledTonalIconButton(
                    onClick = { onRemove(shared) },
                    modifier = Modifier.align(Alignment.TopEnd).size(24.dp),
                ) { Icon(Icons.Filled.Close, contentDescription = str(R.string.remove, shared.name), modifier = Modifier.size(16.dp)) }
            }
        }
    }
}

/** Over the message box where messages aren't end-to-end encrypted. */
@Composable
private fun NotEncryptedLine() {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.LockOpen, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text(str(R.string.not_encrypted_servers_can_read_what_you), color = color, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 6.dp))
    }
}

/** The one photo or video waiting that [text] is a caption for; null when there are more, or something else. */
internal fun captionedPhoto(attachments: List<SharedFile>, text: String): SharedFile? =
    attachments.singleOrNull()?.takeIf { text.isNotBlank() && (it.mimeType.startsWith("image/") || it.mimeType.startsWith("video/")) }

internal const val SENDER_AVATAR_TAG = "sender-avatar"
internal const val HEADER_AVATAR_TAG = "header-avatar"
internal const val COMPOSER_TRAY_TAG = "composer-attachments"
