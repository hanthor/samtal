package dev.send.matrix

import dev.send.matrix.calls.backend.LeavingRtcClient
import io.element.android.call.api.rtc.MatrixRtcCall
import io.element.android.call.api.rtc.MatrixRtcCallEvent
import io.element.android.call.api.rtc.MatrixRtcCallIntent
import io.element.android.call.api.rtc.MatrixRtcCallKind
import io.element.android.call.api.rtc.MatrixRtcCallStatus
import io.element.android.call.api.rtc.MatrixRtcClient
import io.element.android.call.api.rtc.MatrixRtcLeaveReason
import io.element.android.call.api.rtc.MatrixRtcLocalCamera
import io.element.android.call.api.rtc.MatrixRtcMediaSession
import io.element.android.call.api.rtc.MatrixRtcMembershipFormat
import io.element.android.call.api.rtc.MatrixRtcRoom
import io.element.android.call.api.rtc.MatrixRtcVideoCodec
import io.element.android.call.api.rtc.id.RoomId
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [LeavingRtcClient] over a core that, like the real one, can't close a connection it is still making. */
class LeavingRtcClientTest {
    private val scope = CoroutineScope(Dispatchers.Default)
    private val server = Server()
    private val camera = unused<MatrixRtcLocalCamera>()

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun aConnectionThatComesUpAfterHangingUpIsClosed() = runBlocking {
        val media = join().connectMedia(camera).getOrThrow()
        media.disconnect()
        server.connected = true
        awaitLeft()
    }

    @Test
    fun aCallThatEndsWhileItsMediaIsMadeLeavesToo() = runBlocking {
        val gate = CompletableDeferred<Unit>().also { server.attaching = it }
        val call = join()
        val connecting = launch(Dispatchers.Default) { call.connectMedia(camera) }
        withTimeout(5_000) { server.asked.await() }
        // Nobody is handed the session, and the call is closed before there is one.
        connecting.cancel()
        call.leave(null)
        call.close()
        gate.complete(Unit)
        connecting.join()
        server.connected = true
        awaitLeft()
    }

    @Test
    fun aCallWhoseMediaWasUpIsDisconnectedAFewTimesAndNoMore() = runBlocking {
        val media = join().connectMedia(camera).getOrThrow()
        server.connected = true
        server.status.value = MatrixRtcCallStatus.Connected(sinceMs = 0, degraded = false)
        delay(100)
        media.disconnect()
        // The disconnect itself plus the short plan, then silence: no two-minute tail.
        delay(1_500)
        assertEquals(4, server.disconnects)
        assertFalse(server.connected)
    }

    @Test
    fun aCallWhoseMediaNeverCameUpKeepsDisconnecting() = runBlocking {
        val media = join().connectMedia(camera).getOrThrow()
        media.disconnect()
        server.connected = true
        awaitLeft()
        // Still in the quick phase of the long plan, well past the short one's three tries.
        delay(1_000)
        assertTrue(server.disconnects > 4)
    }

    @Test
    fun aRunningCallIsLeftAlone() = runBlocking {
        val media = join().connectMedia(camera).getOrThrow()
        server.connected = true
        delay(600)
        assertTrue(server.connected)
        media.disconnect()
        assertFalse(server.connected)
    }

    private suspend fun join(): MatrixRtcCall = LeavingRtcClient(server.client, scope)
        .room(RoomId("!room:send.test"), MatrixRtcMembershipFormat.MSC).getOrThrow()
        .joinCall(MatrixRtcCallKind.Group(notify = null), MatrixRtcCallIntent.AUDIO).getOrThrow()

    private suspend fun awaitLeft() = withTimeout(5_000) { while (server.connected) delay(20) }

    private class Server {
        @Volatile var connected = false
        @Volatile var disconnects = 0
        val status = MutableStateFlow<MatrixRtcCallStatus>(MatrixRtcCallStatus.Connecting)
        var attaching: CompletableDeferred<Unit>? = null
        val asked = CompletableDeferred<Unit>()

        private val media = object : MatrixRtcMediaSession by unused() {
            override val events = emptyFlow<MatrixRtcCallEvent>()
            override suspend fun disconnect(): Result<Unit> = Result.success(Unit).also { connected = false; disconnects++ }
        }
        private val call = object : MatrixRtcCall by unused() {
            override val status get() = this@Server.status

            override suspend fun connectMedia(
                camera: MatrixRtcLocalCamera,
                isSfuFallbackEnabled: Boolean,
                videoCodec: MatrixRtcVideoCodec,
                allowsLivekitGetToken: Boolean,
            ): Result<MatrixRtcMediaSession> {
                asked.complete(Unit)
                attaching?.await()
                return Result.success(media)
            }

            override suspend fun leave(reason: MatrixRtcLeaveReason?): Result<Unit> = Result.success(Unit)
            override fun close() = Unit
        }
        private val room = object : MatrixRtcRoom by unused() {
            override suspend fun joinCall(kind: MatrixRtcCallKind, intent: MatrixRtcCallIntent, applicationSlotId: String?) = Result.success(call as MatrixRtcCall)
        }
        val client = object : MatrixRtcClient by unused() {
            override suspend fun room(roomId: RoomId, format: MatrixRtcMembershipFormat) = Result.success(room as MatrixRtcRoom)
        }
    }

    private companion object {
        inline fun <reified T : Any> unused(): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> error("${method.name} isn't expected") } as T
    }
}
