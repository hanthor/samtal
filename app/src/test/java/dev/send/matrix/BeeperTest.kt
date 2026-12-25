package dev.send.matrix

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class BeeperTest {
    private val sent = mutableListOf<Pair<String, JSONObject>>()
    private val answers = ArrayDeque<Pair<Int, String>>()
    private val beeper = BeeperSignIn { path, body ->
        sent += path to body
        answers.removeFirst()
    }

    private fun failure(work: suspend () -> Unit): String = assertThrows(IllegalStateException::class.java) { runBlocking { work() } }.message.orEmpty()

    @Test
    fun beeperIsKnownByItsServers() {
        for (server in listOf("beeper.com", "matrix.beeper.com", "@maya:beeper.com", "maya:beeper.com", "https://matrix.beeper.com/", " Beeper.com ")) assertTrue(server, isBeeper(server))
        for (server in listOf("example.org", "notbeeper.com", "beeper.com.example.org", "@beeper.com:example.org", "")) assertFalse(server, isBeeper(server))
    }

    @Test
    fun aCodeGoesToTheEmailAndBringsAToken() = runBlocking {
        answers += 200 to """{"request":"r1","type":["email"],"expires":"2030-01-01T00:00:00Z"}"""
        answers += 200 to "{}"
        assertEquals("r1", beeper.sendCode(" maya@example.org "))
        answers += 200 to """{"token":"t1","whoami":{}}"""
        assertEquals("t1", (beeper.answer("r1", " 123456 ") as BeeperAnswer.SignedIn).token)
        assertEquals(listOf("/user/login", "/user/login/email", "/user/login/response"), sent.map { it.first })
        assertEquals("maya@example.org", sent[1].second.getString("email"))
        assertEquals("123456", sent[2].second.getString("response"))
        // Samtal makes no accounts at Beeper.
        for ((_, body) in sent.drop(1)) {
            assertEquals("r1", body.getString("request"))
            assertTrue(body.getBoolean("onlyExistingAccounts"))
        }
    }

    @Test
    fun aWrongCodeCanBeTypedAgainWhileBeeperSaysSo() = runBlocking {
        answers += 403 to """{"error":"wrong","retries":2}"""
        assertEquals(BeeperAnswer.WrongCode(2), beeper.answer("r1", "1"))
        for (spent in listOf(403 to """{"retries":0}""", 403 to "nonsense", 404 to "{}", 410 to """{"retries":3}""", 200 to "{}")) {
            answers += spent
            assertEquals(spent.toString(), BeeperAnswer.Spent, beeper.answer("r1", "1"))
        }
        // Beeper's own trouble doesn't cost the code.
        answers += 502 to "bad gateway"
        assertEquals("Beeper can’t sign you in right now. Try again later.", failure { beeper.answer("r1", "1") })
    }

    @Test
    fun whatGoesWrongIsSaidPlainly() {
        answers += 200 to """{"request":"r1"}"""
        answers += 404 to "{}"
        assertEquals("There’s no Beeper account with this email address.", failure { beeper.sendCode("nobody@example.org") })
        answers += 200 to """{"request":"r1","type":["sms"]}"""
        assertEquals("Beeper can’t sign you in right now. Try again later.", failure { beeper.sendCode("maya@example.org") })
        assertEquals("Beeper couldn't be reached.", failure { BeeperSignIn { _, _ -> throw IOException("no route") }.sendCode("maya@example.org") })
    }

    private val asked = mutableListOf<Triple<String, String, String?>>()

    private fun bridges(post: Int = 200) = BeeperBridgeRequests({ method, path, body ->
        asked += Triple(method, path, body)
        when {
            method == "POST" -> post to "{}"
            "/whatsapp/" in path -> 200 to """{"bridge_bot":"@whatsappbot:beeper.local"}"""
            "/sh-home/" in path -> 200 to """{"bridge_bot":"@home:beeper.local"}"""
            else -> throw IOException("off")
        }
    }) { listOf("discordgo", "sh-home", "whatsapp") }

    @Test
    fun theRightBridgeIsAskedWithItsOwnWords() = runBlocking {
        val limit = """{"type":"count","count":1,"their.own":"x"}"""
        val requests = bridges()
        requests.view("@whatsappbot:beeper.local", "@maya:beeper.com", "4670000", "\$photo", limit)
        requests.resolve("@whatsappbot:beeper.local", "@maya:beeper.com", null, "\$photo", """{"kind":"permanent"}""")
        // The one called like the bot first, and only once.
        assertEquals(listOf("GET", "POST", "POST"), asked.map { it.first })
        val (_, path, body) = asked[1]
        assertEquals("/_matrix/client/unstable/com.beeper.bridge/whatsapp/_matrix/provision/v3/view_limited_media/%24photo?user_id=%40maya%3Abeeper.com&login_id=4670000", path)
        assertEquals("x", JSONObject(body!!).getJSONObject("com.beeper.view_limited").getString("their.own"))
        assertTrue(asked[2].second, asked[2].second.endsWith("/v3/resolve_media/%24photo?user_id=%40maya%3Abeeper.com"))
        // One that is off doesn't keep the others from being found.
        requests.view("@home:beeper.local", "@maya:beeper.com", null, "\$photo", limit)
        assertTrue(asked.last().second, "/sh-home/" in asked.last().second)
    }

    @Test
    fun aBridgeThatWontOrIsNotThereSaysSo() {
        assertEquals("The network didn’t allow that. It may have been opened or deleted already.", failure { bridges(404).view("@whatsappbot:beeper.local", "@maya:beeper.com", null, "\$photo", "{}") })
        assertEquals("The bridge that carries this chat isn’t available right now.", failure { bridges().view("@signalbot:beeper.local", "@maya:beeper.com", null, "\$photo", "{}") })
    }

    @Test
    fun bridgesAreReadFromTheAccount() {
        assertEquals(setOf("whatsapp", "sh-home"), parseBeeperBridges("""{"user":{"bridges":{"whatsapp":{"version":"1"},"sh-home":{}}},"userInfo":{"username":"maya"}}""").toSet())
        assertEquals(emptyList<String>(), parseBeeperBridges("{}"))
    }
}
