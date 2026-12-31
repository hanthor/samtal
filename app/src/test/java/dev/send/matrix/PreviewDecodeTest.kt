package dev.send.matrix

import android.graphics.Bitmap
import android.graphics.drawable.AnimatedImageDrawable
import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Picture previews decoded at the size they are shown at, not the size of a bubble everywhere. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class)
class PreviewDecodeTest {
    @get:Rule val folder = TemporaryFolder()

    private fun picture(name: String, width: Int, height: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG): File =
        folder.newFile(name).also { file ->
            file.outputStream().use { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(format, 90, it) }
        }

    @Test
    fun aPreviewIsExactlyTheSizeAskedFor() {
        // Power-of-two sampling alone kept this 1000 px picture whole for a 720 px bubble, and for
        // an 85 dp grid cell alike.
        val photo = picture("photo.jpg", 1000, 750)
        val bubble = checkNotNull(decodePreview(photo, BUBBLE_PREVIEW_PX))
        assertEquals(720, bubble.width)
        assertEquals(540, bubble.height)
        val cell = checkNotNull(decodePreview(photo, GRID_PREVIEW_PX))
        assertEquals(256, cell.width)
        assertEquals(192, cell.height)
        println(
            "preview 1000x750 bubble=${bubble.width}x${bubble.height}=${bubble.allocationByteCount}B " +
                "cell=${cell.width}x${cell.height}=${cell.allocationByteCount}B " +
                "16 cells=${16L * cell.allocationByteCount}B vs 16 at bubble size=${16L * bubble.allocationByteCount}B",
        )
        assertTrue(bubble.allocationByteCount / cell.allocationByteCount >= 7)
        // A picture already smaller than its place is never scaled up.
        val small = checkNotNull(decodePreview(picture("small.jpg", 200, 100), BUBBLE_PREVIEW_PX))
        assertEquals(200, small.width)
        assertEquals(100, small.height)
        assertNull(decodePreview(folder.newFile("not-a-picture.jpg").apply { writeText("no") }, GRID_PREVIEW_PX))
    }

    @Test
    fun anAnimatedPictureDecodesAtCellSize() {
        // A 720x720 two-frame GIF, as a pack GIF arrives; in the grid it fills an ~85 dp cell.
        val gif = folder.newFile("pack.gif").apply { writeBytes(Base64.getDecoder().decode(PACK_GIF)) }
        val cell = checkNotNull(decodeAnimated(gif, GRID_PREVIEW_PX))
        assertTrue(cell is AnimatedImageDrawable)
        assertEquals(GRID_PREVIEW_PX, cell.intrinsicWidth)
        assertEquals(GRID_PREVIEW_PX, cell.intrinsicHeight)
        val bubble = checkNotNull(decodeAnimated(gif, BUBBLE_PREVIEW_PX))
        assertEquals(BUBBLE_PREVIEW_PX, bubble.intrinsicWidth)
        println("gif 720x720 cell=${cell.intrinsicWidth}x${cell.intrinsicHeight} bubble=${bubble.intrinsicWidth}x${bubble.intrinsicHeight}")
    }

