package dev.send.matrix

import android.app.LocaleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Swipe
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import org.matrix.rustcomponents.sdk.RoomListServiceState
import kotlinx.coroutines.launch

internal const val PROFILE_NAME_TAG = "profileName"

/** Android keeps the language picked for one app; its page lists those in `resources.properties` and `res/values-*`. */
@Composable
private fun LanguageRow() {
    val context = LocalContext.current
    val picked = remember { context.getSystemService(LocaleManager::class.java)?.applicationLocales?.takeIf { !it.isEmpty }?.get(0) }
    SettingsRow(
        str(R.string.language),
        picked?.let { locale -> locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) } } ?: str(R.string.the_phones_language),
        icon = Icons.Outlined.Language,
        onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null))) } },
    )
}

/** Settings → Swipe actions, in a line. */
private fun swipeSummary(actions: SwipeActions): String = str(R.string.right_left, actions.start.label, actions.end.label)

private fun previewsSummary(links: Boolean, maps: Boolean): String = str(
    when {
        links && maps -> R.string.show_all_previews
        links -> R.string.show_only_web_link_previews
        maps -> R.string.show_only_street_maps
        else -> R.string.dont_show_previews
    },
)

/** The pages that open from Settings. */
private enum class SettingsSubpage {
    Messaging, Protection, Visibility, Reactions, Swipes, Suggestions, SmartReplies, Nudges, Previews, Transcripts, QuietHours, Developer, Bridges
}

