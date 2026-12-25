package dev.send.matrix

import androidx.compose.runtime.collectAsState
import androidx.compose.material.icons.outlined.Contacts
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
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
    val setTheme: (ChatLook) -> Unit = {},
    /** Photos as wallpapers; null where there is nowhere to keep them. */
    val wallpaperPhotos: WallpaperPhotos? = null,
    val setTranslate: (TranslateOffer) -> Unit = {},
    /** Compares emoji with a DM's other person; null when this device can't. */
    val verify: ((userId: String) -> Unit)? = null,
    /** Silences message notifications until then ("Mute for…"); null ends that. */
    val muteUntil: (untilMillis: Long?) -> Unit = {},
    /** Takes the conversation out of the list until a time, and returns there; null ends the snooze. */
    val snooze: (SnoozeFor?) -> Unit = {},
    /** Looks up the conversation's photos, files and links, also in messages that aren't loaded. */
    val openShared: (suspend () -> SharedContent)? = null,
    /** Moves the conversation to the locked ones; null leaves the row out. */
    val lock: ConversationLock? = null,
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
    /** The conversation's photos, files and links. */
    shared: SharedContentHolder,
    loadMedia: MediaLoader,
    onCall: (video: Boolean) -> Unit,
    /** False where a call would ring nobody. */
    callsReach: Boolean = true,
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
            loadError = failure.message ?: str(R.string.details_couldnt_be_loaded)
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
        // A Matrix group around a bridge's contact wouldn't reach the other network.
        if (loaded.directByBridge) return@LaunchedEffect
        if (loaded.direct) dialog = DetailsDialog.CreateGroup
        else if (loaded.canInvite) dialog = DetailsDialog.AddPeople
        else scope.launch { snackbar.showSnackbar(str(R.string.only_this_groups_admins_can_add_people)) }
    }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) change(str(R.string.the_group_photo_couldnt_be_changed), str(R.string.group_photo_updated)) { actions.setAvatar(uri) }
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
                            ) { Icon(Icons.Outlined.CameraAlt, contentDescription = str(R.string.change_group_photo)) }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(name, style = MaterialTheme.typography.headlineSmall, color = colors.onPrimaryContainer, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
                    val subtitle = when {
                        shown == null -> null
                        direct -> shown.dmUserId
                        else -> shown.people.size.let { plural(R.plurals.people, it) }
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
                        if (shown?.encrypted != false && callsReach) {
                            DetailsAction(Icons.Outlined.Call, str(R.string.voice_call)) { onCall(false) }
                            DetailsAction(Icons.Outlined.Videocam, str(R.string.video_call)) { onCall(true) }
                        }
                        DetailsAction(Icons.Outlined.Search, str(R.string.search), onSearch)
                    }
                }
            }
            if (shown == null) {
                item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        if (loadError.isBlank()) LoadingShapes() else Text(loadError, color = colors.error)
                    }
                }
            } else {
                if (onStarred != null) item(key = "starred") {
                    SettingsGroup {
                        row {
                            SettingsRow(
                                str(R.string.starred),
                                icon = Icons.Outlined.StarOutline,
                                onClick = onStarred,
                                trailing = { CountAndChevron(starredCount) },
                            )
                        }
                        if (onPinned != null) row {
                            SettingsRow(
                                str(R.string.pinned_messages),
                                icon = Icons.Outlined.PushPin,
                                onClick = onPinned,
                                trailing = { CountAndChevron(pinnedCount) },
                            )
                        }
                    }
                }
                item(key = "media") { SharedContentCard(shared, loadMedia, onSeeAll = onMedia, onOpen = onOpenMedia) }
                // Messages: one card of what you can change here, blocking last and red.
                item(key = "settings") {
                    SettingsGroup {
                        shown.dmUserId?.let { other ->
                            row {
                                val context = LocalContext.current
                                val contact = PhoneContacts.shown(other)
                                var missing by remember { mutableStateOf(false) }
                                SettingsRow(
                                    if (contact != null) str(R.string.view_contact) else str(R.string.add_to_contacts),
                                    if (missing) str(R.string.no_contacts_app_is_available) else contact?.name,
                                    icon = if (contact != null) Icons.Outlined.Contacts else Icons.Outlined.PersonAdd,
                                    onClick = { missing = !openContact(context, other, shown.name, contact) },
                                )
                            }
                        }
                        row { SettingsRow(str(R.string.chat_theme), listOfNotNull(ChatTheme.of(settings.theme).label.takeIf { settings.theme != null }, ChatWallpaper.of(settings.wallpaper)?.label ?: str(R.string.photo).takeIf { settings.wallpaper != null }).joinToString(", ").ifEmpty { null }, icon = Icons.Outlined.Palette, onClick = onChatTheme) }
                        row {
                            val until = settings.snooze?.untilMillis?.takeIf { it > System.currentTimeMillis() }
                            if (until == null) SettingsRow(str(R.string.snooze), str(R.string.out_of_the_list_until_later), icon = Icons.Outlined.Snooze, onClick = { dialog = DetailsDialog.Snooze })
                            else SettingsRow(str(R.string.snoozed), str(R.string.until, snoozeTime(LocalContext.current, until)), icon = Icons.Outlined.Snooze, trailing = { TextButton(onClick = { actions.snooze(null) }) { Text(str(R.string.unsnooze)) } })
                        }
                        row {
                            val until = timedMuteSummary(LocalContext.current, settings.mutedUntilMillis)
                            if (until == null) SettingsRow(str(R.string.mute_for), icon = Icons.Outlined.NotificationsPaused, onClick = { dialog = DetailsDialog.MuteFor })
                            else SettingsRow(str(R.string.muted_for_now), until, icon = Icons.Outlined.NotificationsPaused, trailing = { TextButton(onClick = { actions.muteUntil(null) }) { Text(str(R.string.turn_off)) } })
                        }
                        row {
                            SettingsRow(str(R.string.notifications), shown.notifications.label, icon = Icons.Outlined.Notifications, onClick = { dialogError = ""; dialog = DetailsDialog.Notifications })
                        }
                        if (canTranslate) row { SettingsRow(str(R.string.translate_messages), settings.translate.label, icon = Icons.Outlined.Translate, onClick = { dialog = DetailsDialog.Translate }) }
                        if (!direct && shown.canRename) {
                            row { SettingsRow(str(R.string.group_name), shown.name, icon = Icons.Outlined.Edit, onClick = { dialogError = ""; dialog = DetailsDialog.Rename }) }
                        }
                        if (!direct && shown.canSetTopic) {
                            row {
                                SettingsRow(str(R.string.description), shown.topic ?: str(R.string.add_a_description), icon = Icons.Outlined.ChatBubbleOutline, onClick = { dialogError = ""; dialog = DetailsDialog.Topic })
                            }
                        }
                        actions.lock?.let { lock -> row { LockConversationRow(lock) } }
                        row { SettingsRow(str(R.string.archive), icon = Icons.Outlined.Archive, onClick = actions.archive) }
                        row { SettingsRow(str(R.string.trash), icon = Icons.Outlined.Delete, onClick = { dialog = DetailsDialog.Delete }) }
                        if (!direct) row {
                            SettingsRow(str(R.string.leave_group), icon = Icons.AutoMirrored.Outlined.Logout, titleColor = colors.error, onClick = { dialog = DetailsDialog.Leave })
                        }
                        val other = shown.dmUserId
                        if (direct && other != null) {
                            row {
                                SettingsRow(str(R.string.block_report_spam), icon = Icons.Outlined.Block, titleColor = colors.error, onClick = {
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
                                        !direct -> str(R.string.people_2)
                                        else -> plural(R.plurals.other_people, others.size)
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                val add = when {
                                    shown.directByBridge -> null
                                    direct -> str(R.string.create_group) to DetailsDialog.CreateGroup
                                    shown.canInvite -> str(R.string.add_people) to DetailsDialog.AddPeople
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
                        row { SettingsRow(str(R.string.network), listOfNotNull(network.name, network.part).joinToString(" · "), icon = Icons.Outlined.Hub) }
                        row { if (shown.encrypted) SettingsRow(str(R.string.encrypted_to_the_bridge), bridgeEncryptionSummary(network), icon = Icons.Outlined.Lock) else NotEncryptedRow() }
                    } else SettingsGroup {
                        row {
                            if (!shown.encrypted) NotEncryptedRow() else SettingsRow(
                                str(R.string.end_to_end_encrypted),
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
                title = str(R.string.notifications),
                options = NotificationLevel.entries.map { it.label },
                summaries = listOf(str(R.string.every_new_message), str(R.string.only_when_someone_mentions_you), str(R.string.no_notifications_from_this_conversation)),
                selected = current.notifications.ordinal,
                onSelect = { index ->
                    val level = NotificationLevel.entries[index]
                    dialog = null
                    change(str(R.string.notifications_couldnt_be_changed)) { actions.setNotifications(level) }
                },
                onDismiss = { dialog = null },
            )
        }
        DetailsDialog.Translate -> ChoiceDialog(
            title = str(R.string.translate_messages),
            options = TranslateOffer.entries.map { it.label },
            summaries = TranslateOffer.entries.map { it.summary },
            selected = settings.translate.ordinal,
            onSelect = { index ->
                dialog = null
                actions.setTranslate(TranslateOffer.entries[index])
            },
            onDismiss = { dialog = null },
            footnote = str(R.string.your_phone_translates_them_itself_the_text),
        )
        DetailsDialog.Rename -> TextEntryDialog(
            title = str(R.string.group_name),
            // Made of the names of its people it may have some from the phone's contacts, which are nobody else's business.
            initial = current?.takeIf { it.hasOwnName }?.name.orEmpty(),
            label = str(R.string.name),
            confirm = str(R.string.save),
            busy = busy,
            error = dialogError,
            onConfirm = { value -> change(str(R.string.the_group_couldnt_be_renamed), str(R.string.group_renamed)) { actions.rename(value) } },
            onDismiss = { dialog = null },
        )
        DetailsDialog.Topic -> TextEntryDialog(
            title = str(R.string.description),
            initial = current?.topic.orEmpty(),
            label = str(R.string.description),
            confirm = str(R.string.save),
            busy = busy,
            error = dialogError,
            allowBlank = true,
            onConfirm = { value -> change(str(R.string.the_description_couldnt_be_changed), str(R.string.description_updated)) { actions.setTopic(value) } },
            onDismiss = { dialog = null },
        )
        DetailsDialog.AddPeople -> TextEntryDialog(
            title = str(R.string.add_people),
            initial = "",
            label = str(R.string.matrix_id),
            placeholder = "@name:example.org",
            confirm = str(R.string.invite),
            busy = busy,
            error = dialogError,
            supporting = str(R.string.theyll_get_an_invitation_to_join_this),
            keyboardType = KeyboardType.Email,
            inputTag = ADD_PEOPLE_INPUT_TAG,
            validate = { if (isMatrixUserId(it.trim())) null else str(R.string.enter_a_matrix_id_such_as_alice) },
            onConfirm = { value -> change(str(R.string.they_couldnt_be_invited), str(R.string.invited, value.trim())) { actions.invite(value.trim()) } },
            onDismiss = { dialog = null },
        )
        DetailsDialog.CreateGroup -> TextEntryDialog(
            title = str(R.string.create_group),
            initial = "",
            label = str(R.string.matrix_id),
            placeholder = "@name:example.org",
            confirm = str(R.string.create),
            busy = busy,
            error = dialogError,
            supporting = str(R.string.starts_a_new_encrypted_group_with_and, name),
            keyboardType = KeyboardType.Email,
            inputTag = ADD_PEOPLE_INPUT_TAG,
            validate = {
                when {
                    !isMatrixUserId(it.trim()) -> str(R.string.enter_a_matrix_id_such_as_alice)
                    it.trim() == current?.dmUserId -> str(R.string.add_someone_other_than, name)
                    else -> null
                }
            },
            onConfirm = { value ->
                change(str(R.string.the_group_couldnt_be_created)) { actions.createGroup(listOfNotNull(current?.dmUserId, value.trim())) }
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

/** The photo grid: Messages' four columns with 2dp gaps, edge to edge. */
internal const val MEDIA_COLUMNS = 4
internal val MEDIA_GAP = 2.dp

/** Confirms blocking someone; for a DM it also offers (ticked, as in Messages) to report the conversation as spam. */
@Composable
internal fun BlockDialog(name: String, userId: String, canReport: Boolean, onConfirm: (reportSpam: Boolean) -> Unit, onDismiss: () -> Unit) {
    var report by remember { mutableStateOf(canReport) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(str(R.string.block, name)) },
        text = {
            Column {
                Text(
                    str(R.string.you_wont_receive_calls_or_messages_from, userId),
                )
                if (canReport) Row(
                    Modifier.fillMaxWidth().padding(top = 16.dp).toggleable(value = report, role = Role.Checkbox, onValueChange = { report = it }),
                ) {
                    Checkbox(checked = report, onCheckedChange = null)
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(str(R.string.report_as_spam), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                        Text(str(R.string.your_homeserver_is_told_that_this_conversation), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(report) }) { Text(str(R.string.yes)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) } },
    )
}

/** Confirms moving [count] conversations to the Trash. */
@Composable
internal fun TrashDialog(count: Int = 1, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (count == 1) str(R.string.move_chat_to_trash) else plural(R.plurals.move_chats_to_trash, count)) },
        text = {
            Text(
                if (count == 1) str(R.string.you_can_restore_it_from_the_trash)
                else str(R.string.you_can_restore_them_from_the_trash),
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(str(R.string.move_to_trash)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) } },
    )
}

@Composable
internal fun LeaveGroupDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(str(R.string.leave_this_group)) },
        text = { Text(str(R.string.youll_stop_getting_its_messages_and_it)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(str(R.string.leave)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) } },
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

@Composable
private fun NotEncryptedRow() = SettingsRow(str(R.string.not_encrypted), str(R.string.the_servers_this_conversation_passes_through_can), icon = Icons.Outlined.LockOpen)

/** Line under "End-to-end encrypted": the other person's identity in a DM, the group's scope otherwise. */
private fun encryptionSummary(details: RoomDetails, name: String): String = when {
    !details.direct -> str(R.string.messages_and_calls_are_encrypted_for_the)
    details.dmIdentity == IdentityState.Verified -> str(R.string.you_verified_s_identity, name)
    details.dmIdentity == IdentityState.Changed -> str(R.string.s_identity_changed_since_you_verified_it_tap, name)
    details.dmIdentity == IdentityState.NotVerified -> str(R.string.s_identity_isnt_verified_tap_to_compare, name)
    else -> str(R.string.messages_and_calls_are_encrypted)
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
    person.invited -> str(R.string.invited_2)
    person.role == PersonRole.Admin -> str(R.string.admin)
    person.role == PersonRole.Moderator -> str(R.string.moderator)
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
            Text(if (person.isMe) str(R.string.you) else person.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    val context = LocalContext.current
    val contact = PhoneContacts.shown(person.userId)
    val findContacts = rememberContactsAccess(person.userId)
    var noContactsApp by remember { mutableStateOf(false) }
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
                    val note = if (noContactsApp) str(R.string.no_contacts_app_is_available) else if (person.contactName != null) person.displayName else contact?.let { str(R.string.in_your_contacts_as, it.name) }
                    if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    if (findContacts != null) TextButton(onClick = findContacts, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text(str(R.string.show_their_name_from_your_contacts)) }
                }
            }
        }
        Surface(shape = RoundedCornerShape(32.dp), color = colors.surface) {
            Row(Modifier.fillMaxWidth().padding(8.dp)) {
                PersonAction(Icons.Outlined.ChatBubbleOutline, str(R.string.message_verb), onMessage)
                PersonAction(if (contact != null) Icons.Outlined.Contacts else Icons.Outlined.PersonAdd, if (contact != null) str(R.string.contact) else str(R.string.add_contact)) {
                    noContactsApp = !openContact(context, person.userId, person.name, contact)
                }
                PersonAction(Icons.Outlined.Block, str(R.string.block_2), onBlock)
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
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(str(R.string.cancel)) } },
    )
}
