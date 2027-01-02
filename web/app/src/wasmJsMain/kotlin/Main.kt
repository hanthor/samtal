@file:OptIn(ExperimentalWasmJsInterop::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.send.matrix

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.window.ComposeViewport
import kotlin.js.Promise
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private fun wanted(): String = js("navigator.languages.join(',')")
internal fun fetchText(address: String): Promise<JsString> = js("fetch(address).then(answer => answer.text())")
private fun fetchBytes(address: String): Promise<JsAny> = js("fetch(address).then(answer => answer.arrayBuffer()).then(bytes => new Int8Array(bytes))")
/** start.js starts the fonts coming while the core and the app load; null where it didn't. */
private fun earlyFont(name: String): Promise<JsAny>? = js("globalThis.samtalFonts ? globalThis.samtalFonts[name] : null")
/** start.js likewise starts the texts in the language it picked; null where that isn't [language]. */
private fun earlyTexts(language: String): Promise<JsString>? =
    js("globalThis.samtalTexts && globalThis.samtalTexts.language === language ? globalThis.samtalTexts.texts : null")
private fun setPageLanguage(language: String): Unit = js("document.documentElement.lang = language")
private fun ready(): Unit = js("document.getElementById('starting')?.remove()")

private suspend fun bytes(name: String): ByteArray {
    val loaded = (earlyFont(name) ?: fetchBytes("font/google_sans_flex_$name.ttf")).await<JsAny>()
    return bulkBytes(loaded)
}

@OptIn(DelicateCoroutinesApi::class)
fun main() {
    GlobalScope.launch {
        language = pickLanguage(wanted().split(','))
        setPageLanguage(language)
        // The texts and the three fonts are each a fetch of their own; one after another, the page waits
        // for four round trips in a row before anything is drawn.
        coroutineScope {
            val loadingTexts = async {
                // Started by start.js while the core loaded, where it picked this language; a
                // failure there is fetched anew rather than left to stop the page.
                val early = earlyTexts(language)
                if (early == null) fetchText("texts/$language.json").await<JsString>().toString()
                else try {
                    early.await<JsString>().toString()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    fetchText("texts/$language.json").await<JsString>().toString()
                }
            }
            val weights = listOf("regular" to FontWeight.Normal, "medium" to FontWeight.Medium, "bold" to FontWeight.Bold)
            val loadingFonts = weights.map { (name, _) -> async { bytes(name) } }
            texts = lenient.decodeFromString(loadingTexts.await())
            webFont = FontFamily(weights.mapIndexed { at, (name, weight) -> Font("google-sans-$name", loadingFonts[at].await(), weight) })
        }
        ready()
        listenForFiles()
        // The site's own copies, not Google's server.
        ComposeViewport(configure = { fontFallbackUrl = "noto/" }) { App() }
    }
}
