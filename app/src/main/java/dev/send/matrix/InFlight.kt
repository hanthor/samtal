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

/**
 * One refresh at a time, with at most one more owed: [request] says whether the caller is the
 * one to run it, and asks that arrive while it runs are remembered as a single trailing run
 * rather than each launching its own. The runner loops while [finish] says a trailing run is
 * owed, so a burst of N asks costs at most 2 runs, and the last of them still sees whatever
 * changed during the first.
 */
internal class CoalescedRefresh {
    private var running = false
    private var owed = false

    /** True when the caller should run the refresh now; false when one is running and will run once more. */
    fun request(): Boolean = synchronized(this) {
        if (running) {
            owed = true
            false
        } else {
            running = true
            owed = false
            true
        }
    }

    /** True when asks arrived during the run and it should run once more; otherwise the refresh is done. */
    fun finish(): Boolean = synchronized(this) {
        if (owed) {
            owed = false
            true
        } else {
            running = false
            false
        }
    }
}

/**
 * Work that only needs doing once a key while its answer is being kept: the first caller to
 * [claim] a key does it, and everyone after — including while it is still running — leaves it
 * alone, for as long as the claim is held. A claim whose work fails is [release]d, so the next
 * caller tries again rather than the failure standing; a claim that lands is released when its
 * holder is done with it, or by [clear] when the kept answers go.
 */
internal class FetchedOnce<K> {
    private val claimed = HashSet<K>()

    /** True when the caller is the one to do the work for [key]; false when it is done or under way. */
    fun claim(key: K): Boolean = synchronized(claimed) { claimed.add(key) }

    /** The work for [key] did not land: the next caller may claim it again. */
    fun release(key: K) {
        synchronized(claimed) { claimed.remove(key) }
    }

    /** Nothing is claimed any more, as when the answers the claims guarded are dropped. */
    fun clear() {
        synchronized(claimed) { claimed.clear() }
    }
}
