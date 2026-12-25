package dev.send.matrix

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Starting a chat by phone number through a Beeper account's bridges. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class BeeperPhoneChatTest {
    private val sent = mutableListOf<Triple<String, String, String?>>()
    private var answer: () -> Pair<Int, String> = { 200 to """{"id":"1","mxid":"@whatsapp_1:beeper.local","dm_room_mxid":"!dm:beeper.local","name":"Maya"}""" }
    private val requests = BeeperBridgeRequests({ method, path, body -> sent += Triple(method, path, body); answer() }) { emptyList() }
    private val whatsapp = PhoneBridge("sh-whatsapp", "WhatsApp")

    private fun start() = runBlocking { requests.startChat(whatsapp, "@maya:beeper.com", "+31612345678") }

    private fun failure() = assertThrows(IllegalStateException::class.java) { start() }.message

    @Test
    fun theBridgeIsAskedForTheChat() {
        assertEquals(PhoneChat("!dm:beeper.local", "Maya"), start())
        val path = "/_matrix/client/unstable/com.beeper.bridge/sh-whatsapp/_matrix/provision/v3/create_dm/%2B31612345678?user_id=%40maya%3Abeeper.com"
        assertEquals("POST", sent.single().first)
        assertEquals(path, sent.single().second)
    }

    @Test
    fun aChatWithoutANameIsFine() {
        answer = { 200 to """{"id":"1","mxid":"@whatsapp_1:beeper.local","dm_room_mxid":"!dm:beeper.local"}""" }
        assertEquals(PhoneChat("!dm:beeper.local", null), start())
    }

    @Test
    fun whatGoesWrongIsSaid() {
        answer = { 404 to """{"errcode":"M_NOT_FOUND","error":"no such user"}""" }
        assertEquals("+31612345678 wasn’t found on WhatsApp.", failure())
        val unsupported = "WhatsApp can’t start a chat by phone number here."
        // A bridge without the endpoint says that it doesn't know it.
        for (missing in listOf(501 to "{}", 404 to """{"errcode":"M_UNRECOGNIZED"}""", 405 to """{"errcode":"M_UNRECOGNIZED"}""")) {
            answer = { missing }
            assertEquals(missing.toString(), unsupported, failure())
        }
        val generic = "The chat on WhatsApp couldn’t be started. Try again later."
        // A 404 that doesn't say the number is unknown may be about the bridge itself.
        for (broken in listOf(404 to "{}", 404 to "no route", 500 to "{}", 403 to "", 200 to "nonsense", 200 to "{}", 200 to """{"dm_room_mxid":""}""", 200 to """{"dm_room_mxid":null}""")) {
            answer = { broken }
            assertEquals(broken.toString(), generic, failure())
        }
        for (thrown in listOf(IOException("offline"), RuntimeException("no session"))) {
            answer = { throw thrown }
            assertEquals(generic, failure())
        }
    }

    @Test
    fun onlyInternationalNumbersCount() {
        assertEquals("+31612345678", phoneNumber(" +31 (6) 12-34.56 78 "))
        assertEquals("+1234567", phoneNumber("+1234567"))
        assertEquals("+123456789012345", phoneNumber("+123456789012345"))
        for (other in listOf("0612345678", "31612345678", "+123456", "+1234567890123456", "+31 6 abc 45678", "++31612345678", "+31/612345678", "@maya:beeper.com", "Maya", "+", "")) assertNull(other, phoneNumber(other))
    }

    @Test
    fun theTrunkZeroInBracketsIsNotDialled() {
        for (typed in listOf("+31 (0)6 12345678", "+31(0)612345678", "+31-(0)-612345678", "+31 ( 0 ) 6 12345678", "(+31) (0)6 12345678")) assertEquals(typed, "+31612345678", phoneNumber(typed))
        assertEquals("+442079460958", phoneNumber("+44 (0)20 7946 0958"))
        // Where it can't be told what to leave out, nothing is guessed. No country code starts with a zero.
        for (other in listOf("+31 (06) 12345678", "+31 6 (0)12345678 (0)", "+(0)612345678", "+0612345678", "+0031612345678")) assertNull(other, phoneNumber(other))
    }

    @Test
    fun onlyBridgesThatKnowNumbersAreOffered() {
        assertEquals(
            listOf(PhoneBridge("signal", "Signal"), PhoneBridge("telegram", "Telegram"), PhoneBridge("whatsapp", "WhatsApp")),
            phoneBridges(listOf("whatsapp", "discordgo", "telegram", "hungryserv", "signal", "slackgo")),
        )
        // Two of one network are told apart.
        assertEquals(
            listOf(PhoneBridge("sh-whatsapp", "WhatsApp (sh-whatsapp)"), PhoneBridge("whatsapp", "WhatsApp (whatsapp)")),
            phoneBridges(listOf("whatsapp", "sh-whatsapp")),
        )
        assertEquals(emptyList<PhoneBridge>(), phoneBridges(listOf("discordgo")))
    }

    @Test
    fun aBridgeOfSeveralAccountsIsOfferedOnce() {
        val choices = phoneChoices(mapOf("a" to phoneBridges(listOf("whatsapp")), "b" to phoneBridges(listOf("whatsapp", "sh-whatsapp"))))
        assertEquals(
            listOf(
                PhoneBridge("sh-whatsapp", "WhatsApp (sh-whatsapp)") to listOf("b"),
                PhoneBridge("whatsapp", "WhatsApp (whatsapp)") to listOf("a", "b"),
            ),
            choices,
        )
    }

    @Test
    fun aFailedLookupIsToldApartFromNoBridges() = runBlocking {
        val signal = listOf(PhoneBridge("signal", "Signal"))
        assertEquals(PhoneLookup(emptyMap(), failed = false), lookUpPhoneBridges(listOf("a")) { emptyList() })
        assertEquals(PhoneLookup(emptyMap(), failed = true), lookUpPhoneBridges(listOf("a")) { throw IOException("offline") })
        // One account's trouble doesn't hide what the others offer.
        assertEquals(PhoneLookup(mapOf("b" to signal), failed = true), lookUpPhoneBridges(listOf("a", "b")) { if (it == "a") throw IOException("offline") else signal })
    }

    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun stop() = background.cancel()

    private val chat = PhoneChat("!dm:beeper.local", null)
    @Volatile private var joined = false
    @Volatile private var signedIn = true
    private val opened = CompletableDeferred<String>()

    private suspend fun await(
        join: suspend () -> Unit = { joined = true },
        create: suspend () -> PhoneChat = { chat },
        onArrival: suspend () -> Unit = {},
        waitMillis: Long = 5_000,
    ) = awaitPhoneChat(
        background, create,
        isThere = { joined }, joinIfInvited = { join() }, onArrival = { onArrival(); opened.complete(it) }, signedIn = { signedIn },
        waitMillis = waitMillis, lateMillis = 5_000, pollMillis = 5,
    )

    @Test
    fun aFailedJoinIsTriedAgain() = runBlocking {
        var tries = 0
        assertEquals(chat to true, await(join = { if (++tries < 3) throw IOException("rate limited") else joined = true }))
        assertEquals(3, tries)
    }

    @Test
    fun aJoinThatKeepsFailingIsNotAFailedStart() = runBlocking {
        assertEquals(chat to false, await(join = { throw IOException("refused") }, waitMillis = 50))
    }

    @Test
    fun anInvitationThatComesLateIsStillJoined() = runBlocking {
        var invited = false
        assertEquals(chat to false, await(join = { if (invited) joined = true }, waitMillis = 30))
        invited = true
        assertEquals(chat.roomId, withTimeout(5_000) { opened.await() })
    }

    @Test
    fun theChatIsJoinedAlthoughTheScreenWasLeft() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        val answered = CompletableDeferred<PhoneChat>()
        val screen = launch { await(create = { asked.complete(Unit); answered.await() }) }
        asked.await()
        screen.cancelAndJoin()
        answered.complete(chat)
        assertEquals(chat.roomId, withTimeout(5_000) { opened.await() })
    }

    @Test
    fun whatFailsAfterTheChatArrivedDoesNotHideIt() = runBlocking {
        assertEquals(chat to true, await(onArrival = { throw IOException("account data not written") }))
    }

    @Test
    fun aChatThatWasNotCreatedIsAFailure() {
        val failure = assertThrows(IllegalStateException::class.java) { runBlocking { await(create = { error("no such number") }) } }
        assertEquals("no such number", failure.message)
    }

    @Test
    fun nothingIsJoinedAfterSigningOut() = runBlocking {
        var tries = 0
        signedIn = false
        assertEquals(chat to false, await(join = { tries++ }, waitMillis = 50))
        assertEquals(0, tries)
    }
}
