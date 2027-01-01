package dev.send.matrix

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One step of editing a photo. Places are fractions of the photo as it was at that step, so any size can replay them. */
internal sealed interface PhotoEdit {
    /** A quarter turn clockwise. */
    data object Rotate : PhotoEdit
    data class Crop(val area: Rect) : PhotoEdit
    /** A line; [width] is a fraction of the photo's shorter side. */
    data class Line(val points: List<Offset>, val color: Color, val width: Float = PEN_WIDTH) : PhotoEdit
}

private const val PEN_WIDTH = 0.012f
/** Long side of what the editor shows, and of what it saves. */
private const val PREVIEW_PX = 1600
private const val SAVE_PX = 4096
/** Long side of a photo optimized for chat. */
internal const val CHAT_PHOTO_PX = 2048
private const val CHAT_PHOTO_QUALITY = 85
private const val MIN_CROP = 0.1f

/** Photos the editor can open; a GIF would lose its animation. */
internal fun canEditPhoto(mimeType: String): Boolean = mimeType in setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif")

/** Reads a photo the right way up, scaled down so that its long side is at most [maxPx]. */
internal fun decodePhoto(file: File, maxPx: Int): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    val scale = maxPx.toFloat() / maxOf(info.size.width, info.size.height)
    if (scale < 1f) decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
}

/** [source] with [edits] made to it, in order. [source] itself stays as it is. */
internal fun applyEdits(source: Bitmap, edits: List<PhotoEdit>): Bitmap {
    var photo = source
    var index = 0
    while (index < edits.size) {
        when (val edit = edits[index]) {
            PhotoEdit.Rotate -> {
                photo = Bitmap.createBitmap(photo, 0, 0, photo.width, photo.height, Matrix().apply { postRotate(90f) }, true)
                index += 1
            }
            is PhotoEdit.Crop -> {
                val left = (edit.area.left * photo.width).roundToInt().coerceIn(0, photo.width - 1)
                val top = (edit.area.top * photo.height).roundToInt().coerceIn(0, photo.height - 1)
                val width = (edit.area.width * photo.width).roundToInt().coerceIn(1, photo.width - left)
                val height = (edit.area.height * photo.height).roundToInt().coerceIn(1, photo.height - top)
                photo = Bitmap.createBitmap(photo, left, top, width, height)
                index += 1
            }
            is PhotoEdit.Line -> {
                // One copy of the whole photo for the run of lines, drawn on in turn, not a fresh
                // full-size copy (tens of megabytes at save size) for every line.
                val copy = photo.copy(Bitmap.Config.ARGB_8888, true)
                val canvas = Canvas(copy)
                while (index < edits.size && edits[index] is PhotoEdit.Line) {
                    drawLine(canvas, edits[index] as PhotoEdit.Line, copy.width, copy.height)
                    index += 1
                }
                photo = copy
            }
        }
    }
    return photo
}

private fun drawLine(canvas: Canvas, line: PhotoEdit.Line, width: Int, height: Int) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = line.color.toArgb()
        style = Paint.Style.STROKE
        strokeWidth = line.width * minOf(width, height)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    val path = Path()
    line.points.forEachIndexed { index, point ->
        val x = point.x * width
        val y = point.y * height
        if (index == 0) path.moveTo(x, y)
        // A tap is a dot: a line to where it already is draws its round end.
        if (index > 0 || line.points.size == 1) path.lineTo(x, y)
    }
    canvas.drawPath(path, paint)
}

/** Saves [original] with [edits] as a new JPEG in [dir]. */
internal fun saveEdited(original: SharedFile, edits: List<PhotoEdit>, dir: File): SharedFile {
    val edited = applyEdits(decodePhoto(original.file, SAVE_PX), edits)
    dir.mkdirs()
    val name = original.name.substringBeforeLast('.') + ".jpg"
    val file = File(dir, name)
    file.outputStream().use { check(edited.compress(Bitmap.CompressFormat.JPEG, 95, it)) { str(R.string.the_photo_could_not_be_saved) } }
    return SharedFile(file, name, "image/jpeg")
}

