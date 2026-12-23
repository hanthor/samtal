package dev.send.matrix

import android.app.Application
import dev.send.matrix.calls.CallHeadStart
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rtc.FfiOpenIdToken
import org.matrix.rtc.MatrixBackend
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a call needs from the homeserver, asked ahead of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CallHeadStartTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var now = 0L

    @After fun tearDown() = scope.cancel()

    /** Answers the two requests that can be asked ahead; nothing here makes the others. */
    private class Homeserver : MatrixBackend by (
        Proxy.newProxyInstance(MatrixBackend::class.java.classLoader, arrayOf(MatrixBackend::class.java)) { _, method, _ -> error("${method.name} wasn't expected") } as MatrixBackend
        ) {
        val asked = mutableListOf<String>()
        var transports = """[{"type":"livekit"}]"""
        var down = false
        var slow: CompletableDeferred<Unit>? = null
        var validSeconds = 3_600

        override suspend fun rtcTransports(): String = answer("transports") { transports }

        override suspend fun openidToken(): FfiOpenIdToken =
            answer("token") { FfiOpenIdToken("token ${asked.count { it == "token" }}", "Bearer", "send.test", validSeconds.toULong()) }

        private suspend fun <T> answer(what: String, answer: () -> T): T {
            asked += what
            slow?.await()
            check(!down) { "The homeserver is down" }
            return answer()
        }
    }

    private val homeserver = Homeserver()
    private val calls = CallHeadStart(homeserver, scope, loadCore = {}, now = { now })

    @Test
    fun aPreparedCallAsksNothingAgain() = runBlocking {
        calls.prepare()
        calls.prepare()
        assertEquals(listOf("transports"), homeserver.asked)
        calls.expectCall()
        assertEquals(listOf("transports", "token"), homeserver.asked)
        assertEquals(homeserver.transports, calls.rtcTransports())
        assertEquals("token 1", calls.openidToken().accessToken)
        assertEquals(listOf("transports", "token"), homeserver.asked)
    }

    @Test
    fun withoutAHeadStartACallAsksItself() = runBlocking {
        assertEquals(homeserver.transports, calls.rtcTransports())
        assertEquals("token 1", calls.openidToken().accessToken)
    }

    @Test
    fun aTokenServesOnce() = runBlocking {
        calls.expectCall()
        assertEquals("token 1", calls.openidToken().accessToken)
        // Connecting again.
        assertEquals("token 2", calls.openidToken().accessToken)
    }

    @Test
    fun aTokenAboutToExpireIsLeftAlone() = runBlocking {
        homeserver.validSeconds = 90
        calls.expectCall()
        now += 40_000
        assertEquals("token 2", calls.openidToken().accessToken)
        homeserver.validSeconds = 3_600
        calls.expectCall()
        now += 11 * 60_000L
        assertEquals("token 4", calls.openidToken().accessToken)
    }

    @Test
    fun aCallWaitsForAnAnswerOnItsWay() = runBlocking {
        val slow = CompletableDeferred<Unit>().also { homeserver.slow = it }
        calls.prepare()
        val call = async(Dispatchers.Unconfined) { calls.rtcTransports() }
        assertFalse(call.isCompleted)
        slow.complete(Unit)
        assertEquals(homeserver.transports, call.await())
        assertEquals(listOf("transports"), homeserver.asked)
    }

    @Test
    fun whatFailedAheadIsAskedAgain() = runBlocking {
        homeserver.down = true
        calls.expectCall()
        homeserver.down = false
        assertEquals(homeserver.transports, calls.rtcTransports())
        assertEquals("token 2", calls.openidToken().accessToken)
        calls.prepare()
        assertEquals(3, homeserver.asked.count { it == "transports" })
        assertEquals(homeserver.transports, calls.rtcTransports())
        assertEquals(3, homeserver.asked.count { it == "transports" })
    }

    @Test
    fun aServerWithoutCallsIsAskedEachTime() = runBlocking {
        homeserver.transports = "[]"
        calls.prepare()
        homeserver.transports = """[{"type":"livekit","livekit_service_url":"https://new.example"}]"""
        assertEquals(homeserver.transports, calls.rtcTransports())
    }

    @Test
    fun mediaServersAreRenewedAndForgottenAfterAFailedCall() = runBlocking {
        calls.prepare()
        val old = homeserver.transports
        homeserver.transports = """[{"type":"livekit","livekit_service_url":"https://moved.example"}]"""
        now += 5 * 60_000L
        calls.prepare()
        assertEquals("still fresh", old, calls.rtcTransports())
        now += 6 * 60_000L
        val slow = CompletableDeferred<Unit>().also { homeserver.slow = it }
        calls.prepare()
        assertEquals("no waiting for the renewal", old, calls.rtcTransports())
        slow.complete(Unit)
        assertEquals(homeserver.transports, calls.rtcTransports())
        homeserver.transports = """[{"type":"livekit","livekit_service_url":"https://again.example"}]"""
        calls.forget()
        assertEquals(homeserver.transports, calls.rtcTransports())
        // An hour later nothing held counts.
        calls.prepare()
        homeserver.transports = old
        now += 61 * 60_000L
        assertEquals(old, calls.rtcTransports())
    }
}
