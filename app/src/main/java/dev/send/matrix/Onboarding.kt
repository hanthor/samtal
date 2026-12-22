package dev.send.matrix

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val DEFAULT_SERVER = "matrix.org"

private const val WELCOME = 0
private const val SERVER = 1
private const val METHOD = 2
private const val PASSWORD = 3

/**
 * First run, one question to a screen as in Android's own setup: welcome, which server, how to sign in, and the
 * password when that is the way. Back returns to the question before.
 */
@Composable
internal fun SignInScreen(
    homeserver: String,
    onHomeserver: (String) -> Unit,
    user: String,
    onUser: (String) -> Unit,
    password: String,
    onPassword: (String) -> Unit,
    busy: Boolean,
    error: String,
    onCancel: () -> Unit,
    ssoPending: Boolean,
    onCancelSso: () -> Unit,
    onQrLogin: () -> Unit,
    onSsoLogin: () -> Unit,
    onLogin: () -> Unit,
) {
    var step by rememberSaveable { mutableIntStateOf(if (homeserver.isNotBlank() || error.isNotBlank() || busy || ssoPending) METHOD else WELCOME) }
    var showLegal by rememberSaveable { mutableStateOf(false) }
    // The default server was picked for whoever hasn't chosen; another one stays typed while going back and forth.
    var ownServer by rememberSaveable { mutableStateOf(homeserver.isNotBlank() && !isDefaultServer(homeserver)) }
    BackHandler(enabled = step != WELCOME && !busy) { step-- }
    AnimatedContent(
        targetState = step,
        transitionSpec = { (if (targetState > initialState) SendMotion.open else SendMotion.close).using(SizeTransform(clip = false)) },
        label = "setup step",
    ) { shown ->
        when (shown) {
            WELCOME -> SetupPage(
                title = "Welcome to Send",
                description = "Fast, end-to-end encrypted messages and calls, on the Matrix server you choose.",
                art = { PixelOnboardingHero(Modifier.size(260.dp)) },
                primary = SetupButton("Get started") {
                    if (homeserver.isBlank()) onHomeserver(DEFAULT_SERVER)
                    step = SERVER
                },
                secondary = SetupButton("About & licenses") { showLegal = true },
            )
            SERVER -> SetupPage(
                icon = Icons.Outlined.Dns,
                title = "Choose your server",
                description = "Your account lives on a Matrix server, a bit like email. You can message people on any other server.",
                primary = SetupButton("Next", enabled = homeserver.isNotBlank()) { step = METHOD },
                secondary = SetupButton("Back") { step = WELCOME },
            ) {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SetupChoice("matrix.org", "The largest public server", selected = !ownServer, first = true) {
                        ownServer = false
                        onHomeserver(DEFAULT_SERVER)
                    }
                    SetupChoice("Another server", "Your own, or your organisation's", selected = ownServer, last = true) {
                        if (!ownServer) onHomeserver("")
                        ownServer = true
                    }
                }
                AnimatedVisibility(
                    visible = ownServer,
                    enter = fadeIn(SendMotion.effectsDefault()) + expandVertically(SendMotion.sizeChange(), expandFrom = Alignment.Top),
                    exit = fadeOut(SendMotion.effectsFast()) + shrinkVertically(SendMotion.sizeChange(), shrinkTowards = Alignment.Top),
                ) {
                    OutlinedTextField(
                        value = homeserver,
                        onValueChange = onHomeserver,
                        label = { Text("Server address") },
                        placeholder = { Text("example.org") },
                        supportingText = { Text("A server name or your Matrix ID will do.") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { if (homeserver.isNotBlank()) step = METHOD }),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                    )
                }
            }
            METHOD -> SetupPage(
                icon = Icons.Outlined.Person,
                title = "Sign in",
                description = "Signing in to ${serverLabel(homeserver)}",
                busy = busy || ssoPending,
                error = error,
                secondary = when {
                    ssoPending -> SetupButton("Cancel SSO sign-in", onClick = onCancelSso)
                    busy -> SetupButton("Cancel sign-in", onClick = onCancel)
                    else -> SetupButton("Back") { step = SERVER }
                },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SetupAction(Icons.Outlined.QrCodeScanner, "Scan QR code", "From a device that's already signed in", enabled = !busy, first = true, onClick = onQrLogin)
                    SetupAction(Icons.Outlined.OpenInBrowser, "Continue with SSO", "Sign in or make an account in your browser", enabled = !busy, onClick = onSsoLogin)
                    SetupAction(Icons.Outlined.Password, "Use username and password", null, enabled = !busy, last = true) { step = PASSWORD }
                }
            }
            else -> {
                val ready = !busy && user.isNotBlank() && password.isNotBlank() && effectiveServerInput(homeserver, user).isNotBlank()
                var visible by remember { mutableStateOf(false) }
                SetupPage(
                    icon = Icons.Outlined.Password,
                    title = "Enter your password",
                    description = "Signing in to ${serverLabel(homeserver)}",
                    busy = busy,
                    error = error,
                    primary = SetupButton("Sign in", enabled = ready, onClick = onLogin),
                    secondary = if (busy) SetupButton("Cancel sign-in", onClick = onCancel) else SetupButton("Back") { step = METHOD },
                ) {
                    OutlinedTextField(
                        value = user,
                        onValueChange = onUser,
                        label = { Text("Username") },
                        placeholder = { Text("you or @you:example.org") },
                        singleLine = true,
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Next),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Username },
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = onPassword,
                        label = { Text("Password") },
                        singleLine = true,
                        enabled = !busy,
                        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { visible = !visible }) {
                                Icon(if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = if (visible) "Hide password" else "Show password")
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (ready) onLogin() }),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
                    )
                }
            }
        }
    }
    if (showLegal) LegalNoticesDialog(onDismiss = { showLegal = false })
}

