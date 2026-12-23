package dev.send.matrix.calls

import android.os.SystemClock
import android.util.Log
import io.element.android.call.impl.rtc.MatrixRtcNative
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.matrix.rtc.FfiOpenIdToken
import org.matrix.rtc.MatrixBackend

/** What Send adds to the RTC core (dev/rtc-core/patches); the core as published lacks it. */
internal object MediaAheadCore {
    /** False if the call will get its media another way, so that nothing can be made ahead. */
    @JvmStatic external fun connect(
        transports: String,
        userId: String,
        deviceId: String,
        roomId: String,
        encrypted: Boolean,
        accessToken: String,
        tokenType: String,
        serverName: String,
        expiresInSecs: Long,
    ): Boolean

    @JvmStatic external fun drop(roomId: String, deviceId: String)
}

/**
 * Connects to the media server before there is a call: while the phone rings, or beside the signalling once Call is
 * tapped. That is most of the wait after Answer, and the call takes the connection over. Nothing is sent or received on
 * it until then, and the others aren't told. It goes to the own homeserver's media server only, never to a caller's.
 */
internal class MediaAhead(
    private val backend: MatrixBackend,
    private val scope: CoroutineScope,
    /** Whether calls in this room are encrypted; null if that can't be told. */
    private val isEncrypted: suspend (roomId: String) -> Boolean?,
    private val core: Core = NativeCore,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    /** [MediaAheadCore], once it is loaded. */
    interface Core {
        /** Whether this build has Send's copy of the core; loads it. */
        fun isThere(): Boolean
        fun connect(transports: String, userId: String, deviceId: String, roomId: String, encrypted: Boolean, token: FfiOpenIdToken): Boolean
        fun drop(roomId: String, deviceId: String)
    }

    private class Expected(val roomId: String, val since: Long) {
        var made = false
    }

    private val lock = Any()
    private var expected: Expected? = null

    /** A call in [roomId] is likely: it rings, or was asked for. */
    fun connect(roomId: String) {
        val call = synchronized(lock) {
            if (expected?.let { it.roomId == roomId && now() - it.since < HELD_MS } == true) return
            Expected(roomId, now()).also { expected = it }
        }
        scope.launch(dispatcher) {
            try {
                if (!core.isThere()) return@launch
                val encrypted = isEncrypted(roomId) ?: return@launch
                val transports = backend.rtcTransports()
                if (!call.stands()) return@launch
                val token = backend.openidToken()
                // Held, so that a call given up meanwhile doesn't leave a connection behind.
                synchronized(lock) {
                    if (expected === call) call.made = core.connect(transports, backend.ownUserId(), backend.ownDeviceId(), roomId, encrypted, token)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // The call connects by itself then.
                Log.i(TAG, "Not connected ahead of the call", error)
            }
        }
    }

    /** No call in [roomId] after all, or it is over. A connection that a call has taken over is the call's to close. */
    fun giveUp(roomId: String) = synchronized(lock) {
        val call = expected?.takeIf { it.roomId == roomId } ?: return
        expected = null
        if (call.made) core.drop(roomId, backend.ownDeviceId())
    }

    private fun Expected.stands() = synchronized(lock) { expected === this }

    private object NativeCore : Core {
        private val there: Boolean by lazy {
            try {
                MatrixRtcNative.ensureInitialized()
                MediaAheadCore.drop("", "")
                true
            } catch (_: UnsatisfiedLinkError) {
                Log.i(TAG, "This build has the published RTC core: calls connect after Answer")
                false
            }
        }

        override fun isThere() = there

        override fun connect(transports: String, userId: String, deviceId: String, roomId: String, encrypted: Boolean, token: FfiOpenIdToken) =
            MediaAheadCore.connect(
                transports, userId, deviceId, roomId, encrypted,
                token.accessToken, token.tokenType, token.matrixServerName, token.expiresInSecs.toLong(),
            )

        override fun drop(roomId: String, deviceId: String) = MediaAheadCore.drop(roomId, deviceId)
    }

    private companion object {
        const val TAG = "SendCalls"
        /** The core closes what no call has taken after 120 s (ahead.rs). */
        const val HELD_MS = 110_000L
    }
}
