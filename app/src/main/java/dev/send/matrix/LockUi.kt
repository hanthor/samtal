package dev.send.matrix

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import dev.send.matrix.notifications.NotificationContent
import java.io.File
import kotlinx.coroutines.launch

internal const val LOCK_SCREEN_TAG = "lockScreen"

/**
 * Shows [content] only while [gate] holds nothing back. Until then it isn't there at all, rather than under something:
 * no screen reader, dialog or effect gets at it. What it had saved (as for a recreated activity) is there again after.
 */
@Composable
internal fun Locked(gate: LockGate, content: @Composable () -> Unit) = Locked(gate.reason, gate.covers, gate::composed, gate::unlock, gate::leaveConversation, content)

@Composable
internal fun Locked(
    reason: LockGate.Reason?,
    /** Changes whenever the window was covered, so that [onComposed] is sure to run after it. */
    covers: Int,
    onComposed: (LockGate.Reason?) -> Unit,
    onUnlock: suspend () -> Unlock,
    onLeave: () -> Unit,
    content: @Composable () -> Unit,
) {
    val saved = rememberSaveableStateHolder()
    if (reason == null) saved.SaveableStateProvider("send", content)
    else LockScreen(
        reason = reason,
        onUnlock = onUnlock,
        onLeave = onLeave,
    )
    key(covers) { SideEffect { onComposed(reason) } }
}

/** Send's face while it is locked: asks at once, and again on Unlock. */
@Composable
internal fun LockScreen(reason: LockGate.Reason, onUnlock: suspend () -> Unlock, onLeave: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Unlock?>(null) }
    suspend fun ask() {
        if (asking) return
        asking = true
        try { result = onUnlock() } finally { asking = false }
    }
    // Each time Send comes to the front. Android refuses the prompt before that, and takes it away after.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            lifecycle.withResumed {}
            ask()
        }
    }
    val conversation = reason != LockGate.Reason.App
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surface, contentColor = colors.onSurface, modifier = Modifier.fillMaxSize().testTag(LOCK_SCREEN_TAG)) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (conversation) Icon(Icons.Outlined.Lock, contentDescription = null, tint = colors.primary, modifier = Modifier.size(48.dp))
            else SendBrandLogo(size = 72.dp)
            Spacer(Modifier.height(24.dp))
            Text(reason.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            val problem = when (val now = result) {
                Unlock.NoScreenLock -> str(R.string.this_phone_no_longer_has_a_screen)
                is Unlock.Failed -> now.message
                else -> null
            }
            if (problem != null) Text(
                problem, color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
            Spacer(Modifier.height(32.dp))
            Button(onClick = { scope.launch { ask() } }, enabled = !asking) { Text(str(R.string.unlock)) }
            if (result == Unlock.NoScreenLock) SecuritySettingsButton()
            if (conversation) TextButton(onClick = onLeave) { Text(str(R.string.back_to_your_conversations), textAlign = TextAlign.Center) }
        }
    }
}

@Composable
private fun SecuritySettingsButton() {
    val context = LocalContext.current
    TextButton(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) } }) { Text(str(R.string.open_settings)) }
}

/** One line for Settings → Privacy. */
internal fun privacySummary(after: LockAfter, content: NotificationContent): String =
    str(R.string.app_lock_notifications, after.label, content.label)

private enum class PrivacyChoice { Lock, Notifications }

/** Settings → Privacy: the app lock, screenshots, what notifications say, and the locked conversations. */
@Composable
internal fun PrivacyScreen(
    after: LockAfter,
    onAfter: (LockAfter) -> Unit,
    blockScreenshots: Boolean,
    onBlockScreenshots: (Boolean) -> Unit,
    content: NotificationContent,
    onContent: (NotificationContent) -> Unit,
    lockedCount: Int,
    onLockedConversations: () -> Unit,
    /** Asks for the fingerprint or screen lock before the lock changes. */
    confirm: suspend (title: String) -> Unlock,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var choosing by rememberSaveable { mutableStateOf<PrivacyChoice?>(null) }
    var needsScreenLock by rememberSaveable { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    SettingsPage(str(R.string.privacy), onBack) {
        SettingsGroup(Modifier.padding(top = 4.dp)) {
            row { SettingsRow(str(R.string.app_lock), after.label, onClick = { problem = ""; choosing = PrivacyChoice.Lock }) }
            row { SettingsSwitchRow(str(R.string.block_screenshots), blockScreenshots, onBlockScreenshots, str(R.string.also_keeps_samtal_out_of_screen_recordings)) }
        }
        if (problem.isNotBlank()) PrivacyNote(problem, error = true)
        PrivacyNote(
            str(R.string.with_the_app_lock_on_samtal_asks),
        )
        PrivacyNote(
            str(R.string.it_keeps_out_someone_who_holds_your),
        )
        SettingsGroup { row { SettingsRow(str(R.string.notifications_show), content.label, onClick = { choosing = PrivacyChoice.Notifications }) } }
        PrivacyNote(str(R.string.with_neither_calls_ring_without_saying_who))
        SettingsGroup {
            row {
                SettingsRow(
                    str(R.string.locked_conversations),
                    if (lockedCount == 0) str(R.string.none_lock_one_in_its_details) else plural(R.plurals.conversations_2, lockedCount),
                    onClick = onLockedConversations.takeIf { lockedCount > 0 },
                )
            }
        }
    }
    when (choosing) {
        PrivacyChoice.Lock -> ChoiceDialog(
            title = str(R.string.app_lock),
            options = LockAfter.entries.map { it.label },
            selected = after.ordinal,
            footnote = str(R.string.counted_from_when_you_leave_samtal_it),
            onSelect = { index ->
                choosing = null
                val picked = LockAfter.entries[index]
                scope.launch {
                    when (val result = confirm(if (picked == LockAfter.Off) str(R.string.turn_off_the_app_lock) else str(R.string.lock_samtal_with_this))) {
                        Unlock.Done -> onAfter(picked)
                        Unlock.NoScreenLock -> needsScreenLock = true
                        is Unlock.Failed -> problem = result.message
                        Unlock.Cancelled -> Unit
                    }
                }
            },
            onDismiss = { choosing = null },
        )
        PrivacyChoice.Notifications -> ChoiceDialog(
            title = str(R.string.notifications_show),
            options = NotificationContent.entries.map { it.label },
            selected = content.ordinal,
            onSelect = { index -> choosing = null; onContent(NotificationContent.entries[index]) },
            onDismiss = { choosing = null },
        )
        null -> Unit
    }
    if (needsScreenLock) ScreenLockNeededDialog(onDismiss = { needsScreenLock = false })
}

@Composable
private fun PrivacyNote(text: String, error: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 28.dp),
    )
}

