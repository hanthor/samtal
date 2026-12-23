package dev.send.matrix.calls

import android.content.Context
import android.os.PowerManager
import androidx.core.telecom.CallEndpointCompat
import io.element.android.call.api.audio.AudioFocus
import io.element.android.call.api.audio.CallAudioDevice
import io.element.android.call.api.audio.CallAudioDeviceController
import io.element.android.call.api.audio.CallAudioDeviceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Where a call plays. While Telecom runs the call ([system]), it owns routing: the devices are the call's endpoints
 * (each Bluetooth device by name) and choosing one asks Telecom, so that Send, the headset and the system agree.
 * Otherwise Element Call's own controller ([fallback]) routes with `AudioManager`. Which of the two it is, [system] may
 * take a moment to say.
 */
internal class CallAudio(
    private val system: suspend () -> TelecomCalls.Audio?,
    private val fallback: CallAudioDeviceController,
    private val proximity: ScreenOffByEar,
    private val scope: CoroutineScope,
) : CallAudioDeviceController {
    private val _devices = MutableStateFlow<List<CallAudioDevice>>(emptyList())
    override val devices: StateFlow<List<CallAudioDevice>> = _devices.asStateFlow()
    private val _selectedDevice = MutableStateFlow<CallAudioDevice?>(null)
    override val selectedDevice: StateFlow<CallAudioDevice?> = _selectedDevice.asStateFlow()

    private var telecom: TelecomCalls.Audio? = null
    /** [fallback] routes this call. */
    private var own = false
    private var following: Job? = null
    private var byEarAllowed = false

    override fun start(preferLoudspeaker: Boolean) {
        if (following != null) return
        following = scope.launch {
            val audio = system()
            if (audio == null) {
                own = true
                fallback.start(preferLoudspeaker)
                if (byEarAllowed) fallback.setProximityBlankingAllowed(true)
                combine(fallback.devices, fallback.selectedDevice, ::Pair).collect { (devices, selected) ->
                    _devices.value = devices
                    _selectedDevice.value = selected
                }
                return@launch
            }
            telecom = audio
            launch {
                combine(audio.endpoints, audio.current, ::Pair).collect { (endpoints, current) ->
                    _devices.value = endpoints.mapNotNull(::callAudioDevice)
                    _selectedDevice.value = current?.let(::callAudioDevice)
                    updateProximity()
                }
            }
            // A video call is held at arm's length: loudspeaker, unless a headset is on.
            if (preferLoudspeaker) {
                val current = audio.current.filterNotNull().first()
                if (current.type == CallEndpointCompat.TYPE_EARPIECE) {
                    audio.endpoints.first { it.isNotEmpty() }.firstOrNull { it.type == CallEndpointCompat.TYPE_SPEAKER }?.let(audio.request)
                }
            }
        }
    }

    override fun select(device: CallAudioDevice) {
        if (own) fallback.select(device)
        val audio = telecom ?: return
        audio.endpoints.value.firstOrNull { callAudioDevice(it)?.id == device.id }?.let(audio.request)
    }

    override fun setProximityBlankingAllowed(allowed: Boolean) {
        byEarAllowed = allowed
        fallback.setProximityBlankingAllowed(allowed && own)
        updateProximity()
    }

    override fun stop() {
        following?.cancel()
        following = null
        if (own) fallback.stop()
        own = false
        telecom = null
        byEarAllowed = false
        updateProximity()
        _devices.value = emptyList()
        _selectedDevice.value = null
    }

    private fun updateProximity() {
        proximity.set(byEarAllowed && telecom != null && _selectedDevice.value?.type == CallAudioDeviceType.EARPIECE)
    }
}

/** A Telecom endpoint as the call screen lists it; null for one that isn't a device here (a call streamed elsewhere). */
internal fun callAudioDevice(endpoint: CallEndpointCompat): CallAudioDevice? {
    val type = when (endpoint.type) {
        CallEndpointCompat.TYPE_EARPIECE -> CallAudioDeviceType.EARPIECE
        CallEndpointCompat.TYPE_SPEAKER -> CallAudioDeviceType.SPEAKER
        CallEndpointCompat.TYPE_WIRED_HEADSET -> CallAudioDeviceType.WIRED_HEADSET
        CallEndpointCompat.TYPE_BLUETOOTH -> CallAudioDeviceType.BLUETOOTH
        else -> return null
    }
    return CallAudioDevice(endpoint.identifier.hashCode(), type, endpoint.name.toString())
}

/** Audio focus for a call: Telecom takes it for the calls it runs, which [system] tells once it is settled. */
internal class CallAudioFocus(
    private val system: suspend () -> TelecomCalls.Audio?,
    private val fallback: AudioFocus,
    private val scope: CoroutineScope,
) : AudioFocus {
    private var requested = false
    private var asking: Job? = null

    override fun requestAudioFocus(onFocusLost: () -> Unit) {
        asking?.cancel()
        asking = scope.launch {
            if (system() != null) return@launch
            requested = true
            fallback.requestAudioFocus(onFocusLost)
        }
    }

    override fun releaseAudioFocus() {
        asking?.cancel()
        asking = null
        if (requested) fallback.releaseAudioFocus()
        requested = false
    }
}

/** Turns the screen off while the phone is held to the ear, as the phone app does. */
internal fun interface ScreenOffByEar {
    fun set(active: Boolean)

    companion object {
        fun of(context: Context): ScreenOffByEar {
            val power = context.getSystemService(PowerManager::class.java)
            val lock = if (power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "${context.packageName}:call").apply { setReferenceCounted(false) }
            } else null
            return ScreenOffByEar { active ->
                when {
                    lock == null || active == lock.isHeld -> Unit
                    active -> lock.acquire(MAX_CALL_MS)
                    // Stays dark until the phone leaves the ear, so that a cheek can't press anything.
                    else -> lock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
                }
            }
        }

        private const val MAX_CALL_MS = 12L * 60 * 60 * 1000
    }
}
