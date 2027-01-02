package dev.send.matrix

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import dev.send.matrix.calls.CallActivity
import dev.send.matrix.calls.CallAudio
import dev.send.matrix.calls.CallAudioFocus
import dev.send.matrix.calls.CallHeadStart
import dev.send.matrix.calls.CallTimings
import dev.send.matrix.calls.ROOM_KEY_AHEAD_DELAY_MS
import dev.send.matrix.calls.ROOM_KEY_AHEAD_TYPE
import dev.send.matrix.calls.callRings
import dev.send.matrix.calls.shareRoomKeyAhead
import dev.send.matrix.calls.CallServiceContext
import dev.send.matrix.calls.MediaAhead
import dev.send.matrix.calls.ScreenOffByEar
import dev.send.matrix.calls.SystemCall
import dev.send.matrix.calls.SystemCallEnd
import dev.send.matrix.calls.TelecomCalls
import dev.send.matrix.calls.clearStaleMembership
import dev.send.matrix.calls.QuietRoomContext
import dev.send.matrix.calls.backend.LeavingRtcClient
import dev.send.matrix.calls.backend.SdkElementCallRoomContext
import dev.send.matrix.calls.backend.SdkMatrixBackend
import dev.send.matrix.calls.backend.encryptionUpdates
import dev.send.matrix.calls.backend.stateEventSets
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.NotificationContent
import io.element.android.call.api.ElementCallController
import io.element.android.call.api.ElementCallConnection
import io.element.android.call.api.ElementCallData
import io.element.android.call.api.ElementCallDispatchers
import io.element.android.call.api.ElementCallEndReason
import io.element.android.call.api.ElementCallLifecycleListener
import io.element.android.call.api.ElementCallNotificationConfig
import io.element.android.call.api.ElementCallOptions
import io.element.android.call.api.ElementCallSnapshot
import io.element.android.call.api.rtc.MatrixRtcCallIntent
import io.element.android.call.api.rtc.MatrixRtcLogLevel
import io.element.android.call.api.rtc.MatrixRtcLoggingConfiguration
import io.element.android.call.api.rtc.id.RoomId
import io.element.android.call.impl.ElementCallStack
import io.element.android.call.impl.audio.DefaultAudioFocus
import io.element.android.call.impl.audio.DefaultCallAudioDeviceController
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.DelayedEventUpdateAction
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import timber.log.Timber

/**
 * A call requested outside the call UI, waiting for the session: a ring answered from the notification or the
 * incoming-call screen, or ([outgoing]) "Call back" from a missed-call notification, which places a new call.
 */
data class PendingCall(val roomId: String, val video: Boolean, val outgoing: Boolean = false)

/** The session that placed or answered a call last, of whichever account: Send is in one call at a time. */
internal object CallInProgress {
    val session = MutableStateFlow<NativeMatrixCallSession?>(null)
}

/**
 * Native MatrixRTC calls (Element Call) for the lifetime of one authenticated Matrix session: the controller
 * the call UI draws, outgoing and incoming call start, and what Android and the user are told about a call: its place
 * in Telecom, the incoming ring that stops once a call is joined here, and how it ended.
 */
