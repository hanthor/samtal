package dev.send.matrix

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.NotificationsPaused
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal const val ADD_PEOPLE_INPUT_TAG = "addPeopleInput"
internal const val DETAILS_TEXT_INPUT_TAG = "detailsTextInput"
internal const val DETAILS_LIST_TAG = "detailsList"
internal const val MEDIA_GRID_TAG = "mediaGrid"
internal const val PERSON_SHEET_TAG = "personSheet"

/**
 * What conversation details can do, bound to one room by SendApp (fixtures pass fakes). Suspending actions report
 * failures by throwing; the others close the conversation or open another one themselves.
 */
internal class ConversationDetailsActions(
    val load: suspend () -> RoomDetails,
    val setNotifications: suspend (NotificationLevel) -> Unit,
    val invite: suspend (userId: String) -> Unit,
    val rename: suspend (String) -> Unit,
    val setTopic: suspend (String) -> Unit,
    val setAvatar: suspend (Uri) -> Unit,
    /** Archives the conversation and returns to the list. */
    val archive: () -> Unit,
    /** DM: delete (leave + forget); group: leave the group. Returns to the list. */
    val delete: () -> Unit,
    /** Blocks someone (a DM's other person also leaves the list with the conversation). */
    val block: (userId: String) -> Unit,
    /** Opens (or starts) the encrypted DM with someone. */
    val message: (userId: String) -> Unit,
    /** Reports a DM as spam to the homeserver and blocks the other person. */
    val reportSpam: (userId: String) -> Unit = block,
    /** Leaves (and forgets) a group. Returns to the list. */
    val leave: () -> Unit = delete,
    /** Starts a group with a DM's other person and someone else, and opens it. */
    val createGroup: suspend (userIds: List<String>) -> Unit = {},
    val setTheme: (ChatTheme) -> Unit = {},
    val setTranslate: (TranslateOffer) -> Unit = {},
    /** Compares emoji with a DM's other person; null when this device can't. */
    val verify: ((userId: String) -> Unit)? = null,
    /** Silences message notifications until then ("Mute for…"); null ends that. */
    val muteUntil: (untilMillis: Long?) -> Unit = {},
    /** Takes the conversation out of the list until a time, and returns there; null ends the snooze. */
    val snooze: (SnoozeFor?) -> Unit = {},
)

private enum class DetailsDialog { Notifications, Rename, Topic, AddPeople, CreateGroup, Snooze, MuteFor, Translate, Block, Delete, Leave }

