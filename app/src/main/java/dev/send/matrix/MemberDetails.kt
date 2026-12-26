package dev.send.matrix

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the list shows of a member and has to ask the server for, such as a picture: one after another, so a long list
 * doesn't ask hundreds at once, and without waiting for it. [of] answers with what is known and asks for the rest;
 * [arrived] is told the room once there is something to show.
 */
internal class MemberDetails(
    private val scope: CoroutineScope,
    private val fetch: suspend (roomId: String, userId: String) -> String?,
    private val arrived: (roomId: String) -> Unit,
) {
    private val known = HashMap<Pair<String, String>, String?>()
    private val wanted = ArrayDeque<Pair<String, String>>()
    private var asking = false

    @Synchronized
    fun of(roomId: String, userId: String): String? {
        val key = roomId to userId
        if (key in known) return known[key]
        known[key] = null
        wanted += key
        if (!asking) {
            asking = true
            scope.launch { ask() }
        }
        return null
    }

    private suspend fun ask() {
        while (true) {
            val key = synchronized(this) { wanted.removeFirstOrNull().also { if (it == null) asking = false } } ?: return
            val url = try {
                withTimeoutOrNull(FETCH_MS) { fetch(key.first, key.second) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                null
            } ?: continue
            synchronized(this) { known[key] = url }
            arrived(key.first)
        }
    }

    private companion object {
        const val FETCH_MS = 10_000L
    }
}
