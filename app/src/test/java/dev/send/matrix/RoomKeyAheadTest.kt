package dev.send.matrix

import dev.send.matrix.calls.callRings
import dev.send.matrix.calls.shareRoomKeyAhead
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomKeyAheadTest {
    private val asked = mutableListOf<String>()

    private fun share(
        answering: Boolean = false,
        direct: Boolean = false,
        ongoing: Boolean = false,
        encrypted: Boolean? = true,
        send: () -> String = { "delay1" },
        cancel: () -> Unit = {},
        refused: Boolean = false,
    ) = runBlocking {
        shareRoomKeyAhead(
            callRings(answering, direct, ongoing),
            encrypted = { encrypted },
            send = { asked += "send"; send() },
            cancel = { asked += "cancel $it"; cancel() },
            refused = { refused },
            shared = { asked += "shared" },
        )
    }

    @Test
    fun aCallThatRingsInAnEncryptedRoomSchedulesAnEventAndCancelsIt() {
        share()
        assertEquals(listOf("send", "shared", "cancel delay1"), asked)
    }

    @Test
    fun aDirectCallRingsAndSharesEvenWithASessionGoingOn() {
        assertTrue(callRings(answering = false, direct = true, ongoing = true))
        share(direct = true, ongoing = true)
        assertEquals(listOf("send", "shared", "cancel delay1"), asked)
    }

    @Test
    fun nothingIsSentWhenAnsweringJoiningAGroupCallOrWithoutEncryption() {
        share(answering = true)
        share(answering = true, direct = true, ongoing = true)
        share(ongoing = true)
        share(encrypted = false)
        share(encrypted = null)
        assertEquals(emptyList<String>(), asked)
    }

    // The SDK encrypts, sharing the key, before it asks: a homeserver without this kind of delayed event still gets it.
    @Test
    fun anEventTheHomeserverRefusesStillSharedTheKey() {
        share(send = { error("M_UNRECOGNIZED") }, refused = true)
        assertEquals(listOf("send", "shared"), asked)
    }

    @Test
    fun aFailureStaysHere() {
        share(send = { error("M_UNRECOGNIZED") })
        assertEquals(listOf("send"), asked)
        share(cancel = { error("offline") })
        assertEquals(listOf("send", "send", "shared", "cancel delay1"), asked)
    }
}
