package dev.send.matrix

import androidx.compose.ui.graphics.Path
import androidx.graphics.shapes.Morph

/** Replaces [path] with the shape at [progress] of this morph. */
internal fun Morph.drawInto(path: Path, progress: Float) {
    path.rewind()
    var first = true
    forEachCubic(progress) {
        if (first) path.moveTo(it.anchor0X, it.anchor0Y)
        first = false
        path.cubicTo(it.control0X, it.control0Y, it.control1X, it.control1Y, it.anchor1X, it.anchor1Y)
    }
    path.close()
}
