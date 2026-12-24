package dev.send.matrix

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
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

/** Messages' Start chat glyph: a round speech bubble whose tail points down to the left. */
internal val StartChatGlyph: ImageVector by lazy {
    ImageVector.Builder("StartChat", 24.dp, 24.dp, 24f, 24f).path(
        stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineJoin = StrokeJoin.Round,
    ) {
        moveTo(7.5f, 21f)
        lineTo(7.5f, 16.6f)
        curveTo(4.6f, 15.7f, 3f, 13.2f, 3f, 10.4f)
        curveTo(3f, 6.4f, 6.6f, 4f, 12f, 4f)
        curveTo(17.4f, 4f, 21f, 6.4f, 21f, 10.4f)
        curveTo(21f, 14.4f, 17.4f, 16.9f, 12.4f, 16.9f)
        close()
    }.build()
}

/** Back arrow and title, as on Messages' secondary list screens. */
@Composable
internal fun ListScreenTopBar(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back)) }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
internal fun EmptyListText(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
    )
}
