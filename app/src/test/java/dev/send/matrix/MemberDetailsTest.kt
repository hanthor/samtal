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
import org.junit.Assert.assertFalse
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
    fun aSlowOrFailingAskDoesNotHoldUpTheRest() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val asked = ConcurrentLinkedQueue<String>()
            val arrivedRooms = ConcurrentLinkedQueue<String>()
            val fast = CountDownLatch(12)
            val slow = CountDownLatch(1)
            val later = CountDownLatch(1)
            val details = MemberDetails(
                scope,
                fetch = { roomId, _ ->
                    asked += roomId
                    when {
                        roomId == "!slow" -> {
                            delay(1_500)
                            "picture of $roomId"
                        }
                        roomId.startsWith("!dropped") -> error("connection dropped")
                        else -> "picture of $roomId"
                    }
                },
                arrived = { roomId ->
                    arrivedRooms += roomId
                    when (roomId) {
                        "!slow" -> slow.countDown()
                        "!later" -> later.countDown()
                        else -> fast.countDown()
                    }
                },
            )
            // The slow one and the dropped ones between them take every place at first.
            assertNull(details.of("!slow", "@ada:example.org"))
            for (room in 0 until 7) assertNull(details.of("!dropped$room", "@ada:example.org"))
            for (room in 0 until 12) assertNull(details.of("!fast$room", "@ada:example.org"))
            // Those behind them arrive without waiting for the slow one, and the failures free their places.
            assertTrue("fast ones arrived", fast.await(10, TimeUnit.SECONDS))
            assertTrue("slow one still on its way", "!slow" !in arrivedRooms)
            assertTrue("slow one arrived", slow.await(10, TimeUnit.SECONDS))
            // A dropped one isn't asked again, and the queue still works for the next room.
            assertNull(details.of("!dropped0", "@ada:example.org"))
            assertEquals(1, asked.count { it == "!dropped0" })
            assertNull(details.of("!later", "@ada:example.org"))
            assertTrue("later one arrived", later.await(10, TimeUnit.SECONDS))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun oneArrivalGoingWrongDoesNotStopTheRest() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val asked = ConcurrentLinkedQueue<String>()
            val arrived = CountDownLatch(23)
            val details = MemberDetails(
                scope,
                fetch = { roomId, _ ->
                    asked += roomId
                    delay(20)
                    "picture of $roomId"
                },
                arrived = { roomId -> if (roomId == "!0") error("showing it went wrong") else arrived.countDown() },
            )
            for (room in 0 until 24) assertNull(details.of("!$room", "@ada:example.org"))
            assertTrue("the rest arrived", arrived.await(10, TimeUnit.SECONDS))
            assertEquals(24, asked.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aHugeAccountsWorthIsAskedForABoundedFewAtATime() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val now = AtomicInteger()
            val most = AtomicInteger()
            val asked = ConcurrentLinkedQueue<String>()
            val arrived = CountDownLatch(500)
            val details = MemberDetails(
                scope,
                fetch = { roomId, _ ->
                    asked += roomId
                    val askingNow = now.incrementAndGet()
                    most.updateAndGet { maxOf(it, askingNow) }
                    delay(2)
                    now.decrementAndGet()
                    "picture of $roomId"
                },
                arrived = { arrived.countDown() },
            )
            for (room in 0 until 500) assertNull(details.of("!$room", "@ada:example.org"))
            assertTrue("all arrived", arrived.await(10, TimeUnit.SECONDS))
            assertEquals(500, asked.size)
            assertEquals(500, asked.toSet().size)
            assertTrue("asked ${most.get()} at a time", most.get() in 2..8)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun peekingAsksForNothingAndAskedTellsWhetherAskingSettledIt() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val asked = AtomicInteger()
            val arrived = CountDownLatch(1)
            val details = MemberDetails(
                scope,
                fetch = { _, _ -> asked.incrementAndGet(); "picture" },
                arrived = { arrived.countDown() },
            )
            // Peeked before it was ever asked for: nothing known, and peeking asks for nothing.
            assertNull(details.peek("!a", "@ada:example.org"))
            assertFalse(details.asked("!a", "@ada:example.org"))
            Thread.sleep(200)
            assertEquals(0, asked.get())
            // Asked for: asked() says so at once, so a dearer local reading can be skipped from here on,
            // and once it arrives the peek is what that reading would have been skipped for.
            assertNull(details.of("!a", "@ada:example.org"))
            assertTrue(details.asked("!a", "@ada:example.org"))
            assertTrue("arrived", arrived.await(10, TimeUnit.SECONDS))
            assertEquals("picture", details.peek("!a", "@ada:example.org"))
            assertEquals(1, asked.get())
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
