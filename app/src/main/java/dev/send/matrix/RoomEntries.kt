package dev.send.matrix

import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomListEntriesUpdate

private const val FIRST_STEP = 40

/**
 * Conversions in flight at once, and the width of the dispatcher they run on. The chunks below were
 * always this wide in name, but they inherited the repository scope's one thread
 * (`limitedParallelism(1)`), so a conversion that blocks in the SDK — `toMatrixRoom`'s FFI calls —
 * serialised the whole chunk behind it: modelled on the baseline account, 2,777 conversations at
 * ≈3.1 ms each is ≈8.6 s one at a time, against ≈1.1 s at a true eight wide (2.2 s allowing half
 * the width to contention inside the SDK). The repository scope itself stays one thread wide —
 * everything else on it is ordered by that — so conversions get a dispatcher of their own, capped
 * at this width across every batch of an account, however many batches ask at once.
 */
internal const val CONVERSION_AT_ONCE = 8
private const val AT_ONCE = CONVERSION_AT_ONCE

/** Pages of conversations asked for beyond the ones shown, while the homeserver hasn't said how many there are. */
private const val PAGES_AHEAD = 9

/** Most pages asked for in one go, so a huge account (or a homeserver claiming one) can't tie up the list asking. */
private const val PAGES_AT_ONCE = 50

/**
 * How many conversations the list should be allowed to hold: all of them once the homeserver has said how many there
 * are ([roomsOnServer], spaces included), and well ahead of the [shown] ones until then. Asking one page at a time
 * instead made a large account's list arrive in page-sized pieces, each shown and laid out anew, long after the SDK
 * already had the conversations on the phone. A count of none (or less, if the SDK's unsigned count overflowed on its
 * way here) is taken as not known yet, so the list keeps asking ahead rather than stopping short.
 */
