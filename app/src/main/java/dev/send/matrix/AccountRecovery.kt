package dev.send.matrix

import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.AuthData
import org.matrix.rustcomponents.sdk.AuthDataPasswordDetails
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.CrossSigningResetAuthType
import org.matrix.rustcomponents.sdk.IdentityResetHandle
import org.matrix.rustcomponents.sdk.IdentityStatusChange
import org.matrix.rustcomponents.sdk.IdentityStatusChangeListener
import org.matrix.rustcomponents.sdk.Room
import uniffi.matrix_sdk_crypto.IdentityState as SdkIdentityState

internal const val RESET_PASSWORD_TAG = "resetPassword"

/**
 * A new recovery key for the backup this account already has. The old key stops working, nothing else changes; like the
 * first one, Send shows it once and never stores it.
 */
internal suspend fun MatrixRepository.changeRecoveryKey(): String = withContext(Dispatchers.IO) { requireEncryption().resetRecoveryKey() }

/** An identity reset that waits for the account's owner. The old backup and recovery key are already deleted by now. */
internal interface PendingReset {
    /** Page of the account's homeserver that allows it; null where the account's password does. */
    val approvalUrl: String?

    /** Finishes once it is allowed; false when it was [cancel]led meanwhile. */
    suspend fun finish(password: String?): Boolean
    suspend fun cancel()
}

/**
 * Starts replacing this account's encryption identity. Deletes the key backup and the recovery key right away, so ask
 * before calling it. Returns null when the homeserver wanted no confirmation and it is done.
 */
internal suspend fun MatrixRepository.startIdentityReset(): PendingReset? = withContext(Dispatchers.IO) {
    val userId = account.value?.userId ?: error(str(R.string.sign_in_to_a_matrix_account_first))
    val handle = requireEncryption().resetIdentity()
    if (handle == null) {
        onIdentityReset()
        null
    } else {
        SdkPendingReset(this@startIdentityReset, handle, userId)
    }
}

/**
 * The homeserver answers a wrong password with another request to confirm, which the SDK passes on without a type: the
 * reason is only in its text.
 */
internal fun refusesPassword(error: Exception): Boolean {
    val details = when (error) {
        is ClientException.MatrixApi -> error.code + " " + error.details.orEmpty()
        is ClientException.Generic -> error.msg + " " + error.details.orEmpty()
        else -> error.message.orEmpty()
    }
    return listOf("M_FORBIDDEN", "Forbidden", "User-Interactive", "Uiaa").any { details.contains(it, ignoreCase = true) }
}

private class SdkPendingReset(private val repository: MatrixRepository, private val handle: IdentityResetHandle, private val userId: String) : PendingReset {
    private val type = handle.authType()
    @Volatile private var cancelled = false

    override val approvalUrl = (type as? CrossSigningResetAuthType.OAuth)?.info?.approvalUrl

    override suspend fun finish(password: String?): Boolean = withContext(Dispatchers.IO) {
        val auth = when (type) {
            is CrossSigningResetAuthType.OAuth -> AuthData.OAuth(type.info.session)
            is CrossSigningResetAuthType.Uiaa -> AuthData.Password(AuthDataPasswordDetails(userId, password.orEmpty(), type.info.session))
        }
        try {
            // For the page this asks the homeserver again and again until it was allowed there.
            handle.reset(auth)
        } catch (stopped: CancellationException) {
            throw stopped
        } catch (error: Exception) {
            if (password != null && refusesPassword(error)) error(str(R.string.that_password_isnt_right)) else throw error
        }
        // The SDK also returns normally after cancel().
        if (cancelled) return@withContext false
        handle.close()
        repository.onIdentityReset()
        true
    }

    override suspend fun cancel() = withContext(Dispatchers.IO) {
        cancelled = true
        handle.cancel()
    }
}

/** Someone in the open conversation whose encryption identity isn't the one Send knew. */
internal data class IdentityNotice(val userId: String, val name: String, /** You had compared emoji with them. */ val wasVerified: Boolean)

/** Keeps the people whose identity changed as the SDK reports [changes]; it first lists everyone who differs already. */
internal fun changedIdentities(known: Map<String, SdkIdentityState>, changes: List<IdentityStatusChange>): Map<String, SdkIdentityState> =
    changes.fold(known) { all, change ->
        when (change.changedTo) {
            SdkIdentityState.PIN_VIOLATION, SdkIdentityState.VERIFICATION_VIOLATION -> all + (change.userId to change.changedTo)
            else -> all - change.userId
        }
    }

/**
 * Whether identity changes are worth following in a room in [state]: only an encrypted room has identities
 * that can change under its messages. Unknown still follows — the summary may not have caught up — rather
 * than risk missing a changed identity in a room that is encrypted.
 */
internal fun identityNoticesWanted(state: uniffi.matrix_sdk_base.EncryptionState?): Boolean =
    state != uniffi.matrix_sdk_base.EncryptionState.NOT_ENCRYPTED

