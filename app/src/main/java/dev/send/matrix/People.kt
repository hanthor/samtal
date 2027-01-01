package dev.send.matrix

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Someone who is in a room, as the room has them. */
internal data class MetPerson(val userId: String, val name: String?, val avatarUrl: String?)

/** Someone at least one account on this device shares a room with, or whom a homeserver's directory found. */
internal data class KnownPerson(
    val userId: String,
    val name: String,
    val avatarUrl: String? = null,
    /** The conversation with them alone, by account; the one used last comes first. */
    val conversations: Map<String, String> = emptyMap(),
    /** The accounts that are in a room with them. */
    val knownTo: Set<String> = emptySet(),
    /** When something was last said in [conversations]. */
    val lastMillis: Long = 0,
    /** In how many rooms they were met. */
    val shared: Int = 0,
    /** On another network, through a bridge: there is the conversation, but they can't be invited to a group. */
    val bridged: Boolean = false,
    /** The account whose homeserver has [avatarUrl]. */
    val pictureFrom: String? = null,
) {
    fun matches(typed: String): Boolean = typed.isBlank() || name.contains(typed.trim(), ignoreCase = true) || userId.contains(typed.trim(), ignoreCase = true)
}

/** What New chat knows about people, and how it opens a conversation that is there already. */
internal class PeopleSource(
    val known: Flow<List<KnownPerson>>,
    /** Asks the homeservers' directories for a name. */
    val search: suspend (typed: String) -> List<KnownPerson>,
    val open: (accountId: String, roomId: String, name: String) -> Unit = { _, _, _ -> },
    /** Writing to a phone number; null where that isn't offered. */
    val phone: PhoneChats? = null,
)

/** Chats with phone numbers, through the bridges of Beeper accounts. */
internal class PhoneChats(
    /** The bridges a number can be written to. */
    val bridges: suspend () -> PhoneLookup,
    /** Has the chat opened and shows it; a failure is for the user to read. */
    val start: suspend (accountId: String, bridge: PhoneBridge, number: String) -> Unit,
)

/** How a chat with someone starts. */
internal sealed interface ChatStart {
    data class Open(val accountId: String, val roomId: String) : ChatStart
    data class Create(val accountId: String) : ChatStart
    /** Several accounts would do. */
    data class Ask(val accountIds: List<String>) : ChatStart
}

/** From the account that talks to [person] already, or else the one that shares a room with them. [accounts] are those to choose from. */
internal fun startWith(person: KnownPerson?, accounts: List<String>): ChatStart {
    val talking = person?.conversations.orEmpty().filterKeys { it in accounts }
    talking.entries.singleOrNull()?.let { return ChatStart.Open(it.key, it.value) }
    if (talking.isNotEmpty()) return ChatStart.Ask(talking.keys.toList())
    val sharing = accounts.filter { it in person?.knownTo.orEmpty() }.ifEmpty { accounts }
    return sharing.singleOrNull()?.let { ChatStart.Create(it) } ?: ChatStart.Ask(sharing)
}

/** The accounts a group with [members] can be from: those that know all of them, as far as anyone does. */
internal fun accountsForGroup(members: List<KnownPerson>, accounts: List<String>): List<String> =
    accounts.filter { account -> members.all { it.knownTo.isEmpty() || account in it.knownTo } }.ifEmpty { accounts }

