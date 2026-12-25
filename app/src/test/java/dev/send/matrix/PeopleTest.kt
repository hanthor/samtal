package dev.send.matrix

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
    fun aGroupIsFromAnAccountThatKnowsEveryone() {
        val maya = KnownPerson("@maya:x", "Maya", knownTo = setOf("a", "b"))
        val noor = KnownPerson("@noor:x", "Noor", knownTo = setOf("b"))
        assertEquals(listOf("b"), accountsForGroup(listOf(maya, noor), listOf("a", "b")))
        assertEquals(listOf("a", "b"), accountsForGroup(listOf(noor, KnownPerson("@zoe:x", "Zoe", knownTo = setOf("a"))), listOf("a", "b")))
        assertEquals(listOf("a", "b"), accountsForGroup(emptyList(), listOf("a", "b")))
    }
}
