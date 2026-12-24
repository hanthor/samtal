package dev.send.matrix.calls

import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material3.TextButton
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.automirrored.filled.StopScreenShare
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.key
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.send.matrix.Avatar
import dev.send.matrix.CallSound
import dev.send.matrix.CallSoundKind
import dev.send.matrix.CallTheme
import dev.send.matrix.OnBack
import dev.send.matrix.R
import dev.send.matrix.SendMotion
import dev.send.matrix.plural
import dev.send.matrix.sinceBoot
import dev.send.matrix.str
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class CallScreenActions(
    val onMute: (Boolean) -> Unit = {},
    val onCamera: (Boolean) -> Unit = {},
    val onSwitchCamera: () -> Unit = {},
    val onAudioDevice: (CallSound) -> Unit = {},
    val onShareScreen: (Boolean) -> Unit = {},
    val onHangUp: () -> Unit = {},
    val onMinimize: () -> Unit = {},
    val onReaction: (String) -> Unit = {},
    val onRaiseHand: (Boolean) -> Unit = {},
    /** Opens the conversation beside the running call. */
    val onMessages: () -> Unit = {},
    val onVerify: () -> Unit = {},
    /** Leaves a voice or video message in place of the call nobody answers. */
    val onLeaveMessage: () -> Unit = {},
)

/** An emoji somebody sent into the call, on its way up the screen. */
internal data class FlyingReaction(val id: Long, val emoji: String, val name: String)

internal val EndCallRed = Color(0xFFD93025)
/** Off switches are pink in Meet, so a muted microphone can't be missed. */
private val OffPink = Color(0xFFF2B8B5)
private val OffInk = Color(0xFF601410)
private const val CONTROLS_SHOWN_MS = 5_000L
private const val FLYING_MS = 3_500

/**
 * A call laid out as Google Meet's: always dark, with who it is in a pill at the top, the sound beside it, and one
 * slim toolbar at the bottom (camera, microphone, reactions, more, hang up). Voice: the other person in the middle.
 * Video: their picture fills the screen, your own floats in a corner (drag it to another), and the controls leave
 * after a few seconds until the screen is tapped. [video] draws a tile's live picture (tile, modifier, whether to
 * fill by cropping).
 */
@Composable
internal fun CallScreen(
    state: CallScreenState,
    actions: CallScreenActions,
    video: @Composable (CallTile, Modifier, Boolean) -> Unit,
    pictureInPicture: Boolean = false,
    flying: List<FlyingReaction> = emptyList(),
    onLanded: (FlyingReaction) -> Unit = {},
    now: () -> Long = ::sinceBoot,
) {
    if (pictureInPicture) {
        CallThumbnail(state, video)
        return
    }
    OnBack(onBack = actions.onMinimize)
    CallTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
            Box {
                CallStage(state, actions, video, now)
                for (reaction in flying) key(reaction.id) { FlyingEmoji(reaction) { onLanded(reaction) } }
            }
        }
    }
}