/** The people in [rooms] of one account; [members] are those of its groups, by room. Nobody in [hidden] is named. */
internal fun peopleIn(accountId: String, ownId: String?, rooms: List<MatrixRoom>, members: Map<String, List<MetPerson>>, hidden: Set<String> = emptySet()): List<KnownPerson> {
    // One mutable entry per person while the groups are walked, made into a KnownPerson once at the
    // end: copying the entry for every room someone is met in made as many copies as there are
    // memberships (someone in fifty groups, fifty copies), for a count and a picture that may come later.
    class Found(
        val userId: String,
        val name: String,
        var avatarUrl: String?,
        val conversations: Map<String, String>,
        val lastMillis: Long,
        var shared: Int,
        val bridged: Boolean,
    )
    val knownTo = setOf(accountId)
    val found = LinkedHashMap<String, Found>()
    for (room in rooms.filter { it.dmUserId != null }.sortedWith(CHAT_WITH_ORDER)) {
        val userId = room.dmUserId ?: continue
        if (userId == ownId || userId in hidden || userId in found) continue
        found[userId] = Found(userId, room.name, room.avatarUrl, mapOf(accountId to room.id), room.lastTimestampMillis ?: 0, shared = 1, bridged = room.bridge != null)
    }
    for (room in rooms) {
        // Whoever a bridge brings into a group can't be written to on Matrix.
        if (room.dmUserId != null || room.bridge != null) continue
        for (member in members[room.id].orEmpty()) {
            if (member.userId == ownId || member.userId in hidden) continue
            val before = found[member.userId]
            if (before != null) {
                before.shared++
                if (before.avatarUrl == null) before.avatarUrl = member.avatarUrl
            } else {
                found[member.userId] = Found(member.userId, member.name?.ifBlank { null } ?: localPart(member.userId), member.avatarUrl, emptyMap(), 0, shared = 1, bridged = false)
            }
        }
    }
    return found.values.map { KnownPerson(it.userId, it.name, it.avatarUrl, it.conversations, knownTo, it.lastMillis, it.shared, it.bridged, pictureFrom = accountId) }
}

internal fun localPart(userId: String) = userId.removePrefix("@").substringBefore(':')

/**
 * Of the [limit] liveliest [groups], those whose members the phone doesn't already have all of — the only
 * ones worth asking the homeserver about. [members] is who the phone has, by room; a group is complete
 * when that is everyone the conversation list counts as joined or invited. Asking anyway was up to thirty
 * member requests on every New chat opening for answers already here, and a whole-list rebuild behind them.
 * A group whose size isn't known yet is still asked about, and no group beyond the liveliest [limit] is
 * promoted into the asking set, so this only ever asks less than before.
 */
internal fun groupsToAsk(groups: List<MatrixRoom>, members: Map<String, List<MetPerson>>, limit: Int = GROUPS_ASKED_FOR): List<MatrixRoom> =
    groups.sortedByDescending { it.lastTimestampMillis ?: 0 }.take(limit)
        .filter { group -> group.people <= 0 || (members[group.id]?.size ?: 0) < group.people + group.invited }

/**
 * Who the new-chat picker offers for [typed]: people already known, then people only the directory found.
 * Already picked ([members]), the person whose ID is typed in full, and people shown from the phone's
 * contacts are left out, as are bridged people when a group is being made. The needle is trimmed once and
 * membership is by set, where the screen used to walk the picked list for every known person.
 */
internal fun pickerPeople(
    known: List<KnownPerson>,
    directory: List<KnownPerson>,
    knownIds: Set<String>,
    members: Set<String>,
    typed: String,
    contactIds: Set<String>,
    groupMode: Boolean,
): Pair<List<KnownPerson>, List<KnownPerson>> {
    val needle = typed.trim()
    val left = known.filter {
        it.userId !in members && it.userId != needle && it.userId !in contactIds && !(groupMode && it.bridged) &&
            (needle.isEmpty() || it.name.contains(needle, ignoreCase = true) || it.userId.contains(needle, ignoreCase = true))
    }
    val more = directory.filter { it.userId !in knownIds && it.userId !in members && it.userId != needle && it.userId !in contactIds }
    return left to more
}

/** One entry for each person of several accounts: whom one talks to first, the latest on top, then whom one meets most. */
internal fun mergePeople(accounts: List<List<KnownPerson>>): List<KnownPerson> = accounts.flatten().groupBy { it.userId }.map { (_, same) ->
    if (same.size == 1) return@map same.single()
    val byUse = same.sortedByDescending { it.lastMillis }
    val picture = byUse.firstOrNull { it.avatarUrl != null } ?: byUse.first()
    byUse.first().copy(
        avatarUrl = picture.avatarUrl, pictureFrom = picture.pictureFrom, conversations = byUse.fold(emptyMap()) { all, it -> all + it.conversations },
        knownTo = same.flatMapTo(LinkedHashSet()) { it.knownTo }, shared = same.sumOf { it.shared }, bridged = same.any { it.bridged },
    )
}.sortedWith(compareByDescending<KnownPerson> { it.conversations.isNotEmpty() }.thenByDescending { it.lastMillis }.thenByDescending { it.shared }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })

