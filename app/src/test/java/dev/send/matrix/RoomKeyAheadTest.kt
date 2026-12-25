package dev.send.matrix

import dev.send.matrix.calls.callRings
import dev.send.matrix.calls.shareRoomKeyAhead
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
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
        errcode: String? = null,
    ) = runBlocking {
        shareRoomKeyAhead(
            callRings(answering, direct, ongoing),
            encrypted = { encrypted },
            send = { asked += "send"; send() },
            cancel = { asked += "cancel $it"; cancel() },
            errcode = { errcode },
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
    fun anEventTheHomeserverDoesNotKnowStillSharedTheKey() {
        share(send = { error("refused") }, errcode = "M_UNRECOGNIZED")
        assertEquals(listOf("send", "shared"), asked)
    }

    // Sharing the key asks the homeserver too, and fails with its errors: those don't show that the key went out.
    @Test
    fun anotherErrorDoesNotCountAsShared() {
        share(send = { error("refused") }, errcode = "M_LIMIT_EXCEEDED")
        share(send = { error("refused") }, errcode = "M_UNKNOWN")
        share(send = { error("offline") })
        assertEquals(listOf("send", "send", "send"), asked)
    }

    @Test
    fun aFailureToCancelStaysHere() {
        share(cancel = { error("offline") })
        assertEquals(listOf("send", "shared", "cancel delay1"), asked)
    }

    // The homeserver may already hold the event. The closed call's step isn't recorded: the next call's may be timed by now.
    @Test
    fun anEventIsCancelledThoughTheCallClosesWhileItIsScheduled() = runBlocking {
        val answer = CompletableDeferred<String>()
        val call = launch(start = CoroutineStart.UNDISPATCHED) {
            shareRoomKeyAhead(
                rings = true,
                encrypted = { true },
                send = { asked += "send"; answer.await() },
                cancel = { yield(); asked += "cancel $it" },
                errcode = { null },
                shared = { asked += "shared" },
            )
        }
        call.cancel()
        answer.complete("delay1")
        call.join()
        assertEquals(listOf("send", "cancel delay1"), asked)
    }
}
