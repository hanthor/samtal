package dev.send.matrix

import org.json.JSONObject

/** `base_url` of `m.homeserver` in a `.well-known/matrix/client` body, or null when absent, blank or oversized. */
internal fun parseWellKnownBaseUrl(body: String): String? {
    val text = body.trim()
    if (text.isEmpty() || text.length > 65536) return null
    return runCatching { JSONObject(text).optJSONObject("m.homeserver")?.optString("base_url")?.trim() }
        .getOrNull()?.takeIf { it.isNotBlank() }
}

/**
 * Why a homeserver couldn't be reached, in the user's terms. [cause] is what Android's own HTTP stack threw for
 * `/_matrix/client/versions` (null when it answered with [status]); [sdkMessage] is the Matrix engine's report.
 */
internal fun explainConnectionFailure(host: String, cause: Throwable?, status: Int?, sdkMessage: String): String {
    val detail = cause?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "HTTP $status"
    val explanation = when {
        cause is javax.net.ssl.SSLHandshakeException || cause is javax.net.ssl.SSLPeerUnverifiedException ||
            cause?.message?.contains("certif", ignoreCase = true) == true || cause?.message?.contains("Trust anchor") == true ->
            "Android doesn't trust $host's certificate. Browsers often hide this: the server may not be sending its intermediate certificate, or the certificate may be for a different name or from a private CA (Android ignores AIA fetching, so the full chain must be served)."
        cause is java.net.UnknownHostException -> "The name $host couldn't be looked up on this device."
        cause is java.net.ConnectException || cause is java.net.SocketTimeoutException || cause is java.net.NoRouteToHostException ->
            "This device couldn't connect to $host (a firewall, or an IPv6 address that doesn't route from here)."
        cause == null && status in 200..399 ->
            "Android reaches $host, but the Matrix engine's TLS client (rustls) couldn't: the server may offer only TLS 1.0/1.1 or RSA-only key exchange, or cut off non-browser clients."
        cause == null -> "$host answers /_matrix/client/versions with HTTP $status, so it may not be a Matrix homeserver at that address."
        else -> "$host couldn't be reached from this device."
    }
    return "$explanation\n\nDetails: $detail\nMatrix engine: $sdkMessage"
}
