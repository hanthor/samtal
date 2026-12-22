package dev.send.matrix

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit

/** How far pinching may shrink and grow the conversation's text, on top of the system's font size. */
internal val TEXT_ZOOM_RANGE = 0.8f..2f

/**
 * [base] with text [zoom] times as large and everything else as it was. Goes through [base]'s own conversion, so
 * Android's non-linear scaling of large text still applies.
 */
internal class ZoomedTextDensity(private val base: Density, private val zoom: Float) : Density {
    override val density: Float get() = base.density
    override val fontScale: Float get() = base.fontScale * zoom
    override fun TextUnit.toDp(): Dp = with(base) { toDp() } * zoom
    override fun Dp.toSp(): TextUnit = with(base) { (this@toSp / zoom).toSp() }
    override fun equals(other: Any?) = other is ZoomedTextDensity && other.base == base && other.zoom == zoom
    override fun hashCode() = 31 * base.hashCode() + zoom.hashCode()
}

/**
 * Two fingers pinch the text size ([onZoom] gets each step's factor, [onEnd] the end of the gesture). It looks at
 * touches before the list does and takes only those of two fingers, so scrolling, taps and swipes work as before.
 */
internal fun Modifier.pinchTextZoom(enabled: Boolean, onZoom: (factor: Float) -> Unit, onEnd: () -> Unit): Modifier =
    if (!enabled) this else pointerInput(Unit) {
        awaitEachGesture {
            var pinched = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) {
                    pinched = true
                    val factor = event.calculateZoom()
                    if (factor != 1f) onZoom(factor)
                }
                // The finger lifted last would otherwise scroll or tap.
                if (pinched) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            if (pinched) onEnd()
        }
    }
