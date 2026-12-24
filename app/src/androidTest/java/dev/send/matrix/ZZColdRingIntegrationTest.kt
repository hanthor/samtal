package dev.send.matrix

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dev.send.matrix.calls.CallTimings
import dev.send.matrix.notifications.NotificationRouter
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A push that finds Send closed probes the homeserver, only with detailed logging. The pushed events here don't exist:
 * what is looked at happens before an event is read, whatever it turns out to be.
 */
@RunWith(AndroidJUnit4::class)
class ZZColdRingIntegrationTest {
    @get:Rule(order = 0)
    val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val repository get() = MatrixRepository.get(context)

    @After
    fun closeSend() {
        shellCommand("setprop log.tag.${CallTimings.TAG} INFO")
        // The next test starts from the session on disk, with sync.
        runBlocking { repository.close() }
    }

    @Test
    fun onlyAColdRestoreTellsTheHomeserver() {
        signInAndClose()
        val told = mutableListOf<String>()
        repeat(2) { assertTrue(runBlocking { repository.restore { told += it } }) }
        assertEquals(1, told.size)
        assertTrue(told.single(), told.single().startsWith("http"))
    }

    @Test
    fun aPushProbesOnlyWithDetailedLogging() {
        signInAndClose()
        shellCommand("setprop log.tag.${CallTimings.TAG} INFO")
        val probesBefore = probeLines().size
        pushed("quiet")
        // Time for a probe to have said something, had one started.
        Thread.sleep(2_000)
        assertEquals(probesBefore, probeLines().size)

        runBlocking { repository.close() }
        shellCommand("setprop log.tag.${CallTimings.TAG} DEBUG")
        pushed("detailed")
        waitUntil("the probe's last line", { probeLines().joinToString("\n") }) {
            probeLines().drop(probesBefore).any { "probe: first response" in it }
        }
    }

    private fun signInAndClose() {
        composeRule.signInAsAliceIfNeeded()
        composeRule.waitUntil(timeoutMillis = 60_000) { repository.account.value != null }
        composeRule.leaveApp()
        // What a closed process leaves behind: the session on disk.
        runBlocking { repository.close() }
    }

    /** What a push does with its event, from a closed Send. */
    private fun pushed(what: String) {
        val event = "\$cold-ring-$what-${System.nanoTime()}"
        CallTimings.shared.arrived(event, "push")
        // Reading an event there isn't may fail.
        runBlocking { runCatching { withTimeout(60_000) { NotificationRouter.fetchAndRoute(context, "!nowhere:send.test", event) } } }
        val steps = CallTimings.shared.ringSteps(event).map { it.name }
        assertTrue("$steps", "session open" in steps)
    }

    private fun probeLines() = shellCommand("logcat -d -s ${CallTimings.TAG}").lines().filter { "probe: " in it }
}
