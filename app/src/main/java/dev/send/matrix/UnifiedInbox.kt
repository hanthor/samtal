package dev.send.matrix

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** One account's part of the inbox, with the room IDs it knows. */
internal data class AccountInbox(
    val accountId: String,
    val rooms: List<MatrixRoom> = emptyList(),
    val blocked: Set<String> = emptySet(),
    val trashed: Map<String, TrashEntry> = emptyMap(),
    val muted: Set<String> = emptySet(),
    val starred: Set<String> = emptySet(),
    val settings: Map<String, ChatSettings> = emptyMap(),
    val drafts: Map<String, String> = emptyMap(),
    val requests: List<MessageRequest> = emptyList(),
    val spaces: List<JoinedSpace> = emptyList(),
    val labelSettings: Map<String, LabelSettings> = emptyMap(),
    /** See [NudgeSettings.dismissed]. */
    val dismissedNudges: Map<String, Long> = emptyMap(),
    /** Conversations with a message that waits to be sent. */
    val scheduled: Set<String> = emptySet(),
)

/**
 * The conversations of every account as one list. Rooms go by their [accountKey], also one that two accounts are in: each
 * has its own marks and settings for it. [oneRowPerRoom] makes one row of them where they are shown.
 */
internal data class UnifiedInbox(
    /** By their latest message, newest first. What depends on the time, such as snoozes, [withSnoozes] adds. */
    val rooms: List<MatrixRoom>,
    val trashed: Map<String, TrashEntry>,
    val muted: Set<String>,
    val starred: Set<String>,
    val settings: Map<String, ChatSettings>,
    val drafts: Map<String, String>,
    val requests: List<MessageRequest>,
    /** Requests from someone the invited account already has a conversation with. */
    val knownRequests: Set<String>,
    /**
     * A space two accounts are in, a label both use and a network both are bridged to is one filter for the
     * conversations of both. What a label does is each account's own, so labels are changed in its own list.
     */
    val groups: ListGroups,
    val dismissedNudges: Map<String, Long>,
    val scheduled: Set<String>,
    /** The locked conversations, for the list of those only; nothing above names or counts them, except [requests] into them. */
    val locked: List<MatrixRoom> = emptyList(),
)

/** [lockedRooms] as in [AppLock]: by [accountKey], since one account may lock what another in the same room doesn't. */
internal fun mergeInboxes(accounts: List<AccountInbox>, lockedRooms: Set<String> = emptySet()): UnifiedInbox {
    val rooms = ArrayList<Pair<Long, MatrixRoom>>(accounts.sumOf { it.rooms.size })
    val requests = ArrayList<MessageRequest>()
    val known = HashSet<String>()
    for (account in accounts) {
        var time = Long.MAX_VALUE
        for (room in account.rooms) {
            // Without a time it stays below the one its account has it under, or at the end where that place means nothing.
            time = room.lastTimestampMillis ?: if (room.bridgedAccount) Long.MIN_VALUE else time
            // Blocked by this account only: another one may talk to them.
            if (room.dmUserId in account.blocked && room.id !in account.trashed) continue
            rooms += time to room.copy(id = accountKey(account.accountId, room.id))
        }
        val people = account.rooms.filter { accountKey(account.accountId, it.id) !in lockedRooms }.mapNotNullTo(HashSet()) { it.dmUserId }
        for (request in openRequests(account.requests, account.blocked)) {
            val key = accountKey(account.accountId, request.roomId)
            requests += request.copy(roomId = key)
            if (request.inviterId in people) known += key
        }
    }
    fun ids(of: (AccountInbox) -> Set<String>): Set<String> = accounts.flatMapTo(HashSet()) { account -> of(account).map { accountKey(account.accountId, it) } }
    fun <T> keyed(of: (AccountInbox) -> Map<String, T>): Map<String, T> =
        accounts.flatMap { account -> of(account).map { (id, value) -> accountKey(account.accountId, id) to value } }.toMap()
    val (locked, sorted) = rooms.sortedByDescending { it.first }.map { it.second }.partition { it.id in lockedRooms }
    val spaces = accounts.flatMap { account -> account.spaces.map { space -> space.copy(roomIds = space.roomIds.mapTo(HashSet()) { accountKey(account.accountId, it) }) } }
    return UnifiedInbox(
        rooms = sorted,
        trashed = keyed { it.trashed }, muted = ids { it.muted }, starred = ids { it.starred } - lockedRooms,
        settings = keyed { withoutEndedSnoozes(it.settings, it.rooms) }, drafts = keyed { it.drafts } - lockedRooms, requests = requests, knownRequests = known,
        groups = ListGroups(mergeSpaces(spaces), listLabels(sorted, accounts.fold(emptyMap()) { all, account -> account.labelSettings + all }), listNetworks(sorted)),
        dismissedNudges = keyed { it.dismissedNudges }, scheduled = ids { it.scheduled } - lockedRooms, locked = locked,
    )
}

