@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.send.matrix

import kotlin.js.Promise

/** resources/alerts.js, which start.js loads before this. */
@JsName("samtalAlerts")
internal external object Alerts {
    fun unread(count: Int)
    fun undecided(): Boolean
    fun ask(): Promise<JsBoolean>
    fun tell(from: String, text: String, key: String, open: () -> Unit)
    fun take(key: String)
}
