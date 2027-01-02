package dev.send.matrix

import java.io.IOException
import java.io.Reader
import java.io.StringReader
import java.net.URLEncoder
import java.util.IdentityHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** What the homeserver keeps about the conversations and the SDK doesn't hand out. */
internal data class RoomMarks(
    /** Labels (room tags starting with `u.`) by room ID. */
    val labels: Map<String, Set<String>> = emptyMap(),
    /** What this account chose for its labels (account data [LABELS_EVENT_TYPE]). */
    val labelSettings: Map<String, LabelSettings> = emptyMap(),
    /** The networks of bridged conversations, by room ID and then by the state event that says so. */
    val bridges: Map<String, Map<String, BridgedNetwork>> = emptyMap(),
    /** Conversations muted through [BEEPER_MUTE_EVENT_TYPE]: until when, in milliseconds; negative for good. */
    val mutes: Map<String, Long> = emptyMap(),
    /** What bridged conversations can do, by room ID and then by the state key of the event that says so. */
    val features: Map<String, Map<String, RoomFeatures>> = emptyMap(),
    /** Until when Beeper counts a conversation as done (`at_ts` of [INBOX_DONE_EVENT_TYPE]), by room ID; Beeper accounts only. */
    val done: Map<String, Long> = emptyMap(),
) {
    /** Whether [roomId] is muted that way at [now]. */
    fun mutedAt(roomId: String, now: Long): Boolean = mutes[roomId]?.let { it < 0 || it > now } == true

    fun mutedRooms(now: Long): Set<String> = mutes.keys.filterTo(HashSet()) { mutedAt(it, now) }

    fun withMute(roomId: String, until: Long): RoomMarks = copy(mutes = if (until == 0L) mutes - roomId else mutes + (roomId to until))

    /** Null where no bridge has said, and everything is offered. */
    fun features(roomId: String): RoomFeatures? = features[roomId]?.minByOrNull { it.key }?.value

    /** The network [roomId] is bridged to; the same one each time if there are several. */
    fun bridge(roomId: String): BridgedNetwork? = bridges[roomId]?.minByOrNull { it.key }?.value

    /**
     * [room] as the list shows it: the room itself when the marks say nothing new about it, so publishing a
     * list of thousands doesn't copy every conversation (and every downstream equality check stays cheap).
     */
    fun applyTo(room: MatrixRoom): MatrixRoom {
        val own = labels[room.id].orEmpty()
        // Done in Beeper's apps until a newer message arrives. It is listed with the archived ones only, so it isn't pinned there.
        val isDone = done[room.id]?.let { it >= (room.lastTimestampMillis ?: 0L) } == true
        val hidden = own.any { labelSettings[it]?.hidden == true }
        val bridge = bridge(room.id)
        val archived = room.archived || isDone
        val pinned = room.pinned && !isDone
        if (room.labels == own && room.hiddenByLabel == hidden && room.bridge == bridge && room.archived == archived && room.pinned == pinned) return room
        return room.copy(labels = own, hiddenByLabel = hidden, bridge = bridge, archived = archived, pinned = pinned)
    }

    /** With [roomId] done up to [at]; a time before [EARLIEST_DONE_MILLIS] takes that back. */
    fun withDone(roomId: String, at: Long): RoomMarks = copy(done = if (at >= EARLIEST_DONE_MILLIS) done + (roomId to at) else done - roomId)

    /** Whether the labels of [roomId] let a message notify; [mention] is null when it isn't known. The strictest counts. */
    fun allowNotification(roomId: String, mention: Boolean?, now: Long = System.currentTimeMillis()): Boolean = !mutedAt(roomId, now) && labels[roomId].orEmpty().all { label ->
        when (labelSettings[label]?.notifications) {
            NotificationLevel.Off -> false
            NotificationLevel.Mentions -> mention != false
            NotificationLevel.All, null -> true
        }
    }

    fun withLabels(roomId: String, change: (Set<String>) -> Set<String>): RoomMarks {
        val next = change(labels[roomId].orEmpty())
        return copy(labels = if (next.isEmpty()) labels - roomId else labels + (roomId to next))
    }

    /** With what a sliding sync [response] says is new; Beeper's done markers only with [inbox]. */
    fun updatedBy(response: JSONObject, inbox: Boolean = false): RoomMarks {
        val answered = response.optJSONObject("rooms") ?: JSONObject()
        var next = withBridgesFrom(answered).withFeaturesFrom(answered)
        val accountData = response.optJSONObject("extensions")?.optJSONObject("account_data") ?: return next
        accountData.optJSONArray("global").objects().lastOrNull { it.optString("type") == LABELS_EVENT_TYPE }?.let {
            val settings = parseLabelSettings(it.optJSONObject("content"))
            if (settings != next.labelSettings) next = next.copy(labelSettings = settings)
        }
        val rooms = accountData.optJSONObject("rooms") ?: return next
        // One copy of each map for the whole answer, made only if something in it changes: copying the whole
        // labels (or mutes, or done) map for every conversation made a first fetch of k conversations copy
        // about k²/2 entries. A null wanted value takes the conversation out of the map.
        var labels: MutableMap<String, Set<String>>? = null
        var mutes: MutableMap<String, Long>? = null
        var done: MutableMap<String, Long>? = null
        fun <V> put(changed: MutableMap<String, V>?, base: Map<String, V>, roomId: String, wanted: V?): MutableMap<String, V>? {
            if ((changed ?: base)[roomId] == wanted) return changed
            return (changed ?: base.toMutableMap()).also { if (wanted == null) it.remove(roomId) else it[roomId] = wanted }
        }
        for (roomId in rooms.keys()) {
            val events = rooms.optJSONArray(roomId).objects()
            events.lastOrNull { it.optString("type") == BEEPER_MUTE_EVENT_TYPE }?.let {
                val until = it.optJSONObject("content")?.optLong("muted_until") ?: 0
                mutes = put(mutes, next.mutes, roomId, until.takeIf { value -> value != 0L })
            }
            events.lastOrNull { it.optString("type") == "m.tag" }?.let { tags ->
                val wanted = tags.optJSONObject("content")?.optJSONObject("tags")?.keys()?.asSequence().orEmpty().filter(::isLabelTag).toSet()
                labels = put(labels, next.labels, roomId, wanted.ifEmpty { null })
            }
            if (!inbox) continue
            // optLong: the classic sync's reader hands numbers over as strings.
            events.lastOrNull { it.optString("type") == INBOX_DONE_EVENT_TYPE }?.let {
                val at = it.optJSONObject("content")?.optLong("at_ts") ?: 0L
                done = put(done, next.done, roomId, at.takeIf { value -> value >= EARLIEST_DONE_MILLIS })
            }
        }
        if (labels == null && mutes == null && done == null) return next
        return next.copy(labels = labels ?: next.labels, mutes = mutes ?: next.mutes, done = done ?: next.done)
    }

    /**
     * [base] with what [rooms] say anew: [read] turns one state event into its key and value (a null value
     * takes that key out), or null for an event that says nothing here. At most one copy of the whole map,
     * made only when a conversation actually changes, and a conversation whose events leave it as it was
     * keeps the map it had. Copying both maps on every answer, changed or not, made the steady state — an
     * answer a minute, changing one conversation or none — copy a large account's thousands of bridge and
     * feature entries each time, and left the unchanged check in `publish` comparing them entry by entry.
     * A room sent anew (`initial`) comes with all its state, any other only with what changed.
     */
    private fun <V> withRoomsFrom(
        rooms: JSONObject,
        base: Map<String, Map<String, V>>,
        read: (JSONObject) -> Pair<String, V?>?,
    ): Map<String, Map<String, V>> {
        var next: MutableMap<String, Map<String, V>>? = null
        for (roomId in rooms.keys()) {
            val room = rooms.optJSONObject(roomId) ?: continue
            val initial = room.optBoolean("initial")
            val before = base[roomId]
            var said: MutableMap<String, V>? = if (initial) mutableMapOf() else null
            for (event in room.optJSONArray("required_state").objects()) {
                val (key, value) = read(event) ?: continue
                if ((said ?: before.orEmpty())[key] == value) continue
                said = (said ?: before.orEmpty().toMutableMap()).also {
                    if (value == null) it.remove(key) else it[key] = value
                }
            }
            if (!initial && said == null) continue
            val wanted = said?.takeIf { it.isNotEmpty() }
            if (wanted == before) continue
            next = (next ?: base.toMutableMap()).also {
                if (wanted == null) it.remove(roomId) else it[roomId] = wanted
            }
        }
        return next ?: base
    }

    private fun withBridgesFrom(rooms: JSONObject): RoomMarks {
        val next = withRoomsFrom(rooms, bridges) { event ->
            val type = event.optString("type")
            if (type !in BRIDGE_EVENT_TYPES) {
                null
            } else {
                "$type ${event.optString("state_key")}" to parseBridge(event.optJSONObject("content"), event.optString("sender"))
            }
        }
        return if (next === bridges) this else copy(bridges = next)
    }

    private fun withFeaturesFrom(rooms: JSONObject): RoomMarks {
        // Most rooms of one bridge say the same, so they share it; and where the reader already handed the
        // same content object to every room that said it (the classic sync's, which keeps one copy of a
        // repeated long list), that content is parsed once, not once a conversation.
        val known = HashMap<RoomFeatures, RoomFeatures>()
        val parsedByContent = IdentityHashMap<JSONObject, RoomFeatures?>()
        fun parse(content: JSONObject?): RoomFeatures? {
            if (content == null) return null
            if (parsedByContent.containsKey(content)) return parsedByContent[content]
            return parseRoomFeatures(content)?.let { known.getOrPut(it) { it } }.also { parsedByContent[content] = it }
        }
        val next = withRoomsFrom(rooms, features) { event ->
            if (event.optString("type") != ROOM_FEATURES_TYPE) {
                null
            } else {
                event.optString("state_key") to parse(event.optJSONObject("content"))
            }
        }
        return if (next === features) this else copy(features = next)
    }

    fun toJson(): JSONObject = toJsonWithoutFeatures().also { json ->
        val sets = LinkedHashMap<RoomFeatures, Int>()
        val rooms = JSONObject()
        features.forEach { (room, said) ->
            rooms.put(room, JSONObject().also { byKey -> said.forEach { (key, value) -> byKey.put(key, sets.getOrPut(value) { sets.size }) } })
        }
        json.put("feature_sets", JSONArray().also { all -> sets.keys.forEach { all.put(it.toJson()) } }).put("features", rooms)
    }

    private fun toJsonWithoutFeatures(): JSONObject = JSONObject()
        .put("bridges", JSONObject().also { all ->
            bridges.forEach { (room, networks) -> all.put(room, JSONObject().also { byEvent -> networks.forEach { (event, network) -> byEvent.put(event, network.toJson()) } }) }
        })
        .put("labels", JSONObject().also { all -> labels.forEach { (room, tags) -> all.put(room, JSONArray(tags.toList())) } })
        .put("settings", labelSettingsJson(labelSettings))
        .put("mutes", JSONObject().also { all -> mutes.forEach { (room, until) -> all.put(room, until) } })
        .put("done", JSONObject().also { all -> done.forEach { (room, at) -> all.put(room, at) } })

    companion object {
        /**
         * No conversation was done before this (September 2001). Taking a marker back counts `at_delta` from the
         * homeserver's clock with this phone's time, so what is left is the difference of the two: often a little
         * above 0.
         */
        private const val EARLIEST_DONE_MILLIS = 1_000_000_000_000L

        fun fromJson(json: JSONObject): RoomMarks {
            val labels = json.optJSONObject("labels") ?: JSONObject()
            val bridges = json.optJSONObject("bridges") ?: JSONObject()
            val sets = json.optJSONArray("feature_sets").objects().map { parseRoomFeatures(it) ?: RoomFeatures() }
            val features = json.optJSONObject("features") ?: JSONObject()
            val done = json.optJSONObject("done") ?: JSONObject()
            return RoomMarks(
                features = features.keys().asSequence().associateWith { room ->
                    features.getJSONObject(room).let { byKey -> byKey.keys().asSequence().associateWith { sets[byKey.getInt(it)] } }
                },
                labels = labels.keys().asSequence().associateWith { room -> labels.getJSONArray(room).let { tags -> List(tags.length()) { tags.getString(it) }.toSet() } },
                labelSettings = parseLabelSettings(json.optJSONObject("settings")),
                mutes = json.optJSONObject("mutes")?.let { mutes -> mutes.keys().asSequence().associateWith { mutes.getLong(it) } }.orEmpty(),
                bridges = bridges.keys().asSequence().associateWith { room ->
                    bridges.getJSONObject(room).let { byEvent -> byEvent.keys().asSequence().associateWith { bridgeFromJson(byEvent.getJSONObject(it)) } }
                },
                done = done.keys().asSequence().associateWith { done.getLong(it) },
            )
        }
    }
}

