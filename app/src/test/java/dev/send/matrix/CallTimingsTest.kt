package dev.send.matrix

import dev.send.matrix.calls.CallTimings
import dev.send.matrix.calls.CallTimings.Step
import org.junit.Assert.assertEquals
import org.junit.Test

class CallTimingsTest {
    private var now = 1_000L
    private val log = mutableListOf<String>()
    private val timings = CallTimings({ now }, log::add)

    @Test
    fun stepsCountFromTheTapAndOnlyOnce() {
        timings.started("call")
        now += 40
        timings.reached("room read")
        now += 500
        timings.reached("room read")
        timings.reached("connected")
        assertEquals(listOf(Step("started", 0), Step("room read", 40), Step("connected", 540)), timings.callSteps())
        assertEquals(listOf("call +0 asked for", "call +0 started", "call +40 room read", "call +540 connected"), log)
    }

    @Test
    fun anAnswerCountsFromBeforeTheSessionWasThere() {
        timings.begin("answer")
        now += 700
        timings.started("answer")
        assertEquals(listOf(Step("started", 700)), timings.callSteps())
        // The next one is a call of its own, even if nobody announced it.
        now += 9_000
        timings.started("answer")
        assertEquals(listOf(Step("started", 0)), timings.callSteps())
        timings.started("call")
        assertEquals(now, timings.callSince())
    }

    @Test
    fun theFirstMediaKeyIsNotedOnce() {
        timings.started("answer")
        now += 100
        timings.received("org.example.other")
        now += 100
        timings.received("io.element.call.encryption_keys")
        now += 100
        timings.received("m.rtc.encryption_key")
        assertEquals(listOf(Step("started", 0), Step("media key received", 200)), timings.callSteps())
    }

    @Test
    fun onlyAnEventThatRingsIsLogged() {
        timings.arrived("\$message", "push")
        timings.arrival("\$message", "event read")
        timings.arrived("\$ring", "push")
        now += 300
        timings.arrival("\$ring", "event read")
        // It came with sync as well.
        timings.arrived("\$ring", "sync")
        now += 20
        timings.ringing("\$ring")
        timings.ringing("\$ring")
        timings.ringing("\$unknown")
        assertEquals(listOf("ring by push: +300 event read, +320 ringing"), log)
        assertEquals(listOf(Step("event read", 300), Step("ringing", 320)), timings.ringSteps("\$ring"))
    }

    @Test
    fun oldArrivalsAreForgotten() {
        repeat(30) { timings.arrived("\$$it", "push") }
        timings.arrival("\$0", "event read")
        timings.arrival("\$29", "event read")
        assertEquals(emptyList<Step>(), timings.ringSteps("\$0"))
        assertEquals(listOf(Step("event read", 0)), timings.ringSteps("\$29"))
    }
}