    @Test
    fun aStillWebPIsKnownFromItsHeaderAndAnAnimatedOnePassesThrough() {
        // Only the VP8X flags byte (offset 20) says animated; alpha (0x10) alone is a still
        // sticker, and a simple VP8/VP8L file has no flags byte to read.
        fun header(chunk: String, flags: Int) =
            "RIFF".toByteArray() + byteArrayOf(0, 0, 0, 0) + "WEBP".toByteArray() +
                chunk.toByteArray() + byteArrayOf(10, 0, 0, 0, flags.toByte(), 0, 0)
        assertTrue(isAnimatedWebP(header("VP8X", 0x12)))
        assertFalse(isAnimatedWebP(header("VP8X", 0x10)))
        assertFalse(isAnimatedWebP(header("VP8L", 0x02)))
        assertFalse(isAnimatedWebP(header("VP8 ", 0x02)))
        assertFalse(isAnimatedWebP(header("VP8X", 0x12).copyOf(20)))
        assertFalse(isAnimatedWebP("not a webp at all........".toByteArray()))

        // A real still WebP at sticker size: known still from 21 bytes, then decoded once at
        // the size shown (and kept in the bitmap cache by the caller), not as a drawable afresh
        // on every visit. A real animated WebP is known animated and still plays.
        val pixels = IntArray(512 * 512) { index ->
            val x = index % 512
            val y = index / 512
            android.graphics.Color.argb(255, (x + y) % 256, (x * 2) % 256, (y * 2) % 256)
        }
        val still = folder.newFile("sticker.webp").also { file ->
            file.outputStream().use {
                Bitmap.createBitmap(pixels, 512, 512, Bitmap.Config.ARGB_8888)
                    .compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, it)
            }
        }
        assertFalse(isAnimatedWebP(still))
        val decoded = checkNotNull(decodePreview(still, 512))
        assertEquals(512, decoded.width)
        assertEquals(512, decoded.height)
        val animated = folder.newFile("animated.webp").apply {
            writeBytes(Base64.getDecoder().decode(ANIMATED_WEBP))
        }
        assertTrue(isAnimatedWebP(animated))
        assertTrue(decodeAnimated(animated, GRID_PREVIEW_PX) is AnimatedImageDrawable)
        println(
            "webp sticker 512x512 file=${still.length()}B bitmap=${decoded.allocationByteCount}B " +
                "sniff=21B; animated file=${animated.length()}B passes through",
        )
    }

    @Test
    fun aLinkPreviewImageIsDecodedOnceAndThenKept() = runBlocking {
        // A typical og:image at the card's 560 px: 560x294x4 = 658,560 B (~0.63 MiB) that every
        // scroll back to the card used to allocate and decode afresh.
        val image = picture("link-preview.jpg", 1120, 588)
        assertNull(cachedLinkPreviewImage(image))
        val first = checkNotNull(linkPreviewImage(image))
        assertEquals(560, first.width)
        assertEquals(294, first.height)
        // Kept, so the next card composition seeds synchronously instead of decoding again.
        val kept = checkNotNull(cachedLinkPreviewImage(image))
        assertEquals(first.width, kept.width)
        assertEquals(first.height, kept.height)
        // Even with the file gone, the kept bitmap is what shows: no second decode happened.
        assertTrue(image.delete())
        val again = checkNotNull(linkPreviewImage(image))
        assertEquals(560, again.width)
        assertEquals(294, again.height)
        // A picture that will not decode is not kept, so it is retried next time, as before.
        val broken = folder.newFile("broken-preview.jpg").apply { writeText("no") }
        assertNull(linkPreviewImage(broken))
        assertNull(cachedLinkPreviewImage(broken))
        println("link preview 1120x588 decoded=${first.width}x${first.height}=${first.width * first.height * 4}B, then kept")
    }

    @Test
    fun previewSizeKeepsTheShape() {
        assertEquals(256 to 192, previewSize(1000, 750, 256))
        assertEquals(192 to 256, previewSize(750, 1000, 256))
        assertEquals(200 to 100, previewSize(200, 100, 720))
        assertEquals(720 to 720, previewSize(720, 720, 720))
        // A very wide picture still gets a side, never zero.
        assertEquals(256 to 1, previewSize(10_000, 10, 256))
    }
}

