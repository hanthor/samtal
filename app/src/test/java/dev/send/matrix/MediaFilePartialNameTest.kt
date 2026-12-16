package dev.send.matrix

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Concurrent downloads of one attachment must each write their own partial file (issue #107). */
class MediaFilePartialNameTest {
    @Test
    fun partialFileIsNamedPerDownload() {
        // Unit tests run in the app module's directory.
        val source = File("src/main/java/dev/send/matrix/MatrixRepository.kt").readText()
        assertTrue(
            "mediaFile must give each download its own .part name",
            source.contains("\"\${file.name}.\${java.util.UUID.randomUUID()}.part\""),
        )
        assertFalse(
            "mediaFile must not share one fixed .part name between downloads",
            source.contains("\"\${file.name}.part\""),
        )
    }
}