/** Account menu → Settings, laid out like Messages settings: groups under headings, the details on pages of their own. */
@Composable
internal fun SettingsScreen(
    notificationSummary: String,
    onNotifications: () -> Unit,
    sounds: Boolean,
    onSounds: (Boolean) -> Unit,
    theme: ThemeChoice,
    onTheme: (ThemeChoice) -> Unit,
    wallpaperColors: Boolean = true,
    onWallpaperColors: (Boolean) -> Unit = {},
    linkPreviews: Boolean,
    onLinkPreviews: (Boolean) -> Unit,
    streetMaps: Boolean = true,
    onStreetMaps: (Boolean) -> Unit = {},
    swipeActions: SwipeActions = SwipeActions(),
    onSwipeActions: (SwipeActions) -> Unit = {},
    pinchToZoom: Boolean = true,
    onPinchToZoom: (Boolean) -> Unit = {},
    expressive: Boolean = true,
    onExpressive: (Boolean) -> Unit = {},
    smartReplies: Boolean = true,
    onSmartReplies: (Boolean) -> Unit = {},
    readReceipts: Boolean = true,
    onReadReceipts: (Boolean) -> Unit = {},
    typingIndicators: Boolean = true,
    photoQuality: PhotoQuality = PhotoQuality.Optimized,
    onPhotoQuality: (PhotoQuality) -> Unit = {},
    onTypingIndicators: (Boolean) -> Unit = {},
    undoSendSeconds: Int = 0,
    onUndoSend: (Int) -> Unit = {},
    /** Whether contacts with a Matrix ID have a row for Send in the contacts app. */
    contactRows: Boolean = false,
    /** Null leaves the row out. */
    onContactRows: ((Boolean) -> Unit)? = null,
    /** Shares contacts' names with the account's other devices; null, for any but a Beeper account, leaves the row out. */
    contactNames: ContactNamesSharing? = null,
    /** Opens Android's page for Send's conversation bubbles; null leaves the row out. */
    onBubbles: (() -> Unit)? = null,
    securitySummary: String,
    onSecurity: () -> Unit,
    /** Opens Privacy (app lock, what notifications show); null leaves the row out. */
    onPrivacy: (() -> Unit)? = null,
    privacySummary: String = "",
    onDevices: () -> Unit,
    onBlocked: () -> Unit,
    onArchived: () -> Unit,
    onTrash: () -> Unit = {},
    onAbout: () -> Unit,
    /** Whom quiet hours can let through. */
    conversations: List<MatrixRoom> = emptyList(),
    /** Whose quiet hours these are; null leaves the row out. */
    accountId: String? = null,
    /** What Developer options says about this account; null leaves the row out. */
    status: (suspend () -> List<StatusLine>)? = null,
    /** How a Beeper account's bridges are connected; null, for any other account, leaves the row out. */
    bridges: (suspend () -> List<BridgeStatus>)? = null,
    /** Opens the name and photo others see; null leaves the row out. */
    onProfile: (() -> Unit)? = null,
    /** How the connection to the homeserver is; null leaves the row out. */
    connection: StateFlow<RoomListServiceState>? = null,
    /** Reopens Settings for another account, unified kept; null shows only this account's heading. */
    onAccountSettings: ((String) -> Unit)? = null,
    onBack: () -> Unit,
) {
    var choosingTheme by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableStateOf<SettingsSubpage?>(null) }
    // Kept here, so that coming back from a page finds the list where it was left.
    val saved = rememberSaveableStateHolder()
    val close = { page = null }
    when (page) {
        SettingsSubpage.Messaging -> return MessagingSettingsPage(
            accountId, connection, photoQuality, onPhotoQuality, undoSendSeconds, onUndoSend, contactRows, onContactRows, contactNames, onBack = close,
        )
        SettingsSubpage.Protection -> return ProtectionSettingsPage(onBlocked, onBack = close)
        SettingsSubpage.Visibility -> return VisibilitySettingsPage(onProfile, readReceipts, onReadReceipts, typingIndicators, onTypingIndicators, onBack = close)
        SettingsSubpage.Reactions -> return ReactionsSettingsPage(expressive, onExpressive, onBack = close)
        SettingsSubpage.Swipes -> return SwipeActionsPage(swipeActions, onSwipeActions, onBack = close)
        SettingsSubpage.Suggestions -> return SuggestionsSettingsPage(
            smartReplies, onSmartReplies = { page = SettingsSubpage.SmartReplies }, onNudges = { page = SettingsSubpage.Nudges }, onBack = close,
        )
        SettingsSubpage.SmartReplies -> return SmartRepliesSettingsPage(smartReplies, onSmartReplies, onBack = { page = SettingsSubpage.Suggestions })
        SettingsSubpage.Nudges -> return NudgesPage(onBack = { page = SettingsSubpage.Suggestions })
        SettingsSubpage.Previews -> return PreviewsSettingsPage(linkPreviews, onLinkPreviews, streetMaps, onStreetMaps, onBack = close)
        SettingsSubpage.Transcripts -> return TranscriptsSettingsPage(onBack = close)
        SettingsSubpage.QuietHours -> if (accountId != null) return QuietHoursPage(accountId, conversations, onBack = close)
        SettingsSubpage.Developer -> if (status != null) return DeveloperOptionsPage(status, onBack = close)
        SettingsSubpage.Bridges -> if (bridges != null) return BridgesPage(bridges, onBack = close)
        null -> Unit
    }
    // Then it is among what is only this account's.
    val several = LocalAccountChoice.current?.several == true
    saved.SaveableStateProvider("settings") {
        SettingsPage(str(R.string.settings), onBack, large = true) {
            SectionLabel(str(R.string.connectivity))
            SettingsGroup {
                row { SettingsRow(str(R.string.chat_and_messaging), str(R.string.connection_downloads_and_sending), icon = Icons.Outlined.ChatBubbleOutline, onClick = { page = SettingsSubpage.Messaging }) }
            }
            SectionLabel(str(R.string.safety_and_privacy))
            SettingsGroup {
                row { SettingsRow(str(R.string.spam_and_content_protection), str(R.string.blocked_people_and_message_requests), icon = Icons.Outlined.Shield, onClick = { page = SettingsSubpage.Protection }) }
                row { SettingsRow(str(R.string.what_others_can_see), str(R.string.profile_read_receipts_and_typing), icon = Icons.Outlined.Visibility, onClick = { page = SettingsSubpage.Visibility }) }
                if (onPrivacy != null) row { SettingsRow(str(R.string.privacy), privacySummary, icon = Icons.Outlined.Lock, onClick = onPrivacy) }
            }
            SectionLabel(str(R.string.notifications_and_sound))
            SettingsGroup {
                row { SettingsRow(str(R.string.notifications), notificationSummary, icon = Icons.Outlined.Notifications, onClick = onNotifications) }
                if (accountId != null && !several) row { QuietHoursRow(accountId) { page = SettingsSubpage.QuietHours } }
                row { SettingsSwitchRow(str(R.string.message_sounds), sounds, onSounds, summary = str(R.string.play_sounds_when_sending_or_receiving), icon = Icons.Outlined.MusicNote) }
                if (onBubbles != null) row { SettingsRow(str(R.string.bubbles), icon = Icons.Outlined.PictureInPictureAlt, onClick = onBubbles) }
            }
            SectionLabel(str(R.string.display))
            SettingsGroup {
                row { SettingsRow(str(R.string.theme), theme.label, icon = Icons.Outlined.Palette, onClick = { choosingTheme = true }) }
                row { SettingsSwitchRow(str(R.string.wallpaper_colors), wallpaperColors, onWallpaperColors, summary = str(R.string.use_the_colors_of_your_phones_wallpaper), icon = Icons.Outlined.Wallpaper) }
                row { SettingsSwitchRow(str(R.string.pinch_to_zoom), pinchToZoom, onPinchToZoom, summary = str(R.string.resize_message_text_with_a_pinch), icon = Icons.Outlined.FormatSize) }
                row { SettingsRow(str(R.string.reactions_and_effects), str(R.string.expressive_animations), icon = Icons.Outlined.EmojiEmotions, onClick = { page = SettingsSubpage.Reactions }) }
                row { SettingsRow(str(R.string.swipe_actions), swipeSummary(swipeActions), icon = Icons.Outlined.Swipe, onClick = { page = SettingsSubpage.Swipes }) }
                row { LanguageRow() }
            }
            SectionLabel(str(R.string.smart_features_and_suggestions))
            SettingsGroup {
                row { SettingsRow(str(R.string.suggestions), str(R.string.smart_replies_and_nudges), icon = Icons.Outlined.AutoAwesome, onClick = { page = SettingsSubpage.Suggestions }) }
                row { SettingsRow(str(R.string.automatic_previews), previewsSummary(linkPreviews, streetMaps), icon = Icons.Outlined.Link, onClick = { page = SettingsSubpage.Previews }) }
                row { TranscriptsRow { page = SettingsSubpage.Transcripts } }
            }
            SectionLabel(str(R.string.account))
            // Unified: every account is listed and pickable; the rows below are the picked one's.
            if (onAccountSettings != null && LocalAccountChoice.current?.unified == true) {
                SettingsAccounts(onAccountSettings)
                Spacer(Modifier.height(8.dp))
            } else AccountHeading()
            SettingsGroup {
                if (accountId != null && several) row { QuietHoursRow(accountId) { page = SettingsSubpage.QuietHours } }
                row { SettingsRow(str(R.string.security), securitySummary, icon = Icons.Outlined.Security, onClick = onSecurity) }
                row { SettingsRow(str(R.string.devices), str(R.string.sessions_signed_in_to_your_account), icon = Icons.Outlined.Devices, onClick = onDevices) }
                if (bridges != null) row { SettingsRow(str(R.string.bridges), icon = Icons.Outlined.Hub, onClick = { page = SettingsSubpage.Bridges }) }
                row { SettingsRow(str(R.string.archived), icon = Icons.Outlined.Archive, onClick = onArchived) }
                row { SettingsRow(str(R.string.trash), str(R.string.deleted_conversations_kept_for_30_days), icon = Icons.Outlined.Delete, onClick = onTrash) }
            }
            SectionLabel(str(R.string.about_this_app))
            SettingsGroup {
                row {
                    val context = LocalContext.current
                    SettingsRow(str(R.string.about_licenses), str(R.string.samtal_agpl_3_0, remember { appVersion(context) }), icon = Icons.Outlined.Info, onClick = onAbout)
                }
                if (status != null) row { SettingsRow(str(R.string.developer_options), str(R.string.sync_status_and_debug_log), icon = Icons.Outlined.BugReport, onClick = { page = SettingsSubpage.Developer }) }
            }
        }
    }
    if (choosingTheme) {
        ChoiceDialog(
            title = str(R.string.choose_theme),
            options = ThemeChoice.entries.map { it.label },
            selected = theme.ordinal,
            onSelect = { index -> choosingTheme = false; onTheme(ThemeChoice.entries[index]) },
            onDismiss = { choosingTheme = false },
        )
    }
}