private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/** What one asking of the homeserver for the marks came to. */
internal enum class MarksPoll {
    /** The marks changed. */
    Changed,

    /** They didn't. */
    Unchanged,

    /** Not asked at all: the classic sync is the main sync's to run first; see [RoomMarkStore]. */
    HeldBack,

    /** Asking failed. Backed off like [Unchanged]: a dead homeserver is not asked every minute for ever. */
    Failed,
}

/** How long [RoomMarkStore.follow] waits before asking again, after a wait of [previousMs]. */
internal fun marksRefreshDelay(previousMs: Long, changed: Boolean): Long =
    if (changed) MARKS_REFRESH_MS else (previousMs * 2).coerceIn(MARKS_REFRESH_MS, MARKS_REFRESH_MAX_MS)

/**
 * One step of [RoomMarkStore.follow]: how long to wait after [poll], and the wait the next step starts from.
 * A change or a held-back asking starts over; an unchanged or a failed one waits the current wait out and
 * doubles it for next time, so failures settle at [MARKS_REFRESH_MAX_MS] instead of asking every minute.
 */
internal fun marksFollowStep(previousMs: Long, poll: MarksPoll): Pair<Long, Long> {
    val startOver = poll == MarksPoll.Changed || poll == MarksPoll.HeldBack
    val wait = if (startOver) MARKS_REFRESH_MS else previousMs
    return wait to marksRefreshDelay(wait, changed = startOver)
}

