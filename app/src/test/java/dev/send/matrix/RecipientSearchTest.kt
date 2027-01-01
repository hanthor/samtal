package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipientSearchTest {
    private val maya = MatrixRoom("!maya:x", "Maya Chen", encrypted = true, direct = true, dmUserId = "@mc:x")
    private val camping = MatrixRoom("!camping:x", "Camping", encrypted = true, direct = false)
    private val rooms = listOf(camping, maya)
    private val known = listOf(
        KnownPerson("@mc:x", "Maya Chen", conversations = mapOf("a" to "!maya:x")),
        KnownPerson("@cam:x", "Cam"),
        KnownPerson("@signal_1:x", "Camille", bridged = true),
    )

    private fun ids(people: List<KnownPerson>) = people.map { it.userId }

    @Test
    fun nothingTypedIsEveryConversationAndNobodyElse() {
        val found = findRecipients("  ", rooms, known, directory = listOf(KnownPerson("@z:x", "Z")))
        assertEquals(FoundRecipients(rooms), found)
    }

    @Test
    fun conversationsComeByNameAndPeopleOnlyWhereThereIsNone() {
        val found = findRecipients(" cam", rooms, known)
        assertEquals(listOf(camping), found.rooms)
        assertEquals("a bridge's people can't be written to", listOf("@cam:x"), ids(found.people))
        val byId = findRecipients("@mc", rooms, known)
        assertEquals(listOf(maya), byId.rooms)
        assertTrue(byId.people.isEmpty())
    }

    @Test
    fun aContactsNameFindsTheConversationToo() {
        val contacts = listOf(PhoneContact("@mc:x", "Mum", null), PhoneContact("@uncle:x", "Mumford", null))
        val found = findRecipients("mum", rooms, known, contacts)
        assertEquals(listOf(maya), found.rooms)
        assertEquals(listOf(KnownPerson("@uncle:x", "Mumford")), found.people)
    }

    @Test
    fun aNameOnlyTheDirectoryHasFindsTheConversationToo() {
        val found = findRecipients("rosie", rooms, known, directory = listOf(KnownPerson("@mc:x", "Rosie")))
        assertEquals(FoundRecipients(listOf(maya)), found)
    }

    @Test
    fun nobodyIsListedTwiceAndTheHiddenNotAtAll() {
        val directory = listOf(KnownPerson("@cam:x", "Cam"), KnownPerson("@camus:x", "Camus"), KnownPerson("@spam:x", "Cam"))
        val found = findRecipients("cam", rooms, known + KnownPerson("@spam:x", "Cam"), listOf(PhoneContact("@cam:x", "Cam at work", null)), directory, hidden = setOf("@spam:x"))
        assertEquals(listOf("Cam at work"), found.people.map { it.name })
        assertEquals(listOf("@camus:x"), ids(found.directory))
    }

    @Test
    fun anIndexKeptAcrossKeystrokesAnswersAsAFreshOneAndIsNotUsedUp() {
        val contacts = listOf(PhoneContact("@uncle:x", "Camford", null))
        val directory = listOf(KnownPerson("@camus:x", "Camus"), KnownPerson("@spam:x", "Cam"))
        val hidden = setOf("@spam:x")
        val index = RecipientIndex(rooms, known, hidden)
        // The same index for every keystroke, and again from the start: a search must not add who it
        // offered to the index, or the next query would lose them.
        for (typed in listOf("c", "ca", "cam", "c", "cam", "@new:y")) {
            assertEquals(
                typed,
                findRecipients(typed, rooms, known, contacts, directory, hidden),
                findRecipients(typed, rooms, known, contacts, directory, hidden, index),
            )
        }
        assertEquals(setOf("@mc:x", "@spam:x"), index.withConversation)
    }

    @Test
    fun withoutPeopleOnlyTheConversationsAreFound() {
        val contacts = listOf(PhoneContact("@mc:x", "Mum", null))
        val found = findRecipients("mum", rooms, known, contacts, directory = listOf(KnownPerson("@z:x", "Mum")), withPeople = false)
        assertEquals(FoundRecipients(listOf(maya)), found)
    }

    @Test
    fun aFullMatrixIdAlwaysWorks() {
        assertEquals("@new:y", findRecipients("@new:y", rooms, known).typedId?.userId)
        assertNull("found already", findRecipients("@cam:x", rooms, known).typedId)
        assertTrue("blocked", findRecipients("@spam:x", rooms, known, hidden = setOf("@spam:x")).isEmpty)
    }
}
