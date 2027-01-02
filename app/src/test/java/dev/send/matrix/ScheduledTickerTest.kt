package dev.send.matrix

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The open app's scheduled-send ticker: asleep while nothing is due, awake when something is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class ScheduledTickerTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val scopes = mutableListOf<CoroutineScope>()

    private inner class Queue(@Volatile var failing: Boolean = false) : ScheduledSender {
        val attempts = Collections.synchronizedList(mutableListOf<String>())
        override suspend fun enqueue(message: ScheduledMessage, part: ScheduledPart) {
            attempts += part.text.orEmpty()
            if (failing) error("the queue would not take it")
        }
        override suspend fun wasEnqueued(message: ScheduledMessage, part: ScheduledPart) = false
        override suspend fun awaitSent(message: ScheduledMessage) = true
    }

    private fun start(queue: Queue): ScheduledMessages {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        return ScheduledMessages(context, queue, scope)
    }

    private fun until(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(what, condition())
    }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        context.getSharedPreferences("scheduled_messages", 0).edit().clear().commit()
    }

    @After
    fun tearDown() = scopes.forEach { it.cancel() }

    @Test
    fun howLongTheTickerMaySleep() {
        val now = 1_800_000_000_000L
        fun message(sendAt: Long, failed: Boolean = false) =
            ScheduledMessage("id-$sendAt-$failed", "!a:x", "Later", sendAt, now, failed = failed)
        assertNull("nothing scheduled", ScheduledMessages.foregroundWaitMs(emptyList(), now))
        assertNull("only a failed one", ScheduledMessages.foregroundWaitMs(listOf(message(now - 1, failed = true)), now))
        assertEquals(0L, ScheduledMessages.foregroundWaitMs(listOf(message(now)), now))
        assertEquals("overdue", 0L, ScheduledMessages.foregroundWaitMs(listOf(message(now - 60_000)), now))
        assertEquals(90_000L, ScheduledMessages.foregroundWaitMs(listOf(message(now + 90_000)), now))
        assertEquals(
            "a failed one does not shorten the wait for a later one",
            90_000L,
            ScheduledMessages.foregroundWaitMs(listOf(message(now - 1, failed = true), message(now + 90_000)), now),
        )
        assertEquals(
            "a year out is slept through, not polled",
            365L * 86_400_000,
            ScheduledMessages.foregroundWaitMs(listOf(message(now + 365L * 86_400_000)), now),
        )
    }

    @Test
    fun asleepWhileEmptyThenSendsWhatIsScheduled() {
        val queue = Queue()
        val store = start(queue)
        store.onForeground(true)
        Thread.sleep(300)
        assertTrue("nothing to send", queue.attempts.isEmpty())
        store.schedule("!a:x", "soon", System.currentTimeMillis() + 250)
        until("sent as it came due, without waiting for a tick") { queue.attempts == listOf("soon") }
        store.onForeground(false)
    }

    @Test
    fun broughtForwardWhileAsleep() {
        val queue = Queue()
        val store = start(queue)
        val later = store.schedule("!a:x", "later", System.currentTimeMillis() + 60_000)
        store.onForeground(true)
        Thread.sleep(300)
        assertTrue("not sent early", queue.attempts.isEmpty())
        store.update(later.id, "later", System.currentTimeMillis() - 1)
        until("the update woke the ticker") { queue.attempts == listOf("later") }
        store.onForeground(false)
    }

    @Test
    fun handingOverRetriesBackOffToFiveMinutes() {
        // Every 5 s for as long as the app stayed open was 720 tries an hour per account; backing off
        // settles at 12 an hour. The first retry is still after the old tick, so a brief failure is
        // retried as promptly as before.
        assertEquals(ScheduledMessages.FOREGROUND_TICK_MS, ScheduledMessages.foregroundRetryDelayMs(0))
        assertEquals(
            listOf(5L, 10L, 20L, 40L, 80L, 160L, 300L, 300L),
            (0..7).map { ScheduledMessages.foregroundRetryDelayMs(it) / 1000 },
        )
    }

    @Test
    fun aDueMessageThatCannotBeHandedOverIsRetriedOnTheTickNotInASpin() {
        val queue = Queue(failing = true)
        val store = start(queue)
        store.schedule("!a:x", "stuck", System.currentTimeMillis() - 1)
        store.onForeground(true)
        until("tried once") { queue.attempts.size == 1 }
        Thread.sleep(1_200)
        assertEquals("still waiting for the retry tick", 1, queue.attempts.size)
        store.onForeground(false)
    }
}
