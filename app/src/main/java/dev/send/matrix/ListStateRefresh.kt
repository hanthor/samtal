package dev.send.matrix

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** One of the reads made when sync starts; [couldNotBeRead] is logged if it fails. */
internal class ListStateRead(val couldNotBeRead: String, val read: suspend () -> Unit)

/**
 * Runs [reads] together instead of one after another. None of them depends on another's answer — own profile,
 * blocked users, starred messages, chat settings and Trash each land in their own state — but three of them wait
 * on the homeserver, so in a row the list waited for the sum of those round trips (and the two local reads waited
 * behind them); together it waits for the longest one. A read that fails is handed to [onFailure] and leaves the
 * others to land, as the row of try/catches this replaces did; cancelling the caller stops them all.
 *
 * Each read runs on [Dispatchers.IO] rather than the caller's dispatcher: the caller is the repository's
 * single-threaded scope, which would otherwise start them one at a time.
 */
internal suspend fun refreshListStateTogether(reads: List<ListStateRead>, onFailure: (String, Exception) -> Unit) {
    coroutineScope {
        reads.map { read ->
            async(Dispatchers.IO) {
                try {
                    read.read()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    onFailure(read.couldNotBeRead, error)
                }
            }
        }.awaitAll()
    }
}
