@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.send.matrix

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.send.matrix.calls.CallPhase
import dev.send.matrix.calls.CallScreen
import dev.send.matrix.calls.CallScreenActions
import dev.send.matrix.calls.CallScreenState
import dev.send.matrix.calls.CallTile
import dev.send.matrix.calls.FlyingReaction
import kotlin.js.Promise
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** resources/calls.js, which start.js loads before this. */
@JsName("samtalCalls")
internal external object CallScript {
    fun start(session: CoreSession, room: String, video: Boolean, direct: Boolean, starts: Boolean, changed: (String) -> Unit, reacted: (String, String) -> Unit): RunningCall
    fun reactions(): Promise<JsArray<JsString>>
    fun canShare(): Boolean
    fun ring(title: String)
    fun stopRinging()
}

internal external interface RunningCall : JsAny {
    fun mute(muted: Boolean): Promise<JsAny?>
    fun camera(on: Boolean): Promise<JsAny?>
    fun share(on: Boolean): Promise<JsAny?>
    fun react(emoji: String)
    fun hand(up: Boolean)
    fun hangUp()
    fun place(member: String, screen: Boolean, own: Boolean, left: Double, top: Double, width: Double, height: Double, corner: Double, fill: Boolean, over: Boolean)
    fun unplace(member: String, screen: Boolean)
}

@Serializable
private class Ring(val room: String, val id: String, val video: Boolean, val over: Boolean)

@Serializable
internal class Person(val name: String? = null, val avatar: String? = null)

@Serializable
private class ScriptTile(val member: String, val screen: Boolean, val user: String, val video: Boolean, val muted: Boolean, val speaking: Boolean, val reachable: Boolean, val hand: Boolean)

@Serializable
private class ScriptState(
    val phase: String, val reason: String? = null, val connectedAt: Double? = null, val muted: Boolean, val camera: Boolean, val sharing: Boolean,
    val interrupted: Boolean = false, val others: List<ScriptTile>, val self: ScriptTile? = null,
)

/** Somebody calling, until it is answered, declined or over. */
internal class IncomingCall(val room: MatrixRoom, val id: String, val video: Boolean)

/** The call this tab is on. */
internal class CurrentCall(val room: MatrixRoom, val video: Boolean) {
    var state by mutableStateOf(CallScreenState(title = room.name, avatarUrl = room.avatarUrl, direct = room.direct, video = video, choosesSound = false))
    /** The call screen covers the window; else a bar leads back to it. */
    var shown by mutableStateOf(true)
    val flying = mutableStateListOf<FlyingReaction>()
    lateinit var running: RunningCall
}

/** Placing, answering and being on calls. */
internal class Calls(private val account: Account) {
    var current by mutableStateOf<CurrentCall?>(null)
        private set
    var incoming by mutableStateOf<IncomingCall?>(null)
        private set
    private var landed = 0L

    fun listen(session: CoreSession) = session.onRings { json ->
        val ring = lenient.decodeFromString<Ring>(json)
        if (ring.over) {
            if (incoming?.id == ring.id) stopRinging()
            return@onRings
        }
        // The one who is rung is on this very call already, or somebody else rings.
        if (incoming != null || current?.room?.id == ring.room) return@onRings
        val room = account.rooms?.firstOrNull { it.id == ring.room } ?: return@onRings
        incoming = IncomingCall(room, ring.id, ring.video)
        val what = if (ring.video) str(R.string.incoming_video_call) else str(R.string.incoming_voice_call)
        CallScript.ring("$what – ${room.name}")
        Alerts.tell(room.name, what, ring.id) {}
    }

    private fun stopRinging() {
        incoming?.let { Alerts.take(it.id) }
        incoming = null
        CallScript.stopRinging()
    }

    /** Calls the other person, or a group; where a group's call is already going on, joins it and tells nobody. */
    fun call(room: MatrixRoom, video: Boolean) {
        val ringing = incoming
        if (ringing?.room?.id == room.id) answer(ringing, video) else begin(room, video, starts = room.direct || room.id !in account.onCall)
    }

    fun join(room: MatrixRoom, video: Boolean) = begin(room, video, starts = false)

    fun answer(call: IncomingCall, video: Boolean) {
        stopRinging()
        begin(call.room, video, starts = false)
    }

