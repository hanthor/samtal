package dev.send.matrix

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MarkChatRead
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.matrix.rustcomponents.sdk.BackupState
import org.matrix.rustcomponents.sdk.RecoveryState
import org.matrix.rustcomponents.sdk.VerificationState

internal const val RECOVERY_KEY_TAG = "recoveryKey"
internal const val RECOVERY_KEY_INPUT_TAG = "recoveryKeyInput"
/** After this long without an answer, the waiting screen says what to check. */
private const val NO_ANSWER_MS = 20_000L

/** One object, so that a password manager is told the same thing each time. */
internal val RecoveryKeyContentType = ContentType.Password + ContentType(RECOVERY_KEY_HINT)

/** Beside the password while signing in: as a password too, it would be filled with the account's own. */
internal val RecoveryKeyBesidePassword = ContentType(RECOVERY_KEY_HINT)

internal const val DECRYPTION_ACTION_TAG = "decryptionAction"

/** One-line state for the account menu's Security row. */
internal fun securitySummary(verification: VerificationState, recovery: RecoveryState): String {
    val device = when (verification) {
        VerificationState.VERIFIED -> str(R.string.device_verified)
        VerificationState.UNVERIFIED -> str(R.string.device_not_verified)
        VerificationState.UNKNOWN -> str(R.string.checking_device)
    }
    val backup = when (recovery) {
        RecoveryState.ENABLED -> str(R.string.recovery_on)
        RecoveryState.DISABLED -> str(R.string.recovery_off)
        RecoveryState.INCOMPLETE -> str(R.string.recovery_key_needed)
        RecoveryState.UNKNOWN -> str(R.string.checking_recovery)
    }
    return "$device · $backup"
}

/** Account menu opened from the home top bar's account button, laid out like Messages' account card. */
@Composable
internal fun AccountSheet(
    userId: String,
    securitySummary: String,
    onSecurity: () -> Unit,
    onSignOut: () -> Unit,
    onDismiss: () -> Unit,
    /** Opens Settings (Messages: account menu → Messages settings). */
    onSettings: () -> Unit,
    /** Display name and avatar shown on the account card. */
    profile: OwnProfile? = null,
    /** Opens the profile page from the account card; null leaves the card inert. */
    onProfile: (() -> Unit)? = null,
    /** Opens the Archived conversations screen (Messages: account menu → Archived). */
    onArchived: (() -> Unit)? = null,
    /** Opens the Snoozed conversations. */
    onSnoozed: (() -> Unit)? = null,
    /** Opens the locked conversations, after asking who it is; null while there are none. */
    onLocked: (() -> Unit)? = null,
    /** Opens Spam & blocked. */
    onBlocked: (() -> Unit)? = null,
    /** Opens the Trash (Messages: account menu → Trash). */
    onTrash: (() -> Unit)? = null,
    /** Marks every conversation read; null while none is unread, which leaves the row out. */
    onMarkAllRead: (() -> Unit)? = null,
    /** Opens a page of one of several accounts. */
    onAccountPlace: (accountId: String, place: Place) -> Unit = { _, _ -> },
) {
    val colors = MaterialTheme.colorScheme
    BackHandler(onBack = onDismiss)
    // Messages shows this as a page of its own: grouped white cards on the app's background.
    Surface(color = colors.surfaceContainer, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.statusBarsPadding().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp)) {
                Text("Samtal", style = MaterialTheme.typography.titleLarge, modifier = Modifier.align(Alignment.Center))
                IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterEnd)) {
                    Icon(Icons.Filled.Close, contentDescription = str(R.string.close))
                }
            }
            Column(Modifier.widthIn(max = 480.dp).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val name = profile?.displayName?.takeIf { it.isNotBlank() }
                // Several accounts are all alike: each has a row, with what is its own behind it.
                val several = LocalAccountChoice.current?.several == true
                if (!several) AccountCard {
                    Row(
                        Modifier.fillMaxWidth()
                            .background(colors.surfaceContainerLowest)
                            .then(if (onProfile != null) Modifier.clickable(onClickLabel = str(R.string.profile), onClick = onProfile) else Modifier)
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(name = name ?: userId.removePrefix("@").substringBefore(':'), size = 48.dp, url = profile?.avatarUrl)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name ?: userId, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (name != null) userId else str(R.string.matrix_account),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                AccountList(onLeave = onDismiss, onPlace = onAccountPlace)
                if (onArchived != null || onTrash != null || onBlocked != null || onMarkAllRead != null) AccountCard {
                    if (onArchived != null) AccountMenuRow(Icons.Outlined.Archive, str(R.string.archived), null, onArchived)
                    if (onSnoozed != null) AccountMenuRow(Icons.Outlined.Snooze, str(R.string.snoozed), null, onSnoozed)
                    if (onLocked != null) AccountMenuRow(Icons.Outlined.Lock, str(R.string.locked_conversations), null, onLocked)
                    if (onTrash != null) AccountMenuRow(Icons.Outlined.Delete, str(R.string.trash), null, onTrash)
                    if (onBlocked != null) AccountMenuRow(Icons.Outlined.Block, str(R.string.spam_blocked), null, onBlocked)
                    if (onMarkAllRead != null) AccountMenuRow(Icons.Outlined.MarkChatRead, str(R.string.mark_all_as_read), null, onMarkAllRead)
                }
                AccountCard {
                    if (!several) AccountMenuRow(Icons.Outlined.Security, str(R.string.security), securitySummary, onSecurity)
                    AccountMenuRow(Icons.Outlined.Settings, str(R.string.settings), null, onSettings)
                }
                if (!several) AccountCard { AccountMenuRow(Icons.AutoMirrored.Outlined.Logout, str(R.string.sign_out), null, onSignOut) }
            }
        }
    }
}

