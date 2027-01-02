package dev.send.matrix

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** How one conversation looks to this account. */
internal data class ChatLook(val theme: ChatTheme = ChatTheme.Default, val wallpaper: String? = null) {
    companion object {
        fun of(settings: ChatSettings) = ChatLook(ChatTheme.of(settings.theme), settings.wallpaper)
    }
}

/** What a photo's name in [ChatSettings.wallpaper] starts with. The photo itself stays on the device it was chosen on. */
internal const val PHOTO_WALLPAPER = "photo:"

private enum class Scene { Hills, Waves, Stars, Dots, Bands }

/** The wallpapers Send draws itself, so that they need no pictures and fit any screen. */
internal enum class ChatWallpaper(@StringRes private val labelRes: Int, private val top: Long, private val bottom: Long, private val shape: Long, private val scene: Scene) {
    Dawn(R.string.dawn, 0xFFFFC9A9, 0xFFFFE9D2, 0xFFE58F8A, Scene.Hills),
    Sunset(R.string.sunset, 0xFF5B3A7A, 0xFFF2905C, 0xFF3B2450, Scene.Hills),
    Mountains(R.string.mountains, 0xFF9CC9E8, 0xFFE6F1F4, 0xFF5B7F8C, Scene.Hills),
    Ocean(R.string.ocean, 0xFF7FD0D8, 0xFF1F6F93, 0xFFBDEBEA, Scene.Waves),
    Forest(R.string.forest, 0xFFCFE3B6, 0xFF6E9C6B, 0xFF2F5D43, Scene.Waves),
    Night(R.string.night, 0xFF0C1230, 0xFF31386B, 0xFFFFFFFF, Scene.Stars),
    Confetti(R.string.confetti, 0xFFFFF3D6, 0xFFFFE0E6, 0xFFE76F7A, Scene.Dots),
    Lilac(R.string.lilac, 0xFFE6DBFF, 0xFFC9D6FF, 0xFFA28BE0, Scene.Bands),
    Slate(R.string.slate, 0xFF566069, 0xFF2C3339, 0xFF7C8892, Scene.Bands),
    ;
    val label: String get() = str(labelRes)

    fun draw(scope: DrawScope) = with(scope) {
        drawRect(Brush.verticalGradient(listOf(Color(top), Color(bottom))))
        val color = Color(shape)
        when (scene) {
            Scene.Hills, Scene.Waves -> repeat(3) { layer ->
                val steep = if (scene == Scene.Hills) 0.10f else 0.03f
                val turns = if (scene == Scene.Hills) 1.1f + layer * 0.5f else 2.5f + layer
                val base = size.height * (0.58f + 0.14f * layer)
                val path = Path().apply {
                    moveTo(0f, size.height)
                    for (step in 0..48) {
                        val x = step / 48f
                        lineTo(x * size.width, base + size.height * steep * sin((x * turns + layer * 0.37f) * 2 * PI).toFloat())
                    }
                    lineTo(size.width, size.height)
                    close()
                }
                drawPath(path, color.copy(alpha = 0.28f + 0.18f * layer))
            }
            Scene.Stars, Scene.Dots -> {
                // The same places each time, or they would jump about.
                val random = Random(7)
                repeat(if (scene == Scene.Stars) 90 else 60) {
                    val radius = size.minDimension * (if (scene == Scene.Stars) 0.002f + 0.004f * random.nextFloat() else 0.008f + 0.012f * random.nextFloat())
                    drawCircle(color.copy(alpha = 0.3f + 0.5f * random.nextFloat()), radius, Offset(random.nextFloat() * size.width, random.nextFloat() * size.height))
                }
            }
            Scene.Bands -> repeat(5) { band ->
                val y = size.height * (0.1f + 0.22f * band)
                val path = Path().apply {
                    moveTo(0f, y)
                    lineTo(size.width, y - size.width * 0.35f)
                    lineTo(size.width, y - size.width * 0.35f + size.height * 0.09f)
                    lineTo(0f, y + size.height * 0.09f)
                    close()
                }
                drawPath(path, color.copy(alpha = 0.18f + 0.05f * band))
            }
        }
    }

    companion object {
        fun of(name: String?): ChatWallpaper? = entries.firstOrNull { it.name == name }
    }
}

/** The photos chosen as wallpapers, in this account's own folder on this device. */
internal class WallpaperPhotos(private val context: android.content.Context) {
    private val dir get() = context.filesDir.resolve(WALLPAPER_DIR)

    /** The file of a wallpaper [name]; null when it isn't a photo, or one that is on another device. */
    fun file(name: String?): File? {
        val id = name?.takeIf { it.startsWith(PHOTO_WALLPAPER) }?.removePrefix(PHOTO_WALLPAPER)?.takeIf { value -> value.isNotEmpty() && value.all { it.isLetterOrDigit() || it == '-' } } ?: return null
        return dir.resolve("$id.jpg").takeIf { it.isFile }
    }

