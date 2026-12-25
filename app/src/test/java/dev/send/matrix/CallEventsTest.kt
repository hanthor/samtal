package dev.send.matrix

import dev.send.matrix.calls.callTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** JVM unit coverage for the pure call-timeline logic; the UI rows themselves are pinned in CallUiTest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class CallEventsTest {

    @Test
    fun missedFlagsOnlyUnansweredIncomingCalls() {
        assertTrue(CallEvent(video = false, outgoing = false).missed)
        assertTrue(CallEvent(video = true, outgoing = false).missed)
        assertFalse("outgoing", CallEvent(video = false, outgoing = true).missed)
        assertFalse("ongoing", CallEvent(video = false, outgoing = false, ongoing = true).missed)
        assertFalse("declined", CallEvent(video = false, outgoing = false, declined = true).missed)
        assertFalse("answered", CallEvent(video = false, outgoing = false, answered = true).missed)
    }

    @Test
    fun labelsNameEveryOutcome() {
        assertEquals("Missed voice call", CallEvent(video = false, outgoing = false).label)
        assertEquals("Missed video call", CallEvent(video = true, outgoing = false).label)
        assertEquals("Voice call · No answer", CallEvent(video = false, outgoing = true).label)
        assertEquals("Video call · No answer", CallEvent(video = true, outgoing = true).label)
        assertEquals("Voice call in progress", CallEvent(video = false, outgoing = false, ongoing = true).label)
        assertEquals("Video call in progress", CallEvent(video = true, outgoing = false, ongoing = true).label)
        assertEquals("Call declined", CallEvent(video = false, outgoing = true, declined = true).label)
        assertEquals("Voice call", CallEvent(video = false, outgoing = false, answered = true).label)
        assertEquals(
            "Voice call · 2:31",
            CallEvent(video = false, outgoing = true, answered = true, durationMillis = 151_000).label,
        )
        assertEquals(
            "Video call · 1:02:31",
            CallEvent(video = true, outgoing = true, answered = true, durationMillis = 3_751_000).label,
        )
    }

    @Test
    fun labelsPreferTheStrongestState() {
        assertEquals(
            "ongoing beats declined",
            "Voice call in progress",
            CallEvent(video = false, outgoing = false, ongoing = true, declined = true).label,
        )
        assertEquals(
            "declined beats answered",
            "Call declined",
            CallEvent(video = false, outgoing = false, declined = true, answered = true, durationMillis = 151_000).label,
        )
        assertEquals(
            "answered without a duration names the kind",
            "Voice call",
            CallEvent(video = false, outgoing = true, answered = true).label,
        )
    }

    @Test
    fun callTimerFormatsMinutesAndHours() {
        assertEquals("0:00", callTimer(0))
        assertEquals("0:59", callTimer(59_999))
        assertEquals("1:00", callTimer(60_000))
        assertEquals("2:31", callTimer(151_000))
        assertEquals("1:00:00", callTimer(3_600_000))
        assertEquals("1:02:31", callTimer(3_751_000))
        assertEquals("negative clamps to zero", "0:00", callTimer(-5_000))
    }

    @Test
    fun callIntentVideoMatchesTheRtcNotification() {
        assertEquals("video", CALL_INTENT_VIDEO)
    }

    private fun change(at: Long, stateKey: String, user: String, joined: Boolean) =
        CallMemberChange(at, stateKey, user, joined)

    @Test
    fun outcomeMeasuresAnAnsweredCall() {
        val me = "@me:example.org"
        val bob = "@bob:example.org"
        // Bob rings at 10; I join at 20 and leave at 80; Bob leaves at 90: answered, 70 s.
        val answered = listOf(
            change(5, "B", bob, true),
            change(20, "M", me, true),
            change(80, "M", me, false),
            change(90, "B", bob, false),
        )
        assertEquals(true to 70L, callOutcome(10, null, bob, me, answered))
    }

    @Test
    fun outcomeStaysUnansweredWithoutAJoin() {
        val me = "@me:example.org"
        val bob = "@bob:example.org"
        // Nobody joins my ring before the next call: not answered.
        assertEquals(
            false to null,
            callOutcome(10, 50, me, me, listOf(change(5, "M", me, true), change(60, "B", bob, true))),
        )
        // A ring nobody ever joins is not answered either.
        assertEquals(false to null, callOutcome(10, null, bob, me, listOf(change(5, "B", bob, true))))
        assertEquals("no changes", false to null, callOutcome(10, null, me, me, emptyList()))
    }

    @Test
    fun outcomeCoversRingBoundaries() {
        val me = "@me:example.org"
        val other = "@other:example.org"
        // The other party is already in the room when I ring: answered from the ring instant.
        assertEquals(
            true to 30L,
            callOutcome(
                10,
                null,
                me,
                me,
                listOf(
                    change(5, "M", me, true),
                    change(6, "O", other, true),
                    change(30, "O", other, false),
                    change(40, "M", me, false),
                ),
            ),
        )
        // A join at exactly the next ring belongs to the next call.
        assertEquals(
            "nextRing cutoff is exclusive",
            false to null,
            callOutcome(10, 50, me, me, listOf(change(5, "M", me, true), change(50, "O", other, true))),
        )
        // A join at exactly the ring instant answers this call.
        assertEquals(
            true to 16L,
            callOutcome(
                10,
                null,
                me,
                me,
                listOf(
                    change(5, "M", me, true),
                    change(10, "O", other, true),
                    change(25, "O", other, false),
                    change(26, "M", me, false),
                ),
            ),
        )
    }

    @Test
    fun outcomeCoversOngoingAndUnknownCalls() {
        val me = "@me:example.org"
        val bob = "@bob:example.org"
        // Answered but nobody has left yet: still running, no duration.
        assertEquals(
            true to null,
            callOutcome(
                10,
                null,
                bob,
                me,
                listOf(change(5, "B", bob, true), change(20, "M", me, true)),
            ),
        )
        // Without our own user id nobody can be seen joining: never answered.
        assertEquals(
            false to null,
            callOutcome(10, null, bob, null, listOf(change(5, "B", bob, true), change(20, "M", me, true))),
        )
        // Two devices join; the call ends when the last one leaves: 30 s.
        assertEquals(
            true to 30L,
            callOutcome(
                10,
                null,
                bob,
                me,
                listOf(
                    change(5, "B", bob, true),
                    change(20, "D1", me, true),
                    change(25, "D2", me, true),
                    change(30, "D1", me, false),
                    change(40, "D2", me, false),
                    change(50, "B", bob, false),
                ),
            ),
        )
    }
}
