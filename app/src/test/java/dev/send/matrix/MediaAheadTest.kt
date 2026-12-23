package dev.send.matrix

import android.app.Application
import dev.send.matrix.calls.MediaAhead
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rtc.FfiOpenIdToken
import org.matrix.rtc.MatrixBackend
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The connection to the media server that is made while a call still rings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MediaAheadTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val done = mutableListOf<String>()
    private var now = 0L
    private var tokenSlow: CompletableDeferred<Unit>? = null
    private var there = true
    private var encrypted: Boolean? = true

    private val backend = object : MatrixBackend by (
        Proxy.newProxyInstance(MatrixBackend::class.java.classLoader, arrayOf(MatrixBackend::class.java)) { _, method, _ -> error("${method.name} wasn't expected") } as MatrixBackend
        ) {
        override fun ownUserId() = "@alice:send.test"
        override fun ownDeviceId() = "PHONE"
        override suspend fun rtcTransports() = "[]"
        override suspend fun openidToken(): FfiOpenIdToken {
            tokenSlow?.await()
            done += "token"
            return FfiOpenIdToken("token", "Bearer", "send.test", 3_600uL)
        }
    }

    private val core = object : MediaAhead.Core {
        override fun isThere() = there
        override fun connect(transports: String, userId: String, deviceId: String, roomId: String, encrypted: Boolean, token: FfiOpenIdToken): Boolean {
            done += "connect $roomId as $userId $deviceId, encrypted=$encrypted"
            return true
        }
        override fun drop(roomId: String, deviceId: String) { done += "drop $roomId $deviceId" }
    }

    private val ahead = MediaAhead(backend, scope, { encrypted }, core, Dispatchers.Unconfined) { now }

    @After fun tearDown() = scope.cancel()

    @Test
    fun aRingAndItsAnswerMakeOneConnection() {
        ahead.connect("!dm")
        ahead.connect("!dm")
        assertEquals(listOf("token", "connect !dm as @alice:send.test PHONE, encrypted=true"), done)
        done.clear()
        // By then the core has closed what nobody took.
        now += 115_000
        ahead.connect("!dm")
        assertEquals(2, done.size)
    }

    @Test
    fun aCallThatEndedIsConnectedAnewNextTime() {
        ahead.connect("!dm")
        done.clear()
        ahead.giveUp("!other")
        assertEquals(emptyList<String>(), done)
        ahead.giveUp("!dm")
        assertEquals(listOf("drop !dm PHONE"), done)
        ahead.connect("!dm")
        assertEquals(listOf("drop !dm PHONE", "token", "connect !dm as @alice:send.test PHONE, encrypted=true"), done)
    }

    @Test
    fun aRingThatStopsMeanwhileIsNotConnected() {
        val slow = CompletableDeferred<Unit>().also { tokenSlow = it }
        ahead.connect("!dm")
        ahead.giveUp("!dm")
        slow.complete(Unit)
        assertEquals(listOf("token"), done)
    }

    @Test
    fun withoutSendsCopyOfTheCoreNothingIsAsked() {
        there = false
        ahead.connect("!dm")
        ahead.giveUp("!dm")
        assertEquals(emptyList<String>(), done)
    }

    @Test
    fun aRoomThatMayBeEncryptedIsLeftToTheCall() {
        encrypted = null
        ahead.connect("!dm")
        assertEquals(emptyList<String>(), done)
        encrypted = false
        ahead.connect("!open")
        assertEquals("connect !open as @alice:send.test PHONE, encrypted=false", done.last())
    }
}