@Composable
private fun CallStage(
    state: CallScreenState,
    actions: CallScreenActions,
    video: @Composable (CallTile, Modifier, Boolean) -> Unit,
    now: () -> Long,
) {
    val watching = state.showsVideo && !state.ended
    val phone = state.phoneCall
    val settled = state.phase == CallPhase.Connected || state.phase == CallPhase.Reconnecting
    var shown by remember { mutableStateOf(true) }
    var more by remember { mutableStateOf(false) }
    var reacting by remember { mutableStateOf(false) }
    var touches by remember { mutableIntStateOf(0) }
    // With nothing to look at, or nobody there yet, the controls stay.
    val leaving = watching && state.phase == CallPhase.Connected && !more && !reacting
    val controls = shown || !leaving
    LaunchedEffect(shown, touches, leaving) {
        if (!leaving) shown = true
        else if (shown) {
            delay(CONTROLS_SHOWN_MS)
            shown = false
        }
    }
    Box(
        Modifier.fillMaxSize().then(
            if (leaving) Modifier.clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = if (controls) str(R.string.hide_controls) else str(R.string.show_controls)) { shown = !shown }
            else Modifier,
        ).pointerInput(Unit) {
            // A mouse has no taps to spare: moving it brings the controls, and keeps them.
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Move && event.changes.all { it.type == PointerType.Mouse && !it.pressed }) {
                        shown = true
                        touches++
                    }
                }
            }
        },
    ) {
        val self = state.self
        // Alone on the call, your own camera is the picture.
        val alone = state.others.isEmpty()
        val several = state.others.size > 1
        AnimatedContent(
            targetState = watching,
            transitionSpec = { fadeIn(SendMotion.effectsDefault()) togetherWith fadeOut(SendMotion.effectsDefault()) },
            label = "voice or video",
        ) { pictures ->
            // Several pictures share the space between the bars, yours among them; one gets the whole screen.
            if (pictures && several) {
                val top by animateDpAsState(if (controls) 72.dp else 0.dp, SendMotion.spatialDefault(), label = "top")
                val bottom by animateDpAsState(if (controls) 104.dp else 0.dp, SendMotion.spatialDefault(), label = "bottom")
                Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(start = 8.dp, end = 8.dp, top = top.coerceAtLeast(0.dp), bottom = bottom.coerceAtLeast(0.dp))) {
                    CallGrid(state.others + listOfNotNull(self), video)
                }
            } else if (pictures) CallGrid(if (alone) listOfNotNull(self) else state.others, video)
            else SpokenCall(state, settled, now, phone)
        }
        if (!phone && settled && !alone && self != null && !(watching && several)) {
            FloatingSelf(self, video, bottomReserved = if (controls) 96.dp else 0.dp, onSwitchCamera = actions.onSwitchCamera.takeIf { state.canSwitchCamera && state.cameraOn })
        }
        AnimatedVisibility(
            visible = controls,
            enter = fadeIn(SendMotion.effectsDefault()) + slideInVertically(SendMotion.spatialDefault()) { -it / 2 },
            exit = fadeOut(SendMotion.effectsDefault()) + slideOutVertically(SendMotion.spatialDefault()) { -it / 2 },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .then(if (watching) Modifier.background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent))) else Modifier)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CallRoundButton(Icons.AutoMirrored.Filled.ArrowBack, str(R.string.minimize_call), actions.onMinimize)
                Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    // Until the call stands, the name and what it is doing are large in the middle instead.
                    androidx.compose.animation.AnimatedVisibility(
                        !phone && (settled || watching),
                        enter = fadeIn(SendMotion.effectsDefault()) + scaleIn(SendMotion.spatialDefault(), initialScale = 0.9f),
                        exit = fadeOut(SendMotion.effectsDefault()),
                    ) { CallPill(state, now) }
                }
                if (phone) {
                    // Sound has its own large button below; the rest of the toolbar is up here.
                    if (settled && !state.ended && state.reactions.isNotEmpty()) {
                        CallRoundButton(Icons.Outlined.AddReaction, str(R.string.reactions), { reacting = !reacting }, on = reacting, state = if (reacting) str(R.string.shown) else str(R.string.hidden))
                        Spacer(Modifier.width(8.dp))
                    }
                    CallRoundButton(Icons.Filled.MoreVert, str(R.string.more_options), { reacting = false; more = true }, enabled = !state.ended)
                } else {
                    if (state.choosesSound) AudioButton(state, onSelect = { touches++; actions.onAudioDevice(it) })
                }
            }
        }
        AnimatedVisibility(
            visible = controls,
            enter = fadeIn(SendMotion.effectsDefault()) + slideInVertically(SendMotion.spatialDefault()) { it / 2 },
            exit = fadeOut(SendMotion.effectsDefault()) + slideOutVertically(SendMotion.spatialDefault()) { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AnimatedVisibility(
                    reacting && settled,
                    enter = fadeIn(SendMotion.effectsDefault()) + slideInVertically(SendMotion.spatialDefault()) { it / 2 },
                    exit = fadeOut(SendMotion.effectsDefault()) + slideOutVertically(SendMotion.spatialDefault()) { it / 2 },
                ) { ReactionStrip(state.reactions, actions.onReaction) }
                AnimatedVisibility(
                    state.offersMessage,
                    enter = fadeIn(SendMotion.effectsDefault()) + slideInVertically(SendMotion.spatialDefault()) { it / 2 },
                    exit = fadeOut(SendMotion.effectsDefault()),
                ) {
                    FilledTonalButton(actions.onLeaveMessage, Modifier.heightIn(min = 48.dp)) {
                        Icon(if (state.video) Icons.Filled.Videocam else Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (state.video) str(R.string.leave_a_video_message) else str(R.string.leave_a_voice_message))
                    }
                }
                if (phone) PhoneControls(state, actions)
                else CallToolbar(state, actions, reacting && settled, onReact = { reacting = !reacting }, onMore = { reacting = false; more = true }, onTouched = { touches++ })
            }
        }
        if (!state.ended) Column(
            Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(start = 16.dp, end = 16.dp, top = 80.dp).widthIn(max = 480.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.deviceUnverified) CallWarning(str(R.string.this_device_isnt_verified), str(R.string.others_cant_hear_or_see_you_until), actions.onVerify)
            if (state.unheard.isNotEmpty()) state.unheard.joinToString().let { names ->
                CallWarning(str(R.string.cant_hear_or_see, names), str(R.string.their_device_isnt_verified_ask_them), onAction = null)
            }
        }
        MoreSheet(more, state, actions, onClose = { more = false })
    }
}

/** The person in the middle; while the call is being set up (or is over) with their name and what is happening. */
@Composable
private fun SpokenCall(state: CallScreenState, settled: Boolean, now: () -> Long, phone: Boolean) {
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 72.dp, bottom = if (phone) 120.dp else 96.dp), contentAlignment = Alignment.Center) {
        val low = maxHeight < 360.dp
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CallPeople(state, avatar = if (low) 80.dp else 128.dp)
            // A phone call keeps the name and the time in the middle for as long as it lasts.
            if (phone || !settled) {
                Spacer(Modifier.height(if (low) 8.dp else 32.dp))
                CallTitle(state, now)
            }
        }
    }
}

