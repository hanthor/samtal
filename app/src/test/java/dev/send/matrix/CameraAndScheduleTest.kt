package dev.send.matrix

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraAndScheduleTest {
    @Test
    fun onlyTheZoomTheCameraHasIsOffered() {
        assertEquals(listOf(0.6f, 1f, 2f), zoomChoices(0.6f, 8f))
        assertEquals(listOf(1f, 2f), zoomChoices(1f, 4f))
        assertEquals(listOf(1f), zoomChoices(1f, 1f))
    }

    @Test
    fun picturesStandUprightHoweverThePhoneIsHeld() {
        assertEquals(90, captureRotation(sensor = 90, display = 0, front = false))
        assertEquals(0, captureRotation(sensor = 90, display = 90, front = false))
        assertEquals(180, captureRotation(sensor = 90, display = 270, front = false))
        assertEquals(270, captureRotation(sensor = 270, display = 0, front = true))
        assertEquals(0, captureRotation(sensor = 270, display = 90, front = true))
    }

    @Test
    fun theTimeZoneIsNamedForTheSeason() {
        val chicago = TimeZone.getTimeZone("America/Chicago")
        assertEquals("CST", timeZoneName(chicago, java.time.Instant.parse("2026-01-15T12:00:00Z").toEpochMilli()))
        assertEquals("CDT", timeZoneName(chicago, java.time.Instant.parse("2026-07-15T12:00:00Z").toEpochMilli()))
    }
}
