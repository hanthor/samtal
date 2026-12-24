package dev.send.matrix

import dev.send.matrix.calls.Ringback
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class RingbackTest {
    private fun tone(amplitude: Int) = ShortArray(1000) { if (it % 2 == 0) amplitude.toShort() else (-amplitude).toShort() }

    @Test
    fun aLoudClipIsTurnedDownAndAQuietOneOnlySoFarUp() {
        assertTrue(Ringback.level(tone(32000)).maxOf { it.toInt() } <= 3277)
        assertEquals(400, Ringback.level(tone(100)).maxOf { it.toInt() })
        assertEquals(0, Ringback.level(ShortArray(10)).maxOf { it.toInt() })
        // A single spike in quiet sound stays under the peak limit.
        val spiky = ShortArray(10_000) { if (it == 0) 30000 else 50 }
        assertTrue(Ringback.level(spiky).maxOf { it.toInt() } <= Short.MAX_VALUE / 2)
    }

    @Test
    fun theClipIsAPlainWavThatSaysHowLongItIs() {
        val wav = Ringback.wav(ShortArray(Ringback.RATE))
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals(wav.size - 8, ByteBuffer.wrap(wav, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int)
        assertEquals(1000L, Ringback.field("mxc://x/a", wav.size).getLong("duration_ms"))
        assertTrue(Ringback.wav(ShortArray(Ringback.RATE * Ringback.MAX_SECONDS)).size <= Ringback.MAX_BYTES)
    }

    @Test
    fun onlyASmallClipInTheMediaRepositoryIsFetched() {
        assertEquals("mxc://example.org/abc", Ringback.url(JSONObject().put("url", "mxc://example.org/abc").put("size", 1000)))
        assertNull(Ringback.url(null))
        assertNull(Ringback.url(JSONObject().put("url", "https://example.org/clip.mp3")))
        assertNull(Ringback.url(JSONObject().put("url", "mxc://example.org")))
        assertNull(Ringback.url(JSONObject().put("url", "mxc://example.org/a/../b")))
        assertNull(Ringback.url(JSONObject().put("url", "mxc://example.org/abc").put("size", Ringback.MAX_BYTES + 1)))
    }

    @Test
    fun aDownloadStopsAtItsLimit() {
        assertEquals(10, Ringback.readAtMost(ByteArray(10).inputStream(), 10)?.size)
        assertNull(Ringback.readAtMost(ByteArray(11).inputStream(), 10))
    }
}