/** One group of rows on the account page: a rounded card whose rows are separated by the background showing through. */
@Composable
private fun AccountCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)), verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
}

@Composable
private fun AccountMenuRow(icon: ImageVector, label: String, subtitle: String?, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLowest).clickable(onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(label, style = MaterialTheme.typography.labelLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Confirms sign-out, warning when this device's keys aren't covered by recovery. */
@Composable
internal fun SignOutDialog(
    recoveryEnabled: Boolean,
    busy: Boolean,
    /** A recovery setup's keys are still uploading; signing out waits for them (see MatrixRepository.logout). */
    backupUploading: Boolean = false,
    error: String,
    onSetUpRecovery: () -> Unit,
    onSignOut: () -> Unit,
    onSignOutLocally: () -> Unit,
    onDismiss: () -> Unit,
    /** Opens the place that tries the recovery key while this device can still be signed in; null when there is none. */
    onCheckKey: (() -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        icon = { Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = null) },
        title = { Text(if (recoveryEnabled) str(R.string.sign_out_2) else str(R.string.sign_out_without_recovery)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LocalAccountChoice.current?.takeIf { it.several }?.current?.let { Text(it.userId, style = MaterialTheme.typography.titleSmall) }
                Text(
                    if (backupUploading) {
                        str(R.string.your_message_keys_are_still_backing_up)
                    } else if (recoveryEnabled) {
                        str(R.string.your_message_keys_are_backed_up_to)
                    } else {
                        str(R.string.recovery_isnt_set_up_on_this_device)
                    },
                )
                if (onCheckKey != null) {
                    Text(str(R.string.send_keeps_no_copy_of_your_recovery_key))
                    OutlinedButton(onClick = onCheckKey, enabled = !busy) { Text(str(R.string.check_recovery_key)) }
                }
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(str(R.string.signing_out))
                    }
                }
                if (error.isNotBlank()) {
                    Text(
                        str(R.string.your_homeserver_couldnt_sign_this_session_out, error),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            if (error.isNotBlank()) {
                TextButton(onClick = onSignOutLocally, enabled = !busy) { Text(str(R.string.sign_out_on_this_device_only)) }
            } else {
                TextButton(onClick = onSignOut, enabled = !busy) { Text(if (recoveryEnabled) str(R.string.sign_out) else str(R.string.sign_out_anyway)) }
            }
        },
        dismissButton = {
            Row {
                if (!recoveryEnabled) {
                    TextButton(onClick = onSetUpRecovery, enabled = !busy) { Text(str(R.string.set_up_recovery)) }
                }
                TextButton(onClick = onDismiss, enabled = !busy) { Text(str(R.string.cancel)) }
            }
        },
    )
}

/** Messages-style banner at the top of the conversation list while this session is unverified. */
@Composable
internal fun VerifyDeviceBanner(onVerify: () -> Unit, onDismiss: () -> Unit, account: String? = null) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(24.dp),
        color = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer,
    ) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 4.dp)) {
            Row {
                Icon(Icons.Outlined.GppMaybe, contentDescription = null)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(if (account == null) str(R.string.verify_this_device) else str(R.string.verify_this_device_for, account), style = MaterialTheme.typography.titleMedium)
                    Text(
                        str(R.string.confirm_its_you_from_another_session_or),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Row(Modifier.align(Alignment.End)) {
                TextButton(onClick = onDismiss) { Text(str(R.string.not_now)) }
                TextButton(onClick = onVerify) { Text(str(R.string.verify)) }
            }
        }
    }
}

