package dev.send.matrix

import android.content.ClipboardManager
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.ui.unit.dp
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPasswordOption
import androidx.credentials.PasswordCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import kotlinx.coroutines.launch

/** The name a password manager keeps the key under. A user ID has no spaces, so it is never the account's own login. */
internal fun recoveryKeyId(userId: String) = "$userId$KEY_ID_END"

private const val KEY_ID_END = " recovery key"

/**
 * [secret] if it can be a recovery key. A manager may offer every login it has for this app, the account's password among
 * them: only what was saved as a key, or has the form of one, is used.
 */
internal fun pickedRecoveryKey(id: String, secret: String): String? =
    secret.takeIf { it.isNotBlank() && (id.endsWith(KEY_ID_END) || recoveryKeyShape(it) == RecoveryKeyShape.Whole) }

internal enum class KeySaved { Saved, Cancelled, Unavailable }

internal sealed interface SavedKey {
    /** Not a data class: nothing may print the key. */
    class Found(val key: String) : SavedKey
    data object Cancelled : SavedKey
    data object None : SavedKey
    data object NotAKey : SavedKey
    data object Unavailable : SavedKey
}

/** The phone's password manager, through Credential Manager. */
internal interface RecoveryKeyVault {
    suspend fun save(userId: String, key: String): KeySaved
    suspend fun load(): SavedKey
}

internal class CredentialVault(private val context: Context) : RecoveryKeyVault {
    override suspend fun save(userId: String, key: String): KeySaved = try {
        CredentialManager.create(context).createCredential(context, CreatePasswordRequest(recoveryKeyId(userId), key))
        KeySaved.Saved
    } catch (failure: CreateCredentialException) {
        saveFailed(failure)
    }

    override suspend fun load(): SavedKey = try {
        val found = CredentialManager.create(context).getCredential(context, GetCredentialRequest(listOf(GetPasswordOption()))).credential
        val key = (found as? PasswordCredential)?.let { pickedRecoveryKey(it.id, it.password) }
        if (key != null) SavedKey.Found(key) else SavedKey.NotAKey
    } catch (failure: GetCredentialException) {
        loadFailed(failure)
    }
}

internal fun saveFailed(failure: CreateCredentialException) =
    if (failure is CreateCredentialCancellationException) KeySaved.Cancelled else KeySaved.Unavailable

internal fun loadFailed(failure: GetCredentialException): SavedKey = when (failure) {
    is GetCredentialCancellationException -> SavedKey.Cancelled
    is NoCredentialException -> SavedKey.None
    else -> SavedKey.Unavailable
}

/** Credential Manager shows its sheet over an activity. */
@Composable
private fun rememberVault(): RecoveryKeyVault {
    val context = LocalContext.current.let { shown -> generateSequence(shown) { (it as? ContextWrapper)?.baseContext }.firstOrNull { it is Activity } ?: shown }
    return remember(context) { CredentialVault(context) }
}

@Composable
internal fun SaveRecoveryKeyButton(userId: String, key: String, modifier: Modifier = Modifier, onSaved: () -> Unit = {}) {
    val vault = rememberVault()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var outcome by remember(key) { mutableStateOf<KeySaved?>(null) }
    OutlinedButton(
        onClick = {
            busy = true
            scope.launch {
                try {
                    outcome = vault.save(userId, key)
                    if (outcome == KeySaved.Saved) onSaved()
                } finally {
                    busy = false
                }
            }
        },
        enabled = !busy,
        modifier = modifier,
    ) { Text(str(if (outcome == KeySaved.Saved) R.string.saved_to_password_manager else R.string.save_to_password_manager)) }
    if (outcome == KeySaved.Unavailable) {
        Text(str(R.string.no_password_manager_took_it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun UseSavedRecoveryKeyButton(enabled: Boolean, modifier: Modifier = Modifier, onKey: (String) -> Unit) {
    val vault = rememberVault()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<SavedKey?>(null) }
    OutlinedButton(
        onClick = {
            busy = true
            said = null
            scope.launch {
                try {
                    when (val found = vault.load()) {
                        is SavedKey.Found -> onKey(found.key)
                        else -> said = found
                    }
                } finally {
                    busy = false
                }
            }
        },
        enabled = enabled && !busy,
        modifier = modifier,
    ) { Text(str(R.string.use_saved_recovery_key)) }
    val note = when (said) {
        SavedKey.None, SavedKey.Unavailable -> R.string.no_saved_recovery_key
        SavedKey.NotAKey -> R.string.that_login_isnt_a_recovery_key
        else -> null
    }
    if (note != null) Text(str(note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Puts what was copied into the field beside it: for a key that a password manager keeps and can't fill in itself. */
@Composable
internal fun PasteRecoveryKeyButton(enabled: Boolean, onKey: (String) -> Unit) {
    val context = LocalContext.current
    TextButton(
        onClick = {
            val copied = context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
            if (!copied.isNullOrEmpty()) onKey(copied)
        },
        enabled = enabled,
        modifier = Modifier.padding(end = 4.dp),
    ) { Text(str(R.string.paste_key)) }
}

@Composable
internal fun SaveTypedKeyDialog(userId: String, key: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(str(R.string.save_your_recovery_key)) },
        text = {
            Column {
                Text(str(R.string.save_this_key_for_next_time))
                SaveRecoveryKeyButton(userId, key, Modifier.padding(top = 12.dp))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(str(R.string.done)) } },
    )
}
