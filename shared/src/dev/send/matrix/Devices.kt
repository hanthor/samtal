package dev.send.matrix

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal const val DEVICE_PASSWORD_TAG = "devicePassword"

/** One of this account's sessions (devices) as the homeserver lists them. */
data class SessionDevice(
    val id: String,
    val name: String?,
    val lastSeenMillis: Long?,
    val lastSeenIp: String?,
    val current: Boolean,
)

/** Where signing another session out stands. */
sealed interface DeviceSignOut {
    data object Done : DeviceSignOut
    /** Confirm with the account password; [wrongPassword] when the last one was rejected. */
    data class Password(val session: String, val wrongPassword: Boolean) : DeviceSignOut
    /** Confirm in a browser at [url], then try again with [session] (null: the account page finishes it). */
    data class Browser(val url: String, val session: String?) : DeviceSignOut
}

/** Settings → Devices: this account's sessions, with sign-out for the others (confirmed with the password). */
@Composable
internal fun DevicesScreen(
    load: suspend () -> List<SessionDevice>,
    signOut: suspend (deviceId: String, password: String?, session: String?) -> DeviceSignOut,
    onBack: () -> Unit,
    /** The account's own page about its sessions, on servers that have one. */
    accountPage: suspend () -> String? = { null },
    /** Signs another device in from this one. */
    onLink: (() -> Unit)? = null,
) {
    val openPage = rememberPageOpener()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var reload by remember { mutableIntStateOf(0) }
    var devices by remember { mutableStateOf<List<SessionDevice>?>(null) }
    var loadError by remember { mutableStateOf("") }
    LaunchedEffect(reload) {
        try {
            devices = load()
            loadError = ""
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            loadError = failure.message ?: str(R.string.your_sessions_couldnt_be_loaded)
        }
    }
    var confirm by remember { mutableStateOf<SessionDevice?>(null) }
    var passwordFor by remember { mutableStateOf<Pair<SessionDevice, DeviceSignOut.Password>?>(null) }
    var browserFor by remember { mutableStateOf<Pair<SessionDevice, DeviceSignOut.Browser>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun attempt(device: SessionDevice, password: String?, session: String?) {
        launchGuarded(scope, { busy = it }, { error = it }, str(R.string.this_session_couldnt_be_signed_out)) {
            when (val result = signOut(device.id, password, session)) {
                DeviceSignOut.Done -> {
                    passwordFor = null
                    browserFor = null
                    reload++
                    scope.launch { snackbar.showSnackbar(str(R.string.signed_out_of, device.label)) }
                }
                is DeviceSignOut.Password -> passwordFor = device to result
                is DeviceSignOut.Browser -> {
                    passwordFor = null
                    browserFor = device to result
                    openPage(result.url)
                }
            }
        }
    }
    SettingsPage(str(R.string.devices), onBack, snackbar) {
        Text(
            str(R.string.sessions_signed_in_to_your_matrix_account),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp),
        )
        if (onLink != null) SettingsGroup {
            row { SettingsRow(title = str(R.string.link_a_device), summary = str(R.string.sign_in_elsewhere_with_a_qr_code), icon = Icons.Outlined.QrCode2, onClick = onLink) }
        }
        val list = devices
        when {
            list == null && loadError.isBlank() -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { LoadingShapes() }
            list == null -> Text(loadError, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 28.dp))
            else -> {
                SectionLabel(str(R.string.this_device))
                SettingsGroup {
                    list.filter { it.current }.forEach { device -> row { DeviceRow(device, onSignOut = null) } }
                }
                SectionLabel(str(R.string.other_devices))
                val others = list.filter { !it.current }
                if (others.isEmpty()) {
                    Text(
                        str(R.string.youre_not_signed_in_anywhere_else),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 28.dp),
                    )
                }
                SettingsGroup {
                    others.forEach { device -> row { DeviceRow(device, onSignOut = { error = ""; confirm = device }, enabled = !busy) } }
                }
                if (others.isNotEmpty() && others.all { it.lastSeenMillis == null }) {
                    val page by produceState<String?>(null) {
                        value = try {
                            accountPage()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
                    Text(
                        if (page != null) str(R.string.your_server_doesnt_tell_apps_when_these) else str(R.string.your_server_doesnt_tell_apps_when_these_were),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 28.dp),
                    )
                    page?.let { url ->
                        TextButton(onClick = { openPage(url) }, modifier = Modifier.padding(horizontal = 16.dp)) {
                            Text(str(R.string.open_account_page))
                        }
                    }
                }
            }
        }
        if (error.isNotBlank() && passwordFor == null) {
            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 28.dp))
        }
    }
    confirm?.let { device ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(str(R.string.sign_out_of, device.label)) },
            text = { Text(str(R.string.that_session_will_be_signed_out_and)) },
            confirmButton = { TextButton(onClick = { confirm = null; attempt(device, null, null) }) { Text(str(R.string.sign_out)) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(str(R.string.cancel)) } },
        )
    }
    passwordFor?.let { (device, request) ->
        var password by remember(request.session) { mutableStateOf("") }
        val field = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { if (!busy) passwordFor = null },
            title = { Text(str(R.string.confirm_its_you)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(str(R.string.enter_your_account_password_to_sign_out, device.label))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(str(R.string.password)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (password.isNotEmpty()) attempt(device, password, request.session) }),
                        isError = request.wrongPassword || error.isNotBlank(),
                        supportingText = if (error.isNotBlank() || request.wrongPassword) {
                            { Text(error.ifBlank { str(R.string.that_password_isnt_right) }) }
                        } else null,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().focusRequester(field).testTag(DEVICE_PASSWORD_TAG),
                    )
                    // Being disabled while the server checks takes the focus away.
                    LaunchedEffect(busy) { if (!busy) field.requestFocus() }
                }
            },
            confirmButton = {
                TextButton(onClick = { attempt(device, password, request.session) }, enabled = !busy && password.isNotEmpty()) { Text(str(R.string.sign_out)) }
            },
            dismissButton = { TextButton(onClick = { passwordFor = null }, enabled = !busy) { Text(str(R.string.cancel)) } },
        )
    }
    browserFor?.let { (device, request) ->
        AlertDialog(
            onDismissRequest = { browserFor = null },
            title = { Text(str(R.string.finish_in_your_browser)) },
            text = { Text(str(R.string.confirm_its_you_on_the_page_that, device.label)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val session = request.session
                        if (session != null) attempt(device, null, session) else { browserFor = null; reload++ }
                    },
                    enabled = !busy,
                ) { Text(str(R.string.continue_text)) }
            },
            dismissButton = { TextButton(onClick = { browserFor = null }) { Text(str(R.string.cancel)) } },
        )
    }
}

private val SessionDevice.label: String get() = name ?: id

@Composable
private fun DeviceRow(device: SessionDevice, onSignOut: (() -> Unit)?, enabled: Boolean = true) {
    val active = when {
        device.current -> str(R.string.active_now)
        device.lastSeenMillis != null -> str(R.string.last_active, howLongAgo(device.lastSeenMillis))
        // Servers with an account page of their own often don't tell apps.
        else -> null
    }
    Box(Modifier.testTag("device-${device.id}")) {
        SettingsRow(
            title = device.label,
            summary = listOfNotNull(active, device.lastSeenIp?.takeIf { !device.current }, device.id.takeIf { device.name != null }).joinToString(" · ").ifEmpty { null },
            icon = if (device.current) ThisDeviceIcon else Icons.Outlined.Devices,
            trailing = if (onSignOut != null) {
                { TextButton(onClick = onSignOut, enabled = enabled) { Text(str(R.string.sign_out)) } }
            } else null,
        )
    }
}
