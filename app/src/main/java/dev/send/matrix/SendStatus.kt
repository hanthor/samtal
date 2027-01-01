package dev.send.matrix

import android.os.SystemClock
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
 * When the bridge reports are worth asking for again. One message is looked for at once, then after a wait that
 * doubles from [FIRST_LOOK_MILLIS] to [LAST_LOOK_MILLIS], at most [SEND_STATUS_LOOKS] looks, and not once it is
 * delivered; a failure is asked about again, since a bridge that failed once may yet deliver.
 *
 * The schedule is kept across messages rather than restarted by each: a burst of own messages used to restart the
 * asking on every message — an immediate look each, the waits back to the shortest — where one look already
 * scheduled answers for the whole burst. A newer message while the last is still unconfirmed inherits the schedule
 * (its own count of looks starts over, so it is not given up on early); one after a delivered or given-up message
 * starts the waits over, still no sooner than [FIRST_LOOK_MILLIS] after the last look, which a bridge that has only
 * just been handed the message cannot have answered yet.
 */
internal class SendStatusLooks {
    private var target: String? = null
    private var looks = 0
    private var waitMillis = FIRST_LOOK_MILLIS
    private var lastLookAt: Long? = null
    private var nextLookAt = 0L

    /** Whether [target] is still being looked for: neither delivered nor given up on. */
    private var unconfirmed = false

    /**
     * How long to wait before the next look for [newestOwn] at [now], or null when asking is not worth it: nothing
     * of ours, [delivered], or [SEND_STATUS_LOOKS] looks already spent on it.
     */
    fun delayBeforeLook(now: Long, newestOwn: String?, delivered: Boolean): Long? {
        if (newestOwn == null) return null
        if (newestOwn != target) {
            if (!unconfirmed) {
                waitMillis = FIRST_LOOK_MILLIS
                nextLookAt = lastLookAt?.plus(FIRST_LOOK_MILLIS) ?: now
            }
            target = newestOwn
            looks = 0
        }
        if (delivered || looks >= SEND_STATUS_LOOKS) {
            unconfirmed = false
            return null
        }
        unconfirmed = true
        return (nextLookAt - now).coerceAtLeast(0)
    }

    /** A look happened at [now]; the next waits longer, up to [LAST_LOOK_MILLIS]. */
    fun recordLook(now: Long) {
        looks++
        lastLookAt = now
        nextLookAt = now + waitMillis
        waitMillis = (waitMillis * 2).coerceAtMost(LAST_LOOK_MILLIS)
        if (looks >= SEND_STATUS_LOOKS) unconfirmed = false
    }
}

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
    // Kept across messages, so a burst shares one schedule of looks instead of restarting it per message.
    val looks = remember(roomId, botId) { SendStatusLooks() }
    // Only a message the homeserver has can be reported on.
    val newestOwn = messages.lastOrNull { it.own && it.status == DeliveryStatus.Sent }?.id
    LaunchedEffect(roomId, botId, newestOwn, inFront) {
        if (botId == null || newestOwn == null || !inFront) return@LaunchedEffect
        while (true) {
            val wait = looks.delayBeforeLook(
                SystemClock.elapsedRealtime(), newestOwn, reports[newestOwn]?.delivery == BridgeDelivery.Delivered,
            ) ?: break
            if (wait > 0) delay(wait)
            repository.sendStatuses(roomId, botId)?.let { reports = mergeSendStatuses(reports, it) }
            looks.recordLook(SystemClock.elapsedRealtime())
        }
    }
    return remember(messages, reports) { withSendStatuses(messages, reports) }
}
