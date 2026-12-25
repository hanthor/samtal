package dev.send.matrix.calls

import dev.send.matrix.MatrixRoom
import dev.send.matrix.PendingCall
import dev.send.matrix.R
import dev.send.matrix.str
import dev.send.matrix.video
import io.element.android.call.api.ElementCallConnection
import io.element.android.call.api.ElementCallFailure
import io.element.android.call.api.ElementCallSnapshot
import io.element.android.call.api.audio.CallAudioDevice
import io.element.android.call.api.rtc.MatrixRtcConnectionState
import io.element.android.call.api.rtc.MatrixRtcTile
import io.element.android.call.api.rtc.MatrixRtcTileId
import io.element.android.call.api.rtc.MatrixRtcTileKind

/** One picture on the call screen: a person, or the screen a person shares. */
internal data class CallTile(
    val id: MatrixRtcTileId,
    val name: String,
    val avatarUrl: String? = null,
    val hasVideo: Boolean = false,
    val muted: Boolean = false,
    val speaking: Boolean = false,
    val reachable: Boolean = true,
    val handRaised: Boolean = false,
    val local: Boolean = false,
) {
    val screenShare: Boolean get() = id.kind == MatrixRtcTileKind.SCREEN_SHARE
}

internal enum class CallPhase { Calling, Connecting, Connected, Reconnecting, Ended, Failed }

/** Everything the call screen draws. */
internal data class CallScreenState(
    val title: String,
    val avatarUrl: String? = null,
    /** A 1:1 conversation: one other person, whose name is the call's title. */
    val direct: Boolean = true,
    /** Placed or answered as a video call. */
    val video: Boolean = false,
    val phase: CallPhase = CallPhase.Connecting,
    /** Why the call failed, or how it ended when not by hanging up ("Call declined"). */
    val failure: String? = null,
    /** `SystemClock.elapsedRealtime` when media connected. */
    val connectedAt: Long? = null,
    val others: List<CallTile> = emptyList(),
    val self: CallTile? = null,
    val muted: Boolean = false,
    val cameraOn: Boolean = false,
    val frontCamera: Boolean = true,
    val canSwitchCamera: Boolean = false,
    val canShareScreen: Boolean = false,
    val sharingScreen: Boolean = false,
    val audioDevices: List<CallAudioDevice> = emptyList(),
    val audioDevice: CallAudioDevice? = null,
    val microphoneAllowed: Boolean = true,
    /** Emoji that can be sent into the call, in the order every client shows them. */
    val reactions: List<String> = emptyList(),
    val handRaised: Boolean = false,
    /** Nobody has picked up for a while, or at all: a voice or video message can be left instead. */
    val offersMessage: Boolean = false,
    /** This session isn't verified, so the others drop its keys. */
    val deviceUnverified: Boolean = false,
    /** Names of those whose device isn't verified, so their keys are dropped here. */
    val unheard: List<String> = emptyList(),
) {
    /** Somebody's picture is on screen, so the picture gets the whole screen and the controls step aside. */
    val showsVideo: Boolean get() = cameraOn || others.any { it.hasVideo }
    val ended: Boolean get() = phase == CallPhase.Ended || phase == CallPhase.Failed
    /**
     * Laid out as a phone call: nobody's camera or screen is on. A video call still being set up is not one, or it
     * would change its look the moment the camera starts.
     */
    val phoneCall: Boolean get() = !showsVideo && !sharingScreen && (!video || phase != CallPhase.Calling && phase != CallPhase.Connecting)
}

/** What a call is before Element Call has anything to say about it. */
internal fun startingCallState(call: PendingCall, room: MatrixRoom?) = CallScreenState(
    title = room?.name.orEmpty().ifBlank { str(R.string.samtal_call) },
    avatarUrl = room?.avatarUrl,
    // As the call itself takes it, which goes by Matrix alone.
    direct = room?.let { it.direct && !it.directByBridge } ?: true,
    video = call.video,
    phase = if (call.outgoing && room?.let { it.direct && !it.directByBridge } != false) CallPhase.Calling else CallPhase.Connecting,
)

