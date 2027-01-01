package dev.send.matrix

import android.content.Context
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.send.matrix.notifications.accountTag
import dev.send.matrix.notifications.PushRegistration
import kotlin.math.cos
import kotlin.math.roundToInt
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

/** One of the accounts to choose from. */
internal data class AccountEntry(
    val id: String,
    val userId: String,
    val name: String? = null,
    val avatarUrl: String? = null,
    /** Conversations with something unread. */
    val unread: Int = 0,
) {
    /** The display name, or else the Matrix ID's own part. */
    val label: String get() = name?.takeIf { it.isNotBlank() } ?: userId.removePrefix("@").substringBefore(':')
}

/** The accounts on this device, and what can be done with them from the window that shows [currentId]. */
internal class AccountChoice(
    val entries: List<AccountEntry>,
    val currentId: String,
    val onPick: (String) -> Unit,
    /** Null while there is no room for another. */
    val onAdd: (() -> Unit)? = null,
    /** Starts a new conversation from another account, with what was typed so far. */
    val onNewChatFrom: (id: String, typed: String) -> Unit = { id, _ -> onPick(id) },
    /** What was typed in another account's New chat, once. */
    val takeTyped: () -> String? = { null },
    /** The list shows every account, not only [currentId]. */
    val unified: Boolean = false,
    /** Shows every account in one list. */
    val onAll: () -> Unit = {},
    /** Shows only that account; [onPick] leaves the one list as it is. */
    val onOnly: (String) -> Unit = onPick,
    /** Pictures come from each account's own homeserver. */
    val loader: (String) -> AvatarLoader? = { null },
    /** See [SendSettings.sendAs]. */
    val sendAs: Map<String, String> = emptyMap(),
) {
    val current: AccountEntry? get() = entries.firstOrNull { it.id == currentId }
    val several: Boolean get() = entries.size > 1

    /** Goes [step] places on: all accounts, then each of them alone, round and round. */
    fun move(step: Int) {
        if (!several) return
        val now = if (unified) 0 else entries.indexOfFirst { it.id == currentId } + 1
        val next = (now + step).mod(entries.size + 1)
        if (next == 0) onAll() else onOnly(entries[next - 1].id)
    }

    /** What tells [id] from the others where its ID is beside it: its name, or its Matrix ID where two share a name. */
    fun labelOf(id: String): String {
        val entry = entries.firstOrNull { it.id == id } ?: return ""
        return if (entries.any { it.id != id && it.label == entry.label }) entry.userId else entry.label
    }

    /** [accountTag] of [id], for a line that says only which account: "From example.org". */
    fun tagOf(id: String): String {
        val entry = entries.firstOrNull { it.id == id } ?: return ""
        return accountTag(entry.userId, entries.filter { it.id != id }.map { it.userId }, entry.label)
    }
}

/**
 * How many of [rooms] the main list would show as unread: the count [accountEntries] needs on every publish,
 * in one pass with no list built. It is [inboxConversations] of [withSnoozes] of [unlockedConversations],
 * counted: locked, trashed, archived, replaced and label-hidden conversations are out, as are blocked
 * people's chats and snoozed ones (marked so, or hidden by their snooze at [nowMillis]).
 */
internal fun unreadConversations(
    rooms: List<MatrixRoom>, lockedRooms: Set<String>, chats: Map<String, ChatSettings>,
    blockedUserIds: Set<String>, trashedRoomIds: Set<String>, nowMillis: Long = System.currentTimeMillis(),
): Int {
    var unread = 0
    for (room in rooms) {
        if (!room.isUnread || room.archived || room.replaced || room.hiddenByLabel || room.snoozedUntilMillis != null) continue
        if (room.id in lockedRooms || room.id in trashedRoomIds) continue
        if (room.dmUserId != null && room.dmUserId in blockedUserIds) continue
        if (chats[room.id]?.snooze?.hides(room.lastTimestampMillis, nowMillis) == true) continue
        unread++
    }
    return unread
}

/** Null where there are no accounts to choose from (previews, single screens in tests). */
internal val LocalAccountChoice = compositionLocalOf<AccountChoice?> { null }