/** The soonest the marks are asked for anew, and the longest a quiet account waits between askings. */
private const val MARKS_REFRESH_MS = 60_000L
private const val MARKS_REFRESH_MAX_MS = 480_000L

/**
 * Keeps [RoomMarks] for the signed-in account. The SDK's own sync leaves these out, so this asks the same sliding sync
 * endpoint over a connection of its own: the first answer holds every conversation, later ones only what changed. That
 * connection asks for the account-data extension only, so it takes nothing away from the SDK, encryption keys above all.
 *
 * Where the classic sync is used instead, that is no longer true: a `/sync` answer carries this device's to-device
 * messages whatever the filter says, this reader throws them away, and asking again from the answer's `next_batch`
 * acknowledges them, so the homeserver deletes them — room keys, key requests and verification among them — even if
 * the SDK's own sync, which is the one that would have used them, hasn't reached them yet. So a classic asking is
 * held back while the main sync isn't running and caught up ([mainSyncCaughtUp]): while it is, its long poll brings
 * those messages in well before the next asking here could acknowledge them.
 *
 * The last state is kept (sealed, see [MatrixRepository.saveSealed]) for a start without a connection, and for
 * notifications that arrive while Send isn't running.
 */
internal class RoomMarkStore(
    /** Null while nobody is signed in. */
    private val userId: () -> String?,
    /** A client-server API call: method, path and body to status code and answer. */
    private val api: (method: String, path: String, body: String?) -> Pair<Int, String>,
    private val load: () -> String?,
    private val save: (String) -> Unit,
    /** The marks changed; the conversation list has to be shown anew, and [renamed] rooms read anew for their bridge. */
    private val changed: (renamed: Set<String>) -> Unit = {},
    /** The server's sliding sync isn't to be relied on; see [needsClassicSync]. */
    private val classic: () -> Boolean = { false },
    /** A GET whose answer is too large to hold as text: path to status code and the body as it arrives. */
    private val stream: (path: String) -> Pair<Int, Reader> = { path -> api("GET", path, null).let { (code, text) -> code to StringReader(text) } },
    /** The account is Beeper's, which has an archive of its own beside the tag; see [needsClassicSync]. */
    private val beeper: () -> Boolean = { false },
    /** The main sync is running and caught up, so a classic asking here can't acknowledge its to-device messages. */
    private val mainSyncCaughtUp: () -> Boolean = { true },
    /** The time of day, in milliseconds. */
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _marks = MutableStateFlow(RoomMarks())
    val marks: StateFlow<RoomMarks> = _marks.asStateFlow()
    /** One request at a time, so that an answer from before a change made here can't undo it. */
    private val lock = Mutex()
    /** Whose marks these are; null before they are read. */
    private var owner: String? = null
    private var position: String? = null
    /** How many conversations the list asked for spans. */
    private var window = 0
    /** When the marks were last kept; null while nothing usable is kept for this account. */
    private var keptAt: Long? = null
    /** Whether the homeserver has Beeper's `inbox_state` endpoint; null until it said. */
    private var inboxState: Boolean? = null
    /** Marks changed here but not yet shown or kept, while a change over many conversations is under way; see [batched]. */
    private var deferred: RoomMarks? = null
    private var deferring = 0

    /** The marks as far as they are known, without asking the homeserver. */
    @Synchronized
    fun current(): RoomMarks {
        val user = userId() ?: return RoomMarks()
        if (owner != user) {
            owner = user
            deferred = null
            deferring = 0
            position = null
            window = 0
            keptAt = null
            inboxState = null
            _marks.value = try {
                val saved = load()?.let(::JSONObject)
                // What an older version kept lacks things it didn't read: ask for everything again.
                position = saved?.takeIf { it.optInt("version") == MARKS_VERSION }?.optString("pos")?.ifBlank { null }
                window = saved?.optInt("window") ?: 0
                // What is kept is current enough that only its position may need keeping anew, in due course.
                if (position != null) keptAt = clock()
                saved?.optJSONObject("marks")?.let(RoomMarks::fromJson) ?: RoomMarks()
            } catch (error: Exception) {
                android.util.Log.w(TAG, "The saved marks are unreadable", error)
                position = null
                RoomMarks()
            }
        }
        return _marks.value
    }

    /** [room] as the list shows it, from [current]: for one asked for on its own, also when there is no list. */
    fun shown(room: MatrixRoom): MatrixRoom = current().applyTo(room)

    /** The session is over; the next one starts from what is saved for it. */
    @Synchronized
    fun close() {
        owner = null
        deferred = null
        deferring = 0
        position = null
        keptAt = null
        inboxState = null
        _marks.value = RoomMarks()
    }

    /** Shows [next]; whether the marks changed. */
    private fun publish(user: String, next: RoomMarks, position: String?, window: Int): Boolean {
        val before = replace(user, next, position, window) ?: return false
        if (before == next) return false
        // The same map object says no bridge moved, without walking every conversation's to find that out.
        val renamed = if (before.bridges === next.bridges) emptySet()
        else (before.bridges.keys + next.bridges.keys).filterTo(HashSet()) { before.bridge(it) != next.bridge(it) }
        changed(renamed)
        return true
    }

    /** Keeps [next]; returns what was there before, or null when the session ended meanwhile. */
    @Synchronized
    private fun replace(user: String, next: RoomMarks, position: String?, window: Int): RoomMarks? {
        if (owner != user) return null
        val before = _marks.value
        // Keeping the marks seals and rewrites the whole of them, so an unchanged answer is not kept anew just
        // because the position moved on: that alone is kept at most every [POSITION_KEPT_MS], and a start from
        // there asks again for the little that changed since. Changed marks are kept at once.
        val now = clock()
        val positionDue = keptAt?.let { now - it >= POSITION_KEPT_MS } ?: true
        if (next != before || window != this.window || (position != this.position && positionDue)) {
            save(JSONObject().put("version", MARKS_VERSION).put("pos", position).put("window", window).put("marks", next.toJson()).toString())
            keptAt = now
        }
        this.position = position
        this.window = window
        _marks.value = next
        return before
    }

    /**
     * Keeps asking, while Send is in front. An asking that changes nothing doubles the wait, up to
     * [MARKS_REFRESH_MAX_MS]: every asking is a sync the homeserver works out over every conversation, and a quiet
     * account was paying for sixty of those an hour, per account, to be told nothing had changed. A failure backs
     * off the same way: it used to start the wait over, so a homeserver (or connection) that kept failing was
     * asked about every minute for ever — some 59 askings an hour per account, each over every conversation —
     * where backing off to [MARKS_REFRESH_MAX_MS] asks about 7.5 an hour. A change or a held-back asking starts
     * the wait over, so what another device does still shows up within a minute of the last change, and the marks
     * resume as soon as the main sync does. Conversations coming or going start [follow] anew, which asks at once,
     * so coming back to the list never waits out a failure backoff.
     */
    suspend fun follow() {
        var wait = MARKS_REFRESH_MS
        while (true) {
            delay(SETTLE_MS)
            val poll = try {
                refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w(TAG, "Labels and networks could not be read", failure)
                MarksPoll.Failed
            }
            val (pause, next) = marksFollowStep(wait, poll)
            delay(pause)
            wait = next
        }
    }

    /** Asks the homeserver what changed, unless the classic sync would acknowledge the main sync's to-device messages. */
    suspend fun refresh(): MarksPoll = request { user ->
        val known = current()
        if (classic() && !mainSyncCaughtUp()) return@request MarksPoll.HeldBack
        val fetch = if (classic()) ::fetchClassic else ::fetch
        val (next, position, window) = position?.let { fetch(known, it, window) } ?: checkNotNull(fetch(RoomMarks(), null, 0))
        if (publish(user, next, position, window)) MarksPoll.Changed else MarksPoll.Unchanged
    }

    /** What is new on top of [base] since [from]; null when the homeserver no longer knows that position, or it is the classic sync's. */
    private fun fetch(base: RoomMarks, from: String?, spans: Int): Triple<RoomMarks, String, Int>? {
        if (from?.startsWith(CLASSIC_POSITION) == true) return null
        var marks = base
        var position = from
        var window = maxOf(spans, FIRST_WINDOW)
        while (true) {
            val query = "?timeout=0" + position?.let { "&pos=${segment(it)}" }.orEmpty()
            val (code, text) = api("POST", SYNC_PATH + query, request(window).toString())
            val answer = runCatching { JSONObject(text) }.getOrNull()
            if (from != null && code == 400 && answer?.optString("errcode") == "M_UNKNOWN_POS") return null
            if (code !in 200..299 || answer == null) throw IOException(str(R.string.the_homeserver_answered_http, code))
            marks = marks.updatedBy(answer)
            position = answer.getString("pos")
            val count = answer.optJSONObject("lists")?.optJSONObject("all")?.optInt("count") ?: 0
            if (count <= window) return Triple(marks, position, window)
            // In steps: a homeserver takes long over hundreds of conversations at once.
            window = minOf(count + FIRST_WINDOW, window + WINDOW_STEP)
        }
    }

    /** [fetch] over the classic sync, which gives everything at once. A position that came from the other one starts over. */
    private fun fetchClassic(base: RoomMarks, from: String?, spans: Int): Triple<RoomMarks, String, Int>? {
        val since = from?.let { if (it.startsWith(CLASSIC_POSITION)) it.removePrefix(CLASSIC_POSITION) else return null }
        val (code, body) = stream("$CLASSIC_SYNC_PATH?timeout=0&filter=${segment(classicMarksFilter().toString())}" + since?.let { "&since=${segment(it)}" }.orEmpty())
        body.use {
            if (since != null && code == 400) return null
            if (code !in 200..299) throw IOException(str(R.string.the_homeserver_answered_http, code))
            val answer = readClassicMarks(it, first = since == null)
            return Triple(base.updatedBy(answer.marks, inbox = beeper()), CLASSIC_POSITION + answer.nextBatch, 0)
        }
    }

    private fun request(window: Int) = JSONObject()
        .put("conn_id", "send-marks")
        .put(
            "lists",
            JSONObject().put(
                "all",
                JSONObject()
                    .put("ranges", JSONArray().put(JSONArray().put(0).put(window - 1)))
                    .put("timeline_limit", 0)
                    .put("required_state", JSONArray().also { state -> ROOM_STATE_TYPES.forEach { state.put(JSONArray().put(it).put("*")) } })
                    .put("filters", JSONObject().put("is_invite", false)),
            ),
        )
        .put("extensions", JSONObject().put("account_data", JSONObject().put("enabled", true)))

    // ---- Archive ---------------------------------------------------------------------------------------------------

    /**
     * Archives [roomId] or brings it back: with Beeper's done marker where the homeserver has it, else with the
     * `m.lowpriority` tag through [setLowPriority]. Bringing it back takes off both, or it could stay archived.
     * [latest] is when its newest message was sent.
     */
    suspend fun setArchived(roomId: String, archived: Boolean, latest: Long?, lowPriority: suspend () -> Boolean, setLowPriority: suspend (Boolean) -> Unit) {
        if (!setDone(roomId, archived, latest)) setLowPriority(archived) else if (!archived && lowPriority()) setLowPriority(false)
    }

    /** Sets or takes back Beeper's done marker; false, with nothing changed, where there is no such thing. */
    suspend fun setDone(roomId: String, done: Boolean, latest: Long?): Boolean {
        if (!beeper()) return false
        var set = false
        request { user ->
            current()
            if (!hasInboxState()) return@request
            val now = clock()
            // Relative to the homeserver's time: 0 is now, and as far back as this clock is from 1970 takes it back.
            val body = JSONObject().put("done", JSONObject().put("at_delta", if (done) 0L else -now))
            val (code, _) = api("PUT", "/_matrix/client/unstable/com.beeper.inbox/user/${segment(user)}/rooms/${segment(roomId)}/inbox_state", body.toString())
            if (code !in 200..299) throw IOException(str(R.string.the_homeserver_answered_http, code))
            // Shown until the sync brings the homeserver's own marker, whose clock may be ahead of this one.
            show(user) { it.withDone(roomId, if (done) maxOf(now, latest ?: 0L) else 0L) }
            set = true
        }
        return set
    }

    private fun hasInboxState(): Boolean = inboxState ?: run {
        val (code, text) = api("GET", "/_matrix/client/versions", null)
        if (code !in 200..299) throw IOException(str(R.string.the_homeserver_answered_http, code))
        (JSONObject(text).optJSONObject("unstable_features")?.opt("com.beeper.inbox_state") == true).also { inboxState = it }
    }

    // ---- Labels ----------------------------------------------------------------------------------------------------

    /** Puts [add] on the conversations and takes [remove] off. Other tags, such as those Element sets, stay as they are. */
    suspend fun setLabels(roomIds: List<String>, add: Set<String>, remove: Set<String>) = request { user ->
        batched(user) { for (roomId in roomIds) relabel(user, roomId, add, remove) }
    }

    /** Takes the [BEEPER_MUTE_EVENT_TYPE] mute off [roomId]; nothing to do for a room that has none. */
    suspend fun unmute(roomId: String) = request { user ->
        if (roomId !in current().mutes) return@request
        val path = "/_matrix/client/v3/user/${segment(user)}/rooms/${segment(roomId)}/account_data/$BEEPER_MUTE_EVENT_TYPE"
        val (code, _) = api("PUT", path, JSONObject().put("muted_until", 0).toString())
        if (code !in 200..299) throw IOException(str(R.string.the_homeserver_answered_http, code))
        show(user) { it.withMute(roomId, 0) }
    }

    private fun relabel(user: String, roomId: String, add: Set<String>, remove: Set<String>) {
        val labels = known().labels[roomId].orEmpty()
        for (tag in add - labels) {
            tagApi("PUT", user, roomId, tag)
            show(user) { marks -> marks.withLabels(roomId) { it + tag } }
        }
        for (tag in remove intersect labels) {
            tagApi("DELETE", user, roomId, tag)
            show(user) { marks -> marks.withLabels(roomId) { it - tag } }
        }
    }

    private fun tagApi(method: String, user: String, roomId: String, tag: String) {
        check(isLabelTag(tag)) { "$tag is no label" }
        val (code, _) = api(method, "/_matrix/client/v3/user/${segment(user)}/rooms/${segment(roomId)}/tags/${segment(tag)}", if (method == "PUT") "{}" else null)
        if (code !in 200..299) throw IOException(str(R.string.the_homeserver_answered_http, code))
    }

    suspend fun setLabelSettings(tag: String, settings: LabelSettings) = request { user ->
        batched(user) {
            val before = known().labelSettings
            // Shown at once; taken back if the homeserver refuses it.
            show(user) { it.copy(labelSettings = before + (tag to settings)) }
            try {
                writeSettings(user) { it + (tag to settings) }
            } catch (failure: Throwable) {
                show(user) { it.copy(labelSettings = before) }
                throw failure
            }
        }
    }

    /** Gives a label another name, on every conversation under it. */
    suspend fun renameLabel(tag: String, name: String) = request { user ->
        val renamed = labelTag(name)
        if (renamed == tag) return@request
        batched(user) {
            // First, so that nothing the label hides or silences shows up in between: the list is shown anew
            // only once the whole rename is done, with the settings already under the new name.
            known().labelSettings[tag]?.let { settings -> writeSettings(user) { it + (renamed to settings) } }
            for (roomId in known().labels.filterValues { tag in it }.keys) relabel(user, roomId, setOf(renamed), setOf(tag))
            if (tag in known().labelSettings) writeSettings(user) { it - tag }
        }
    }

    /** Takes a label off every conversation; the conversations stay. */
    suspend fun deleteLabel(tag: String) = request { user ->
        batched(user) {
            for (roomId in known().labels.filterValues { tag in it }.keys) relabel(user, roomId, emptySet(), setOf(tag))
            if (tag in known().labelSettings) writeSettings(user) { it - tag }
        }
    }

    /** Changes the settings the homeserver has now, which another device may have changed meanwhile. */
    private fun writeSettings(user: String, change: (Map<String, LabelSettings>) -> Map<String, LabelSettings>) {
        val path = "/_matrix/client/v3/user/${segment(user)}/account_data/$LABELS_EVENT_TYPE"
        val (found, text) = api("GET", path, null)
        val stored = when (found) {
            in 200..299 -> parseLabelSettings(JSONObject(text))
            404 -> emptyMap()
            else -> throw IOException(str(R.string.the_homeserver_answered_http, found))
        }
        val next = change(stored).filterValues { it != LabelSettings() }
        val (code, _) = api("PUT", path, labelSettingsJson(next).toString())
        if (code !in 200..299) throw IOException(str(R.string.the_homeserver_answered_http, code))
        show(user) { it.copy(labelSettings = next) }
    }

    /** The marks as they will be shown, including a change over many conversations still under way. */
    private fun known(): RoomMarks = deferred ?: current()

    private fun show(user: String, change: (RoomMarks) -> RoomMarks) {
        if (deferring > 0) deferred = change(known()) else publish(user, change(current()), position, window)
    }

    /**
     * Runs a change that shows itself many times over — a label put on, renamed or taken off many
     * conversations, twice per conversation for a rename — and shows and keeps the marks once at the end.
     * Keeping them serialises, seals and rewrites the whole of them (hundreds of kilobytes at thousands of
     * conversations) and showing them republishes the whole conversation list, so per conversation that was
     * hundreds of times the work of the change itself. What the homeserver already took is shown and kept
     * even when a later step of the change is refused.
     */
    private fun batched(user: String, block: () -> Unit) {
        deferring++
        try {
            block()
        } finally {
            deferring--
            if (deferring == 0) deferred?.also { deferred = null }?.let { publish(user, it, position, window) }
        }
    }

    private suspend fun <T> request(block: suspend (user: String) -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { block(userId() ?: error(str(R.string.sign_in_to_a_matrix_account_first))) }
    }

    private fun segment(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private companion object {
        const val TAG = "RoomMarks"
        /** Of what is saved. 6: mutes, features and done markers are all read. */
        const val MARKS_VERSION = 6
        const val SYNC_PATH = "/_matrix/client/unstable/org.matrix.simplified_msc3575/sync"
        const val CLASSIC_SYNC_PATH = "/_matrix/client/v3/sync"
        /** Marks a saved position as the classic sync's. */
        const val CLASSIC_POSITION = "classic "
        const val FIRST_WINDOW = 100
        const val WINDOW_STEP = 200
        /** How long the list may settle before [follow] asks. */
        const val SETTLE_MS = 1_000L
        /** How often a moved-on position alone is worth keeping the whole marks anew for. */
        const val POSITION_KEPT_MS = 600_000L
    }
}
