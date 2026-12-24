package dev.send.matrix

import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Whether [homeserver] (`https://…`) needs [ClassicSync]: Beeper's sliding sync leaves out every bridged conversation,
 * whether asked for in a list or by name, and says nothing of it.
 */
internal fun needsClassicSync(homeserver: String): Boolean {
    val host = runCatching { URI(homeserver.trim()).host }.getOrNull()?.lowercase() ?: return false
    return host == "beeper.com" || host.endsWith(".beeper.com")
}

/**
 * The sync from before sliding sync, one request after another; the SDK puts what comes into the same store, and so the
 * same conversation list. Used in place of the SDK's sync service, never beside it.
 */
internal class ClassicSync(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    /** One request, which waits up to so many milliseconds for something new; the SDK remembers where it was. */
    private val request: suspend (timeoutMs: Long) -> Unit,
    /** Every answer that arrived. */
    private val arrived: () -> Unit,
    /** It stopped on an error; [start] goes on. */
    private val failed: (Exception) -> Unit,
) {
    private var job: Job? = null

    /** Does nothing while it runs. */
    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            // The first answer says at once how things stand.
            var wait = 0L
            while (true) {
                val began = now()
                try {
                    request(wait)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val own = coroutineContext[Job]
                    synchronized(this@ClassicSync) { if (job === own) job = null }
                    failed(error)
                    return@launch
                }
                arrived()
                // A server that always has something new isn't asked without a pause.
                if (wait > 0) (MIN_INTERVAL_MS - (now() - began)).takeIf { it > 0 }?.let { delay(it) }
                wait = LONG_POLL_MS
            }
        }
    }

    suspend fun stop() {
        cancel()?.join()
    }

    /** [stop], without waiting for it. */
    @Synchronized
    fun cancel(): Job? = job?.also {
        job = null
        it.cancel()
    }

    private companion object {
        const val LONG_POLL_MS = 30_000L
        const val MIN_INTERVAL_MS = 1_000L
    }
}

/** What [RoomMarkStore] asks of the classic sync: labels, their settings and the networks, and as little else as can be. */
internal fun classicMarksFilter(): JSONObject {
    fun none() = JSONObject().put("not_types", JSONArray().put("*"))
    fun only(types: List<String>) = JSONObject().put("types", JSONArray(types))
    return JSONObject()
        .put("presence", none())
        .put("account_data", only(listOf(LABELS_EVENT_TYPE)))
        .put(
            "room",
            JSONObject().put("ephemeral", none()).put("account_data", only(listOf("m.tag"))).put("state", only(BRIDGE_EVENT_TYPES))
                // A change of state since the last time can come here instead.
                .put("timeline", only(BRIDGE_EVENT_TYPES).put("limit", 10)),
        )
}

/** A classic sync's [answer] in the shape of a sliding sync's, which [RoomMarks.updatedBy] reads; [first] when it holds everything. */
internal fun classicMarks(answer: JSONObject, first: Boolean): JSONObject {
    val rooms = JSONObject()
    val tags = JSONObject()
    val joined = answer.optJSONObject("rooms")?.optJSONObject("join") ?: JSONObject()
    for (roomId in joined.keys()) {
        val room = joined.optJSONObject(roomId) ?: continue
        val state = JSONArray()
        for (part in listOf("state", "timeline")) {
            val events = room.optJSONObject(part)?.optJSONArray("events") ?: continue
            for (i in 0 until events.length()) state.put(events.get(i))
        }
        rooms.put(roomId, JSONObject().put("initial", first).put("required_state", state))
        room.optJSONObject("account_data")?.optJSONArray("events")?.let { tags.put(roomId, it) }
    }
    val global = answer.optJSONObject("account_data")?.optJSONArray("events") ?: JSONArray()
    return JSONObject().put("rooms", rooms).put("extensions", JSONObject().put("account_data", JSONObject().put("global", global).put("rooms", tags)))
}
