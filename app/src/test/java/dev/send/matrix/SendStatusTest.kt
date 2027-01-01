package dev.send.matrix

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
        val looks = SendStatusLooks()
        // Nothing of ours to ask about, nothing asked.
        assertEquals(null, looks.delayBeforeLook(0, null, delivered = false))
        assertEquals(0L, looks.delayBeforeLook(0, "\$a", delivered = false))
        looks.recordLook(0)
        // A bridge that failed once may yet deliver, so an undelivered message is asked about again.
        assertEquals(2_000L, looks.delayBeforeLook(0, "\$a", delivered = false))
        assertEquals(null, looks.delayBeforeLook(2_000, "\$a", delivered = true))
    }

    @Test
    fun looksRunOutAndTheNextMessageStartsOver() {
        val looks = SendStatusLooks()
        var at = 0L
        repeat(SEND_STATUS_LOOKS) {
            at += looks.delayBeforeLook(at, "\$a", delivered = false)!!
            looks.recordLook(at)
        }
        // Looks that found nothing — a slow or dropped connection among them — still run out.
        assertEquals(null, looks.delayBeforeLook(at, "\$a", delivered = false))
        // The next message is looked for again, no sooner than the first wait after the last look.
        assertEquals(2_000L, looks.delayBeforeLook(at, "\$b", delivered = false))
        assertEquals(0L, looks.delayBeforeLook(at + 2_000, "\$b", delivered = false))
    }

    @Test
    fun aBurstSharesOneScheduleOfLooks() {
        val looks = SendStatusLooks()
        val lookedAt = mutableListOf<Long>()
        var at = 0L
        // Twenty messages a second apart, none confirmed yet: the looks stay on the one schedule — at once, then
        // after waits of 2, 4, 8 and 16 seconds — instead of an immediate look restarting per message.
        for (message in 1..20) {
            val newest = "\$m$message"
            while (true) {
                val wait = looks.delayBeforeLook(at, newest, delivered = false) ?: break
                if (at + wait > message * 1_000L) break
                at += wait
                lookedAt += at
                looks.recordLook(at)
            }
            at = message * 1_000L
        }
        assertEquals(listOf(0L, 2_000L, 6_000L, 14_000L), lookedAt)
    }

    @Test
    fun aMessageAfterADeliveredOneWaitsForTheBridge() {
        val looks = SendStatusLooks()
        assertEquals(0L, looks.delayBeforeLook(0, "\$a", delivered = false))
        looks.recordLook(0)
        assertEquals(null, looks.delayBeforeLook(0, "\$a", delivered = true))
        // Sent half a second after the look that confirmed the last: not asked about at once, and the waits
        // start over rather than carrying on from where the last message left them.
        assertEquals(1_500L, looks.delayBeforeLook(500, "\$b", delivered = false))
        looks.recordLook(2_000)
        assertEquals(2_000L, looks.delayBeforeLook(2_000, "\$b", delivered = false))
        // Long after the last look, a new message is looked for at once again.
        assertEquals(null, looks.delayBeforeLook(4_000, "\$b", delivered = true))
        assertEquals(0L, looks.delayBeforeLook(600_000, "\$c", delivered = false))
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
