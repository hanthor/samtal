package dev.send.matrix

import dev.send.matrix.calls.probeBeside
import dev.send.matrix.calls.probeConnection
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColdRingConnectionTest {
    private var now = 1_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun settle() = runBlocking { withTimeout(5_000) { scope.coroutineContext[Job]!!.children.toList().joinAll() } }

    @Test
    fun nobodyIsProbedWithoutDetailedLogging() {
        var probed = false
        scope.probeBeside(detailed = false) { probed = true }
        settle()
        assertFalse(probed)
    }

    @Test
    fun detailedLoggingProbes() {
        var probed = false
        scope.probeBeside(detailed = true) { probed = true }
        settle()
        assertTrue(probed)
    }

    @Test
    fun aHangingProbeHoldsNothingUp() {
        val never = CompletableDeferred<Unit>()
        // Returns at once: the restore that called it goes on.
        scope.probeBeside(detailed = true) { never.await() }
        assertFalse(never.isCompleted)
        never.complete(Unit)
        settle()
    }

    @Test
    fun theProbeTimesEachPartAndNamesNobody() {
        ServerSocket(0).use { server ->
            thread {
                server.accept().use { socket ->
                    socket.getInputStream().bufferedReader().readLine()
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
                }
            }
            val log = mutableListOf<String>()
            probeConnection("http://localhost:${server.localPort}", { now.also { now += 10 } }, log::add)
            assertEquals(listOf("probe: dns 10 ms", "probe: tcp 10 ms", "probe: first response 10 ms"), log)
        }
    }

    @Test
    fun aFailedProbeSaysWhereWithoutNamingTheServer() {
        ServerSocket(0).use { server ->
            // Answers a TLS hello with something that isn't TLS.
            thread { server.accept().use { it.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray()) } }
            val log = mutableListOf<String>()
            probeConnection("https://localhost:${server.localPort}", { now }, log::add)
            assertEquals(listOf("probe: dns 0 ms", "probe: tcp 0 ms"), log.dropLast(1))
            assertTrue(log.last(), log.last().startsWith("probe: tls failed after 0 ms ("))
            assertFalse(log.last(), "localhost" in log.last())
        }
    }
}
