package dev.send.matrix

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.captureToImage
import java.io.File

/** With `-PsendScreenshots=<folder>`, saves what the first window shows as `<name>.png` there. */
internal fun saveScreenshot(compose: SemanticsNodeInteractionsProvider, name: String) {
    val folder = System.getProperty("send.screenshots")?.takeIf { it.isNotBlank() } ?: return
    val file = File(folder, "$name.png").apply { parentFile?.mkdirs() }
    val root = compose.onAllNodes(SemanticsMatcher("is root") { it.isRoot })[0]
    file.outputStream().use { root.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}