/** A Beeper account's bridges and how their logins are connected; asked when opened, and nothing can be done to them. */
@Composable
internal fun BridgesPage(load: suspend () -> List<BridgeStatus>, onBack: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var bridges by remember { mutableStateOf<List<BridgeStatus>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        failed = false
        try {
            bridges = load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Exception) {
            android.util.Log.w("Send", "The bridges can't be listed: ${problem.javaClass.simpleName}")
            failed = true
        }
    }
    SettingsPage(str(R.string.bridges), onBack) {
        val list = bridges
        when {
            failed -> Column(Modifier.padding(horizontal = 28.dp)) {
                Text(str(R.string.the_bridges_couldnt_be_listed), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { attempt++ }) { Text(str(R.string.try_again)) }
            }
            list == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { LoadingShapes() }
            list.isEmpty() -> Text(str(R.string.this_account_has_no_bridges), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 28.dp))
            else -> list.forEach { bridge ->
                SectionLabel(bridge.label)
                SettingsGroup {
                    val logins = bridge.logins
                    when {
                        logins == null -> row { SettingsRow(str(R.string.bridge_unavailable)) }
                        logins.isEmpty() -> row { SettingsRow(str(R.string.bridge_not_signed_in)) }
                        else -> logins.forEach { login -> row { SettingsRow(login.name, bridgeStateLabel(login.state)) } }
                    }
                }
            }
        }
    }
}

