package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Who read a message, from the receipts on it: one pass, and nothing allocated where there are none. */
class ReadByTest {
    @Test
    fun everyoneButThisAccountAndTheSenderIsKeptByWhenTheyReadIt() {
        val receipts = mapOf<String, Long?>(
            "@me:example.org" to 10L,
            "@sender:example.org" to 20L,
            "@maya:example.org" to 30L,
            // A receipt with no time on it reads as 0, as it always did.
            "@no-time:example.org" to null,
        )
        assertEquals(
            mapOf("@maya:example.org" to 30L, "@no-time:example.org" to 0L),
            readByOf(receipts, ownUserId = "@me:example.org", sender = "@sender:example.org") { it },
        )
        // Nobody signed in as anyone in particular: only the sender is left out.
        assertEquals(
            mapOf("@me:example.org" to 10L, "@maya:example.org" to 30L, "@no-time:example.org" to 0L),
            readByOf(receipts, ownUserId = null, sender = "@sender:example.org") { it },
        )
    }

    @Test
    fun noReceiptsOrOnlyOnesOwnKeepTheSharedEmptyMap() {
        // Most messages carry no receipts; converting a timeline of them allocates no map a message.
        assertSame(emptyMap<String, Long>(), readByOf(emptyMap<String, Long?>(), "@me:example.org", "@sender:example.org") { it })
        assertSame(
            emptyMap<String, Long>(),
            readByOf(mapOf("@sender:example.org" to 20L), "@me:example.org", "@sender:example.org") { it },
        )
    }
}
