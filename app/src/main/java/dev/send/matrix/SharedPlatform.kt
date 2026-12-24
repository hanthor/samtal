package dev.send.matrix

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

// What the screens in shared/ need from Android; web/app has its own (shared/README.md).

/** A picture as the Matrix SDK's media loader hands it out. */
internal typealias Picture = Bitmap

internal fun Picture.shown(): ImageBitmap = asImageBitmap()

internal fun note(tag: String, message: String) {
    Log.i(tag, message)
}

/** When a conversation's last message came, for its row. */
internal fun listTimestamp(timestampMillis: Long): String = conversationTimestamp(AppText.context, timestampMillis)
