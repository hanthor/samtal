package dev.send.matrix

import dev.send.matrix.calls.MembershipSends
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MembershipSendsTest {
    @Test
    fun aMembershipIsUnderWayUntilSentOrFailed() = runBlocking {
        assertEquals(true, MembershipSends.track("org.matrix.msc3401.call.member") { MembershipSends.underWay })
        assertFalse(MembershipSends.underWay)
        assertTrue(runCatching { MembershipSends.track<Unit>("org.matrix.msc4143.rtc.member") { error("offline") } }.isFailure)
        assertFalse(MembershipSends.underWay)
    }

    @Test
    fun otherEventsKeepNothingWaiting() = runBlocking {
        assertFalse(MembershipSends.track("m.reaction") { MembershipSends.underWay })
    }
}