/**
 * Messages' conversation Details: large avatar and name, call/search actions, starred messages, media, one card of
 * settings (chat theme, snooze, mute for a time, notifications, archive, trash, block or leave), people and the encryption state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConversationDetailsScreen(
    /** Name shown until details load (the conversation's title). */
    title: String,
    isDirect: Boolean,
    avatarUrl: String?,
    actions: ConversationDetailsActions,
    /** Changes whenever the room changes on the server (its list entry); details reload then. */
    refreshKey: Any?,
    muted: Boolean,
    /** Messages with attachments in the loaded timeline, newest first. */
    media: List<MatrixMessage>,
    loadMedia: MediaLoader,
    onCall: (video: Boolean) -> Unit,
    onSearch: () -> Unit,
    onStarred: (() -> Unit)?,
    /** Starred messages in this conversation (Messages shows the count on the row). */
    starredCount: Int = 0,
    /** Opens the pinned messages; null when nothing is pinned. */
    onPinned: (() -> Unit)? = null,
    pinnedCount: Int = 0,
    onMedia: () -> Unit,
    onOpenMedia: (MatrixMessage) -> Unit,
    onBack: () -> Unit,
    /** Opened from ⋮ → Add people: asks whom to add as soon as the details are loaded, then reports [onAddPeopleShown]. */
    addPeople: Boolean = false,
    /** What this account chose for the conversation: chat theme, timed mute and snooze. */
    settings: ChatSettings = ChatSettings(),
    onChatTheme: () -> Unit = {},
    /** Whether the phone can translate by itself; without it there is nothing to choose. */
    canTranslate: Boolean = false,
    onAddPeopleShown: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var reload by remember { mutableIntStateOf(0) }
    var details by remember { mutableStateOf<RoomDetails?>(null) }
    var loadError by remember { mutableStateOf("") }
    LaunchedEffect(refreshKey, muted, reload) {
        try {
            details = actions.load()
            loadError = ""
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            loadError = failure.message ?: "Details couldn't be loaded."
        }
    }
    var dialog by remember { mutableStateOf<DetailsDialog?>(null) }
    var person by remember { mutableStateOf<RoomPerson?>(null) }
    var blockTarget by remember { mutableStateOf<RoomPerson?>(null) }
    var busy by remember { mutableStateOf(false) }
    var dialogError by remember { mutableStateOf("") }
    /** Runs a details change; [done] closes its dialog, a failure stays in the dialog (or the snackbar). */
    fun change(failure: String, done: String? = null, action: suspend () -> Unit) {
        scope.launch {
            busy = true
            dialogError = ""
            val message = try {
                action()
                dialog = null
                reload++
                done
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: Exception) {
                dialogError = problem.message ?: failure
                dialogError.takeIf { dialog == null }
            } finally {
                busy = false
            }
            // The snackbar outlives the change; the page is usable again meanwhile.
            if (message != null) {
                // What was said before gives way instead of holding this back.
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(message)
            }
        }
    }
    LaunchedEffect(addPeople, details) {
        val loaded = details ?: return@LaunchedEffect
        if (!addPeople) return@LaunchedEffect
        onAddPeopleShown()
        if (loaded.direct) dialog = DetailsDialog.CreateGroup
        else if (loaded.canInvite) dialog = DetailsDialog.AddPeople
        else scope.launch { snackbar.showSnackbar("Only this group's admins can add people.") }
    }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) change("The group photo couldn't be changed.", "Group photo updated") { actions.setAvatar(uri) }
    }
    val leaving = rememberPredictiveBack(onBack = onBack)
    val shown = details
    val name = shown?.name ?: title
    val direct = shown?.direct ?: isDirect
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = colors.surfaceContainer,
        // Messages: back arrow only; the large header names the conversation.
        topBar = { ListScreenTopBar("", onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        androidx.compose.foundation.lazy.LazyColumn(
            modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).testTag(DETAILS_LIST_TAG),
            contentPadding = sheetContentPadding(padding, top = 0.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "header") {
                Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box {
                        // The group photo's button has the corner; the network is named further down anyway.
                        BridgedAvatar(shown?.bridge?.takeUnless { shown.canSetAvatar && !direct }, mark = 28.dp) { Avatar(name = name, size = 96.dp, url = shown?.avatarUrl ?: avatarUrl) }
                        if (shown?.canSetAvatar == true && !direct) {
                            FilledTonalIconButton(
                                onClick = { avatarPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                enabled = !busy,
                                modifier = Modifier.align(Alignment.BottomEnd).offset(x = 6.dp, y = 6.dp).size(48.dp),
                            ) { Icon(Icons.Outlined.CameraAlt, contentDescription = "Change group photo") }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(name, style = MaterialTheme.typography.headlineSmall, color = colors.onPrimaryContainer, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
                    val subtitle = when {
                        shown == null -> null
                        direct -> shown.dmUserId
                        else -> shown.people.size.let { if (it == 1) "1 person" else "$it people" }
                    }
                    if (subtitle != null) {
                        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    }
                    shown?.topic?.let { topic ->
                        Text(
                            topic,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 8.dp),
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DetailsAction(Icons.Outlined.Call, "Voice call") { onCall(false) }
                        DetailsAction(Icons.Outlined.Videocam, "Video call") { onCall(true) }
                        DetailsAction(Icons.Outlined.Search, "Search", onSearch)
                    }
                }
            }
            if (shown == null) {
                item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        if (loadError.isBlank()) CircularProgressIndicator() else Text(loadError, color = colors.error)
                    }
                }
            } else {
                if (onStarred != null) item(key = "starred") {
                    SettingsGroup {
                        row {
                            SettingsRow(
                                "Starred",
                                icon = Icons.Outlined.StarOutline,
                                onClick = onStarred,
                                trailing = { CountAndChevron(starredCount) },
                            )
                        }
                        if (onPinned != null) row {
                            SettingsRow(
                                "Pinned messages",
                                icon = Icons.Outlined.PushPin,
                                onClick = onPinned,
                                trailing = { CountAndChevron(pinnedCount) },
                            )
                        }
                    }
                }
                item(key = "media") {
                    SettingsGroup {
                        row {
                            Column(Modifier.fillMaxWidth().clickable(onClick = onMedia)) {
                                SettingsRow(
                                    "Media & files",
                                    if (media.isEmpty()) "None in loaded messages" else if (media.size == 1) "1 item" else "${media.size} items",
                                    icon = Icons.Outlined.PermMedia,
                                )
                                if (media.isNotEmpty()) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(MEDIA_GAP),
                                    ) {
                                        media.take(4).forEach { message ->
                                            val attachment = message.attachment ?: return@forEach
                                            MediaTile(
                                                attachment,
                                                loadMedia,
                                                Modifier.weight(1f).aspectRatio(1f).clickable { onOpenMedia(message) },
                                            )
                                        }
                                        repeat(4 - media.take(4).size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                            }
                        }
                    }
                }
                // Messages: one card of what you can change here, blocking last and red.
                item(key = "settings") {
                    SettingsGroup {
                        row { SettingsRow("Chat theme", ChatTheme.of(settings.theme).label.takeIf { settings.theme != null }, icon = Icons.Outlined.Palette, onClick = onChatTheme) }
                        row {
                            val until = settings.snooze?.untilMillis?.takeIf { it > System.currentTimeMillis() }
                            if (until == null) SettingsRow("Snooze", "Out of the list until later", icon = Icons.Outlined.Snooze, onClick = { dialog = DetailsDialog.Snooze })
                            else SettingsRow("Snoozed", "Until ${snoozeTime(LocalContext.current, until)}", icon = Icons.Outlined.Snooze, trailing = { TextButton(onClick = { actions.snooze(null) }) { Text("Unsnooze") } })
                        }
                        row {
                            val until = timedMuteSummary(LocalContext.current, settings.mutedUntilMillis)
                            if (until == null) SettingsRow("Mute for…", icon = Icons.Outlined.NotificationsPaused, onClick = { dialog = DetailsDialog.MuteFor })
                            else SettingsRow("Muted for now", until, icon = Icons.Outlined.NotificationsPaused, trailing = { TextButton(onClick = { actions.muteUntil(null) }) { Text("Turn off") } })
                        }
                        row {
                            SettingsRow("Notifications", shown.notifications.label, icon = Icons.Outlined.Notifications, onClick = { dialogError = ""; dialog = DetailsDialog.Notifications })
                        }
                        if (canTranslate) row { SettingsRow("Translate messages", settings.translate.label, icon = Icons.Outlined.Translate, onClick = { dialog = DetailsDialog.Translate }) }
                        if (!direct && shown.canRename) {
                            row { SettingsRow("Group name", shown.name, icon = Icons.Outlined.Edit, onClick = { dialogError = ""; dialog = DetailsDialog.Rename }) }
                        }
                        if (!direct && shown.canSetTopic) {
                            row {
                                SettingsRow("Description", shown.topic ?: "Add a description", icon = Icons.Outlined.ChatBubbleOutline, onClick = { dialogError = ""; dialog = DetailsDialog.Topic })
                            }
                        }
                        row { SettingsRow("Archive", icon = Icons.Outlined.Archive, onClick = actions.archive) }
                        row { SettingsRow("Trash", icon = Icons.Outlined.Delete, onClick = { dialog = DetailsDialog.Delete }) }
                        if (!direct) row {
                            SettingsRow("Leave group", icon = Icons.AutoMirrored.Outlined.Logout, titleColor = colors.error, onClick = { dialog = DetailsDialog.Leave })
                        }
                        val other = shown.dmUserId
                        if (direct && other != null) {
                            row {
                                SettingsRow("Block & report spam", icon = Icons.Outlined.Block, titleColor = colors.error, onClick = {
                                    blockTarget = shown.people.firstOrNull { it.userId == other } ?: RoomPerson(other, name, null)
                                    dialog = DetailsDialog.Block
                                })
                            }
                        }
                    }
                }
                // Messages: a people card headed by who is here, with what adds more beside it.
                val others = shown.people.filterNot { it.isMe }
                val listed = if (direct) others else shown.people
                if (listed.isNotEmpty() || (!direct && shown.canInvite)) item(key = "people") {
                    Surface(shape = RoundedCornerShape(20.dp), color = colors.surface, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        Column(Modifier.padding(vertical = 4.dp)) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    when {
                                        !direct -> "People"
                                        others.size == 1 -> "1 other person"
                                        else -> "${others.size} other people"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                val add = when {
                                    direct -> "Create group" to DetailsDialog.CreateGroup
                                    shown.canInvite -> "Add people" to DetailsDialog.AddPeople
                                    else -> null
                                }
                                if (add != null) TextButton(onClick = { dialogError = ""; dialog = add.second }) {
                                    Icon(if (direct) Icons.Outlined.GroupAdd else Icons.Outlined.PersonAdd, contentDescription = null, modifier = Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(add.first)
                                }
                            }
                            listed.forEach { member -> PersonRow(member, onClick = if (member.isMe) null else ({ person = member })) }
                        }
                    }
                }
                item(key = "encryption") {
                    val network = shown.bridge
                    if (network != null) SettingsGroup {
                        row { SettingsRow("Network", listOfNotNull(network.name, network.part).joinToString(" · "), icon = Icons.Outlined.Hub) }
                        row { SettingsRow("Encrypted to the bridge", bridgeEncryptionSummary(network), icon = Icons.Outlined.Lock) }
                    } else SettingsGroup {
                        row {
                            SettingsRow(
                                "End-to-end encrypted",
                                encryptionSummary(shown, name),
                                icon = Icons.Outlined.Lock,
                                onClick = verifiable(shown, actions),
                            )
                        }
                    }
                }
            }
        }
    }

    val current = details
    when (dialog) {
        DetailsDialog.Notifications -> if (current != null) {
            ChoiceDialog(
                title = "Notifications",
                options = NotificationLevel.entries.map { it.label },
                summaries = listOf("Every new message", "Only when someone mentions you", "No notifications from this conversation"),
                selected = current.notifications.ordinal,
                onSelect = { index ->
                    val level = NotificationLevel.entries[index]
                    dialog = null
                    change("Notifications couldn't be changed.") { actions.setNotifications(level) }
                },
                onDismiss = { dialog = null },
            )
        }
        DetailsDialog.Translate -> ChoiceDialog(
            title = "Translate messages",
            options = TranslateOffer.entries.map { it.label },
            summaries = TranslateOffer.entries.map { it.summary },
            selected = settings.translate.ordinal,
            onSelect = { index ->
                dialog = null
                actions.setTranslate(TranslateOffer.entries[index])
            },
            onDismiss = { dialog = null },
            footnote = "Your phone translates them itself. The text isn't sent anywhere.",
        )
        DetailsDialog.Rename -> TextEntryDialog(
            title = "Group name",
            initial = current?.name.orEmpty(),
            label = "Name",
            confirm = "Save",
            busy = busy,
            error = dialogError,
            onConfirm = { value -> change("The group couldn't be renamed.", "Group renamed") { actions.rename(value) } },
            onDismiss = { dialog = null },
        )
        DetailsDialog.Topic -> TextEntryDialog(
            title = "Description",
            initial = current?.topic.orEmpty(),
            label = "Description",
            confirm = "Save",
            busy = busy,
            error = dialogError,
            allowBlank = true,
            onConfirm = { value -> change("The description couldn't be changed.", "Description updated") { actions.setTopic(value) } },
            onDismiss = { dialog = null },
        )
        DetailsDialog.AddPeople -> TextEntryDialog(
            title = "Add people",
            initial = "",
            label = "Matrix ID",
            placeholder = "@name:example.org",
            confirm = "Invite",
            busy = busy,
            error = dialogError,
            supporting = "They'll get an invitation to join this group. Messages sent before they join stay unreadable to them.",
            keyboardType = KeyboardType.Email,
            inputTag = ADD_PEOPLE_INPUT_TAG,
            validate = { if (isMatrixUserId(it.trim())) null else "Enter a Matrix ID such as @alice:example.org." },
            onConfirm = { value -> change("They couldn't be invited.", "Invited ${value.trim()}") { actions.invite(value.trim()) } },
            onDismiss = { dialog = null },
        )
        DetailsDialog.CreateGroup -> TextEntryDialog(
            title = "Create group",
            initial = "",
            label = "Matrix ID",
            placeholder = "@name:example.org",
            confirm = "Create",
            busy = busy,
            error = dialogError,
            supporting = "Starts a new encrypted group with $name and whoever you add. This conversation stays as it is.",
            keyboardType = KeyboardType.Email,
            inputTag = ADD_PEOPLE_INPUT_TAG,
            validate = {
                when {
                    !isMatrixUserId(it.trim()) -> "Enter a Matrix ID such as @alice:example.org."
                    it.trim() == current?.dmUserId -> "Add someone other than $name."
                    else -> null
                }
            },
            onConfirm = { value ->
                change("The group couldn't be created.") { actions.createGroup(listOfNotNull(current?.dmUserId, value.trim())) }
            },
            onDismiss = { dialog = null },
        )
        DetailsDialog.MuteFor -> MuteForDialog(onPick = { until -> dialog = null; actions.muteUntil(until) }, onDismiss = { dialog = null })
        DetailsDialog.Snooze -> SnoozeSheet(1, onPick = { choice -> dialog = null; actions.snooze(choice) }, onDismiss = { dialog = null })
        DetailsDialog.Block -> blockTarget?.let { target ->
            BlockDialog(target.name, target.userId, canReport = direct, onConfirm = { report ->
                dialog = null
                person = null
                if (report) actions.reportSpam(target.userId) else actions.block(target.userId)
            }, onDismiss = { dialog = null })
        }
        DetailsDialog.Delete -> TrashDialog(onConfirm = { dialog = null; actions.delete() }, onDismiss = { dialog = null })
        DetailsDialog.Leave -> LeaveGroupDialog(onConfirm = { dialog = null; actions.leave() }, onDismiss = { dialog = null })
        null -> Unit
    }

    person?.let { member ->
        PersonPopup(
            person = member,
            onMessage = {
                person = null
                actions.message(member.userId)
            },
            onBlock = {
                blockTarget = member
                dialog = DetailsDialog.Block
            },
            onDismiss = { person = null },
        )
    }
}

/** Media & files grid: Messages' four columns with 2dp gaps, edge to edge. */
internal const val MEDIA_COLUMNS = 4
internal val MEDIA_GAP = 2.dp

/** Confirms blocking someone; for a DM it also offers (ticked, as in Messages) to report the conversation as spam. */
@Composable
internal fun BlockDialog(name: String, userId: String, canReport: Boolean, onConfirm: (reportSpam: Boolean) -> Unit, onDismiss: () -> Unit) {
    var report by remember { mutableStateOf(canReport) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Block $name?") },
        text = {
            Column {
                Text(
                    "You won't receive calls or messages from $userId on any of your devices, and your conversations " +
                        "with them leave your list. Unblock them any time from Spam & blocked.",
                )
                if (canReport) Row(
                    Modifier.fillMaxWidth().padding(top = 16.dp).toggleable(value = report, role = Role.Checkbox, onValueChange = { report = it }),
                ) {
                    Checkbox(checked = report, onCheckedChange = null)
                    Column(Modifier.padding(start = 16.dp)) {
                        Text("Report as spam", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                        Text("Your homeserver is told that this conversation is spam. Messages aren't shared.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(report) }) { Text("Yes") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Confirms moving [count] conversations to the Trash. */
@Composable
internal fun TrashDialog(count: Int = 1, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (count == 1) "Move chat to trash?" else "Move $count chats to trash?") },
        text = {
            Text(
                if (count == 1) "You can restore it from the Trash for 30 days. After that it's deleted for good on all your devices."
                else "You can restore them from the Trash for 30 days. After that they're deleted for good on all your devices.",
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Move to trash") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun LeaveGroupDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Leave this group?") },
        text = { Text("You'll stop getting its messages, and it will be removed from your list on all your devices. Coming back takes a new invitation.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Leave") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** How many there are and the arrow that opens them. */
@Composable
private fun CountAndChevron(count: Int) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (count > 0) Text(count.toString(), style = MaterialTheme.typography.labelLarge, color = colors.primary)
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = colors.onSurfaceVariant)
    }
}

/** Verifies a DM's other person, when there is an identity to verify and it isn't already. */
private fun verifiable(details: RoomDetails, actions: ConversationDetailsActions): (() -> Unit)? {
    val userId = details.dmUserId ?: return null
    val verify = actions.verify ?: return null
    return if (details.dmIdentity == IdentityState.NotVerified || details.dmIdentity == IdentityState.Changed) ({ verify(userId) }) else null
}

/** Line under "End-to-end encrypted": the other person's identity in a DM, the group's scope otherwise. */
private fun encryptionSummary(details: RoomDetails, name: String): String = when {
    !details.direct -> "Messages and calls are encrypted for the people in this group"
    details.dmIdentity == IdentityState.Verified -> "You verified $name's identity"
    details.dmIdentity == IdentityState.Changed -> "$name's identity changed since you verified it. Tap to verify again."
    details.dmIdentity == IdentityState.NotVerified -> "$name's identity isn't verified. Tap to compare emoji."
    else -> "Messages and calls are encrypted"
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.DetailsAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    // Messages: equal-width tonal pills with the label underneath.
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
        Surface(
            onClick = onClick,
            shape = androidx.compose.foundation.shape.CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) {
            Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = label) }
        }
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp), maxLines = 1)
    }
}

private fun roleLabel(person: RoomPerson): String? = when {
    person.invited -> "Invited"
    person.role == PersonRole.Admin -> "Admin"
    person.role == PersonRole.Moderator -> "Moderator"
    else -> null
}

@Composable
private fun PersonRow(person: RoomPerson, onClick: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(name = person.name, size = 40.dp, url = person.avatarUrl)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(if (person.isMe) "You" else person.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(person.userId.takeIf { person.displayName != null || person.isMe }, roleLabel(person)).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Someone picked from the people card: Messages' large picture growing in over the dimmed page, with a row of actions under it. */
@Composable
internal fun PersonPopup(person: RoomPerson, onMessage: () -> Unit, onBlock: () -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val grow = remember { Animatable(0.8f) }
        LaunchedEffect(Unit) { grow.animateTo(1f, SendMotion.spatialDefault()) }
        PersonCard(person, onMessage, onBlock, Modifier.graphicsLayer { scaleX = grow.value; scaleY = grow.value })
    }
}

@Composable
internal fun PersonCard(person: RoomPerson, onMessage: () -> Unit, onBlock: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.width(240.dp).testTag(PERSON_SHEET_TAG), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(shape = RoundedCornerShape(28.dp), color = colors.surface) {
            Column {
                Avatar(name = person.name, size = 240.dp, url = person.avatarUrl, shape = RoundedCornerShape(28.dp))
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(person.name, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                    Text(
                        listOfNotNull(person.userId, roleLabel(person)).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        Surface(shape = RoundedCornerShape(32.dp), color = colors.surface) {
            Row(Modifier.fillMaxWidth().padding(8.dp)) {
                PersonAction(Icons.Outlined.ChatBubbleOutline, "Message", onMessage)
                PersonAction(Icons.Outlined.Block, "Block", onBlock)
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.PersonAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 4.dp))
    }
}

/** One-field dialog for group name, description and Add people. */
@Composable
internal fun TextEntryDialog(
    title: String,
    initial: String,
    label: String,
    confirm: String,
    busy: Boolean,
    error: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    placeholder: String? = null,
    supporting: String? = null,
    allowBlank: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    inputTag: String = DETAILS_TEXT_INPUT_TAG,
    validate: (String) -> String? = { null },
) {
    var value by remember(initial) { mutableStateOf(initial) }
    var showValidation by remember { mutableStateOf(false) }
    val problem = validate(value)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (supporting != null) Text(supporting, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it; showValidation = false },
                    label = { Text(label) },
                    placeholder = if (placeholder != null) {
                        { Text(placeholder) }
                    } else null,
                    singleLine = true,
                    enabled = !busy,
                    isError = error.isNotBlank() || (showValidation && problem != null),
                    keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth().testTag(inputTag),
                )
                val message = error.ifBlank { if (showValidation) problem.orEmpty() else "" }
                if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (problem != null) showValidation = true else onConfirm(value) },
                enabled = !busy && (allowBlank || value.isNotBlank()) && value != initial,
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )
}

/** Details → Media & files: every attachment in the loaded messages, newest first; tap to view or open. */
@Composable
internal fun MediaGridScreen(
    media: List<MatrixMessage>,
    loadMedia: MediaLoader,
    onOpen: (MatrixMessage) -> Unit,
    onLoadOlder: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val leaving = rememberPredictiveBack(onBack = onBack)
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = colors.surfaceContainer,
        topBar = { ListScreenTopBar("Media & files", onBack) },
    ) { padding ->
        // Messages: a four-column edge-to-edge grid with hairline gaps.
        Surface(modifier = Modifier.fillMaxSize().padding(padding), color = colors.surface) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(MEDIA_COLUMNS),
                modifier = Modifier.testTag(MEDIA_GRID_TAG),
                contentPadding = PaddingValues(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(MEDIA_GAP),
                verticalArrangement = Arrangement.spacedBy(MEDIA_GAP),
            ) {
                if (media.isEmpty()) {
                    item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                        EmptyListText("Photos, videos and files in this conversation appear here.")
                    }
                }
                items(media, key = { it.id }) { message ->
                    val attachment = message.attachment ?: return@items
                    MediaTile(attachment, loadMedia, Modifier.fillMaxWidth().aspectRatio(1f).clickable { onOpen(message) }, rounded = false)
                }
                item(key = "older", span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                        TextButton(onClick = onLoadOlder) { Text("Load older messages") }
                    }
                }
            }
        }
    }
}
