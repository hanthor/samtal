package dev.send.matrix

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

/**
 * The rounded sheet Messages puts its lists on, below the tinted top bar. It reaches the bottom edge of the screen,
 * behind the navigation bar, so its scrolling content must end with [scaffoldPadding]'s bottom inset
 * ([sheetContentPadding], or `navigationBarsPadding()` in a scrolling column).
 */
@Composable
internal fun ContentSheet(
    scaffoldPadding: PaddingValues,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surface,
    content: @Composable () -> Unit,
) {
    val direction = LocalLayoutDirection.current
    Surface(
        modifier = modifier.fillMaxSize().padding(
            start = scaffoldPadding.calculateStartPadding(direction),
            top = scaffoldPadding.calculateTopPadding(),
            end = scaffoldPadding.calculateEndPadding(direction),
        ),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = color,
        content = content,
    )
}

/** Padding for a list on a [ContentSheet]: its last row scrolls clear of the navigation bar. */
internal fun sheetContentPadding(scaffoldPadding: PaddingValues, top: Dp = 8.dp, bottom: Dp = 24.dp): PaddingValues =
    PaddingValues(top = top, bottom = bottom + scaffoldPadding.calculateBottomPadding())

/** Messages' overflow menu: a rounded card with text-only rows, set in a little from the screen's edge. */
@Composable
internal fun SendDropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = Modifier.widthIn(min = 192.dp),
        offset = DpOffset(x = (-4).dp, y = 0.dp),
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        content = content,
    )
}

@Composable
internal fun SendMenuItem(label: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, style = MaterialTheme.typography.labelLarge) },
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 16.dp),
    )
}
