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
 * A push that finds Send closed warms a connection while the session is restored. The pushed events here don't exist:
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
    fun theSessionIsRestoredOnlyAfterWhatRunsBesideItHasStarted() {
        signInAndClose()
        var sessionOpenAlready: Boolean? = null
        val restored = runBlocking { repository.restore { sdk, _ -> sessionOpenAlready = runCatching { sdk.userId() }.isSuccess } }
        assertTrue(restored)
        assertEquals(false, sessionOpenAlready)
    }

    @Test
    fun aPushWarmsTheConnectionAndProbesOnlyWithDetailedLogging() {
        signInAndClose()
        shellCommand("setprop log.tag.${CallTimings.TAG} INFO")
        val probesBefore = probeLines().size
        pushed("quiet")
        // A probe would have started with the warm-up; time for it to have said something.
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

    /** What a push does with its event, and the warm-up it starts on the way. */
    private fun pushed(what: String) {
        val event = "\$cold-ring-$what-${System.nanoTime()}"
        CallTimings.shared.arrived(event, "push")
        // Reading an event there isn't may fail.
        runBlocking { runCatching { withTimeout(60_000) { NotificationRouter.fetchAndRoute(context, "!nowhere:send.test", event) } } }
        fun steps() = CallTimings.shared.ringSteps(event).map { it.name }
        waitUntil("the warm-up", { "${steps()}" }) { "warm-up over" in steps() }
        assertTrue("${steps()}", "session open" in steps())
        assertTrue("${steps()}", steps().indexOf("warm-up sent") in 0 until steps().indexOf("session open"))
    }

    private fun probeLines() = shellCommand("logcat -d -s ${CallTimings.TAG}").lines().filter { "probe: " in it }
}
