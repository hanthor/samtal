package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.matrix.rustcomponents.sdk.NoHandle
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineFocus
import org.matrix.rustcomponents.sdk.TimelineItem
import uniffi.matrix_sdk_ui.TimelineReadReceiptTracking

/**
 * A side timeline's mirror: a change converts the items it touched, a change in what every conversion
 * depends on converts the whole list, and a conversion that throws leaves the mirror in step with the SDK
 * and the rest of the list showing, rather than desyncing every later index or freezing the thread.
 */
class SideTimelineTest {
    private val names = java.util.IdentityHashMap<TimelineItem, String>()
    private var conversions = 0
    private var contextReads = 0
    private var context = "a"
    private var contextFails = false
    private var failing: String? = null
    private var flipTo: String? = null
    private val failures = mutableListOf<Exception>()

    private fun item(name: String) = TimelineItem(NoHandle).also { names[it] = name }

    /** Names stand in for messages, converted with the context they were handed: "x@a". A divider shows no row. */
    private val mirror = SideTimelineMirror<String, String>(
        convert = { item, snapshot ->
            conversions++
            val name = names.getValue(item)
            check(name != failing) { "cannot convert $name" }
            flipTo?.also { context = it; flipTo = null }
            if (name == "divider") null else "$name@$snapshot"
        },
        context = {
            contextReads++
            check(!contextFails) { "no context" }
            context
        },
        onFailure = { failures += it },
    )

    @Test
    fun oneNewMessageConvertsOnlyThatMessageAndReadsTheContextOnce() {
        val rows = mirror.update(listOf(TimelineDiff.Reset(List(1_000) { item("m$it") })))
        assertEquals(1_000, rows.size)
        assertEquals("the whole thread, once", 1_000, conversions)
        assertEquals("the context once before and once after, not once per row", 2, contextReads)
        assertTrue(rows.all { it.endsWith("@a") })

        val after = mirror.update(listOf(TimelineDiff.PushBack(item("new")), TimelineDiff.PushBack(item("divider"))))
        assertEquals("one new message and a divider convert; the thousand do not", 1_002, conversions)
        assertEquals(4, contextReads)
        assertEquals(1_001, after.size)
        assertEquals("new@a", after.last())

        mirror.update(listOf(TimelineDiff.Remove(0u)))
        assertEquals("a removal converts nothing", 1_002, conversions)
    }

    @Test
    fun aContextChangeConvertsTheWholeListAgain() {
        mirror.update(listOf(TimelineDiff.Reset(listOf(item("x"), item("y")))))
        conversions = 0
        mirror.update(listOf(TimelineDiff.PushBack(item("z"))))
        assertEquals("same context: only what arrived", 1, conversions)

        context = "b"
        val rows = mirror.update(listOf(TimelineDiff.PushBack(item("w"))))
        assertEquals(listOf("x@b", "y@b", "z@b", "w@b"), rows)

        conversions = 0
        mirror.update(emptyList())
        assertEquals("settled on the new context", 0, conversions)
    }

    @Test
    fun aContextThatChangesWhileConvertingIsCaughtAndConvertedFor() {
        mirror.update(listOf(TimelineDiff.Reset(listOf(item("x"), item("y")))))
        // The context changes under the conversion of the new row: the rows must not be recorded as
        // converted with the new context when only some of them were, nor left mixed until some later diff.
        flipTo = "b"
        val rows = mirror.update(listOf(TimelineDiff.PushBack(item("z"))))
        assertEquals(listOf("x@b", "y@b", "z@b"), rows)

        conversions = 0
        assertEquals(rows, mirror.update(emptyList()))
        assertEquals("and it is settled, not reconverted again", 0, conversions)
    }

    @Test
    fun aConversionThatThrowsLeavesTheMirrorInStepAndTheRestShowing() {
        mirror.update(listOf(TimelineDiff.Reset(listOf(item("a")))))
        failing = "bad"
        val rows = mirror.update(listOf(TimelineDiff.PushBack(item("bad")), TimelineDiff.PushBack(item("c"))))
        assertEquals("what converted still shows; the unreadable row is pending, not fatal", listOf("a@a", "c@a"), rows)
        assertEquals(1, failures.size)
        assertEquals("both items landed, so later indices still line up", 3, mirror.items().size)

        failing = null
        val after = mirror.update(listOf(TimelineDiff.PushBack(item("d"))))
        assertEquals("tried again at the next change, in its place", listOf("a@a", "bad@a", "c@a", "d@a"), after)
    }

    @Test
    fun aFailurePartWayThroughAContextChangeIsPutRightNextTime() {
        mirror.update(listOf(TimelineDiff.Reset(listOf(item("x"), item("y")))))
        failing = "y"
        context = "b"
        val rows = mirror.update(emptyList())
        assertEquals("x converted for the new context; y is pending rather than stale", listOf("x@b"), rows)
        assertEquals(1, failures.size)

        failing = null
        assertEquals(listOf("x@b", "y@b"), mirror.update(emptyList()))
        conversions = 0
        mirror.update(emptyList())
        assertEquals("settled once it all converted", 0, conversions)
    }

    @Test
    fun aContextThatCannotBeReadLeavesTheRowsOnTheLastOne() {
        mirror.update(listOf(TimelineDiff.Reset(listOf(item("x")))))
        contextFails = true
        val rows = mirror.update(listOf(TimelineDiff.PushBack(item("z"))))
        assertEquals(listOf("x@a", "z@a"), rows)
        assertEquals(1, failures.size)

        contextFails = false
        context = "b"
        assertEquals(listOf("x@b", "z@b"), mirror.update(emptyList()))
    }

    @Test
    fun pinnedMessagesDoNotFollowReadReceiptsTheyNeverShow() {
        // The pinned screen shows a sender, a preview and a time; every receipt in the room used to
        // become a diff and a reconversion there anyway.
        assertEquals(TimelineReadReceiptTracking.DISABLED, readReceiptTrackingFor(TimelineFocus.PinnedEvents))
        // The conversation and its threads show "Read" / "Seen by N", so they keep following everyone's.
        assertEquals(TimelineReadReceiptTracking.ALL_EVENTS, readReceiptTrackingFor(TimelineFocus.Live(hideThreadedEvents = true)))
        assertEquals(TimelineReadReceiptTracking.ALL_EVENTS, readReceiptTrackingFor(TimelineFocus.Thread("root")))
    }
}
