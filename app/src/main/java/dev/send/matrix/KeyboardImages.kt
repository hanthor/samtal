package dev.send.matrix

import android.net.Uri
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat

/** What a keyboard may put into a message besides text. */
internal val KEYBOARD_IMAGE_TYPES = arrayOf("image/gif", "image/webp", "image/png", "image/jpeg")

/**
 * Lets the keyboard's own GIF and sticker search (Gboard's, for one) put pictures into the text field in [content].
 * [onImage] gets the picture and has to call `done` once it has read it: until then the keyboard lets Send read it.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun KeyboardImages(onImage: ((uri: Uri, done: () -> Unit) -> Unit)?, content: @Composable () -> Unit) {
    val receive by rememberUpdatedState(onImage)
    val interceptor = remember {
        PlatformTextInputInterceptor { request, next ->
            next.startInputMethod(PlatformTextInputMethodRequest { info -> withKeyboardImages(request.createInputConnection(info), info) { receive } })
        }
    }
    InterceptPlatformTextInput(interceptor, content)
}

/** Tells the keyboard which pictures are welcome, and hands over those it commits. */
@Suppress("DEPRECATION") // The replacement wants a View's own listener, which a Compose field doesn't have.
internal fun withKeyboardImages(
    connection: InputConnection,
    info: EditorInfo,
    receive: () -> ((uri: Uri, done: () -> Unit) -> Unit)?,
): InputConnection {
    if (receive() == null) return connection
    EditorInfoCompat.setContentMimeTypes(info, KEYBOARD_IMAGE_TYPES)
    return InputConnectionCompat.createWrapper(connection, info) { image, flags, _ ->
        val take = receive() ?: return@createWrapper false
        if (KEYBOARD_IMAGE_TYPES.none { image.description.hasMimeType(it) }) return@createWrapper false
        val granting = flags and InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION != 0
        if (granting && runCatching { image.requestPermission() }.isFailure) return@createWrapper false
        take(image.contentUri) { if (granting) runCatching { image.releasePermission() } }
        true
    }
}
