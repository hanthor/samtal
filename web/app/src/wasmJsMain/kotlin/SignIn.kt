package dev.send.matrix

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Welcome, then the Matrix ID or server, then what that server offers: its own page or a password. */
@Composable
internal fun SignIn(account: Account) {
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    var greeted by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(account.error.isNotBlank()) }
    val server = rememberTextFieldState()
    val password = rememberTextFieldState()
    // Asked anew each time: what was on screen last can lack the letters typed just before Enter.
    fun written() = server.text.trim().toString()
    val typed = written()
    var visible by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var ways by remember { mutableStateOf<SignInWays?>(null) }

    fun attempt(describe: (Throwable) -> String, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        account.error = ""
        scope.launch {
            try {
                work()
            } catch (failure: Throwable) {
                account.error = describe(failure)
            } finally {
                busy = false
            }
        }
    }

    val host = typed.substringAfter(':', typed).takeIf { typed.startsWith("@") } ?: typed
    fun next() = attempt({ note("SignIn", it.words()); str(R.string.couldnt_be_reached, host) }) { ways = account.ways(written()) }
    if (!started) {
        WelcomePage(greeted, onGreeted = { greeted = true }, onStart = { started = true }, onAbout = { links.openUri("https://github.com/hanthor/send-android") })
        return
    }
    val offered = ways
    if (offered == null) {
        SetupPage(
            title = str(R.string.sign_in), description = str(R.string.fast_end_to_end_encrypted_messages_and), icon = Icons.Outlined.Person,
            primary = SetupButton(str(R.string.next), enabled = typed.isNotEmpty() && !busy, onClick = ::next),
            busy = busy, error = account.error,
        ) {
            OutlinedTextField(
                server, Modifier.fillMaxWidth().padding(top = 24.dp), enabled = !busy, lineLimits = TextFieldLineLimits.SingleLine,
                label = { Text(str(R.string.matrix_id_or_server)) }, placeholder = { Text("@maya:example.org") },
                supportingText = { Text(str(R.string.or_just_your_server_such_as_example)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                onKeyboardAction = { if (written().isNotEmpty()) next() },
            )
        }
        return
    }
    val hasUser = typed.startsWith("@")
    val name = rememberTextFieldState()
    fun user() = if (hasUser) typed else name.text.trim().toString()
    fun signIn() = attempt({ if ("M_FORBIDDEN" in it.words()) str(R.string.that_password_isnt_right) else it.words() }) { account.signIn(offered, user(), password.text.toString()) }
    SetupPage(
        title = str(R.string.sign_in), description = host, icon = Icons.Outlined.Dns,
        primary = if (offered.password) SetupButton(str(R.string.sign_in), enabled = user().isNotEmpty() && password.text.isNotEmpty() && !busy, onClick = ::signIn) else null,
        onBack = { ways = null; password.clearText(); account.error = "" },
        busy = busy, error = account.error,
    ) {
        if (offered.password) {
            if (!hasUser) OutlinedTextField(name, Modifier.fillMaxWidth().padding(top = 24.dp), enabled = !busy, lineLimits = TextFieldLineLimits.SingleLine, label = { Text(str(R.string.matrix_id)) })
            OutlinedSecureTextField(
                password, Modifier.fillMaxWidth().padding(top = 24.dp), enabled = !busy,
                label = { Text(str(R.string.password)) },
                textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                onKeyboardAction = { if (user().isNotEmpty() && password.text.isNotEmpty()) signIn() },
                trailingIcon = {
                    IconButton(onClick = { visible = !visible }) {
                        Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, contentDescription = str(if (visible) R.string.hide_password else R.string.show_password))
                    }
                },
            )
        }
        if (offered.sso) androidx.compose.foundation.layout.Box(Modifier.padding(top = 24.dp)) {
            SetupAction(
                Icons.AutoMirrored.Outlined.Login, str(R.string.continue_with_sso), host, enabled = !busy, first = true, last = true,
                onClick = { attempt(Throwable::words) { account.leaveForSso(offered) } },
            )
        }
    }
}