/** Send has no PIN of its own: it needs the phone's. */
@Composable
internal fun ScreenLockNeededDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        title = { Text(str(R.string.set_a_screen_lock_first)) },
        text = { Text(str(R.string.samtal_uses_your_phones_pin_pattern_or)) },
        confirmButton = { SecuritySettingsButton() },
        dismissButton = { TextButton(onClick = onDismiss) { Text(str(R.string.not_now)) } },
    )
}

/** Whether the open conversation is locked, for its details; [change] asks who it is first. */
internal class ConversationLock(val locked: Boolean, val change: suspend (locked: Boolean) -> Unlock)

/** Details → Lock conversation. */
@Composable
internal fun LockConversationRow(lock: ConversationLock) {
    val scope = rememberCoroutineScope()
    var needsScreenLock by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val haptics = rememberHaptics()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(value = lock.locked, role = Role.Switch, onValueChange = { locked ->
                problem = ""
                scope.launch {
                    when (val result = lock.change(locked)) {
                        Unlock.NoScreenLock -> needsScreenLock = true
                        is Unlock.Failed -> problem = result.message
                        // Only now: the fingerprint may have been asked for first.
                        else -> haptics.toggle(locked)
                    }
                }
            })
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(str(R.string.lock_conversation), style = MaterialTheme.typography.bodyLarge)
            Text(
                problem.ifBlank {
                    if (lock.locked) str(R.string.in_locked_conversations_from_your_account_picture)
                    else str(R.string.keep_it_in_a_list_of_its)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (problem.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.width(16.dp))
        RowSwitch(lock.locked)
    }
    if (needsScreenLock) ScreenLockNeededDialog(onDismiss = { needsScreenLock = false })
}

/** The conversations that show anywhere but in the list of locked ones. */
internal fun unlockedConversations(rooms: List<MatrixRoom>, lockedRooms: Set<String>): List<MatrixRoom> =
    if (lockedRooms.isEmpty()) rooms else rooms.filterNot { it.id in lockedRooms }

/** The list of locked conversations, archived and deleted ones included: they show nowhere else. Blocked people's stay out. */
internal fun lockedConversations(rooms: List<MatrixRoom>, lockedRooms: Set<String>, blockedUserIds: Set<String> = emptySet()): List<MatrixRoom> =
    rooms.filter { it.id in lockedRooms && (it.dmUserId == null || it.dmUserId !in blockedUserIds) }

/** Account page → Locked conversations, once unlocked. */
@Composable
internal fun LockedConversationsScreen(
    rooms: List<MatrixRoom>,
    mutedRoomIds: Set<String>,
    onOpen: (MatrixRoom) -> Unit,
    onBack: () -> Unit,
    /** Deleted ones among [rooms]: they come last, with Restore. */
    trashedRoomIds: Set<String> = emptySet(),
    onRestore: (MatrixRoom) -> Unit = {},
    /** Invitations back into locked conversations. */
    requests: List<MessageRequest> = emptyList(),
    onRequests: () -> Unit = {},
) {
    val (deleted, kept) = rooms.partition { it.id in trashedRoomIds }
    val leaving = rememberPredictiveBack(onBack = onBack)
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = { ListScreenTopBar(str(R.string.locked_conversations), onBack) },
    ) { padding ->
        ContentSheet(padding) {
            LazyColumn(contentPadding = sheetContentPadding(padding)) {
                if (requests.isNotEmpty()) item(key = "requests") { MessageRequestsRow(requests, onClick = onRequests) }
                else if (rooms.isEmpty()) item(key = "empty") {
                    Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) { EmptyListText(str(R.string.conversations_you_lock_appear_here)) }
                }
                items(kept, key = { it.id }) { room ->
                    ConversationRow(room = room, muted = room.allIn(mutedRoomIds), onClick = { onOpen(room) })
                }
                if (deleted.isNotEmpty()) item(key = "deleted") {
                    Text(
                        str(R.string.in_the_trash_gone_30_days_after),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
                    )
                }
                items(deleted, key = { it.id }) { room ->
                    Column {
                        ConversationRow(room = room, muted = false, onClick = { onOpen(room) })
                        TextButton(onClick = { onRestore(room) }, modifier = Modifier.align(Alignment.End).padding(end = 16.dp)) { Text(str(R.string.restore)) }
                    }
                }
            }
        }
    }
}

/** The composer's picked files outlast the lock screen; the copies are in the cache. */
internal val SharedFilesSaver = listSaver<SnapshotStateList<SharedFile>, String>(
    save = { files -> files.flatMap { listOf(it.file.path, it.name, it.mimeType) } },
    restore = { saved -> saved.chunked(3) { (path, name, type) -> SharedFile(File(path), name, type) }.filter { it.file.exists() }.toMutableStateList() },
)