/** The same space seen by several accounts as one, with what each of them sees in it. */
private fun mergeSpaces(spaces: List<JoinedSpace>): List<JoinedSpace> =
    spaces.groupBy { it.id }.values.map { same ->
        // One account may be in the space around it, and another not.
        same.first().copy(roomIds = same.flatMapTo(HashSet()) { it.roomIds }, parentId = if (same.any { it.parentId == null }) null else same.first().parentId)
    }

private fun MatrixRepository.inbox(): Flow<AccountInbox> = combine(
    conversations(), spaces, roomMarks.marks, NudgeStore.get(accountContext).settings, ScheduledMessages.get(accountContext).messages,
) { inbox, spaces, marks, nudges, scheduled ->
    inbox.copy(spaces = spaces, labelSettings = marks.labelSettings, dismissedNudges = nudges.dismissed, scheduled = scheduled.mapTo(HashSet()) { it.roomId })
}.distinctUntilChanged()

private fun MatrixRepository.conversations(): Flow<AccountInbox> = combine(
    combine(joinedRooms, ignoredUsers, trashed, drafts) { rooms, blocked, trashed, drafts -> AccountInbox(accountId, rooms, blocked, trashed, drafts = drafts) },
    mutedRoomIds, starredEvents, chatSettings, messageRequests,
) { inbox, muted, starred, settings, requests ->
    inbox.copy(muted = muted, starred = starred.filterValues { it.isNotEmpty() }.keys, settings = settings.orEmpty(), requests = requests)
}

/** Everything the accounts [ids] have, merged off the main thread as it changes. */
internal fun unifiedInbox(context: Context, ids: List<String>): Flow<UnifiedInbox> =
    combine(
        combine(ids.map { MatrixRepository.forAccount(context, it).inbox() }) { it.toList() }, AppLock.get(context).rules.map { it.lockedRooms }.distinctUntilChanged(),
    ) { inboxes, locked -> mergeInboxes(inboxes, locked) }.conflate().flowOn(Dispatchers.Default)

/** Set while the list shows every account. */
internal val LocalUnifiedInbox = compositionLocalOf<UnifiedInbox?> { null }

/** The one list's scroll position, which stays while the window goes from account to account under it. */
internal val LocalInboxScroll = compositionLocalOf<LazyListState?> { null }

/** The one list's filter, for the same reason. */
internal val LocalInboxFilter = compositionLocalOf<MutableState<FilterSelection>?> { null }

/** Whose conversations the rows below are, where rows go by [accountKey]; null where they are all of one account. */
internal val LocalRowAccounts = compositionLocalOf<AccountChoice?> { null }

/** [content] for the account [shown]; what each account had open, scrolled to or typed waits for its return. */
@Composable
internal fun KeptPerAccount(shown: String, known: Set<String>, content: @Composable () -> Unit) {
    val holder = rememberSaveableStateHolder()
    val kept = remember { mutableSetOf<String>() }
    LaunchedEffect(known) {
        (kept - known).forEach(holder::removeState)
        kept.clear()
        kept += known
    }
    holder.SaveableStateProvider(shown, content)
}

/**
 * [ConversationListActions] on rows of every account: each is told its own. [own] acts for the account on screen,
 * which may also have to close a conversation; [run] carries out the rest and reports what fails.
 */