/**
 * The people in [room] whose identity changed and who weren't accepted since. An unencrypted room — most
 * bridged chats — is not subscribed to at all: the subscription and its first listing of everyone who
 * differs were paid on every opening of every conversation, for a notice that can only appear where
 * messages are encrypted. The state comes from the room summary already held, not [Room.isEncrypted],
 * which asks the server.
 */
internal fun MatrixRepository.identityNotices(room: Room): Flow<List<IdentityNotice>> = callbackFlow {
    val state = try {
        room.roomInfo().encryptionState
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    if (!identityNoticesWanted(state)) {
        awaitClose { }
        return@callbackFlow
    }
    var known = emptyMap<String, SdkIdentityState>()
    val handle = room.subscribeToIdentityStatusChanges(object : IdentityStatusChangeListener {
        override fun call(identityStatusChange: List<IdentityStatusChange>) {
            known = changedIdentities(known, identityStatusChange)
            trySend(known)
        }
    })
    awaitClose { handle.cancel(); handle.close() }
}.buffer().map { changed ->
    changed.filterKeys { it != account.value?.userId }.map { (userId, state) ->
        val name = runCatching { room.memberDisplayName(userId) }.getOrNull()?.takeIf { it.isNotBlank() } ?: userId
        IdentityNotice(userId, name, wasVerified = state == SdkIdentityState.VERIFICATION_VIOLATION)
    }.sortedBy { it.name.lowercase() }
}.flowOn(Dispatchers.IO)

/** Goes on with the new identity of [notice]'s person, unverified. */
internal suspend fun MatrixRepository.acceptIdentity(notice: IdentityNotice) = withContext(Dispatchers.IO) {
    val identity = requireEncryption().userIdentity(notice.userId, false) ?: error(str(R.string.s_identity_isnt_known, notice.name))
    identity.use { if (notice.wasVerified) it.withdrawVerification() else it.pin() }
    forgetDmIdentity(notice.userId)
}

/** Over the messages when someone's identity changed: what that means, and the way to be sure it's them. */
@Composable
internal fun IdentityNoticeRow(notice: IdentityNotice, onAccept: () -> Unit, onVerify: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 4.dp)) {
            Row(Modifier.padding(end = 12.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                Icon(Icons.Outlined.GppMaybe, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (notice.wasVerified) str(R.string.s_identity_changed_since_you_verified_it, notice.name) else str(R.string.s_identity_changed, notice.name),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        str(R.string.they_may_have_lost_their_devices_and) + " " +
                            (if (onVerify != null) str(R.string.to_be_sure_compare_emoji_with_them) else str(R.string.to_be_sure_ask_them_in_person)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Row(Modifier.align(Alignment.End)) {
                TextButton(onClick = onAccept) { Text("OK") }
                if (onVerify != null) TextButton(onClick = onVerify) { Text(str(R.string.verify)) }
            }
        }
    }
}

internal enum class SecurityPage { Overview, SetUp, EnterKey, ChangeKey, Reset }

/**
 * What the Security page is in the middle of. It belongs to the window rather than to what is drawn: turning the phone,
 * or the app lock while a new key is put into a password manager, must not lose the key or stop the work.
 */
internal class SecurityState : ViewModel() {
    var page by mutableStateOf(SecurityPage.Overview)
    var working by mutableStateOf(false)
        private set
    var progress by mutableStateOf("")
    var failure by mutableStateOf("")
    var notice by mutableStateOf("")
    /** Held only in memory: Send never stores the recovery key. */
    var recoveryKey by mutableStateOf<String?>(null)
    /** The identity reset that was started and needs the owner's password or their yes in the browser. */
    /** A key that was typed and worked, until the user has had the chance to save it; in memory only. */
    var keyToSave by mutableStateOf<String?>(null)
    var pending by mutableStateOf<PendingReset?>(null)
        private set
    /** Waiting for the browser can be given up, unlike the rest. */
    val busy get() = working && pending?.approvalUrl == null

    fun open(page: SecurityPage) {
        keyToSave = null
        this.page = page
        failure = ""
        notice = ""
    }

    /** Signed out: nothing of this account stays. */
    fun clear() {
        open(SecurityPage.Overview)
        recoveryKey = null
        pending = null
    }

    fun run(failed: (Exception) -> String, action: suspend () -> Unit) {
        if (working) return
        failure = ""
        working = true
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = failed(error)
            } finally {
                working = false
            }
        }
    }

    fun startReset(start: suspend () -> PendingReset?) = run({ it.message ?: str(R.string.the_reset_couldnt_be_started) }) {
        val waiting = start()
        if (waiting == null) resetDone() else pending = waiting
    }

    fun finishReset(password: String?) {
        val reset = pending ?: return
        run({ it.message ?: str(R.string.the_reset_couldnt_be_finished) }) {
            if (reset.finish(password) && pending === reset) resetDone()
        }
    }

    private fun resetDone() {
        pending = null
        open(SecurityPage.Overview)
        notice = str(R.string.you_have_a_new_identity_set_up)
    }

    /** Leaves a started reset. Its backup is gone all the same, which has to be said. */
    fun abandonReset() {
        val reset = pending ?: return
        pending = null
        open(SecurityPage.Overview)
        notice = str(R.string.the_reset_isnt_finished_your_old_backup)
        viewModelScope.launch { runCatching { reset.cancel() } }
    }
}

