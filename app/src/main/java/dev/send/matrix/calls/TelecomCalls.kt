package dev.send.matrix.calls

import android.content.Context
import android.net.Uri
import android.telecom.DisconnectCause
import android.util.Log
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallEndpointCompat
import androidx.core.telecom.CallException
import androidx.core.telecom.CallsManager
import dev.send.matrix.FIRST_ACCOUNT
import dev.send.matrix.accountKey
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A call as Android's Telecom service sees it. One per account and room: a room has at most one MatrixRTC session. */
internal data class SystemCall(
    val roomId: String,
    val name: String,
    val peerId: String?,
    val video: Boolean,
    val incoming: Boolean,
    val accountId: String = FIRST_ACCOUNT,
) {
    /** What the call is known by: its room's [accountKey]. */
    val key: String get() = accountKey(accountId, roomId)
}

/** Why a call left Telecom, as far as this device knows. */
internal enum class SystemCallEnd(val cause: Int) {
    Local(DisconnectCause.LOCAL),
    /** The other side hung up or declined, or the call went on on another of the user's devices. */
    Remote(DisconnectCause.REMOTE),
    Rejected(DisconnectCause.REJECTED),
    Missed(DisconnectCause.MISSED),
}

/** What a watch, a car, a headset button or another calling app asks of a call through Telecom. */
internal interface SystemCallRequests {
    fun onAnswer(call: SystemCall)
    /** Hung up from outside Send; [ringing] when it was never answered, i.e. the ring was rejected. */
    fun onDisconnect(call: SystemCall, ringing: Boolean)
    fun onMuted(call: SystemCall, muted: Boolean)
}

/** `CallsManager.addCall`, so that tests can stand in for Telecom. Suspends until the call is disconnected. */
internal fun interface CallRegistrar {
    suspend fun addCall(
        attributes: CallAttributesCompat,
        onAnswer: suspend (Int) -> Unit,
        onDisconnect: suspend (DisconnectCause) -> Unit,
        block: CallControlScope.() -> Unit,
    )
}

/**
 * Registers Send's MatrixRTC calls with Android's Telecom service (AndroidX Core-Telecom), which makes them real
 * calls to the system: they show and can be answered, muted and hung up on a watch, in the car and with a headset's
 * button; Android arbitrates between them and phone calls or other calling apps, keeps the app running for the call,
 * and routes the audio (see [CallAudio]).
 *
 * Telecom is an addition, never a requirement: on a device without it, or when it refuses a call, calls ring and
 * connect as they otherwise would.
 */
