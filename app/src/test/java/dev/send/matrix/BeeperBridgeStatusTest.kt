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

/** How a Beeper account's bridges are connected to their networks, from made-up answers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class BeeperBridgeStatusTest {
    private fun whoami(state: String) =
        """{"network":{"displayname":"WhatsApp"},"logins":[{"id":"1","name":"+31612345678","state":{"state_event":"$state","message":"secret","error":"secret"}}]}"""

    private fun stateOf(state: String) = parseBridgeStatus("sh-whatsapp", whoami(state))!!.logins!!.single().state

    @Test
    fun theAnswerIsRead() {
        assertEquals(
            BridgeStatus("sh-whatsapp", "WhatsApp", listOf(BridgeLogin("+31612345678", BridgeState.CONNECTED))),
            parseBridgeStatus("sh-whatsapp", whoami("CONNECTED")),
        )
    }

    @Test
    fun everyStateIsMapped() {
        val expected = mapOf(
            "CONNECTED" to BridgeState.CONNECTED, "BACKFILLING" to BridgeState.CONNECTED,
            "CONNECTING" to BridgeState.CONNECTING, "STARTING" to BridgeState.CONNECTING, "RUNNING" to BridgeState.CONNECTING,
            "TRANSIENT_DISCONNECT" to BridgeState.RETRYING,
            "BAD_CREDENTIALS" to BridgeState.SIGNED_OUT, "LOGGED_OUT" to BridgeState.SIGNED_OUT,
            "UNKNOWN_ERROR" to BridgeState.NOT_WORKING, "BRIDGE_UNREACHABLE" to BridgeState.NOT_WORKING, "UNCONFIGURED" to BridgeState.NOT_WORKING,
            "SOMETHING_NEW" to BridgeState.UNKNOWN, "connected" to BridgeState.UNKNOWN, "" to BridgeState.UNKNOWN,
        )
        for ((event, state) in expected) assertEquals(event, state, stateOf(event))
    }

    @Test
    fun whatIsMissingIsMadeUpFor() {
        val status = parseBridgeStatus(
            "signal",
            """{"logins":[{"id":"a","state_event":"CONNECTED"},{"id":"b","name":""},{"id":"c","state":{}},{"id":"d","state":{"state_event":null}}]}""",
        )!!
        assertEquals("signal", status.label)
        assertEquals(
            listOf("a" to BridgeState.CONNECTED, "b" to BridgeState.UNKNOWN, "c" to BridgeState.UNKNOWN, "d" to BridgeState.UNKNOWN),
            status.logins!!.map { it.name to it.state },
        )
        for (none in listOf("""{"logins":[]}""", """{"logins":null}""")) assertEquals(none, emptyList<BridgeLogin>(), parseBridgeStatus("signal", none)!!.logins)
    }

    @Test
    fun whatCantBeReadIsNoAnswer() {
        for (bad in listOf("", "nonsense", "[]", "{}", """{"logins":"none"}""", """{"logins":[1]}""")) assertNull(bad, parseBridgeStatus("signal", bad))
    }

    @Test
    fun oneBridgeFailingDoesNotHideTheOthers() {
        val paths = java.util.Collections.synchronizedList(mutableListOf<String>())
        val requests = BeeperBridgeRequests({ method, path, _ ->
            paths += "$method $path"
            when {
                "/whatsapp/" in path -> 200 to whoami("CONNECTED")
                "/signal/" in path -> throw IOException("off")
                "/telegram/" in path -> 502 to whoami("CONNECTED")
                else -> 200 to "nonsense"
            }
        }) { listOf("whatsapp", "signal", "telegram", "slack") }
        val statuses = runBlocking { requests.statuses("@maya:beeper.com") }
        assertEquals(listOf("signal", "slack", "telegram", "WhatsApp"), statuses.map { it.label })
        assertEquals(listOf(true, true, true, false), statuses.map { it.logins == null })
        assertEquals(4, paths.size)
        assertEquals(
            "GET /_matrix/client/unstable/com.beeper.bridge/whatsapp/_matrix/provision/v3/whoami?user_id=%40maya%3Abeeper.com",
            paths.single { "/whatsapp/" in it },
        )
    }

    @Test
    fun bridgesOfOneNetworkAreToldApart() {
        val requests = BeeperBridgeRequests({ _, _, _ -> 200 to whoami("CONNECTED") }) { listOf("whatsapp", "sh-whatsapp") }
        assertEquals(listOf("WhatsApp (sh-whatsapp)", "WhatsApp (whatsapp)"), runBlocking { requests.statuses("@maya:beeper.com") }.map { it.label })
    }

    @Test
    fun aListThatCantBeHadIsThrown() {
        val requests = BeeperBridgeRequests({ _, _, _ -> 200 to "{}" }) { throw IOException("offline") }
        assertThrows(IOException::class.java) { runBlocking { requests.statuses("@maya:beeper.com") } }
    }
}