internal fun <R> unifiedListActions(
    ownId: String,
    own: ConversationListActions,
    account: (String) -> R,
    perform: InboxOperations<R>,
    run: (failure: String, action: suspend () -> Unit) -> Unit,
): ConversationListActions {
    fun split(rooms: List<MatrixRoom>, mine: (List<MatrixRoom>) -> Unit, failure: String, others: suspend R.(List<String>) -> Unit) {
        for ((id, picked) in roomsByAccount(rooms)) {
            if (id == ownId) mine(picked) else run(failure) { account(id).others(picked.map { it.id }) }
        }
    }
    return ConversationListActions(
        setArchived = { rooms, on -> split(rooms, { own.setArchived(it, on) }, if (on) str(R.string.conversation_could_not_be_archived) else str(R.string.conversation_could_not_be_unarchived)) { perform.archive(this, it, on) } },
        setPinned = { rooms, on -> split(rooms, { own.setPinned(it, on) }, if (on) str(R.string.conversation_could_not_be_pinned) else str(R.string.conversation_could_not_be_unpinned)) { perform.pin(this, it, on) } },
        setUnread = { rooms, on -> split(rooms, { own.setUnread(it, on) }, if (on) str(R.string.conversation_could_not_be_marked_unread) else str(R.string.conversation_could_not_be_marked_read)) { perform.unread(this, it, on) } },
        setMuted = { rooms, on -> split(rooms, { own.setMuted(it, on) }, if (on) str(R.string.conversation_could_not_be_muted) else str(R.string.conversation_could_not_be_unmuted)) { perform.mute(this, it, on) } },
        setMutedUntil = { rooms, until -> split(rooms, { own.setMutedUntil(it, until) }, if (until != null) str(R.string.conversation_could_not_be_muted) else str(R.string.conversation_could_not_be_unmuted)) { perform.muteUntil(this, it, until) } },
        snooze = { rooms, choice -> split(rooms, { own.snooze(it, choice) }, if (choice != null) str(R.string.conversation_could_not_be_snoozed) else str(R.string.conversation_could_not_be_unsnoozed)) { perform.snooze(this, it, choice) } },
        // Putting labels on conversations; what a label does is changed in the list of its account.
        labels = own.labels?.let { labels ->
            LabelActions(
                set = { rooms, add, remove -> split(rooms, { labels.set(it, add, remove) }, str(R.string.the_labels_could_not_be_changed)) { perform.label(this, it, add, remove) } },
                change = labels.change, rename = labels.rename, delete = labels.delete,
            )
        },
        dismissNudge = { room -> split(listOf(room), { own.dismissNudge(it.single()) }, str(R.string.the_suggestion_could_not_be_dismissed)) { perform.dismissNudge(this, room.copy(id = it.single())) } },
        delete = { rooms -> split(rooms, own.delete, str(R.string.conversation_could_not_be_deleted)) { perform.trash(this, it) } },
        block = own.block,
        // Whom to block is said by the account that is asked: another one in the room may be that person.
        blockIn = { room, userId -> split(listOf(room.copy(alsoIn = emptyList())), { own.block(userId) }, str(R.string.could_not_be_blocked, userId)) { perform.block(this, userId) } },
        reportSpam = { room ->
            val userId = room.dmUserId
            if (userId != null) split(listOf(room.copy(alsoIn = emptyList())), { own.reportSpam(it.single()) }, str(R.string.the_conversation_could_not_be_reported)) { perform.report(this, it.single(), userId) }
        },
    )
}

/** [rooms] with the IDs their accounts know them by; a row for several accounts counts for each of them. */
internal fun roomsByAccount(rooms: List<MatrixRoom>): Map<String, List<MatrixRoom>> =
    rooms.flatMap { it.copies }.map { room -> splitAccountKey(room.id).let { (account, id) -> account to room.copy(id = id, alsoIn = emptyList()) } }.groupBy({ it.first }, { it.second })