/**
 * A camera photo made smaller for chat, written into [dir]: at most [CHAT_PHOTO_PX] on its long side and without
 * the details cameras store in the file, such as where it was taken. Null when [photo] isn't a camera photo, can't
 * be read, or is smaller already.
 */
internal fun optimizedPhoto(photo: File, mimeType: String, dir: File): File? {
    if (mimeType !in setOf("image/jpeg", "image/heic", "image/heif")) return null
    return try {
        val bitmap = decodePhoto(photo, CHAT_PHOTO_PX)
        dir.mkdirs()
        val file = File(dir, photo.name.substringBeforeLast('.') + ".jpg")
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, CHAT_PHOTO_QUALITY, it)) }
        bitmap.recycle()
        file.takeIf { it.length() < photo.length() || hasLocation(photo) } ?: null.also { file.delete() }
    } catch (failure: Exception) {
        android.util.Log.w("Send", "The photo is sent as it is", failure)
        null
    }
}

private fun hasLocation(photo: File): Boolean = runCatching { android.media.ExifInterface(photo).getAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE) != null }.getOrDefault(false)

/** The new crop area after dragging [area] by [by]: from the corner nearest to [grab], or all of it from inside. */
internal fun dragCrop(area: Rect, grab: Offset, by: Offset, reach: Offset): Rect {
    fun near(corner: Offset) = kotlin.math.abs(grab.x - corner.x) <= reach.x && kotlin.math.abs(grab.y - corner.y) <= reach.y
    fun left() = (area.left + by.x).coerceIn(0f, area.right - MIN_CROP)
    fun right() = (area.right + by.x).coerceIn(area.left + MIN_CROP, 1f)
    fun top() = (area.top + by.y).coerceIn(0f, area.bottom - MIN_CROP)
    fun bottom() = (area.bottom + by.y).coerceIn(area.top + MIN_CROP, 1f)
    return when {
        near(area.topLeft) -> Rect(left(), top(), area.right, area.bottom)
        near(area.topRight) -> Rect(area.left, top(), right(), area.bottom)
        near(area.bottomLeft) -> Rect(left(), area.top, area.right, bottom())
        near(area.bottomRight) -> Rect(area.left, area.top, right(), bottom())
        else -> area.translate(by.x.coerceIn(-area.left, 1f - area.right), by.y.coerceIn(-area.top, 1f - area.bottom))
    }
}

private val PEN_COLORS = listOf(R.string.white to Color.White, R.string.black to Color.Black, R.string.red to Color(0xFFEA4335), R.string.yellow to Color(0xFFFBBC04), R.string.green to Color(0xFF34A853), R.string.blue to Color(0xFF4285F4))
internal const val PHOTO_CANVAS_TAG = "photo-canvas"

private enum class PhotoTool { Draw, Crop }

/** What the editor shows: the photo with the first [baked] edits made; lines after those are drawn over it. */
private class PhotoPreview(val photo: Bitmap, val baked: List<PhotoEdit>)

/**
 * Edits a photo waiting in the composer: crop, turn and draw on it. [onDone] gets the new file, written into a new
 * directory from [newDir]; the photo in the phone's gallery stays as it is.
 */
