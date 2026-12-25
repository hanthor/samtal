package dev.send.matrix.calls

import dev.send.matrix.CallSound
import dev.send.matrix.CallTileId
import dev.send.matrix.CallTileKind
import dev.send.matrix.sinceBoot

/** One picture on the call screen: a person, or the screen a person shares. */
internal data class CallTile(
    val id: CallTileId,
    val name: String,
    val avatarUrl: String? = null,
    val hasVideo: Boolean = false,
    val muted: Boolean = false,
    val speaking: Boolean = false,
    val reachable: Boolean = true,
    val handRaised: Boolean = false,
    val local: Boolean = false,
) {
    val screenShare: Boolean get() = id.kind == CallTileKind.SCREEN_SHARE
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
    /** [sinceBoot] when media connected. */
    val connectedAt: Long? = null,
    val others: List<CallTile> = emptyList(),
    val self: CallTile? = null,
    val muted: Boolean = false,
    val cameraOn: Boolean = false,
    val frontCamera: Boolean = true,
    val canSwitchCamera: Boolean = false,
    val canShareScreen: Boolean = false,
    val sharingScreen: Boolean = false,
    val audioDevices: List<CallSound> = emptyList(),
    val audioDevice: CallSound? = null,
    /** There is a choice of where the call plays and of cameras, as on a phone. */
    val choosesSound: Boolean = true,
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

/** "0:07", "12:31", "1:02:31": how long the call has been on. */
internal fun callTimer(elapsedMs: Long): String {
    val seconds = (elapsedMs / 1000).coerceAtLeast(0)
    val hours = seconds / 3600
    fun two(number: Long) = number.toString().padStart(2, '0')
    return if (hours > 0) "$hours:${two(seconds / 60 % 60)}:${two(seconds % 60)}" else "${seconds / 60}:${two(seconds % 60)}"
}

/** Columns of a grid for [count] pictures on a screen that is taller than wide, or the reverse. */
internal fun callGridColumns(count: Int, portrait: Boolean): Int = when {
    count <= 1 -> 1
    portrait -> if (count == 2) 1 else 2
    count <= 4 -> 2
    count <= 9 -> 3
    else -> 4
}

/** Pictures on screen at once; the rest are counted ("+3"). */
internal const val MAX_TILES = 12
