package dev.send.matrix

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A homeserver that answers what the marks ask for: tags, account data and sliding sync with positions. */
private class FakeHomeserver {
    val tags = sortedMapOf<String, MutableSet<String>>()
    var settings: JSONObject? = null
    val requests = mutableListOf<String>()
    var failing = false
    private val changed = mutableListOf<MutableSet<String>>()
    private var settingsChangedAt = 0

    fun touch(room: String) {
        if (changed.isEmpty()) changed += mutableSetOf<String>()
        changed.last() += room
    }

    fun api(method: String, path: String, body: String?): Pair<Int, String> {
        requests += "$method ${java.net.URLDecoder.decode(path, "UTF-8")}"
        if (failing) return 500 to "{}"
        if ("/sync" in path) return sync(path, JSONObject(checkNotNull(body)))
        if ("/account_data/" in path) {
            if (method == "GET") return settings?.let { 200 to it.toString() } ?: (404 to "{}")
            settings = JSONObject(checkNotNull(body))
            settingsChangedAt = changed.size
            return 200 to "{}"
        }
        val (room, tag) = java.net.URLDecoder.decode(path, "UTF-8").substringAfter("/rooms/").split("/tags/")
        if (method == "PUT") tags.getOrPut(room) { mutableSetOf() } += tag else tags.getValue(room) -= tag
        touch(room)
        return 200 to "{}"
    }

    private fun sync(path: String, body: JSONObject): Pair<Int, String> {
        val since = Regex("pos=(\\d+)").find(path)?.groupValues?.get(1)?.toInt()
        if (since != null && since > changed.size) return 400 to """{"errcode":"M_UNKNOWN_POS"}"""
        val end = body.getJSONObject("lists").getJSONObject("all").getJSONArray("ranges").getJSONArray(0).getInt(1)
        val inWindow = tags.keys.toList().take(end + 1)
        val news = if (since == null) inWindow else inWindow.filter { room -> changed.drop(since).any { room in it } || inWindow.indexOf(room) >= FIRST }
        val rooms = JSONObject()
        news.forEach { room ->
            val event = JSONObject().put("type", "m.tag").put("content", JSONObject().put("tags", JSONObject().also { all -> tags.getValue(room).forEach { all.put(it, JSONObject()) } }))
            rooms.put(room, JSONArray().put(JSONObject().put("type", "m.fully_read")).put(event))
        }
        val global = JSONArray()
        settings?.let { if (since == null || settingsChangedAt >= since) global.put(JSONObject().put("type", LABELS_EVENT_TYPE).put("content", it)) }
        changed += mutableSetOf<String>()
        return 200 to JSONObject()
            .put("pos", "${changed.size - 1}")
            .put("lists", JSONObject().put("all", JSONObject().put("count", tags.size)))
            .put("extensions", JSONObject().put("account_data", JSONObject().put("global", global).put("rooms", rooms)))
            .toString()
    }