private fun bridgeStateLabel(state: BridgeState): String = str(
    when (state) {
        BridgeState.CONNECTED -> R.string.bridge_connected
        BridgeState.CONNECTING -> R.string.bridge_connecting
        BridgeState.RETRYING -> R.string.bridge_disconnected_retrying
        BridgeState.SIGNED_OUT -> R.string.bridge_signed_out
        BridgeState.NOT_WORKING -> R.string.bridge_not_working
        BridgeState.UNKNOWN -> R.string.bridge_status_unknown
    },
)

/** Android's settings for whether this app's conversations may open as bubbles. */
internal fun openBubbleSettings(context: android.content.Context) {
    val intent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS)
        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
    try {
        context.startActivity(intent)
    } catch (_: android.content.ActivityNotFoundException) {
        android.widget.Toast.makeText(context, str(R.string.this_device_doesnt_support_bubbles), android.widget.Toast.LENGTH_LONG).show()
    }
}

/** Account card → profile: display name and photo others see, and the Matrix ID with copy. */
@Composable
internal fun ProfileScreen(
    userId: String,
    profile: OwnProfile?,
    setName: suspend (String) -> Unit,
    setAvatar: suspend (Uri) -> Unit,
    removeAvatar: suspend () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val savedName = profile?.displayName.orEmpty()
    var name by rememberSaveable(savedName) { mutableStateOf(savedName) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            launchGuarded(scope, { busy = it }, { error = it }, str(R.string.your_photo_couldnt_be_changed)) {
                setAvatar(uri)
                scope.launch { snackbar.showSnackbar(str(R.string.profile_photo_updated)) }
            }
        }
    }
    val shownName = savedName.ifBlank { userId.removePrefix("@").substringBefore(':') }
    SettingsPage(str(R.string.profile), onBack, snackbar) {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box {
                Avatar(name = shownName, size = 120.dp, url = profile?.avatarUrl)
                FilledTonalIconButton(
                    onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    enabled = !busy,
                    modifier = Modifier.align(Alignment.BottomEnd).offset(x = 4.dp, y = 4.dp),
                ) { Icon(Icons.Outlined.CameraAlt, contentDescription = str(R.string.change_profile_photo)) }
            }
            if (profile?.avatarUrl != null) {
                TextButton(
                    onClick = {
                        launchGuarded(scope, { busy = it }, { error = it }, str(R.string.your_photo_couldnt_be_removed)) {
                            removeAvatar()
                            scope.launch { snackbar.showSnackbar(str(R.string.profile_photo_removed)) }
                        }
                    },
                    enabled = !busy,
                ) { Text(str(R.string.remove_photo)) }
            } else {
                Spacer(Modifier.height(12.dp))
            }
            Text(shownName, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
        }
        SettingsGroup {
            row {
                Column(Modifier.padding(16.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(str(R.string.name)) },
                        singleLine = true,
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth().testTag(PROFILE_NAME_TAG),
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            str(R.string.people_you_chat_with_see_this_name),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = {
                                launchGuarded(scope, { busy = it }, { error = it }, str(R.string.your_name_couldnt_be_changed)) {
                                    setName(name)
                                    scope.launch { snackbar.showSnackbar(str(R.string.name_updated)) }
                                }
                            },
                            enabled = !busy && name.isNotBlank() && name.trim() != savedName,
                        ) { Text(str(R.string.save)) }
                    }
                }
            }
            row {
                SettingsRow(
                    title = str(R.string.matrix_id),
                    summary = userId,
                    trailing = {
                        IconButton(onClick = {
                            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(str(R.string.matrix_id), userId))
                            scope.launch { snackbar.showSnackbar(str(R.string.matrix_id_copied)) }
                        }) { Icon(Icons.Outlined.ContentCopy, contentDescription = str(R.string.copy_matrix_id)) }
                    },
                )
            }
        }
        if (busy) {
            Row(Modifier.padding(horizontal = 28.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(str(R.string.saving), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (error.isNotBlank()) {
            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 28.dp))
        }
    }
}
