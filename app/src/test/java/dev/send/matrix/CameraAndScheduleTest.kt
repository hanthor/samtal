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
    fun optimizedPhotosAreCappedAndOriginalsAreNot() {
        assertEquals(2560, captureWidest(PhotoQuality.Optimized))
        assertEquals(Int.MAX_VALUE, captureWidest(PhotoQuality.Original))
    }

    @Test
    fun theStillTakenIsTheLargestFourByThreeWithinTheCap() {
        val offered = listOf(8160 to 6120, 4000 to 3000, 2560 to 1920, 1920 to 1440, 3840 to 2160, 640 to 480)
        // Optimized: 2560x1920, not the 12MP or 50MP size that would be re-encoded to 2048 anyway.
        assertEquals(2560 to 1920, fourByThreeSize(offered, captureWidest(PhotoQuality.Optimized)))
        // Original: unchanged, the largest there is.
        assertEquals(8160 to 6120, fourByThreeSize(offered, captureWidest(PhotoQuality.Original)))
        // No 4:3 within the cap: the largest that fits, whatever its shape.
        assertEquals(1920 to 1080, fourByThreeSize(listOf(4000 to 3000, 1920 to 1080), 2560))
        // Nothing within the cap: the smallest there is, closest to it — never the largest past it.
        assertEquals(4000 to 3000, fourByThreeSize(listOf(8160 to 6120, 4000 to 3000), 2560))
        assertEquals(640 to 480, fourByThreeSize(emptyList(), 2560))
    }

    @Test
    fun theTimeZoneIsNamedForTheSeason() {
        val chicago = TimeZone.getTimeZone("America/Chicago")
        assertEquals("CST", timeZoneName(chicago, java.time.Instant.parse("2026-01-15T12:00:00Z").toEpochMilli()))
        assertEquals("CDT", timeZoneName(chicago, java.time.Instant.parse("2026-07-15T12:00:00Z").toEpochMilli()))
    }
}