/** 720×720, two solid frames, 100 ms apart. */
private val PACK_GIF =
    "R0lGODlh0ALQAoEAAMgeHgAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQACgAAACwAAAAA0ALQAgAI/wABCBxIsKDBgwgT" +
    "KlzIsKHDhxAjSpxIsaLFixgzatzIsaPHjyBDihxJsqTJkyhTqlzJsqXLlzBjypxJs6bNmzhz6tzJs6fPn0CDCh1KtKjRo0iTKl3K" +
    "tKnTp1CjSp1KtarVq1izat3KtavXr2DDih1LtqzZs2jTql3Ltq3bt3Djyp1Lt67du3jz6t3Lt6/fv4ADCx5MuLDhw4gTK17MuLHj" +
    "x5AjS55MubLly5gza97MubPnz6BDix5NurTp06hTq17NurXr17Bjy55Nu7bt27hz697Nu7fv38CDCx9OvLjx48iTK1/OvLnz59Cj" +
    "S59Ovbr169iza9/Ovbv37+DDi/8fT768+fPo06tfz769+/fw48ufT7++/fv48+vfz7+///8ABijggAQWaOCBCCao4IIMNujggxBG" +
    "KOGEFFZo4YUYZqjhhhx26OGHIIYo4ogklmjiiSimqOKKLLbo4oswxijjjDTWaOONOOao44489ujjj0AGKeSQRBZp5JFIJqnkkkw2" +
    "6eSTUEYp5ZRUVmnllVhmqeWWXHbp5ZdghinmmGSWaeaZaKap5ppstunmm3DGKeecdNZp55145qnnnnz26eefgAYq6KCEFmrooYgm" +
    "quiijDbq6KOQRirppJRWaumlmGaq6aacdurpp6CGKuqopJZq6qmopqrqqqy26uqrsMb/KuustNZq66245qrrrrz26uuvwAYr7LDE" +
    "Fmvsscgmq+yyzDbr7LPQRivttNRWa+212Gar7bbcduvtt+CGK+645JZr7rnopqvuuuy26+678MYr77z01mvvvfjmq+++/Pbr778A" +
    "ByzwwAQXbPDBCCes8MIMN+zwwxBHLPHEFFds8cUYZ6zxxhx37PHHIIcs8sgkl2zyySinrPLKLLfs8sswxyzzzDTXbPPNOOes8848" +
    "9+zzz0AHLfTQRBdt9NFIJ6300kw37fTTUEct9dRUV2311VhnrfXWXHft9ddghy322GSXbfbZaKet9tpst+3223DHLffcdNdt9914" +
    "56333nz3/+3334AHLvjghBdu+OGIJ6744ow37vjjkEcu+eSUV2755ZhnrvnmnHfu+eeghy766KSXbvrpqKeu+uqst+7667DHLvvs" +
    "tNdu++2456777rz37vvvwAcv/PDEF2/88cgnr/zyzDfv/PPQRy/99NRXb/312Gev/fbcd+/99+CHL/745Jdv/vnop6/++uy37/77" +
    "8Mcv//z012///fjnr//+/Pfv//8ADKAAB0jAAhrwgAhMoAIXyMAGOvCBEIygBCdIwQpa8IIYzKAGN8jBDnrwgyAMoQhHSMISmvCE" +
    "KEyhClfIwha68IUwjKEMZ0jDGtrwhjjMoQ53yMMe+vCHQAyiEP+HSMQiGvGISEyiEpfIxCY68YlQjKIUp0jFKlrxiljMoha3yMUu" +
    "evGLYAyjGMdIxjKa8YxoTKMa18jGNrrxjXCMoxznSMc62vGOeMyjHvfIxz768Y+ADKQgB0nIQhrykIhMpCIXychGOvKRkIykJCdJ" +
    "yUpa8pKYzKQmN8nJTnryk6AMpShHScpSmvKUqEylKlfJyla68pWwjKUsZ0nLWtrylrjMpS53ycte+vKXwAymMIdJzGIa85jITKYy" +
    "l8nMZjrzmdCMpjSnSc1qWvOa2MymNrfJzW5685vgDKc4x0nOcprznOhMpzrXyc52uvOd8IynPOdJz3ra8574zOf6AgIAIfkEAQoA" +
    "AQAsAAAAANAC0AKBHh7IAAAAAAAAAAAACP8AAQgcSLCgwYMIEypcyLChw4cQI0qcSLGixYsYM2rcyLGjx48gQ4ocSbKkyZMoU6pc" +
    "ybKly5cwY8qcSbOmzZs4c+rcybOnz59AgwodSrSo0aNIkypdyrSp06dQo0qdSrWq1atYs2rdyrWr169gw4odS7as2bNo06pdy7at" +
    "27dw48qdS7eu3bt48+rdy7ev37+AAwseTLiw4cOIEytezLix48eQI0ueTLmy5cuYM2vezLmz58+gQ4seTbq06dOoU6tezbq169ew" +
    "Y8ueTbu27du4c+vezbu379/AgwsfTry48ePIkytfzry58+fQo0ufTr269evYs2vfzr279+/gw4v/H0++vPnz6NOrX8++vfv38OPL" +
    "n0+/vv37+PPr38+/v///AAYo4IAEFmjggQgmqOCCDDbo4IMQRijhhBRWaOGFGGao4YYcdujhhyCGKOKIJJZo4okopqjiiiy26OKL" +
    "MMYo44w01mjjjTjmqOOOPPbo449ABinkkEQWaeSRSCap5JJMNunkk1BGKeWUVFZp5ZVYZqnlllx26eWXYIYp5phklmnmmWimqeaa" +
    "bLbp5ptwxinnnHTWaeedeOap55589unnn4AGKuighBZq6KGIJqrooow26uijkEYq6aSUVmrppZhmqummnHbq6aeghirqqKSWauqp" +
    "qKaq6qqsturqq7DG/yrrrLTWauutuOaq66689urrr8AGK+ywxBZr7LHIJqvsssw26+yz0EYr7bTUVmvttdhmq+223Hbr7bfghivu" +
    "uOSWa+656Kar7rrstuvuu/DGK++89NZr77345qvvvvz26++/AAcs8MAEF2zwwQgnrPDCDDfs8MMQRyzxxBRXbPHFGGes8cYcd+zx" +
    "xyCHLPLIJJds8skop6zyyiy37PLLMMcs88w012zzzTjnrPPOPPfs889ABy300EQXbfTRSCet9NJMN+3001BHLfXUVFdt9dVYZ631" +
    "1lx37fXXYIct9thkl2322WinrfbabLft9ttwxy333HTXbffdeOet99589//t99+ABy744IQXbvjhiCeu+OKMN+7445BHLvnklFdu" +
    "+eWYZ6755px37vnnoIcu+uikl2766ainrvrqrLfu+uuwxy777LTXbvvtuOeu++689+7778AHL/zwxBdv/PHIJ6/88sw37/zz0Ecv" +
    "/fTUV2/99dhnr/323Hfv/ffghy/++OSXb/756Kev/vrst+/++/DHL//89Ndv//3456///vz37///AAygAAdIwAIa8IAITKACF8jA" +
    "BjrwgRCMoAQnSMEKWvCCGMygBjfIwQ568IMgDKEIR0jCEprwhChMoQpXyMIWuvCFMIyhDGdIwxra8IY4zKEOd8jDHvrwh0AMohD/" +
    "h0jEIhrxiEhMohKXyMQmOvGJUIyiFKdIxSpa8YpYzKIWt8jFLnrxi2AMoxjHSMYymvGMaEyjGtfIxja68Y1wjKMc50jHOtrxjnjM" +
    "ox73yMc++vGPgAykIAdJyEIa8pCITKQiF8nIRjrykZCMpCQnSclKWvKSmMykJjfJyU568pOgDKUoR0nKUprylKhMpSpXycpWuvKV" +
    "sIylLGdJy1ra8pa4zKUud8nLXvryl8AMpjCHScxiGvOYyEymMpfJzGY685nQjKY0p0nNalrzmtjMpja3yc1uevOb4AynOMdJznKa" +
    "85zoTKc618nOdrrznfCMpzznSc962vOe+Mzn+gICADs="

/** 64×64, two solid frames (red, then blue), 100 ms apart. */
private val ANIMATED_WEBP =
    "UklGRv4AAABXRUJQVlA4WAoAAAACAAAAPwAAPwAAQU5JTQYAAAAAAAAAAABBTk1GagAAAAAAAAAAAD8AAD8AAGQAAAJWUDggUgAAALAEAJ0BKkAAQAA+bTaZSSQjIqEiCACADYlpBigAmQH4AAiBktlWJj2n15tXQAAA/vCbQ//+QXLC65Gv//yA/5Af8gP/5AflTZnMXkaKqgnwgABBTk1GYAAAAAAAAAAAAD8AAD8AAGQAAABWUDggSAAAANQDAJ0BKkAAQAA+bTKSSQIgAADYlpBigAmQAH8a7wgaXCU6mLaPgAD++R3b//5Af/5Af/5Af/yA//4hd7Ic/B3ab9u+3IAAAA=="
