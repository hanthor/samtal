package dev.send.matrix

import androidx.core.telecom.CallEndpointCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.send.matrix.calls.SystemCall
import dev.send.matrix.calls.SystemCallEnd
import dev.send.matrix.calls.SystemCallRequests
import dev.send.matrix.calls.TelecomCalls
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** [TelecomCalls] against the device's own Telecom service: calls are taken, routed and let go. */
@RunWith(AndroidJUnit4::class)
class TelecomCallsTest {
    @get:Rule(order = -1)
    val evidence = TelecomEvidence()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val asked = CopyOnWriteArrayList<String>()
    private val calls = TelecomCalls(
        TelecomCalls.systemRegistrar(InstrumentationRegistry.getInstrumentation().targetContext),
        scope,
        object : SystemCallRequests {
            override fun onAnswer(call: SystemCall) { asked += "answer" }
            override fun onDisconnect(call: SystemCall, ringing: Boolean) { asked += "disconnect" }
            override fun onMuted(call: SystemCall, muted: Boolean) { asked += "mute $muted" }
        },
    )
    private val call = SystemCall("!telecom:example.org", "Maya", "@maya:example.org", video = false, incoming = false)

    /** Telecom must hold none of these calls any more: one left behind would keep out every later call of this process. */
    @After
    fun tearDown() {
        evidence.tearingDown()
        try {
            runBlocking { withTimeout(10_000) { while (!calls.idle) delay(50) } }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun anOutgoingCallRunsAndRoutes() = runBlocking {
        assertTrue("Telecom took the call", calls.start(call))
        calls.connected(call.roomId)
        val audio = checkNotNull(calls.audio(call.roomId))
        val endpoints = withTimeout(10_000) { audio.endpoints.first { it.isNotEmpty() } }
        assertNotNull(withTimeout(10_000) { audio.current.first { it != null } })
        endpoints.firstOrNull { it.type == CallEndpointCompat.TYPE_SPEAKER }?.let { speaker ->
            audio.request(speaker)
            withTimeout(10_000) { audio.current.first { it?.type == CallEndpointCompat.TYPE_SPEAKER } }
        }
        end()
    }

    @Test
    fun aRingIsAnsweredOnce() = runBlocking {
        calls.ring(call)
        assertTrue(calls.start(call))
        assertNotNull(calls.audio(call.roomId))
        end()
        // Hanging up in Send isn't something the system asked for.
        assertEquals(emptyList<String>(), asked.toList())
    }

    private suspend fun end() {
        calls.end(call.roomId, SystemCallEnd.Local)
        withTimeout(10_000) { while (calls.contains(call.roomId)) delay(50) }
        // The same room can be called again straight away.
        assertTrue(calls.start(call))
        calls.end(call.roomId, SystemCallEnd.Local)
    }
}