/** Element Call's snapshot as Send's call screen shows it. */
internal fun callScreenState(call: ElementCallSnapshot, room: MatrixRoom?, reactions: List<String> = emptyList(), refusedSenders: Set<String> = emptySet()): CallScreenState {
    val direct = room?.let { it.direct && !it.directByBridge } ?: call.isDm
    fun tile(tile: MatrixRtcTile, local: Boolean): CallTile {
        val member = call.roomMembers[tile.userId]
        return CallTile(
            id = tile.id,
            name = member?.displayName?.takeIf { it.isNotBlank() } ?: tile.userId.value.removePrefix("@").substringBefore(':'),
            avatarUrl = member?.avatarUrl,
            hasVideo = if (local && tile.id.kind == MatrixRtcTileKind.PERSON) call.isCameraEnabled else tile.hasVideo,
            muted = if (local) call.isMicrophoneMuted else tile.isMicrophoneMuted,
            speaking = tile.isSpeaking,
            reachable = (local || tile.connection == MatrixRtcConnectionState.CONNECTED),
            handRaised = tile.handRaisedAtMs != null,
            local = local,
        )
    }
    val connection = call.connection
    val others = call.roster.ranked.map { tile(it, local = false) }
        // The shared screen is what everyone is there to see.
        .sortedByDescending { it.screenShare }
    return CallScreenState(
        title = (room?.name ?: call.roomName).orEmpty().ifBlank { str(R.string.samtal_call) },
        avatarUrl = room?.avatarUrl,
        direct = direct,
        video = call.video,
        phase = when {
            connection is ElementCallConnection.Failed -> CallPhase.Failed
            connection == ElementCallConnection.Ended -> CallPhase.Ended
            call.interruptions.isNotEmpty() && connection == ElementCallConnection.Connected -> CallPhase.Reconnecting
            connection is ElementCallConnection.RingNotSent -> CallPhase.Failed
            connection is ElementCallConnection.Calling -> CallPhase.Calling
            connection == ElementCallConnection.Connected -> CallPhase.Connected
            // Placing a call to one person is calling them from the first moment, whatever it takes to set up.
            direct && call.callData.isStartingCall -> CallPhase.Calling
            else -> CallPhase.Connecting
        },
        failure = (connection as? ElementCallConnection.Failed)?.let { callFailure(it.failure) },
        connectedAt = call.connectedAtElapsedMs,
        others = others,
        unheard = call.roster.ranked.map { it.userId }.distinct().filter { it.value in refusedSenders }
            .map { id -> call.roomMembers[id]?.displayName?.takeIf { it.isNotBlank() } ?: id.value.removePrefix("@").substringBefore(':') },
        self = call.ownTile?.let { tile(it, local = true) },
        muted = call.isMicrophoneMuted,
        cameraOn = call.isCameraEnabled && call.isCameraPermissionGranted,
        frontCamera = call.isFrontCamera,
        canSwitchCamera = call.isCameraSwitchAvailable,
        canShareScreen = call.isScreenShareAvailable,
        sharingScreen = call.isScreenSharing,
        audioDevices = call.audioDevices,
        audioDevice = call.selectedAudioDevice,
        microphoneAllowed = call.isMicrophonePermissionGranted,
        reactions = reactions,
        handRaised = call.ownTile?.handRaisedAtMs != null,
    )
}

/** Why the call failed, in words for the person on it. */
internal fun callFailure(failure: ElementCallFailure): String? = when (failure) {
    is ElementCallFailure.ConnectionLost -> str(R.string.the_connection_was_lost)
    ElementCallFailure.JoinTimedOut -> str(R.string.your_server_took_too_long_to_answer)
    is ElementCallFailure.JoinRefused -> str(R.string.your_server_refused_the_call)
    ElementCallFailure.MicrophoneRefused -> str(R.string.calls_need_the_microphone_allow_it_for)
    is ElementCallFailure.Other -> null
}

/** "0:07", "12:31", "1:02:31": how long the call has been on. */
internal fun callTimer(elapsedMs: Long): String {
    val seconds = (elapsedMs / 1000).coerceAtLeast(0)
    val hours = seconds / 3600
    return if (hours > 0) "%d:%02d:%02d".format(hours, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)
}

/** Columns of a grid for [count] pictures on a screen that is taller than wide, or the reverse. */
internal fun callGridColumns(count: Int, portrait: Boolean): Int = when {
    count <= 1 -> 1
    portrait -> if (count == 2) 1 else 2
    count <= 4 -> 2
    count <= 9 -> 3
    else -> 4
}