@Composable
internal fun PhotoEditor(photo: SharedFile, newDir: () -> File, onDone: (SharedFile) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf<Bitmap?>(null) }
    var preview by remember { mutableStateOf<PhotoPreview?>(null) }
    var edits by remember { mutableStateOf<List<PhotoEdit>>(emptyList()) }
    var tool by remember { mutableStateOf<PhotoTool?>(PhotoTool.Draw) }
    var pen by remember { mutableStateOf(PEN_COLORS[2].second) }
    var line by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var crop by remember { mutableStateOf(Rect(0f, 0f, 1f, 1f)) }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    // Turning and cropping change the photo; lines after the last of them are cheap to draw on top.
    val shape = edits.take(edits.indexOfLast { it !is PhotoEdit.Line } + 1)
    LaunchedEffect(shape) {
        try {
            val opened = source ?: withContext(Dispatchers.IO) { decodePhoto(photo.file, PREVIEW_PX) }.also { source = it }
            preview = PhotoPreview(withContext(Dispatchers.Default) { applyEdits(opened, shape) }, shape)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("Send", "The photo can't be opened for editing", failure)
            problem = str(R.string.this_photo_cant_be_edited)
        }
    }
    fun withCrop(): List<PhotoEdit> = if (tool == PhotoTool.Crop && crop != Rect(0f, 0f, 1f, 1f)) edits + PhotoEdit.Crop(crop) else edits
    fun choose(next: PhotoTool?) {
        edits = withCrop()
        crop = Rect(0f, 0f, 1f, 1f)
        tool = next
    }
    fun save() {
        val all = withCrop()
        if (all.isEmpty()) return onDismiss()
        saving = true
        scope.launch {
            try {
                onDone(withContext(Dispatchers.IO) { saveEdited(photo, all, newDir()) })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                problem = failure.message ?: str(R.string.the_photo_could_not_be_saved)
                saving = false
            }
        }
    }
    Dialog(onDismissRequest = { if (!saving) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val buttons = IconButtonDefaults.iconButtonColors(contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = 0.38f))
        val toggles = IconButtonDefaults.iconToggleButtonColors(contentColor = Color.White, checkedContainerColor = Color.White, checkedContentColor = Color.Black)
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onDismiss, enabled = !saving, colors = buttons) { Icon(Icons.Filled.Close, contentDescription = str(R.string.discard_changes)) }
                Text(problem.ifEmpty { str(R.string.edit_photo) }, color = Color.White, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = 4.dp))
                IconButton(
                    onClick = {
                        if (withCrop() != edits) crop = Rect(0f, 0f, 1f, 1f) else edits = edits.dropLast(1)
                    },
                    enabled = !saving && withCrop().isNotEmpty(),
                    colors = buttons,
                ) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = str(R.string.undo)) }
                TextButton(::save, enabled = !saving && preview != null, colors = ButtonDefaults.textButtonColors(contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = 0.38f))) { Text(str(R.string.done)) }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                val shown = preview
                if (shown == null) {
                    if (problem.isEmpty()) LoadingShapes(color = Color.White)
                } else {
                    val image = remember(shown) { shown.photo.asImageBitmap() }
                    var box by remember { mutableStateOf(IntSize.Zero) }
                    Canvas(
                        Modifier.fillMaxSize().onSizeChanged { box = it }.testTag(PHOTO_CANVAS_TAG)
                            .semantics { contentDescription = str(R.string.photo_being_edited) }
                            .pointerInput(tool, pen, shown, saving) {
                                if (tool == null || saving) return@pointerInput
                                val place = photoPlace(Size(size.width.toFloat(), size.height.toFloat()), shown.photo)
                                fun within(at: Offset) = Offset((at.x - place.left) / place.width, (at.y - place.top) / place.height)
                                var grab = Offset.Zero
                                var begun = crop
                                var moved = Offset.Zero
                                detectDragGestures(
                                    onDragStart = { at ->
                                        grab = within(at)
                                        begun = crop
                                        moved = Offset.Zero
                                        if (tool == PhotoTool.Draw) line = listOf(grab)
                                    },
                                    onDragEnd = {
                                        if (tool == PhotoTool.Draw && line.isNotEmpty()) edits = edits + PhotoEdit.Line(line, pen)
                                        line = emptyList()
                                    },
                                    onDragCancel = { line = emptyList() },
                                ) { change, by ->
                                    change.consume()
                                    if (tool == PhotoTool.Draw) line = line + within(change.position)
                                    else {
                                        moved += Offset(by.x / place.width, by.y / place.height)
                                        crop = dragCrop(begun, grab, moved, Offset(32.dp.toPx() / place.width, 32.dp.toPx() / place.height))
                                    }
                                }
                            },
                    ) {
                        val place = photoPlace(size, shown.photo)
                        drawImage(
                            image,
                            dstOffset = IntOffset(place.left.roundToInt(), place.top.roundToInt()),
                            dstSize = IntSize(place.width.roundToInt(), place.height.roundToInt()),
                        )
                        // While a turn or crop is still being worked out, the photo before it shows without newer lines.
                        val lines = if (edits.size >= shown.baked.size) edits.drop(shown.baked.size).takeWhile { it is PhotoEdit.Line }.filterIsInstance<PhotoEdit.Line>() else emptyList()
                        lines.forEach { drawPen(it, place) }
                        if (line.isNotEmpty()) drawPen(PhotoEdit.Line(line, pen), place)
                        if (tool == PhotoTool.Crop) drawCrop(crop, place)
                    }
                }
            }
            if (tool == PhotoTool.Draw) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    PEN_COLORS.forEach { (nameRes, color) ->
                        val name = str(nameRes)
                        Box(
                            Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.RadioButton) { pen = color }
                                .semantics { contentDescription = str(R.string.pen, name); selected = pen == color },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(if (pen == color) 32.dp else 24.dp).background(color, CircleShape).border(2.dp, Color.White, CircleShape))
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally)) {
                IconToggleButton(tool == PhotoTool.Draw, { choose(if (it) PhotoTool.Draw else null) }, enabled = !saving, colors = toggles) { Icon(Icons.Outlined.Draw, contentDescription = str(R.string.draw)) }
                IconToggleButton(tool == PhotoTool.Crop, { choose(if (it) PhotoTool.Crop else null) }, enabled = !saving, colors = toggles) { Icon(Icons.Outlined.Crop, contentDescription = str(R.string.crop)) }
                IconButton({ choose(tool); edits = edits + PhotoEdit.Rotate }, enabled = !saving, colors = buttons) { Icon(Icons.Outlined.RotateRight, contentDescription = str(R.string.rotate)) }
            }
        }
    }
}

