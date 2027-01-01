package dev.send.matrix

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** BRG-10: what is uploaded for the account's other devices. Every number and name here is made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class ContactNamesTest {
    private val bytes = java.util.Base64.getDecoder()
    private fun contact(name: String) = AddressContact(name, "content://photo", null)

    @Test
    fun onlyPeopleInTheChatsAreShared() {
        val contacts = mapOf(
            "+12025550143" to contact("Maya Chen"), "sam@example.org" to contact("Sam"),
            "+12025550177" to contact("Not in any chat"), "+12025550188" to contact("  "),
        )
        val people = listOf(
            "@sh-imessage_12025550143:beeper.local", "@imessagego_12025550143:beeper.local",
            "@sh-imessage_sam=40example.org:beeper.local", "@sh-imessage_12025550188:beeper.local",
            // Neither a bridged person, nor one of Beeper's.
            "@maya:example.org", "@sh-imessage_12025550177:example.org",
        )
        assertEquals(mapOf("+12025550143" to "Maya Chen", "sam@example.org" to "Sam"), sharedNames(people, contacts))
    }

    @Test
    fun theListAndItsNamesHaveALimit() {
        val people = (0 until 6000).map { "@sh-imessage_1202${1000000 + it}:beeper.local" }
        val contacts = people.associate { contactAddress(it)!! to contact("n".repeat(99) + "😀😀") }
        val names = sharedNames(people, contacts)
        assertEquals(5000, names.size)
        // Not cut in the middle of a character.
        assertEquals("n".repeat(99), names.values.first())
    }

    /** What this app writes is what `spec/vectors` has every app read. */
    @Test
    fun theSealedListIsTheOneInTheVectors() {
        val cases = JSONArray(File("../spec/vectors/contact-names.json").readText())
        val case = (0 until cases.length()).map(cases::getJSONObject).first { it.getString("name") == "the account's own names" }
        val input = case.getJSONObject("in")
        val content = input.getJSONObject("content")
        val key = contactNamesKey(bytes.decode(input.getString("backupKey")))
        val names = linkedMapOf("+12025550143" to "Maya Chen", "sam@example.org" to "Sam Ødegård 🌊")
        val sealed = sealContactNames(key, input.getString("userId"), names, bytes.decode(content.getString("iv")))
        assertEquals(content.getString("ciphertext"), sealed.getString("ciphertext"))
        // A new random part every time, and a length that hides the number of names.
        val again = sealContactNames(key, "@alice:beeper.com", names)
        assertNotEquals(sealed.getString("iv"), again.getString("iv"))
        assertEquals(sealed.getString("ciphertext").length, sealContactNames(key, "@alice:beeper.com", emptyMap()).getString("ciphertext").length)
    }

    /** The fixtures are matrix-js-sdk's own secret storage. */
    @Test
    fun theBackupKeyIsReadFromSecretStorageWithTheRecoveryKeyOrPassphrase() {
        val fixtures = JSONArray(javaClass.getResource("/secret-storage.json")!!.readText())
        for (index in 0 until fixtures.length()) {
            val fixture = fixtures.getJSONObject(index)
            val info = fixture.getJSONObject("info")
            val key = secretStorageKey(fixture.getString("typed"), info)
            assertNotNull(key)
            assertEquals(fixture.getString("secretKey"), java.util.Base64.getEncoder().withoutPadding().encodeToString(key))
            val encrypted = fixture.getJSONObject("encrypted")
            assertEquals(fixture.getString("secret"), decryptSecret(key!!, "m.megolm_backup.v1", encrypted))
            assertNull("another secret's name", decryptSecret(key, "m.cross_signing.master", encrypted))
            assertNull(secretStorageKey("wrong words", info))
            // A key that is whole, but not this account's.
            assertNull(secretStorageKey(fixture.getString("typed"), JSONObject(info.toString()).put("mac", "AAAA")))
        }
    }
}
