package dev.send.matrix

import android.app.Activity
import android.content.ContentResolver
import android.content.ContextWrapper
import android.net.Uri
import android.view.KeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** Puts [text] where the cursor is, in place of what is selected. */
internal fun TextFieldValue.typed(text: String): TextFieldValue =
    TextFieldValue(this.text.replaceRange(selection.min, selection.max, text), TextRange(selection.min + text.length))

/** Deletes what is selected, or the character before the cursor, however many code points it is made of. */
internal fun TextFieldValue.backspaced(): TextFieldValue {
    if (!selection.collapsed) return typed("")
    val before = dropLastGrapheme(text.substring(0, selection.min))
    return TextFieldValue(before + text.substring(selection.min), TextRange(before.length))
}

/**
 * Whether [event] is Enter on a keyboard with keys, which sends; with Shift it starts a new line. Keyboards on the
 * screen have a button of their own for either.
 */
internal fun sendsMessage(event: KeyEvent): Boolean =
    (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
        !event.isShiftPressed && event.flags and KeyEvent.FLAG_SOFT_KEYBOARD == 0 && event.device?.isVirtual != true

/** What another app let go of over a conversation. [refused] counts what Send doesn't take. */
internal data class Dropped(val text: String?, val files: List<Uri>, val refused: Int)

/** Sorts what was dropped. As with shares, `file:` addresses and Send's own files are refused, so none can be picked up unseen. */
internal fun dropped(clip: android.content.ClipData?, ownPackage: String): Dropped {
    val items = clip?.let { data -> List(data.itemCount) { data.getItemAt(it) } }.orEmpty()
    val uris = items.mapNotNull { it.uri }
    val files = uris.filter { it.scheme == ContentResolver.SCHEME_CONTENT && it.authority?.startsWith(ownPackage) == false }
    val text = items.filter { it.uri == null }.mapNotNull { it.text?.toString()?.ifBlank { null } }.joinToString("\n").ifEmpty { null }
    return Dropped(text, files, uris.size - files.size)
}

/**
 * Takes text, photos and files dragged here from another app in split screen; the conversation is tinted while they are
 * held over it. [onDrop] gets them and has to call `done` once it has read the files: until then Send may read them.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.takesDrops(enabled: Boolean, onDrop: (dropped: Dropped, done: () -> Unit) -> Unit): Modifier {
    val context = LocalContext.current
    val activity = remember(context) { generateSequence(context) { (it as? ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? Activity } }
    val take by rememberUpdatedState(onDrop)
    val taking by rememberUpdatedState(enabled)
    var over by remember { mutableStateOf(false) }
    val target = remember(activity) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { over = true }
            override fun onExited(event: DragAndDropEvent) { over = false }
            override fun onEnded(event: DragAndDropEvent) { over = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                over = false
                if (activity == null) return false
                val drag = event.toAndroidDragEvent()
                val what = dropped(drag.clipData, activity.packageName)
                if (what.text == null && what.files.isEmpty() && what.refused == 0) return false
                val permissions = if (what.files.isEmpty()) null else activity.requestDragAndDropPermissions(drag)
                take(what) { permissions?.release() }
                return true
            }
        }
    }
    val tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
    return dragAndDropTarget(shouldStartDragAndDrop = { taking }, target = target).drawWithContent {
        drawContent()
        if (over) drawRect(tint)
    }
}