class NativeMatrixCallSession(
    context: Context,
    private val client: Client,
    private val sessionScope: CoroutineScope,
) : AutoCloseable {
    private val account = AccountContext.of(context)
    internal val accountId: String get() = account.accountId
    private val appContext = context.applicationContext
    private val ownUserId = client.userId()
    private val lifecycle = Lifecycle()
    private val telecom = TelecomCalls.get(appContext)
    /** Telecom taking the call that was started last; false when it has no part in it. */
    private var telecomStart: Deferred<Boolean>? = null

    /** Telecom's side of the call being started or running, once Telecom has it: Element Call's audio waits for that. */
    private suspend fun systemAudio(): TelecomCalls.Audio? {
        telecomStart?.await()
        return (activeRoomId ?: _starting.value?.roomId)?.let { telecom.audio(account.accountKey(it)) }
    }

    private val _starting = MutableStateFlow<PendingCall?>(null)
    /** The call asked for but not yet in [controller]'s state: the call screen shows it at once. */
    val starting: StateFlow<PendingCall?> = _starting.asStateFlow()

    /** Whether the call screen is up (including picture-in-picture): the proximity sensor follows it. */
    val screenVisible = MutableStateFlow(false)

    private val sdkBackend = SdkMatrixBackend(client, sessionScope)
    private val backend = CallHeadStart(sdkBackend, sessionScope)
    /** Who on the call can't be heard because their device isn't verified. */
    internal val refusedKeys get() = sdkBackend.refusedKeys.senders
    private val mediaAhead = MediaAhead(backend, sessionScope, ::isEncrypted)
    private val stack = ElementCallStack.Builder(CallServiceContext(context), backend)
        .rtcClient(LeavingRtcClient.create(appContext, backend, sessionScope))
        .roomContext(QuietRoomContext(account, SdkElementCallRoomContext(client)))
        .lifecycleListener(lifecycle)
        .audioDeviceController(
            CallAudio(::systemAudio, DefaultCallAudioDeviceController(appContext), ScreenOffByEar.of(appContext), sessionScope),
        )
        .audioFocus(CallAudioFocus(::systemAudio, DefaultAudioFocus(appContext), sessionScope))
        .options(
            ElementCallOptions(
                notification = ElementCallNotificationConfig(
                    smallIcon = R.drawable.ic_stat_call,
                    contentIntent = { CallActivity.pendingIntent(account) },
                ),
                isScreenSharingEnabled = true,
                // A phone that sleeps may need a while to hear of it.
                ringLifetime = RING_LIFETIME,
                // Where the seconds go once the call is signalled, which the steps don't tell: ICE, encryption, tracks.
                logging = if (CallTimings.isDetailed) MatrixRtcLoggingConfiguration(MatrixRtcLogLevel.INFO, writesToLogcat = true, filter = CallTimings.MEDIA_LOG) else null,
            ),
        )
        .build(sessionScope)

    val controller: ElementCallController = stack.controller

    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** One-off messages about how a call ended ("Call declined"). */
    val notices: SharedFlow<String> = _notices.asSharedFlow()

    /** Room whose ringing call this device is answering: joining it rings nobody, so nothing is watched. */
    @Volatile private var answeringRoomId: String? = null
    init {
        // A call answered on a watch or the lock screen starts without its screen; permissions already given need none.
        sessionScope.launch {
            controller.state.collect { call ->
                if (call == null) return@collect
                clearStarting(call.callData.roomId.value)
                noteTimings(call)
                if (call.connection is ElementCallConnection.Failed) backend.forget()
                if (call.connection == ElementCallConnection.RequestingPermission && granted(Manifest.permission.RECORD_AUDIO)) {
                    controller.setMicrophonePermissionGranted(true)
                }
                // Element Call says so once the call stands, or the other person has picked up.
                if (call.connection == ElementCallConnection.Connected) telecom.connected(account.accountKey(call.callData.roomId.value))
                if (call.video && !call.isCameraPermissionGranted && granted(Manifest.permission.CAMERA)) {
                    controller.setCameraPermissionGranted(true)
                }
            }
        }
    }

    private fun noteTimings(call: ElementCallSnapshot) {
        val timings = CallTimings.shared
        when (val connection = call.connection) {
            ElementCallConnection.Joining -> timings.reached("joining")
            is ElementCallConnection.Calling -> if (connection.isRinging) timings.reached("ring sent")
            ElementCallConnection.Connected -> timings.reached("connected")
            else -> Unit
        }
    }

    /** The call in [roomId] is there or over; another one, answered meanwhile, is still being started. */
    private fun clearStarting(roomId: String?) = _starting.update { if (roomId == null || it?.roomId == roomId) null else it }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    val activeRoomId: String? get() = controller.state.value?.callData?.roomId?.value

    /** Starts a call in [roomId]; in a 1:1 conversation Element Call rings the other person (MSC4075 RING). */
    fun startCall(roomId: String, video: Boolean) = start(roomId, video, answering = false)

    /** Joins the MatrixRTC session ringing in [roomId]; a call running in another room is hung up first. */
    fun answer(roomId: String, video: Boolean) = start(roomId, video, answering = true)

    fun hangUp() = controller.hangUp()

    /** Gets ready for a call that may come: a conversation is open where one can be started. */
    fun prepare() = backend.prepare()

    /** Gets ready to be answered: someone rings in [roomId]. */
    fun expectCall(roomId: String) {
        backend.expectCall()
        // A call that is running keeps its line to itself.
        if (activeRoomId == null) mediaAhead.connect(roomId)
    }

    /** The ring in [roomId] is over, and wasn't answered here. */
    fun callMissed(roomId: String) {
        if (activeRoomId != roomId && _starting.value?.roomId != roomId) mediaAhead.giveUp(roomId)
    }

    /** No microphone, no call. */
    fun microphoneRefused() {
        controller.hangUp()
        _notices.tryEmit(str(R.string.calls_need_the_microphone_allow_it_for))
    }

    private fun start(roomId: String, video: Boolean, answering: Boolean) {
        if (activeRoomId != roomId) {
            _starting.value = PendingCall(roomId, video, outgoing = !answering)
            CallTimings.shared.started(if (answering) "answer" else "call")
        }
        val other = CallInProgress.session.value?.takeIf { it !== this }
        CallInProgress.session.value = this
        backend.expectCall()
        if (activeRoomId != roomId) mediaAhead.connect(roomId)
        sessionScope.launch {
            // Nor do two accounts talk at once.
            other?.leave()
            val running = controller.state.value
            if (running != null) {
                if (running.callData.roomId.value == roomId) {
                    controller.setMaximized(true)
                    return@launch
                }
                // Element Call runs one call at a time.
                leave()
            }
            answeringRoomId = if (answering) roomId else null
            // The local reads before the call starts overlap instead of queueing: whether it is a
            // 1:1 conversation and what Telecom will call it don't depend on the stale-membership
            // clear, so they run beside it. Only "is a call going on" waits for the clear, as a
            // membership of ours left behind would count as one.
            val directRead = sessionScope.async(Dispatchers.IO) {
                runCatching { client.getRoom(roomId)?.use { it.isDirect() } }.getOrNull()
            }
            // Beside the rest, which takes longer; only the audio has to wait for Telecom.
            telecomStart = sessionScope.async {
                val call = systemCall(roomId, video, directRead)
                // Hung up already: Telecom would keep it.
                if (activeRoomId != roomId && _starting.value?.roomId != roomId) return@async false
                telecom.start(call).also { CallTimings.shared.reached("Telecom has it") }
            }
            leaveStaleCall(roomId, answering)
            val direct = directRead.await()
            val ongoing = if (direct == null) false else withContext(Dispatchers.IO) {
                runCatching { client.getRoom(roomId)?.use { it.hasActiveRoomCall() } }.getOrNull() ?: false
            }
            CallTimings.shared.reached("room read")
            val rings = callRings(answering, direct ?: true, ongoing)
            sessionScope.launch(Dispatchers.IO) { shareKeyForRing(roomId, rings) }
            controller.startCall(
                ElementCallData(
                    RoomId(roomId),
                    intent = if (video) MatrixRtcCallIntent.VIDEO else MatrixRtcCallIntent.AUDIO,
                    // Decides who is rung.
                    isStartingCall = rings,
                    isDm = direct ?: true,
                    skipsLobby = true,
                ),
            )
        }
    }

    /** Hangs up, if there is a call, and waits until it is over. */
    private suspend fun leave() {
        if (controller.state.value == null) return
        controller.hangUp()
        withTimeoutOrNull(HANG_UP_TIMEOUT_MS) { controller.state.first { it == null } }
    }

    /** [clearStaleMembership] in [roomId]; the call is placed all the same if that fails or takes too long. */
    private suspend fun leaveStaleCall(roomId: String, answering: Boolean) {
        runCatching {
            withTimeoutOrNull(ROOM_TIMEOUT_MS) {
                client.getRoom(roomId)?.use { room ->
                    clearStaleMembership(
                        room.stateEventSets(CALL_MEMBER_STATE, ElementCallDispatchers.Default),
                        ownUserId,
                        client.deviceId(),
                        answering,
                        callRunningHere = activeRoomId == roomId,
                    ) { stateKey -> withContext(Dispatchers.IO) { room.sendStateEventRaw(CALL_MEMBER_STATE, stateKey, "{}", null) } }
                }
            }
        }.onFailure { Timber.w(it, "Couldn't take back a call membership left behind") }
    }

    private suspend fun shareKeyForRing(roomId: String, rings: Boolean) = shareRoomKeyAhead(
        rings,
        encrypted = { isEncrypted(roomId) },
        send = {
            checkNotNull(client.getRoom(roomId)).use { it.sendDelayedEvent(ROOM_KEY_AHEAD_TYPE, "{}", ROOM_KEY_AHEAD_DELAY_MS.toULong()) }
        },
        cancel = { client.updateDelayedEvent(it, DelayedEventUpdateAction.CANCEL) },
        errcode = { (it as? ClientException.MatrixApi)?.code },
        shared = { CallTimings.shared.reached("room key shared ahead") },
    )

    /** Whether what is said in the room is encrypted; null when the room, or that, isn't known yet. */
    private suspend fun isEncrypted(roomId: String): Boolean? =
        client.getRoom(roomId)?.use { room -> withTimeoutOrNull(ROOM_TIMEOUT_MS) { room.encryptionUpdates(ElementCallDispatchers.Default).first() } }

    /** The call as Android shows it: the other person in a 1:1 conversation, the group's name otherwise. */
    private suspend fun systemCall(roomId: String, video: Boolean, direct: Deferred<Boolean?>): SystemCall = withContext(Dispatchers.IO) {
        // Watches and cars show it, so it says no more than a notification may; hidden, the room
        // needn't be read at all.
        if (AppLock.rules(account).contentFor(roomId) == NotificationContent.Hidden) {
            return@withContext SystemCall(roomId, str(R.string.samtal_call), null, video, incoming = false, accountId = accountId)
        }
        val room = runCatching { client.getRoom(roomId) }.getOrNull()
        room.use {
            val name = runCatching { room?.displayName() }.getOrNull()?.takeIf { it.isNotBlank() } ?: str(R.string.samtal_call)
            // The 1:1 read is already running beside the rest; it isn't made again here.
            val peer = if (direct.await() == true) runCatching { room?.heroes()?.firstOrNull()?.userId }.getOrNull() else null
            SystemCall(roomId, name, peer, video, incoming = false, accountId = accountId)
        }
    }

    override fun close() {
        activeRoomId?.let { telecom.end(account.accountKey(it), SystemCallEnd.Local) }
        CallInProgress.session.compareAndSet(this, null)
        stack.close()
        sessionScope.cancel()
    }

    private inner class Lifecycle : ElementCallLifecycleListener {
        override val isAppInForeground: Flow<Boolean> get() = screenVisible

        override fun onCallStarted(callData: ElementCallData) {
            val roomId = callData.roomId.value
            // Joining here answers whatever rings for this room.
            IncomingCalls.stop(account, roomId, end = null)
        }

        override fun onCallJoined(callData: ElementCallData) {
            IncomingCalls.stop(account, callData.roomId.value, end = null)
        }

        override fun onCallEnded(callData: ElementCallData?, reason: ElementCallEndReason) {
            answeringRoomId = null
            if (reason == ElementCallEndReason.CONNECTION_CLOSED) backend.forget()
            clearStarting(callData?.roomId?.value)
            callData?.let { mediaAhead.giveUp(it.roomId.value) }
            callEndNotice(reason)?.let(_notices::tryEmit)
            callData?.let { telecom.end(account.accountKey(it.roomId.value), if (reason == ElementCallEndReason.LEFT) SystemCallEnd.Local else SystemCallEnd.Remote) }
        }
    }

    private companion object {
        const val TAG = "SendCalls"
        const val HANG_UP_TIMEOUT_MS = 10_000L
        val RING_LIFETIME = 60.seconds
        const val ROOM_TIMEOUT_MS = 5_000L
        const val CALL_MEMBER_STATE = "org.matrix.msc3401.call.member"
    }
}