/** The accounts with their unread counts, as they change; locked conversations don't count, as in the list. Accounts still being signed in aren't among them. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun accountEntries(context: Context): Flow<List<AccountEntry>> = combine(AccountRegistry.get(context).state, AppLock.get(context).rules) { state, _ -> state }.flatMapLatest { state ->
    combine(
        state.accounts.map { account ->
            val repository = MatrixRepository.forAccount(context, account.id)
            combine(repository.account, repository.joinedRooms, repository.ignoredUsers, repository.trashed, repository.chatSettings) { session, rooms, blocked, trashed, chats ->
                AccountEntry(
                    account.id, session?.userId ?: account.userId.orEmpty(), account.name, account.avatarUrl,
                    unread = unreadConversations(rooms, AppLock.rules(repository.accountContext).lockedRooms, chats.orEmpty(), blocked, trashed.keys),
                )
            }
        },
    ) { it.toList() }
}.distinctUntilChanged()

/**
 * One run at a time per account, with at most one more owed. Resuming and switching accounts both ask for every
 * other account to be kept up, so a burst of either used to queue a [AccountSync.keepUp] run per ask, each
 * re-starting a sync that was already starting. A run asked for while one is going is remembered, not queued
 * again and again: it happens once when the first finishes, so a resume that lands mid-run still gets its retry
 * (offline, say) without the churn in between.
 */
internal class KeepUpGate {
    private val running = mutableSetOf<String>()
    private val owed = mutableSetOf<String>()

    /** True when the caller should start a run for [id]; false when one is going and this ask is now owed. */
    @Synchronized
    fun tryStart(id: String): Boolean = if (running.add(id)) true else {
        owed += id
        false
    }

    /** A run for [id] finished: true when another was asked for meanwhile and should run now, once. */
    @Synchronized
    fun finish(id: String): Boolean = if (owed.remove(id)) true else {
        running -= id
        false
    }

    /** A run for [id] was cancelled: nothing is owed, and the next ask starts afresh. */
    @Synchronized
    fun abandon(id: String) {
        running -= id
        owed -= id
    }
}

/**
 * Opens the sessions of the accounts that aren't on screen and keeps them in sync, so that their unread counts are
 * right and switching shows them as they are. Every account syncs while Send runs; [MAX_ACCOUNTS] bounds how many.
 */
internal object AccountSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = KeepUpGate()

    fun keepUp(context: Context, accountIds: List<String>) {
        val app = context.applicationContext
        for (id in accountIds.distinct()) {
            if (!gate.tryStart(id)) continue
            scope.launch {
                var again = true
                while (again) {
                    try {
                        keepUpOne(app, id)
                    } catch (cancelled: CancellationException) {
                        gate.abandon(id)
                        throw cancelled
                    } catch (failure: Exception) {
                        // Offline, say: tried again when Send comes to the front.
                        Log.w("SendAccounts", "Another account could not be synced", failure)
                    }
                    again = gate.finish(id)
                }
            }
        }
    }

    private suspend fun keepUpOne(app: Context, id: String) {
        val repository = MatrixRepository.forAccount(app, id)
        // Running already; one that ended on an error, or while Send was frozen, goes on.
        if (repository.isSyncStarted) {
            repository.startSync()
            // Background sync may have started it, which is what runs without push.
            return PushRegistration.retry(AccountContext(app, id))
        }
        if (!repository.restore()) return
        repository.startSync()
        repository.loadDrafts()
        PushRegistration.start(AccountContext(app, id))
    }
}

/**
 * What the account on screen asks its homeserver for now and then, for the others too while [activity] is in front:
 * themes, mutes and snoozes, and labels. Their notifications and the list of all accounts go by these.
 */