internal class TelecomCalls(
    private val registrar: CallRegistrar,
    private val scope: CoroutineScope,
    private val requests: SystemCallRequests,
) {
    /** A call's audio devices as Telecom reports them. */
    class Audio(
        val endpoints: StateFlow<List<CallEndpointCompat>>,
        val current: StateFlow<CallEndpointCompat?>,
        val request: (CallEndpointCompat) -> Unit,
    )

    private inner class Entry(val call: SystemCall) {
        val added = CompletableDeferred<Boolean>()
        val actions = Channel<suspend CallControlScope.() -> Unit>(Channel.UNLIMITED)
        val endpoints = MutableStateFlow<List<CallEndpointCompat>>(emptyList())
        val current = MutableStateFlow<CallEndpointCompat?>(null)
        @Volatile var ringing = call.incoming
        @Volatile var ended = false
        /** Telecom let go of the call, or never had it. */
        val gone = CompletableDeferred<Unit>()
        val audio = Audio(endpoints.asStateFlow(), current.asStateFlow()) { endpoint -> actions.trySend { requestEndpointChange(endpoint) } }
    }

    private val entries = ConcurrentHashMap<String, Entry>()

    /** Every call Telecom still holds, ended ones on their way out included. */
    private val held: MutableSet<Entry> = ConcurrentHashMap.newKeySet()

    /** Telecom holds none of the calls given to it. */
    internal val idle: Boolean get() = held.isEmpty()

    /** Tells Telecom that [call] is ringing here. */
    fun ring(call: SystemCall) {
        if (entries[call.key]?.ended == false) return
        add(call.copy(incoming = true))
    }

    /**
     * Makes the ringing call in [call]'s room active, or registers a new outgoing one when none rings. Returns once
     * Telecom has it, so that audio starts on Telecom's route; false when Telecom has no part in this call.
     */
    suspend fun start(call: SystemCall): Boolean {
        val ringing = entries[call.key]?.takeIf { !it.ended }
        val entry = ringing ?: add(call.copy(incoming = false))
        val added = withTimeoutOrNull(ADD_TIMEOUT_MS) { entry.added.await() } == true
        if (added && entry.ringing) {
            entry.ringing = false
            entry.actions.trySend { answer(callType(call.video)) }
        }
        return added
    }

    /** The other side picked up (or the group call was joined): the call is connected, not dialling. */
    fun connected(key: String) {
        val entry = entries[key] ?: return
        if (!entry.call.incoming) entry.actions.trySend { setActive() }
    }

    fun end(key: String, why: SystemCallEnd) {
        val entry = entries[key] ?: return
        if (entry.ended) return
        entry.ended = true
        entry.actions.trySend { disconnect(DisconnectCause(why.cause)) }
        entry.actions.close()
    }

    /** Audio devices of the call [key] while Telecom runs it. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun audio(key: String): Audio? = entries[key]?.takeIf { !it.ended && it.added.isCompleted && it.added.getCompleted() }?.audio

    fun contains(key: String): Boolean = entries[key]?.ended == false

    private fun add(call: SystemCall): Entry {
        val entry = Entry(call)
        entries[call.key] = entry
        val leaving = held.filter { it.ended }
        held += entry
        scope.launch {
            try {
                // Telecom refuses a call while one that was just hung up is still leaving it (calling again right away).
                withTimeoutOrNull(LEAVE_TIMEOUT_MS) { leaving.forEach { it.gone.await() } }
                register(call, entry)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Telecom didn't take the call", error)
            } catch (error: LinkageError) {
                // The library asks for something this Android doesn't have.
                Log.w(TAG, "Telecom can't be used here", error)
            } finally {
                entry.ended = true
                entry.added.complete(false)
                held -= entry
                entry.gone.complete(Unit)
                entries.remove(call.key, entry)
            }
        }
        return entry
    }

    /** Adds the call, once more if Telecom was still busy with the last one. Suspends until the call is over. */
    private suspend fun register(call: SystemCall, entry: Entry) {
        for (attempt in 1..2) {
            if (entry.ended) return
            try {
                registrar.addCall(
                    attributes = CallAttributesCompat(
                        displayName = call.name,
                        // Shown by a system surface only when it has no name for the call.
                        address = Uri.fromParts("matrix", call.peerId ?: call.roomId, null),
                        direction = if (call.incoming) CallAttributesCompat.DIRECTION_INCOMING else CallAttributesCompat.DIRECTION_OUTGOING,
                        callType = callType(call.video),
                        callCapabilities = 0,
                        preferredStartingCallEndpoint = null,
                        // Who someone calls in Send stays in Send, not in the phone's shared call history.
                        isLogExcluded = true,
                    ),
                    onAnswer = {
                        entry.ringing = false
                        requests.onAnswer(call)
                    },
                    onDisconnect = {
                        entry.ended = true
                        entry.actions.close()
                        requests.onDisconnect(call, entry.ringing)
                    },
                ) {
                    entry.added.complete(true)
                    val following = listOf(
                        launch { availableEndpoints.collect { entry.endpoints.value = it } },
                        launch { currentCallEndpoint.collect { entry.current.value = it } },
                        // Telecom starts with "not muted", which isn't anyone's request.
                        launch { isMuted.dropWhile { !it }.collect { requests.onMuted(call, it) } },
                    )
                    launch {
                        for (action in entry.actions) action()
                        // The last action was hanging up. addCall returns only once nothing here runs any more.
                        entry.gone.complete(Unit)
                        following.forEach { it.cancel() }
                    }
                }
                return
            } catch (refused: CallException) {
                if (attempt == 2 || entry.added.isCompleted || refused.code != CallException.ERROR_CALL_NOT_PERMITTED_AT_PRESENT_TIME) throw refused
                delay(RETRY_MS)
            }
        }
    }

    private fun callType(video: Boolean) = if (video) CallAttributesCompat.CALL_TYPE_VIDEO_CALL else CallAttributesCompat.CALL_TYPE_AUDIO_CALL

    companion object {
        private const val TAG = "SendTelecom"
        /** Telecom answers in milliseconds; a call never waits longer than this for it. */
        internal const val ADD_TIMEOUT_MS = 2_000L
        private const val LEAVE_TIMEOUT_MS = 1_000L
        private const val RETRY_MS = 300L

        @Volatile private var instance: TelecomCalls? = null

        fun get(context: Context): TelecomCalls = instance ?: synchronized(this) {
            instance ?: TelecomCalls(
                registrar = systemRegistrar(context.applicationContext),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
                requests = SystemCallHandler(context.applicationContext),
            ).also { instance = it }
        }

        internal fun systemRegistrar(context: Context): CallRegistrar {
            // Null on a device whose system has no Telecom service (some tablets).
            val manager by lazy {
                runCatching { CallsManager(context).apply { registerAppWithTelecom(CallsManager.CAPABILITY_SUPPORTS_VIDEO_CALLING) } }
                    .onFailure { Log.i(TAG, "No Telecom on this device: ${it.message}") }
                    .getOrNull()
            }
            return CallRegistrar { attributes, onAnswer, onDisconnect, block ->
                manager?.addCall(
                    callAttributes = attributes,
                    onAnswer = onAnswer,
                    onDisconnect = onDisconnect,
                    // Asked only of calls that say they can be held, and Send's can't: what others say would go on playing.
                    onSetActive = {},
                    onSetInactive = {},
                    block = block,
                )
            }
        }
    }
}
