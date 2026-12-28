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
        assertEquals("what came after the unreadable item still converted", listOf("a", "<pending>", "c"), mirror.slots.toList())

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

    @Test
    fun paginationPrependAndAChangeInPlaceConvertOnlyWhatArrived() {
        conversions = 0
        mirror.apply(listOf(TimelineDiff.Reset(List(5_000) { item("m$it") })))
        assertEquals(5_000, conversions)
        val first = mirror.slots.first()
        val middle = mirror.slots[2_500]
        val last = mirror.slots.last()

        // A page of older messages, pushed on the front newest-of-the-page first, as the SDK reports it.
        mirror.apply((49 downTo 0).map { TimelineDiff.PushFront(item("old$it")) })
        assertEquals("the page converts, the conversation doesn't", 5_050, conversions)
        assertEquals(5_050, mirror.slots.size)
        assertEquals("old0", mirror.slots.first())
        assertEquals("old49", mirror.slots[49])
        assertSame(first, mirror.slots[50])
        assertSame(middle, mirror.slots[2_550])
        assertSame(last, mirror.slots.last())

        // A reaction, a receipt, an edit, a redaction: the SDK sets the one item in place.
        val before = mirror.slots[2_549]
        val after = mirror.slots[2_551]
        mirror.apply(listOf(TimelineDiff.Set(2_550u, item("changed"))))
        assertEquals("one item set in 5,050 converts one item", 5_051, conversions)
        assertEquals("changed", mirror.slots[2_550])
        assertSame(before, mirror.slots[2_549])
        assertSame(after, mirror.slots[2_551])

        mirror.apply(listOf(TimelineDiff.Remove(2_550u)))
        assertEquals("removing it converts nothing", 5_051, conversions)
        assertEquals(5_049, mirror.slots.size)
        assertSame(after, mirror.slots[2_550])
    }

    @Test
    fun batchIndicesAreSequentialAndAMoveConvertsOnce() {
        val a = item("a")
        val b = item("b")
        val c = item("c")
        val d = item("d")
        conversions = 0
        mirror.apply(listOf(TimelineDiff.Reset(listOf(a, b, c, d))))
        assertEquals(4, conversions)

        // Each index is against the list the previous change in the batch left.
        mirror.apply(
            listOf(
                TimelineDiff.Insert(1u, item("x")),
                TimelineDiff.Set(2u, item("y")),
                TimelineDiff.Remove(0u),
                TimelineDiff.PushFront(item("z")),
            ),
        )
        assertEquals(listOf("z", "x", "y", "c", "d"), mirror.slots.toList())
        assertEquals("x, y and z converted; the removal converted nothing", 7, conversions)

        // A move is a removal and an insertion of the same item: it converts again, its neighbours don't.
        val kept = mirror.slots.toList()
        mirror.apply(listOf(TimelineDiff.Remove(3u), TimelineDiff.Insert(1u, c)))
        assertEquals(listOf("z", "c", "x", "y", "d"), mirror.slots.toList())
        assertEquals(8, conversions)
        assertSame(kept[0], mirror.slots[0])
        assertSame(kept[1], mirror.slots[2])
        assertSame(kept[4], mirror.slots[4])
    }

    @Test
    fun outOfRangeAndHugeIndicesDoNothingHarmful() {
        mirror.apply(listOf(TimelineDiff.Reset(listOf(item("a"), item("b")))))
        conversions = 0
        mirror.apply(
            listOf(
                TimelineDiff.Set(2u, item("no")),
                TimelineDiff.Remove(5u),
                TimelineDiff.Truncate(5u),
                TimelineDiff.Append(emptyList()),
            ),
        )
        mirror.apply(emptyList())
        assertEquals(listOf("a", "b"), mirror.slots.toList())
        assertEquals("nothing landed, so nothing converted", 0, conversions)

        mirror.apply(listOf(TimelineDiff.Insert(99u, item("end"))))
        assertEquals("an insert past the end lands at the end", listOf("a", "b", "end"), mirror.slots.toList())
        assertEquals(1, conversions)

        // The SDK's indices are unsigned: past Int.MAX_VALUE they must not wrap negative, which would
        // turn a truncate that keeps everything into one that clears the conversation.
        mirror.apply(
            listOf(
                TimelineDiff.Set(UInt.MAX_VALUE, item("no")),
                TimelineDiff.Remove(UInt.MAX_VALUE),
                TimelineDiff.Truncate(UInt.MAX_VALUE),
            ),
        )
        assertEquals(listOf("a", "b", "end"), mirror.slots.toList())
        assertEquals(1, conversions)
        mirror.apply(listOf(TimelineDiff.Insert(UInt.MAX_VALUE, item("last"))))
        assertEquals(listOf("a", "b", "end", "last"), mirror.slots.toList())

        val plain = mutableListOf("a", "b")
        plain.applyDiff(TimelineDiff.Truncate(UInt.MAX_VALUE)) { _ -> "x" }
        plain.applyDiff(TimelineDiff.Set(UInt.MAX_VALUE, item("no"))) { _ -> "x" }
        plain.applyDiff(TimelineDiff.Insert(UInt.MAX_VALUE, item("end"))) { _ -> "x" }
        assertEquals("the plain list mirror reads indices the same way", listOf("a", "b", "x"), plain)
    }

    @Test
    fun callRowsFollowMembershipsWhereverTheyComeOrGo() {
        mirror.apply(listOf(TimelineDiff.Reset(listOf(item("ring"), item("m1")))))
        assertEquals(listOf("ring[members=0]", "m1"), mirror.slots.toList())

        // Pagination can reveal a membership from before the ring; it settles the ring all the same.
        mirror.apply(listOf(TimelineDiff.PushFront(item("member"))))
        assertEquals(listOf("member", "ring[members=1]", "m1"), mirror.slots.toList())
        mirror.apply(listOf(TimelineDiff.PopFront))
        assertEquals(listOf("ring[members=0]", "m1"), mirror.slots.toList())

        mirror.apply(listOf(TimelineDiff.Set(1u, item("member"))))
        assertEquals(listOf("ring[members=1]", "member"), mirror.slots.toList())
        mirror.apply(listOf(TimelineDiff.Set(1u, item("m2"))))
        assertEquals("a membership set away unsettles it again", listOf("ring[members=0]", "m2"), mirror.slots.toList())

        mirror.apply(listOf(TimelineDiff.PushBack(item("member"))))
        assertEquals("ring[members=1]", mirror.slots.first())
        mirror.apply(listOf(TimelineDiff.PopBack))
        assertEquals("ring[members=0]", mirror.slots.first())

        mirror.apply(listOf(TimelineDiff.Set(0u, item("member"))))
        assertEquals(listOf("member", "m2"), mirror.slots.toList())
        mirror.apply(listOf(TimelineDiff.Set(0u, item("ring"))))
        assertEquals(listOf("ring[members=0]", "m2"), mirror.slots.toList())

        mirror.apply(listOf(TimelineDiff.Clear, TimelineDiff.PushBack(item("ring"))))
        assertEquals(listOf("ring[members=0]"), mirror.slots.toList())

        // One that arrives and leaves in the same batch was never shown: no conversion, no refresh.
        val conversionsBefore = conversions
        val refreshesBefore = refreshes
        mirror.apply(listOf(TimelineDiff.PushBack(item("member")), TimelineDiff.Remove(1u)))
        assertEquals(listOf("ring[members=0]"), mirror.slots.toList())
        assertEquals(conversionsBefore, conversions)
        assertEquals(refreshesBefore, refreshes)
    }

    @Test
    fun aFailingItemCanLeaveOrBeRetriedWithoutLosingTheRest() {
        mirror.apply(listOf(TimelineDiff.Reset(listOf(item("ring"), item("a")))))
        assertEquals(listOf("ring[members=0]", "a"), mirror.slots.toList())

        failing = "member"
        assertThrows(IllegalStateException::class.java) {
            mirror.apply(listOf(TimelineDiff.PushBack(item("member")), TimelineDiff.PushBack(item("b"))))
        }
        assertEquals(4, mirror.items.size)
        assertEquals(4, mirror.slots.size)

        // The item that can't convert leaves before it ever did; what was behind it converts now.
        mirror.apply(listOf(TimelineDiff.Remove(2u)))
        assertEquals(listOf("ring[members=0]", "a", "b"), mirror.slots.toList())
        failing = null

        // Converting everything again can fail part-way too; the rest is still pending, not lost,
        // and the call row is put right when the remainder converts.
        failing = "a"
        assertThrows(IllegalStateException::class.java) { mirror.reconvertAll() }
        assertEquals(3, mirror.slots.size)
        failing = null
        mirror.convertPending()
        assertEquals(listOf("ring[members=0]", "a", "b"), mirror.slots.toList())

        failing = "bad"
        assertThrows(IllegalStateException::class.java) {
            mirror.apply(listOf(TimelineDiff.Set(1u, item("bad"))))
        }
        assertEquals(3, mirror.items.size)
        failing = null
        mirror.apply(listOf(TimelineDiff.PushBack(item("c"))))
        assertEquals(listOf("ring[members=0]", "bad", "b", "c"), mirror.slots.toList())
    }

    @Test
    fun randomBatchesKeepTheMirrorInStep() {
        // Against a plain list changed the same way, with call rows worked out from scratch each time:
        // any index drift, stale call row, or pending slot left behind shows up as a mismatch.
        val random = kotlin.random.Random(257)
        var model = emptyList<String>()
        var made = 0
        fun name(): String {
            made++
            return when (random.nextInt(8)) {
                0 -> "ring"
                1 -> "member"
                else -> "m$made"
            }
        }
        repeat(400) { batch ->
            val diffs = mutableListOf<TimelineDiff>()
            repeat(1 + random.nextInt(4)) {
                val size = model.size
                diffs += when (random.nextInt(11)) {
                    0 -> List(random.nextInt(4)) { name() }.also { model = model + it }
                        .let { names -> TimelineDiff.Append(names.map { item(it) }) }
                    1 -> name().also { model = model + it }.let { TimelineDiff.PushBack(item(it)) }
                    2 -> name().also { model = listOf(it) + model }.let { TimelineDiff.PushFront(item(it)) }
                    3 -> {
                        val index = random.nextInt(size + 3)
                        val added = name()
                        model = model.toMutableList().apply { add(index.coerceIn(0, size), added) }
                        TimelineDiff.Insert(index.toUInt(), item(added))
                    }
                    4 -> {
                        val index = random.nextInt(size + 2)
                        val changed = name()
                        if (index < size) model = model.toMutableList().apply { this[index] = changed }
                        TimelineDiff.Set(index.toUInt(), item(changed))
                    }
                    5 -> {
                        val index = random.nextInt(size + 2)
                        if (index < size) model = model.toMutableList().apply { removeAt(index) }
                        TimelineDiff.Remove(index.toUInt())
                    }
                    6 -> TimelineDiff.PopBack.also { model = model.dropLast(1) }
                    7 -> TimelineDiff.PopFront.also { model = model.drop(1) }
                    8 -> random.nextInt(size + 3).also { model = model.take(it) }
                        .let { TimelineDiff.Truncate(it.toUInt()) }
                    9 -> List(random.nextInt(6)) { name() }.also { model = it }
                        .let { names -> TimelineDiff.Reset(names.map { item(it) }) }
                    else -> TimelineDiff.Clear.also { model = emptyList() }
                }
            }
            mirror.apply(diffs)
            val members = model.count { it == "member" }
            val expected = model.map { if (it == "ring") "ring[members=$members]" else it }
            assertEquals("batch $batch", expected, mirror.slots.toList())
            assertEquals("batch $batch", model.size, mirror.items.size)
        }
    }
}
