package dev.send.matrix

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import org.json.JSONArray

/** Where a bridge says an own message got to on its network. */
enum class BridgeDelivery { Unconfirmed, Delivered, Failed }

internal data class SendStatusReport(val delivery: BridgeDelivery, val atMillis: Long)

/** The event a bridge reports with; the SDK's timeline leaves it out. */
internal const val SEND_STATUS_TYPE = "com.beeper.message_send_status"

private const val FIRST_LOOK_MILLIS = 2_000L
private const val LAST_LOOK_MILLIS = 30_000L

/** Looks after one message before giving up until the next: a bridge that hasn't said by then isn't asked all day. */
internal const val SEND_STATUS_LOOKS = 12

/**
 * Whether the reports are worth asking for again after [looks] looks: not once the newest own message is delivered,
 * and not for ever. A failure is asked about again, since a bridge that failed once may yet deliver.
 */
internal fun sendStatusesWorthAsking(reports: Map<String, SendStatusReport>, newestOwn: String?, looks: Int): Boolean =
    newestOwn != null && looks in 0 until SEND_STATUS_LOOKS && reports[newestOwn]?.delivery != BridgeDelivery.Delivered

/** The latest report of [botId] on each message among [events]. `internal_error` is for bug reports and isn't read. */
internal fun parseSendStatuses(events: JSONArray, botId: String): Map<String, SendStatusReport> {
    var reports = emptyMap<String, SendStatusReport>()
    for (index in 0 until events.length()) {
        val event = events.optJSONObject(index) ?: continue
        if (event.optString("type") != SEND_STATUS_TYPE || event.optString("sender") != botId) continue
        val content = event.optJSONObject("content") ?: continue
        val target = content.optJSONObject("m.relates_to")?.optString("event_id")?.ifEmpty { null } ?: continue
        val delivery = when (content.optString("status")) {
            "FAIL_RETRIABLE", "FAIL_PERMANENT" -> BridgeDelivery.Failed
            "SUCCESS" -> if ((content.optJSONArray("delivered_to_users")?.length() ?: 0) > 0) BridgeDelivery.Delivered else BridgeDelivery.Unconfirmed
            else -> BridgeDelivery.Unconfirmed
        }
        reports = mergeSendStatuses(reports, mapOf(target to SendStatusReport(delivery, event.optLong("origin_server_ts"))))
    }
    return reports
}

/** [known] with what is newer in [newer]; reports that have left the newest page stay. */
internal fun mergeSendStatuses(known: Map<String, SendStatusReport>, newer: Map<String, SendStatusReport>): Map<String, SendStatusReport> =
    known + newer.filter { (target, report) -> report.atMillis >= (known[target]?.atMillis ?: Long.MIN_VALUE) }

internal fun withSendStatuses(messages: List<MatrixMessage>, reports: Map<String, SendStatusReport>): List<MatrixMessage> =
    if (reports.isEmpty()) messages else messages.map { message ->
        val report = reports[message.id]
        if (message.own && report != null) message.copy(bridged = report.delivery) else message
    }

/**
 * [messages] of the open conversation with what its bridge reported. While it is [inFront] the reports are asked for
 * after each own message, soon at first (the bridge takes a moment) and then less often.
 */
@Composable
internal fun rememberSendStatuses(
    repository: MatrixRepository,
    roomId: String,
    messages: List<MatrixMessage>,
    inFront: Boolean,
): List<MatrixMessage> {
    val marks by repository.roomMarks.marks.collectAsState()
    val botId = marks.bridge(roomId)?.botId
    var reports by remember(roomId, botId) { mutableStateOf(emptyMap<String, SendStatusReport>()) }
    // Only a message the homeserver has can be reported on.
    val newestOwn = messages.lastOrNull { it.own && it.status == DeliveryStatus.Sent }?.id
    LaunchedEffect(roomId, botId, newestOwn, inFront) {
        if (botId == null || newestOwn == null || !inFront) return@LaunchedEffect
        var wait = FIRST_LOOK_MILLIS
        var looks = 0
        while (sendStatusesWorthAsking(reports, newestOwn, looks)) {
            repository.sendStatuses(roomId, botId)?.let { reports = mergeSendStatuses(reports, it) }
            looks++
            if (!sendStatusesWorthAsking(reports, newestOwn, looks)) break
            delay(wait)
            wait = (wait * 2).coerceAtMost(LAST_LOOK_MILLIS)
        }
    }
    return remember(messages, reports) { withSendStatuses(messages, reports) }
}
