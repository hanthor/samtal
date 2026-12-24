package dev.send.matrix.calls

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A push that finds Send closed reads the ring over a connection that doesn't exist yet. [request], which needs no
 * sign-in, opens it on the SDK's client while the session is restored. Nothing waits for it, and its failure says
 * nothing that the ring read won't. It is given up after [limitMillis], so that an SDK that goes on retrying doesn't
 * hold the client. With [detailed] logging, [probe] also times a connection of its own.
 */
internal fun CoroutineScope.warmConnection(
    eventId: String,
    timings: CallTimings,
    detailed: Boolean,
    request: suspend () -> Unit,
    probe: suspend () -> Unit,
    limitMillis: Long = WARM_UP_LIMIT_MILLIS,
) {
    // Recorded here, not in the coroutine: that may start only after the restore has got further.
    timings.arrival(eventId, "warm-up sent")
    launch {
        try {
            withTimeoutOrNull(limitMillis) { request() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
        timings.arrival(eventId, "warm-up over")
    }
    if (detailed) launch { probe() }
}

/**
 * Times each part of reaching [homeserver] on a new connection: the name lookup, TCP, TLS and the first response to an
 * unauthenticated request. The lines name neither the server nor anyone, so they also leave out what a failure says.
 */
internal fun probeConnection(homeserver: String, now: () -> Long, log: (String) -> Unit) {
    var part = "address"
    var since = now()
    var socket: Socket? = null
    fun <T> timed(name: String, action: () -> T): T {
        part = name
        since = now()
        return action().also { log("probe: $name ${now() - since} ms") }
    }
    try {
        val url = URI(homeserver)
        val secure = url.scheme == "https"
        val port = if (url.port != -1) url.port else if (secure) 443 else 80
        val address = timed("dns") { InetAddress.getByName(url.host) }
        var open = Socket().also { socket = it }
        open.soTimeout = PROBE_TIMEOUT_MILLIS
        timed("tcp") { open.connect(InetSocketAddress(address, port), PROBE_TIMEOUT_MILLIS) }
        if (secure) {
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(open, url.host, port, true) as SSLSocket
            open = tls.also { socket = it }
            tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            timed("tls") { tls.startHandshake() }
        }
        timed("first response") {
            val path = url.rawPath.orEmpty().trimEnd('/') + "/_matrix/client/versions"
            open.getOutputStream().apply {
                write("GET $path HTTP/1.1\r\nHost: ${url.rawAuthority}\r\nConnection: close\r\n\r\n".toByteArray())
                flush()
            }
            check(open.getInputStream().read() != -1)
        }
    } catch (failure: Exception) {
        log("probe: $part failed after ${now() - since} ms (${failure.javaClass.simpleName})")
    } finally {
        runCatching { socket?.close() }
    }
}

private const val WARM_UP_LIMIT_MILLIS = 10_000L
private const val PROBE_TIMEOUT_MILLIS = 10_000
