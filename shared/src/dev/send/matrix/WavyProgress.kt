package dev.send.matrix

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/** Android setup's waiting line: waves of 30dp, 3dp high, running along a thin track. */
@Composable
internal fun WavyProgress(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "waiting")
    val along by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1_750, easing = LinearEasing)), label = "along")
    val phase by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1_000, easing = LinearEasing)), label = "phase")
    Canvas(modifier.progressSemantics().height(10.dp)) {
        val wave = 30.dp.toPx()
        val stroke = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val middle = size.height / 2f
        // The head sets off first and slows down; the tail catches up with it.
        val head = size.width * FastOutSlowInEasing.transform((along / 0.75f).coerceAtMost(1f))
        val tail = size.width * FastOutSlowInEasing.transform(((along - 0.25f) / 0.75f).coerceAtLeast(0f))
        val gap = 8.dp.toPx()
        if (tail > gap) drawLine(colors.secondaryContainer, Offset(0f, middle), Offset(tail - gap, middle), stroke.width, StrokeCap.Round)
        if (head < size.width - gap) drawLine(colors.secondaryContainer, Offset(head + gap, middle), Offset(size.width, middle), stroke.width, StrokeCap.Round)
        if (head - tail < 1f) return@Canvas
        val path = Path()
        var x = tail
        while (x <= head) {
            val y = middle + 3.dp.toPx() * sin(2 * PI * (x / wave - phase)).toFloat()
            if (x == tail) path.moveTo(x, y) else path.lineTo(x, y)
            x += 2f
        }
        drawPath(path, colors.primary, style = stroke)
    }
}
