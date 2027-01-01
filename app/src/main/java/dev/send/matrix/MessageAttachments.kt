package dev.send.matrix

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.util.LruCache
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material.icons.outlined.Download
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Image as ImageIcon
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Loads decrypted media for an attachment source (SDK JSON) into a local file. */
typealias MediaLoader = suspend (sourceJson: String, filename: String) -> File

/**
 * Loads a picture at preview size where that is cheaper than the original (see `mediaPreviewFile`), of the
 * account whose screens these are; null where there is none, and the original is loaded as before.
 */
internal val LocalMediaPreviewLoader = androidx.compose.runtime.staticCompositionLocalOf<MediaLoader?> { null }

/** [LocalMediaPreviewLoader] at the size actually shown: a grid cell asks for 256px, not a bubble's 720. */
internal typealias MediaThumbnailLoader = suspend (sourceJson: String, filename: String, targetPx: Int) -> File

internal val LocalMediaThumbnailLoader = androidx.compose.runtime.staticCompositionLocalOf<MediaThumbnailLoader?> { null }

/** Below this the original is fetched for the preview, so opening the picture reuses it. */
private const val PREVIEW_ORIGINAL_BYTES = 200_000L

/** Below this a sticker's original is fetched: a 256px thumbnail of a smaller sticker saves little. */
private const val STICKER_PREVIEW_ORIGINAL_BYTES = 32_768L

/**
 * Whether a picture's preview may come from a server thumbnail instead of the original: a still photo or
 * sticker with no thumbnail of its own, big enough (or of unknown size) for the saving to matter. The
 * sticker grid downloaded every pack original whole — 400KB-1.5MB PNGs and GIFs for 85dp cells, 16 cells
 * 6.4MB where 256px thumbnails are ~0.56MB (11-38x) — and scrolling a big pack filled the media cache
 * with originals nobody opened. Animated pictures play from the original, so a still thumbnail would be
 * a second download beside it (a still WebP sticker reaches here only when the pack says it is still, or
 * as a static tile); videos, audio and files are previewed as before. A sticker's transparency is
 * guarded where the thumbnail lands ([thumbnailFlattensAlpha]): a server that flattens it to JPEG is
 * refused and the original fetched, so the saving never costs the alpha.
 */
internal fun useServerThumbnail(attachment: MatrixAttachment): Boolean {
    val sticker = attachment.kind == AttachmentKind.Sticker
    if (!sticker && attachment.kind != AttachmentKind.Image) return false
    val mimetype = attachment.mimetype?.lowercase()
    if (mimetype in setOf("image/gif", "image/apng")) return false
    // A WebP photo may be animated and plays from the original; a sticker's stillness is known or static.
    if (mimetype == "image/webp" && !sticker) return false
    if (attachment.thumbnailSourceJson != null) return false
    val floor = if (sticker) STICKER_PREVIEW_ORIGINAL_BYTES else PREVIEW_ORIGINAL_BYTES
    return attachment.sizeBytes == null || attachment.sizeBytes > floor
}

/**
 * Whether a server thumbnail's [header] shows the alpha was flattened: JPEG has no alpha channel, so a
 * JPEG thumbnail of a PNG/WebP source may have painted its transparency onto a solid background (older
 * Synapse did exactly this to WebP). Such a thumbnail is refused for stickers and the original fetched;
 * a PNG thumbnail keeps the alpha, and a JPEG source had none to lose.
 */
internal fun thumbnailFlattensAlpha(mimetype: String?, header: ByteArray): Boolean =
    mimetype?.lowercase() in setOf("image/png", "image/webp") &&
        header.size >= 3 && header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() && header[2] == 0xFF.toByte()

/** [thumbnailFlattensAlpha] of [file] itself; an unreadable file is left to fail decoding as before. */
internal fun thumbnailFlattensAlpha(mimetype: String?, file: File): Boolean = runCatching {
    file.inputStream().use { thumbnailFlattensAlpha(mimetype, it.readNBytes(3)) }
}.getOrDefault(false)

/** Longest side of a sticker in the timeline (Messages: roughly a third of the width). */
internal val STICKER_DP = 150.dp

/** Longest side of a picture preview in a bubble (240 dp wide, so 720 px on a 3x screen). */
internal const val BUBBLE_PREVIEW_PX = 720

/**
 * Longest side of a picture in the GIF/sticker grid: a cell is about 85 dp, so 256 px on a 3x screen.
 * Decoding a pack GIF at bubble size instead kept (720/256)² ≈ 8x the pixels per cell, times the
 * sixteen or so cells on screen, all of them animating.
 */
internal const val GRID_PREVIEW_PX = 256

/** Longest side of a shared-photo tile: a ~100 dp square crop, so the short side still fills it. */
private const val TILE_PREVIEW_PX = 512

/** Longest side of a sticker in the timeline ([STICKER_DP] is 150 dp, so 450 px on a 3x screen). */
private const val STICKER_PREVIEW_PX = 512

/** Decoded thumbnails, keyed by media source JSON and the size decoded at, bounded by bitmap bytes. */
internal object MediaBitmapCache : LruCache<String, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
}

