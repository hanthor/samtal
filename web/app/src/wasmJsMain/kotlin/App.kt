package dev.send.matrix

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun App() {
    val account = remember { Account() }
    LaunchedEffect(Unit) { account.start() }
    MaterialTheme(if (isSystemInDarkTheme()) PlumDarkColors else PlumLightColors, typography = SendTypography) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
            val session = account.session
            val scope = rememberCoroutineScope()
            val opened = account.rooms?.firstOrNull { it.id == account.openId }
            CompositionLocalProvider(LocalAvatarLoader provides if (session != null) ({ url, size -> account.picture(url, size) }) else null) {
                if (account.unlocking) RecoveryDialog(account) { account.unlocking = false }
                CallHost(account) {
                    AdaptiveScreenHost(
                        screen = when {
                            account.starting -> SCREEN_LOADING
                            session == null -> SCREEN_SIGN_IN
                            opened == null -> SCREEN_LIST
                            else -> SCREEN_CONVERSATION
                        },
                        listPaneWidth = listPaneWidth(),
                        list = { ChatsPane(account) },
                    ) { screen ->
                        when (screen) {
                            SCREEN_LOADING -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingShapes() }
                            SCREEN_SIGN_IN -> SignIn(account)
                            else -> {
                                // The screen that slides away still shows the conversation it had.
                                var shown by remember { mutableStateOf(opened) }
                                if (opened != null) shown = opened
                                shown?.let { Conversation(account, it, onBack = if (listPaneWidth() == null) account::close else null) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecoveryDialog(account: Account, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val key = rememberTextFieldState()
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(str(R.string.recovery_key)) },
        text = {
            Column {
                Text(str(R.string.use_the_recovery_key_you_saved_when))
                OutlinedSecureTextField(
                    key, Modifier.fillMaxWidth().padding(top = 16.dp), enabled = !busy, isError = error.isNotEmpty(),
                    supportingText = { if (error.isNotEmpty()) Text(error) },
                )
            }
        },
        confirmButton = {
            TextButton(enabled = key.text.isNotBlank() && !busy, onClick = {
                busy = true
                error = ""
                scope.launch {
                    try {
                        account.recover(key.text.toString())
                        onDone()
                    } catch (failure: Throwable) {
                        error = failure.words()
                    } finally {
                        busy = false
                    }
                }
            }) { Text(str(R.string.verify)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDone) { Text(str(R.string.not_now)) } },
    )
}
