package dev.send.matrix

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class SendStatusTest {
    private val bot = "@whatsappbot:example.org"

    /** What a mautrix bridge sends about a message it was given. */
    private fun status(target: String, status: String, at: Long, sender: String = bot, delivered: List<String>? = null) = JSONObject()
        .put("type", "com.beeper.message_send_status")
        .put("sender", sender)
        .put("origin_server_ts", at)
        .put(
            "content",
            JSONObject()
                .put("network", "whatsapp")
                .put("m.relates_to", JSONObject().put("rel_type", "m.reference").put("event_id", target))
                .put("status", status)
                .put("internal_error", "websocket closed")
                .apply { if (delivered != null) put("delivered_to_users", JSONArray(delivered)) },
        )

    private fun parse(vararg events: JSONObject) = parseSendStatuses(JSONArray(events.toList()), bot).mapValues { it.value.delivery }

    private fun own(id: String, status: DeliveryStatus = DeliveryStatus.Sent, bridged: BridgeDelivery = BridgeDelivery.Unconfirmed) =
        MatrixMessage(id = id, sender = "@me:example.org", text = "Hi", own = true, timestampMillis = 0, reactions = emptyList(), status = status, bridged = bridged)

    @Test
    fun readsWhatTheBridgeReports() {
        assertEquals(
            mapOf(
                "\$retriable" to BridgeDelivery.Failed,
                "\$permanent" to BridgeDelivery.Failed,
                "\$delivered" to BridgeDelivery.Delivered,
                "\$pending" to BridgeDelivery.Unconfirmed,
                "\$success" to BridgeDelivery.Unconfirmed,
                "\$nobody" to BridgeDelivery.Unconfirmed,
            ),
            parse(
                status("\$retriable", "FAIL_RETRIABLE", 1),
                status("\$permanent", "FAIL_PERMANENT", 2),
                status("\$delivered", "SUCCESS", 3, delivered = listOf("@whatsapp_1:example.org")),
                status("\$pending", "PENDING", 4),
                status("\$success", "SUCCESS", 5),
                status("\$nobody", "SUCCESS", 6, delivered = emptyList()),
            ),
        )
    }

    @Test
    fun theLatestReportWinsInAnyOrder() {
        val failed = status("\$a", "FAIL_RETRIABLE", 10)
        val retried = status("\$a", "SUCCESS", 20)
        assertEquals(mapOf("\$a" to BridgeDelivery.Unconfirmed), parse(failed, retried))
        assertEquals(mapOf("\$a" to BridgeDelivery.Unconfirmed), parse(retried, failed))
        val later = parseSendStatuses(JSONArray(listOf(retried)), bot)
        val earlier = parseSendStatuses(JSONArray(listOf(failed)), bot)
        assertEquals(later, mergeSendStatuses(earlier, later))
        assertEquals(later, mergeSendStatuses(later, earlier))
        // One that has dropped out of the newest page stays known.
        assertEquals(setOf("\$a", "\$b"), mergeSendStatuses(later, parseSendStatuses(JSONArray(listOf(status("\$b", "PENDING", 30))), bot)).keys)
    }

    @Test
    fun onlyTheBridgeBotCounts() {
        assertEquals(emptyMap<String, BridgeDelivery>(), parse(status("\$a", "FAIL_PERMANENT", 1, sender = "@mallory:example.org")))
        val other = status("\$a", "FAIL_PERMANENT", 1).put("type", "m.room.message")
        val untargeted = status("\$a", "FAIL_PERMANENT", 1).apply { getJSONObject("content").remove("m.relates_to") }
        assertEquals(emptyMap<String, BridgeDelivery>(), parse(other, untargeted))
    }

    @Test
    fun reportsReachOwnMessagesOnly() {
        val reports = parseSendStatuses(JSONArray(listOf(status("\$a", "FAIL_PERMANENT", 1), status("\$b", "FAIL_PERMANENT", 1))), bot)
        val theirs = own("\$b").copy(own = false)
        assertEquals(listOf(own("\$a", bridged = BridgeDelivery.Failed), theirs, own("\$c")), withSendStatuses(listOf(own("\$a"), theirs, own("\$c")), reports))
    }

    @Test
    fun askingStopsOnceDeliveredAndDoesNotGoOnForEver() {
        fun reports(delivery: BridgeDelivery) = mapOf("\$a" to SendStatusReport(delivery, 1))
        assertTrue(sendStatusesWorthAsking(emptyMap(), "\$a", looks = 0))
        // A bridge that failed once may yet deliver.
        assertTrue(sendStatusesWorthAsking(reports(BridgeDelivery.Failed), "\$a", looks = 1))
        assertTrue(sendStatusesWorthAsking(reports(BridgeDelivery.Unconfirmed), "\$a", looks = SEND_STATUS_LOOKS - 1))
        assertFalse(sendStatusesWorthAsking(reports(BridgeDelivery.Delivered), "\$a", looks = 0))
        assertFalse(sendStatusesWorthAsking(reports(BridgeDelivery.Delivered), "\$a", looks = 1))
        // Looks that found nothing — a slow or dropped connection among them — still run out.
        assertFalse(sendStatusesWorthAsking(emptyMap(), "\$a", looks = SEND_STATUS_LOOKS))
        // A count of looks gone wrong stops asking rather than asking for ever.
        assertFalse(sendStatusesWorthAsking(emptyMap(), "\$a", looks = -1))
        // Nothing of ours to ask about, nothing asked.
        assertFalse(sendStatusesWorthAsking(emptyMap(), null, looks = 0))
    }

    @Test
    fun labelsEveryCase() {
        fun label(bridged: BridgeDelivery, readers: Int = 0, direct: Boolean = true, status: DeliveryStatus = DeliveryStatus.Sent) =
            deliveryLabel(own("\$a", status, bridged), readers, direct)
        assertEquals("Sent", label(BridgeDelivery.Unconfirmed))
        assertEquals("Delivered", label(BridgeDelivery.Delivered))
        assertEquals("Read", label(BridgeDelivery.Delivered, readers = 1))
        assertEquals("Seen by 2", label(BridgeDelivery.Delivered, readers = 2, direct = false))
        assertEquals("Not delivered", label(BridgeDelivery.Failed))
        // A bridge that gives up often says so in a message of its own, which counts its bot among the readers.
        assertEquals("Not delivered", label(BridgeDelivery.Failed, readers = 1))
        assertEquals("Sending…", label(BridgeDelivery.Failed, status = DeliveryStatus.Sending))
        assertEquals("Not sent", label(BridgeDelivery.Failed, status = DeliveryStatus.Failed))
    }
}