@Composable
internal fun FollowOtherAccounts(activity: MainActivity, accountIds: List<String>) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    for (id in accountIds) androidx.compose.runtime.key(id) {
        LaunchedEffect(lifecycle) {
            val repository = MatrixRepository.forAccount(activity, id)
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                // Its session opens in the background ([AccountSync]).
                repository.account.collectLatest { session ->
                    if (session == null) return@collectLatest
                    kotlinx.coroutines.coroutineScope {
                        launch { repository.followChatSettings(onScreen = false) }
                        launch { repository.roomMarks.follow() }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AccountAvatar(entry: AccountEntry, size: androidx.compose.ui.unit.Dp) {
    val loader = LocalAccountChoice.current?.loader
    val own = remember(entry.id, loader) { loader?.invoke(entry.id) }
    // These pictures keep their size at any font size, so the letter in them does too.
    val density = Density(LocalDensity.current.density, fontScale = 1f)
    CompositionLocalProvider(LocalAvatarLoader provides own, LocalDensity provides density) { Avatar(name = entry.label, size = size, url = entry.avatarUrl) }
}

private val SWITCH_DISTANCE = 20.dp

/**
 * The way to the account page, at the top of the list: the account's own picture. With several accounts it shows whose
 * list this is, all of them together for the list of all accounts, and swiping it up or down goes to the next or previous one, as in Google's apps.
 */
@Composable
internal fun AccountButton(onClick: () -> Unit) {
    val choice = LocalAccountChoice.current
    val current = choice?.current
    if (choice == null || current == null || !choice.several) {
        IconButton(onClick = onClick) {
            if (current != null) Box(Modifier.semantics { contentDescription = str(R.string.account) }) { Box(Modifier.clearAndSetSemantics { }) { AccountAvatar(current, 32.dp) } }
            else Icon(imageVector = Icons.Filled.AccountCircle, contentDescription = str(R.string.account), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
        }
        return
    }
    val scope = rememberCoroutineScope()
    val settle = remember { Animatable(0f) }
    var dragged by remember { mutableFloatStateOf(0f) }
    val latest by rememberUpdatedState(choice)
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .pointerInput(Unit) {
                val far = SWITCH_DISTANCE.toPx()
                fun release() {
                    val from = dragged
                    dragged = 0f
                    scope.launch {
                        settle.snapTo(from.coerceIn(-far, far))
                        settle.animateTo(0f, SendMotion.spatialFast())
                    }
                }
                detectVerticalDragGestures(
                    onDragEnd = {
                        val step = if (dragged <= -far) 1 else if (dragged >= far) -1 else 0
                        release()
                        if (step != 0) latest.move(step)
                    },
                    onDragCancel = { release() },
                ) { change, amount ->
                    change.consume()
                    dragged += amount
                }
            }
            .semantics {
                contentDescription = str(R.string.account)
                stateDescription = if (choice.unified) str(R.string.all_accounts) else choice.labelOf(current.id)
                customActions = choice.entries.filter { choice.unified || it.id != choice.currentId }.map { entry ->
                    CustomAccessibilityAction(str(R.string.switch_to, choice.labelOf(entry.id))) { latest.onOnly(entry.id); true }
                } + if (choice.unified) emptyList() else listOf(CustomAccessibilityAction(str(R.string.show_all_accounts)) { latest.onAll(); true })
            },
    ) {
        Box(Modifier.offset { IntOffset(0, (dragged.coerceIn(-SWITCH_DISTANCE.toPx(), SWITCH_DISTANCE.toPx()) + settle.value).roundToInt() / 2) }.clearAndSetSemantics { }) {
            if (choice.unified) AccountPictures(choice.entries) else AccountAvatar(current, 32.dp)
        }
    }
}

private val PICTURES_SIZE = 40.dp

/** The pictures of all [entries] together, none before the others, as a group's are; past four, how many more there are. */
@Composable
internal fun AccountPictures(entries: List<AccountEntry>, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val more = if (entries.size > 4) entries.size - 3 else 0
    val shown = if (more > 0) entries.take(3) else entries
    // Evenly around the middle and within the round button, which cuts off its corners, none over another: size, and where the first goes.
    val (size, first) = when (entries.size) { 1 -> 32.dp to 0f; 2 -> 19.dp to 225f; 3 -> 18.dp to 270f; else -> 16.dp to 225f }
    val pictures = shown.size + if (more > 0) 1 else 0
    val away = if (pictures == 1) 0.dp else (PICTURES_SIZE - size) / 2
    Box(modifier.size(PICTURES_SIZE), contentAlignment = Alignment.Center) {
        repeat(pictures) { at ->
            val angle = Math.toRadians(first + 360.0 * at / pictures)
            Box(Modifier.offset(away * cos(angle).toFloat(), away * sin(angle).toFloat())) {
                val entry = shown.getOrNull(at)
                if (entry != null) AccountAvatar(entry, size)
                else Box(Modifier.size(size).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                    val density = Density(LocalDensity.current.density, fontScale = 1f)
                    CompositionLocalProvider(LocalDensity provides density) { Text("+$more", style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp, lineHeight = 8.sp), color = colors.onPrimaryContainer) }
                }
            }
        }
    }
}

@Composable
private fun AllAccountsPicture(size: androidx.compose.ui.unit.Dp) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(size).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.People, contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.size(size * 0.62f))
    }
}