    /** Keeps a copy of [uri], no larger than a screen needs and without what the camera noted in it; returns its name. */
    suspend fun keep(uri: Uri): String = withContext(Dispatchers.IO) {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = MAX_WALLPAPER_PX.toFloat() / maxOf(info.size.width, info.size.height)
            if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
        }
        val id = UUID.randomUUID().toString()
        dir.mkdirs()
        dir.resolve("$id.jpg").outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        PHOTO_WALLPAPER + id
    }

    /** The kept decode of [name], if there is one, so a reopened conversation shows it at once. */
    fun cached(name: String?): ImageBitmap? = key(name)?.let { WallpaperBitmaps.get(it) }

    private fun key(name: String?): String? {
        val file = file(name) ?: return null
        val metrics = context.resources.displayMetrics
        return "${file.absolutePath}|${file.lastModified()}|${metrics.widthPixels}x${metrics.heightPixels}"
    }

    /**
     * The photo [name] decoded for the backdrop, kept in [WallpaperBitmaps] so reopening a
     * conversation does not decode it again, and at no more pixels than the display has
     * ([wallpaperDecodeSize]). Null when it isn't a photo here, or won't decode.
     */
    fun decoded(name: String?): ImageBitmap? {
        val file = file(name) ?: return null
        val metrics = context.resources.displayMetrics
        val key = key(name) ?: return null
        WallpaperBitmaps.get(key)?.let { return it }
        val bitmap = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val (width, height) = wallpaperDecodeSize(info.size.width, info.size.height, metrics.widthPixels, metrics.heightPixels)
                if (width != info.size.width || height != info.size.height) decoder.setTargetSize(width, height)
            }.asImageBitmap()
        }.getOrNull() ?: return null
        WallpaperBitmaps.put(key, bitmap)
        return bitmap
    }

    /** Deletes the photos that no conversation uses any more. */
    suspend fun keepOnly(names: Collection<String>) = withContext(Dispatchers.IO) {
        val wanted = names.map { it.removePrefix(PHOTO_WALLPAPER) + ".jpg" }.toSet()
        dir.listFiles().orEmpty().filter { it.name !in wanted }.forEach { it.delete() }
    }
}

internal const val WALLPAPER_DIR = "wallpapers"
private const val MAX_WALLPAPER_PX = 2400

/** Draws wallpaper [name] over the whole of its place, softened towards the page's colour so that the times and names on it can be read. */
@Composable
internal fun WallpaperBackdrop(name: String?, photos: WallpaperPhotos?, modifier: Modifier = Modifier, softened: Boolean = true) {
    val drawn = ChatWallpaper.of(name)
    val photo by produceState<ImageBitmap?>(photos?.cached(name), name) {
        value = photos?.let { withContext(Dispatchers.IO) { it.decoded(name) } }
    }
    val shown = photo
    if (drawn == null && shown == null) return
    Box(modifier.testTag(WALLPAPER_TAG)) {
        if (drawn != null) Canvas(Modifier.fillMaxSize()) { drawn.draw(this) }
        else if (shown != null) Image(shown, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        if (softened) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)))
    }
}

internal const val WALLPAPER_TAG = "wallpaper"
internal const val CHAT_THEME_PAGE_TAG = "chatThemePage"