/** Who the call is with, and for how long. */
@Composable
private fun CallPill(state: CallScreenState, now: () -> Long) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.heightIn(min = 48.dp).padding(start = 6.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(state.title, 36.dp, state.avatarUrl)
            Column(Modifier.padding(start = 10.dp, top = 4.dp, bottom = 4.dp)) {
                Text(state.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                CallStatus(state, now, MaterialTheme.typography.labelMedium, MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CallRoundButton(icon: ImageVector, description: String, onClick: () -> Unit, on: Boolean = false, enabled: Boolean = true, state: String? = null) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(if (on) colors.primary else colors.surfaceContainerHigh, SendMotion.effectsFast(), label = "fill")
    val ink by animateColorAsState(if (on) colors.onPrimary else colors.onSurface, SendMotion.effectsFast(), label = "ink")
    val corner by animateDpAsState(if (on) 16.dp else 24.dp, SendMotion.spatialFast(), label = "corner")
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(corner)).background(fill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                if (state != null) stateDescription = state
            },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = ink.copy(alpha = if (enabled) 1f else 0.38f)) }
}

@Composable
private fun CallTitle(state: CallScreenState, now: () -> Long) {
    Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            state.title,
            style = MaterialTheme.typography.headlineLarge,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(8.dp))
        CallStatus(state, now, MaterialTheme.typography.titleMedium, MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** What the call is doing, or how long it has been on. */
@Composable
private fun CallStatus(state: CallScreenState, now: () -> Long, style: androidx.compose.ui.text.TextStyle, color: Color) {
    var elapsed by remember { mutableLongStateOf(0) }
    LaunchedEffect(state.connectedAt, state.phase) {
        val from = state.connectedAt ?: return@LaunchedEffect
        while (state.phase == CallPhase.Connected || state.phase == CallPhase.Reconnecting) {
            elapsed = now() - from
            delay(1_000 - elapsed.mod(1_000L))
        }
    }
    val others = state.others.filter { !it.screenShare }
    val (text, spoken) = when (state.phase) {
        CallPhase.Calling -> str(R.string.calling) to str(R.string.calling_2)
        CallPhase.Connecting -> str(R.string.connecting) to str(R.string.connecting_2)
        CallPhase.Reconnecting -> str(R.string.reconnecting) to str(R.string.reconnecting_2)
        CallPhase.Ended -> (state.failure ?: str(R.string.call_ended)).let { it to it }
        CallPhase.Failed -> (state.failure ?: str(R.string.the_call_couldnt_connect)) to (state.failure ?: str(R.string.the_call_couldnt_connect))
        CallPhase.Connected -> when {
            others.isEmpty() -> (if (state.direct) str(R.string.waiting_for, state.title) else str(R.string.nobody_else_is_here_yet)).let { it to it }
            state.direct -> callTimer(elapsed) to str(R.string.connected)
            else -> plural(R.plurals.people, others.size + 1).let { "${callTimer(elapsed)} · $it" to "${str(R.string.connected)}, $it" }
        }
    }
    Text(
        text,
        style = style.copy(fontFeatureSettings = "tnum"),
        color = color,
        textAlign = TextAlign.Center,
        // The timer isn't read out every second; a change of state is.
        modifier = Modifier.clearAndSetSemantics {
            contentDescription = spoken
            liveRegion = LiveRegionMode.Polite
        },
    )
}

/** Who is on a call without pictures: one person large, or a group's members side by side. */
@Composable
private fun CallPeople(state: CallScreenState, avatar: Dp) {
    val people = state.others.filter { !it.screenShare }
    if (state.direct || people.size <= 1) {
        val person = people.firstOrNull()
        val waiting = state.phase == CallPhase.Calling || state.phase == CallPhase.Connecting
        Box(contentAlignment = Alignment.Center) {
            if (waiting) RingingWaves(avatar)
            SpeakingRing(person?.speaking == true, avatar) { Avatar(state.title, avatar, state.avatarUrl ?: person?.avatarUrl) }
            if (person?.muted == true) MutedBadge(Modifier.align(Alignment.BottomEnd).padding(8.dp))
        }
        return
    }
    val shown = people.take(MAX_TILES)
    Column(verticalArrangement = Arrangement.spacedBy(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val columns = if (shown.size <= 4) 2 else 3
        for (row in shown.chunked(columns)) {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                for (person in row) {
                    Column(Modifier.widthIn(max = 104.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            SpeakingRing(person.speaking, 80.dp) { Avatar(person.name, 80.dp, person.avatarUrl) }
                            if (person.muted) MutedBadge(Modifier.align(Alignment.BottomEnd))
                            if (person.handRaised) HandBadge(Modifier.align(Alignment.TopEnd))
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(person.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (people.size > shown.size) Text(str(R.string.more, people.size - shown.size), style = MaterialTheme.typography.labelLarge)
    }
}

/** Two soft circles widening behind the avatar while the other phone rings. */
@Composable
private fun RingingWaves(avatar: Dp) {
    val transition = rememberInfiniteTransition(label = "ringing")
    val color = MaterialTheme.colorScheme.primary
    for (delay in listOf(0, 1_000)) {
        val progress by transition.animateFloat(
            0f, 1f,
            infiniteRepeatable(tween(2_000, easing = LinearEasing), RepeatMode.Restart, StartOffset(delay)),
            label = "wave",
        )
        Box(
            Modifier.size(avatar)
                .graphicsLayer {
                    scaleX = 1f + progress * 0.6f
                    scaleY = scaleX
                    alpha = (1f - progress) * 0.22f
                }
                .background(color, CircleShape),
        )
    }
}

@Composable
private fun SpeakingRing(speaking: Boolean, size: Dp, content: @Composable () -> Unit) {
    val width by animateDpAsState(if (speaking) 4.dp else 0.dp, SendMotion.spatialFast(), label = "speaking")
    Box(
        Modifier.size(size + 16.dp).then(if (width > 0.dp) Modifier.border(width, MaterialTheme.colorScheme.primary, CircleShape) else Modifier),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun MutedBadge(modifier: Modifier = Modifier, size: Dp = 28.dp) {
    Box(
        modifier.size(size).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Filled.MicOff, contentDescription = str(R.string.muted_microphone), tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(size * 0.58f)) }
}

@Composable
private fun HandBadge(modifier: Modifier = Modifier, size: Dp = 28.dp) {
    Box(modifier.size(size).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.PanTool, contentDescription = str(R.string.hand_raised), tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(size * 0.55f))
    }
}

/** Pictures sharing the screen evenly; a shared screen takes the upper part and the people a row below it. */
@Composable
private fun CallGrid(tiles: List<CallTile>, video: @Composable (CallTile, Modifier, Boolean) -> Unit) {
    val shared = tiles.firstOrNull { it.screenShare }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val portrait = maxHeight > maxWidth
        if (shared != null) {
            val people = tiles.filter { it != shared }.take(MAX_TILES)
            Column(Modifier.fillMaxSize()) {
                VideoTile(shared, Modifier.weight(1f).fillMaxWidth(), video)
                if (people.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().height(144.dp)) {
                        for (person in people.take(if (portrait) 3 else 6)) VideoTile(person, Modifier.weight(1f).padding(2.dp).clip(RoundedCornerShape(16.dp)), video)
                    }
                }
            }
            return@BoxWithConstraints
        }
        val shown = tiles.take(MAX_TILES)
        val columns = callGridColumns(shown.size, portrait)
        Column(Modifier.fillMaxSize()) {
            for (row in shown.chunked(columns)) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    for (tile in row) {
                        val several = shown.size > 1
                        VideoTile(
                            tile,
                            Modifier.weight(1f).fillMaxSize().then(if (several) Modifier.padding(2.dp).clip(RoundedCornerShape(20.dp)) else Modifier),
                            video,
                            labelled = several,
                            hidden = (tiles.size - shown.size).takeIf { it > 0 && tile == shown.last() },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoTile(
    tile: CallTile,
    modifier: Modifier,
    video: @Composable (CallTile, Modifier, Boolean) -> Unit,
    labelled: Boolean = true,
    hidden: Int? = null,
) {
    val border by animateDpAsState(if (tile.speaking && labelled) 3.dp else 0.dp, SendMotion.spatialFast(), label = "speaking")
    Box(
        modifier.background(if (tile.hasVideo) Color.Black else Color(0xFF26282E))
            .then(if (border > 0.dp) Modifier.border(border, MaterialTheme.colorScheme.primary, RoundedCornerShape(20.dp)) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (tile.hasVideo) video(tile, Modifier.fillMaxSize(), true)
        else Avatar(tile.name, if (labelled) 72.dp else 144.dp, tile.avatarUrl)
        if (labelled || tile.muted) {
            Row(
                Modifier.align(Alignment.BottomStart).padding(10.dp).background(Color(0x99000000), CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (tile.muted) Icon(Icons.Filled.MicOff, contentDescription = str(R.string.muted_microphone), tint = Color.White, modifier = Modifier.padding(end = 4.dp).size(14.dp))
                if (tile.handRaised) Icon(Icons.Filled.PanTool, contentDescription = str(R.string.hand_raised), tint = Color.White, modifier = Modifier.padding(end = 4.dp).size(14.dp))
                Text(
                    if (tile.screenShare) str(R.string.s_screen, tile.name) else if (tile.local) str(R.string.you) else tile.name,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!tile.reachable) {
            Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                Text(str(R.string.reconnecting), color = Color.White, style = MaterialTheme.typography.labelLarge)
            }
        }
        if (hidden != null) {
            Text(
                "+$hidden",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).background(Color(0x99000000), CircleShape).padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

/** You as the others see you, camera on or off: starts in the lower right corner, and settles in whichever corner it is dragged to. */
@Composable
private fun BoxScope.FloatingSelf(self: CallTile, video: @Composable (CallTile, Modifier, Boolean) -> Unit, bottomReserved: Dp, onSwitchCamera: (() -> Unit)?) {
    BoxWithConstraints(Modifier.matchParentSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp)) {
        val density = LocalDensity.current
        val scope = rememberCoroutineScope()
        val portrait = maxHeight > maxWidth
        val width = if (portrait) 96.dp else 160.dp
        val height = if (portrait) 160.dp else 96.dp
        var right by remember { mutableStateOf(true) }
        var bottom by remember { mutableStateOf(true) }
        fun home(): Offset = with(density) {
            Offset(
                if (right) (maxWidth - width).toPx() else 0f,
                if (bottom) (maxHeight - height - bottomReserved).toPx().coerceAtLeast(0f) else 64.dp.toPx(),
            )
        }
        val position = remember { Animatable(home(), Offset.VectorConverter) }
        LaunchedEffect(right, bottom, bottomReserved, maxWidth, maxHeight) { position.animateTo(home(), SendMotion.spatialDefault()) }
        Box(
            Modifier.offset { IntOffset(position.value.x.roundToInt(), position.value.y.roundToInt()) }
                .size(width, height)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .pointerInput(maxWidth, maxHeight) {
                    detectDragGestures(
                        onDragEnd = {
                            right = position.value.x + size.width / 2 > with(density) { maxWidth.toPx() } / 2
                            bottom = position.value.y + size.height / 2 > with(density) { maxHeight.toPx() } / 2
                            scope.launch { position.animateTo(home(), SendMotion.spatialDefault()) }
                        },
                    ) { change, drag ->
                        change.consume()
                        scope.launch { position.snapTo(position.value + drag) }
                    }
                }
                .semantics { contentDescription = if (self.hasVideo) str(R.string.your_video) else str(R.string.you) },
        ) {
            if (self.hasVideo) video(self, Modifier.fillMaxSize(), true)
            else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Avatar(self.name, 40.dp, self.avatarUrl) }
            if (self.muted) MutedBadge(Modifier.align(Alignment.TopEnd).padding(6.dp), size = 22.dp)
            if (self.handRaised) HandBadge(Modifier.align(Alignment.TopStart).padding(6.dp), size = 22.dp)
            if (onSwitchCamera != null) {
                IconButton(onClick = onSwitchCamera, modifier = Modifier.align(Alignment.BottomEnd)) {
                    Icon(
                        Icons.Filled.Cameraswitch,
                        contentDescription = str(R.string.switch_camera),
                        tint = Color.White,
                        modifier = Modifier.background(Color(0x80000000), CircleShape).padding(6.dp).size(18.dp),
                    )
                }
            }
        }
    }
}

/** Meet's one row of controls, held in a rounded bar at the bottom. */
@Composable
private fun CallToolbar(state: CallScreenState, actions: CallScreenActions, reacting: Boolean, onReact: () -> Unit, onMore: () -> Unit, onTouched: () -> Unit) {
    val live = !state.ended
    Surface(
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(16.dp).widthIn(max = 480.dp).fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            CallSwitch(
                icon = if (state.cameraOn) Icons.Filled.Videocam else Icons.Filled.VideocamOff,
                description = str(R.string.video), on = state.cameraOn, off = !state.cameraOn, enabled = live, modifier = Modifier.weight(1f),
            ) { onTouched(); actions.onCamera(!state.cameraOn) }
            CallSwitch(
                icon = if (state.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                description = str(R.string.mute_microphone), on = state.muted, off = state.muted, enabled = live, modifier = Modifier.weight(1f),
            ) { onTouched(); actions.onMute(!state.muted) }
            CallKey(
                Icons.Outlined.AddReaction, str(R.string.reactions), enabled = live && state.reactions.isNotEmpty(), squared = reacting,
                modifier = Modifier.weight(1f).semantics { stateDescription = if (reacting) str(R.string.shown) else str(R.string.hidden) },
                fill = if (reacting) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                ink = if (reacting) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            ) { onTouched(); onReact() }
            CallKey(Icons.Filled.MoreVert, str(R.string.more_options), enabled = live, modifier = Modifier.width(44.dp)) { onTouched(); onMore() }
            VerticalDivider(Modifier.height(24.dp), color = MaterialTheme.colorScheme.outlineVariant)
            EndCallButton(ended = state.phase == CallPhase.Ended && !state.offersMessage, close = state.ended, onClick = actions.onHangUp, modifier = Modifier.weight(1f))
        }
    }
}

/** Emoji to send into the call, in a rounded bar over the toolbar; it stays for as many as one likes. */
@Composable
private fun ReactionStrip(reactions: List<String>, onReaction: (String) -> Unit) {
    Surface(Modifier.padding(horizontal = 16.dp).widthIn(max = 480.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp)) {
            for (emoji in reactions) {
                Box(
                    Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = str(R.string.send)) { onReaction(emoji) }.semantics { contentDescription = str(R.string.react_with, emoji) },
                    contentAlignment = Alignment.Center,
                ) { Text(emoji, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.clearAndSetSemantics {}) }
            }
        }
    }
}

/** A reaction rising along the left edge with who sent it, as in Meet. */
@Composable
private fun BoxScope.FlyingEmoji(reaction: FlyingReaction, onLanded: () -> Unit) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(FLYING_MS, easing = LinearEasing))
        onLanded()
    }
    // Several at once don't share one path.
    val lane = (reaction.id % 4).toInt() * 28
    Column(
        Modifier.align(Alignment.BottomStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(start = 20.dp + lane.dp, bottom = 112.dp)
            .graphicsLayer {
                translationY = -progress.value * 360.dp.toPx()
                alpha = ((1f - progress.value) * 4f).coerceIn(0f, 1f)
                val size = (progress.value * 12f).coerceIn(0.3f, 1f)
                scaleX = size
                scaleY = size
            }
            .clearAndSetSemantics {
                contentDescription = str(R.string.reacted_with, reaction.name, reaction.emoji)
                liveRegion = LiveRegionMode.Polite
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(reaction.emoji, style = MaterialTheme.typography.displaySmall)
        Text(
            reaction.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/** A switch that turns pink and squares off while what it controls is [off]. */
@Composable
private fun CallSwitch(icon: ImageVector, description: String, on: Boolean, off: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    CallKey(
        icon, description, enabled,
        modifier.semantics { stateDescription = if (on) str(R.string.on_2) else str(R.string.off) },
        fill = if (off) OffPink else MaterialTheme.colorScheme.surfaceContainerHighest,
        ink = if (off) OffInk else MaterialTheme.colorScheme.onSurface,
        squared = off, role = Role.Switch, onClick = onClick,
    )
}

@Composable
private fun CallKey(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    fill: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ink: Color = MaterialTheme.colorScheme.onSurface,
    squared: Boolean = false,
    role: Role = Role.Button,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateDpAsState(if (squared || pressed) 14.dp else 24.dp, SendMotion.spatialFast(), label = "corner")
    val shownFill by animateColorAsState(fill, SendMotion.effectsFast(), label = "fill")
    val shownInk by animateColorAsState(ink, SendMotion.effectsFast(), label = "ink")
    val faded = if (enabled) 1f else 0.38f
    Box(
        modifier.height(48.dp)
            .clip(RoundedCornerShape(corner))
            .background(shownFill.copy(alpha = faded))
            .clickable(interaction, ripple(), enabled = enabled, role = role, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = shownInk.copy(alpha = faded)) }
}

/** What doesn't fit the toolbar, as Meet's sheet of large tiles over the dimmed call. */
@Composable
private fun BoxScope.MoreSheet(visible: Boolean, state: CallScreenState, actions: CallScreenActions, onClose: () -> Unit) {
    OnBack(enabled = visible, onBack = onClose)
    AnimatedVisibility(visible, enter = fadeIn(SendMotion.effectsDefault()), exit = fadeOut(SendMotion.effectsDefault()), modifier = Modifier.matchParentSize()) {
        Box(
            Modifier.fillMaxSize().background(Color(0x99000000))
                .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = str(R.string.close), onClick = onClose),
        )
    }
    AnimatedVisibility(
        visible,
        enter = slideInVertically(SendMotion.spatialDefault()) { it },
        exit = slideOutVertically(SendMotion.spatialDefault()) { it },
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth()
                // Touches on the sheet itself aren't touches beside it.
                .pointerInput(Unit) { detectTapGestures { } }
                .pointerInput(Unit) {
                    var dragged = 0f
                    detectVerticalDragGestures(onDragStart = { dragged = 0f }) { change, amount ->
                        change.consume()
                        dragged += amount
                        if (dragged > 48.dp.toPx()) onClose()
                    }
                },
            shape = RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.padding(vertical = 20.dp).size(32.dp, 4.dp).background(MaterialTheme.colorScheme.outline, CircleShape))
                val speaker = state.audioDevice?.type == CallSoundKind.SPEAKER
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Two people just speak: a hand is for a group, and Element Call shows none in a 1:1 call.
                    if (!state.direct) {
                        MoreTile(Icons.Filled.PanTool, if (state.handRaised) str(R.string.lower_hand) else str(R.string.raise_hand), on = state.handRaised, modifier = Modifier.weight(1f)) { onClose(); actions.onRaiseHand(!state.handRaised) }
                    }
                    MoreTile(Icons.AutoMirrored.Outlined.Chat, str(R.string.in_call_messages), modifier = Modifier.weight(1f)) { onClose(); actions.onMessages() }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.canShareScreen || state.sharingScreen) {
                        MoreTile(
                            if (state.sharingScreen) Icons.AutoMirrored.Filled.StopScreenShare else Icons.AutoMirrored.Filled.ScreenShare,
                            if (state.sharingScreen) str(R.string.stop_sharing) else str(R.string.share_screen), on = state.sharingScreen, modifier = Modifier.weight(1f),
                        ) { onClose(); actions.onShareScreen(!state.sharingScreen) }
                    }
                    // A computer has one camera, and plays where the system says.
                    if (!state.choosesSound) return@Row
                    MoreTile(Icons.Filled.Cameraswitch, str(R.string.switch_camera), enabled = state.canSwitchCamera && state.cameraOn, modifier = Modifier.weight(1f)) { onClose(); actions.onSwitchCamera() }
                    val other = state.audioDevices.firstOrNull { (it.type == CallSoundKind.SPEAKER) != speaker }
                    MoreTile(Icons.AutoMirrored.Filled.VolumeUp, str(R.string.speaker), on = speaker, enabled = other != null, modifier = Modifier.weight(1f)) { other?.let(actions.onAudioDevice) }
                }
            }
        }
    }
}

@Composable
private fun MoreTile(icon: ImageVector, label: String, modifier: Modifier = Modifier, on: Boolean? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(if (on == true) colors.primary else colors.surfaceContainerHighest, SendMotion.effectsFast(), label = "fill")
    val ink = (if (on == true) colors.onPrimary else colors.onSurface).copy(alpha = if (enabled) 1f else 0.38f)
    val corner by animateDpAsState(if (on == true) 20.dp else 32.dp, SendMotion.spatialFast(), label = "corner")
    Column(
        modifier.heightIn(min = 88.dp).clip(RoundedCornerShape(corner)).background(fill)
            .clickable(enabled = enabled, role = if (on != null) Role.Switch else Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { if (on != null) stateDescription = if (on) str(R.string.on_2) else str(R.string.off) }
            .padding(12.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = ink)
        Spacer(Modifier.height(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = ink, textAlign = TextAlign.Center)
    }
}

/** Speaker on or off; with a headset around, a choice of where the call plays. [button] draws the switch itself. */
@Composable
private fun AudioChoice(
    state: CallScreenState,
    onSelect: (CallSound) -> Unit,
    button: @Composable (icon: ImageVector, description: String, spoken: String, on: Boolean, enabled: Boolean, onClick: () -> Unit) -> Unit,
) {
    val devices = state.audioDevices
    val selected = state.audioDevice
    val speaker = devices.firstOrNull { it.type == CallSoundKind.SPEAKER }
    val choice = devices.any { !it.type.isBuiltIn }
    var open by remember { mutableStateOf(false) }
    Box {
        button(
            selected?.type?.takeIf { !it.isBuiltIn }?.icon ?: Icons.AutoMirrored.Filled.VolumeUp,
            if (choice) str(R.string.audio) else str(R.string.speaker),
            if (choice) selected?.label ?: str(R.string.off) else if (selected?.type == CallSoundKind.SPEAKER) str(R.string.on_2) else str(R.string.off),
            selected?.type == CallSoundKind.SPEAKER,
            !state.ended && devices.isNotEmpty(),
        ) {
            when {
                choice -> open = true
                selected?.type == CallSoundKind.SPEAKER -> devices.firstOrNull { it.type != CallSoundKind.SPEAKER }?.let(onSelect)
                speaker != null -> onSelect(speaker)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(24.dp)) {
            for (device in devices) {
                DropdownMenuItem(
                    text = { Text(device.label) },
                    leadingIcon = { Icon(device.type.icon, contentDescription = null) },
                    trailingIcon = if (device.id == selected?.id) ({ Icon(Icons.Filled.Check, contentDescription = str(R.string.is_selected)) }) else null,
                    onClick = {
                        open = false
                        onSelect(device)
                    },
                )
            }
        }
    }
}

@Composable
private fun AudioButton(state: CallScreenState, onSelect: (CallSound) -> Unit) {
    AudioChoice(state, onSelect) { icon, description, spoken, on, enabled, onClick ->
        CallRoundButton(icon, description, onClick, on = on, enabled = enabled, state = spoken)
    }
}

/** A phone's in-call controls: large, named switches in reach of a thumb, and the red button under them. */
@Composable
private fun PhoneControls(state: CallScreenState, actions: CallScreenActions) {
    val live = !state.ended
    val end = @Composable {
        PhoneKey(
            Icons.Filled.CallEnd, if (state.ended) str(R.string.close) else str(R.string.end_call), label = null,
            enabled = !(state.phase == CallPhase.Ended && !state.offersMessage), fill = EndCallRed, ink = Color.White, onClick = actions.onHangUp,
        )
    }
    BoxWithConstraints(
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp, vertical = 16.dp).widthIn(max = 480.dp).fillMaxWidth(),
    ) {
        // On its side the phone has no room for two rows.
        val oneRow = maxHeight < 480.dp
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                PhoneSwitch(if (state.muted) Icons.Filled.MicOff else Icons.Filled.Mic, str(R.string.mute_microphone), str(R.string.mute_microphone), state.muted, live) { actions.onMute(!state.muted) }
                if (state.choosesSound) AudioChoice(state, actions.onAudioDevice) { icon, description, spoken, on, enabled, onClick ->
                    PhoneSwitch(icon, description, str(R.string.speaker), on, enabled, spoken, onClick)
                }
                PhoneSwitch(Icons.Filled.Videocam, str(R.string.video), str(R.string.video), state.cameraOn, live) { actions.onCamera(!state.cameraOn) }
                if (oneRow) end()
            }
            if (!oneRow) end()
        }
    }
}

@Composable
private fun PhoneSwitch(icon: ImageVector, description: String, label: String, on: Boolean, enabled: Boolean, spoken: String? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    PhoneKey(
        icon, description, label, enabled,
        fill = if (on) colors.primary else colors.surfaceContainerHighest,
        ink = if (on) colors.onPrimary else colors.onSurface,
        state = spoken ?: if (on) str(R.string.on_2) else str(R.string.off), role = Role.Switch, onClick = onClick,
    )
}

@Composable
private fun PhoneKey(
    icon: ImageVector,
    description: String,
    label: String?,
    enabled: Boolean,
    fill: Color,
    ink: Color,
    state: String? = null,
    role: Role = Role.Button,
    onClick: () -> Unit,
) {
    val shownFill by animateColorAsState(fill, SendMotion.effectsFast(), label = "fill")
    val shownInk by animateColorAsState(ink, SendMotion.effectsFast(), label = "ink")
    val faded = if (enabled) 1f else 0.38f
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(width = if (label == null) 96.dp else 72.dp, height = 72.dp).clip(CircleShape)
                .background(shownFill.copy(alpha = faded))
                .clickable(enabled = enabled, role = role, onClick = onClick)
                .semantics {
                    contentDescription = description
                    if (state != null) stateDescription = state
                },
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = null, tint = shownInk.copy(alpha = faded), modifier = Modifier.size(32.dp)) }
        // The button says what it is; the word under it is for the eyes.
        if (label != null) Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp).widthIn(max = 104.dp).clearAndSetSemantics {})
    }
}

/** Why somebody can't be heard, and what to do about it: one line, so the call stays in view, with the rest behind a tap. */
@Composable
private fun CallWarning(title: String, body: String, onAction: (() -> Unit)?) {
    var open by remember(title) { mutableStateOf(false) }
    Surface(
        onClick = { open = !open },
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp)) {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = if (open) 3 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (onAction != null) TextButton(onClick = onAction) { Text(str(R.string.verify)) }
                Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, modifier = Modifier.padding(start = 4.dp, end = 8.dp))
            }
            AnimatedVisibility(open) { Text(body, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 8.dp, bottom = 12.dp)) }
        }
    }
}

