package dev.send.matrix

import java.io.IOException
import java.io.StringReader
import java.net.URLDecoder
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Beeper's own archive: the `com.beeper.inbox.done` room account data and its `inbox_state` endpoint. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class BeeperArchiveTest {
    private val asked = mutableListOf<Pair<String, String?>>()
    private val syncs = ArrayDeque<String>()
    private var features = """{"unstable_features":{"com.beeper.inbox_state":true}}"""
    private var refused = false
    private var saved: String? = null
    private var beeper = true

    private fun api(method: String, path: String, body: String?): Pair<Int, String> {
        asked += "$method ${URLDecoder.decode(path, "UTF-8")}" to body
        return when {
            "/versions" in path -> 200 to features
            "/sync" in path -> 200 to syncs.removeFirst()
            refused -> 500 to "{}"
            else -> 200 to "{}"
        }
    }

    private fun store() = RoomMarkStore(
        { "@alice:beeper.com" }, ::api, { saved }, { saved = it }, classic = { beeper }, beeper = { beeper }, clock = { NOW },
    )

    private fun done(at: Long) = """{"type":"com.beeper.inbox.done","content":{"updated_ts":$at,"at_ts":$at}}"""

    private fun sync(batch: String, vararg rooms: Pair<String, String>) = """{"next_batch":"$batch","rooms":{"join":{${
        rooms.joinToString { (id, event) -> """"$id":{"account_data":{"events":[$event]}}""" }
    }}}}"""

    private fun room(id: String, latest: Long?, archived: Boolean = false, pinned: Boolean = false) =
        MatrixRoom(id = id, name = id, encrypted = true, direct = false, lastTimestampMillis = latest, archived = archived, pinned = pinned)

    @Test
    fun theFilterAsksForTheDoneMarker() {
        val types = classicMarksFilter().getJSONObject("room").getJSONObject("account_data").getJSONArray("types")
        assertEquals(listOf("m.tag", BEEPER_MUTE_EVENT_TYPE, "com.beeper.inbox.done"), List(types.length()) { types.getString(it) })
    }

    @Test
    fun readsDoneMarkersAndKeepsThem() = runBlocking {
        val answer = readClassicMarks(StringReader(sync("s1", "!a" to done(AT))), first = true)
        assertTrue(answer.marks.toString().contains("com.beeper.inbox.done"))
        syncs += sync("s1", "!a" to done(AT), "!b" to done(0))
        syncs += sync("s2", "!c" to """{"type":"m.tag","content":{"tags":{}}}""")
        val store = store()
        store.refresh()
        store.refresh()
        assertEquals(mapOf("!a" to AT), store.current().done)
        assertEquals(mapOf("!a" to AT), store().current().done)
        // A marker taken back.
        syncs += sync("s3", "!a" to done(0))
        store.refresh()
        assertTrue(store.current().done.isEmpty())
    }

    @Test
    fun doneUntilANewerMessage() {
        val marks = RoomMarks(done = mapOf("!a" to AT))
        assertTrue(marks.applyTo(room("!a", AT - 1)).archived)
        assertTrue(marks.applyTo(room("!a", AT)).archived)
        assertTrue(marks.applyTo(room("!a", null)).archived)
        assertFalse(marks.applyTo(room("!a", AT + 1)).archived)
        assertFalse(marks.applyTo(room("!b", AT - 1)).archived)
        // The tag counts whatever the marker says.
        assertTrue(marks.applyTo(room("!a", AT + 1, archived = true)).archived)
    }

    @Test
    fun aDoneConversationIsListedInArchivedOnly() {
        val shown = RoomMarks(done = mapOf("!a" to AT)).applyTo(room("!a", AT, pinned = true))
        assertFalse(shown.pinned)
        assertEquals(emptyList<MatrixRoom>(), inboxConversations(listOf(shown), emptySet()))
        assertEquals(listOf(shown), archivedConversations(listOf(shown), emptySet()))
        assertTrue(RoomMarks(done = mapOf("!a" to AT)).applyTo(room("!a", AT + 1, pinned = true)).pinned)
    }

    @Test
    fun archivesAndUnarchivesThroughTheEndpoint() = runBlocking {
        val store = store()
        val tags = mutableListOf<Boolean>()
        store.setArchived("!a:beeper.local", true, latest = AT, lowPriority = { false }, setLowPriority = { tags += it })
        assertEquals("GET /_matrix/client/versions", asked[0].first)
        assertEquals("PUT /_matrix/client/unstable/com.beeper.inbox/user/@alice:beeper.com/rooms/!a:beeper.local/inbox_state", asked[1].first)
        assertEquals("""{"done":{"at_delta":0}}""", asked[1].second)
        assertEquals(NOW, store.current().done["!a:beeper.local"])
        store.setArchived("!a:beeper.local", false, latest = AT, lowPriority = { false }, setLowPriority = { tags += it })
        assertEquals("""{"done":{"at_delta":-$NOW}}""", asked[2].second)
        assertNull(store.current().done["!a:beeper.local"])
        assertTrue(tags.isEmpty())
        // Archived by the tag as well: that has to go too.
        store.setArchived("!a:beeper.local", false, latest = AT, lowPriority = { true }, setLowPriority = { tags += it })
        assertEquals(listOf(false), tags)
        // The features are asked for once.
        assertEquals(1, asked.count { "/versions" in it.first })
    }

    @Test
    fun aLatestMessageAheadOfThisClockIsStillDone() = runBlocking {
        val store = store()
        store.setArchived("!a", true, latest = NOW + 5_000, lowPriority = { false }, setLowPriority = {})
        assertTrue(store.current().applyTo(room("!a", NOW + 5_000)).archived)
    }

    @Test
    fun aRefusedArchiveChangesNothing() {
        refused = true
        val store = store()
        assertThrows(IOException::class.java) { runBlocking { store.setArchived("!a", true, latest = null, lowPriority = { false }, setLowPriority = {}) } }
        assertTrue(store.current().done.isEmpty())
    }

    @Test
    fun withoutTheFeatureTheTagIsUsed() = runBlocking {
        features = """{"unstable_features":{}}"""
        val tags = mutableListOf<Boolean>()
        val store = store()
        store.setArchived("!a", true, latest = null, lowPriority = { false }, setLowPriority = { tags += it })
        store.setArchived("!a", false, latest = null, lowPriority = { true }, setLowPriority = { tags += it })
        assertEquals(listOf(true, false), tags)
        assertEquals(listOf("GET /_matrix/client/versions"), asked.map { it.first })
    }

    @Test
    fun otherServersAreAskedNothing() = runBlocking {
        beeper = false
        val tags = mutableListOf<Boolean>()
        val store = store()
        store.setArchived("!a", true, latest = null, lowPriority = { false }, setLowPriority = { tags += it })
        store.setArchived("!a", false, latest = null, lowPriority = { true }, setLowPriority = { tags += it })
        assertEquals(listOf(true, false), tags)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun otherServersSlidingSyncMarkersAreLeftAlone() = runBlocking {
        beeper = false
        syncs += """{"pos":"1","extensions":{"account_data":{"rooms":{"!a":[${done(AT)}]}}}}"""
        val store = store()
        store.refresh()
        assertTrue(store.current().done.isEmpty())
    }

    @Test
    fun aPositionSavedBeforeDoneMarkersWereReadIsSyncedInFullOnce() = runBlocking {
        saved = JSONObject().put("pos", "classic s0").put("marks", RoomMarks(labels = mapOf("!a" to setOf("u.Family"))).toJson()).toString()
        syncs += sync("s1", "!a" to done(AT))
        syncs += sync("s2")
        val store = store()
        // What was known stays until the answer is there.
        assertEquals(setOf("!a"), store.current().labels.keys)
        store.refresh()
        assertFalse("since=" in asked[0].first)
        assertEquals(mapOf("!a" to AT), store.current().done)
        val next = store()
        next.refresh()
        assertTrue(asked[1].first.endsWith("&since=s1"))
    }

    @Test
    fun whatTakingTheMarkerBackLeavesBehindIsNotDone() = runBlocking {
        // The homeserver counts at_delta from its own clock: a little past 1970 is what comes back.
        syncs += sync("s1", "!a" to done(AT))
        syncs += sync("s2", "!a" to done(150), "!b" to done(3_600_000))
        val store = store()
        store.refresh()
        store.refresh()
        assertTrue(store.current().done.isEmpty())
        assertFalse(store.current().applyTo(room("!a", null)).archived)
        assertFalse(store.current().applyTo(room("!b", null)).archived)
    }

    @Test
    fun oneConversationAskedForIsShownAsTheListShowsIt() {
        // As a snooze that ran out asks for it, with no list and only what was saved.
        saved = JSONObject().put("version", 2).put("marks", RoomMarks(done = mapOf("!a" to AT)).toJson()).toString()
        val shown = store().shown(room("!a", AT))
        assertTrue(shown.archived)
        val snooze = Snooze(untilMillis = NOW, lastMessageMillis = AT)
        assertEquals(SnoozeReturn.Drop, snoozeReturn(snooze, shown, listed = !shown.archived, nowMillis = NOW))
    }

    private companion object {
        const val AT = 1_700_000_000_000L
        const val NOW = 1_800_000_000_000L
    }
}
