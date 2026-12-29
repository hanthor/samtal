package dev.send.matrix

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the list shows of a member and has to ask the server for, such as a picture: a few at a time, so a long list
 * doesn't ask hundreds at once, and without waiting for it. One after another, hundreds of them took minutes to arrive
 * and each arrival showed the whole list anew. [of] answers with what is known and asks for the rest; [arrived] is
 * told the room once there is something to show.
 */
internal class MemberDetails(
    private val scope: CoroutineScope,
    private val fetch: suspend (roomId: String, userId: String) -> String?,
    private val arrived: (roomId: String) -> Unit,
) {
    private val known = HashMap<Pair<String, String>, String?>()
    private val wanted = ArrayDeque<Pair<String, String>>()
    private var asking = 0

    @Synchronized
    fun of(roomId: String, userId: String): String? {
        val key = roomId to userId
        if (key in known) return known[key]
        known[key] = null
        wanted += key
        if (asking < AT_ONCE) {
            asking++
            scope.launch { ask() }
        }
        return null
    }

    /**
     * What is known of a member already, without asking for it: null where nothing is known, whether it was
     * asked for and there was nothing, is still on its way, or was never asked for. [asked] tells those apart.
     * A caller that has a dearer way of finding the same thing out locally peeks first, so that way is only
     * taken while asking the server hasn't already settled it.
     */
    @Synchronized
    fun peek(roomId: String, userId: String): String? = known[roomId to userId]

    /** Whether [of] has been asked for this member, whatever came of it. */
    @Synchronized
    fun asked(roomId: String, userId: String): Boolean = (roomId to userId) in known

    private suspend fun ask() {
        var counted = true
        try {
            while (true) {
                val key = synchronized(this) {
                    wanted.removeFirstOrNull().also {
                        if (it == null) {
                            asking--
                            counted = false
                        }
                    }
                } ?: return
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
        } finally {
            if (counted) {
                // Stopped while others still wait: one of them is asked for by whoever comes next.
                val restart = synchronized(this) {
                    asking--
                    (wanted.isNotEmpty() && asking < AT_ONCE).also { if (it) asking++ }
                }
                if (restart) scope.launch { ask() }
            }
        }
    }

    private companion object {
        const val FETCH_MS = 10_000L

        /** As many as the conversation list itself makes at a time; see `convertInSteps`. */
        const val AT_ONCE = 8
    }
}