/** Muted placeholder for an event this device can't decrypt yet; the SDK replaces it once the key arrives. */
@Composable
internal fun UndecryptableBubble(
    failure: DecryptionFailure,
    isFromMe: Boolean,
    shape: Shape,
    isLastInGroup: Boolean,
    actionLabel: String?,
    onAction: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp),
        contentAlignment = if (isFromMe) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Surface(
            shape = shape,
            color = colors.surfaceContainerLow,
            contentColor = colors.onSurfaceVariant,
            border = BorderStroke(1.dp, colors.surfaceContainerHighest),
            modifier = Modifier.widthIn(max = 280.dp),
        ) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = if (actionLabel != null) 2.dp else 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(str(R.string.waiting_for_this_message), style = MaterialTheme.typography.bodyLarge, fontStyle = FontStyle.Italic)
                }
                Text(failure.explanation, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                if (actionLabel != null) {
                    TextButton(
                        onClick = onAction,
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                        modifier = Modifier.testTag(DECRYPTION_ACTION_TAG),
                    ) {
                        Text(actionLabel)
                    }
                }
            }
        }
    }
}

internal val DecryptionFailure.explanation: String
    get() = when (this) {
        DecryptionFailure.MissingKey -> str(R.string.the_key_for_this_encrypted_message_hasnt)
        DecryptionFailure.SentBeforeJoined -> str(R.string.this_message_was_sent_before_you_joined)
        DecryptionFailure.UnverifiedDevice -> str(R.string.verify_this_device_to_read_messages_sent)
        DecryptionFailure.BackupDisabled -> str(R.string.messages_sent_before_you_signed_in_here)
        DecryptionFailure.WithheldForUnverified -> str(R.string.the_sender_only_shares_messages_with_verified)
        DecryptionFailure.WithheldBySender -> str(R.string.the_sender_didnt_share_this_message_with)
        DecryptionFailure.SenderIdentityChanged -> str(R.string.the_senders_verified_identity_changed_so_this)
        DecryptionFailure.InsecureSenderDevice -> str(R.string.this_was_sent_from_a_device_its)
    }

/** Whether verifying this device or entering the recovery key can make the message readable. */
internal val DecryptionFailure.fixableOnThisDevice: Boolean
    get() = when (this) {
        DecryptionFailure.MissingKey,
        DecryptionFailure.UnverifiedDevice,
        DecryptionFailure.BackupDisabled,
        DecryptionFailure.WithheldForUnverified -> true
        DecryptionFailure.SentBeforeJoined,
        DecryptionFailure.WithheldBySender,
        DecryptionFailure.SenderIdentityChanged,
        DecryptionFailure.InsecureSenderDevice -> false
    }