private fun unreadText(count: Int) = plural(R.plurals.unread_conversations, count)

/** All accounts at once, each of them, and Add account, on the account page. [onLeave] closes the page; [onPlace] opens a page of one account. */
@Composable
internal fun AccountList(onLeave: () -> Unit, onPlace: (accountId: String, place: Place) -> Unit) {
    val choice = LocalAccountChoice.current ?: return
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (choice.several) {
            Row(
                Modifier.fillMaxWidth().background(colors.surfaceContainerLowest)
                    .selectable(choice.unified) { onLeave(); choice.onAll() }
                    .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { AllAccountsPicture(36.dp) }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(str(R.string.all_accounts), style = MaterialTheme.typography.titleSmall)
                    Text(str(R.string.every_conversation_in_one_list), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (choice.unified) Icon(Icons.Filled.Check, contentDescription = null, tint = colors.primary) else UnreadBadge(choice.entries.sumOf { it.unread })
            }
        }
        // Always in the same order, whichever is on screen.
        if (choice.several) choice.entries.forEach { entry ->
            val alone = !choice.unified && entry.id == choice.currentId
            Row(
                Modifier.fillMaxWidth().background(colors.surfaceContainerLowest)
                    .selectable(alone) { onLeave(); choice.onOnly(entry.id) }
                    .heightIn(min = 64.dp).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { AccountAvatar(entry, 36.dp) }
                Spacer(Modifier.width(16.dp))
                AccountNames(entry, Modifier.weight(1f))
                if (alone) Icon(Icons.Filled.Check, contentDescription = null, tint = colors.primary) else UnreadBadge(entry.unread)
                AccountMenu(choice.labelOf(entry.id)) { onLeave(); onPlace(entry.id, it) }
            }
        }
        if (choice.onAdd != null) {
            Row(
                Modifier.fillMaxWidth().background(colors.surfaceContainerLowest).clickable { onLeave(); choice.onAdd.invoke() }
                    .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.PersonAdd, contentDescription = null, tint = colors.onSurfaceVariant) }
                Spacer(Modifier.width(16.dp))
                Text(if (choice.several) str(R.string.add_another_account) else str(R.string.add_account), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** What belongs to one account alone. */
@Composable
private fun AccountMenu(label: String, onPlace: (Place) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, contentDescription = str(R.string.options_for, label), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((text, place) in listOf(str(R.string.profile) to Place.Profile, str(R.string.security) to Place.Security, str(R.string.sign_out) to Place.SignOut)) {
                DropdownMenuItem(text = { Text(text) }, onClick = { open = false; onPlace(place) })
            }
        }
    }
}

@Composable
private fun UnreadBadge(count: Int) {
    if (count == 0) return
    Badge(
        containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
        modifier = Modifier.padding(start = 12.dp).clearAndSetSemantics { contentDescription = unreadText(count) },
    ) { Text(if (count > 99) "99+" else "$count") }
}

/** "From Alice at work": whose messages are written here. Null with only one account. */
@Composable
internal fun writtenFrom(): String? = LocalAccountChoice.current?.takeIf { it.several }?.let { str(R.string.from, it.tagOf(it.currentId)) }

/** [writtenFrom] under a conversation's name. */
@Composable
internal fun WrittenFrom() {
    Text(
        writtenFrom() ?: return, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun AccountNames(entry: AccountEntry, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(entry.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(entry.userId, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Says whose the settings below it are; nothing with only one account. */
@Composable
internal fun AccountHeading(modifier: Modifier = Modifier) {
    val choice = LocalAccountChoice.current?.takeIf { it.several } ?: return
    val current = choice.current ?: return
    Row(modifier.fillMaxWidth().padding(horizontal = 28.dp).semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
        AccountAvatar(current, 32.dp)
        Spacer(Modifier.width(12.dp))
        AccountNames(current)
    }
}

/**
 * Every account, in Settings while the unified inbox is selected: the rows below belong to the checked one,
 * and picking another reopens Settings for that account, still unified. Nothing unless unified with several.
 */
@Composable
internal fun SettingsAccounts(onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val choice = LocalAccountChoice.current?.takeIf { it.several && it.unified } ?: return
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(28.dp)), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        choice.entries.forEach { entry ->
            val picked = entry.id == choice.currentId
            Row(
                Modifier.fillMaxWidth().background(colors.surfaceContainerLowest)
                    .selectable(picked) { if (!picked) onPick(entry.id) }
                    .testTag("settings-account-${entry.id}")
                    .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AccountAvatar(entry, 32.dp)
                Spacer(Modifier.width(12.dp))
                AccountNames(entry, Modifier.weight(1f))
                if (picked) Icon(Icons.Filled.Check, contentDescription = null, tint = colors.primary)
            }
        }
    }
}

/** "From" on New chat and on a share: whose conversation it will be. Nothing with only one account. */
@Composable
internal fun AccountPicker(
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val choice = LocalAccountChoice.current?.takeIf { it.several } ?: return
    val current = choice.current ?: return
    var open by remember { mutableStateOf(false) }
    BackHandler(enabled = open) { open = false }
    Box(modifier) {
        Surface(
            onClick = { open = true }, enabled = enabled, shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().testTag("account-picker").semantics { role = Role.DropdownList },
        ) {
            Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(str(R.string.from_2), style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.width(12.dp))
                AccountAvatar(current, 32.dp)
                Spacer(Modifier.width(12.dp))
                AccountNames(current, Modifier.weight(1f))
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choice.entries.forEach { entry ->
                DropdownMenuItem(
                    text = { AccountNames(entry, Modifier.padding(vertical = 4.dp)) },
                    leadingIcon = { AccountAvatar(entry, 32.dp) },
                    onClick = {
                        open = false
                        if (entry.id != choice.currentId) onPick(entry.id)
                    },
                )
            }
        }
    }
}

/** What the window for [accountId] offers of the other accounts. */
@Composable
internal fun rememberAccountChoice(activity: MainActivity, accountId: String): AccountChoice? {
    val entries by remember(activity) { accountEntries(activity.applicationContext) }.collectAsState(emptyList())
    val registry = remember(activity) { AccountRegistry.get(activity) }
    val unified by registry.unified.collectAsState()
    val sendAs by remember(activity) { SendSettings.get(activity) }.sendAs.collectAsState()
    if (entries.none { it.id == accountId }) return null
    return remember(entries, accountId, unified, sendAs) {
        AccountChoice(
            entries = entries,
            currentId = accountId,
            onPick = activity::showAccount,
            onAdd = if (entries.size < MAX_ACCOUNTS) activity::addAccount else null,
            onNewChatFrom = { id, typed ->
                activity.pendingNewChatText = typed
                activity.pendingNewChat.value = true
                activity.showAccount(id)
            },
            unified = unified && entries.size > 1 && !activity.bubble,
            onAll = { registry.setUnified(true) },
            onOnly = { id -> registry.setUnified(false); activity.showAccount(id) },
            takeTyped = { activity.pendingNewChatText.also { activity.pendingNewChatText = null } },
            loader = { id ->
                val repository = MatrixRepository.forAccount(activity, id)
                // An account that isn't on screen may still be opening: its pictures come once it is.
                val load: AvatarLoader = { url, sizePx ->
                    repository.account.first { it != null }
                    repository.avatarBitmap(url, sizePx)
                }
                load
            },
            sendAs = sendAs,
        )
    }
}
