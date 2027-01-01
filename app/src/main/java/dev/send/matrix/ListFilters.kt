package dev.send.matrix

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.Workspaces
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The ways to narrow down the conversations. One filter of each kind can be on; a conversation has to match them all. */
internal enum class FilterKind(val icon: ImageVector?) {
    State(null),
    Space(Icons.Outlined.Workspaces),
    Label(Icons.AutoMirrored.Outlined.Label),
    Network(null),
}

/** One filter, shown as a chip. [id] tells it from the others of its [kind]. */
internal data class ListFilter(
    val kind: FilterKind,
    val id: String,
    val label: String,
    /** For a network, whose mark the chip shows. */
    val network: BridgedNetwork? = null,
)

/** What the search can be narrowed to in every account. */
internal enum class StateFilter(@StringRes private val labelRes: Int) { Unread(R.string.unread_2), Starred(R.string.starred), Groups(R.string.groups),
    ;

    val label: String get() = str(labelRes)
}

/**
 * What the filters go by, besides the conversations themselves. Nothing in it belongs to one account, so the lists of
 * several can be put together.
 */
internal data class ListGroups(
    val spaces: List<JoinedSpace> = emptyList(),
    val labels: List<ListLabel> = emptyList(),
    /** The networks that conversations are bridged to, one of each. */
    val networks: List<BridgedNetwork> = emptyList(),
)

/** The networks among [rooms], by name: the first of each, counted in place rather than listed first. */
internal fun listNetworks(rooms: List<MatrixRoom>): List<BridgedNetwork> {
    val seen = HashSet<String>()
    val networks = ArrayList<BridgedNetwork>()
    for (room in rooms) {
        val bridge = room.bridge ?: continue
        if (seen.add(bridge.id)) networks += bridge
    }
    return if (networks.size < 2) networks else networks.sortedBy { it.name.lowercase() }
}

/** The filters that are on, by kind. */
internal data class FilterSelection(val ids: Map<FilterKind, String> = emptyMap()) {
    val isEmpty: Boolean get() = ids.isEmpty()

    operator fun contains(filter: ListFilter): Boolean = ids[filter.kind] == filter.id

    fun toggle(filter: ListFilter): FilterSelection = FilterSelection(if (filter in this) ids - filter.kind else ids + (filter.kind to filter.id))

    /** Without filters whose space, label or network is gone: their chip is gone too, so nobody could turn them off. */
    fun among(groups: ListGroups): FilterSelection = FilterSelection(
        ids.filter { (kind, id) ->
            when (kind) {
                FilterKind.State -> true
                FilterKind.Space -> groups.spaces.any { it.id == id }
                FilterKind.Label -> groups.labels.any { it.tag == id && it.conversations > 0 }
                FilterKind.Network -> groups.networks.any { it.id == id }
            }
        },
    )

    fun matches(room: MatrixRoom, groups: ListGroups, starredRoomIds: Set<String> = emptySet()): Boolean =
        resolved(groups).matches(room, starredRoomIds)

    /**
     * This selection with what it goes by worked out once, for narrowing a whole list: resolving the chosen
     * space (and the state filter's name) again for every conversation scanned every space per conversation
     * — modelled at 2,777 conversations in 19 spaces, some 52,763 space comparisons where one scan of the
     * 19 and a hash lookup per conversation do.
     */
    fun resolved(groups: ListGroups): ResolvedFilterSelection = ResolvedFilterSelection(ids, groups)

    companion object {
        /** Saves the filters over a rotation or a restart of the app's process. */
        val Saver: Saver<MutableState<FilterSelection>, Any> = androidx.compose.runtime.saveable.listSaver(
            save = { state -> state.value.ids.flatMap { (kind, id) -> listOf(kind.name, id) } },
            restore = { saved -> mutableStateOf(FilterSelection(saved.chunked(2).associate { (kind, id) -> FilterKind.valueOf(kind) to id })) },
        )
    }
}

/** A [FilterSelection] resolved against the groups once; see [FilterSelection.resolved]. */
internal class ResolvedFilterSelection(ids: Map<FilterKind, String>, groups: ListGroups) {
    private val state = ids[FilterKind.State]?.let { StateFilter.valueOf(it) }
    // The chosen space's rooms, as they stand when there is one such space; several spaces sharing the ID
    // (the same space seen by several accounts, before they are merged) hold what any of them holds, as
    // the per-conversation scan this replaces had it. A space that is gone holds nothing.
    private val spaceRoomIds: Set<String>? = ids[FilterKind.Space]?.let { id ->
        val chosen = groups.spaces.filter { it.id == id }
        when (chosen.size) {
            0 -> emptySet()
            1 -> chosen[0].roomIds
            else -> chosen.flatMapTo(HashSet()) { it.roomIds }
        }
    }
    private val label = ids[FilterKind.Label]
    private val network = ids[FilterKind.Network]

