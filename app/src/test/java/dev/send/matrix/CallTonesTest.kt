package dev.send.matrix

import dev.send.matrix.calls.CallTones
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class CallTonesTest {
    private val heard = mutableListOf<String>()
    private var soundsOn = true
    private val tones = CallTones(
        object : CallTones.Speaker {
            override fun placed() { heard += "placed" }
            override fun ring(clip: File?) { heard += "ring ${clip?.name ?: "usual"}" }
            override fun stop() { heard += "stop" }
        },
    ) { soundsOn }

    @Test
    fun ringbackStartsOnceAndStopsOnce() {
        tones.ringing(false)
        tones.placed()
        tones.ringing(true)
        tones.ringing(true) { File("late.wav") }
        tones.ringing(false)
        tones.ringing(false)
        tones.ringing(true) { File("theirs.wav") }
        assertEquals(listOf("placed", "ring usual", "stop", "ring theirs.wav"), heard)
    }

    @Test
    fun withCallSoundsOffOnlyTheRingbackIsLeft() {
        soundsOn = false
        tones.placed()
        tones.ringing(true)
        assertEquals(listOf("ring usual"), heard)
    }
}
