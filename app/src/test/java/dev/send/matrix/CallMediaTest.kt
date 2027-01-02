package dev.send.matrix

import androidx.compose.ui.unit.IntSize
import dev.send.matrix.calls.backend.leavingDisconnectPlan
import dev.send.matrix.calls.callServiceLookAgainMs
import dev.send.matrix.calls.videoConstraintSize
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The call/media savings that are pure arithmetic: sizes asked for, waits, and the recording clock. */
class CallMediaTest {
    @Test
    fun aTileAsksForAtLeastItsDrawnSize() {
        for (pixels in listOf(1, 159, 160, 161, 323, 400, 540, 969, 1080, 1938, 2400, 3000)) {
            val asked = videoConstraintSize(pixels, pixels)
            assertTrue("$pixels asked as $asked", asked.width >= pixels && asked.height >= pixels)
        }
        assertEquals(IntSize.Zero, videoConstraintSize(0, 0))
    }

    @Test
    fun theControlsSlidingBarelyChangesWhatTilesAskFor() {
        // Twelve tiles on a 1080x2400 phone, portrait: 540x400 each, 540x323 with the controls up.
        // The animation between them used to send a constraint per tile per frame; now none.
        assertEquals(videoConstraintSize(540, 400), videoConstraintSize(540, 323))
        // Landscape, 600x360 to 600x206: one step per tile for the whole toggle.
        assertEquals(IntSize(600, 400), videoConstraintSize(600, 360))
        assertEquals(IntSize(600, 240), videoConstraintSize(600, 206))
    }

    @Test
    fun waitingToStopTheCallServiceBacksOff() {
        assertEquals(50L, callServiceLookAgainMs(0))
        assertEquals(500L, callServiceLookAgainMs(4))
        assertEquals(500L, callServiceLookAgainMs(100))
        // Looks over the whole 15-second give-up window: about 33, not 300.
        var waited = 0L
        var looks = 0
        while (waited < 15_000L) waited += callServiceLookAgainMs(looks++)
        assertEquals(33, looks)
    }

    @Test
    fun disconnectingAfterACallIsShortUnlessAConnectionMayStillComeUp() {
        assertEquals(List(3) { 250.milliseconds }, leavingDisconnectPlan(ghostPossible = false))
        val ghost = leavingDisconnectPlan(ghostPossible = true)
        assertEquals(135, ghost.size)
        assertEquals(120.seconds, ghost.fold(0.seconds) { total, wait -> total + wait })
    }

    @Test
    fun theRecordingClockCountsThePressButNotPausesOrReadying() {
        val clock = VoiceClock()
        clock.begin(1_000)
        assertEquals(500L, clock.elapsed(1_500))
        clock.started(1_200)
        assertEquals(300L, clock.recordedMillis(1_500))
        clock.pause(1_500)
        assertTrue(clock.paused)
        assertEquals(500L, clock.elapsed(2_500))
        assertEquals(300L, clock.recordedMillis(2_500))
        clock.resume(2_500)
        assertEquals(1_000L, clock.elapsed(3_000))
        assertEquals(800L, clock.recordedMillis(3_000))
    }

    @Test
    fun pausingWhileTheMicrophoneReadiesStillCounts() {
        val clock = VoiceClock()
        clock.begin(0)
        clock.pause(100)
        clock.started(500)
        clock.resume(600)
        assertEquals(500L, clock.elapsed(1_000))
        assertEquals(400L, clock.recordedMillis(1_000))
    }
}
