package dev.send.matrix

import java.io.IOException
import kotlinx.coroutines.runBlocking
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
        answer = { 404 to "{}" }
        assertEquals("+31612345678 wasn’t found on WhatsApp.", failure())
        answer = { 501 to "{}" }
        assertEquals("WhatsApp can’t start a chat by phone number here.", failure())
        val generic = "The chat on WhatsApp couldn’t be started. Try again later."
        for (broken in listOf(500 to "{}", 403 to "", 200 to "nonsense", 200 to "{}", 200 to """{"dm_room_mxid":""}""", 200 to """{"dm_room_mxid":null}""")) {
            answer = { broken }
            assertEquals(broken.toString(), generic, failure())
        }
        answer = { throw IOException("offline") }
        assertEquals(generic, failure())
    }

    @Test
    fun onlyInternationalNumbersCount() {
        assertEquals("+31612345678", phoneNumber(" +31 (6) 12-34.56 78 "))
        assertEquals("+1234567", phoneNumber("+1234567"))
        assertEquals("+123456789012345", phoneNumber("+123456789012345"))
        for (other in listOf("0612345678", "31612345678", "+123456", "+1234567890123456", "+31 6 abc 45678", "++31612345678", "+31/612345678", "@maya:beeper.com", "Maya", "+", "")) assertNull(other, phoneNumber(other))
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
}
