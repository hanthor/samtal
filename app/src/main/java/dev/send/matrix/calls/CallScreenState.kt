package dev.send.matrix.calls

import dev.send.matrix.MatrixRoom
import dev.send.matrix.PendingCall
import dev.send.matrix.R
import dev.send.matrix.matrixDirect
import dev.send.matrix.str
import dev.send.matrix.video
import io.element.android.call.api.ElementCallConnection
import io.element.android.call.api.ElementCallFailure
import io.element.android.call.api.ElementCallSnapshot
import io.element.android.call.api.rtc.MatrixRtcConnectionState
import io.element.android.call.api.rtc.MatrixRtcTile
import io.element.android.call.api.rtc.MatrixRtcTileKind

/** What a call is before Element Call has anything to say about it. */
internal fun startingCallState(call: PendingCall, room: MatrixRoom?) = CallScreenState(
    title = room?.name.orEmpty().ifBlank { str(R.string.samtal_call) },
    avatarUrl = room?.avatarUrl,
    direct = room?.matrixDirect ?: true,
    video = call.video,
    phase = if (call.outgoing && room?.matrixDirect != false) CallPhase.Calling else CallPhase.Connecting,
)

/** Element Call's snapshot as Send's call screen shows it. */
internal fun callScreenState(call: ElementCallSnapshot, room: MatrixRoom?, reactions: List<String> = emptyList(), refusedSenders: Set<String> = emptySet()): CallScreenState {
    val direct = room?.matrixDirect ?: call.isDm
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
