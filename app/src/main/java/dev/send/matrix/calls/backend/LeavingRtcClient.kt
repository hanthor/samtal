package dev.send.matrix.calls.backend

import android.content.Context
import dev.send.matrix.calls.CallTimings
import io.element.android.call.api.rtc.MatrixRtcCall
import io.element.android.call.api.rtc.MatrixRtcCallEvent
import io.element.android.call.api.rtc.MatrixRtcCallIntent
import io.element.android.call.api.rtc.MatrixRtcCallKind
import io.element.android.call.api.rtc.MatrixRtcCallStatus
import io.element.android.call.api.rtc.MatrixRtcClient
import io.element.android.call.api.rtc.MatrixRtcFrameEncryptionState
import io.element.android.call.api.rtc.MatrixRtcLeaveReason
import io.element.android.call.api.rtc.MatrixRtcLocalCamera
import io.element.android.call.api.rtc.MatrixRtcMediaPhase
import io.element.android.call.api.rtc.MatrixRtcMediaSession
import io.element.android.call.api.rtc.MatrixRtcMembershipFormat
import io.element.android.call.api.rtc.MatrixRtcRoom
import io.element.android.call.api.rtc.MatrixRtcVideoCodec
import io.element.android.call.api.rtc.id.RoomId
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.matrix.rtc.MatrixBackend

/**
 * Element Call's client, made to leave the media server whenever a call ends.
 *
 * The core (matrix-rtc-android 0.6.1) connects to the media server in the background. A call that ends meanwhile, hung
 * up or declined at once, stops the core's engine first, and nothing closes the connection that then comes up: the
 * phone stays in the call on the server, with its microphone's track (silent: recording has stopped), until the process
 * dies. Disconnecting once more after it is up does close it, so [LeavingMedia] goes on doing that for a while.
 */
internal class LeavingRtcClient(
    private val client: MatrixRtcClient,
    private val scope: CoroutineScope = lastingScope,
) : MatrixRtcClient by client {
    override suspend fun room(roomId: RoomId, format: MatrixRtcMembershipFormat): Result<MatrixRtcRoom> =
        client.room(roomId, format).map { LeavingRoom(it, scope) }

    companion object {
        /** Outlives the Matrix session, which signing out ends together with its call. */
        private val lastingScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        fun create(context: Context, backend: MatrixBackend, sessionScope: CoroutineScope): MatrixRtcClient =
            LeavingRtcClient(RtcClients.rust(context.applicationContext, backend, sessionScope))
    }
}

private class LeavingRoom(private val room: MatrixRtcRoom, private val scope: CoroutineScope) : MatrixRtcRoom by room {
    override suspend fun joinCall(kind: MatrixRtcCallKind, intent: MatrixRtcCallIntent, applicationSlotId: String?): Result<MatrixRtcCall> =
        room.joinCall(kind, intent, applicationSlotId).map { LeavingCall(it, scope) }
}

private class LeavingCall(private val call: MatrixRtcCall, private val scope: CoroutineScope) : MatrixRtcCall by call {
    private val lock = Any()
    private var media: LeavingMedia? = null
    private var over = false

    /**
     * Whether a media connection may still be on its way up behind the call's back: true until the
     * core says it is up, and true again if it goes back to connecting (a reconnect is a fresh
     * connection that can come up after the hang-up, like the first). Ending after being up leaves
     * it false: that connection is the one disconnecting closes.
     */
    private val ghostPossible = AtomicBoolean(true)
    private val watching = scope.launch {
        call.status.collect { status ->
            when {
                status.isMediaUp -> ghostPossible.set(false)
                status is MatrixRtcCallStatus.Connecting || status is MatrixRtcCallStatus.Calling -> ghostPossible.set(true)
                else -> Unit
            }
        }
    }

    override suspend fun connectMedia(
        camera: MatrixRtcLocalCamera,
        isSfuFallbackEnabled: Boolean,
        videoCodec: MatrixRtcVideoCodec,
        allowsLivekitGetToken: Boolean,
    ): Result<MatrixRtcMediaSession> {
        // Seen through even if the call ends meanwhile, or nobody would have the session to disconnect.
        val connected = withContext(NonCancellable) {
            call.connectMedia(camera, isSfuFallbackEnabled, videoCodec, allowsLivekitGetToken).map { session ->
                noteFirstSound(session)
                LeavingMedia(session, scope, ghostPossible::get).also { made -> if (synchronized(lock) { media = made; over }) made.release() }
            }
        }
        currentCoroutineContext().ensureActive()
        // The core connects to the media server behind the call's back, and says here when it is there.
        scope.launch { withTimeoutOrNull(1.minutes) { call.status.first { it.isMediaUp } }?.let { CallTimings.shared.reached("media server connected") } }
        return connected
    }

    /** Listens from the start: Element Call does so once the microphone is published, and by then the others may be heard already. */
    private fun noteFirstSound(session: MatrixRtcMediaSession) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(1.minutes) {
                session.events.firstOrNull { it is MatrixRtcCallEvent.FrameEncryption && it.state == MatrixRtcFrameEncryptionState.OK && it.memberId != session.localMemberId }
            }?.let { CallTimings.shared.reached("others' media decrypted") }
        }
    }

    override suspend fun leave(reason: MatrixRtcLeaveReason?): Result<Unit> = call.leave(reason).also { release() }

    override fun close() {
        call.close()
        release()
    }

    private fun release() {
        synchronized(lock) { over = true; media }?.release()
        watching.cancel()
    }
}

private val MatrixRtcCallStatus.isMediaUp: Boolean
    get() = this is MatrixRtcCallStatus.Connected || (this as? MatrixRtcCallStatus.Calling)?.media is MatrixRtcMediaPhase.Connected

private class LeavingMedia(
    private val session: MatrixRtcMediaSession,
    private val scope: CoroutineScope,
    private val ghostPossible: () -> Boolean,
) : MatrixRtcMediaSession by session {
    private val released = AtomicBoolean(false)

    override suspend fun disconnect(): Result<Unit> = session.disconnect().also { release() }

    /** Disconnects again and again until a connection still being made must have come up, or failed. */
    fun release() {
        if (!released.compareAndSet(false, true)) return
        val plan = leavingDisconnectPlan(ghostPossible())
        scope.launch {
            for (wait in plan) {
                session.disconnect()
                delay(wait)
            }
        }
    }
}

/**
 * The waits between the disconnects after a call ends, one disconnect per wait. A connection that
 * was up is closed by disconnecting it, so three tries over half a second are plenty; the long
 * tail (135 disconnects over two minutes, after every call) is only for a connection that may
 * still be coming up, which nothing else would ever close.
 */
internal fun leavingDisconnectPlan(ghostPossible: Boolean): List<kotlin.time.Duration> =
    if (!ghostPossible) List(3) { 250.milliseconds }
    // Mostly it is up within two seconds; on a bad network the core's four attempts can take a minute and a half.
    else List(20) { 250.milliseconds } + List(115) { 1.seconds }