private val CallSoundKind.label: String
    get() = when (this) {
        CallSoundKind.SPEAKER -> str(R.string.speaker)
        CallSoundKind.EARPIECE -> str(R.string.phone)
        CallSoundKind.BLUETOOTH -> str(R.string.bluetooth)
        else -> str(R.string.headset)
    }

/** A Bluetooth device by its own name; everything else by what it is. */
private val CallSound.label: String
    get() = if (type == CallSoundKind.BLUETOOTH) productName.orEmpty().ifBlank { type.label } else type.label

private val CallSoundKind.icon: ImageVector
    get() = when (this) {
        CallSoundKind.SPEAKER -> Icons.AutoMirrored.Filled.VolumeUp
        CallSoundKind.EARPIECE -> Icons.Filled.PhoneInTalk
        CallSoundKind.BLUETOOTH -> Icons.Filled.Bluetooth
        else -> Icons.Filled.Headset
    }

@Composable
private fun EndCallButton(ended: Boolean, close: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    CallKey(
        Icons.Filled.CallEnd, if (close) str(R.string.close) else str(R.string.end_call), enabled = !ended, modifier = modifier,
        fill = EndCallRed, ink = Color.White, squared = true, onClick = onClick,
    )
}

/** The picture-in-picture window: whoever is speaking or sharing, else the first with a picture. */
@Composable
private fun CallThumbnail(state: CallScreenState, video: @Composable (CallTile, Modifier, Boolean) -> Unit) {
    val tile = state.others.firstOrNull { it.screenShare }
        ?: state.others.firstOrNull { it.hasVideo && it.speaking }
        ?: state.others.firstOrNull { it.hasVideo }
        ?: state.others.firstOrNull()
        ?: state.self
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        when {
            state.ended -> Text(str(R.string.call_ended), color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
            tile != null && tile.hasVideo -> video(tile, Modifier.fillMaxSize(), !tile.screenShare)
            else -> Avatar(tile?.name ?: state.title, 64.dp, tile?.avatarUrl ?: state.avatarUrl)
        }
    }
}
