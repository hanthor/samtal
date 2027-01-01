package dev.send.matrix

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The switch for BRG-10, off until turned on in the dialog that says what is uploaded. */
@Composable
internal fun ContactNamesRow(sharing: ContactNamesSharing) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val on by remember(sharing) { sharing.on }.collectAsState()
    var asking by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    fun run(work: suspend () -> Unit) {
        busy = true
        failure = null
        scope.launch {
            try {
                work()
                asking = false
                key = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error.message ?: str(R.string.that_didnt_work_try_again)
            }
            busy = false
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) asking = true else failure = str(R.string.contact_names_need_contacts)
    }
    SettingsSwitchRow(
        str(R.string.contact_names_setting),
        on,
        { wanted ->
            when {
                !wanted -> run { sharing.turnOff() }
                PhoneContacts.allowed(context) -> asking = true
                else -> permission.launch(Manifest.permission.READ_CONTACTS)
            }
        },
        summary = failure?.takeUnless { asking } ?: str(R.string.contact_names_summary),
    )
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(str(R.string.contact_names_setting)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(str(R.string.contact_names_explained))
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        label = { Text(str(R.string.contact_names_key)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = key.isNotBlank() && !busy, onClick = { run { sharing.turnOn(key) } }) { Text(str(R.string.contact_names_upload)) }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(str(R.string.cancel)) } },
        )
    }
}
