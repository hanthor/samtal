package dev.send.matrix

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** [rememberTopAnchoredListState]: a list left at its start shows what arrives there; one scrolled away stays put. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class TopAnchoredListTest {
    @get:Rule val composeRule = createComposeRule()

    private val older = (9 downTo 0).map { "Message $it" }
    private var rows by mutableStateOf(older)
    private var opened by mutableIntStateOf(0)
    private lateinit var list: LazyListState

    /** Opens the list afresh for each [opened]; [arrive] runs beside it. */
    private fun show(arrive: suspend (Int) -> Unit = {}) = composeRule.setContent {
        key(opened) {
            LaunchedEffect(Unit) { arrive(opened) }
            list = rememberTopAnchoredListState(rows.firstOrNull())
            LazyColumn(Modifier.height(300.dp).testTag("list"), list, reverseLayout = true) {
                items(rows, key = { it }) { Box(Modifier.fillMaxWidth().height(100.dp)) { Text(it) } }
            }
        }
    }

    @Test
    fun messagesArrivingWhileTheListOpensAreShown() {
        // The newest message lands on a different frame after opening each time, alone or behind another.
        show { round ->
            repeat(round / 2) { withFrameNanos { } }
            rows = listOf("First $round") + rows
            if (round % 2 == 1) withFrameNanos { }
            rows = listOf("Newest $round") + rows
        }
        repeat(12) { round ->
            composeRule.onNodeWithText("Newest $round").assertIsDisplayed()
            assertEquals("round $round", 0, composeRule.runOnIdle { list.firstVisibleItemIndex })
            composeRule.runOnIdle {
                rows = if (round % 3 == 0) emptyList() else older
                opened = round + 1
            }
        }
    }

    @Test
    fun aMessageDoesNotPullBackAListThatWasScrolledAway() {
        show()
        composeRule.onNodeWithTag("list").performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        val before = composeRule.runOnIdle { list.layoutInfo.visibleItemsInfo.first().key }
        composeRule.runOnIdle { rows = listOf("Newest") + rows }
        assertNotEquals("Message 9", before)
        assertEquals(before, composeRule.runOnIdle { list.layoutInfo.visibleItemsInfo.first().key })
    }
}