    private companion object {
        const val FIRST = 100
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class RoomMarksTest {
    private val server = FakeHomeserver().apply {
        tags["!a"] = mutableSetOf("u.Family", "m.favourite")
        tags["!b"] = mutableSetOf("m.lowpriority", "im.other.app", "u.")
        tags["!c"] = mutableSetOf("u.Family", "u.Trip")
    }
    private var user: String? = "@alice:example.org"
    private var saved: String? = null
    private var shown = 0

    private fun store() = RoomMarkStore({ user }, server::api, { saved }, { saved = it }, { shown++ })
    private val family = setOf("u.Family")

    @Test
    fun readsLabelsAndNothingElse() = runBlocking {
        val store = store()
        store.refresh()
        assertEquals(mapOf("!a" to family, "!c" to setOf("u.Family", "u.Trip")), store.current().labels)
        assertEquals(1, shown)
    }

    @Test
    fun laterItOnlyAsksForWhatChanged() = runBlocking {
        val store = store()
        store.refresh()
        server.tags.getValue("!a") -= "u.Family"
        server.touch("!a")
        // A start without a connection shows what was there; with one it goes on from the same position.
        val next = store()
        assertEquals(family, next.current().labels["!a"])
        next.refresh()
        assertTrue(server.requests.last(), "pos=0" in server.requests.last())
        assertNull(next.current().labels["!a"])
        assertEquals(setOf("u.Family", "u.Trip"), next.current().labels["!c"])
    }

    @Test
    fun unchangedMarksAreNotKeptAnewEveryMinute() = runBlocking {
        var now = 0L
        var kept = 0
        var bytes = 0L
        val store = RoomMarkStore({ user }, server::api, { saved }, { saved = it; kept++; bytes += it.length }, clock = { now })
        store.refresh()
        assertEquals(1, kept)
        val once = bytes
        // A day of asking every minute with nothing changing: the position moves on each time, but the whole
        // marks are kept anew at most every ten minutes, not every minute.
        repeat(24 * 60 - 1) { now += 60_000; store.refresh() }
        assertEquals(24 * 6, kept)
        // The bytes kept fall with the keepings, apart from the position gaining digits as it counts up.
        assertTrue("$bytes against ${once * 24 * 60}", bytes <= (once + 4) * 24 * 6)
        // What is kept lags the latest position by less than those ten minutes, so a start asks for little again.
        assertEquals("1430", JSONObject(checkNotNull(saved)).getString("pos"))
        // A change, though, is kept at once, however soon after the last keeping.
        now += 60_000
        server.tags.getValue("!a") -= "u.Family"
        server.touch("!a")
        store.refresh()
        assertEquals(24 * 6 + 1, kept)
        assertNull(store.current().labels["!a"])
        assertEquals("1440", JSONObject(checkNotNull(saved)).getString("pos"))
        // And one made here is kept at once too.
        store.setLabels(listOf("!a"), add = family, remove = emptySet())
        assertEquals(24 * 6 + 2, kept)
        assertEquals(family, JSONObject(checkNotNull(saved)).getJSONObject("marks").getJSONObject("labels").getJSONArray("!a").let { List(it.length()) { i -> it.getString(i) }.toSet() })
    }

    @Test
    fun readsTheClassicSyncWhereSlidingSyncLeavesConversationsOut() = runBlocking {
        val asked = mutableListOf<String>()
        fun bridged(network: String) = """{"type":"m.bridge","state_key":"x","content":{"protocol":{"id":"$network"}}}"""
        val answers = ArrayDeque(
            listOf(
                400 to "{}",
                200 to """{"next_batch":"s1","account_data":{"events":[]},"rooms":{"join":{
                    "!a":{"state":{"events":[${bridged("whatsapp")}]},"account_data":{"events":[{"type":"m.tag","content":{"tags":{"u.Family":{}}}}]}},
                    "!b":{"state":{"events":[${bridged("signal")}]}}}}}""",
                // Later, a change comes with the messages, and the rest stays.
                200 to """{"next_batch":"s2","rooms":{"join":{"!b":{"timeline":{"events":[${bridged("telegram")}]}}}}}""",
            ),
        )
        saved = JSONObject().put("version", 6).put("pos", "classic s0").put("marks", RoomMarks(labels = mapOf("!gone" to family)).toJson()).toString()
        val store = RoomMarkStore({ user }, { method, path, _ -> asked += "$method ${java.net.URLDecoder.decode(path, "UTF-8")}"; answers.removeFirst() }, { saved }, { saved = it }, classic = { true })
        store.refresh()
        assertTrue(asked[0].startsWith("GET /_matrix/client/v3/sync?") && asked[0].endsWith("&since=s0"))
        assertFalse("since=" in asked[1])
        assertEquals(mapOf("!a" to family), store.current().labels)
        assertEquals("whatsapp", store.current().bridge("!a")?.id)
        store.refresh()
        assertTrue(asked[2].endsWith("&since=s1"))
        assertEquals("whatsapp", store.current().bridge("!a")?.id)
        assertEquals("telegram", store.current().bridge("!b")?.id)
    }

    @Test
    fun aClassicAskingWaitsForTheMainSyncSoItCannotTakeItsKeys() = runBlocking {
        // A homeserver's to-device queue: an answer carries what is queued for this device, whatever the filter
        // says, and a later asking from that answer's next_batch acknowledges it, so it is deleted. The marks
        // reader throws the messages away; only the main sync would have used them.
        var batch = 0
        val queued = mutableListOf("a room key")
        val deliveredIn = mutableMapOf<String, Int>()
        val asked = mutableListOf<String>()
        fun classicApi(method: String, path: String, body: String?): Pair<Int, String> {
            asked += "$method ${java.net.URLDecoder.decode(path, "UTF-8")}"
            Regex("since=s(\\d+)").find(path)?.groupValues?.get(1)?.toInt()?.let { since ->
                queued.removeAll { (deliveredIn[it] ?: Int.MAX_VALUE) <= since }
            }
            batch++
            queued.forEach { deliveredIn[it] = batch }
            val tag = """{"type":"m.tag","content":{"tags":{"u.Family":{}}}}"""
            return 200 to """{"next_batch":"s$batch","to_device":{"events":[{"type":"m.room_key","content":{}}]},
                "rooms":{"join":{"!a":{"account_data":{"events":[$tag]}}}}}"""
        }
        var caughtUp = false
        val store = RoomMarkStore(
            { user }, ::classicApi, { saved }, { saved = it },
            classic = { true }, mainSyncCaughtUp = { caughtUp },
        )
        // The main sync hasn't brought anything in yet: not asked at all, so nothing is acknowledged.
        assertEquals(MarksPoll.HeldBack, store.refresh())
        assertTrue(asked.isEmpty())
        assertEquals(listOf("a room key"), queued)
        // Caught up, the marks are read. The key came with the answer and was thrown away, but asking once
        // doesn't acknowledge it.
        caughtUp = true
        assertEquals(MarksPoll.Changed, store.refresh())
        assertEquals(family, store.current().labels["!a"])
        assertEquals(listOf("a room key"), queued)
        // The main sync falls behind — an error, a restart waiting, a long first answer — before it has seen the
        // key. Asking again now would acknowledge and delete it, so the asking is held back instead.
        caughtUp = false
        assertEquals(MarksPoll.HeldBack, store.refresh())
        assertEquals(1, asked.size)
        assertEquals(listOf("a room key"), queued)
        // Once the main sync is caught up it has the key, and the next asking may acknowledge it.
        caughtUp = true
        assertEquals(MarksPoll.Unchanged, store.refresh())
        assertTrue(asked.last(), asked.last().endsWith("&since=s1"))
        assertTrue(queued.isEmpty())
    }

    @Test
    fun aSlidingAskingIsNotHeldBack() = runBlocking {
        // The sliding connection asks for the account-data extension only, so it can take nothing from the SDK.
        val store = RoomMarkStore({ user }, server::api, { saved }, { saved = it }, mainSyncCaughtUp = { false })
        assertEquals(MarksPoll.Changed, store.refresh())
        assertEquals(family, store.current().labels["!a"])
    }

    @Test
    fun aQuietAccountIsAskedLessAndLessOften() {
        // Sixty askings an hour while nothing changes, down to one every eight minutes: about eight an hour.
        var wait = 60_000L
        val waits = List(4) { marksRefreshDelay(wait, changed = false).also { wait = it } }
        assertEquals(listOf(120_000L, 240_000L, 480_000L, 480_000L), waits)
        // A change starts over, so the next one is seen within a minute.
        assertEquals(60_000L, marksRefreshDelay(wait, changed = true))
    }

    @Test
    fun aFailingAccountIsAskedLessAndLessOftenToo() {
        // Failures used to start the wait over: some 59 askings an hour per account, each over every
        // conversation, for as long as the homeserver kept failing. They now back off like a quiet
        // account, settling at one asking every eight minutes (about 7.5 an hour).
        var wait = 60_000L
        val pauses = List(5) {
            val (pause, next) = marksFollowStep(wait, MarksPoll.Failed)
            wait = next
            pause
        }
        assertEquals(listOf(60_000L, 120_000L, 240_000L, 480_000L, 480_000L), pauses)
        // A change, or the main sync holding the asking back, still starts over at once.
        assertEquals(60_000L to 60_000L, marksFollowStep(wait, MarksPoll.Changed))
        assertEquals(60_000L to 60_000L, marksFollowStep(wait, MarksPoll.HeldBack))
        assertEquals(480_000L to 480_000L, marksFollowStep(wait, MarksPoll.Unchanged))
    }

    @Test
    fun aPositionInTheOtherSyncIsNotUsedForTheClassicOne() = runBlocking {
        val asked = mutableListOf<String>()
        saved = JSONObject().put("version", 6).put("pos", "7").put("marks", JSONObject()).toString()
        RoomMarkStore({ user }, { _, path, _ -> asked += path; 200 to """{"next_batch":"s1"}""" }, { saved }, { saved = it }, classic = { true }).refresh()
        assertEquals(1, asked.size)
        assertFalse("since=" in asked[0])
    }

    @Test
    fun aPositionInTheClassicSyncIsNotUsedForTheOtherOne() = runBlocking {
        // Synapse answers such a position with 400 and another code than for one it forgot.
        saved = JSONObject().put("version", 6).put("pos", "classic s1").put("marks", JSONObject()).toString()
        val store = RoomMarkStore({ user }, { method, path, body -> if ("classic" in path) 400 to """{"errcode":"M_INVALID_PARAM"}""" else server.api(method, path, body) }, { saved }, { saved = it })
        store.refresh()
        assertEquals(setOf("!a", "!c"), store.current().labels.keys)
    }

    @Test
    fun startsOverWhenTheHomeserverForgotThePosition() = runBlocking {
        saved = JSONObject().put("version", 6).put("pos", "99").put("window", 100).put("marks", RoomMarks(labels = mapOf("!gone" to family)).toJson()).toString()
        val store = store()
        store.refresh()
        assertEquals(setOf("!a", "!c"), store.current().labels.keys)
    }

    @Test
    fun readsManyConversationsInSteps() = runBlocking {
        repeat(350) { server.tags["!m$it"] = mutableSetOf("u.Many") }
        val store = store()
        store.refresh()
        assertEquals(350, store.current().labels.count { "u.Many" in it.value })
        assertEquals(3, server.requests.size)
    }

    @Test
    fun labelsAConversationAndLeavesOtherTagsAlone() = runBlocking {
        val store = store()
        store.refresh()
        store.setLabels(listOf("!a", "!b"), add = setOf("u.Trip"), remove = family)
        assertEquals(setOf("m.favourite", "u.Trip"), server.tags["!a"])
        assertEquals(setOf("m.lowpriority", "im.other.app", "u.", "u.Trip"), server.tags["!b"])
        assertEquals(setOf("u.Trip"), store.current().labels["!a"])
        store.refresh()
        assertEquals(setOf("u.Trip"), store.current().labels["!a"])
    }

    @Test
    fun renamesAndDeletesEverywhereWithTheSettings() = runBlocking {
        val store = store()
        store.refresh()
        store.setLabelSettings("u.Family", LabelSettings(hidden = true, notifications = NotificationLevel.Off))
        store.renameLabel("u.Family", " Home / kids ")
        val renamed = "u.Home / kids"
        assertEquals(setOf("m.favourite", renamed), server.tags["!a"])
        assertEquals(setOf("u.Trip", renamed), server.tags["!c"])
        assertEquals(mapOf(renamed to LabelSettings(hidden = true, notifications = NotificationLevel.Off)), store.current().labelSettings)
        assertEquals(store.current().labelSettings, parseLabelSettings(server.settings))
        store.deleteLabel(renamed)
        assertEquals(setOf("m.favourite"), server.tags["!a"])
        assertTrue(store.current().labelSettings.isEmpty())
        store.refresh()
        assertEquals(mapOf("!c" to setOf("u.Trip")), store.current().labels)
    }

    @Test
    fun aLabelOverManyConversationsIsKeptAndShownOnce() = runBlocking {
        repeat(50) { server.tags["!m$it"] = mutableSetOf("u.Family") }
        var kept = 0
        var shownHere = 0
        val store = RoomMarkStore({ user }, server::api, { saved }, { saved = it; kept++ }, { shownHere++ })
        store.refresh()
        store.setLabelSettings("u.Family", LabelSettings(hidden = true))
        // A rename touches every conversation twice, and the settings twice: keeping the marks seals and
        // rewrites the whole of them and showing them republishes the whole list, so that is done once for
        // the rename, not once per touch (106 times here, hundreds of kilobytes each at a large account).
        kept = 0; shownHere = 0
        store.renameLabel("u.Family", "Home")
        assertEquals(1, kept)
        assertEquals(1, shownHere)
        assertEquals(52, store.current().labels.values.count { "u.Home" in it })
        assertEquals(mapOf("u.Home" to LabelSettings(hidden = true)), store.current().labelSettings)
        kept = 0; shownHere = 0
        store.deleteLabel("u.Home")
        assertEquals(1, kept)
        assertEquals(1, shownHere)
        assertTrue(store.current().labels.values.none { "u.Home" in it })
        kept = 0; shownHere = 0
        store.setLabels((0 until 50).map { "!m$it" }, add = setOf("u.Trip"), remove = emptySet())
        assertEquals(1, kept)
        assertEquals(1, shownHere)
        assertEquals(51, store.current().labels.values.count { "u.Trip" in it }) // The fifty, and !c, which had it already.
        // What was kept is the whole of it, as a start without a connection would read it.
        assertEquals(store.current().labels, store().current().labels)
    }

    @Test
    fun aRefusedChangeIsTakenBack() {
        val store = store()
        runBlocking { store.refresh() }
        server.failing = true
        assertThrows(java.io.IOException::class.java) { runBlocking { store.setLabelSettings("u.Family", LabelSettings(hidden = true)) } }
        assertTrue(store.current().labelSettings.isEmpty())
        assertThrows(java.io.IOException::class.java) { runBlocking { store.setLabels(listOf("!a"), emptySet(), family) } }
        assertEquals(family, store.current().labels["!a"])
    }

    @Test
    fun withoutAnAnswerWhatWasKnownStays() {
        val store = store()
        runBlocking { store.refresh() }
        server.failing = true
        assertThrows(java.io.IOException::class.java) { runBlocking { store.refresh() } }
        assertEquals(family, store.current().labels["!a"])
        assertEquals(family, store().current().labels["!a"])
        server.failing = false
        runBlocking { store.refresh() }
        assertEquals(family, store.current().labels["!a"])
    }

    @Test
    fun anAccountWithoutConversationsHasNoMarks() = runBlocking {
        server.tags.clear()
        val store = store()
        store.refresh()
        assertEquals(RoomMarks(), store.current())
        assertEquals(0, shown)
    }

    @Test
    fun anUnreadableCopyIsReadAnew() = runBlocking {
        saved = "{\"pos\":\"0\",\"marks\":{\"labels\":{\"!a\":7}}}"
        val store = store()
        assertEquals(RoomMarks(), store.current())
        store.refresh()
        assertEquals(setOf("!a", "!c"), store.current().labels.keys)
    }

    @Test
    fun otherAppsTagsAreNeverTouched() {
        val store = store()
        runBlocking { store.refresh() }
        assertThrows(IllegalStateException::class.java) { runBlocking { store.setLabels(listOf("!a"), setOf("m.lowpriority"), emptySet()) } }
        assertEquals(setOf("u.Family", "m.favourite"), server.tags["!a"])
    }

    @Test
    fun labelSettingsSurviveTheirJson() {
        val settings = mapOf(
            "u.A" to LabelSettings(hidden = true), "u.B" to LabelSettings(notifications = NotificationLevel.Mentions), "u.C" to LabelSettings(true, NotificationLevel.Off),
        )
        assertEquals(settings, parseLabelSettings(JSONObject(labelSettingsJson(settings).toString())))
        assertTrue(parseLabelSettings(null).isEmpty())
        assertEquals(mapOf("u.A" to LabelSettings()), parseLabelSettings(JSONObject("""{"labels":{"u.A":3,"m.favourite":{"hidden":true}}}""")))
    }

    @Test
    fun nothingIsLeftForTheNextAccount() = runBlocking {
        val store = store()
        store.refresh()
        user = null
        assertEquals(RoomMarks(), store.current())
        store.close()
        saved = null
        user = "@bob:example.org"
        assertEquals(RoomMarks(), store.current())
    }

    @Test
    fun theStrictestLabelDecidesWhatNotifies() {
        fun marks(vararg levels: NotificationLevel) = RoomMarks(
            labels = mapOf("!a" to levels.map { "u.${it.name}" }.toSet()),
            labelSettings = levels.associate { "u.${it.name}" to LabelSettings(notifications = it) },
        )
        assertTrue(RoomMarks(labels = mapOf("!a" to family)).allowNotification("!a", false))
        assertTrue(marks(NotificationLevel.All).allowNotification("!a", false))
        assertFalse(marks(NotificationLevel.All, NotificationLevel.Mentions).allowNotification("!a", false))
        assertTrue(marks(NotificationLevel.Mentions).allowNotification("!a", true))
        assertTrue(marks(NotificationLevel.Mentions).allowNotification("!a", null))
        assertFalse(marks(NotificationLevel.Mentions, NotificationLevel.Off).allowNotification("!a", true))
        assertTrue(marks(NotificationLevel.Off).allowNotification("!b", false))
    }

    @Test
    fun namesThatCannotBeLabels() {
        assertNull(labelProblem("Work", listOf("u.Family")))
        assertEquals("You already have a label with this name.", labelProblem(" family", listOf("u.Family")))
        assertEquals("This name is too long.", labelProblem("ü".repeat(130), emptyList()))
    }

    @Test
    fun aChatMutedOnItsNetworkStaysQuiet() = runBlocking {
        fun answer(batch: String, until: Long) = 200 to """{"next_batch":"$batch","rooms":{"join":{"!a":{"account_data":{"events":[{"type":"com.beeper.mute","content":{"muted_until":$until}}]}}}}}"""
        val answers = ArrayDeque(listOf(answer("s1", -1), answer("s2", 2_000), 200 to "{}", answer("s3", 0)))
        val asked = mutableListOf<String>()
        val store = RoomMarkStore({ user }, { method, path, body -> asked += "$method $path $body"; answers.removeFirst() }, { saved }, { saved = it }, classic = { true })
        store.refresh()
        assertFalse(store.current().allowNotification("!a", mention = true, now = 5_000))
        store.refresh()
        assertEquals(setOf("!a"), store.current().mutedRooms(1_000))
        assertTrue(store.current().allowNotification("!a", mention = null, now = 5_000))
        assertEquals(store.current(), RoomMarks.fromJson(JSONObject(store.current().toJson().toString())))
        // Unmuting here tells the homeserver.
        store.unmute("!a")
        assertTrue(asked.last(), asked.last().startsWith("PUT ") && "account_data/com.beeper.mute" in asked.last())
        assertTrue(store.current().mutes.isEmpty())
        store.unmute("!b")
        assertEquals(3, asked.size)
    }

    @Test
    fun aFirstAnswerWithEveryConversationIsReadInOneGo() {
        fun answer(rooms: JSONObject) = JSONObject().put("extensions", JSONObject().put("account_data", JSONObject().put("rooms", rooms)))
        fun event(type: String, content: JSONObject) = JSONObject().put("type", type).put("content", content)
        fun room(vararg events: JSONObject) = JSONArray().also { all -> events.forEach { all.put(it) } }
        val rooms = JSONObject()
        repeat(2_777) { i ->
            rooms.put(
                "!room$i",
                room(
                    event("m.tag", JSONObject().put("tags", JSONObject().put("u.Family", JSONObject()).put("m.favourite", JSONObject()))),
                    event(BEEPER_MUTE_EVENT_TYPE, JSONObject().put("muted_until", -1)),
                    event(INBOX_DONE_EVENT_TYPE, JSONObject().put("at_ts", 1_700_000_000_000)),
                ),
            )
        }
        val marks = RoomMarks().updatedBy(answer(rooms), inbox = true)
        assertEquals(2_777, marks.labels.size)
        assertTrue(marks.labels.values.all { it == family })
        assertEquals(2_777, marks.mutes.size)
        assertTrue(marks.mutes.values.all { it == -1L })
        assertEquals(2_777, marks.done.size)
        // The same answer again changes nothing, and copies none of the maps.
        val again = marks.updatedBy(answer(rooms), inbox = true)
        assertSame(marks.labels, again.labels)
        assertSame(marks.mutes, again.mutes)
        assertSame(marks.done, again.done)
        assertSame(marks.bridges, again.bridges)
        assertSame(marks.features, again.features)
        assertSame(marks, again)
        // Marks taken back leave the map; the last event of a kind is the one that counts.
        val cleared = JSONObject()
            .put(
                "!room0",
                room(
                    event("m.tag", JSONObject().put("tags", JSONObject())),
                    event(BEEPER_MUTE_EVENT_TYPE, JSONObject().put("muted_until", 0)),
                    event(INBOX_DONE_EVENT_TYPE, JSONObject().put("at_ts", 5)),
                ),
            )
            .put(
                "!room1",
                room(
                    event("m.tag", JSONObject().put("tags", JSONObject().put("u.Trip", JSONObject()))),
                    event("m.tag", JSONObject().put("tags", JSONObject().put("u.Home", JSONObject()))),
                ),
            )
        val after = marks.updatedBy(answer(cleared), inbox = true)
        assertNull(after.labels["!room0"])
        assertNull(after.mutes["!room0"])
        assertNull(after.done["!room0"])
        assertEquals(2_776, after.labels.size)
        assertEquals(setOf("u.Home"), after.labels["!room1"])
        assertEquals(family, after.labels["!room2"])
        // Without the inbox, done markers are left as they were, and what was there before is untouched.
        assertEquals(1_700_000_000_000, marks.updatedBy(answer(cleared)).done["!room0"])
        assertEquals(family, marks.labels["!room0"])
    }

    @Test
    fun bridgesAndFeaturesAreNotCopiedByAnAnswerThatChangesNothing() {
        fun event(type: String, content: JSONObject) =
            JSONObject().put("type", type).put("state_key", "net.maunium://1").put("content", content)
        // One features content object for every room, as the classic sync's reader hands it over.
        val features = JSONObject().put("reply", 2)
        val bridge = JSONObject().put("protocol", JSONObject().put("id", "whatsapp"))
        val rooms = JSONObject()
        repeat(2_777) { i ->
            rooms.put(
                "!room$i",
                JSONObject().put("initial", true).put(
                    "required_state",
                    JSONArray().put(event("m.bridge", bridge)).put(event(ROOM_FEATURES_TYPE, features)),
                ),
            )
        }
        val answer = JSONObject().put("rooms", rooms)
        val marks = RoomMarks().updatedBy(answer)
        assertEquals(2_777, marks.bridges.size)
        assertEquals(2_777, marks.features.size)
        assertEquals("whatsapp", marks.bridge("!room2776")?.id)
        // The rooms of one bridge share the one parsed set of features.
        assertSame(marks.features("!room0"), marks.features("!room2776"))
        // The same answer again changes nothing, and copies neither map.
        val again = marks.updatedBy(answer)
        assertSame(marks.bridges, again.bridges)
        assertSame(marks.features, again.features)
        // One conversation's bridge taken back copies that map once; the rest keep the maps they had,
        // and the features, which the answer said nothing of, are not copied at all.
        val cleared = JSONObject().put(
            "rooms",
            JSONObject().put(
                "!room0",
                JSONObject().put("initial", false).put("required_state", JSONArray().put(event("m.bridge", JSONObject()))),
            ),
        )
        val after = marks.updatedBy(cleared)
        assertNull(after.bridge("!room0"))
        assertEquals(2_776, after.bridges.size)
        assertSame(marks.bridges["!room1"], after.bridges["!room1"])
        assertSame(marks.features, after.features)
        // A room sent anew without its state ends both, as before.
        val anew = marks.updatedBy(
            JSONObject().put("rooms", JSONObject().put("!room1", JSONObject().put("initial", true).put("required_state", JSONArray()))),
        )
        assertNull(anew.bridge("!room1"))
        assertNull(anew.features("!room1"))
    }

    /** A first classic sync of a large account from a server that ignores the filter, made as it is read. */
    private class LargeSync(private val rooms: Int, private val members: Int) : java.io.Reader() {
        var length = 0L
            private set
        private var next = -1
        private var chunk = ""
        private var at = 0

        private fun chunk(i: Int): String? = when {
            i == -1 -> """{"next_batch":"s1","rooms":{"invite":{},"join":{"""
            i < rooms -> buildString {
                if (i > 0) append(',')
                append("\"!room$i:beeper.local\":{\"summary\":{\"m.joined_member_count\":2},\"state\":{\"events\":[")
                repeat(members) { append("""{"type":"m.room.member","state_key":"@someone_$it:beeper.local","content":{"membership":"join","displayname":"Someone with a name $it","avatar_url":"mxc://beeper.local/abcdefghijklmnopqrstuvwxyz"},"origin_server_ts":1700000000000},""") }
                append("""{"type":"m.bridge","state_key":"x","content":{"protocol":{"id":"whatsapp"}}}]},"timeline":{"limited":true,"events":[]},""")
                append(""""account_data":{"events":[{"type":"m.tag","content":{"tags":{"u.Family":{"order":0.5}}}}]}}""")
            }
            i == rooms -> "}}}"
            else -> null
        }

        override fun read(into: CharArray, off: Int, len: Int): Int {
            while (at >= chunk.length) {
                chunk = chunk(next) ?: return -1
                next++
                at = 0
            }
            val count = minOf(len, chunk.length - at)
            chunk.toCharArray(into, off, at, at + count)
            at += count
            length += count
            return count
        }

        override fun close() = Unit
    }

    @Test
    fun aVeryLargeFirstClassicSyncIsReadPieceByPiece() = runBlocking {
        val answer = LargeSync(rooms = 2_000, members = 500)
        val store = RoomMarkStore({ user }, server::api, { saved }, { saved = it }, classic = { true }, stream = { 200 to answer })
        store.refresh()
        assertEquals(2_000, store.current().labels.size)
        assertEquals("whatsapp", store.current().bridge("!room1999:beeper.local")?.id)
        // Text of this length alone is more than the 256 MB an app gets.
        assertTrue("${answer.length}", answer.length > 150_000_000)
        assertTrue(saved!!.contains("classic s1"))
    }

}
