package dev.send.matrix

import dev.send.matrix.calls.backend.SLOT_CONNECT_TIMEOUT_MS
import dev.send.matrix.calls.backend.SLOT_READ_TIMEOUT_MS
import dev.send.matrix.calls.backend.SlotWakeGate
import dev.send.matrix.calls.backend.applySlotTimeouts
import dev.send.matrix.calls.backend.gatedSlotEventSets
import dev.send.matrix.calls.backend.parseSlotState
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.matrix.rtc.FfiEventEncryption
import org.matrix.rtc.FfiEventIn

/**
 * The call slot state feed: a whole-room `GET /state` filtered to slots, re-read when who is in the call changes
 * and only throttled-trailing when the same people merely renew.
 */
class RoomSlotsTest {
    @Test
    fun onlySlotEventsAreConverted() {
        val body = """
            [
              {"event_id":"${'$'}member","sender":"@a:send.test","type":"m.room.member","state_key":"@a:send.test",
               "origin_server_ts":1,"content":{"membership":"join"}},
              {"event_id":"${'$'}broken","sender":"@b:send.test","type":"m.room.name","state_key":"",
               "origin_server_ts":"not a number"},
              {"event_id":"${'$'}slot","sender":"@a:send.test","type":"m.rtc.slot","state_key":"m.call",
               "origin_server_ts":2,"content":{"application":"m.call"}},
              {"event_id":"${'$'}slotless","sender":"@a:send.test","type":"org.matrix.msc4143.rtc.slot","state_key":"m.call",
               "content":{"application":"m.call"}}
            ]
        """.trimIndent()
        val slots = parseSlotState(body, listOf("m.rtc.slot", "org.matrix.msc4143.rtc.slot"))
        assertEquals(listOf("\$slot"), slots.getValue("m.rtc.slot").map { it.eventId })
        // A malformed slot event is dropped, and its type is still present, empty.
        assertEquals(emptyList<FfiEventIn>(), slots.getValue("org.matrix.msc4143.rtc.slot"))
    }

    @Test
    fun aLargeRoomConvertsOnlyItsSlots() {
        val body = buildString {
            append('[')
            repeat(4_998) { index ->
                append(
                    """{"event_id":"${'$'}member$index","sender":"@user$index:send.test","type":"m.room.member",""" +
                        """"state_key":"@user$index:send.test","origin_server_ts":1,"content":{"membership":"join"}},""",
                )
            }
            append(
                """{"event_id":"${'$'}slot1","sender":"@a:send.test","type":"m.rtc.slot","state_key":"m.call",""" +
                    """"origin_server_ts":2,"content":{}},""",
            )
            append(
                """{"event_id":"${'$'}slot2","sender":"@b:send.test","type":"m.rtc.slot","state_key":"m.call#2",""" +
                    """"origin_server_ts":3,"content":{}}]""",
            )
        }
        val slots = parseSlotState(body, listOf("m.rtc.slot"))
        assertEquals(listOf("\$slot1", "\$slot2"), slots.getValue("m.rtc.slot").map { it.eventId })
    }

    @Test
    fun aRenewalInsideTheThrottleWaitsAndOneAfterItReads() {
        val gate = SlotWakeGate(throttleMs = 30_000)
        gate.prime(listOf(member("@a:send.test", 1)))
        gate.markRead(nowMs = 0)
        assertEquals(
            SlotWakeGate.Decision.Deferred(29_000),
            gate.decide(listOf(member("@a:send.test", 2)), nowMs = 1_000),
        )
        assertEquals(
            SlotWakeGate.Decision.Immediate,
            gate.decide(listOf(member("@a:send.test", 3)), nowMs = 30_000),
        )
    }

    @Test
    fun aPresenceChangeReadsAtOnceInsideTheThrottle() {
        val gate = SlotWakeGate(throttleMs = 30_000)
        gate.prime(listOf(member("@a:send.test", 1)))
        gate.markRead(nowMs = 0)
        // Someone joining.
        assertEquals(
            SlotWakeGate.Decision.Immediate,
            gate.decide(listOf(member("@a:send.test", 1), member("@b:send.test", 1)), nowMs = 1_000),
        )
        gate.markRead(nowMs = 1_000)
        // The same sender on a second device.
        assertEquals(
            SlotWakeGate.Decision.Immediate,
            gate.decide(
                listOf(member("@a:send.test", 1), member("@a:send.test", 2), member("@b:send.test", 1)),
                nowMs = 2_000,
            ),
        )
        gate.markRead(nowMs = 2_000)
        // Someone leaving.
        assertEquals(
            SlotWakeGate.Decision.Immediate,
            gate.decide(listOf(member("@a:send.test", 1)), nowMs = 3_000),
        )
    }

    @Test
    fun renewalsTrailPresenceReadsAtOnceAndIdenticalSetsAreNotRedelivered() = runBlocking {
        val wakes = MutableStateFlow(listOf(member("@a:send.test", 1)))
        var reads = 0
        val delivered = mutableListOf<Map<String, List<FfiEventIn>>>()
        val collecting = launch {
            gatedSlotEventSets("!room:send.test", wakes, throttleMs = 200) {
                reads++
                mapOf("m.rtc.slot" to emptyList())
            }.collect { delivered += it }
        }
        try {
            awaitCondition { reads == 1 && delivered.size == 1 }
            wakes.value = listOf(member("@a:send.test", 2)) // a renewal, inside the throttle
            delay(80)
            assertEquals("no re-read for the renewal yet", 1, reads)
            awaitCondition { reads == 2 } // the trailing read, once the throttle runs out
            wakes.value = listOf(member("@a:send.test", 2), member("@b:send.test", 1)) // someone joins
            awaitCondition { reads == 3 }
            assertEquals("identical slot sets are delivered once", 1, delivered.size)
        } finally {
            collecting.cancel()
        }
    }

    @Test
    fun theSlotReadCannotHangForever() {
        val connection = object : HttpURLConnection(URL("https://send.test")) {
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun connect() = Unit
        }
        connection.applySlotTimeouts()
        assertEquals(SLOT_CONNECT_TIMEOUT_MS, connection.connectTimeout)
        assertEquals(SLOT_READ_TIMEOUT_MS, connection.readTimeout)
    }

    private suspend fun awaitCondition(condition: () -> Boolean) {
        withTimeout(5_000) {
            while (!condition()) delay(10)
        }
    }

    private fun member(sender: String, generation: Int) = FfiEventIn(
        eventId = "\$member-$sender-$generation",
        sender = sender,
        eventType = "org.matrix.msc3401.call.member",
        stateKey = null,
        originServerTs = generation.toULong(),
        contentJson = """{"application":"m.call"}""",
        encryption = FfiEventEncryption(encrypted = false, senderDeviceId = null, senderConfirmed = null),
    )
}