private fun isDefaultServer(server: String) =
    server.trim().removePrefix("https://").trimEnd('/').equals(DEFAULT_SERVER, ignoreCase = true)

/** "example.org" for a bare name, an address or a Matrix ID. */
internal fun serverLabel(server: String): String {
    val typed = server.trim()
    return (serverNameFromMxid(typed) ?: typed.substringAfter("://")).trimEnd('/').ifBlank { "your server" }
}

/** After the first sign-in: what notifications are for, before Android asks about them. */
@Composable
internal fun NotificationSetupPage(onTurnOn: () -> Unit, onNotNow: () -> Unit) {
    BackHandler(onBack = onNotNow)
    SetupPage(
        icon = Icons.Outlined.Notifications,
        title = "Get notified about new messages",
        description = "See who's writing or calling, and reply without opening Send. Messages are decrypted on this device, " +
            "and their text stays hidden on the lock screen.",
        primary = SetupButton("Turn on", onClick = onTurnOn),
        secondary = SetupButton("Not now", onClick = onNotNow),
    )
}

internal class SetupButton(val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * A page of Android's setup: icon, large title and description at the start, the content under them, and the buttons
 * held at the bottom: the way on at the end, the way back or around at the start. Wide windows put the title beside
 * the content.
 */
@Composable
internal fun SetupPage(
    title: String,
    description: String,
    icon: ImageVector? = null,
    art: (@Composable () -> Unit)? = null,
    primary: SetupButton? = null,
    secondary: SetupButton? = null,
    busy: Boolean = false,
    error: String = "",
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    // A failure shows under the title, wherever the page was scrolled to.
    LaunchedEffect(error) { if (error.isNotBlank()) scroll.animateScrollTo(0) }
    val header: @Composable ColumnScope.() -> Unit = {
        if (icon != null) Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.padding(bottom = 24.dp).size(40.dp))
        Text(title, style = MaterialTheme.typography.headlineLarge.copy(fontSize = 36.sp, lineHeight = 44.sp), color = colors.onSurface, modifier = Modifier.semantics { heading() })
        Text(description, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
        if (error.isNotBlank()) Surface(
            modifier = Modifier.fillMaxWidth().padding(top = 24.dp).semantics { liveRegion = LiveRegionMode.Polite },
            shape = RoundedCornerShape(20.dp),
            color = colors.errorContainer,
        ) { Text(error, color = colors.onErrorContainer, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp)) }
    }
    Surface(Modifier.fillMaxSize(), color = colors.surfaceContainer) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "Connecting" })
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                if (maxWidth >= 600.dp && (content != null || art != null)) {
                    Row(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 40.dp, vertical = 32.dp), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                        Column(Modifier.weight(1f), content = header)
                        Column(Modifier.weight(1f).padding(top = 8.dp)) {
                            if (art != null) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { art() }
                            content?.invoke(this)
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 24.dp).padding(top = if (art != null) 24.dp else 48.dp, bottom = 24.dp)) {
                        if (art != null) Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) { art() }
                        header()
                        if (content != null) {
                            Spacer(Modifier.height(32.dp))
                            content()
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (secondary != null) TextButton(
                    onClick = secondary.onClick, enabled = secondary.enabled,
                    contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.heightIn(min = 56.dp),
                ) { Text(secondary.label, style = MaterialTheme.typography.titleMedium) }
                Spacer(Modifier.weight(1f))
                if (primary != null) SetupPrimaryButton(primary)
            }
        }
    }
}

/** Setup's thick button, which squares off under the finger. */
@Composable
private fun SetupPrimaryButton(button: SetupButton) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateDpAsState(if (pressed) 16.dp else 28.dp, SendMotion.spatialFast(), label = "corner")
    Button(
        onClick = button.onClick, enabled = button.enabled, interactionSource = interaction, shape = RoundedCornerShape(corner),
        contentPadding = PaddingValues(horizontal = 32.dp), modifier = Modifier.heightIn(min = 56.dp).widthIn(min = 128.dp),
    ) { Text(button.label, style = MaterialTheme.typography.titleMedium) }
}

/** Cards of one list: rounded outside, nearly square where they meet. */
private fun segment(first: Boolean, last: Boolean) = RoundedCornerShape(
    topStart = if (first) 24.dp else 4.dp, topEnd = if (first) 24.dp else 4.dp,
    bottomStart = if (last) 24.dp else 4.dp, bottomEnd = if (last) 24.dp else 4.dp,
)

@Composable
private fun SetupChoice(title: String, detail: String, selected: Boolean, first: Boolean = false, last: Boolean = false, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = segment(first, last), color = if (selected) colors.secondaryContainer else colors.surfaceBright) {
        Row(
            Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onSelect).heightIn(min = 80.dp).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null)
            Column(Modifier.weight(1f).padding(start = 20.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SetupAction(icon: ImageVector, title: String, detail: String?, enabled: Boolean, first: Boolean = false, last: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ink = if (enabled) 1f else 0.38f
    Surface(shape = segment(first, last), color = colors.surfaceBright) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 80.dp).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = colors.primary.copy(alpha = ink))
            Column(Modifier.weight(1f).padding(horizontal = 20.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface.copy(alpha = ink))
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant.copy(alpha = ink))
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = colors.onSurfaceVariant.copy(alpha = ink))
        }
    }
}