/** Voice or video as Element Call settled it, or as it was asked for until then. */
internal val ElementCallSnapshot.video: Boolean get() = (settledIntent ?: callData.intent) == MatrixRtcCallIntent.VIDEO

/** How a call that wasn't hung up here ended, where there is something to say about it. */
internal fun callEndNotice(reason: ElementCallEndReason): String? = when (reason) {
    ElementCallEndReason.DECLINED -> str(R.string.call_declined)
    ElementCallEndReason.UNANSWERED -> str(R.string.no_answer)
    ElementCallEndReason.RING_NOT_SENT -> str(R.string.the_call_couldnt_be_placed)
    ElementCallEndReason.CONNECTION_CLOSED -> str(R.string.the_connection_was_lost)
    ElementCallEndReason.LEFT, ElementCallEndReason.OTHERS_LEFT, ElementCallEndReason.EMPTY, ElementCallEndReason.SLOT_CLOSED -> null
}

/** The items a timeline diff adds or replaces. */
internal fun timelineDiffItems(diff: TimelineDiff): List<TimelineItem> = when (diff) {
    is TimelineDiff.Reset -> diff.values
    is TimelineDiff.Append -> diff.values
    is TimelineDiff.PushBack -> listOf(diff.value)
    is TimelineDiff.PushFront -> listOf(diff.value)
    is TimelineDiff.Insert -> listOf(diff.value)
    is TimelineDiff.Set -> listOf(diff.value)
    else -> emptyList()
}