/** Where [photo] shows in [box]: as large as fits, centred. */
private fun photoPlace(box: Size, photo: Bitmap): Rect {
    val scale = minOf(box.width / photo.width, box.height / photo.height)
    val size = Size(photo.width * scale, photo.height * scale)
    return Rect(Offset((box.width - size.width) / 2, (box.height - size.height) / 2), size)
}

private fun DrawScope.drawPen(line: PhotoEdit.Line, place: Rect) {
    val path = androidx.compose.ui.graphics.Path()
    line.points.forEachIndexed { index, point ->
        val x = place.left + point.x * place.width
        val y = place.top + point.y * place.height
        if (index == 0) path.moveTo(x, y)
        if (index > 0 || line.points.size == 1) path.lineTo(x, y)
    }
    drawPath(path, line.color, style = Stroke(line.width * minOf(place.width, place.height), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.drawCrop(crop: Rect, place: Rect) {
    val area = Rect(place.left + crop.left * place.width, place.top + crop.top * place.height, place.left + crop.right * place.width, place.top + crop.bottom * place.height)
    val shade = Color.Black.copy(alpha = 0.6f)
    drawRect(shade, place.topLeft, Size(place.width, area.top - place.top))
    drawRect(shade, Offset(place.left, area.bottom), Size(place.width, place.bottom - area.bottom))
    drawRect(shade, Offset(place.left, area.top), Size(area.left - place.left, area.height))
    drawRect(shade, Offset(area.right, area.top), Size(place.right - area.right, area.height))
    drawRect(Color.White, area.topLeft, area.size, style = Stroke(2.dp.toPx()))
    listOf(area.topLeft, area.topRight, area.bottomLeft, area.bottomRight).forEach { drawCircle(Color.White, 8.dp.toPx(), it) }
}
