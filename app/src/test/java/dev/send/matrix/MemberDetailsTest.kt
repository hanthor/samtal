package dev.send.matrix

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pictures and names asked for on the side, with a stand-in for the homeserver. */
class MemberDetailsTest {
    @Test
    fun aFewAreAskedForAtATimeAndEachIsAskedOnce() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val now = AtomicInteger()
            val most = AtomicInteger()
            val asked = ConcurrentLinkedQueue<String>()
            val arrived = CountDownLatch(24)
            val details = MemberDetails(
                scope,
                fetch = { roomId, _ ->
                    asked += roomId
                    val askingNow = now.incrementAndGet()
                    most.updateAndGet { maxOf(it, askingNow) }
                    delay(50)
                    now.decrementAndGet()
                    "picture of $roomId"
                },
                arrived = { arrived.countDown() },
            )
            for (room in 0 until 24) {
                assertNull(details.of("!$room", "@ada:example.org"))
                // Asked again while it is on its way: still one request.
                assertNull(details.of("!$room", "@ada:example.org"))
            }
            assertTrue("all arrived", arrived.await(10, TimeUnit.SECONDS))
            assertEquals(24, asked.size)
            assertTrue("asked ${most.get()} at a time", most.get() in 2..8)
            assertEquals("picture of !3", details.of("!3", "@ada:example.org"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun nothingToShowIsNotAskedForAgain() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val asked = AtomicInteger()
            val details = MemberDetails(scope, fetch = { _, _ -> asked.incrementAndGet(); null }, arrived = { error("nothing arrived") })
            assertNull(details.of("!a", "@ada:example.org"))
            Thread.sleep(200)
            assertNull(details.of("!a", "@ada:example.org"))
            Thread.sleep(200)
            assertEquals(1, asked.get())
        } finally {
            scope.cancel()
        }
    }
}
