package dev.send.matrix.calls

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import io.element.android.call.api.ElementCallController
import io.element.android.call.api.rtc.MatrixRtcDetailWindow
import io.element.android.call.api.rtc.MatrixRtcTileKind
import io.element.android.call.api.rtc.MatrixRtcVideoConstraints
import io.element.android.call.ui.video.CallVideoRenderer

/** [tile]'s live picture, asking the sender for no more pixels than it is drawn with. */
@Composable
internal fun CallVideo(controller: ElementCallController, tile: CallTile, frontCamera: Boolean, modifier: Modifier = Modifier, fill: Boolean = true) {
    val kind = tile.id.kind.videoStreamKind
    val member = tile.id.memberId
    val frames = remember(controller, member, kind) { controller.videoFrames(member, kind) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(controller, member, kind, size, tile.local) {
        if (tile.local || size.width == 0 || size.height == 0) return@LaunchedEffect
        controller.setVideoConstraints(member, kind, MatrixRtcVideoConstraints.live(size.width, size.height))
    }
    // Your own front camera shows as a mirror does; what you share, and everyone else, as it is.
    CallVideoRenderer(
        frames = frames,
        isMirrored = tile.local && frontCamera && tile.id.kind == MatrixRtcTileKind.PERSON,
        modifier = modifier.clipToBounds().onSizeChanged { size = it },
        fit = if (fill && !tile.screenShare) 0f else 1f,
    )
}

/** Tells the call which pictures are on screen: it subscribes to those and keeps their places steady. */
@Composable
internal fun CallTileReports(controller: ElementCallController, state: CallScreenState) {
    val shown = state.others.take(MAX_TILES).map { it.id }.toSet()
    LaunchedEffect(controller, shown) {
        controller.setRankingThreshold(MAX_TILES)
        controller.setDetailWindow(MatrixRtcDetailWindow.Everything)
        controller.setComposedTiles(shown)
        // Someone whose picture left the screen needn't send it.
        state.others.drop(MAX_TILES).filter { it.hasVideo }.forEach {
            controller.setVideoConstraints(it.id.memberId, it.id.kind.videoStreamKind, MatrixRtcVideoConstraints.Paused)
        }
    }
}

/** Pictures on screen at once; the rest are counted ("+3"). */
internal const val MAX_TILES = 12