internal fun roomListTarget(shown: Int, roomsOnServer: Int?, pageSize: Int): Int {
    // A page size of none (or less) is a caller gone wrong, not a reason to divide by it.
    val page = pageSize.coerceAtLeast(1)
    fun pagesFor(count: Int): Int {
        val rounded = (count.toLong().coerceAtLeast(0) + page - 1) / page * page
        return rounded.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    val known = roomsOnServer?.takeIf { it > 0 }
    if (known != null) return pagesFor(known)
    val ahead = pagesFor(shown.coerceAtLeast(1)).toLong() + PAGES_AHEAD.toLong() * page
    return ahead.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/**
 * Pages still to ask for to reach [target] from [limit], at most [PAGES_AT_ONCE] of them: the rest are asked for as
 * those conversations arrive and the list grows, or a little later if they are slow coming.
 */
internal fun roomListPagesToAsk(target: Int, limit: Int, pageSize: Int): Int =
    ((target.toLong() - limit) / pageSize.coerceAtLeast(1)).coerceIn(0, PAGES_AT_ONCE.toLong()).toInt()

/**
 * Turns the elements into what [convert] makes of them, a few at a time, and hands them to [step] in their order: few
 * first, so that there is something to show at once, then twice as many each time. [step] is told whether more follow.
 *
 * The conversions run on [dispatcher] where one is given, so a [convert] that blocks — the SDK's FFI
 * calls do — overlaps with its chunk instead of serialising on the caller's thread; see
 * [CONVERSION_AT_ONCE]. Only the conversions move: [step] still runs on the caller's thread, in
 * order, after each step's conversions have all landed, so what [step] shows and the list it puts
 * them in are ordered exactly as they were when the conversions ran beside it. Without a
 * [dispatcher] the conversions inherit the caller's, as they always did.
 */
internal suspend fun <A, B> List<A>.convertInSteps(
    convert: suspend (A) -> B,
    dispatcher: CoroutineDispatcher? = null,
    step: (converted: List<B>, more: Boolean) -> Unit,
) {
    var from = 0
    var size = FIRST_STEP
    while (from < this.size) {
        val until = minOf(from + size, this.size)
        val converted = ArrayList<B>(until - from)
        for (some in subList(from, until).chunked(AT_ONCE)) {
            converted += coroutineScope { some.map { async(dispatcher ?: EmptyCoroutineContext) { convert(it) } }.awaitAll() }
        }
        step(converted, until < this.size)
        from = until
        size *= 2
    }
}

/**
 * Timing for one batch of conversions, to tell whether the [AT_ONCE] at a time above actually overlap.
 * Conversions now run on their own dispatcher, [CONVERSION_AT_ONCE] wide, off the repository scope's
 * one thread — and this log is what would prove that wrong: if a conversion still serialises, whether
 * on a lock inside the SDK or anywhere else, the batch takes the sum of its conversions and
 * `parallelPermille` stays near 1000 with `mostAtOnce=1`; overlapping conversions sum to several
 * times the wall time, up towards 8000 at the full width. Thread names alone don't tell, since
 * one-at-a-time work can hop between the IO pool's threads between tasks, so both the starting and
 * the finishing thread are kept. Logging only: nothing here changes what is converted or shown.
 */
internal class ConversionProbe {
    private val intervals = mutableListOf<Pair<Long, Long>>()
    private val threads = LinkedHashSet<String>()
    private var slowestMs = 0L

    @Synchronized
    fun record(startedThread: String, finishedThread: String, startedMs: Long, endedMs: Long) {
        intervals += startedMs to endedMs.coerceAtLeast(startedMs)
        threads += startedThread
        threads += finishedThread
        slowestMs = maxOf(slowestMs, endedMs - startedMs)
    }

    /** One line for the log, or null for a batch too small or too fast to say anything. */
    @Synchronized
    fun summary(label: String): String? {
        if (intervals.size < AT_ONCE) return null
        val wallMs = intervals.maxOf { it.second } - intervals.minOf { it.first }
        if (wallMs < 25) return null
        val sumMs = intervals.sumOf { it.second - it.first }
        // An end at the same millisecond as a start is not an overlap, so ends are counted first.
        var running = 0
        var mostAtOnce = 0
        val edges = intervals.flatMap { listOf(it.first to 1, it.second to -1) }
            .sortedWith(compareBy({ it.first }, { it.second }))
        for ((_, delta) in edges) {
            running += delta
            mostAtOnce = maxOf(mostAtOnce, running)
        }
        val shownThreads = threads.take(4).joinToString(",") + if (threads.size > 4) ",+${threads.size - 4}" else ""
        return "10WH serial: $label count=${intervals.size} wallMs=$wallMs sumMs=$sumMs " +
            "parallelPermille=${sumMs * 1000 / wallMs} mostAtOnce=$mostAtOnce slowestMs=$slowestMs threads=$shownThreads"
    }
}

/**
 * Where each conversation sits in a list of rooms, built once and kept for a whole drain of synced
 * conversations: finding the fifty of a chunk, and putting their refreshed selves back, is then a lookup
 * each instead of a walk over every conversation of a large account, several times a chunk.
 *
 * The list may change under it while a drain goes on (a diff landing between chunks). A change of size, or
 * of the conversations at a few fixed places, or a place that no longer holds its conversation, rebuilds
 * the index once from the list as it stands; after that, lookups are exact again. The caller holds whatever
 * guards the list, so it cannot change during a call. A conversation listed since the index was built,
 * in a change that left size and those fixed places as they were and moved nothing that is looked up, is
 * the one case missed until the next rebuild; its own diff already brought it in converted, and the next
 * sync that touches it refreshes it.
 */
internal class RoomIndex(rooms: List<MatrixRoom>) {
    private var places = HashMap<String, Int>()
    private var size = -1
    private var first: String? = null
    private var quarter: String? = null
    private var half: String? = null
    private var threeQuarters: String? = null
    private var last: String? = null

    init {
        rebuild(rooms)
    }

    private fun rebuild(rooms: List<MatrixRoom>) {
        places = HashMap(rooms.size + rooms.size / 2 + 1)
        rooms.forEachIndexed { place, room -> places.putIfAbsent(room.id, place) }
        size = rooms.size
        first = rooms.firstOrNull()?.id
        quarter = rooms.getOrNull(rooms.size / 4)?.id
        half = rooms.getOrNull(rooms.size / 2)?.id
        threeQuarters = rooms.getOrNull(rooms.size * 3 / 4)?.id
        last = rooms.lastOrNull()?.id
    }

    private fun place(rooms: List<MatrixRoom>, id: String): Int? {
        if (rooms.size != size || rooms.firstOrNull()?.id != first || rooms.getOrNull(rooms.size / 4)?.id != quarter ||
            rooms.getOrNull(rooms.size / 2)?.id != half || rooms.getOrNull(rooms.size * 3 / 4)?.id != threeQuarters ||
            rooms.lastOrNull()?.id != last
        ) {
            rebuild(rooms)
        }
        var at = places[id] ?: return null
        if (at !in rooms.indices || rooms[at].id != id) {
            rebuild(rooms)
            at = places[id] ?: return null
        }
        return at
    }

    /** The conversation [id] as the list now holds it, or null where it isn't listed. */
    fun room(rooms: List<MatrixRoom>, id: String): MatrixRoom? = place(rooms, id)?.let(rooms::get)

    /**
     * Puts [room] where the list holds its conversation, and says whether that changed anything: a refreshed
     * conversation that reads exactly as the one shown leaves the shown one in place, identity and all, and
     * is no reason to put the whole list together again.
     */
    fun replace(rooms: MutableList<MatrixRoom>, room: MatrixRoom): Boolean {
        val at = place(rooms, room.id) ?: return false
        if (rooms[at] == room) return false
        rooms[at] = room
        return true
    }
}

/** Chunks of synced conversations between paints of the list while a burst drains; see [SyncedPublishCoalescer]. */
private const val PUBLISH_EVERY_CHUNKS = 16

/**
 * When a drain of synced conversations paints the list. A chunk at a time is fifty conversations, so the
 * first answer of a large account (2,777 conversations) painted some fifty-six times, each paint putting
 * the whole list together and sorting it anew. The first change paints at once, so nothing waits to be
 * seen; after that, changes gather for [PUBLISH_EVERY_CHUNKS] chunks (800 conversations) between paints,
 * and whatever is left paints when the drain runs out. A chunk that changed nothing never paints.
 */
internal class SyncedPublishCoalescer {
    private var unpublished = false
    private var published = false
    private var chunksSincePublish = 0

    /** A chunk is done: whether it [changed] anything, and whether the drain has [drained] its queue. */
    fun onChunk(changed: Boolean, drained: Boolean): Boolean {
        if (changed) unpublished = true
        chunksSincePublish++
        if (!unpublished || (published && !drained && chunksSincePublish < PUBLISH_EVERY_CHUNKS)) return false
        unpublished = false
        published = true
        chunksSincePublish = 0
        return true
    }

    /** The drain is over, however it ended: whether a change is still waiting to be painted. */
    fun finish(): Boolean = unpublished.also { unpublished = false }
}

/**
 * Which conversations of a classic sync's answer still need reading again, and which the list has
 * already read since that answer settled.
 *
 * The drain after an answer exists for the conversations whose list diff was dropped: nothing has
 * converted those since the answer, so they are always read again here. One whose diff did arrive,
 * and which was converted starting at or after the answer settled (when the latest message of each
 * is worked out), was read from the same state a refresh conversion would read, so converting it a
 * second time is the whole first answer of a large account done twice: 2,777 conversions at the
 * baseline's ≈3.1 ms each is another ≈8.6 s on the repository scope's one thread. Such a
 * conversation is skipped, but only where the caller says skipping is covered ([take]'s `maySkip`):
 * the newest-message check still runs for it as unchanged, and that check must be one that reads
 * the newest message now or marks the conversation suspect for when its row is shown, never one
 * that lets a stale snippet stand unmarked. A conversation converted before the settle, or not
 * converted at all since the answer (the dropped diff), is read again as before.
 *
 * A second answer arriving while a drain is going moves the settle of every conversation it names
 * to its own: one converted after the first answer settled but before the second did is read again
 * for the second, however the first drain had it queued. Queueing a conversation already waiting
 * keeps its place and only moves its settle later, never earlier.
 */
internal class SyncedRefreshGate {
    /** When each conversation was last converted for the list, by when that conversion started. */
    private val convertedAtMs = HashMap<String, Long>()

    /** Conversations waiting for the drain, in order, each with when its latest answer settles. */
    private val pending = LinkedHashMap<String, Long>()

    /** A conversion of [roomId] for the list started at [startedAtMs] and finished; earlier ones stand. */
    @Synchronized
    fun converted(roomId: String, startedAtMs: Long) {
        val known = convertedAtMs[roomId]
        if (known == null || startedAtMs > known) convertedAtMs[roomId] = startedAtMs
    }

    /** An answer naming [roomIds] settles at [settledAtMs]; each waits for the drain with that settle. */
    @Synchronized
    fun queue(roomIds: Collection<String>, settledAtMs: Long) {
        for (roomId in roomIds) {
            val known = pending[roomId]
            if (known == null || settledAtMs > known) pending[roomId] = settledAtMs
        }
    }

    @Synchronized
    fun isEmpty(): Boolean = pending.isEmpty()

    /** Signing out: nothing waiting, and no conversion of the old session counts for the next. */
    @Synchronized
    fun clear() {
        pending.clear()
        convertedAtMs.clear()
    }

    /**
     * One chunk of the drain: [roomIds] in order, of which [convert] still need reading again. The
     * counts say why each of [convert] is being read again, for [DrainProbe]: [neverConverted] had no
     * list conversion at all (the dropped diffs the drain exists for), [beforeSettle] was converted
     * before its answer settled (the double conversion), and [uncovered] was converted after the
     * settle but the newest-message check could not cover skipping it.
     */
    internal class Chunk(
        val roomIds: List<String>,
        val convert: Set<String>,
        val neverConverted: Int = 0,
        val beforeSettle: Int = 0,
        val uncovered: Int = 0,
    ) {
        /** The rest: already converted since their answer settled, checked as unchanged instead. */
        val skipped: List<String> get() = roomIds.filterNot { it in convert }
    }

    /**
     * The next [atOnce] waiting conversations that are [listed], taken out of the queue. One is left
     * out of [Chunk.convert] only where it was converted starting at or after its answer settled
     * and [maySkip] covers it. Nothing listed waiting empties the queue, as the drain has always
     * dropped conversations the list doesn't hold (spaces, ones left since).
     */
    @Synchronized
    fun take(atOnce: Int, listed: (String) -> Boolean, maySkip: (String) -> Boolean): Chunk {
        val some = pending.asSequence().filter { listed(it.key) }.take(atOnce).toList()
        if (some.isEmpty()) {
            pending.clear()
            return Chunk(emptyList(), emptySet())
        }
        for (entry in some) pending.remove(entry.key)
        var neverConverted = 0
        var beforeSettle = 0
        var uncovered = 0
        val convert = HashSet<String>()
        for (entry in some) {
            val convertedAt = convertedAtMs[entry.key]
            when {
                convertedAt == null -> neverConverted++
                convertedAt < entry.value -> beforeSettle++
                !maySkip(entry.key) -> uncovered++
                else -> continue
            }
            convert += entry.key
        }
        return Chunk(some.map { it.key }, convert, neverConverted, beforeSettle, uncovered)
    }
}

/**
 * What one drain of [SyncedRefreshGate] actually did, for the log: how much of an answer was converted
 * a second time and why, before anyone touches the settle wait on a theory. A burst of 200 changed
 * conversations modelled as 400 conversions (the diff's and the drain's) is only worth shortening the
 * settle for if [beforeSettle] is where they go; if [uncovered] or [neverConverted] dominates, the
 * settle is not the lever. Logging only: nothing here changes what is converted or shown, and no
 * conversation is named.
 */
internal class DrainProbe {
    private var queued = 0
    private var converted = 0
    private var skipped = 0
    private var neverConverted = 0
    private var beforeSettle = 0
    private var uncovered = 0
    private var timelines = 0
    private var paints = 0
    private var chunks = 0

    fun onChunk(chunk: SyncedRefreshGate.Chunk, timelinesRead: Int, painted: Boolean) {
        chunks++
        queued += chunk.roomIds.size
        converted += chunk.convert.size
        skipped += chunk.roomIds.size - chunk.convert.size
        neverConverted += chunk.neverConverted
        beforeSettle += chunk.beforeSettle
        uncovered += chunk.uncovered
        timelines += timelinesRead
        if (painted) paints++
    }

    fun onPaint() {
        paints++
    }

    /**
     * One line for the log, or null for a drain too small to say anything: small answers arrive all
     * day, and a line each would bury the bursts this is for.
     */
    fun summary(wallMs: Long, settleMs: Long): String? {
        if (queued < 50 && wallMs < 100) return null
        return "10WH drain: queued=$queued converted=$converted skipped=$skipped " +
            "neverConverted=$neverConverted beforeSettle=$beforeSettle uncovered=$uncovered " +
            "timelines=$timelines paints=$paints chunks=$chunks wallMs=$wallMs settleMs=$settleMs"
    }
}

/**
 * Whether publishing the conversation list again would put together exactly what is already shown.
 * Publishing is several walks over every conversation — dedupe into a map, the marks applied to each,
 * the replaced-conversation scan, the newest-first sort, and the state flow's own equality walk over
 * the result — and a diff that changed nothing (a typing notice, a receipt for a conversation already
 * read) paid all of them over 2,777 conversations to show the same list. Where the input is the very
 * conversations last published, in the same order, under the same marks and the same sync kind, the
 * output is known without walking it again: one identity walk (each conversation the same object,
 * which an unchanged list's are) stands in for the rest. Anything else — a conversation replaced, the
 * marks moved, classic sync come or gone — publishes in full, as before. The caller only remembers a
 * publish with nothing pending over it (no removals, flags or locally created conversations), so a
 * remembered publish is one the pending state cannot have coloured.
 */
internal class PublishedRoomsCache {
    private var input: List<MatrixRoom>? = null
    private var marks: RoomMarks? = null
    private var classic = false

    /** Whether [rooms] under [marks] would publish exactly what the remembered publish showed. */
    fun isNoOp(rooms: List<MatrixRoom>, marks: RoomMarks, classic: Boolean): Boolean {
        val remembered = input ?: return false
        if (marks !== this.marks || classic != this.classic || rooms.size != remembered.size) return false
        for (place in rooms.indices) if (rooms[place] !== remembered[place]) return false
        return true
    }

    /** Remembers a publish of [rooms] under [marks]; a copy, as the caller may go on changing its list. */
    fun remember(rooms: List<MatrixRoom>, marks: RoomMarks, classic: Boolean) {
        input = rooms.toList()
        this.marks = marks
        this.classic = classic
    }

    fun clear() {
        input = null
        marks = null
    }
}

/** The first wait for member details arriving together; see [RefreshSoonCadence]. */
private const val REFRESH_SOON_MS = 500L

/** The longest that wait grows to while they keep arriving. */
private const val REFRESH_SOON_MAX_MS = 2_000L

/** Arrivals in one wait that say more are on their way, rather than a trickle. */
private const val REFRESH_SOON_BURST = 4

/** Quiet after a refresh that makes the next arrival a new burst, shown as quickly as the first. */
private const val REFRESH_SOON_QUIET_MS = 4_000L

/**
 * How long arrivals of member details (a name, a picture, whether a room is encrypted) gather before the
 * conversations they belong to are read again and the whole list is put together and painted anew.
 *
 * A fixed half second gathered a burst poorly: the eight asks at a time in [MemberDetails] bring hundreds of
 * arrivals over the first load of a large account, and each half second's few bought a putting-together and
 * painting of all 2,777 conversations. Modelled at sixteen arrivals a second, 500 of them refreshed and
 * painted 63 times. So the wait doubles, to at most two seconds, while each wait still gathers a burst's
 * worth; the same 500 then paint 17 times, the first of them after the same half second as before and none
 * waiting over two. A wait that gathers only a trickle, or an arrival after a quiet spell, is back to half a
 * second: gathering longer would paint no fewer times, only later.
 */
internal class RefreshSoonCadence {
    private var level = 0
    private var lastFlushedMs: Long? = null

    /** A batch starts gathering at [nowMs]: how long it gathers for. */
    @Synchronized
    fun windowMs(nowMs: Long): Long {
        val last = lastFlushedMs
        if (last == null || nowMs - last > REFRESH_SOON_QUIET_MS) level = 0
        return minOf(REFRESH_SOON_MS shl level, REFRESH_SOON_MAX_MS)
    }

    /** The batch gathered [gathered] conversations and is being shown at [nowMs]. */
    @Synchronized
    fun flushed(nowMs: Long, gathered: Int) {
        lastFlushedMs = nowMs
        level = if (gathered >= REFRESH_SOON_BURST) minOf(level + 1, 2) else 0
    }
}

/**
 * Applies the SDK's changes to a list of rooms, turning each into what the list holds with [convert]. [grown] is called
 * now and then while many are being added. A batch being added converts on [dispatcher] (see [convertInSteps]); a
 * single room arriving on its own still converts on the caller's thread — one room is one conversion, and keeping it
 * beside the list it joins leaves the order of a diff exactly as the SDK sent it.
 */
internal suspend fun <T> MutableList<T>.applyUpdates(
    updates: List<RoomListEntriesUpdate>,
    grown: () -> Unit = {},
    dispatcher: CoroutineDispatcher? = null,
    convert: suspend (Room) -> T,
) {
    suspend fun addRooms(rooms: List<Room>) = rooms.convertInSteps(convert, dispatcher) { converted, more ->
        addAll(converted)
        if (more) grown()
    }
    for (update in updates) {
        when (update) {
            is RoomListEntriesUpdate.Reset -> {
                clear()
                addRooms(update.values)
            }
            is RoomListEntriesUpdate.Append -> addRooms(update.values)
            is RoomListEntriesUpdate.PushBack -> add(convert(update.value))
            is RoomListEntriesUpdate.PushFront -> add(0, convert(update.value))
            is RoomListEntriesUpdate.Insert -> add(update.index.toInt().coerceIn(0, size), convert(update.value))
            is RoomListEntriesUpdate.Set -> {
                val index = update.index.toInt()
                if (index in indices) this[index] = convert(update.value)
            }
            is RoomListEntriesUpdate.Remove -> {
                val index = update.index.toInt()
                if (index in indices) removeAt(index)
            }
            is RoomListEntriesUpdate.PopBack -> if (isNotEmpty()) removeAt(lastIndex)
            is RoomListEntriesUpdate.PopFront -> if (isNotEmpty()) removeAt(0)
            is RoomListEntriesUpdate.Truncate -> {
                val length = update.length.toInt().coerceAtLeast(0)
                if (length < size) subList(length, size).clear()
            }
            RoomListEntriesUpdate.Clear -> clear()
        }
    }
}
