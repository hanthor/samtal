@file:OptIn(ExperimentalWasmJsInterop::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.send.matrix

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.window.ComposeViewport
import kotlin.js.Promise
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.await
import kotlinx.coroutines.launch

private fun wanted(): String = js("navigator.languages.join(',')")
internal fun fetchText(address: String): Promise<JsString> = js("fetch(address).then(answer => answer.text())")
private fun fetchBytes(address: String): Promise<JsAny> = js("fetch(address).then(answer => answer.arrayBuffer()).then(bytes => new Int8Array(bytes))")
private fun length(bytes: JsAny): Int = js("bytes.length")
private fun at(bytes: JsAny, index: Int): Byte = js("bytes[index]")
private fun setPageLanguage(language: String): Unit = js("document.documentElement.lang = language")
private fun ready(): Unit = js("document.getElementById('starting')?.remove()")

private suspend fun bytes(address: String): ByteArray {
    val loaded = fetchBytes(address).await<JsAny>()
    return ByteArray(length(loaded)) { at(loaded, it) }
}

@OptIn(DelicateCoroutinesApi::class)
fun main() {
    GlobalScope.launch {
        language = pickLanguage(wanted().split(','))
        setPageLanguage(language)
        texts = lenient.decodeFromString(fetchText("texts/$language.json").await<JsString>().toString())
        webFont = FontFamily(
            listOf("regular" to FontWeight.Normal, "medium" to FontWeight.Medium, "bold" to FontWeight.Bold)
                .map { (name, weight) -> Font("google-sans-$name", bytes("font/google_sans_flex_$name.ttf"), weight) },
        )
        ready()
        listenForFiles()
        // The site's own copies, not Google's server.
        ComposeViewport(configure = { fontFallbackUrl = "noto/" }) { App() }
    }
}
