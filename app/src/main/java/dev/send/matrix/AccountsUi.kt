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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.ArrowDropDown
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
import dev.send.matrix.notifications.PushRegistration
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
    /** Pictures come from each account's own homeserver. */
    val loader: (String) -> AvatarLoader? = { null },
) {
    val current: AccountEntry? get() = entries.firstOrNull { it.id == currentId }
    val several: Boolean get() = entries.size > 1

    /** The account [step] places on from the current one, round and round. */
    fun neighbour(step: Int): AccountEntry? = if (!several) null else entries[(entries.indexOfFirst { it.id == currentId } + step).mod(entries.size)]
}

/** Null where there are no accounts to choose from (previews, single screens in tests). */
internal val LocalAccountChoice = compositionLocalOf<AccountChoice?> { null }

/** The accounts with their unread counts, as they change. Accounts still being signed in aren't among them. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun accountEntries(context: Context): Flow<List<AccountEntry>> = AccountRegistry.get(context).state.flatMapLatest { state ->
    combine(
        state.accounts.map { account ->
            val repository = MatrixRepository.forAccount(context, account.id)
            combine(repository.account, repository.joinedRooms, repository.ignoredUsers, repository.trashed) { session, rooms, blocked, trashed ->
                AccountEntry(
                    account.id, session?.userId ?: account.userId.orEmpty(), account.name, account.avatarUrl,
                    unread = inboxConversations(rooms, blocked, trashed.keys).count { it.isUnread },
                )
            }
        },
    ) { it.toList() }
}.distinctUntilChanged()

/**
 * Opens the sessions of the accounts that aren't on screen and keeps them in sync, so that their unread counts are
 * right and switching shows them as they are. Every account syncs while Send runs; [MAX_ACCOUNTS] bounds how many.
 */
internal object AccountSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun keepUp(context: Context, accountIds: List<String>) {
        val app = context.applicationContext
        for (id in accountIds) {
            val repository = MatrixRepository.forAccount(app, id)
            if (repository.isSyncStarted) continue
            scope.launch {
                try {
                    if (!repository.restore()) return@launch
                    repository.startSync()
                    repository.loadDrafts()
                    PushRegistration.start(AccountContext(app, id))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // Offline, say: tried again when Send comes to the front.
                    Log.w("SendAccounts", "Another account could not be synced", failure)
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
 * The way to the account page, at the top of the list. With several accounts it shows whose list this is, and swiping
 * it up or down goes to the next or previous one, as in Google's apps.
 */
@Composable
internal fun AccountButton(onClick: () -> Unit) {
    val choice = LocalAccountChoice.current
    val current = choice?.current
    if (choice == null || current == null || !choice.several) {
        IconButton(onClick = onClick) {
            Icon(imageVector = Icons.Filled.AccountCircle, contentDescription = "Account", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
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
                        if (step != 0) latest.neighbour(step)?.let { latest.onPick(it.id) }
                    },
                    onDragCancel = { release() },
                ) { change, amount ->
                    change.consume()
                    dragged += amount
                }
            }
            .semantics {
                contentDescription = "Account"
                stateDescription = current.label
                customActions = latest.entries.filter { it.id != latest.currentId }.map { entry ->
                    CustomAccessibilityAction("Switch to ${entry.label}") { latest.onPick(entry.id); true }
                }
            },
    ) {
        Box(Modifier.offset { IntOffset(0, (dragged.coerceIn(-SWITCH_DISTANCE.toPx(), SWITCH_DISTANCE.toPx()) + settle.value).roundToInt() / 2) }.clearAndSetSemantics { }) {
            AccountAvatar(current, 32.dp)
        }
    }
}

private fun unreadText(count: Int) = if (count == 1) "1 unread conversation" else "$count unread conversations"

/** The other accounts and Add account, on the account page under the current one. [onLeave] closes the page. */
@Composable
internal fun OtherAccounts(onLeave: () -> Unit) {
    val choice = LocalAccountChoice.current ?: return
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        choice.entries.filter { it.id != choice.currentId }.forEach { entry ->
            Row(
                Modifier.fillMaxWidth().background(colors.surfaceContainerLowest)
                    .clickable(onClickLabel = "Switch account") { onLeave(); choice.onPick(entry.id) }
                    .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { AccountAvatar(entry, 36.dp) }
                Spacer(Modifier.width(16.dp))
                AccountNames(entry, Modifier.weight(1f))
                if (entry.unread > 0) {
                    Badge(
                        containerColor = colors.primary, contentColor = colors.onPrimary,
                        modifier = Modifier.padding(start = 12.dp).clearAndSetSemantics { contentDescription = unreadText(entry.unread) },
                    ) { Text(if (entry.unread > 99) "99+" else "${entry.unread}") }
                }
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
                Text(if (choice.several) "Add another account" else "Add account", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun AccountNames(entry: AccountEntry, modifier: Modifier = Modifier) {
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

/** "From" on New chat and on a share: whose conversation it will be. Nothing with only one account. */
@Composable
internal fun AccountPicker(onPick: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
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
                Text("From:", style = MaterialTheme.typography.bodyLarge)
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
    if (entries.none { it.id == accountId }) return null
    return remember(entries, accountId) {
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
            takeTyped = { activity.pendingNewChatText.also { activity.pendingNewChatText = null } },
            loader = { id -> MatrixRepository.forAccount(activity, id).let { repository -> if (repository.account.value != null) repository::avatarBitmap else null } },
        )
    }
}
