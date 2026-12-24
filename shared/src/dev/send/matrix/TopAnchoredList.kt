package dev.send.matrix

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow

/**
 * Scroll state for a conversation list that stays at the top while rows move up (a new message, a pin, a new
 * conversation) and the user left it at the top, as in Messages; LazyColumn would otherwise keep its first visible
 * row in place and push the new one above the viewport. [topKey] is the first row's key.
 *
 * Where the user left the list is recorded when a scroll ends (row insertions don't scroll), and the list returns
 * to the top after layout. Requesting the position during composition isn't safe here: the list is subcomposed
 * inside Scaffold's measure pass, and `requestScrollToItem` forces a remeasure. [kept] is a state that outlives the list.
 */
@Composable
internal fun rememberTopAnchoredListState(topKey: Any?, kept: LazyListState? = null): LazyListState {
    val state = kept ?: rememberLazyListState()
    // A list that comes back scrolled (another account was shown meanwhile) stays where it was.
    var leftAtTop by remember(state) { mutableStateOf(state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.collect { scrolling ->
            if (!scrolling) leftAtTop = state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0
        }
    }
    LaunchedEffect(topKey) {
        // scrollToItem forgets the remembered first-row key, so this holds whether or not the new layout ran yet.
        if (leftAtTop) state.scrollToItem(0)
    }
    return state
}
