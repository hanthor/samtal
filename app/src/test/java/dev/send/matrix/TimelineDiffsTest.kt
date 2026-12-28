package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.matrix.rustcomponents.sdk.NoHandle
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem

/**
 * The open conversation's timeline mirror: a change converts the items it touched, not the whole conversation,
 * and the rows that depend on their neighbours (call rows) are put right when what they depend on comes or goes.
 */
class TimelineDiffsTest {
    private val names = java.util.IdentityHashMap<TimelineItem, String>()
    private var conversions = 0
    private var refreshes = 0
    private var failing: String? = null

    private fun item(name: String) = TimelineItem(NoHandle).also { names[it] = name }

    /**
     * Names stand in for converted messages. A "ring" stands in for a call row: what it shows depends on the
     * "member" changes around it, so [TimelineMirror.refreshContextual] rewrites it with their count.
     */
    private val mirror = TimelineMirror(
        pending = "<pending>",
        convert = { item ->
            conversions++
            val name = names.getValue(item)
            check(name != failing) { "cannot convert $name" }
            name
        },
        affectsContextual = { old, new ->
            listOf(old, new).any { it == "member" || it?.startsWith("ring") == true }
        },
        refreshContextual = { slots ->
            refreshes++
            val members = slots.count { it == "member" }
            for (index in slots.indices) {
                if (slots[index].startsWith("ring")) slots[index] = "ring[members=$members]"
            }
        },
    )

    @Test
    fun oneNewMessageConvertsOnlyThatMessage() {
        for (size in listOf(1_000, 5_000)) {
            conversions = 0
            mirror.apply(listOf(TimelineDiff.Reset(List(size) { item("m$it") })))
            assertEquals("the whole conversation, once", size, conversions)
            val first = mirror.slots.first()

            mirror.apply(listOf(TimelineDiff.PushBack(item("new"))))
            assertEquals("one new message in $size converts one message", size + 1, conversions)
            assertSame("the rest are the values already converted", first, mirror.slots.first())
            assertEquals(size + 1, mirror.slots.size)

            mirror.apply(listOf(TimelineDiff.Set(0u, item("edited"))))
            assertEquals("an edit converts the edited message", size + 2, conversions)
            assertEquals("edited", mirror.slots.first())

            mirror.apply(listOf(TimelineDiff.Remove(0u)))
            assertEquals("a removal converts nothing", size + 2, conversions)
            assertEquals(size, mirror.slots.size)
        }
    }

    @Test
    fun everyChangeKeepsTheMirrorInStep() {
        fun apply(diff: TimelineDiff) = mirror.apply(listOf(diff)).let { mirror.slots.toList() }
        assertEquals(listOf("a", "b"), apply(TimelineDiff.Append(listOf(item("a"), item("b")))))
        assertEquals(listOf("a", "b", "c"), apply(TimelineDiff.PushBack(item("c"))))
        assertEquals(listOf("z", "a", "b", "c"), apply(TimelineDiff.PushFront(item("z"))))
        assertEquals(listOf("z", "y", "a", "b", "c"), apply(TimelineDiff.Insert(1u, item("y"))))
        assertEquals(listOf("z", "x", "a", "b", "c"), apply(TimelineDiff.Set(1u, item("x"))))
        assertEquals(listOf("z", "a", "b", "c"), apply(TimelineDiff.Remove(1u)))
        assertEquals(listOf("z", "a", "b"), apply(TimelineDiff.PopBack))
        assertEquals(listOf("a", "b"), apply(TimelineDiff.PopFront))
        assertEquals(listOf("a"), apply(TimelineDiff.Truncate(1u)))
        assertEquals(listOf("q"), apply(TimelineDiff.Reset(listOf(item("q")))))
        assertEquals(emptyList<String>(), apply(TimelineDiff.Clear))
        assertEquals("items and slots never drift apart", mirror.items.size, mirror.slots.size)
    }

    @Test
    fun callRowsArePutRightWhenWhatTheyDependOnComesOrGoes() {
        mirror.apply(listOf(TimelineDiff.Reset(listOf(item("ring"), item("m1")))))
        assertEquals(listOf("ring[members=0]", "m1"), mirror.slots.toList())
        val afterReset = refreshes

        mirror.apply(listOf(TimelineDiff.PushBack(item("m2"))))
        assertEquals("a message changes no call row", afterReset, refreshes)

        mirror.apply(listOf(TimelineDiff.PushBack(item("member"))))
        assertEquals("a membership settles the ring before it", "ring[members=1]", mirror.slots.first())
        assertEquals(afterReset + 1, refreshes)

        mirror.apply(listOf(TimelineDiff.Remove(3u)))
        assertEquals("and its going unsettles it again", "ring[members=0]", mirror.slots.first())

        mirror.apply(listOf(TimelineDiff.PushBack(item("member")), TimelineDiff.PushBack(item("member"))))
        assertEquals("one refresh for the batch, not one per change", afterReset + 3, refreshes)
        assertEquals("ring[members=2]", mirror.slots.first())

        mirror.apply(listOf(TimelineDiff.Truncate(3u)))
        assertEquals("truncating memberships away counts too", "ring[members=0]", mirror.slots.first())

        mirror.apply(listOf(TimelineDiff.Set(0u, item("m0"))))
        assertEquals(listOf("m0", "m1", "m2"), mirror.slots.toList())
    }

    @Test
    fun aConversionThatThrowsLeavesTheMirrorInStepAndIsTriedAgain() {
        mirror.apply(listOf(TimelineDiff.Reset(listOf(item("a")))))
        failing = "bad"
        assertThrows(IllegalStateException::class.java) {
            mirror.apply(listOf(TimelineDiff.PushBack(item("bad")), TimelineDiff.PushBack(item("c"))))
        }
        assertEquals("both items landed, so later indices still line up", 3, mirror.items.size)
        assertEquals(3, mirror.slots.size)

        failing = null
        mirror.apply(listOf(TimelineDiff.PushBack(item("d"))))
        assertEquals(listOf("a", "bad", "c", "d"), mirror.slots.toList())
    }

    @Test
    fun convertingEverythingAgainIsForChangesOutsideTheTimeline() {
        mirror.apply(listOf(TimelineDiff.Reset(listOf(item("ring"), item("member"), item("m1")))))
        assertEquals("ring[members=1]", mirror.slots.first())
        conversions = 0
        mirror.reconvertAll()
        assertEquals(3, conversions)
        assertEquals(listOf("ring[members=1]", "member", "m1"), mirror.slots.toList())
    }
}