/** Messages' Chat theme page: a small conversation shows the choice, which counts once Apply is tapped. */
@Composable
internal fun ChatThemeScreen(
    current: ChatLook,
    photos: WallpaperPhotos?,
    onApply: (ChatLook) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val leaving = rememberPredictiveBack(onBack = onBack)
    var look by remember { mutableStateOf(current) }
    var problem by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    // Everything here is drawn over the app's own palette, not over the theme now in use.
    val base = sendColors(dark = colors.surface.luminance() < 0.5f)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && photos != null) scope.launch {
            try {
                look = look.copy(wallpaper = photos.keep(uri))
                problem = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("Send", "The wallpaper could not be read", failure)
                problem = str(R.string.this_photo_could_not_be_used)
            }
        }
    }
    Scaffold(
        modifier = Modifier.predictiveBack(leaving).testTag(CHAT_THEME_PAGE_TAG),
        containerColor = colors.surfaceContainer,
        topBar = {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back)) }
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text(str(R.string.chat_theme), style = MaterialTheme.typography.titleLarge)
                    Text(str(R.string.only_you_will_see_these_changes), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                Button(onClick = { onApply(look) }, enabled = look != current) { Text(str(R.string.apply)) }
            }
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState())) {
            MaterialTheme(colorScheme = look.theme.over(base)) {
                LookPreview(look, photos, Modifier.align(Alignment.CenterHorizontally).padding(vertical = 16.dp))
            }
            FilledTonalButton(onClick = { look = ChatLook() }, enabled = look != ChatLook(), modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Icon(Icons.Filled.RestartAlt, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(str(R.string.reset_to_default), Modifier.padding(start = 8.dp))
            }
            Surface(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), color = colors.surfaceContainerLowest,
            ) {
                Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
                    Text(str(R.string.colors), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 20.dp, top = 24.dp, bottom = 12.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChatTheme.entries.forEach { theme -> ColorSwatch(theme.label, theme.over(base), theme == look.theme) { look = look.copy(theme = theme) } }
                    }
                    Text(str(R.string.wallpapers), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 20.dp, top = 24.dp, bottom = 12.dp))
                    if (photos != null) Button(
                        onClick = {
                            try {
                                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            } catch (_: android.content.ActivityNotFoundException) {
                                problem = str(R.string.no_photo_picker_is_available)
                            }
                        },
                        modifier = Modifier.align(Alignment.CenterHorizontally).height(48.dp),
                    ) {
                        Icon(Icons.Outlined.PhotoLibrary, contentDescription = null)
                        Text(str(R.string.choose_a_photo), Modifier.padding(start = 12.dp))
                    }
                    Text(
                        problem.ifEmpty { str(R.string.a_photo_you_choose_stays_on_this) },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (problem.isEmpty()) colors.onSurfaceVariant else colors.error,
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp, bottom = 4.dp),
                    )
                    ChatWallpaper.entries.chunked(3).forEach { row ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            row.forEach { wallpaper ->
                                val chosen = look.wallpaper == wallpaper.name
                                Column(
                                    Modifier.weight(1f).clip(RoundedCornerShape(24.dp))
                                        .selectable(selected = chosen, role = Role.RadioButton) { look = look.copy(wallpaper = wallpaper.name.takeUnless { chosen }) },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Canvas(
                                        Modifier.fillMaxWidth().aspectRatio(1f)
                                            .then(if (chosen) Modifier.border(3.dp, colors.primary, RoundedCornerShape(24.dp)).padding(6.dp) else Modifier)
                                            .clip(RoundedCornerShape(if (chosen) 18.dp else 24.dp)),
                                    ) { wallpaper.draw(this) }
                                    Text(wallpaper.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A tiny conversation in the chosen look. */
@Composable
private fun LookPreview(look: ChatLook, photos: WallpaperPhotos?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.width(240.dp).height(280.dp).semantics { contentDescription = str(R.string.preview, look.theme.label) + (ChatWallpaper.of(look.wallpaper)?.let { ", ${it.label}" } ?: "") },
        shape = RoundedCornerShape(24.dp), color = colors.surface, shadowElevation = 2.dp,
    ) {
        Box {
            WallpaperBackdrop(look.wallpaper, photos, Modifier.fillMaxSize())
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
                PreviewBubble(str(R.string.picnic_on_sunday), colors.surfaceContainerHighest, colors.onSurface, Modifier.align(Alignment.Start))
                PreviewBubble(str(R.string.ill_bring_the_cake), colors.primaryContainer, colors.onPrimaryContainer, Modifier.align(Alignment.End))
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.weight(1f).height(36.dp).background(colors.surfaceContainer, CircleShape))
                    Box(Modifier.size(36.dp).background(colors.tertiaryContainer, CircleShape))
                }
            }
        }
    }
}

@Composable
private fun PreviewBubble(text: String, container: Color, content: Color, modifier: Modifier) =
    Text(text, color = content, style = MaterialTheme.typography.bodyMedium, modifier = modifier.widthIn(max = 180.dp).background(container, RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 8.dp))

/** Messages' swatch: the main colour above, the two light ones below; the chosen one squared off inside a ring. */
@Composable
private fun ColorSwatch(label: String, palette: ColorScheme, selected: Boolean, onClick: () -> Unit) {
    val shape = if (selected) RoundedCornerShape(16.dp) else CircleShape
    Box(
        Modifier.size(56.dp).clip(shape).selectable(selected = selected, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = label }
            .then(if (selected) Modifier.border(3.dp, palette.primary, shape) else Modifier).padding(8.dp),
    ) {
        Canvas(Modifier.fillMaxSize().clip(if (selected) RoundedCornerShape(10.dp) else CircleShape)) {
            val half = size / 2f
            drawRect(palette.primary, size = size.copy(height = half.height))
            drawRect(palette.primaryContainer, topLeft = Offset(0f, half.height), size = half)
            drawRect(palette.tertiaryContainer, topLeft = Offset(half.width, half.height), size = half)
        }
    }
}
