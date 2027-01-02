package dev.send.matrix

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first

// Messages-style contact avatars: saturated solid fills with a white glyph. Each fill is the darker Google tone
// of Messages' hue so the white initial keeps WCAG AA contrast (≥4.5:1, see docs/accessibility.md).
private val AvatarColors = listOf(
    Color(0xFF1967D2), Color(0xFF188038), Color(0xFFB06000), Color(0xFFD93025),
    Color(0xFF9334E6), Color(0xFF007B83), Color(0xFFB55400), Color(0xFFD01884),
)

internal fun avatarPalette(name: String): Pair<Color, Color> {
    val index = (name.hashCode().let { if (it == Int.MIN_VALUE) 0 else kotlin.math.abs(it) }) % AvatarColors.size
    return AvatarColors[index] to Color.White
}

/** Loads an avatar (`mxc://` URL) as a picture about [sizePx] square; the app provides the live session's loader. */
internal typealias AvatarLoader = suspend (url: String, sizePx: Int) -> Picture?

internal val LocalAvatarLoader = staticCompositionLocalOf<AvatarLoader?> { null }

/**
 * Decoded avatars by URL and size, so lists don't flash initials while scrolling. Bounded by pixels as well as
 * by count: a count alone let 96 full-size pictures (a server with no thumbnail of a bridge's user sends the
 * whole thing) hold gigabytes between them, in theory and an out-of-memory kill in practice. 12 MiB keeps all
 * 96 at list size (about 0.1 MB each) and still caps the big ones.
 */
private val AvatarBitmaps = ByteBoundedCache<ImageBitmap>(AVATAR_BYTES_KEPT, AVATARS_KEPT) { it.width.toLong() * it.height * 4 }
private const val AVATARS_KEPT = 96
private const val AVATAR_BYTES_KEPT = 12L * 1024 * 1024

/** Least recently shown first out, bounded by count and by [sizeOf] bytes; one value over the byte bound is not kept. */
internal class ByteBoundedCache<V>(private val maxBytes: Long, private val maxCount: Int, private val sizeOf: (V) -> Long) {
    private val entries = LinkedHashMap<String, V>()
    private var bytes = 0L

    /** How many are kept, and the bytes they add up to. */
    val size: Int get() = entries.size
    val bytesKept: Long get() = bytes

    fun get(key: String): V? {
        // Whoever was shown last goes last; the map hands out its keys in that order.
        val value = entries.remove(key) ?: return null
        entries[key] = value
        return value
    }

    /** The biggest of those whose key [matches], without counting it as shown. */
    fun biggest(matches: (String) -> Boolean): V? = entries.entries.filter { matches(it.key) }.maxByOrNull { sizeOf(it.value) }?.value

    fun put(key: String, value: V) {
        entries.remove(key)?.let { bytes -= sizeOf(it) }
        val cost = sizeOf(value)
        if (cost > maxBytes) return
        entries[key] = value
        bytes += cost
        while (entries.size > maxCount || bytes > maxBytes) {
            val eldest = entries.keys.first()
            bytes -= sizeOf(checkNotNull(entries.remove(eldest)))
        }
    }

    /** Drops everything kept (sign-out, memory pressure); the next show loads it again. */
    fun clear() {
        entries.clear()
        bytes = 0
    }
}

/** Drops every decoded avatar kept between screens (sign-out, memory pressure). */
internal fun forgetAvatarBitmaps() = AvatarBitmaps.clear()

@Composable
internal fun Avatar(name: String, size: Dp, url: String? = null, shape: Shape = CircleShape) {
    val loader = LocalAvatarLoader.current
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    val key = url?.let { "$it@$sizePx" }
    var image by remember(key) { mutableStateOf(key?.let { AvatarBitmaps.get(it) }) }
    // The same picture kept at another size stands in while this one loads: the list's circle is bigger than
    // the header's, and without it the picture moving into an opening room turns into an initial on the way.
    val standIn = remember(key) { if (image == null && url != null) AvatarBitmaps.biggest { it.substringBeforeLast('@') == url } else null }
    LaunchedEffect(key, loader) {
        if (key == null || url == null || loader == null || image != null) return@LaunchedEffect
        try {
            image = loader(url, sizePx)?.shown()?.also { AvatarBitmaps.put(key, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            note("Avatar", "Avatar $url unavailable: ${failure.message}")
        }
    }
    val bitmap = image ?: standIn
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size).clip(shape),
        )
        return
    }
    // Messages: saturated solid circle, white initial (person glyph when there is no name).
    val (bg, fg) = avatarPalette(name)
    Box(modifier = Modifier.size(size).background(bg, shape), contentAlignment = Alignment.Center) {
        // A number or symbols are no name: those get the person glyph, as in Messages.
        val initial = name.firstOrNull { it.isLetter() }?.uppercase()
        if (initial != null) {
            // Large avatars (details, profile) scale the initial with the circle.
            val style = when {
                size > 64.dp -> MaterialTheme.typography.titleLarge.copy(fontSize = (size.value * 0.42f).sp)
                // The mark of an account on a conversation's picture.
                size < 32.dp -> MaterialTheme.typography.titleLarge.copy(fontSize = (size.value * 0.55f).sp, lineHeight = size.value.sp)
                else -> MaterialTheme.typography.titleLarge
            }
            Text(text = initial, style = style, fontWeight = FontWeight.Medium, color = fg)
        } else {
            Icon(imageVector = Icons.Filled.Person, contentDescription = null, tint = fg, modifier = Modifier.size(size * 0.6f))
        }
    }
}
