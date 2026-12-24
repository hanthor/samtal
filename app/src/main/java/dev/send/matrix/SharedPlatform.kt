package dev.send.matrix

import android.graphics.Bitmap
import android.os.SystemClock
import android.text.format.DateUtils
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.element.android.call.api.audio.CallAudioDevice
import io.element.android.call.api.audio.CallAudioDeviceType
import io.element.android.call.api.rtc.MatrixRtcTileId
import io.element.android.call.api.rtc.MatrixRtcTileKind

// What the screens in shared/ need from Android; web/app has its own (shared/README.md).

/** A picture as the Matrix SDK's media loader hands it out. */
internal typealias Picture = Bitmap

internal fun Picture.shown(): ImageBitmap = asImageBitmap()

internal fun note(tag: String, message: String) {
    Log.i(tag, message)
}

/** When a conversation's last message came, for its row. */
internal fun listTimestamp(timestampMillis: Long): String = conversationTimestamp(AppText.context, timestampMillis)

/** The time of day alone. */
internal fun clockTime(timestampMillis: Long): String = DateUtils.formatDateTime(AppText.context, timestampMillis, DateUtils.FORMAT_SHOW_TIME)

/** Milliseconds on a clock that nobody sets, for measuring how long something has been on. */
internal fun sinceBoot(): Long = SystemClock.elapsedRealtime()

@Composable
internal fun OnBack(enabled: Boolean = true, onBack: () -> Unit) = BackHandler(enabled, onBack)

/** Calls are dark whatever the app is. */
@Composable
internal fun CallTheme(content: @Composable () -> Unit) = SendTheme(ThemeChoice.Dark, content = content)

internal typealias CallSound = CallAudioDevice
internal typealias CallSoundKind = CallAudioDeviceType
internal typealias CallTileId = MatrixRtcTileId
internal typealias CallTileKind = MatrixRtcTileKind
