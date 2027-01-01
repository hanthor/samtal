package dev.send.matrix

import dev.send.matrix.calls.backend.CallMemberReloadGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A call's member list, re-read only when membership could have moved: room info changes during a call for
 * unread counts, the latest event and call participants, and converting every member again for each of
 * those is the whole room paid per update. Counted, not timed.
 */
class CallMemberReloadGateTest {
    @Test
    fun thirtyInfoUpdatesInACallReadTheMembersOnceNotThirtyTimes() {
        val gate = CallMemberReloadGate(maxAgeMillis = 60_000)
        // Thirty updates inside a minute, membership signature unmoved: one read of the room's members,
        // where every update used to convert all of them again (500 members: 15,000 conversions, now 500).
        val reads = (0 until 30).count { update ->
            gate.shouldReload(signature = "500/0/@hero:example.org:Hero:null", nowMillis = update * 1_000L)
        }
        assertEquals(1, reads)
    }

    @Test
    fun membershipMovingReadsAgainAtOnce() {
        val gate = CallMemberReloadGate(maxAgeMillis = 60_000)
        assertTrue(gate.shouldReload("500/0", nowMillis = 0))
        assertFalse(gate.shouldReload("500/0", nowMillis = 1_000))
        // Someone joined, someone was invited, a hero renamed: each reads again without waiting out the age.
        assertTrue(gate.shouldReload("501/0", nowMillis = 2_000))
        assertTrue(gate.shouldReload("501/1", nowMillis = 3_000))
        assertTrue(gate.shouldReload("501/1/@hero:example.org:Renamed:null", nowMillis = 4_000))
        assertFalse(gate.shouldReload("501/1/@hero:example.org:Renamed:null", nowMillis = 5_000))
    }

    @Test
    fun aRenameTheSignatureCannotSeeLandsWithinTheAge() {
        val gate = CallMemberReloadGate(maxAgeMillis = 60_000)
        assertTrue(gate.shouldReload("500/0", nowMillis = 0))
        assertFalse(gate.shouldReload("500/0", nowMillis = 59_999))
        // A minute on, the next update re-reads however quiet membership has been, so no name or picture
        // in a call is ever more than the age stale.
        assertTrue(gate.shouldReload("500/0", nowMillis = 60_000))
        assertFalse(gate.shouldReload("500/0", nowMillis = 61_000))
    }

    @Test
    fun aFailedReadIsRetriedOnTheNextUpdate() {
        val gate = CallMemberReloadGate(maxAgeMillis = 60_000)
        assertTrue(gate.shouldReload("500/0", nowMillis = 0))
        gate.forget()
        assertTrue("the read failed, so the gate does not hold the room to an empty list", gate.shouldReload("500/0", nowMillis = 1_000))
        assertFalse(gate.shouldReload("500/0", nowMillis = 2_000))
    }
}
