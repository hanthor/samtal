@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.send.matrix

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlin.js.Promise

/** resources/files.js, which start.js loads before this. */
@JsName("samtalFiles")
internal external object Files {
    fun pick(): Promise<JsArray<JsFile>>
    fun onFiles(take: (JsArray<JsFile>) -> Unit)
    fun small(data: JsAny, longest: Int): Promise<JsAny>
    fun prepare(file: JsFile): Promise<PreparedFile>
    fun save(data: JsAny, name: String, mime: String?)
    fun show(kind: String, data: JsAny, name: String, mime: String?, saveText: String, closeText: String)
}

internal external interface JsFile : JsAny {
    val name: String
    val type: String
    val size: Double
}

internal external interface PreparedFile : JsAny {
    val name: String
    val mime: String
    val bytes: JsAny
    val width: Int
    val height: Int
}

/** A file waiting in the composer. */
internal class Picked(val file: JsFile) {
    val name: String get() = file.name
    val picture: Boolean get() = file.type.startsWith("image/")
    val size: String get() = fileSize(file.size)
}

internal fun JsArray<JsFile>.picked(): List<Picked> = (0 until length).mapNotNull { at -> get(at)?.let(::Picked) }

private var takeFiles: ((List<Picked>) -> Unit)? = null

/** Has files dropped on the page or pasted into it go to the conversation that is open; once, when the app starts. */
internal fun listenForFiles() = Files.onFiles { files -> takeFiles?.invoke(files.picked()) }

@Composable
internal fun DroppedFiles(take: (List<Picked>) -> Unit) {
    val current by rememberUpdatedState(take)
    DisposableEffect(Unit) {
        val mine: (List<Picked>) -> Unit = { current(it) }
        takeFiles = mine
        onDispose { if (takeFiles === mine) takeFiles = null }
    }
}

private fun size(language: String, value: Double, unit: String): String =
    js("new Intl.NumberFormat(language, {style: 'unit', unit: unit, unitDisplay: unit === 'byte' ? 'long' : 'short', maximumFractionDigits: 1}).format(value)")

internal fun fileSize(bytes: Double): String = when {
    bytes < 1_000 -> size(language, bytes, "byte")
    bytes < 1_000_000 -> size(language, bytes / 1_000, "kilobyte")
    else -> size(language, bytes / 1_000_000, "megabyte")
}

internal fun copyText(text: String): Unit = js("{ navigator.clipboard?.writeText(text).catch(() => {}); }")
