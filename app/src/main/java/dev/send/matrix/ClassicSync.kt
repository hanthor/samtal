package dev.send.matrix

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.Reader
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
    /**
     * One request, which waits up to so many milliseconds for something new; the SDK remembers where it
     * was. True where the answer named a conversation; an answer naming none is presence or account
     * data only, and the next asking is spaced wider for it (see [QUIET_INTERVAL_MS]).
     */
    private val request: suspend (timeoutMs: Long) -> Boolean,
    /** Every answer that arrived. */
    private val arrived: () -> Unit,
    /** It stopped on an error; [start] goes on. */
    private val failed: (Exception) -> Unit,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    @Volatile private var job: Job? = null

    /** When an answer last arrived; null until one has. */
    @Volatile private var lastArrivedAt: Long? = null

    /**
     * How many askings this session has made. Shadow instrumentation for stopping the classic
     * sync after a grace period in the background where a verified pusher covers notifications:
     * the count prices that stop (a 30-second long poll is about 960 askings over an eight-hour
     * night) before anything is stopped. Nothing reads it but Developer options.
     */
    @Volatile var askings = 0
        private set

    /** Whether it is running and an answer arrived within [withinMs]: it is keeping up, not stalled or waiting to restart. */
    fun arrivedWithin(withinMs: Long): Boolean =
        job?.isActive == true && lastArrivedAt?.let { now() - it <= withinMs } == true

    /** Does nothing while it runs. */
    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            // The first answer says at once how things stand.
            var wait = 0L
            while (true) {
                val began = now()
                askings++
                val namedRooms = try {
                    request(wait)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val own = coroutineContext[Job]
                    synchronized(this@ClassicSync) { if (job === own) job = null }
                    failed(error)
                    return@launch
                }
                lastArrivedAt = now()
                arrived()
                // A server that always has something new isn't asked without a pause. Where the answer
                // named no conversation — presence or account data only, which a busy account produces
                // continually — the pause is wider: asking again a second later, up to 3,600 times an
                // hour, bought nothing a conversation shows, where five seconds is at most 720. An
                // answer that did name conversations keeps the one-second spacing, so a burst of real
                // messages is followed as closely as before; only account data can land up to about
                // five seconds later than it would have, and the marks and chat settings have their
                // own askings besides.
                val interval = if (namedRooms) MIN_INTERVAL_MS else QUIET_INTERVAL_MS
                if (wait > 0) (interval - (now() - began)).takeIf { it > 0 }?.let { pause(it) }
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

        /** Spacing after an answer naming no conversation: 720 askings an hour at most, not 3,600. */
        const val QUIET_INTERVAL_MS = 5_000L
    }
}

/** Beeper's room account data for its archive: `{updated_ts, at_ts}`, in milliseconds. */
internal const val INBOX_DONE_EVENT_TYPE = "com.beeper.inbox.done"
private val ROOM_ACCOUNT_DATA_TYPES = listOf("m.tag", BEEPER_MUTE_EVENT_TYPE, INBOX_DONE_EVENT_TYPE)

/** What [RoomMarkStore] asks of the classic sync: labels, their settings, the networks and Beeper's done markers, and as little else as can be. */
internal fun classicMarksFilter(): JSONObject {
    fun none() = JSONObject().put("not_types", JSONArray().put("*"))
    fun only(types: List<String>) = JSONObject().put("types", JSONArray(types))
    return JSONObject()
        .put("presence", none())
        .put("account_data", only(listOf(LABELS_EVENT_TYPE)))
        .put(
            "room",
            JSONObject().put("ephemeral", none()).put("account_data", only(ROOM_ACCOUNT_DATA_TYPES)).put("state", only(ROOM_STATE_TYPES))
                // A change of state since the last time can come here instead.
                .put("timeline", only(ROOM_STATE_TYPES).put("limit", 10)),
        )
}

/** What [RoomMarkStore] needs of one classic sync: [marks] in the shape [RoomMarks.updatedBy] reads, and where to go on. */
internal class ClassicMarks(val marks: JSONObject, val nextBatch: String)

/**
 * Reads a classic sync's [answer] as it arrives and keeps only labels, their settings, the networks and done markers; [first] when it
 * holds everything. For an account with many conversations the first one runs to tens of megabytes: parsed whole it
 * doesn't fit in the memory Android gives an app, so no more than one event of it is held at a time.
 */
internal fun readClassicMarks(answer: Reader, first: Boolean): ClassicMarks {
    val rooms = JSONObject()
    val accountData = JSONObject()
    val global = JSONArray()
    var nextBatch: String? = null
    val said = HashMap<String, JSONObject>()
    JsonReader(answer).use { json ->
        json.fields { part ->
            when (part) {
                "next_batch" -> nextBatch = json.nextString()
                "account_data" -> json.events { if (it.optString("type") == LABELS_EVENT_TYPE) global.put(it) }
                "rooms" -> json.fields { membership ->
                    if (membership != "join") json.skipValue() else json.fields { roomId ->
                        val state = JSONArray()
                        val data = JSONArray()
                        json.fields { field ->
                            when (field) {
                                // A change of state since the last time can come in the timeline instead.
                                "state", "timeline" -> json.events {
                                    if (it.optString("type") !in ROOM_STATE_TYPES) return@events
                                    // Hundreds of rooms repeat the same long list of features; one copy is held.
                                    if (it.optString("type") == ROOM_FEATURES_TYPE) it.optJSONObject("content")?.let { content -> it.put("content", said.getOrPut(content.toString()) { content }) }
                                    state.put(it)
                                }
                                "account_data" -> json.events { if (it.optString("type") in ROOM_ACCOUNT_DATA_TYPES) data.put(it) }
                                else -> json.skipValue()
                            }
                        }
                        if (state.length() > 0) rooms.put(roomId, JSONObject().put("initial", first).put("required_state", state))
                        if (data.length() > 0) accountData.put(roomId, data)
                    }
                }
                else -> json.skipValue()
            }
        }
    }
    return ClassicMarks(
        JSONObject().put("rooms", rooms).put("extensions", JSONObject().put("account_data", JSONObject().put("global", global).put("rooms", accountData))),
        nextBatch ?: throw IOException("The classic sync's answer has no next_batch"),
    )
}

/** Goes through the object that comes next; [field] has to read or skip each value. */
private inline fun JsonReader.fields(field: (name: String) -> Unit) {
    beginObject()
    while (hasNext()) field(nextName())
    endObject()
}

/** Hands the `events` of the object that comes next to [event], one after another. */
private fun JsonReader.events(event: (JSONObject) -> Unit) = fields { name ->
    if (name != "events") {
        skipValue()
    } else {
        beginArray()
        while (hasNext()) (value() as? JSONObject)?.let(event)
        endArray()
    }
}

/** The value that comes next, as org.json would hold it. */
private fun JsonReader.value(): Any = when (peek()) {
    JsonToken.BEGIN_OBJECT -> JSONObject().also { all -> fields { all.put(it, value()) } }
    JsonToken.BEGIN_ARRAY -> JSONArray().also { all ->
        beginArray()
        while (hasNext()) all.put(value())
        endArray()
    }
    JsonToken.BOOLEAN -> nextBoolean()
    // Nothing kept here is a number that has to be exact.
    JsonToken.NUMBER -> nextString()
    JsonToken.NULL -> JSONObject.NULL.also { nextNull() }
    else -> nextString()
}