/** What an account can do with its conversations; tests stand in for the homeserver here. */
internal interface InboxOperations<R> {
    suspend fun archive(account: R, ids: List<String>, on: Boolean)
    suspend fun pin(account: R, ids: List<String>, on: Boolean)
    suspend fun unread(account: R, ids: List<String>, on: Boolean)
    suspend fun mute(account: R, ids: List<String>, on: Boolean)
    suspend fun muteUntil(account: R, ids: List<String>, untilMillis: Long?)
    suspend fun snooze(account: R, ids: List<String>, choice: SnoozeFor?)
    suspend fun label(account: R, ids: List<String>, add: Set<String>, remove: Set<String>)
    suspend fun dismissNudge(account: R, room: MatrixRoom)
    suspend fun trash(account: R, ids: List<String>)
    suspend fun block(account: R, userId: String)
    suspend fun report(account: R, id: String, userId: String)
}

internal object RepositoryOperations : InboxOperations<MatrixRepository> {
    override suspend fun archive(account: MatrixRepository, ids: List<String>, on: Boolean) = account.setArchived(ids, on)
    override suspend fun pin(account: MatrixRepository, ids: List<String>, on: Boolean) = account.setPinned(ids, on)
    override suspend fun unread(account: MatrixRepository, ids: List<String>, on: Boolean) = account.setMarkedUnread(ids, on)
    override suspend fun mute(account: MatrixRepository, ids: List<String>, on: Boolean) = account.setRoomsMuted(ids, on)
    override suspend fun muteUntil(account: MatrixRepository, ids: List<String>, untilMillis: Long?) = account.setMutedUntil(ids, untilMillis)
    override suspend fun snooze(account: MatrixRepository, ids: List<String>, choice: SnoozeFor?) = account.snooze(ids, choice)
    override suspend fun label(account: MatrixRepository, ids: List<String>, add: Set<String>, remove: Set<String>) = account.roomMarks.setLabels(ids, add, remove)
    override suspend fun dismissNudge(account: MatrixRepository, room: MatrixRoom) = NudgeStore.get(account.accountContext).dismiss(room)
    override suspend fun trash(account: MatrixRepository, ids: List<String>) = account.trashConversations(ids)
    override suspend fun block(account: MatrixRepository, userId: String) = account.blockUser(userId)
    override suspend fun report(account: MatrixRepository, id: String, userId: String) = account.reportSpam(id, userId)
}

/**
 * One search through the messages of several accounts, newest first. Each account finds its matches page by page, so
 * only what is newer than the last page of every account shows: nothing turns up above what was read already.
 */
internal class UnifiedMessageSearch(private val searches: Map<String, MessageSearch>) : MessageSearch {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val state: StateFlow<MessageSearchState> =
        combine(searches.map { (id, search) -> search.state }) { states -> mergeHits(searches.keys.zip(states.asList())) }
            .stateIn(scope, SharingStarted.Eagerly, MessageSearchState())

    override suspend fun query(text: String) = each(searches.values) { it.query(text) }

    override suspend fun more() {
        val horizon = searches.values.mapNotNull { it.state.value.horizon() }.maxOrNull()
        each(searches.values.filter { val own = it.state.value.horizon(); !it.state.value.complete && (own == null || own == horizon) }) { it.more() }
    }

    /** One account's failure doesn't keep the others from being searched. */
    private suspend fun each(of: Collection<MessageSearch>, action: suspend (MessageSearch) -> Unit) {
        val failures = of.mapNotNull { search ->
            try {
                action(search)
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failure
            }
        }
        if (failures.isNotEmpty() && failures.size == of.size) throw failures.first()
    }

    override fun close() {
        scope.cancel()
        searches.values.forEach { it.close() }
    }

    companion object {
        /** Searches the accounts that can be searched; fails only when none can. */
        suspend fun open(accounts: Map<String, suspend () -> MessageSearch>): MessageSearch {
            val opened = LinkedHashMap<String, MessageSearch>()
            var problem: Exception? = null
            try {
                for ((id, open) in accounts) {
                    try {
                        opened[id] = open()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        android.util.Log.w("Send", "One account's messages can't be searched", failure)
                        problem = failure
                    }
                }
            } catch (cancelled: CancellationException) {
                opened.values.forEach { it.close() }
                throw cancelled
            }
            if (opened.isEmpty()) throw problem ?: IllegalStateException(str(R.string.sign_in_to_a_matrix_account_first))
            return UnifiedMessageSearch(opened)
        }
    }
}

