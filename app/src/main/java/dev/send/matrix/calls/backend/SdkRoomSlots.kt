/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package dev.send.matrix.calls.backend

import io.element.android.call.api.ElementCallDispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import org.matrix.rtc.FfiEventEncryption
import org.matrix.rtc.FfiEventIn
import org.matrix.rustcomponents.sdk.Client
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** The `m.rtc.slot` spellings, which the core asks for as state. */
internal val SLOT_EVENT_TYPES = setOf("m.rtc.slot", "org.matrix.msc4143.rtc.slot")

private const val RETRY_AFTER_MS = 5_000L

/** Renewal wakes re-read the slot state at most this often; a presence change re-reads at once. */
internal const val SLOT_WAKE_THROTTLE_MS = 30_000L
internal const val SLOT_CONNECT_TIMEOUT_MS = 10_000
internal const val SLOT_READ_TIMEOUT_MS = 15_000
private val json = Json { ignoreUnknownKeys = true }

/**
 * The room's slot state as complete sets per type, read from the homeserver rather than the SDK's store: the store only
 * holds sliding sync's `required_state`, which has no slot type, so it reads every room as slotless and the sticky formats
 * could never join. As the core's own SDK backend does (`matrix-rtc-matrix-sdk` `state_snapshot`). Read again whenever
 * [wakes] (the room's sticky set) changes after its first value; a failed read is retried and never delivered as
 * "no slots". A wake that only renews who is already there is throttled (see [SlotWakeGate]), and a set identical to
 * the last one delivered is not delivered again.
 */
internal fun Client.slotEventSets(
    roomId: String,
    eventTypes: List<String>,
    wakes: Flow<List<FfiEventIn>>,
    dispatchers: ElementCallDispatchers,
): Flow<Map<String, List<FfiEventIn>>> =
    gatedSlotEventSets(roomId, wakes) { readState(roomId, eventTypes) }.flowOn(dispatchers.io)

/** One sticky set as it arrived, numbered so the set that primed the gate is never decided on twice. */
private class Wake(val sequence: Long, val events: List<FfiEventIn>)

internal fun gatedSlotEventSets(
    roomId: String,
    wakes: Flow<List<FfiEventIn>>,
    throttleMs: Long = SLOT_WAKE_THROTTLE_MS,
    nowMs: () -> Long = System::currentTimeMillis,
    read: suspend () -> Map<String, List<FfiEventIn>>,
): Flow<Map<String, List<FfiEventIn>>> = channelFlow {
    val gate = SlotWakeGate(throttleMs)
    suspend fun readUntilRead() {
        while (true) {
            runCatchingExceptions { read() }
                .onSuccess {
                    gate.markRead(nowMs())
                    return send(it)
                }
                .onFailure { Timber.w(it, "MatrixRTC backend: could not read the slot state of $roomId") }
            delay(RETRY_AFTER_MS)
        }
    }
    // Collect wakes from the start, keeping the first apart: it primes the gate's idea of who is present, and a
    // presence change that lands while the first read is still running must still wake a second read, not be
    // folded into the prime. Later wakes conflate to the newest, which is all a re-read decision needs.
    val firstWake = MutableStateFlow<Wake?>(null)
    val wakeChannel = Channel<Wake>(Channel.CONFLATED)
    launch {
        var sequence = 0L
        wakes.collect { events ->
            val wake = Wake(sequence++, events)
            firstWake.compareAndSet(null, wake)
            wakeChannel.trySend(wake)
        }
    }
    readUntilRead()
    val prime = firstWake.value ?: wakeChannel.receive()
    gate.prime(prime.events)
    var pending: Wake? = null
    while (true) {
        val wake = pending ?: wakeChannel.receive()
        pending = null
        if (wake.sequence <= prime.sequence) continue
        when (val decision = gate.decide(wake.events, nowMs())) {
            SlotWakeGate.Decision.Immediate -> readUntilRead()
            is SlotWakeGate.Decision.Deferred -> {
                // Wait out the throttle, unless another wake lands first: a presence change in it re-reads at
                // once, a further renewal just re-decides against the same deadline.
                pending = withTimeoutOrNull(decision.delayMs) { wakeChannel.receive() }
                if (pending == null) readUntilRead()
            }
        }
    }
}.distinctUntilChanged()