/** Everyone [repositories] share a room with. Conversations come at once, then who is in the groups. */
internal fun knownPeople(context: Context, repositories: List<MatrixRepository>): Flow<List<KnownPerson>> =
    if (repositories.isEmpty()) flowOf(emptyList()) else combine(repositories.map { peopleOf(context, it) }) { mergePeople(it.toList()) }.flowOn(Dispatchers.Default)

private class PeopleRooms(val ownId: String?, val rooms: List<MatrixRoom>, val hidden: Set<String>)

/**
 * [flow] kept for [keepMillis] after its last reader leaves, so reopening New chat shows the people
 * already found instead of walking every group again; the replay goes with it, so nobody is shown
 * people from a session that has since signed out. While it is kept it stays subscribed, so a room
 * joining or leaving in the meantime is still picked up.
 */
internal fun <T> keptForReopen(flow: Flow<T>, scope: CoroutineScope, keepMillis: Long = PEOPLE_CACHE_MS): SharedFlow<T> =
    flow.shareIn(scope, SharingStarted.WhileSubscribed(keepMillis, keepMillis), replay = 1)

private val peopleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
private val peopleByAccount = HashMap<String, SharedFlow<List<KnownPerson>>>()

private fun peopleOf(context: Context, repository: MatrixRepository): Flow<List<KnownPerson>> = synchronized(peopleByAccount) {
    peopleByAccount.getOrPut(repository.accountId) { keptForReopen(peopleFlow(context.applicationContext, repository), peopleScope) }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun peopleFlow(context: Context, repository: MatrixRepository): Flow<List<KnownPerson>> =
    combine(repository.account, repository.joinedRooms, repository.ignoredUsers, repository.trashed, AppLock.get(context).rules) { session, rooms, blocked, trashed, _ ->
        // A locked conversation isn't named here either, nor the person it is with. One pass: this runs on
        // every publish of the list, and the answer is nearly always the same as last time (below).
        val locked = AppLock.rules(repository.accountContext).lockedRooms
        val kept = ArrayList<MatrixRoom>(rooms.size)
        var lockedPeople: MutableSet<String>? = null
        for (room in rooms) {
            if (room.id in locked) room.dmUserId?.let { (lockedPeople ?: HashSet<String>().also { people -> lockedPeople = people }) += it }
            else if (room.id !in trashed && !room.replaced) kept += room
        }
        val hidden = lockedPeople?.let { blocked + it } ?: blocked
        PeopleRooms(session?.userId, kept, hidden)
    }
        // Not again for every message. The key is the count and the xor of what each conversation contributes,
        // not a set of triples of every conversation built on every publish to learn nothing changed; the
        // order of the list doesn't enter it, as a new message only moves a conversation up. A collision
        // leaves the people as they were until the next change that doesn't cancel out.
        .distinctUntilChangedBy { found ->
            var key = found.rooms.size
            for (room in found.rooms) key = key xor room.id.hashCode() xor (room.dmUserId?.hashCode() ?: 0) xor if (room.directByBridge) 1 else 0
            Triple(found.ownId, found.hidden, key)
        }
        .transformLatest { found ->
            val members = HashMap<String, List<MetPerson>>()
            suspend fun show() = emit(peopleIn(repository.accountId, found.ownId, found.rooms, members, found.hidden))
            show()
            val groups = found.rooms.filter { it.dmUserId == null && it.bridge == null }
            if (groups.isEmpty()) return@transformLatest
            // The groups are read together, a few at a time, and shown once they are all in: reading
            // them one after another was a call into the SDK per group in a queue, and showing after
            // every handful of homeserver answers rebuilt the whole list (and merged it, above) each time.
            val gate = Semaphore(PEOPLE_ROOMS_AT_ONCE)
            suspend fun scan(rooms: List<MatrixRoom>, ask: Boolean): List<Pair<String, List<MetPerson>>> = coroutineScope {
                rooms.map { group -> async { gate.withPermit { group.id to repository.peopleInRoom(group.id, ask = ask) } } }.awaitAll()
            }
            var met = false
            for ((roomId, people) in scan(groups, ask = false)) {
                if (people.isNotEmpty()) {
                    members[roomId] = people
                    met = true
                }
            }
            if (met) show()
            // The phone only has those it saw something of; the homeserver is asked for the rest of the
            // smaller, livelier groups — but not for a group whose people are all here already.
            var learned = false
            for ((roomId, people) in scan(groupsToAsk(groups, members), ask = true)) {
                if (people.isNotEmpty() && people != members[roomId]) {
                    members[roomId] = people
                    learned = true
                }
            }
            if (learned) show()
        }.flowOn(Dispatchers.IO)

private const val GROUPS_ASKED_FOR = 30
/** Group memberships read at once: parallel, without a call into the SDK (or a connection) per group. */
private const val PEOPLE_ROOMS_AT_ONCE = 8
/** How long the people found are kept after New chat closes, for the next opening. */
private const val PEOPLE_CACHE_MS = 5 * 60_000L
private const val DIRECTORY_RESULTS = 10

/** What the directories of all [repositories] find; one that can't be asked finds nobody. */
internal suspend fun searchDirectories(repositories: List<MatrixRepository>, typed: String): List<KnownPerson> = coroutineScope {
    mergePeople(
        repositories.map { repository ->
            async {
                try {
                    val blocked = repository.ignoredUsers.value
                    val hidden = repository.joinedRooms.value.filter { it.id in AppLock.rules(repository.accountContext).lockedRooms }.mapNotNull { it.dmUserId }
                    repository.searchPeople(typed, DIRECTORY_RESULTS).filter { it.userId !in blocked && it.userId !in hidden && it.userId != repository.account.value?.userId }
                        .map { KnownPerson(it.userId, it.name?.ifBlank { null } ?: localPart(it.userId), it.avatarUrl, pictureFrom = repository.accountId) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    android.util.Log.i("SendPeople", "A directory could not be searched: ${failure.message}")
                    emptyList()
                }
            }
        }.awaitAll(),
    )
}

/** [people] under [title]; [from] is the account a chat with one of them would be from, where that is to be shown. */
internal fun LazyListScope.peopleSection(title: String, people: List<KnownPerson>, enabled: Boolean, from: (KnownPerson) -> AccountEntry?, onPick: (KnownPerson) -> Unit, modifier: Modifier = Modifier) {
    if (people.isEmpty()) return
    item(key = "header $title") {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = modifier.padding(horizontal = 4.dp, vertical = 12.dp))
    }
    items(people, key = { "$title ${it.userId}" }) { person ->
        PersonRow(person.name, person.userId, enabled, onClick = { onPick(person) }, modifier, from = from(person)) {
            val picture = @Composable { Avatar(name = person.name, size = 48.dp, url = person.avatarUrl) }
            if (person.pictureFrom == null) picture() else OfAccount(person.pictureFrom, picture)
        }
    }
}

@Composable
internal fun PersonRow(name: String, userId: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, from: AccountEntry? = null, picture: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        picture()
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(userId, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (from != null) {
            val label = LocalAccountChoice.current?.labelOf(from.id) ?: from.label
            Box(Modifier.clearAndSetSemantics { contentDescription = str(R.string.from, label) }) { AccountAvatar(from, 24.dp) }
        }
    }
}

/** Asks which of [accountIds] to write from. */
@Composable
internal fun ChooseAccountDialog(accountIds: List<String>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val choice = LocalAccountChoice.current ?: return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(str(R.string.which_account)) },
        text = {
            Column {
                choice.entries.filter { it.id in accountIds }.forEach { entry ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable { onPick(entry.id) }.heightIn(min = 56.dp).padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        AccountAvatar(entry, 36.dp)
                        AccountNames(entry, Modifier.weight(1f))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) } },
    )
}
