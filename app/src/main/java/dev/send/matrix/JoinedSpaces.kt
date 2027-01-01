package dev.send.matrix

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.SpaceFilterUpdate
import org.matrix.rustcomponents.sdk.SpaceService
import org.matrix.rustcomponents.sdk.SpaceServiceSpaceFiltersListener
import org.matrix.rustcomponents.sdk.TaskHandle

/** A space this account joined, with everything in it, as a filter for the conversations. */
data class JoinedSpace(
    val id: String,
    val name: String,
    /** What is in the space and in the joined spaces inside it. */
    val roomIds: Set<String>,
    /** The space this one is in; null at the top. Only the first level below the top has filters of its own. */
    val parentId: String? = null,
)

/** One of the SDK's space filters: a top-level space (level 0), or one directly inside the top-level space before it. */
internal data class SpaceLevel(val id: String, val name: String, val level: Int, val descendants: List<String>)

/**
 * Spaces out of the SDK's filters. Its top-level filters hold only what is directly in the space and leave the rest to
 * the level-1 filters behind them; here a space holds what its inner spaces hold too.
 */
internal fun joinedSpaces(levels: List<SpaceLevel>): List<JoinedSpace> {
    val spaces = mutableListOf<JoinedSpace>()
    // What the top space holds so far, gathered in one set: copying the growing set for every space inside it
    // makes a space of many spaces quadratic in what it holds.
    var top = -1
    var held: MutableSet<String>? = null
    fun settle() {
        val gathering = held ?: return
        // The gathering set is handed over as it stands, not copied: nothing gathers into it after this
        // (the next top space starts a set of its own), so the copy only rehashed everything the top
        // space holds, once per space, on every read of the spaces.
        spaces[top] = spaces[top].copy(roomIds = gathering)
        held = null
    }
    for (level in levels) {
        if (level.level == 0 || top < 0) {
            settle()
            top = spaces.size
            held = level.descendants.toMutableSet()
            spaces += JoinedSpace(level.id, level.name, emptySet())
        } else {
            held?.addAll(level.descendants)
            spaces += JoinedSpace(level.id, level.name, level.descendants.toSet(), parentId = spaces[top].id)
        }
    }
    settle()
    return spaces
}

/** Follows the spaces of one signed-in account. */
internal class JoinedSpaces(private val scope: CoroutineScope) {
    private val _spaces = MutableStateFlow<List<JoinedSpace>>(emptyList())
    val spaces: StateFlow<List<JoinedSpace>> = _spaces.asStateFlow()
    private val lock = Mutex()
    @Volatile private var followed: Client? = null
    private var service: SpaceService? = null
    private var handle: TaskHandle? = null

    /** Follows [client]'s spaces from now on; does nothing when it already does. */
    suspend fun follow(client: Client) = lock.withLock {
        if (followed === client) return@withLock
        val spaceService = client.spaceService()
        followed = client
        service = spaceService
        // The changes say what moved in the SDK's list; reading that list again is simpler and it is short.
        handle = spaceService.subscribeToSpaceFilters(object : SpaceServiceSpaceFiltersListener {
            override fun onUpdate(filterUpdates: List<SpaceFilterUpdate>) {
                scope.launch { read(client, spaceService) }
            }
        })
        read(client, spaceService)
    }

    private suspend fun read(client: Client, from: SpaceService) {
        try {
            val levels = from.spaceFilters().map { SpaceLevel(it.spaceRoom.roomId, it.spaceRoom.displayName, it.level.toInt(), it.descendants) }
            if (followed === client) _spaces.value = joinedSpaces(levels)
        } catch (error: Exception) {
            android.util.Log.w("JoinedSpaces", "Spaces could not be read", error)
        }
    }

    /** The session is over. */
    fun close() {
        followed = null
        handle?.close()
        handle = null
        service?.close()
        service = null
        _spaces.value = emptyList()
    }
}
