package dev.send.matrix

import android.speech.SpeechRecognizer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow
import org.matrix.rustcomponents.sdk.RoomListServiceState

/** The words under a group of settings. */
@Composable
private fun SettingsNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 28.dp),
    )
}

/** A radio button with its words, the whole row picking it. */
@Composable
private fun SettingsRadioRow(label: String, selected: Boolean, summary: String? = null, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            if (summary != null) Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal fun connectionLabel(state: RoomListServiceState): String = str(
    when (state) {
        RoomListServiceState.RUNNING -> R.string.connection_connected
        RoomListServiceState.ERROR, RoomListServiceState.TERMINATED -> R.string.connection_not_connected
        else -> R.string.connection_connecting
    },
)

/** Settings → Chat & messaging: where messages go, what is downloaded unasked, and how things are sent. */
@Composable
internal fun MessagingSettingsPage(
    accountId: String?,
    connection: StateFlow<RoomListServiceState>?,
    photoQuality: PhotoQuality,
    onPhotoQuality: (PhotoQuality) -> Unit,
    undoSendSeconds: Int,
    onUndoSend: (Int) -> Unit,
    contactRows: Boolean,
    onContactRows: ((Boolean) -> Unit)?,
    contactNames: ContactNamesSharing?,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val settings = remember { SendSettings.get(context) }
    val onMobile by settings.downloadOnMobile.collectAsState()
    val roaming by settings.downloadRoaming.collectAsState()
    val marks by settings.networkMarks.collectAsState()
    var choosingQuality by rememberSaveable { mutableStateOf(false) }
    var choosingUndo by rememberSaveable { mutableStateOf(false) }
    SettingsPage(str(R.string.chat_and_messaging), onBack, large = true) {
        val server = accountId?.substringAfter(':', "").orEmpty()
        if (server.isNotEmpty() || connection != null) {
            SectionLabel(str(R.string.connection))
            SettingsGroup {
                if (server.isNotEmpty()) row { SettingsRow(str(R.string.homeserver), server) }
                if (connection != null) row {
                    val state by connection.collectAsState()
                    SettingsRow(str(R.string.status), connectionLabel(state))
                }
            }
        }
        SectionLabel(str(R.string.auto_download))
        SettingsGroup {
            row { SettingsSwitchRow(str(R.string.auto_download_over_mobile_data), onMobile, settings::setDownloadOnMobile, summary = str(R.string.photos_videos_and_gifs_in_conversations)) }
            row { SettingsSwitchRow(str(R.string.auto_download_while_roaming), roaming, settings::setDownloadRoaming, summary = str(R.string.charges_may_apply)) }
        }
        SectionLabel(str(R.string.section_sending))
        SettingsGroup {
            row { SettingsRow(str(R.string.photo_quality), photoQuality.label, onClick = { choosingQuality = true }) }
            row { SettingsRow(str(R.string.undo_send), if (undoSendSeconds == 0) str(R.string.off) else str(R.string.messages_wait, undoSendLabel(undoSendSeconds)), onClick = { choosingUndo = true }) }
        }
        SectionLabel(str(R.string.conversations))
        SettingsGroup {
            row { SettingsSwitchRow(str(R.string.show_network_on_pictures), marks, settings::setNetworkMarks, summary = str(R.string.a_small_icon_of_the_network_on)) }
            if (onContactRows != null) {
                row { SettingsSwitchRow(str(R.string.show_samtal_in_your_contacts), contactRows, onContactRows, summary = str(R.string.adds_a_row_to_contacts_with_a, str(R.string.message_on_samtal))) }
            }
            if (contactNames != null) row { ContactNamesRow(contactNames) }
        }
        SettingsNote(str(R.string.samtal_sends_over_matrix_no_sms))
    }
    if (choosingQuality) {
        ChoiceDialog(
            title = str(R.string.photo_quality),
            options = PhotoQuality.entries.map { it.label },
            summaries = PhotoQuality.entries.map { it.summary },
            selected = photoQuality.ordinal,
            onSelect = { index -> choosingQuality = false; onPhotoQuality(PhotoQuality.entries[index]) },
            onDismiss = { choosingQuality = false },
        )
    }
    if (choosingUndo) {
        ChoiceDialog(
            title = str(R.string.undo_send),
            options = UNDO_SEND_CHOICES.map(::undoSendLabel),
            selected = UNDO_SEND_CHOICES.indexOf(undoSendSeconds),
            onSelect = { index -> choosingUndo = false; onUndoSend(UNDO_SEND_CHOICES[index]) },
            onDismiss = { choosingUndo = false },
        )
    }
}

/** Settings → Spam & content protection. There is no detection of any kind to choose a level of. */
@Composable
internal fun ProtectionSettingsPage(onBlocked: () -> Unit, onBack: () -> Unit) {
    SettingsPage(str(R.string.spam_and_content_protection), onBack, large = true) {
        AccountHeading()
        SettingsGroup { row { SettingsRow(str(R.string.spam_blocked), onClick = onBlocked) } }
        SettingsNote(str(R.string.invitations_from_people_you_dont_know_wait))
        SettingsNote(str(R.string.samtal_doesnt_scan_messages))
    }
}

/** Settings → What others can see. */
@Composable
internal fun VisibilitySettingsPage(
    onProfile: (() -> Unit)?,
    readReceipts: Boolean,
    onReadReceipts: (Boolean) -> Unit,
    typingIndicators: Boolean,
    onTypingIndicators: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    SettingsPage(str(R.string.what_others_can_see), onBack, large = true) {
        if (onProfile != null) {
            AccountHeading()
            SettingsGroup { row { SettingsRow(str(R.string.profile), str(R.string.the_name_and_photo_others_see), onClick = onProfile) } }
        }
        SettingsGroup {
            row { SettingsSwitchRow(str(R.string.send_read_receipts), readReceipts, onReadReceipts) }
            row { SettingsSwitchRow(str(R.string.show_typing_indicators), typingIndicators, onTypingIndicators) }
        }
    }
}

/** Settings → Reactions & effects. */
@Composable
internal fun ReactionsSettingsPage(expressive: Boolean, onExpressive: (Boolean) -> Unit, onBack: () -> Unit) {
    SettingsPage(str(R.string.reactions_and_effects), onBack, large = true) {
        SectionLabel(str(R.string.animations))
        SettingsGroup { row { SettingsSwitchRow(str(R.string.show_expressive_animations), expressive, onExpressive) } }
    }
}

/** Settings → Suggestions. [smartReplies] says whether they are on; the rows open their pages. */
@Composable
internal fun SuggestionsSettingsPage(smartReplies: Boolean, onSmartReplies: () -> Unit, onNudges: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val nudges by remember { NudgeStore.get(context) }.settings.collectAsState()
    SettingsPage(str(R.string.suggestions), onBack, large = true) {
        SettingsGroup {
            row { SettingsRow(str(R.string.smart_replies), str(if (smartReplies) R.string.setting_on else R.string.off), onClick = onSmartReplies) }
            row { SettingsRow(str(R.string.nudges), nudgeSummary(nudges), onClick = onNudges) }
        }
        SettingsNote(str(R.string.suggestions_are_made_on_this_phone))
    }
}

/** Settings → Suggestions → Smart replies. */
@Composable
internal fun SmartRepliesSettingsPage(smartReplies: Boolean, onSmartReplies: (Boolean) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { SendSettings.get(context) }
    val sendsAtOnce by settings.smartReplySends.collectAsState()
    SettingsPage(str(R.string.smart_replies), onBack, large = true) {
        SettingsGroup { row { SettingsSwitchRow(str(R.string.suggest_replies), smartReplies, onSmartReplies, summary = str(R.string.show_suggested_reply_options)) } }
        if (smartReplies) {
            SectionLabel(str(R.string.when_you_select_a_reply))
            SettingsGroup(Modifier.selectableGroup()) {
                row { SettingsRadioRow(str(R.string.edit_before_sending), !sendsAtOnce, str(R.string.create_draft)) { settings.setSmartReplySends(false) } }
                row { SettingsRadioRow(str(R.string.send_immediately), sendsAtOnce, str(R.string.send_directly)) { settings.setSmartReplySends(true) } }
            }
        }
    }
}

/** Settings → Automatic previews. */
@Composable
internal fun PreviewsSettingsPage(
    linkPreviews: Boolean,
    onLinkPreviews: (Boolean) -> Unit,
    streetMaps: Boolean,
    onStreetMaps: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val settings = remember { SendSettings.get(context) }
    val wifiOnly by settings.previewsWifiOnly.collectAsState()
    SettingsPage(str(R.string.automatic_previews), onBack, large = true) {
        SettingsGroup { row { SettingsSwitchRow(str(R.string.show_web_link_previews), linkPreviews, onLinkPreviews) } }
        SettingsNote(str(R.string.previews_are_fetched_by_your_homeserver_which))
        SettingsGroup { row { SettingsSwitchRow(str(R.string.show_street_maps), streetMaps, onStreetMaps) } }
        SettingsNote(str(R.string.maps_of_shared_places_come_from_openfreemap))
        SettingsGroup {
            row { SettingsSwitchRow(str(R.string.only_download_previews_on_wi_fi), wifiOnly, settings::setPreviewsWifiOnly, summary = str(R.string.not_over_mobile_data_or_metered)) }
        }
    }
}

@Composable
internal fun TranscriptsRow(onClick: () -> Unit) {
    val context = LocalContext.current
    val shown by remember { SendSettings.get(context) }.transcripts.collectAsState()
    SettingsRow(str(R.string.voice_message_transcription), str(if (shown) R.string.setting_on else R.string.off), icon = Icons.Outlined.Article, onClick = onClick)
}

/** Settings → Voice message transcription. */
@Composable
internal fun TranscriptsSettingsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { SendSettings.get(context) }
    val shown by settings.transcripts.collectAsState()
    val possible = remember { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }
    SettingsPage(str(R.string.voice_message_transcription), onBack, large = true) {
        SettingsGroup { row { SettingsSwitchRow(str(R.string.show_transcripts_of_voice_messages), shown, settings::setTranscripts) } }
        SettingsNote(str(R.string.voice_messages_are_transcribed_on_this_phone))
        if (!possible) SettingsNote(str(R.string.this_phone_cant_transcribe_itself))
    }
}