/**
 * The preview of [attachment] already decoded for its bubble (or, failing that, its shared-photo
 * tile), for the full-screen viewer to show while the original loads: the tapped bubble's 720 px
 * bitmap is in memory, so opening the viewer need not be a black spinner for the whole download
 * (modelled: a 5 MB photo at 1 Mbps is ~40 s of spinner; a cache hit shows instantly, for no extra
 * bytes). Null when nothing was decoded yet — the viewer then loads as before.
 */
internal fun cachedMediaPreview(attachment: MatrixAttachment): ImageBitmap? {
    val previewSource = attachment.thumbnailSourceJson ?: attachment.sourceJson.takeIf { attachment.kind != AttachmentKind.Video } ?: return null
    for (targetPx in intArrayOf(BUBBLE_PREVIEW_PX, TILE_PREVIEW_PX, GRID_PREVIEW_PX)) {
        MediaBitmapCache.get("$previewSource@$targetPx")?.let { return it.asImageBitmap() }
    }
    return null
}

/** [width]×[height] scaled so its longest side is [targetPx], or itself when already no larger. */
internal fun previewSize(width: Int, height: Int, targetPx: Int): Pair<Int, Int> {
    val longest = maxOf(width, height)
    if (longest <= targetPx) return width to height
    val scale = targetPx.toFloat() / longest
    return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
}

/**
 * [file] decoded with its longest side at most [targetPx] — exactly [targetPx] when the picture is
 * larger. Power-of-two sampling alone keeps the longest side anywhere in [targetPx, 2·targetPx), so
 * a 1000 px picture previewed at 720 kept all 1000 px; the sampled bitmap is scaled the rest of
 * the way, and what is kept and drawn is the size asked for.
 */
internal fun decodePreview(file: File, targetPx: Int = BUBBLE_PREVIEW_PX): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, targetPx) }
    val sampled = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
    if (maxOf(sampled.width, sampled.height) <= targetPx) return sampled
    val (width, height) = previewSize(sampled.width, sampled.height, targetPx)
    return Bitmap.createScaledBitmap(sampled, width, height, true).also { if (it !== sampled) sampled.recycle() }
}

internal fun formatDuration(millis: Long): String {
    val seconds = (millis.coerceAtLeast(0) + 500) / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

/** Hands a downloaded file to the system viewer through this app's FileProvider. */
internal fun openMediaExternally(context: Context, file: File, mimetype: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.media", file)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mimetype)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, str(R.string.no_app_on_this_device_can_open, file.name), Toast.LENGTH_LONG).show()
    }
}

/** Single shared player so starting one voice message stops any other. */
@Stable
internal class VoicePlayback {
    var activeId by mutableStateOf<String?>(null)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var positionMillis by mutableLongStateOf(0L)
        private set
    private var player: MediaPlayer? = null

    fun play(id: String, file: File) {
        stop()
        val mediaPlayer = MediaPlayer()
        try {
            mediaPlayer.setDataSource(file.absolutePath)
            mediaPlayer.prepare()
        } catch (failure: Exception) {
            mediaPlayer.release()
            throw IllegalStateException(str(R.string.this_audio_clip_could_not_be_played), failure)
        }
        mediaPlayer.setOnCompletionListener { stop() }
        mediaPlayer.start()
        player = mediaPlayer
        activeId = id
    }

    fun tick() {
        val mediaPlayer = player ?: return
        ticked(mediaPlayer.currentPosition.toLong(), mediaPlayer.duration)
    }

    /**
     * Publishes where playback has got to. The position is only read as a clock, to the second, so it is
     * published when the shown second changes and not ten times a second in between: each publish recomposes
     * the whole bubble. [progress] stays exact; it is read in the waveform's draw phase, so it redraws the
     * bars without recomposing anything.
     */
    internal fun ticked(position: Long, duration: Int) {
        if (position / 1000 != positionMillis / 1000) positionMillis = position
        progress = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    }

    fun stop() {
        player?.release()
        player = null
        activeId = null
        progress = 0f
        positionMillis = 0L
    }
}

@Composable
internal fun rememberVoicePlayback(): VoicePlayback {
    val playback = remember { VoicePlayback() }
    DisposableEffect(playback) { onDispose { playback.stop() } }
    LaunchedEffect(playback.activeId) {
        while (playback.activeId != null) {
            playback.tick()
            delay(100)
        }
    }
    return playback
}