@Composable
internal fun ColumnScope.ChangeRecoveryKey(working: Boolean, failure: String, onChange: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Text(str(R.string.change_your_recovery_key), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
    Text(str(R.string.do_this_if_you_lost_your_recovery), color = muted)
    Text(str(R.string.your_old_recovery_key_stops_working_at), color = muted)
    if (failure.isNotBlank()) Failure(failure)
    WorkButton(str(R.string.make_a_new_key), working, onClick = onChange)
}

/** What is lost and what isn't, before anything happens; then the password or the browser. */
@Composable
internal fun ColumnScope.ResetIdentity(state: SecurityState, onStart: () -> Unit) {
    val pending = state.pending
    when {
        pending == null -> ResetWarning(state.working, state.failure, onStart)
        pending.approvalUrl != null -> ResetInBrowser(state, pending.approvalUrl!!)
        else -> ResetWithPassword(state)
    }
}

@Composable
private fun ResetWarning(working: Boolean, failure: String, onStart: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var understood by remember { mutableStateOf(false) }
    Text(str(R.string.reset_your_identity), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
    Text(
        str(R.string.only_do_this_if_you_have_lost),
        color = colors.onSurfaceVariant,
    )
    Points(
        str(R.string.what_you_lose_for_good),
        str(R.string.encrypted_messages_that_this_device_cant_read),
        str(R.string.your_key_backup_and_your_old_recovery),
    )
    Points(
        str(R.string.what_changes),
        str(R.string.your_other_devices_count_as_not_verified),
        str(R.string.people_you_write_with_are_told_that),
    )
    Points(str(R.string.what_stays), str(R.string.your_account_your_conversations_and_groups_and))
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .toggleable(value = understood, role = Role.Checkbox, enabled = !working, onValueChange = { understood = it })
            .heightIn(min = 48.dp).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = understood, onCheckedChange = null)
        Spacer(Modifier.width(8.dp))
        Text(str(R.string.i_understand_that_i_cant_get_those))
    }
    if (failure.isNotBlank()) Failure(failure)
    WorkButton(str(R.string.delete_backup_and_reset), working, enabled = understood, destructive = true, onClick = onStart)
}

@Composable
private fun Points(title: String, vararg points: String) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp).semantics { heading() })
        points.forEach { point ->
            Row(Modifier.padding(vertical = 2.dp)) {
                Text("•  ")
                Text(point)
            }
        }
    }
}

@Composable
private fun ResetWithPassword(state: SecurityState) {
    var password by remember { mutableStateOf("") }
    val canSubmit = password.isNotEmpty() && !state.working
    fun submit() = state.finishReset(password)
    Text(str(R.string.confirm_its_you), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
    Text(
        str(R.string.your_old_backup_is_deleted_enter_your),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedTextField(
        value = password,
        onValueChange = { password = it },
        label = { Text(str(R.string.password)) },
        singleLine = true,
        enabled = !state.working,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (canSubmit) submit() }),
        modifier = Modifier.fillMaxWidth().testTag(RESET_PASSWORD_TAG).semantics { contentType = ContentType.Password },
    )
    if (state.failure.isNotBlank()) Failure(state.failure)
    WorkButton(str(R.string.reset_identity), state.working, enabled = canSubmit, destructive = true, onClick = ::submit)
}

@Composable
private fun ResetInBrowser(state: SecurityState, url: String) {
    val context = LocalContext.current
    Text(str(R.string.confirm_in_your_browser), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
    Text(
        str(R.string.your_old_backup_is_deleted_allow_the),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (state.working) Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(str(R.string.waiting_for_your_accounts_page))
    }
    if (state.failure.isNotBlank()) Failure(state.failure)
    Button(
        onClick = {
            try {
                CustomTabsIntent.Builder().build().launchUrl(context, url.toUri())
                state.finishReset(password = null)
            } catch (_: android.content.ActivityNotFoundException) {
                state.failure = str(R.string.no_browser_is_installed_to_open_your)
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text(if (state.working) str(R.string.open_the_page_again) else str(R.string.open_the_page)) }
}

@Composable
private fun Failure(text: String) {
    Text(text, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
private fun WorkButton(label: String, working: Boolean, enabled: Boolean = true, destructive: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        enabled = enabled && !working,
        colors = if (destructive) ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError) else ButtonDefaults.buttonColors(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (working) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(label)
    }
}