    val isEmpty: Boolean = ids.isEmpty()

    fun matches(room: MatrixRoom, starredRoomIds: Set<String> = emptySet()): Boolean {
        val stateMatches = when (state) {
            null -> true
            StateFilter.Unread -> room.isUnread
            StateFilter.Starred -> room.id in starredRoomIds
            StateFilter.Groups -> !room.direct
        }
        return stateMatches &&
            (spaceRoomIds == null || room.id in spaceRoomIds) &&
            (label == null || label in room.labels) &&
            (network == null || room.bridge?.id == network)
    }

    /** Whether [room], in any account that has it, matches: in place, without listing its copies first. */
    fun matchesAnyCopy(room: MatrixRoom, starredRoomIds: Set<String> = emptySet()): Boolean =
        isEmpty || matches(room, starredRoomIds) || room.alsoIn.any { matches(it, starredRoomIds) }
}

/** Whether [room], in any account that has it, matches: in place, without listing its copies first. */
internal fun FilterSelection.matchesAnyCopy(room: MatrixRoom, groups: ListGroups, starredRoomIds: Set<String> = emptySet()): Boolean =
    resolved(groups).matchesAnyCopy(room, starredRoomIds)

/**
 * The [inbox] narrowed by what was typed and the filters on. Split from deriving the inbox itself, which
 * only cares whether anything was typed: keyed together, every keystroke re-derived the whole inbox
 * (thousands of conversations) to change only this narrowing.
 */
internal fun visibleConversations(
    inbox: List<MatrixRoom>, query: String, filter: FilterSelection, groups: ListGroups, starredRoomIds: Set<String> = emptySet(),
): List<MatrixRoom> {
    if (query.isBlank() && filter.isEmpty) return inbox
    val trimmed = query.trim()
    val resolved = filter.resolved(groups)
    return inbox.filter { room ->
        (trimmed.isEmpty() || room.name.contains(trimmed, ignoreCase = true)) && resolved.matchesAnyCopy(room, starredRoomIds)
    }
}

/**
 * The conversations a message search may show hits from, by ID: archived ones too, blocked and trashed
 * ones not. Nothing is built while [wanted] is false — with the search closed this was a map of every
 * conversation rebuilt on every publish of the list, for hits nobody was looking at.
 */
internal fun searchableConversations(
    rooms: List<MatrixRoom>, blockedUserIds: Set<String>, trashedRoomIds: Set<String>,
    filter: FilterSelection, groups: ListGroups, starredRoomIds: Set<String> = emptySet(), wanted: Boolean,
): Map<String, MatrixRoom> =
    if (!wanted) emptyMap()
    else filter.resolved(groups).let { resolved ->
        rooms.filter { room ->
            room.id !in trashedRoomIds && (room.dmUserId == null || room.dmUserId !in blockedUserIds) &&
                resolved.matchesAnyCopy(room, starredRoomIds)
        }.associateBy { it.id }
    }

@Composable
internal fun rememberFilterSelection(): MutableState<FilterSelection> =
    rememberSaveable(saver = FilterSelection.Saver) { mutableStateOf(FilterSelection()) }

/** The search's own filters, before those of [groupFilters]. */
internal val StateFilters: List<ListFilter> = StateFilter.entries.map { ListFilter(FilterKind.State, it.name, it.label) }

/** The filters this account's conversations offer. The spaces inside a space show once that space is chosen. */
internal fun groupFilters(groups: ListGroups, selection: FilterSelection): List<ListFilter> {
    val chosen = groups.spaces.firstOrNull { it.id == selection.ids[FilterKind.Space] }
    val spaces = groups.spaces.filter { it.parentId == null || it.parentId == chosen?.id || it.parentId == chosen?.parentId }
        .distinctBy { it.id }
        .map { ListFilter(FilterKind.Space, it.id, it.name) }
    return spaces + groups.labels.filter { it.conversations > 0 }.map { ListFilter(FilterKind.Label, it.tag, it.name) } +
        groups.networks.map { ListFilter(FilterKind.Network, it.id, it.name, it) }
}

/** The [filters] in a row that scrolls sideways. */
@Composable
internal fun FilterChips(
    filters: List<ListFilter>,
    selection: FilterSelection,
    onSelection: (FilterSelection) -> Unit,
    modifier: Modifier = Modifier,
    /** After the last chip. */
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        filters.forEach { filter ->
            FilterChip(
                selected = filter in selection,
                onClick = { onSelection(selection.toggle(filter)) },
                label = { Text(filter.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp)) },
                leadingIcon = filter.kind.icon?.let { icon -> { Icon(icon, contentDescription = null, Modifier.size(FilterChipDefaults.IconSize)) } }
                    ?: filter.network?.let { network -> { NetworkMark(network, FilterChipDefaults.IconSize, described = false) } },
                shape = CircleShape,
            )
        }
        trailing()
    }
}
