package dev.send.matrix

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/**
 * Those who ask for the same thing at the same time share one fetch, which stops with the last of them. Keeps nothing:
 * whoever asks after it is done starts a new one.
 */
internal class SharedFetches<K, V>(private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
    private class Fetch<V>(val result: Deferred<V>) {
        var waiting = 0
    }

    private val running = HashMap<K, Fetch<V>>()

    suspend fun get(key: K, fetch: suspend () -> V): V {
        val shared = synchronized(running) {
            val current = running[key]?.takeUnless { it.result.isCompleted }
                ?: Fetch(scope.async(start = CoroutineStart.LAZY) { fetch() }).also { running[key] = it }
            current.also { it.waiting += 1 }
        }
        try {
            return shared.result.await()
        } finally {
            synchronized(running) {
                shared.waiting -= 1
                if (shared.waiting == 0) {
                    shared.result.cancel()
                    if (running[key] === shared) running.remove(key)
                }
            }
        }
    }
}