/** Settings → Swipe actions: each direction as it looks, with a way to change it. */
@Composable
internal fun SwipeActionsPage(actions: SwipeActions, onChange: (SwipeActions) -> Unit, onBack: () -> Unit) {
    var customizingStart by rememberSaveable { mutableStateOf<Boolean?>(null) }
    SettingsPage(str(R.string.swipe_actions), onBack, large = true) {
        SwipeDirection(str(R.string.swipe_right), actions.start, fromStart = true) { customizingStart = true }
        SwipeDirection(str(R.string.swipe_left), actions.end, fromStart = false) { customizingStart = false }
    }
    val start = customizingStart ?: return
    val current = if (start) actions.start else actions.end
    AlertDialog(
        onDismissRequest = { customizingStart = null },
        title = { Text(str(if (start) R.string.swipe_right else R.string.swipe_left)) },
        text = {
            Column(Modifier.selectableGroup()) {
                SwipeAction.entries.forEach { choice ->
                    SettingsRadioRow(choice.label, selected = current == choice) {
                        customizingStart = null
                        onChange(if (start) actions.copy(start = choice) else actions.copy(end = choice))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { customizingStart = null }) { Text(str(R.string.cancel)) } },
    )
}

/** One direction: its name and action, "Customize", and a drawing of a row swiped that way. */
@Composable
private fun SwipeDirection(title: String, action: SwipeAction, fromStart: Boolean, onCustomize: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 28.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(action.label, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            TextButton(onClick = onCustomize) { Text(str(R.string.customize)) }
        }
        Surface(shape = RoundedCornerShape(20.dp), color = colors.surface, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            Row(Modifier.height(88.dp), verticalAlignment = Alignment.CenterVertically) {
                if (fromStart) SwipeTrack(action)
                Row(Modifier.weight(1f).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (fromStart) {
                        Box(Modifier.size(48.dp).background(colors.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.Person, contentDescription = null, tint = colors.onSurfaceVariant)
                        }
                        Spacer(Modifier.width(16.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.fillMaxWidth(0.5f).height(16.dp).clip(CircleShape).background(colors.surfaceContainerHigh))
                        Box(Modifier.fillMaxWidth(0.9f).height(16.dp).clip(CircleShape).background(colors.surfaceContainerHigh))
                    }
                }
                if (!fromStart) SwipeTrack(action)
            }
        }
    }
}

/** What shows where the row has moved away; nothing for Off. */
@Composable
private fun SwipeTrack(action: SwipeAction) {
    val colors = MaterialTheme.colorScheme
    // The colours and pictures of the list's own swipe.
    val (track, onTrack) = when (action) {
        SwipeAction.Delete -> colors.error to colors.onError
        SwipeAction.MarkRead -> colors.tertiary to colors.onTertiary
        SwipeAction.Snooze -> colors.secondary to colors.onSecondary
        SwipeAction.Archive -> colors.primary to colors.onPrimary
        SwipeAction.None -> return
    }
    Box(Modifier.width(80.dp).fillMaxHeight().background(track), contentAlignment = Alignment.Center) {
        Icon(
            when (action) {
                SwipeAction.Delete -> Icons.Outlined.Delete
                SwipeAction.MarkRead -> Icons.Outlined.MarkEmailUnread
                SwipeAction.Snooze -> Icons.Outlined.Snooze
                else -> Icons.Outlined.Archive
            },
            contentDescription = null,
            tint = onTrack,
        )
    }
}