/**
 * Messages-style media item: rounded thumbnail for photos/videos, play row with waveform for voice/audio,
 * icon + name + size for other files. Tapping opens or plays; long-press reacts.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AttachmentBubble(
    messageId: String,
    attachment: MatrixAttachment,
    isFromMe: Boolean,
    shape: Shape,
    loadMedia: MediaLoader,
    playback: VoicePlayback,
    transcripts: Transcripts?,
    onLongPress: () -> Unit,
    /** Opens a photo or video in the in-app viewer; without it they open in another app. */
    onOpenVisual: (() -> Unit)? = null,
    /** Applied to the clickable media element itself (TalkBack custom actions). */
    modifier: Modifier = Modifier,
    /** What is said in a voice message, when that came with it. */
    transcript: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(attachment.sourceJson) { mutableStateOf(false) }
    fun open() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val file = loadMedia(attachment.sourceJson, attachment.filename)
                openMediaExternally(context, file, attachment.mimetype ?: "application/octet-stream")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Toast.makeText(context, failure.message ?: str(R.string.this_attachment_could_not_be_downloaded), Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }
    when (attachment.kind) {
        AttachmentKind.Sticker -> StickerImage(
            attachment = attachment,
            loadMedia = loadMedia,
            modifier = modifier.combinedClickable(
                onClick = { if (onOpenVisual != null) onOpenVisual() else open() },
                onLongClickLabel = str(R.string.select_message),
                onLongClick = onLongPress,
            ),
        )
        AttachmentKind.Image, AttachmentKind.Video -> VisualMedia(
            attachment = attachment,
            own = isFromMe,
            shape = shape,
            loadMedia = loadMedia,
            busy = busy,
            modifier = modifier.combinedClickable(
                onClick = { if (onOpenVisual != null) onOpenVisual() else open() },
                onLongClickLabel = str(R.string.select_message),
                onLongClick = onLongPress,
            ),
        )
        AttachmentKind.Voice, AttachmentKind.Audio -> AudioRow(
            messageId = messageId,
            attachment = attachment,
            isFromMe = isFromMe,
            shape = shape,
            loadMedia = loadMedia,
            playback = playback,
            transcripts = transcripts,
            onLongPress = onLongPress,
            modifier = modifier,
            transcript = transcript,
        )
        AttachmentKind.File -> FileRow(
            attachment = attachment,
            isFromMe = isFromMe,
            shape = shape,
            busy = busy,
            modifier = modifier.combinedClickable(onClick = ::open, onLongClickLabel = str(R.string.select_message), onLongClick = onLongPress),
        )
    }
}

/** A photo/video's decoded preview: [bitmap] once loaded, [failed] when there is none to show. */
internal class MediaPreview(val bitmap: ImageBitmap?, val failed: Boolean)

/**
 * Loads (and caches) the thumbnail of a photo or video, decoded at [targetPx] — the size it will be
 * shown at, so a grid cell does not keep a bubble-sized bitmap, and a cell-sized one is never reused
 * blurry in a bubble; videos are previewed through their thumbnail only.
 */
