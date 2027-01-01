package dev.send.matrix

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** The most bars a waveform draws, however many samples the sender included. */
internal const val WAVEFORM_MAX_BARS = 48

/**
 * [samples] as at most [WAVEFORM_MAX_BARS] bars, each the loudest sample in its stretch. A sender
 * may include 1000 samples (MSC3246 sets no cap); drawing one bar per sample was 1000 draw calls
 * on every redraw — ten a second while playing — for bars narrower than the 2 dp gap between
 * them, most of them clipped off the end of a 140 dp bubble. Max-pooling keeps the loud peaks
 * that give the waveform its shape. No samples at all keeps the flat placeholder.
 */
internal fun waveformBars(samples: List<Float>): List<Float> = when {
    samples.isEmpty() -> List(32) { 0.25f }
    samples.size <= WAVEFORM_MAX_BARS -> samples
    else -> List(WAVEFORM_MAX_BARS) { bar ->
        val from = bar * samples.size / WAVEFORM_MAX_BARS
        val to = (bar + 1) * samples.size / WAVEFORM_MAX_BARS
        var loudest = samples[from]
        for (index in from + 1 until to) if (samples[index] > loudest) loudest = samples[index]
        loudest
    }
}

/**
 * How loud a recording is all along, the part that was played in another colour. [progress] is asked for in
 * the draw phase, so playback advancing redraws the bars without recomposing the bubble around them.
 */
@Composable
internal fun Waveform(samples: List<Float>, progress: () -> Float, played: Color, pending: Color, modifier: Modifier) {
    val bars = remember(samples) { waveformBars(samples) }
    Canvas(modifier) {
        val playedTo = progress()
        val gap = 2.dp.toPx()
        val barWidth = ((size.width - gap * (bars.size - 1)) / bars.size).coerceAtLeast(1f)
        bars.forEachIndexed { index, sample ->
            val barHeight = (size.height * sample.coerceIn(0.08f, 1f))
            val x = index * (barWidth + gap)
            drawRoundRect(
                color = if ((index + 0.5f) / bars.size <= playedTo) played else pending,
                topLeft = Offset(x, (size.height - barHeight) / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f),
            )
        }
    }
}

/** The live microphone level as Messages' dotted line: one dot per slot, stretched into a bar by louder samples, newest on the right. */
@Composable
internal fun LevelDots(levels: List<Float>, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val dot = 3.dp.toPx()
        val step = size.width / LIVE_LEVELS
        val mid = size.height / 2f
        val offset = LIVE_LEVELS - levels.size
        for (slot in 0 until LIVE_LEVELS) {
            val level = levels.getOrNull(slot - offset) ?: 0f
            val height = (size.height * level.coerceIn(0f, 1f)).coerceAtLeast(dot)
            val x = step * slot + (step - dot) / 2f
            drawRoundRect(color, topLeft = Offset(x, mid - height / 2f), size = Size(dot, height), cornerRadius = CornerRadius(dot / 2f))
        }
    }
}

/** How many recent levels [LevelDots] shows across its width. */
internal const val LIVE_LEVELS = 53