/** The oldest match loaded, while older ones may follow; hits are newest first, so it is the last. */
private fun MessageSearchState.horizon(): Long? = if (complete) null else hits.lastOrNull()?.timestampMillis

internal fun mergeHits(states: List<Pair<String, MessageSearchState>>): MessageSearchState {
    val horizon = states.mapNotNull { it.second.horizon() }.maxOrNull() ?: Long.MIN_VALUE
    // Each account's hits are already newest first, so merging them is one pass, not a sort of all of them
    // on every page any account loads. Two accounts in one room find the same message: it shows once.
    val seen = HashSet<Pair<String, String>>()
    val merged = ArrayList<MessageHit>()
    val at = IntArray(states.size)
    while (true) {
        var newest = -1
        var newestAt = Long.MIN_VALUE
        for (i in states.indices) {
            val hit = states[i].second.hits.getOrNull(at[i]) ?: continue
            if (hit.timestampMillis < horizon) continue
            if (newest < 0 || hit.timestampMillis > newestAt) { newest = i; newestAt = hit.timestampMillis }
        }
        if (newest < 0) break
        val (id, state) = states[newest]
        val hit = state.hits[at[newest]++]
        if (seen.add(hit.roomId to hit.eventId)) {
            val roomId = accountKey(id, hit.roomId)
            merged.add(if (roomId == hit.roomId) hit else hit.copy(roomId = roomId))
        }
    }
    return MessageSearchState(
        hits = merged,
        loading = states.any { it.second.loading },
        complete = states.all { it.second.complete },
    )
}

/** A conversation's picture in a list, with small marks of its accounts where several of them are in it. */
@Composable
internal fun RowAvatar(room: MatrixRoom, pictureModifier: Modifier = Modifier) {
    val accounts = LocalRowAccounts.current
    val accountId = splitAccountKey(room.id).first
    val entry = accounts?.entries?.firstOrNull { it.id == accountId }
    if (entry == null) {
        BridgedAvatar(room.bridge, mark = 18.dp) { Box(pictureModifier) { Avatar(name = room.name, size = 52.dp, url = room.avatarUrl) } }
        return
    }
    Box {
        // The network's mark makes room for the accounts'.
        OfAccount(accountId) { BridgedAvatar(room.bridge, mark = 18.dp, at = if (room.alsoIn.isEmpty()) Alignment.BottomEnd else Alignment.TopEnd) { Box(pictureModifier) { Avatar(name = room.name, size = 52.dp, url = room.avatarUrl) } } }
        val others = room.alsoIn.mapNotNull { other -> accounts.entries.firstOrNull { it.id == splitAccountKey(other.id).first } }
        if (others.isNotEmpty()) Box(Modifier.align(Alignment.BottomEnd).offset(4.dp, 4.dp).clearAndSetSemantics { contentDescription = str(R.string.in_accounts, (listOf(entry) + others).joinToString(" ${str(R.string.and_2)} ") { accounts.labelOf(it.id) }) }) {
            // The account it opens in is in front; more than two wouldn't leave anything of the picture.
            for ((place, shown) in (listOf(entry) + others.take(1)).withIndex().reversed()) {
                Box(Modifier.align(Alignment.BottomEnd).offset(x = (-14).dp * place).background(MaterialTheme.colorScheme.surface, CircleShape).padding(2.dp)) { AccountAvatar(shown, 20.dp) }
            }
        }
    }
}

/** Pictures in [content] are loaded by [accountId], where rows belong to several accounts. */
@Composable
internal fun OfAccount(accountId: String, content: @Composable () -> Unit) {
    val accounts = LocalRowAccounts.current ?: return content()
    val loader = remember(accounts, accountId) { accounts.loader(accountId) }
    CompositionLocalProvider(LocalAvatarLoader provides loader, content = content)
}

/** "To Alice at work", on a request in a list of several accounts. */
@Composable
internal fun RowAccountLine(key: String, modifier: Modifier = Modifier) {
    val accounts = LocalRowAccounts.current ?: return
    Text(str(R.string.to, accounts.labelOf(splitAccountKey(key).first)), modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
