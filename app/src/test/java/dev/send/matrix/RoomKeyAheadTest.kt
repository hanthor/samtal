package dev.send.matrix

import dev.send.matrix.calls.shareRoomKeyAhead
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RoomKeyAheadTest {
    private val asked = mutableListOf<String>()

    private fun share(
        answering: Boolean = false,
        ongoing: Boolean = false,
        encrypted: Boolean? = true,
        send: () -> String = { "delay1" },
        cancel: () -> Unit = {},
    ) = runBlocking {
        shareRoomKeyAhead(
            answering,
            ongoing,
            encrypted = { encrypted },
            send = { asked += "send"; send() },
            cancel = { asked += "cancel $it"; cancel() },
        )
    }

    @Test
    fun aCallThatRingsInAnEncryptedRoomSchedulesAnEventAndCancelsIt() {
        share()
        assertEquals(listOf("send", "cancel delay1"), asked)
    }

    @Test
    fun nothingIsSentWhenAnsweringJoiningOrWithoutEncryption() {
        share(answering = true)
        share(ongoing = true)
        share(encrypted = false)
        share(encrypted = null)
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun aFailureStaysHere() {
        share(send = { error("M_UNRECOGNIZED") })
        assertEquals(listOf("send"), asked)
        share(cancel = { error("offline") })
        assertEquals(listOf("send", "send", "cancel delay1"), asked)
    }
}