/** Device verification and recovery (key backup) for the signed-in account. */
@Composable
internal fun SecurityScreen(
    account: AccountInfo?,
    verification: VerificationState,
    recovery: RecoveryState,
    backup: BackupState,
    /** A recovery setup's keys are still uploading in the background. */
    backupUploading: Boolean = false,
    hasOtherDevices: Boolean,
    onBack: () -> Unit,
    onVerifyWithDevice: () -> Unit,
    enableRecovery: suspend (onProgress: (String) -> Unit) -> String,
    recover: suspend (String) -> Unit,
    /** Makes a new recovery key while the old one's backup stays; null leaves it out. */
    changeKey: (suspend () -> String)? = null,
    /** Starts over with a new identity; see [startIdentityReset]. Null leaves it out. */
    startReset: (suspend () -> PendingReset?)? = null,
    state: SecurityState = remember { SecurityState() },
) {
    val colors = MaterialTheme.colorScheme
    // Leaving mid-operation would hide how it ends; leaving before the key is saved would lose it.
    val locked = state.busy || state.recoveryKey != null
    fun back() {
        when {
            locked -> Unit
            state.pending != null -> state.abandonReset()
            state.page != SecurityPage.Overview -> state.open(SecurityPage.Overview)
            else -> {
                state.open(SecurityPage.Overview)
                onBack()
            }
        }
    }
    fun setUpRecovery() {
        state.open(SecurityPage.SetUp)
        state.progress = str(R.string.starting)
        state.run({ it.message ?: str(R.string.recovery_couldnt_be_set_up) }) { state.recoveryKey = enableRecovery { state.progress = it } }
    }
    fun submitRecoveryKey(key: String, saved: Boolean) = state.run({ recoveryFailure(key, it) }) {
        recover(key)
        state.open(SecurityPage.Overview)
        state.keyToSave = key.takeUnless { saved }
        state.notice = str(R.string.recovery_key_accepted_your_message_history_is)
    }
    fun onKeySaved() {
        state.keyToSave = null
        state.recoveryKey = null
        state.open(SecurityPage.Overview)
    }
    BackHandler { back() }
    Scaffold(
        containerColor = colors.surfaceContainer,
        topBar = {
            Surface(color = colors.surfaceContainer, modifier = Modifier.statusBarsPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = ::back, enabled = !locked) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back))
                    }
                    Text(
                        if (state.page == SecurityPage.Overview) str(R.string.security) else str(R.string.recovery),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        },
    ) { innerPadding ->
        ContentSheet(innerPadding) {
            AnimatedContent(
                targetState = state.page,
                transitionSpec = { if (targetState.ordinal > initialState.ordinal) SendMotion.open else SendMotion.close },
                label = "SecurityPage",
            ) { current ->
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (current) {
                        SecurityPage.Overview -> {
                        val typed = state.keyToSave
                        if (typed != null && account != null) {
                            Text(str(R.string.save_this_key_for_next_time), style = MaterialTheme.typography.bodyMedium)
                            SaveRecoveryKeyButton(account.userId, typed, Modifier.fillMaxWidth())
                        }
                        SecurityOverview(
                            account = account,
                            verification = verification,
                            recovery = recovery,
                            backup = backup,
                            backupUploading = backupUploading,
                            hasOtherDevices = hasOtherDevices,
                            notice = state.notice,
                            onVerifyWithDevice = onVerifyWithDevice,
                            onEnterKey = { state.open(SecurityPage.EnterKey) },
                            onSetUp = ::setUpRecovery,
                            onChangeKey = if (changeKey == null) null else ({ state.open(SecurityPage.ChangeKey) }),
                            onReset = if (startReset == null) null else ({ state.open(SecurityPage.Reset) }),
                        )
                        }
                        SecurityPage.SetUp -> RecoverySetUp(
                            working = state.working,
                            progress = state.progress,
                            failure = state.failure,
                            userId = account?.userId,
                            recoveryKey = state.recoveryKey,
                            backupUploading = backupUploading,
                            onRetry = ::setUpRecovery,
                            onDone = ::onKeySaved,
                        )
                        SecurityPage.EnterKey -> RecoveryKeyEntry(
                            working = state.working,
                            failure = state.failure,
                            onSubmit = ::submitRecoveryKey,
                        )
                        SecurityPage.ChangeKey -> {
                            val newKey = state.recoveryKey
                            if (newKey != null) RecoveryKeyReveal(account?.userId, newKey, ::onKeySaved)
                            else ChangeRecoveryKey(state.working, state.failure) {
                                if (changeKey != null) state.run({ it.message ?: str(R.string.the_recovery_key_couldnt_be_changed) }) { state.recoveryKey = changeKey() }
                            }
                        }
                        SecurityPage.Reset -> ResetIdentity(state, onStart = { if (startReset != null) state.startReset(startReset) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SecurityOverview(
    account: AccountInfo?,
    verification: VerificationState,
    recovery: RecoveryState,
    backup: BackupState,
    backupUploading: Boolean = false,
    hasOtherDevices: Boolean,
    notice: String,
    onVerifyWithDevice: () -> Unit,
    onEnterKey: () -> Unit,
    onSetUp: () -> Unit,
    onChangeKey: (() -> Unit)?,
    onReset: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val recoveryExists = recovery == RecoveryState.ENABLED || recovery == RecoveryState.INCOMPLETE
    if (notice.isNotBlank()) Text(notice, style = MaterialTheme.typography.bodyMedium, color = colors.primary)
    SecurityCard(
        icon = when (verification) {
            VerificationState.VERIFIED -> Icons.Outlined.VerifiedUser
            VerificationState.UNVERIFIED -> Icons.Outlined.GppMaybe
            VerificationState.UNKNOWN -> Icons.Outlined.Devices
        },
        iconTint = if (verification == VerificationState.UNVERIFIED) colors.error else colors.primary,
        title = str(R.string.this_device),
        status = when (verification) {
            VerificationState.VERIFIED -> str(R.string.verified)
            VerificationState.UNVERIFIED -> str(R.string.not_verified)
            VerificationState.UNKNOWN -> str(R.string.checking)
        },
    ) {
        if (account != null) {
            Text(str(R.string.session, account.deviceId), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        when (verification) {
            VerificationState.VERIFIED -> Text(str(R.string.this_device_can_read_your_encrypted_messages))
            VerificationState.UNVERIFIED -> {
                Text(str(R.string.verify_this_device_to_read_your_encrypted))
                if (hasOtherDevices) Button(onClick = onVerifyWithDevice) { Text(str(R.string.verify_this_device)) }
                if (recoveryExists) OutlinedButton(onClick = onEnterKey) { Text(str(R.string.verify_with_recovery_key)) }
                if (!hasOtherDevices && !recoveryExists) {
                    Text(
                        str(R.string.no_other_verified_session_or_recovery_key),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            VerificationState.UNKNOWN -> Text(str(R.string.checking_this_devices_encryption_status))
        }
    }
    SecurityCard(
        icon = Icons.Outlined.Key,
        iconTint = colors.primary,
        title = str(R.string.recovery),
        status = when (recovery) {
            RecoveryState.ENABLED -> str(R.string.on_2)
            RecoveryState.DISABLED -> str(R.string.off)
            RecoveryState.INCOMPLETE -> str(R.string.needs_your_recovery_key)
            RecoveryState.UNKNOWN -> str(R.string.checking)
        },
    ) {
        Text(
            when (recovery) {
                RecoveryState.ENABLED -> str(R.string.your_message_keys_are_backed_up_to_your)
                RecoveryState.DISABLED -> str(R.string.set_up_recovery_so_you_dont_lose)
                RecoveryState.INCOMPLETE -> str(R.string.recovery_is_set_up_for_your_account)
                RecoveryState.UNKNOWN -> str(R.string.checking_recovery_2)
            },
        )
        Text(str(R.string.key_backup, backupLabel(backup)), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        if (backupUploading) Text(str(R.string.your_message_keys_are_still_backing_up), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        when (recovery) {
            RecoveryState.DISABLED ->
                // Secret storage must hold this account's cross-signing keys, which only a verified device has.
                if (verification == VerificationState.VERIFIED) {
                    Button(onClick = onSetUp) { Text(str(R.string.set_up_recovery)) }
                } else {
                    Text(str(R.string.verify_this_device_first_to_set_up), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            RecoveryState.INCOMPLETE ->
                // An unverified device has this button above, with the other way to verify it.
                if (verification != VerificationState.UNVERIFIED) Button(onClick = onEnterKey) { Text(str(R.string.enter_recovery_key)) }
            RecoveryState.ENABLED ->
                // Only a verified device has the secrets that the new key has to lock.
                {
                    OutlinedButton(onClick = onEnterKey) { Text(str(R.string.check_recovery_key)) }
                    if (onChangeKey != null && verification == VerificationState.VERIFIED) OutlinedButton(onClick = onChangeKey) { Text(str(R.string.change_recovery_key)) }
                }
            RecoveryState.UNKNOWN -> Unit
        }
    }
    // With a verified device or the recovery key there is a better way than starting over.
    if (onReset != null && (verification == VerificationState.UNVERIFIED || recovery == RecoveryState.INCOMPLETE)) {
        SecurityCard(icon = Icons.Outlined.GppMaybe, iconTint = colors.error, title = str(R.string.lost_everything), status = str(R.string.no_verified_device_and_no_recovery_key)) {
            Text(str(R.string.you_can_start_over_with_a_new))
            OutlinedButton(onClick = onReset) { Text(str(R.string.reset_identity)) }
        }
    }
}

private fun backupLabel(state: BackupState): String = when (state) {
    BackupState.ENABLED -> str(R.string.on_2)
    BackupState.CREATING, BackupState.ENABLING, BackupState.RESUMING -> str(R.string.turning_on)
    BackupState.DOWNLOADING -> str(R.string.restoring_keys)
    BackupState.DISABLING -> str(R.string.turning_off)
    BackupState.UNKNOWN -> str(R.string.off_on_this_device)
}

@Composable
private fun SecurityCard(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    status: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).background(colors.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(status, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
            content()
        }
    }
}

@Composable
private fun ColumnScope.RecoverySetUp(
    working: Boolean,
    progress: String,
    failure: String,
    userId: String?,
    recoveryKey: String?,
    backupUploading: Boolean = false,
    onRetry: () -> Unit,
    onDone: () -> Unit,
) {
    when {
        recoveryKey != null -> RecoveryKeyReveal(userId, recoveryKey, onDone, backupUploading)
        working -> {
            LoadingShapes(Modifier.align(Alignment.CenterHorizontally).padding(top = 24.dp))
            Text(str(R.string.setting_up_recovery), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.align(Alignment.CenterHorizontally))
            Text(progress, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterHorizontally))
        }
        else -> {
            Text(str(R.string.recovery_couldnt_be_set_up_2), style = MaterialTheme.typography.headlineSmall)
            Text(failure, color = MaterialTheme.colorScheme.error)
            Button(onClick = onRetry) { Text(str(R.string.try_again)) }
        }
    }
}

@Composable
private fun ColumnScope.RecoveryKeyReveal(userId: String?, recoveryKey: String, onDone: () -> Unit, backupUploading: Boolean = false) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    Text(str(R.string.save_your_recovery_key), style = MaterialTheme.typography.headlineSmall)
    Text(
        str(R.string.youll_need_it_to_read_your_encrypted),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    // The key is shown without waiting for every room key to upload; say what is still going on behind it.
    if (backupUploading) Text(
        str(R.string.your_message_keys_are_still_backing_up),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        SelectionContainer {
            Text(
                recoveryKey,
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(16.dp).testTag(RECOVERY_KEY_TAG),
            )
        }
    }
    if (userId != null) SaveRecoveryKeyButton(userId, recoveryKey, onSaved = { saved = true })
    OutlinedButton(onClick = { copyRecoveryKey(context, recoveryKey); copied = true }) {
        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(if (copied) str(R.string.copied) else str(R.string.copy))
    }
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .toggleable(value = saved, role = Role.Checkbox, onValueChange = { saved = it })
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = saved, onCheckedChange = null)
        Spacer(Modifier.width(8.dp))
        Text(str(R.string.ive_saved_my_recovery_key))
    }
    Button(onClick = onDone, enabled = saved, modifier = Modifier.fillMaxWidth()) { Text(str(R.string.done)) }
}

private fun copyRecoveryKey(context: Context, recoveryKey: String) {
    val clip = ClipData.newPlainText(str(R.string.recovery_key), recoveryKey)
    // Marks the clip sensitive so Android hides it from the clipboard preview.
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

@Composable
private fun RecoveryKeyEntry(working: Boolean, failure: String, onSubmit: (key: String, saved: Boolean) -> Unit) {
    var key by remember { mutableStateOf("") }
    val canSubmit = key.isNotBlank() && !working
    Text(str(R.string.enter_your_recovery_key_2), style = MaterialTheme.typography.headlineSmall)
    Text(
        str(R.string.use_the_recovery_key_you_saved_when),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedTextField(
        value = key,
        onValueChange = { key = it },
        label = { Text(str(R.string.recovery_key)) },
        enabled = !working,
        trailingIcon = { PasteRecoveryKeyButton(!working) { key = it } },
        minLines = 2,
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (canSubmit) onSubmit(key, false) }),
        modifier = Modifier.fillMaxWidth().testTag(RECOVERY_KEY_INPUT_TAG)
            .semantics { contentType = RecoveryKeyContentType },
    )
    if (failure.isNotBlank()) Text(failure, color = MaterialTheme.colorScheme.error)
    UseSavedRecoveryKeyButton(enabled = !working, modifier = Modifier.fillMaxWidth()) {
        key = it
        onSubmit(it, true)
    }
    Button(onClick = { onSubmit(key, false) }, enabled = canSubmit, modifier = Modifier.fillMaxWidth()) {
        if (working) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            Text(str(R.string.continue_text))
        }
    }
}

/** Prompt for a verification request another session of this account sent to this device. */
@Composable
internal fun VerificationRequestDialog(request: VerificationFlow.Incoming, onAccept: () -> Unit, onDecline: () -> Unit, peer: String? = null) {
    AlertDialog(
        onDismissRequest = onDecline,
        properties = androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = false),
        icon = { Icon(Icons.Outlined.Devices, contentDescription = null) },
        title = { Text(str(R.string.verification_request)) },
        text = {
            Text(
                if (peer != null) str(R.string.wants_to_verify_that_you_are_really, peer)
                else str(R.string.wants_to_verify_with_this_device_accept, request.deviceName ?: str(R.string.another_session), request.deviceId),
            )
        },
        confirmButton = { TextButton(onClick = onAccept) { Text(str(R.string.accept)) } },
        dismissButton = { TextButton(onClick = onDecline) { Text(str(R.string.decline)) } },
    )
}

/** Full-screen SAS verification: waiting states, the 7 emoji (or numbers) to compare, and the outcome. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VerificationScreen(
    flow: VerificationFlow,
    onMatch: () -> Unit,
    onMismatch: () -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    /** Whom this verifies: someone's name, or null for another device of this account. */
    peer: String? = null,
    /** Which other devices were asked. */
    loadHelpers: suspend () -> VerificationHelpers = { error(str(R.string.not_known)) },
    /** Sends the request once more, for a device that wasn't open the first time. */
    onAskAgain: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val finished = flow is VerificationFlow.Verified || flow is VerificationFlow.Cancelled || flow is VerificationFlow.Failed
    BackHandler { if (finished) onDone() else onCancel() }
    Scaffold(
        containerColor = colors.surfaceContainer,
        topBar = {
            Surface(color = colors.surfaceContainer, modifier = Modifier.statusBarsPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = if (finished) onDone else onCancel) {
                        Icon(Icons.Filled.Close, contentDescription = if (finished) str(R.string.close) else str(R.string.cancel_verification))
                    }
                    Text(if (peer == null) str(R.string.verify_device) else str(R.string.verify_2, peer), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                }
            }
        },
    ) { innerPadding ->
        ContentSheet(innerPadding) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (flow) {
                    VerificationFlow.Requesting -> {
                        VerificationStatus(
                            icon = Icons.Outlined.Devices,
                            title = if (peer == null) str(R.string.accept_on_your_other_device) else str(R.string.waiting_for_to_accept, peer),
                            body = if (peer == null) str(R.string.open_samtal_or_another_matrix_app_where)
                            else str(R.string.do_this_together_or_on_a_call),
                            waiting = true,
                        )
                        if (peer == null) WhoWasAsked(loadHelpers, onAskAgain)
                    }
                    VerificationFlow.Accepted, VerificationFlow.Starting -> VerificationStatus(
                        icon = Icons.Outlined.Devices,
                        title = if (peer == null) str(R.string.waiting_for_your_other_device) else str(R.string.waiting_for_s_device, peer),
                        body = if (peer == null) str(R.string.keep_both_devices_nearby_the_emoji_will) else str(R.string.the_emoji_will_appear_here_in_a),
                        waiting = true,
                    )
                    is VerificationFlow.Emojis -> {
                        Text(str(R.string.compare_emoji), style = MaterialTheme.typography.headlineSmall)
                        Text(
                            if (peer == null) str(R.string.make_sure_the_emoji_below_appear_in)
                            else str(R.string.make_sure_the_emoji_below_appear_in_the, peer),
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            maxItemsInEachRow = 4,
                        ) {
                            flow.emojis.forEach { emoji ->
                                Column(Modifier.width(72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(emoji.symbol, fontSize = 40.sp)
                                    Text(
                                        emoji.description,
                                        style = MaterialTheme.typography.labelMedium,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                    )
                                }
                            }
                        }
                        MatchButtons(onMatch, onMismatch)
                    }
                    is VerificationFlow.Decimals -> {
                        Text(str(R.string.compare_numbers), style = MaterialTheme.typography.headlineSmall)
                        Text(
                            if (peer == null) str(R.string.make_sure_these_numbers_appear_in_the)
                            else str(R.string.make_sure_these_numbers_appear_in_the_same, peer),
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Text(flow.values.joinToString("   "), style = MaterialTheme.typography.displaySmall)
                        MatchButtons(onMatch, onMismatch)
                    }
                    VerificationFlow.Confirming -> VerificationStatus(
                        icon = Icons.Outlined.Devices,
                        title = if (peer == null) str(R.string.waiting_for_your_other_device_to_confirm) else str(R.string.waiting_for_s_device_to_confirm, peer),
                        body = if (peer == null) str(R.string.the_emoji_must_be_confirmed_on_your) else str(R.string.the_emoji_must_be_confirmed_on_s, peer),
                        waiting = true,
                    )
                    VerificationFlow.Verified -> {
                        VerificationStatus(
                            icon = Icons.Outlined.CheckCircle,
                            title = if (peer == null) str(R.string.device_verified) else str(R.string.verified_2, peer),
                            body = if (peer != null) str(R.string.youll_be_told_if_s_identity_ever, peer) else str(R.string.your_devices_now_trust_each_other_and),
                            waiting = false,
                        )
                        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(str(R.string.done)) }
                    }
                    is VerificationFlow.Cancelled -> {
                        VerificationStatus(
                            icon = Icons.Outlined.ErrorOutline,
                            title = str(R.string.verification_cancelled),
                            body = flow.reason ?: str(R.string.verification_was_cancelled_on_one_of_the),
                            waiting = false,
                        )
                        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(str(R.string.close)) }
                    }
                    is VerificationFlow.Failed -> {
                        VerificationStatus(
                            icon = Icons.Outlined.ErrorOutline,
                            title = str(R.string.verification_failed),
                            body = flow.reason ?: str(R.string.something_went_wrong_try_again),
                            waiting = false,
                        )
                        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(str(R.string.close)) }
                    }
                    // Shown only while the screen animates out (or before an incoming request is accepted).
                    VerificationFlow.Idle, is VerificationFlow.Incoming -> Unit
                }
            }
        }
    }
}

/** Which devices can answer, and, when none does for a while, what else there is to do. */
@Composable
private fun WhoWasAsked(load: suspend () -> VerificationHelpers, onAskAgain: () -> Unit) {
    var helpers by remember { mutableStateOf<VerificationHelpers?>(null) }
    var waitedLong by remember { mutableStateOf(false) }
    var asks by remember { mutableIntStateOf(1) }
    LaunchedEffect(Unit) {
        helpers = try {
            load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    LaunchedEffect(asks) {
        delay(NO_ANSWER_MS)
        waitedLong = true
    }
    val lines = buildList {
        helpers?.let { found ->
            if (found.asked.isNotEmpty()) add(str(R.string.asked, found.asked.joinToString()))
            if (found.notAsked.isNotEmpty()) {
                add(str(R.string.cant_help_because_this_account_hasnt_verified, found.notAsked.joinToString()))
            }
            if (found.asked.isEmpty()) add(str(R.string.none_of_your_other_devices_can_verify))
        }
        if (waitedLong && helpers?.asked?.isEmpty() != true) {
            val account = helpers?.userId
            add(
                if (account != null) str(R.string.nothing_there_check_that_the_other_app, account)
                else str(R.string.nothing_there_check_that_the_other_app_is),
            )
        }
    }
    for (line in lines) {
        Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
    if (waitedLong && helpers?.asked?.isEmpty() != true) OutlinedButton(onClick = { waitedLong = false; asks++; onAskAgain() }) { Text(str(R.string.ask_again)) }
}

@Composable
private fun VerificationStatus(icon: ImageVector, title: String, body: String, waiting: Boolean) {
    Box(
        Modifier.padding(top = 24.dp).size(72.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(36.dp))
    }
    Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    if (waiting) LoadingShapes()
}

@Composable
private fun MatchButtons(onMatch: () -> Unit, onMismatch: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = onMismatch, modifier = Modifier.weight(1f)) { Text(str(R.string.they_dont_match)) }
        Button(onClick = onMatch, modifier = Modifier.weight(1f)) { Text(str(R.string.they_match)) }
    }
}