    fun decline(call: IncomingCall) {
        stopRinging()
        val session = account.session ?: return
        account.sending.launch {
            try {
                session.declineCall(call.room.id, call.id).await<JsAny?>()
            } catch (failure: Throwable) {
                account.error = failure.words()
            }
        }
    }

    fun hangUp() {
        current?.running?.hangUp()
        if (incoming != null) stopRinging()
    }

    private fun begin(room: MatrixRoom, video: Boolean, starts: Boolean) {
        val session = account.session ?: return
        // Nobody takes the call's keys from a browser that isn't verified: the call would stay silent.
        if (account.needsRecoveryKey) {
            account.unlocking = true
            return
        }
        current?.let {
            if (it.room.id == room.id && !it.state.ended) {
                it.shown = true
                return
            }
            it.running.hangUp()
        }
        val call = CurrentCall(room, video)
        var people = emptyMap<String, Person>()
        var latest: ScriptState? = null
        fun update() {
            val now = latest ?: return
            call.state = screen(call, now, people)
        }
        call.running = CallScript.start(session, room.id, video, room.direct, starts, { json ->
            val before = latest?.phase
            latest = lenient.decodeFromString<ScriptState>(json)
            update()
            if (latest?.phase == "ended" && before != "ended") over(call, latest?.reason)
        }) { member, emoji ->
            val sender = (call.state.others + listOfNotNull(call.state.self)).firstOrNull { it.id.memberId == member }
            call.flying += FlyingReaction(landed++, emoji, if (sender?.local == true) str(R.string.you) else sender?.name.orEmpty())
        }
        current = call
        account.sending.launch {
            try {
                people = lenient.decodeFromString(session.people(room.id).await<JsString>().toString())
                update()
                val emoji = CallScript.reactions().await<JsArray<JsString>>()
                call.state = call.state.copy(reactions = (0 until emoji.length).mapNotNull { emoji[it]?.toString() })
            } catch (failure: Throwable) {
                note("Calls", "Names or reactions unavailable: ${failure.message}")
            }
        }
    }

    /** Says how it ended for a moment, then leaves; at once after hanging up. */
    private fun over(call: CurrentCall, reason: String?) {
        account.sending.launch {
            delay(if (reason == "left") 0 else ENDED_SHOWN_MS)
            if (current === call) current = null
        }
    }

    private fun screen(call: CurrentCall, now: ScriptState, people: Map<String, Person>): CallScreenState {
        fun tile(tile: ScriptTile, local: Boolean) = CallTile(
            id = CallTileId(tile.member, if (tile.screen) CallTileKind.SCREEN_SHARE else CallTileKind.PERSON),
            name = nameOf(tile.user, people[tile.user]?.name), avatarUrl = people[tile.user]?.avatar,
            hasVideo = if (local) now.camera else tile.video, muted = if (local) now.muted else tile.muted,
            speaking = tile.speaking, reachable = local || tile.reachable, handRaised = tile.hand, local = local,
        )
        val me = account.session?.userId().orEmpty()
        val failure = when (now.reason) {
            "declined" -> str(R.string.call_declined)
            "unanswered" -> str(R.string.no_answer)
            "ring_not_sent" -> str(R.string.the_call_couldnt_be_placed)
            "connection_closed" -> str(R.string.the_connection_was_lost)
            "microphone", "no-microphone" -> str(R.string.calls_need_the_microphone_allow_it_for)
            "failed" -> str(R.string.the_call_couldnt_connect)
            else -> null
        }
        return call.state.copy(
            phase = when (now.phase) {
                "calling" -> CallPhase.Calling
                "connected" -> if (now.interrupted) CallPhase.Reconnecting else CallPhase.Connected
                "ended" -> CallPhase.Ended
                else -> CallPhase.Connecting
            },
            failure = failure, connectedAt = now.connectedAt?.toLong(),
            // The shared screen is what everyone is there to see.
            others = now.others.map { tile(it, local = false) }.sortedByDescending { it.screenShare },
            // One's own picture is there before the call is.
            self = tile(now.self ?: ScriptTile(OWN, screen = false, user = me, video = false, muted = false, speaking = false, reachable = true, hand = false), local = true),
            muted = now.muted, cameraOn = now.camera && now.phase != "ended", canShareScreen = CallScript.canShare(), sharingScreen = now.sharing, handRaised = now.self?.hand == true,
        )
    }

