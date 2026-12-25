@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.send.matrix

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Button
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.await
import kotlinx.coroutines.launch

/** Light, dark or as the browser says; this browser's own choice. */
internal object Look {
    var theme by mutableStateOf(ThemeChoice.entries.firstOrNull { it.name == kept(THEME) } ?: ThemeChoice.System)
        private set

    fun choose(choice: ThemeChoice) {
        theme = choice
        keep(THEME, choice.name)
    }

    @Composable
    fun dark(): Boolean = when (theme) {
        ThemeChoice.Light -> false
        ThemeChoice.Dark -> true
        ThemeChoice.System -> isSystemInDarkTheme()
    }

    private const val THEME = "samtal.theme"
}

private enum class SettingsPlace { All, Profile, Devices, Blocked }

/** Account menu → Settings, with the phone's rows for what the browser has. */
@Composable
internal fun Settings(account: Account, onArchived: () -> Unit, onBack: () -> Unit) {
    var place by remember { mutableStateOf(SettingsPlace.All) }
    val scope = rememberCoroutineScope()
    val toAll = { place = SettingsPlace.All }
    when (place) {
        SettingsPlace.Profile -> ProfilePage(account, onBack = toAll)
        SettingsPlace.Devices -> DevicesScreen(account::devices, account::signOutDevice, onBack = toAll)
        SettingsPlace.Blocked -> {
            LaunchedEffect(Unit) { account.loadBlocked() }
            BlockedContactsScreen(account.blocked, onUnblock = { scope.launch { account.unblock(it) } }, onBack = toAll)
        }
        SettingsPlace.All -> {
            var choosing by remember { mutableStateOf(false) }
            SettingsPage(str(R.string.settings), onBack) {
                SettingsGroup(Modifier.padding(top = 4.dp)) {
                    row { SettingsRow(str(R.string.profile), account.shownName(), onClick = { place = SettingsPlace.Profile }) }
                    row { SettingsRow(str(R.string.choose_theme), Look.theme.label, onClick = { choosing = true }) }
                    row { SettingsSwitchRow(str(R.string.send_read_receipts), account.showRead, account::showRead) }
                    row { SettingsSwitchRow(str(R.string.show_typing_indicators), account.showTyping, account::showTyping) }
                }
                SettingsGroup {
                    row { SettingsRow(str(R.string.devices), str(R.string.sessions_signed_in_to_your_account), onClick = { place = SettingsPlace.Devices }) }
                    row { SettingsRow(str(R.string.spam_blocked), onClick = { place = SettingsPlace.Blocked }) }
                    row { SettingsRow(str(R.string.archived), onClick = onArchived) }
                }
            }
            if (choosing) ChoiceDialog(
                title = str(R.string.choose_theme), options = ThemeChoice.entries.map { it.label }, selected = Look.theme.ordinal,
                onSelect = { choosing = false; Look.choose(ThemeChoice.entries[it]) }, onDismiss = { choosing = false },
            )
        }
    }
}

private fun Account.shownName(): String = nameOf(session?.userId().orEmpty(), profile?.name)

/** The name and picture others see, and the Matrix ID to pass on. */
@Composable
private fun ProfilePage(account: Account, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val hints = remember { SnackbarHostState() }
    val id = account.session?.userId().orEmpty()
    val saved = account.profile?.name.orEmpty()
    val name = rememberTextFieldState(saved)
    LaunchedEffect(saved) { name.setTextAndPlaceCursorAtEnd(saved) }
    var busy by remember { mutableStateOf(false) }
    fun change(done: String, act: suspend () -> Boolean) {
        scope.launch {
            busy = true
            val worked = try { act() } finally { busy = false }
            // What went wrong is told here: the page covers where it otherwise shows.
            hints.showSnackbar(if (worked) done else account.error.also { account.error = "" })
        }
    }
    SettingsPage(str(R.string.profile), onBack, hints) {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box {
                Avatar(account.shownName(), 120.dp, account.profile?.avatar)
                FilledTonalIconButton(
                    onClick = {
                        scope.launch {
                            val picked = Files.pick().await<JsArray<JsFile>>().picked().firstOrNull { it.picture } ?: return@launch
                            change(str(R.string.profile_photo_updated)) { account.setPicture(Files.prepare(picked.file).await<PreparedFile>()) }
                        }
                    },
                    enabled = !busy, modifier = Modifier.align(Alignment.BottomEnd).offset(x = 4.dp, y = 4.dp),
                ) { Icon(Icons.Outlined.CameraAlt, contentDescription = str(R.string.change_profile_photo)) }
            }
            if (account.profile?.avatar != null) TextButton(onClick = { change(str(R.string.profile_photo_removed)) { account.removePicture() } }, enabled = !busy) { Text(str(R.string.remove_photo)) }
            Text(account.shownName(), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        }
        SettingsGroup {
            row {
                Column(Modifier.padding(16.dp)) {
                    OutlinedTextField(name, Modifier.fillMaxWidth(), enabled = !busy, label = { Text(str(R.string.name)) }, lineLimits = TextFieldLineLimits.SingleLine)
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(str(R.string.people_you_chat_with_see_this_name), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        val typed = name.text.toString().trim()
                        Button(onClick = { change(str(R.string.name_updated)) { account.setName(typed) } }, enabled = !busy && typed.isNotEmpty() && typed != saved) { Text(str(R.string.save)) }
                    }
                }
            }
            row {
                SettingsRow(str(R.string.matrix_id), id, trailing = {
                    IconButton(onClick = {
                        copyText(id)
                        scope.launch { hints.showSnackbar(str(R.string.matrix_id_copied)) }
                    }) { Icon(Icons.Outlined.ContentCopy, contentDescription = str(R.string.copy_matrix_id)) }
                })
            }
        }
    }
}
