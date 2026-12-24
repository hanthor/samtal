package dev.send.matrix

import dev.send.matrix.calls.clearStaleMembership
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.matrix.rtc.FfiEventEncryption
import org.matrix.rtc.FfiEventIn

/** A membership a lost leave left behind is taken back before dialling, or the call counts as going on and nobody is rung. */
class StaleMembershipTest {
    private val stale = member("_@me:send.test_PHONE_m.call", "@me:send.test", "PHONE")
    private val room = MutableStateFlow(
        listOf(
            stale,
            member("_@me:send.test_TABLET_m.call", "@me:send.test", "TABLET"),
            member("_@you:send.test_PHONE_m.call", "@you:send.test", "PHONE"),
            member("_@me:send.test_PHONE_m.call#left", "@me:send.test", null),
        ),
    )
    private val left = mutableListOf<String>()

    @Test
    fun onlyThisDevicesMembershipIsTakenBack() {
        dial()
        assertEquals(listOf(stale.stateKey), left)
    }

    @Test
    fun answeringTakesNothingBack() {
        dial(answering = true)
        assertEquals(emptyList<String>(), left)
    }

    @Test
    fun aCallRunningHereKeepsItsMembership() {
        dial(callRunningHere = true)
        assertEquals(emptyList<String>(), left)
    }

    @Test
    fun diallingWaitsUntilTheRoomShowsItGone() {
        dial()
        assertEquals("{}", room.value.first { it.stateKey == stale.stateKey }.contentJson)
    }

    /** The server's answer reaches the room's state with a later sync. */
    private fun dial(answering: Boolean = false, callRunningHere: Boolean = false) = runBlocking {
        withTimeout(10_000) {
            clearStaleMembership(room, "@me:send.test", "PHONE", answering, callRunningHere) { key ->
                left += key
                room.value = room.value.map { if (it.stateKey == key) it.copy(contentJson = "{}") else it }
            }
        }
    }

    private fun member(stateKey: String, sender: String, device: String?) = FfiEventIn(
        eventId = "\$$stateKey",
        sender = sender,
        eventType = "org.matrix.msc3401.call.member",
        stateKey = stateKey,
        originServerTs = 1uL,
        contentJson = if (device == null) "{}" else """{"application":"m.call","call_id":"","device_id":"$device"}""",
        encryption = FfiEventEncryption(encrypted = false, senderDeviceId = null, senderConfirmed = null),
    )
}