    private companion object {
        const val ENDED_SHOWN_MS = 2_500L
        const val OWN = "own"
    }
}

/** [content] with what calls lay over it: the call screen, the bar that leads back to it, and somebody calling. */
@Composable
internal fun CallHost(account: Account, content: @Composable () -> Unit) {
    val calls = account.calls
    val call = calls.current
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            var last by remember { mutableStateOf<CurrentCall?>(null) }
            LaunchedEffect(call) { if (call != null) last = call }
            AnimatedVisibility(call != null && !call.shown, enter = expandVertically(SendMotion.spatialDefault()), exit = shrinkVertically(SendMotion.spatialDefault())) {
                (call ?: last)?.let { ReturnToCallBar(it.room.name, !it.state.video, it.state.connectedAt) { it.shown = true } }
            }
            Box(Modifier.weight(1f)) { content() }
        }
        // A browser fetches the emoji's font when it first has one to draw, which a reaction doesn't wait for.
        if (call != null) Text(call.state.reactions.joinToString(""), Modifier.alpha(0f).clearAndSetSemantics {}, maxLines = 1)
        if (call != null && call.shown) CallScreen(
            state = call.state, flying = call.flying, onLanded = call.flying::remove,
            actions = CallScreenActions(
                onMute = { call.running.mute(it) }, onCamera = { call.running.camera(it) }, onShareScreen = { call.running.share(it) },
                onHangUp = { call.running.hangUp() }, onMinimize = { call.shown = false }, onReaction = { call.running.react(it) }, onRaiseHand = { call.running.hand(it) },
                onMessages = {
                    call.shown = false
                    account.sending.launch { account.open(call.room.id) }
                },
            ),
            video = { tile, modifier, fill -> LivePicture(call, tile, modifier, fill) },
        )
        val incoming = calls.incoming
        AnimatedVisibility(incoming != null, enter = fadeIn(SendMotion.effectsDefault()), exit = fadeOut(SendMotion.effectsDefault())) {
            var last by remember { mutableStateOf(incoming) }
            if (incoming != null) last = incoming
            val ringing = last ?: return@AnimatedVisibility
            val wide = listPaneWidth() != null
            // Not to be missed, and not to be clicked past.
            Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable(interactionSource = null, indication = null) {}, contentAlignment = Alignment.Center) {
                Box(if (wide) Modifier.size(400.dp, 600.dp).clip(RoundedCornerShape(28.dp)) else Modifier) {
                    IncomingCallScreen(
                        ringing.room.name, roomName = null, video = ringing.video, callerAvatarUrl = ringing.room.avatarUrl, onAnswer = { calls.answer(ringing, ringing.video) },
                        onDecline = { calls.decline(ringing) }, onAnswerWithoutVideo = { calls.answer(ringing, video = false) },
                    )
                }
            }
        }
    }
}

/** A hole in the page's canvas, with the picture behind it: names and buttons are drawn over it like over anything else. */
@Composable
private fun LivePicture(call: CurrentCall, tile: CallTile, modifier: Modifier, fill: Boolean) {
    val density = LocalDensity.current.density
    val (member, screen) = tile.id.memberId to tile.screenShare
    val alone = call.state.others.none { it.hasVideo }
    val several = call.state.others.size > 1
    DisposableEffect(call, member, screen) { onDispose { call.running.unplace(member, screen) } }
    Box(
        modifier.onGloballyPositioned { at ->
            val from = at.positionInWindow()
            // One's own picture floats over the others', with the corners it is cut to there.
            val floats = tile.local && !several && call.state.others.isNotEmpty()
            val corner = if (floats) 16.0 else if (several && !screen) 20.0 else 0.0
            call.running.place(
                member, screen, tile.local, (from.x / density).toDouble(), (from.y / density).toDouble(), (at.size.width / density).toDouble(), (at.size.height / density).toDouble(),
                corner, fill && !screen, floats || alone && tile.local,
            )
        }.drawBehind { drawRect(Color.Black, blendMode = BlendMode.Clear) },
    )
}
