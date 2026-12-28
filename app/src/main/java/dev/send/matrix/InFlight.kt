package dev.send.matrix

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/**
 * Requests by key that are already running, shared by everyone who asks for the same key meanwhile: a link
 * preview is asked for by every visible message carrying that link, and each ask on its own was a homeserver
 * request (which fetches the page) plus its picture. The shared request runs in [scope], so one caller going
 * away — its bubble scrolled off — doesn't take the answer from the others; it is forgotten once it lands,
 * leaving whatever cache the caller keeps to answer from then on.
 */
internal class InFlight<K, V>(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val running = HashMap<K, Deferred<V>>()

    suspend fun get(key: K, load: suspend () -> V): V {
        val request = synchronized(running) {
            running[key]?.takeUnless { it.isCompleted }
                ?: scope.async { load() }.also { running[key] = it }
        }
        try {
            return request.await()
        } finally {
            synchronized(running) { if (running[key] === request && request.isCompleted) running.remove(key) }
        }
    }
}
