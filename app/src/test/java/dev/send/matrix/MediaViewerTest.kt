package dev.send.matrix

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The full-screen viewer: the bubble's preview while the original loads, and the size it decodes at. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class MediaViewerTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private fun attachment(kind: AttachmentKind, source: String, thumbnail: String? = null) = MatrixAttachment(
        kind = kind, filename = "photo.jpg", mimetype = if (kind == AttachmentKind.Video) "video/mp4" else "image/jpeg",
        sizeBytes = 5_000_000, durationMillis = null, width = 4032, height = 3024,
        sourceJson = source, thumbnailSourceJson = thumbnail,
    )

    @Test
    fun theBubblePreviewShowsWhileTheOriginalLoads() {
        // The tapped bubble's 720 px preview is already decoded; the viewer used to show a black
        // spinner until the whole original arrived (modelled: 5 MB at 1 Mbps is ~40 s of spinner).
        val source = """{"url":"mxc://example.org/viewer-placeholder"}"""
        MediaBitmapCache.put("$source@$BUBBLE_PREVIEW_PX", Bitmap.createBitmap(720, 540, Bitmap.Config.ARGB_8888))
        try {
            val never = CompletableDeferred<File>()
            compose.setContent {
                SendTheme(ThemeChoice.Light) {
                    MediaViewer(attachment(AttachmentKind.Image, source), "Maya", 1_700_000_000_000L, { _, _ -> never.await() }, onDismiss = {})
                }
            }
            compose.onNodeWithTag(MEDIA_VIEWER_PLACEHOLDER_TAG).assertIsDisplayed()
            println("viewer placeholder: cached 720x540 preview shown while the original is still loading")
        } finally {
            MediaBitmapCache.remove("$source@$BUBBLE_PREVIEW_PX")
        }
    }

    @Test
    fun aPreviewIsFoundAtBubbleThenTileSizeAndNotForABareVideo() {
        val source = """{"url":"mxc://example.org/viewer-cache"}"""
        assertNull(cachedMediaPreview(attachment(AttachmentKind.Image, source)))
        // A video is previewed through its thumbnail only, so its own source is never a preview key.
        assertNull(cachedMediaPreview(attachment(AttachmentKind.Video, source)))
        MediaBitmapCache.put("$source@512", Bitmap.createBitmap(512, 384, Bitmap.Config.ARGB_8888))
        try {
            val tile = cachedMediaPreview(attachment(AttachmentKind.Image, source))
            assertNotNull(tile)
            assertEquals(512, tile!!.width)
        } finally {
            MediaBitmapCache.remove("$source@512")
        }
    }

    @Test
    fun aFullScreenPhotoDecodesAtExactlyTheCap() {
        // 4032x3024 under the old 4096 power-of-two cap stayed whole: 12.2 Mpx, 48.8 MB of ARGB.
        assertEquals(2560 to 1920, previewSize(4032, 3024, FULL_IMAGE_PX))
        val photo = folder.newFile("big.jpg").also { file ->
            file.outputStream().use { Bitmap.createBitmap(3000, 2250, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        val decoded = checkNotNull(decodeViewerImage(photo))
        assertEquals(2560, decoded.width)
        assertEquals(1920, decoded.height)
        println(
            "viewer decode 3000x2250 -> ${decoded.width}x${decoded.height}=${decoded.allocationByteCount}B " +
                "(4032x3024 modelled 48.8MB before, 19.7MB after, 2.48x fewer pixels)",
        )
        assertTrue(decoded.allocationByteCount <= 2560 * 1920 * 4)
        // A picture already smaller than the cap is never scaled up.
        val small = folder.newFile("small.jpg").also { file ->
            file.outputStream().use { Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        val kept = checkNotNull(decodeViewerImage(small))
        assertEquals(800, kept.width)
        assertEquals(600, kept.height)
        assertNull(decodeViewerImage(folder.newFile("not-a-photo.jpg").apply { writeText("no") }))
    }
}
