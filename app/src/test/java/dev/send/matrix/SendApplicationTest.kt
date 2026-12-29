package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Test

class SendApplicationTest {
    @Test
    fun theBootstrapLineSaysHowMuchOfOnCreateIsRust() {
        // The Rust segments are the prize for moving the bootstrap off the main thread; settings, the app
        // lock and the widget check are what could run beside it. The two must not be muddled together.
        val line = bootstrapLine(
            listOf(
                "loadLibrary" to 120L,
                "androidInit" to 5L,
                "settings" to 10L,
                "initPlatform" to 25L,
                "appLock" to 15L,
                "widget" to 5L,
            ),
            totalMs = 200L,
            detailed = false,
        )
        assertEquals(
            "10WH bootstrap: totalMs=200 rustMs=150 rustPermille=750 detailed=false " +
                "loadLibraryMs=120 androidInitMs=5 settingsMs=10 initPlatformMs=25 appLockMs=15 widgetMs=5",
            line,
        )
    }

    @Test
    fun aBootstrapTooFastToTimeStillSaysSo() {
        val line = bootstrapLine(listOf("loadLibrary" to 0L), totalMs = 0L, detailed = true)
        assertEquals("10WH bootstrap: totalMs=0 rustMs=0 rustPermille=0 detailed=true loadLibraryMs=0", line)
    }
}
