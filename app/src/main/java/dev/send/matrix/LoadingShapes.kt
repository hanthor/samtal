package dev.send.matrix

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.circle
import androidx.graphics.shapes.pill
import androidx.graphics.shapes.star
import androidx.graphics.shapes.toPath

/** The shapes [LoadingShapes] goes through, each around the origin and at most 1 from it. */
private val LOADING_SHAPES: List<RoundedPolygon> by lazy {
    listOf(
        RoundedPolygon.star(10, innerRadius = 0.72f, rounding = CornerRounding(0.18f), innerRounding = CornerRounding(0.18f)),
        RoundedPolygon.star(9, innerRadius = 0.84f, rounding = CornerRounding(0.4f), innerRounding = CornerRounding(0.4f)),
        RoundedPolygon(5, rounding = CornerRounding(0.35f)),
        RoundedPolygon.pill(width = 1.9f, height = 1.2f),
        RoundedPolygon.star(8, innerRadius = 0.8f, rounding = CornerRounding(0.15f)),
        RoundedPolygon.star(4, innerRadius = 0.62f, rounding = CornerRounding(0.42f), innerRounding = CornerRounding(0.42f)),
        RoundedPolygon.circle(12),
    )
}
private val LOADING_MORPHS: List<Morph> by lazy { LOADING_SHAPES.indices.map { Morph(LOADING_SHAPES[it], LOADING_SHAPES[(it + 1) % LOADING_SHAPES.size]) } }
private const val SHAPE_MILLIS = 650

/**
 * Android's own wait since Android 16: one shape that turns and becomes the next. Material 3 has it only in versions
 * that aren't finished yet. For a page or picture that is on its way; what sits in a button or a row stays a circle.
 */
@Composable
internal fun LoadingShapes(modifier: Modifier = Modifier, size: Dp = 48.dp, color: Color = MaterialTheme.colorScheme.primary) {
    val count = LOADING_MORPHS.size
    val at by rememberInfiniteTransition(label = "loading").animateFloat(0f, count.toFloat(), infiniteRepeatable(tween(SHAPE_MILLIS * count, easing = LinearEasing)), label = "loadingShape")
    Spacer(
        modifier.progressSemantics().size(size).drawWithCache {
            val path = android.graphics.Path()
            onDrawBehind {
                val step = at.toInt().coerceIn(0, count - 1)
                val eased = FastOutSlowInEasing.transform((at - step).coerceIn(0f, 1f))
                path.rewind()
                LOADING_MORPHS[step].toPath(eased, path)
                // Full turns by the end of the round, or it would jump there.
                rotate(360f * (at + step + eased) / count) {
                    drawContext.transform.translate(center.x, center.y)
                    scale(this.size.minDimension * 0.4f, pivot = androidx.compose.ui.geometry.Offset.Zero) { drawPath(path.asComposePath(), color) }
                    drawContext.transform.translate(-center.x, -center.y)
                }
            }
        },
    )
}
