package dev.send.matrix

import android.graphics.Bitmap
import android.graphics.Color as Rgb
import android.media.ExifInterface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import java.io.File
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

/** Captions, editing a photo before it is sent, and the photo quality. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class PhotoEditorTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    /** Red on the left, blue on the right. */
    private fun halves(width: Int, height: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Rgb.RED)
        for (x in width / 2 until width) for (y in 0 until height) setPixel(x, y, Rgb.BLUE)
    }

    private fun jpeg(bitmap: Bitmap, name: String = "IMG_1.jpg", quality: Int = 100): SharedFile {
        val file = File(folder.newFolder(), name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        return SharedFile(file, name, "image/jpeg")
    }

    private fun isMostly(expected: Int, actual: Int) = listOf<(Int) -> Int>(Rgb::red, Rgb::green, Rgb::blue).all { kotlin.math.abs(it(expected) - it(actual)) < 40 }

    @Test
    fun editsAreMadeInOrder() {
        val photo = halves(40, 20)
        val turned = applyEdits(photo, listOf(PhotoEdit.Rotate))
        assertEquals(20 to 40, turned.width to turned.height)
        assertEquals("the left side turns to the top", Rgb.RED, turned.getPixel(10, 5))
        assertEquals(Rgb.BLUE, turned.getPixel(10, 35))

        val right = applyEdits(photo, listOf(PhotoEdit.Crop(Rect(0.5f, 0f, 1f, 1f))))
        assertEquals(20 to 20, right.width to right.height)
        assertEquals(Rgb.BLUE, right.getPixel(1, 10))

        // A line drawn after the crop is placed in what is left of the photo.
        val drawn = applyEdits(photo, listOf(PhotoEdit.Crop(Rect(0.5f, 0f, 1f, 1f)), PhotoEdit.Line(listOf(Offset(0f, 0.5f), Offset(1f, 0.5f)), Color.White, width = 0.3f)))
        assertEquals(Rgb.WHITE, drawn.getPixel(10, 10))
        assertEquals(Rgb.BLUE, drawn.getPixel(10, 1))
        assertEquals("the photo itself is untouched", Rgb.BLUE, photo.getPixel(30, 10))
    }

    @Test
    fun linesInARunDrawOnOneCopyAndLandWhereSeparateCopiesDid() {
        val photo = halves(40, 20)
        fun line(y: Float, color: Color) = PhotoEdit.Line(listOf(Offset(0f, y), Offset(1f, y)), color, width = 0.2f)
        // Runs of lines, and lines either side of a turn and a crop: drawn on one copy per run, the result
        // is pixel for pixel what copying the whole photo for every line gave.
        val edits = listOf(
            line(0.25f, Color.White), line(0.75f, Color.Black), line(0.5f, Color.Yellow),
            PhotoEdit.Rotate, line(0.5f, Color.White),
            PhotoEdit.Crop(Rect(0f, 0f, 1f, 0.5f)), line(0.5f, Color.Black), line(0.1f, Color.White),
        )
        val together = applyEdits(photo, edits)
        val oneAtATime = edits.fold(photo) { current, edit -> applyEdits(current, listOf(edit)) }
        assertEquals(oneAtATime.width to oneAtATime.height, together.width to together.height)
        for (x in 0 until together.width) for (y in 0 until together.height) {
            assertEquals("pixel $x,$y", oneAtATime.getPixel(x, y), together.getPixel(x, y))
        }
        assertEquals("the photo itself is untouched", Rgb.RED, photo.getPixel(1, 1))
        assertEquals("and its other half too", Rgb.BLUE, photo.getPixel(39, 19))
        println("photo edits: 5 lines in a row at 4096x3072 copied 5x48MiB=${5 * 4096 * 3072 * 4}B -> one 48MiB copy for the run")
    }

    @Test
    fun cornersResizeTheCropAndItsMiddleMovesIt() {
        val reach = Offset(0.1f, 0.1f)
        val area = Rect(0.2f, 0.2f, 0.8f, 0.8f)
        assertEquals(Rect(0.3f, 0.4f, 0.8f, 0.8f), dragCrop(area, Offset(0.2f, 0.2f), Offset(0.1f, 0.2f), reach))
        val small = dragCrop(area, Offset(0.8f, 0.8f), Offset(-1f, -1f), reach)
        assertTrue("never smaller than a tenth", small.width > 0.09f && small.height > 0.09f)
        val moved = dragCrop(area, Offset(0.5f, 0.5f), Offset(1f, -1f), reach)
        assertEquals("stays on the photo", 1f, moved.right, 0.001f)
        assertEquals(0f, moved.top, 0.001f)
        assertEquals(0.6f, moved.width, 0.001f)
    }

    @Test
    fun anOptimizedPhotoIsSmallerAndDoesNotSayWhereItWasTaken() {
        val photo = jpeg(halves(3000, 1500))
        ExifInterface(photo.file).apply {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "52/1,31/1,12/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            saveAttributes()
        }
        assertNotNull(ExifInterface(photo.file).getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        val optimized = checkNotNull(optimizedPhoto(photo.file, photo.mimeType, folder.newFolder()))
        assertEquals("IMG_1.jpg", optimized.name)
        assertNull(ExifInterface(optimized).getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        decodePhoto(optimized, 10_000).let { assertEquals(CHAT_PHOTO_PX to CHAT_PHOTO_PX / 2, it.width to it.height) }
        assertTrue("the original stays", photo.file.exists())
    }

    @Test
    fun whatIsNotACameraPhotoIsSentAsItIs() {
        val photo = jpeg(halves(40, 20))
        assertNull(optimizedPhoto(photo.file, "image/gif", folder.newFolder()))
        assertNull(optimizedPhoto(photo.file, "image/png", folder.newFolder()))
        val broken = File(folder.newFolder(), "x.jpg").apply { writeText("not a photo") }
        assertNull(optimizedPhoto(broken, "image/jpeg", folder.newFolder()))
    }

    @Test
    fun textUnderOnePhotoIsItsCaption() {
        val photo = SharedFile(File("a.jpg"), "a.jpg", "image/jpeg")
        assertEquals(photo, captionedPhoto(listOf(photo), "Look"))
        assertNull("nothing to say", captionedPhoto(listOf(photo), " "))
        assertNull("several photos", captionedPhoto(listOf(photo, photo.copy(name = "b.jpg")), "Look"))
        assertNull("a file", captionedPhoto(listOf(photo.copy(mimeType = "application/pdf")), "Look"))
    }

    @Test
    fun drawingTurningAndUndoing() {
        val photo = jpeg(halves(800, 400))
        var done: SharedFile? = null
        compose.setContent { SendTheme(ThemeChoice.Light) { PhotoEditor(photo, newDir = { File(folder.root, "edited") }, onDone = { done = it }, onDismiss = {}) } }
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(PHOTO_CANVAS_TAG)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Undo").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Green pen").performClick()
        compose.onNodeWithTag(PHOTO_CANVAS_TAG).performTouchInput { swipe(center.copy(x = width * 0.1f), center.copy(x = width * 0.9f)) }
        compose.onNodeWithContentDescription("Undo").assertIsEnabled()
        compose.onNodeWithContentDescription("Rotate").performClick()
        compose.onNodeWithContentDescription("Rotate").performClick()
        compose.onNodeWithContentDescription("Undo").performClick()
        compose.waitForIdle()
        shot("photo-editor")
        compose.onNodeWithText("Done").performClick()
        compose.waitUntil(10_000) { done != null }
        val edited = checkNotNull(done)
        assertEquals("image/jpeg", edited.mimeType)
        val result = decodePhoto(edited.file, 10_000)
        assertEquals("turned once", 400 to 800, result.width to result.height)
        assertTrue("the line went along", isMostly(Rgb.rgb(0x34, 0xA8, 0x53), result.getPixel(200, 200)))
        assertTrue(isMostly(Rgb.RED, result.getPixel(100, 200)))
    }

    @Test
    fun croppingAPhoto() {
        val photo = jpeg(halves(800, 800))
        var done: SharedFile? = null
        compose.setContent { SendTheme(ThemeChoice.Light) { PhotoEditor(photo, newDir = { File(folder.root, "edited") }, onDone = { done = it }, onDismiss = {}) } }
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(PHOTO_CANVAS_TAG)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Crop").performClick()
        // A square photo is as wide as the canvas: its left edge moves to the middle.
        compose.onNodeWithTag(PHOTO_CANVAS_TAG).performTouchInput {
            val top = (height - width) / 2f
            swipe(Offset(4f, top + 4f), Offset(4f + width * 0.55f, top + 4f), durationMillis = 400)
        }
        compose.waitForIdle()
        shot("photo-crop")
        compose.onNodeWithText("Done").performClick()
        compose.waitUntil(10_000) { done != null }
        val result = decodePhoto(checkNotNull(done).file, 10_000)
        assertTrue("about half as wide: ${result.width}", result.width in 300..460)
        assertTrue("as tall: ${result.height}", result.height > 780)
        assertTrue(isMostly(Rgb.BLUE, result.getPixel(result.width - 20, 400)))
    }

    private fun shot(name: String) {
        val dir = System.getProperty("send.screenshots")?.takeIf { it.isNotBlank() } ?: return
        File(dir, "$name.png").apply { parentFile?.mkdirs() }.outputStream().use {
            compose.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
