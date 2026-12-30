package dev.send.matrix

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.GifBox
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Poll
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.ShareLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

internal const val ATTACHMENT_PANEL_TAG = "attachment-panel"

private val LIVE_GREEN = Color(0xFF1E9E5A)

/** The composer's + panel, in Messages' order; Poll, which Messages lacks, comes last. */
internal enum class AttachmentShortcut(@StringRes private val labelRes: Int, val icon: ImageVector) {
    Gallery(R.string.gallery, Icons.Outlined.Image),
    Camera(R.string.camera, Icons.Outlined.PhotoCamera),
    Gifs(R.string.gifs, Icons.Outlined.GifBox),
    Stickers(R.string.stickers, Icons.AutoMirrored.Outlined.StickyNote2),
    Files(R.string.files, Icons.Outlined.AttachFile),
    LiveLocation(R.string.real_time_location, Icons.Outlined.ShareLocation),
    Contacts(R.string.contacts, Icons.Outlined.Contacts),
    Schedule(R.string.schedule_send, Icons.Outlined.Schedule),
    Location(R.string.one_time_location, Icons.Outlined.LocationOn),
    Poll(R.string.poll, Icons.Outlined.Poll),
    ;

    val label: String get() = str(labelRes)
}

/** The shortcuts this conversation supports: GIFs and stickers need image packs, Schedule send a scheduler, Location a sender. */
internal fun attachmentShortcuts(stickers: Boolean, schedule: Boolean, location: Boolean = false, liveLocation: Boolean = false, poll: Boolean = false, features: RoomFeatures? = null): List<AttachmentShortcut> = AttachmentShortcut.entries.filter {
    val carried = features == null || when (it) {
        AttachmentShortcut.Gallery -> features.canSend("m.image") || features.canSend("m.video")
        AttachmentShortcut.Camera -> features.canSend("m.image")
        AttachmentShortcut.Files -> features.canSend("m.file")
        AttachmentShortcut.Gifs -> features.canSend(FEATURE_GIF) || features.canSend("m.image")
        AttachmentShortcut.Stickers -> features.canSend(FEATURE_STICKER)
        AttachmentShortcut.Location, AttachmentShortcut.LiveLocation -> features.canSendLocation
        AttachmentShortcut.Poll -> features.canPoll
        else -> true
    }
    carried && when (it) {
        AttachmentShortcut.Gifs, AttachmentShortcut.Stickers -> stickers
        AttachmentShortcut.Schedule -> schedule
        AttachmentShortcut.Location -> location
        AttachmentShortcut.LiveLocation -> liveLocation
        AttachmentShortcut.Poll -> poll
        else -> true
    }
}

/** A panel under the composer, in place of the keyboard: full width with rounded top corners, down to the screen edge. */
@Composable
internal fun ComposerPanelSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) { Box(Modifier.navigationBarsPadding()) { content() } }
}

/** Messages' attachment shortcuts: four to a row, each a light pill with its label underneath. */
@Composable
internal fun AttachmentPanel(shortcuts: List<AttachmentShortcut>, onPick: (AttachmentShortcut) -> Unit, modifier: Modifier = Modifier) {
    // Large font sizes need wider columns, or "Schedule" breaks in the middle of the word.
    val columns = if (LocalDensity.current.fontScale > 1.3f) 3 else 4
    Column(
        modifier.fillMaxWidth().testTag(ATTACHMENT_PANEL_TAG).verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        shortcuts.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { shortcut -> ShortcutButton(shortcut, { onPick(shortcut) }, Modifier.weight(1f)) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun ShortcutButton(shortcut: AttachmentShortcut, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.clip(RoundedCornerShape(28.dp)).clickable(role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.width(72.dp).height(56.dp).clip(CircleShape).background(colors.surface),
            contentAlignment = Alignment.Center,
        ) {
            // Messages colors the live location's glyph green.
            val tint = if (shortcut == AttachmentShortcut.LiveLocation) LIVE_GREEN else colors.onSurface
            Icon(shortcut.icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        }
        Text(
            shortcut.label,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
        )
    }
}

/** An empty cache file the camera app writes the photo to, in its own folder like every staged attachment. */
internal fun newCameraFile(context: Context, now: LocalDateTime = LocalDateTime.now(), video: Boolean = false): File {
    val dir = context.cacheDir.resolve("composer/${java.util.UUID.randomUUID()}").apply { mkdirs() }
    return dir.resolve("${if (video) "VID" else "IMG"}_${now.format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", java.util.Locale.ROOT))}.${if (video) "mp4" else "jpg"}")
}

internal fun cameraUri(context: Context, file: File): android.net.Uri =
    FileProvider.getUriForFile(context, "${context.packageName}.media", file)
