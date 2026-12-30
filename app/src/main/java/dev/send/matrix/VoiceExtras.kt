package dev.send.matrix

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * The emoji that can go with a voice message, as Messages' row under a recording, each with its two background colours.
 * The chosen one is sent as the voice message's caption; the sound is left as it was recorded.
 */
internal val VOICE_EFFECTS: List<Pair<String, List<Color>>> = listOf(
    "\uD83E\uDD70" to listOf(Color(0xFFFF6FAE), Color(0xFFF3A6E6)),
    "\uD83D\uDE02" to listOf(Color(0xFFFFE27A), Color(0xFF86E8D0)),
    "\uD83E\uDD73" to listOf(Color(0xFF6FAEE6), Color(0xFFDDE8F5)),
    "\uD83D\uDE22" to listOf(Color(0xFF9FA8F0), Color(0xFFCBD0F8)),
    "\uD83D\uDE21" to listOf(Color(0xFFFF8A65), Color(0xFFFFCC80)),
)

/** None, then each of [VOICE_EFFECTS]. */
@Composable
internal fun VoiceEffectRow(chosen: String?, onChoose: (String?) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EffectTile(chosen == null, str(R.string.no_emoji), emptyList(), { onChoose(null) }) {
            Icon(Icons.Outlined.Block, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
        }
        VOICE_EFFECTS.forEach { (emoji, background) ->
            EffectTile(chosen == emoji, str(R.string.add_emoji_to_the_voice_message, emoji), background, { onChoose(emoji) }) {
                Text(emoji, style = MaterialTheme.typography.headlineMedium)
            }
        }
    }
}

@Composable
private fun EffectTile(selected: Boolean, label: String, background: List<Color>, onClick: () -> Unit, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        selected = selected,
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerHigh,
        border = if (selected) BorderStroke(3.dp, colors.outline) else null,
        modifier = Modifier.size(width = 80.dp, height = 64.dp).semantics { contentDescription = label },
    ) {
        Box(
            Modifier.fillMaxSize().then(if (background.isEmpty()) Modifier else Modifier.background(Brush.linearGradient(background))),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

/** Two people and the voice between them, above "Tap to record your voice". */
@Composable
internal fun RecorderIllustration(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val line = colors.onSurface
    val first = colors.primaryContainer
    val second = colors.tertiaryContainer
    Canvas(modifier.size(width = 240.dp, height = 112.dp)) {
        val stroke = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round)
        fun person(x: Float, body: Color) {
            val head = Offset(x, 40.dp.toPx())
            val shoulders = Offset(x - 36.dp.toPx(), 70.dp.toPx())
            val size = Size(72.dp.toPx(), 80.dp.toPx())
            drawArc(body, 180f, 180f, useCenter = true, topLeft = shoulders, size = size)
            drawArc(line, 180f, 180f, useCenter = false, topLeft = shoulders, size = size, style = stroke)
            drawCircle(body, 24.dp.toPx(), head)
            drawCircle(line, 24.dp.toPx(), head, style = stroke)
            drawArc(line, 20f, 140f, useCenter = false, topLeft = head - Offset(9.dp.toPx(), 6.dp.toPx()), size = Size(18.dp.toPx(), 16.dp.toPx()), style = stroke)
        }
        person(40.dp.toPx(), first)
        person(size.width - 40.dp.toPx(), second)
        drawRoundRect(colors.surface, topLeft = Offset(68.dp.toPx(), 66.dp.toPx()), size = Size(20.dp.toPx(), 34.dp.toPx()), cornerRadius = CornerRadius(4.dp.toPx()))
        drawRoundRect(line, topLeft = Offset(68.dp.toPx(), 66.dp.toPx()), size = Size(20.dp.toPx(), 34.dp.toPx()), cornerRadius = CornerRadius(4.dp.toPx()), style = stroke)
        val wave = Path().apply {
            var x = 78.dp.toPx()
            val y = 44.dp.toPx()
            moveTo(x, y)
            repeat(3) {
                quadraticTo(x + 7.dp.toPx(), y - 24.dp.toPx(), x + 14.dp.toPx(), y)
                quadraticTo(x + 21.dp.toPx(), y + 24.dp.toPx(), x + 28.dp.toPx(), y)
                x += 28.dp.toPx()
            }
        }
        drawPath(wave, line, style = stroke)
    }
}
