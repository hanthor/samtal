package dev.send.matrix

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeopleTest {
    private fun dm(id: String, name: String, with: String, at: Long, bridge: BridgedNetwork? = null) =
        MatrixRoom(id, name, encrypted = true, direct = true, dmUserId = with, lastTimestampMillis = at, bridge = bridge)

    private fun group(id: String, bridge: BridgedNetwork? = null) = MatrixRoom(id, id, encrypted = true, direct = false, bridge = bridge)

    @Test
    fun peopleComeFromConversationsAndGroups() {
        val rooms = listOf(dm("!old", "Maya", "@maya:x", 1), dm("!new", "Maya Chen", "@maya:x", 5), group("!g"), group("!irc", BridgedNetwork("irc", "IRC")), dm("!s", "Sue", "@signal_1:x", 3, BridgedNetwork("signal", "Signal")))
        val members = mapOf(
            "!g" to listOf(MetPerson("@me:x", "Me", null), MetPerson("@maya:x", "M", "mxc://x/m"), MetPerson("@noor:x", null, null), MetPerson("@spam:x", "Spam", null)),
            "!irc" to listOf(MetPerson("@irc_joe:x", "Joe", null)),
        )
        val people = peopleIn("a", "@me:x", rooms, members, hidden = setOf("@spam:x")).associateBy { it.userId }
        assertEquals(setOf("@maya:x", "@signal_1:x", "@noor:x"), people.keys)
        assertEquals("the latest conversation", mapOf("a" to "!new"), people.getValue("@maya:x").conversations)
        assertEquals("mxc://x/m", people.getValue("@maya:x").avatarUrl)
        assertEquals("noor", people.getValue("@noor:x").name)
        assertTrue(people.getValue("@signal_1:x").bridged)
    }

    @Test
    fun aChatMatrixCallsDirectComesBeforeOneOnlyItsBridgeDoes() {
        val rooms = listOf(dm("!bridged", "Maya", "@maya:x", 9).copy(directByBridge = true), dm("!old", "Maya", "@maya:x", 1), dm("!own", "Maya", "@maya:x", 5))
        assertEquals(mapOf("a" to "!own"), peopleIn("a", "@me:x", rooms, emptyMap()).single().conversations)
    }

    @Test
    fun aChatWithNothingSaidInItComesAfterOneWithSomething() {
        val empty = dm("!empty", "Maya", "@maya:x", 0).copy(lastTimestampMillis = null)
        val spoken = dm("!spoken", "Maya", "@maya:x", 5)
        for (byBridge in listOf(false, true)) {
            val rooms = listOf(empty, spoken).map { it.copy(directByBridge = byBridge) }
            for (order in listOf(rooms, rooms.reversed())) {
                assertEquals(mapOf("a" to "!spoken"), peopleIn("a", "@me:x", order, emptyMap()).single().conversations)
            }
        }
    }

    @Test
    fun someoneMetInManyGroupsIsCountedAndPicturedOnce() {
        val rooms = listOf(dm("!maya", "Maya", "@maya:x", 5), group("!g1"), group("!g2"), group("!g3"))
        val members = mapOf(
            "!g1" to listOf(MetPerson("@maya:x", "M", null), MetPerson("@noor:x", "Noor", null)),
            "!g2" to listOf(MetPerson("@maya:x", "M", "mxc://x/m")),
            "!g3" to listOf(MetPerson("@maya:x", "M", "mxc://x/other"), MetPerson("@noor:x", "Noor N", null)),
        )
        val people = peopleIn("a", "@me:x", rooms, members).associateBy { it.userId }
        assertEquals("the conversation and the three groups", 4, people.getValue("@maya:x").shared)
        assertEquals("the name and picture first met with", "Maya", people.getValue("@maya:x").name)
        assertEquals("mxc://x/m", people.getValue("@maya:x").avatarUrl)
        assertEquals(2, people.getValue("@noor:x").shared)
        assertEquals("Noor", people.getValue("@noor:x").name)
    }

    @Test
    fun reopeningShowsThePeopleAlreadyFound() = runBlocking {
        val starts = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val kept = keptForReopen(flow { starts.incrementAndGet(); emit(listOf("@maya:x")); awaitCancellation() }, scope, keepMillis = 60_000)
            assertEquals(listOf("@maya:x"), kept.first())
            assertEquals("the second opening is answered from what was kept", listOf("@maya:x"), kept.first())
            assertEquals(1, starts.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun onePersonOfSeveralAccountsIsOneEntry() {
        val merged = mergePeople(
            listOf(
                listOf(KnownPerson("@maya:x", "Maya", conversations = mapOf("a" to "!1"), knownTo = setOf("a"), lastMillis = 1), KnownPerson("@noor:x", "Noor", knownTo = setOf("a"), shared = 1)),
                listOf(KnownPerson("@maya:x", "Maya C", conversations = mapOf("b" to "!2"), knownTo = setOf("b"), lastMillis = 9), KnownPerson("@zoe:x", "Zoe", knownTo = setOf("b"), shared = 4)),
            ),
        )
        assertEquals("those one talks to, then those one meets most", listOf("@maya:x", "@zoe:x", "@noor:x"), merged.map { it.userId })
        assertEquals(listOf("b" to "!2", "a" to "!1"), merged.first().conversations.toList())
        assertEquals(setOf("a", "b"), merged.first().knownTo)
    }

    @Test
    fun theAccountThatKnowsThemIsTaken() {
        val all = listOf("a", "b", "c")
        fun person(talking: Map<String, String> = emptyMap(), known: Set<String> = emptySet()) = KnownPerson("@maya:x", "Maya", conversations = talking, knownTo = known)
        assertEquals("the conversation there is", ChatStart.Open("b", "!1"), startWith(person(mapOf("b" to "!1"), setOf("a", "b")), all))
        assertEquals(ChatStart.Ask(listOf("b", "a")), startWith(person(mapOf("b" to "!1", "a" to "!2"), setOf("a", "b")), all))
        assertEquals("the only one in a room with them", ChatStart.Create("c"), startWith(person(known = setOf("c")), all))
        assertEquals(ChatStart.Ask(listOf("a", "c")), startWith(person(known = setOf("c", "a")), all))
        assertEquals("nobody knows them", ChatStart.Ask(all), startWith(null, all))
        assertEquals(ChatStart.Create("a"), startWith(null, listOf("a")))
        assertEquals("the list of one account keeps to it", ChatStart.Create("a"), startWith(person(mapOf("b" to "!1"), setOf("b")), listOf("a")))
    }

    @Test
    fun theHomeserverIsNotAskedForGroupsAlreadyHereInFull() {
        fun sized(id: String, at: Long, people: Int, invited: Int = 0) =
            MatrixRoom(id, id, encrypted = true, direct = false, lastTimestampMillis = at, people = people, invited = invited)
        fun met(count: Int) = (1..count).map { MetPerson("@p$it:x", null, null) }
        val groups = listOf(
            sized("!complete:x", at = 5, people = 3, invited = 1),
            sized("!short:x", at = 4, people = 3),
            sized("!unknown:x", at = 3, people = 0),
            sized("!absent:x", at = 2, people = 2),
            sized("!extra:x", at = 1, people = 2),
        )
        val members = mapOf("!complete:x" to met(4), "!short:x" to met(2), "!unknown:x" to met(2), "!extra:x" to met(3))
        assertEquals(
            "only the short, the unknown-sized and the absent are asked about",
            listOf("!short:x", "!unknown:x", "!absent:x"),
            groupsToAsk(groups, members).map { it.id },
        )
        assertEquals(
            "nobody beyond the liveliest groups is promoted into the asking set",
            emptyList<String>(),
            groupsToAsk(groups, members + ("!short:x" to met(3)) + ("!unknown:x" to met(0)), limit = 2).map { it.id },
        )
    }

    @Test
    fun thePickerOffersKnownThenDirectoryPeople() {
        val maya = KnownPerson("@maya:x", "Maya Chen")
        val noor = KnownPerson("@noor:x", "Noor")
        val bridged = KnownPerson("@signal_1:beeper.local", "Maya Signal", bridged = true)
        val known = listOf(maya, noor, bridged)
        val directory = listOf(maya, KnownPerson("@mayank:x", "Mayank"), KnownPerson("@zoe:x", "Zoe"))
        val (left, more) = pickerPeople(known, directory, known.mapTo(HashSet()) { it.userId }, members = setOf("@noor:x"), typed = " maya ", contactIds = emptySet(), groupMode = false)
        assertEquals(listOf("@maya:x", "@signal_1:beeper.local"), left.map { it.userId })
        assertEquals(listOf("@mayank:x", "@zoe:x"), more.map { it.userId })
        val (groupLeft, _) = pickerPeople(known, directory, known.mapTo(HashSet()) { it.userId }, members = emptySet(), typed = "maya", contactIds = setOf("@maya:x"), groupMode = true)
        assertEquals("bridged people and phone contacts are left out of a group", emptyList<String>(), groupLeft.map { it.userId })
        val (all, _) = pickerPeople(known, emptyList(), emptySet(), members = emptySet(), typed = "", contactIds = emptySet(), groupMode = false)
        assertEquals("nothing typed offers everyone known", known, all)
    }

    @Test
    fun aGroupIsFromAnAccountThatKnowsEveryone() {
        val maya = KnownPerson("@maya:x", "Maya", knownTo = setOf("a", "b"))
        val noor = KnownPerson("@noor:x", "Noor", knownTo = setOf("b"))
        assertEquals(listOf("b"), accountsForGroup(listOf(maya, noor), listOf("a", "b")))
        assertEquals(listOf("a", "b"), accountsForGroup(listOf(noor, KnownPerson("@zoe:x", "Zoe", knownTo = setOf("a"))), listOf("a", "b")))
        assertEquals(listOf("a", "b"), accountsForGroup(emptyList(), listOf("a", "b")))
    }
}
