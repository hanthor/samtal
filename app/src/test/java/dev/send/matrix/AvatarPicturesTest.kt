package dev.send.matrix

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Avatars decoded at the size they are shown, and kept within a byte bound, not just a count. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class)
class AvatarPicturesTest {

    private fun jpeg(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    @Test
    fun aFullSizePictureIsSampledToTheCircleItFills() {
        // A bridge user's phone photo, sent whole by a server with no thumbnail of it.
        val bytes = jpeg(4000, 3000)
        val whole = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        // The conversation list's 52 dp circle on a 3x screen.
        val listed = checkNotNull(decodeAvatar(bytes, 156))
        println("avatar 4000x3000 whole=${whole.allocationByteCount} listed=${listed.width}x${listed.height}=${listed.allocationByteCount}")
        assertEquals(48_000_000, whole.allocationByteCount)
        assertEquals(250, listed.width)
        assertEquals(188, listed.height)
        assertTrue("listed avatar is ${listed.allocationByteCount} bytes", listed.allocationByteCount <= 400_000)
        assertTrue(whole.allocationByteCount / listed.allocationByteCount >= 100)
        // Even the largest ask (the 512 px cap) stays bounded, whatever the picture.
        val largest = checkNotNull(decodeAvatar(bytes, 512))
        assertEquals(1000, largest.width)
        assertEquals(750, largest.height)
    }

    @Test
    fun aThumbnailAlreadyTheRightSizeDecodesWhole() {
        val thumbnail = checkNotNull(decodeAvatar(jpeg(156, 156), 156))
        assertEquals(156, thumbnail.width)
        assertEquals(156, thumbnail.height)
        assertNull(decodeAvatar("not a picture".toByteArray(), 156))
    }

    @Test
    fun keptAvatarsAreBoundedByBytesAndShownLastGoesLast() {
        val kept = ByteBoundedCache<Int>(maxBytes = 100, maxCount = 96) { it.toLong() }
        kept.put("ada", 60)
        kept.put("grace", 40)
        assertEquals(100L, kept.bytesKept)
        // Showing Ada again makes Grace the eldest, so the next picture pushes Grace out, not Ada.
        assertEquals(60, kept.get("ada"))
        kept.put("linus", 40)
        assertEquals(60, kept.get("ada"))
        assertNull(kept.get("grace"))
        assertEquals(40, kept.get("linus"))
        assertEquals(100L, kept.bytesKept)
    }

    @Test
    fun keptAvatarsAreBoundedByCountAndOneTooBigIsNotKept() {
        val kept = ByteBoundedCache<Int>(maxBytes = 1_000_000, maxCount = 2) { it.toLong() }
        kept.put("ada", 10)
        kept.put("grace", 10)
        kept.put("linus", 10)
        assertEquals(2, kept.size)
        assertNull(kept.get("ada"))
        // Replacing a kept picture recounts it; one over the whole bound is shown but not kept.
        kept.put("grace", 2_000_000)
        assertNull(kept.get("grace"))
        assertEquals(10L, kept.bytesKept)
    }
}