/**
 * Decides whether a sticky-set change is worth a slot re-read. Presence is who is there: how many sticky events
 * each sender holds of each type. A change to that (someone joining, leaving, or adding a device) reads at once,
 * because that is when a slot that opened since matters. The same presence under new event IDs is a renewal, and
 * renewals arrive for as long as a call lasts; those re-read at most once per [throttleMs], trailing, so a slot
 * change a renewal was hiding is still seen within the throttle window.
 */
internal class SlotWakeGate(private val throttleMs: Long = SLOT_WAKE_THROTTLE_MS) {
    sealed interface Decision {
        data object Immediate : Decision
        data class Deferred(val delayMs: Long) : Decision
    }

    private var presence: Map<Pair<String, String>, Int>? = null
    private var lastReadAtMs: Long? = null

    /** The first sticky set, which the initial read already covers: remember who is there, read nothing. */
    fun prime(events: List<FfiEventIn>) {
        presence = presenceOf(events)
    }

    fun markRead(nowMs: Long) {
        lastReadAtMs = nowMs
    }

    fun decide(events: List<FfiEventIn>, nowMs: Long): Decision {
        val now = presenceOf(events)
        val changed = presence != null && now != presence
        presence = now
        if (changed) return Decision.Immediate
        val lastRead = lastReadAtMs ?: return Decision.Immediate
        val elapsed = nowMs - lastRead
        return if (elapsed >= throttleMs) Decision.Immediate else Decision.Deferred(throttleMs - elapsed)
    }

    private fun presenceOf(events: List<FfiEventIn>): Map<Pair<String, String>, Int> =
        events.groupingBy { it.eventType to it.sender }.eachCount()
}

private fun Client.readState(roomId: String, eventTypes: List<String>): Map<String, List<FfiEventIn>> {
    val session = session()
    val url = URL("${session.homeserverUrl.trimEnd('/')}/_matrix/client/v3/rooms/${URLEncoder.encode(roomId, "UTF-8")}/state")
    val connection = url.openConnection() as HttpURLConnection
    try {
        connection.applySlotTimeouts()
        connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
        check(connection.responseCode == HttpURLConnection.HTTP_OK) { "GET /state answered ${connection.responseCode}" }
        return parseSlotState(connection.inputStream.bufferedReader().use { it.readText() }, eventTypes)
    } finally {
        connection.disconnect()
    }
}

/** A hung read must fail into the retry loop, not hold the slot feed (and its wakes) forever. */
internal fun HttpURLConnection.applySlotTimeouts() {
    connectTimeout = SLOT_CONNECT_TIMEOUT_MS
    readTimeout = SLOT_READ_TIMEOUT_MS
}

/**
 * The slot events in a `GET /state` answer, grouped by type with every asked-for type present. The answer is the
 * room's whole state, so the type filter runs before conversion: only slot events pay for building an [FfiEventIn]
 * and re-encoding their content, and a malformed event of any other type is never even looked at.
 */
internal fun parseSlotState(body: String, eventTypes: List<String>): Map<String, List<FfiEventIn>> {
    val wanted = eventTypes.toSet()
    val events = json.parseToJsonElement(body) as JsonArray
    val slots = events
        .mapNotNull { it as? JsonObject }
        .filter { (it["type"] as? JsonPrimitive)?.contentOrNull in wanted }
        .mapNotNull { it.toFfiEventIn() }
    val byType = slots.groupBy { it.eventType }
    return eventTypes.associateWith { type -> byType[type].orEmpty() }
}

private fun JsonObject.toFfiEventIn(): FfiEventIn? {
    fun string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    return FfiEventIn(
        eventId = string("event_id") ?: return null,
        sender = string("sender") ?: return null,
        eventType = string("type") ?: return null,
        stateKey = string("state_key"),
        originServerTs = (this["origin_server_ts"] as? JsonPrimitive)?.longOrNull?.toULong() ?: return null,
        contentJson = json.encodeToString(JsonObject.serializer(), this["content"] as? JsonObject ?: return null),
        encryption = FfiEventEncryption(encrypted = false, senderDeviceId = null, senderConfirmed = null),
    )
}
