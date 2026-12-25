package dev.send.matrix

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp

private val MarkEdge = PathParser().parsePathString("M-25,-14.5V-8.5C-25,-3 -14,1 0,1C14,1 25,-3 25,-8.5V-14.5Z").toPath()

/** Samtal's mark in the theme's colours: the launcher icon's three-legged stool (docs/brand/send-icon.svg). */
@Composable
internal fun SendBrandLogo(size: Dp, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val wood = lerp(colors.primary, colors.primaryContainer, 0.3f)
    val shade = lerp(colors.primary, colors.primaryContainer, 0.5f)
    Canvas(modifier = modifier.size(size)) {
        // The stool takes up -25..25 by -23.7..27.7 of its own units.
        val unit = this.size.minDimension / 52f
        withTransform({
            scale(unit, unit, Offset.Zero)
            translate(26f, 24f)
        }) {
            val round = StrokeCap.Round
            drawLine(shade, Offset(0f, -6f), Offset(0f, 19f), 6.4f, round)
            drawLine(wood, Offset(-13f, -6f), Offset(-19.5f, 24f), 7.4f, round)
            drawLine(wood, Offset(13f, -6f), Offset(19.5f, 24f), 7.4f, round)
            drawPath(MarkEdge, wood)
            drawOval(colors.primary, Offset(-25f, -23.7f), Size(50f, 18.4f))
        }
    }
}
