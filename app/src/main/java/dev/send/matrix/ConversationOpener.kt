package dev.send.matrix

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Opens conversations in one window, for its main thread. Opening takes a while, and another one may be asked for
 * meanwhile: a notification tapped while the conversation from before is being restored. The last one asked for is
 * the one that shows, and what is on screen (name, messages, where Send goes) always belongs to one conversation.
 */
internal class ConversationOpener {
    /** How many were asked for in this window. */
    var asked = 0
        private set
    private val turn = Mutex()

    /** Returns what [load] got, also when it isn't shown because another conversation was asked for since. */
    suspend fun <T> open(load: suspend () -> T, follow: suspend (T) -> Unit, show: (T) -> Unit): T {
        val mine = ++asked
        val loaded = load()
        turn.withLock {
            if (mine == asked) {
                follow(loaded)
                show(loaded)
            }
        }
        return loaded
    }
}