@Composable
internal fun rememberMediaPreview(
    attachment: MatrixAttachment,
    loadMedia: MediaLoader,
    targetPx: Int = BUBBLE_PREVIEW_PX,
    /** Nothing is fetched for now; what is in memory still shows. */
    hold: Boolean = false,
): MediaPreview {
    val isVideo = attachment.kind == AttachmentKind.Video
    val previewSource = attachment.thumbnailSourceJson ?: attachment.sourceJson.takeIf { !isVideo }
    // No thumbnail of its own and big enough to matter: ask for one at preview size instead of the original.
    val thumbnailLoader = LocalMediaThumbnailLoader.current
    val loadPreview = LocalMediaPreviewLoader.current?.takeIf { useServerThumbnail(attachment) }
    val cacheKey = previewSource?.let { "$it@$targetPx" }
    var preview by remember(cacheKey) { mutableStateOf<ImageBitmap?>(cacheKey?.let { MediaBitmapCache.get(it) }?.asImageBitmap()) }
    var failed by remember(cacheKey) { mutableStateOf(previewSource == null) }
    LaunchedEffect(cacheKey, hold) {
        if (hold || previewSource == null || cacheKey == null || preview != null) return@LaunchedEffect
        val filename = if (previewSource == attachment.sourceJson) attachment.filename else "thumbnail-${attachment.filename}"
        suspend fun decoded(load: MediaLoader, fromServer: Boolean = false) = withContext(Dispatchers.IO) {
            val file = load(previewSource, filename)
            // A flattened sticker thumbnail is no preview: refuse it so the original is fetched below.
            if (fromServer && attachment.kind == AttachmentKind.Sticker && thumbnailFlattensAlpha(attachment.mimetype, file)) null
            else decodePreview(file, targetPx)
        }
        try {
            val sized = thumbnailLoader?.takeIf { useServerThumbnail(attachment) }
            var bitmap = if (sized != null) decoded({ source, name -> sized(source, name, targetPx) }, fromServer = true)
                else decoded(loadPreview ?: loadMedia, fromServer = loadPreview != null)
            // A server thumbnail that won't decode (empty, corrupt, a format this phone hasn't, or one
            // that flattened a sticker's transparency) must not leave a broken preview where the
            // original would have shown: fetch the original once instead.
            if (bitmap == null && (loadPreview != null || sized != null)) bitmap = decoded(loadMedia)
            if (bitmap != null) MediaBitmapCache.put(cacheKey, bitmap)
            preview = bitmap?.asImageBitmap()
            failed = bitmap == null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    return MediaPreview(preview, failed)
}

/**
 * Square tile for the photos in conversation details: the photo/video thumbnail cropped (play badge on videos), or
 * the file's icon and name for anything else.
 */
@Composable
internal fun MediaTile(attachment: MatrixAttachment, loadMedia: MediaLoader, modifier: Modifier = Modifier, rounded: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val visual = attachment.kind == AttachmentKind.Image || attachment.kind == AttachmentKind.Video || attachment.kind == AttachmentKind.Sticker
    Box(
        modifier.then(if (rounded) Modifier.clip(RoundedCornerShape(12.dp)) else Modifier).background(colors.surfaceContainerHighest)
            .semantics {
                contentDescription = when (attachment.kind) {
                    AttachmentKind.Video -> str(R.string.video)
                    AttachmentKind.Sticker -> str(R.string.sticker)
                    AttachmentKind.Image -> if (attachment.mimetype == "image/gif") "GIF" else str(R.string.photo)
                    else -> attachment.filename
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (visual) {
            val preview = rememberMediaPreview(attachment, loadMedia, TILE_PREVIEW_PX)
            val bitmap = preview.bitmap
            when {
                bitmap != null -> Image(bitmap = bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                preview.failed -> Icon(Icons.Outlined.ImageIcon, contentDescription = null, tint = colors.onSurfaceVariant)
                else -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            if (attachment.kind == AttachmentKind.Video) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(32.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(4.dp),
                )
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(8.dp)) {
                Icon(
                    if (attachment.kind == AttachmentKind.Voice || attachment.kind == AttachmentKind.Audio) Icons.Filled.GraphicEq else Icons.AutoMirrored.Outlined.InsertDriveFile,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                )
                Text(
                    if (attachment.kind == AttachmentKind.Voice) str(R.string.voice_message) else attachment.filename,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun VisualMedia(attachment: MatrixAttachment, own: Boolean, shape: Shape, loadMedia: MediaLoader, busy: Boolean, modifier: Modifier) {
    val isVideo = attachment.kind == AttachmentKind.Video
    // Settings → Chat & messaging → Auto-download: otherwise it waits to be asked for.
    val allowed = rememberAutoDownload()
    var asked by rememberSaveable(attachment.sourceJson) { mutableStateOf(false) }
    val held = !own && !allowed && !asked
    // A GIF that may play is shown by AnimatedOrStillImage alone, which loads and decodes it
    // itself; the still preview below is never drawn then. Loading it anyway fetched the
    // original (or its thumbnail) a second time, decoded a bubble-sized first frame
    // (720×720×4 ≈ 2.0 MB) and kept it in MediaBitmapCache, where a dozen GIFs filled the
    // whole 24 MiB and evicted previews that are drawn. Held GIFs still show a cached
    // preview behind the download button, as before.
    val playingGif = !held && !isVideo && attachment.mimetype == "image/gif"
    val loaded = rememberMediaPreview(attachment, loadMedia, hold = held || playingGif)
    val preview = loaded.bitmap
    val failed = loaded.failed
    val aspect = if (attachment.width != null && attachment.height != null && attachment.width > 0 && attachment.height > 0) {
        (attachment.width.toFloat() / attachment.height).coerceIn(0.6f, 1.8f)
    } else 4f / 3f
    val width = 240.dp
    Box(
        modifier = Modifier
            .size(width, width / aspect)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(modifier)
            .semantics { contentDescription = if (isVideo) str(R.string.video) else if (attachment.mimetype == "image/gif") "GIF" else str(R.string.photo) },
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = preview
        when {
            // GIFs (and other animated pictures) play in the bubble, as in Messages.
            playingGif -> AnimatedOrStillImage(attachment, loadMedia, ContentScale.Crop, Modifier.fillMaxSize())
            bitmap != null -> Image(bitmap = bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            held && !failed -> FilledTonalIconButton(
                onClick = { asked = true },
                // A video's play button has the middle.
                modifier = Modifier.align(if (isVideo) Alignment.TopEnd else Alignment.Center).padding(8.dp),
            ) { Icon(Icons.Outlined.Download, contentDescription = str(R.string.download)) }
            failed -> Icon(Icons.Outlined.ImageIcon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
            else -> CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
        }
        if (isVideo) {
            Box(Modifier.size(48.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = Color.White)
                } else {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(30.dp))
                }
            }
            attachment.durationMillis?.let { duration ->
                Text(
                    text = formatDuration(duration),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        } else if (busy) {
            CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
        }
    }
}

/**
 * Messages shows stickers as the picture alone: no bubble, no background, at most [STICKER_DP] on its longer
 * side, keeping its aspect ratio. Animated stickers play; the description is read by TalkBack.
 */
@Composable
private fun StickerImage(attachment: MatrixAttachment, loadMedia: MediaLoader, modifier: Modifier) {
    val aspect = if (attachment.width != null && attachment.height != null && attachment.width > 0 && attachment.height > 0) {
        attachment.width.toFloat() / attachment.height
    } else 1f
    val width = if (aspect >= 1f) STICKER_DP else STICKER_DP * aspect
    val height = if (aspect >= 1f) STICKER_DP / aspect else STICKER_DP
    val description = str(R.string.sticker) + attachment.filename.takeIf { it.isNotBlank() && it != str(R.string.sticker) }?.let { ": $it" }.orEmpty()
    Box(
        modifier = Modifier.size(width, height).then(modifier).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedOrStillImage(attachment, loadMedia, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(), targetPx = STICKER_PREVIEW_PX)
    }
}

/**
 * Whether a WebP file's [header] (its first 21 bytes) declares animation. Only an extended
 * (VP8X) WebP can be animated, and its flags byte — the first byte of the VP8X chunk's data,
 * at offset 20 — carries the animation bit; a simple VP8/VP8L file is always a still. Reading
 * those 21 bytes is what lets a still WebP sticker (most of them) take the decoded-bitmap path
 * below instead of being decoded afresh as a drawable on every visit.
 */
internal fun isAnimatedWebP(header: ByteArray): Boolean =
    header.size >= 21 &&
        header.copyOfRange(0, 4).contentEquals("RIFF".toByteArray()) &&
        header.copyOfRange(8, 12).contentEquals("WEBP".toByteArray()) &&
        header.copyOfRange(12, 16).contentEquals("VP8X".toByteArray()) &&
        header[20].toInt() and 0x02 != 0

/** [isAnimatedWebP] of [file] itself; an unreadable file is not animated, so it fails as a still. */
internal fun isAnimatedWebP(file: File): Boolean = runCatching {
    file.inputStream().use { input ->
        val header = ByteArray(21)
        var read = 0
        while (read < header.size) {
            val count = input.read(header, read, header.size - read)
            if (count < 0) break
            read += count
        }
        isAnimatedWebP(header.copyOf(read))
    }
}.getOrDefault(false)

/**
 * The picture of an image or sticker, decoded at [targetPx] — the size it will be shown at:
 * animated pictures (GIF, animated WebP/PNG) play in place through [android.graphics.ImageDecoder];
 * everything else is the decoded preview bitmap. A spinner while it loads, an image icon when it
 * can't be shown.
 *
 * A WebP is only known animated once its file is here ([isAnimatedWebP]): an animated one passes
 * through to the drawable path unchanged, while a still one is decoded once into
 * [MediaBitmapCache] and shown as a bitmap, so scrolling back to it (or reopening the sticker
 * grid) neither reloads nor re-decodes it. Classifying every WebP as animated by MIME type alone
 * skipped that cache — and the preview decode — for the common still sticker.
 */
@Composable
internal fun AnimatedOrStillImage(
    attachment: MatrixAttachment,
    loadMedia: MediaLoader,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
    targetPx: Int = BUBBLE_PREVIEW_PX,
    /** Known from the pack, where there is one: a known-still WebP previews from a server thumbnail. */
    animated: Boolean? = null,
) {
    val mimetype = attachment.mimetype?.lowercase()
    val maybeAnimated = animated ?: (mimetype == "image/gif" || mimetype == "image/webp" || mimetype == "image/apng")
    if (maybeAnimated) {
        val webP = mimetype == "image/webp"
        // The same key rememberMediaPreview uses for this source at this size, so a still WebP
        // decoded either way is shared; an animated one is never put there, so a hit is a still.
        val cacheKey = "${attachment.sourceJson}@$targetPx"
        var bitmap by remember(cacheKey) {
            mutableStateOf<ImageBitmap?>(if (webP) MediaBitmapCache.get(cacheKey)?.asImageBitmap() else null)
        }
        var file by remember(attachment.sourceJson) { mutableStateOf<File?>(null) }
        var failed by remember(attachment.sourceJson) { mutableStateOf(false) }
        LaunchedEffect(attachment.sourceJson, targetPx) {
            if (bitmap != null || file != null) return@LaunchedEffect
            try {
                val loaded = loadMedia(attachment.sourceJson, attachment.filename)
                if (!webP) {
                    file = loaded
                } else {
                    // Null bitmap with animated=false is a still that would not decode.
                    val (animated, decoded) = withContext(Dispatchers.IO) {
                        if (isAnimatedWebP(loaded)) true to null else false to decodePreview(loaded, targetPx)
                    }
                    when {
                        animated -> file = loaded
                        decoded != null -> {
                            MediaBitmapCache.put(cacheKey, decoded)
                            bitmap = decoded.asImageBitmap()
                        }
                        else -> failed = true
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            }
        }
        val loaded = file
        val still = bitmap
        when {
            still != null -> Image(bitmap = still, contentDescription = null, contentScale = contentScale, modifier = modifier)
            loaded != null -> AnimatedImage(loaded, contentScale, modifier, targetPx)
            failed -> Icon(Icons.Outlined.ImageIcon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
            else -> CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
        }
    } else {
        val preview = rememberMediaPreview(attachment, loadMedia, targetPx)
        val bitmap = preview.bitmap
        when {
            bitmap != null -> Image(bitmap = bitmap, contentDescription = null, contentScale = contentScale, modifier = modifier)
            preview.failed -> Icon(Icons.Outlined.ImageIcon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
            else -> CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
        }
    }
}

/**
 * [file] as a drawable decoded at [targetPx] on its longest side — the size it will be shown at, so
 * a GIF in a grid cell is decoded (and every frame of it composited) at cell size, not bubble size.
 * Exact size, not power-of-two sampling, which kept up to twice the target on each side.
 */
internal fun decodeAnimated(file: File, targetPx: Int): android.graphics.drawable.Drawable? = runCatching {
    android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(file)) { decoder, info, _ ->
        val (width, height) = previewSize(info.size.width, info.size.height, targetPx)
        if (width != info.size.width || height != info.size.height) decoder.setTargetSize(width, height)
        decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
    }
}.getOrNull()

/** An [android.widget.ImageView] playing [file] with ImageDecoder (looping); a still picture if it isn't animated. */
@Composable
private fun AnimatedImage(file: File, contentScale: ContentScale, modifier: Modifier, targetPx: Int) {
    val drawable by androidx.compose.runtime.produceState<android.graphics.drawable.Drawable?>(null, file, targetPx) {
        value = withContext(Dispatchers.IO) { decodeAnimated(file, targetPx) }
    }
    val current = drawable
    DisposableEffect(current) {
        (current as? android.graphics.drawable.AnimatedImageDrawable)?.apply {
            repeatCount = android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE
            start()
        }
        onDispose { (current as? android.graphics.drawable.AnimatedImageDrawable)?.stop() }
    }
    if (current == null) {
        Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp) }
        return
    }
    val scaleType = if (contentScale == ContentScale.Crop) android.widget.ImageView.ScaleType.CENTER_CROP else android.widget.ImageView.ScaleType.FIT_CENTER
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { context -> android.widget.ImageView(context).apply { this.scaleType = scaleType } },
        update = { view ->
            view.scaleType = scaleType
            if (view.drawable !== current) view.setImageDrawable(current)
        },
        modifier = modifier,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AudioRow(
    messageId: String,
    attachment: MatrixAttachment,
    isFromMe: Boolean,
    shape: Shape,
    loadMedia: MediaLoader,
    playback: VoicePlayback,
    transcripts: Transcripts?,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    transcript: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember(messageId) { mutableStateOf(false) }
    val playing = playback.activeId == messageId
    val colors = MaterialTheme.colorScheme
    val container = if (isFromMe) colors.primaryContainer else colors.surfaceContainer
    val content = if (isFromMe) colors.onPrimaryContainer else colors.onSurface
    fun toggle() {
        if (playing) {
            playback.stop()
            return
        }
        if (loading) return
        loading = true
        scope.launch {
            try {
                val file = loadMedia(attachment.sourceJson, attachment.filename)
                playback.play(messageId, file)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Toast.makeText(context, failure.message ?: str(R.string.this_audio_clip_could_not_be_played), Toast.LENGTH_LONG).show()
            } finally {
                loading = false
            }
        }
    }
    Surface(
        shape = shape,
        color = container,
        contentColor = content,
        modifier = modifier.widthIn(max = 280.dp).clip(shape).combinedClickable(
            onClickLabel = if (playing) str(R.string.pause) else str(R.string.play),
            onClick = ::toggle,
            onLongClickLabel = str(R.string.select_message),
            onLongClick = onLongPress,
        ),
    ) {
        Column {
            Row(Modifier.padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(40.dp).background(content, CircleShape)
                        .semantics { contentDescription = if (playing) str(R.string.pause_voice_message) else str(R.string.play_voice_message); role = Role.Button },
                    contentAlignment = Alignment.Center,
                ) {
                    if (loading) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = container)
                    } else {
                        Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = null, tint = container)
                    }
                }
                Spacer(Modifier.width(10.dp))
                if (attachment.kind == AttachmentKind.Voice) {
                    Waveform(
                        samples = attachment.waveform,
                        progress = { if (playing) playback.progress else 0f },
                        played = content,
                        pending = content.copy(alpha = 0.35f),
                        modifier = Modifier.width(140.dp).height(32.dp),
                    )
                } else {
                    Text(
                        attachment.filename,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 140.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                val shown = if (playing) playback.positionMillis else attachment.durationMillis ?: 0L
                Text(formatDuration(shown), style = MaterialTheme.typography.labelLarge)
            }
            val offered by remember { SendSettings.get(context) }.transcripts.collectAsState()
            if (offered && transcript != null) {
                SentTranscript(messageId, transcript, content)
            } else if (offered && transcripts != null && attachment.kind == AttachmentKind.Voice) {
                TranscriptPart(transcripts, messageId, content) { loadMedia(attachment.sourceJson, attachment.filename) }
            }
        }
    }
}

/** The words that came with a voice message; hidden at first, like those the phone makes itself. */
@Composable
private fun SentTranscript(messageId: String, words: String, content: Color) {
    var shown by rememberSaveable(messageId) { mutableStateOf(false) }
    Column(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp).animateContentSize()) {
        if (shown) SelectionContainer {
            Text(words, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        }
        TextButton(onClick = { shown = !shown }, colors = ButtonDefaults.textButtonColors(contentColor = content)) {
            Text(if (shown) str(R.string.hide_transcript) else str(R.string.view_transcript))
        }
    }
}

/** Under a voice message: the way to its transcript, then the words. */
@Composable
private fun TranscriptPart(transcripts: Transcripts, messageId: String, content: Color, clip: suspend () -> File) {
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) transcripts.start(messageId, clip) else transcripts.refused(messageId)
    }
    val state = transcripts[messageId]
    val shown = (state as? Transcript.Ready)?.takeIf { it.shown }
    Column(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp).animateContentSize()) {
        when {
            shown != null -> SelectionContainer {
                Text(shown.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            }
            state is Transcript.Failed -> Text(
                state.reason,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        TextButton(
            onClick = {
                when {
                    state is Transcript.Ready -> transcripts.toggle(messageId)
                    transcripts.permitted -> transcripts.start(messageId, clip)
                    else -> permission.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            enabled = state !is Transcript.Working,
            colors = ButtonDefaults.textButtonColors(contentColor = content, disabledContentColor = content.copy(alpha = 0.6f)),
        ) {
            Text(
                when {
                    state is Transcript.Working -> str(R.string.transcribing)
                    state is Transcript.Failed -> str(R.string.try_again)
                    shown != null -> str(R.string.hide_transcript)
                    else -> str(R.string.view_transcript)
                },
            )
        }
    }
}

@Composable
private fun FileRow(attachment: MatrixAttachment, isFromMe: Boolean, shape: Shape, busy: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val container = if (isFromMe) colors.primaryContainer else colors.surfaceContainer
    val content = if (isFromMe) colors.onPrimaryContainer else colors.onSurface
    val contact = isContactCard(attachment.mimetype, attachment.filename)
    Surface(shape = shape, color = container, contentColor = content, modifier = Modifier.widthIn(max = 280.dp).then(modifier)) {
        Row(Modifier.padding(start = 10.dp, end = 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).background(content.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    if (contact) Icon(Icons.Outlined.Person, contentDescription = str(R.string.contact))
                    else Icon(Icons.AutoMirrored.Outlined.InsertDriveFile, contentDescription = str(R.string.file))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.Center) {
                Text(if (contact) attachment.filename.removeSuffix(".vcf") else attachment.filename, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                (if (contact) str(R.string.contact) else attachment.sizeBytes?.let { android.text.format.Formatter.formatShortFileSize(context, it) })?.let { detail ->
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = content.copy(alpha = 0.75f),
                    )
                }
            }
        }
    }
}

/**
 * Messages' hold-to-record button. Pressing starts recording: the button grows to 66dp, turns red over the end of the
 * composer pill and glows with the voice, under a pill with an open lock. Releasing sends, sliding away before release
 * discards, and sliding up onto the lock keeps recording hands-free ([onLock]); the recorder panel below the composer
 * then takes over (restart, stop, attach). A press too short for a message opens that panel, as a tap does in Messages.
 */
@Composable
internal fun VoiceRecordButton(
    recording: Boolean,
    onStart: () -> Boolean,
    onFinish: (send: Boolean) -> Unit,
    onSlideOutside: (Boolean) -> Unit,
    onTap: () -> Unit,
    onLock: () -> Unit = {},
    /** How far the finger is on its way to cancelling, 0..1. */
    onSlide: (Float) -> Unit = {},
    /** The voice's current level, 0..1. */
    level: () -> Float = { 0f },
) {
    val start by rememberUpdatedState(onStart)
    val finish by rememberUpdatedState(onFinish)
    val outside by rememberUpdatedState(onSlideOutside)
    val slide by rememberUpdatedState(onSlide)
    val tap by rememberUpdatedState(onTap)
    val lock by rememberUpdatedState(onLock)
    val colors = MaterialTheme.colorScheme
    val view = LocalView.current
    var lockProgress by remember { mutableFloatStateOf(0f) }
    val held by animateFloatAsState(if (recording) 1f else 0f, SendMotion.spatialFast(), label = "held")
    val container by animateColorAsState(if (recording) colors.error else colors.tertiaryContainer, SendMotion.effectsFast(), label = "recordContainer")
    val glyph by animateColorAsState(if (recording) colors.onError else colors.onTertiaryContainer, SendMotion.effectsFast(), label = "recordGlyph")
    val glow by animateFloatAsState(if (recording) level().coerceIn(0f, 1f) else 0f, SendMotion.effectsSlow(), label = "recordGlow")
    Box(contentAlignment = Alignment.Center) {
        AnimatedVisibility(
            visible = recording,
            // Takes no room, so the button stays where it is.
            modifier = Modifier.layout { measurable, _ ->
                val pill = measurable.measure(Constraints())
                layout(0, 0) { pill.place(-pill.width / 2 - HELD_INSET.roundToPx(), -LOCK_PILL_CENTER.roundToPx() - pill.height / 2) }
            },
            enter = fadeIn(SendMotion.effectsDefault()) + slideInVertically(SendMotion.spatialDefault()) { it / 2 },
            exit = fadeOut(SendMotion.effectsFast()),
        ) { LockPill { lockProgress } }
        Box(
            modifier = Modifier
                .size(56.dp)
                .drawBehind {
                    if (held <= 0f) return@drawBehind
                    // The composer pill runs on under the button.
                    drawRect(colors.surfaceContainer, topLeft = Offset(-8.dp.toPx(), 0f), size = Size(8.dp.toPx() + size.width / 2f, size.height), alpha = held.coerceIn(0f, 1f))
                    drawCircle(colors.error, radius = size.minDimension / 2f * HELD_SCALE + (2.dp + 10.dp * glow).toPx() * held, center = center - Offset(HELD_INSET.toPx() * held, 0f), alpha = 0.08f)
                }
                .graphicsLayer {
                    scaleX = 1f + (HELD_SCALE - 1f) * held
                    scaleY = scaleX
                    translationX = -HELD_INSET.toPx() * held
                }
                // Messages: tonal pink at rest, solid red while recording.
                .background(container, CircleShape)
                .semantics {
                    contentDescription = str(R.string.voice_message)
                    role = Role.Button
                    onClick(label = str(R.string.record_a_voice_message)) { tap(); true }
                    // TalkBack can't hold and slide: this starts the recording already locked, so the recorder
                    // panel's stop/attach and the composer's send button finish it.
                    customActions = listOf(CustomAccessibilityAction(str(R.string.record_hands_free)) { if (start()) lock(); true })
                }
                .pointerInput(Unit) {
                    val slop = 48.dp.toPx()
                    val lockPx = VOICE_LOCK_DISTANCE.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        if (!start()) return@awaitEachGesture
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        var inside = true
                        var locked = false
                        lockProgress = 0f
                        slide(0f)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            val position = change.position
                            if (!locked) {
                                lockProgress = (-position.y / lockPx).coerceIn(0f, 1f)
                                slide((-position.x / slop).coerceIn(0f, 1f))
                                if (position.y <= -lockPx) {
                                    locked = true
                                    if (!inside) outside(false)
                                    view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                    lock()
                                } else {
                                    val nowInside = position.x in -slop..(size.width + slop) && position.y in -(lockPx + slop)..(size.height + slop)
                                    if (nowInside != inside) {
                                        inside = nowInside
                                        view.performHapticFeedback(
                                            if (inside) HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE else HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE,
                                        )
                                        outside(!inside)
                                    }
                                }
                            }
                            if (!change.pressed) break
                        }
                        lockProgress = 0f
                        slide(0f)
                        // Locked recordings carry on after release; the composer's controls finish them.
                        if (!locked) finish(inside)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            // Messages uses a waveform glyph rather than a microphone.
            Icon(Icons.Outlined.Mic, contentDescription = null, tint = glyph)
        }
    }
}

/** The way up to hands-free: an open lock over an arrow, which rise and close as the finger comes near. */
@Composable
private fun LockPill(progress: () -> Float) {
    val colors = MaterialTheme.colorScheme
    val near = progress() > 0.85f
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = colors.surfaceContainerLowest,
        shadowElevation = 3.dp,
        modifier = Modifier.padding(8.dp).size(width = 44.dp, height = 68.dp).semantics { contentDescription = str(R.string.slide_up_to_lock) },
    ) {
        Column(Modifier.padding(top = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                if (near) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                contentDescription = null,
                tint = if (near) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier.size(24.dp).graphicsLayer { translationY = 10.dp.toPx() * progress() },
            )
            Icon(
                Icons.Filled.KeyboardArrowUp,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(24.dp).graphicsLayer {
                    translationY = -10.dp.toPx() * progress()
                    alpha = 1f - progress()
                },
            )
        }
    }
}

/** The held button is 66dp to the resting button's 56dp, as measured in Messages. */
private const val HELD_SCALE = 66f / 56f

/** How far the held button moves in, so that it doesn't touch the screen's edge. */
private val HELD_INSET = 8.dp

/** From the button's middle up to the middle of the lock's pill, as measured in Messages. */
private val LOCK_PILL_CENTER = 90.dp

/** How far above the voice button the finger slides to lock a recording. */
internal val VOICE_LOCK_DISTANCE = 72.dp

/** Composer status while a voice clip is being recorded; [slide] is how near the finger is to cancelling, 0..1. */
@Composable
internal fun RecordingIndicator(elapsedMillis: Long, cancelling: Boolean, modifier: Modifier = Modifier, slide: () -> Float = { 0f }) {
    val colors = MaterialTheme.colorScheme
    val blink by rememberInfiniteTransition(label = "recording").animateFloat(
        initialValue = 1f, targetValue = 0.25f, animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "recordingDot",
    )
    val bin by animateColorAsState(if (cancelling) colors.error else colors.onSurfaceVariant, SendMotion.effectsFast(), label = "bin")
    val binSize by animateFloatAsState(if (cancelling) 1.2f else 1f, SendMotion.spatialFast(), label = "binSize")
    Row(modifier.padding(start = 16.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).graphicsLayer { alpha = blink }.background(colors.error, CircleShape))
        Spacer(Modifier.width(9.dp))
        val seconds = elapsedMillis / 1000
        Text("%02d:%02d".format(seconds / 60, seconds % 60), style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
        Spacer(Modifier.weight(1f))
        // Messages: a bin and an arrow show where to slide to cancel.
        Icon(
            Icons.Outlined.Delete, contentDescription = null, tint = bin,
            modifier = Modifier.size(24.dp).graphicsLayer { scaleX = binSize; scaleY = binSize },
        )
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(24.dp))
        Spacer(Modifier.weight(1f))
        Text(
            if (cancelling) str(R.string.release_to_cancel) else str(R.string.slide_to_cancel),
            style = MaterialTheme.typography.bodyLarge,
            color = bin,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // Goes along with the finger, towards the bin.
            modifier = Modifier.graphicsLayer { translationX = -16.dp.toPx() * slide() },
        )
    }
}
