package dev.send.matrix

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val DEFAULT_SERVER = "matrix.org"

private const val WELCOME = 0
private const val WHO = 1
private const val METHOD = 2
private const val PASSWORD = 3

private val SignInWaysSaver = listSaver<SignInWays?, Boolean>(
    save = { ways -> ways?.let { listOf(it.browser, it.password, it.qr) }.orEmpty() },
    restore = { if (it.size == 3) SignInWays(browser = it[0], password = it[1], qr = it[2]) else null },
)

/**
 * First run, one question to a screen as in Android's own setup: welcome, who is signing in, and how, out of what their
 * server has. A server that only takes passwords goes straight to that. Back returns to the question before.
 */
@Composable
internal fun SignInScreen(
    /** As typed on the first page: a Matrix ID, a server's name or its address. */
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
    /** Set when another account is added: it starts with who that is, and Back there leads out. */
    onLeave: (() -> Unit)? = null,
    recoveryKey: String = "",
    onRecoveryKey: (String) -> Unit = {},
    /** Asks a server how it signs people in; its failures are for the user to read. */
    findWays: suspend (String) -> SignInWays = { SignInWays(browser = true, password = true, qr = true) },
) {
    val firstStep = if (onLeave != null) WHO else WELCOME
    var step by rememberSaveable { mutableIntStateOf(if (homeserver.isNotBlank() || error.isNotBlank() || busy || ssoPending) WHO else firstStep) }
    var ways by rememberSaveable(stateSaver = SignInWaysSaver) { mutableStateOf<SignInWays?>(null) }
    // Its picture plays once: back on the page, it is as it was left.
    var greeted by rememberSaveable { mutableStateOf(false) }
    var showLegal by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf<Job?>(null) }
    var askingFailed by rememberSaveable { mutableStateOf("") }

    fun ask(typed: String) {
        val server = typed.trim()
        onHomeserver(server)
        // Whoever was typed for another server isn't on this one.
        val mxid = typedMxid(server)
        if (mxid != null) onUser(mxid) else if (serverNameFromMxid(user) != null) onUser("")
        askingFailed = ""
        asking?.cancel()
        // Held before it runs: the answer may be there at once.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val found = findWays(server)
                ways = found
                step = if (found.onlyPassword) PASSWORD else METHOD
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                askingFailed = failure.message ?: "${serverLabel(server)} couldn't be reached."
            } finally {
                if (asking === coroutineContext[Job]) asking = null
            }
        }
        asking = job
        job.start()
    }
    fun back() {
        when (step) {
            WHO -> if (onLeave != null) onLeave() else step = WELCOME
            METHOD -> step = WHO
            PASSWORD -> step = if (ways?.onlyPassword != false) WHO else METHOD
        }
    }
    val waiting = busy || ssoPending || asking != null
    val stop = when {
        asking != null -> SetupButton("Cancel") { asking?.cancel(); asking = null }
        ssoPending -> SetupButton("Cancel SSO sign-in", onClick = onCancelSso)
        busy -> SetupButton("Cancel sign-in", onClick = onCancel)
        else -> null
    }
    BackHandler(enabled = step != WELCOME && !waiting) { back() }
    AnimatedContent(
        targetState = step,
        transitionSpec = { (if (targetState > initialState) SendMotion.setupForward else SendMotion.setupBack).using(SizeTransform(clip = false)) },
        label = "setup step",
    ) { shown ->
        when (shown) {
            WELCOME -> WelcomePage(greeted, onGreeted = { greeted = true }, onStart = { step = WHO }, onAbout = { showLegal = true })
            WHO -> {
                val ready = !waiting && namesServer(homeserver)
                SetupPage(
                    icon = Icons.Outlined.Person,
                    title = if (onLeave != null) "Add another account" else "Sign in",
                    description = if (onLeave != null) "Its conversations stay apart from those of your other accounts."
                    else "With your Matrix account, on any server.",
                    busy = waiting,
                    error = askingFailed.ifBlank { error },
                    primary = SetupButton("Next", enabled = ready) { ask(homeserver) },
                    secondary = stop,
                    onBack = if (waiting) null else ({ back() }),
                ) {
                    val alone = homeserver.isNotBlank() && !namesServer(homeserver)
                    OutlinedTextField(
                        value = homeserver,
                        onValueChange = { askingFailed = ""; onHomeserver(it) },
                        label = { Text("Matrix ID or server") },
                        placeholder = { Text("@you:example.org") },
                        supportingText = {
                            Text(if (alone) "Add your server, as in @${homeserver.trim().trimStart('@').trimEnd(':').ifBlank { "you" }}:example.org" else "Or just your server, such as example.org.")
                        },
                        singleLine = true,
                        enabled = !waiting,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { if (ready) ask(homeserver) }),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Username },
                    )
                    Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        // The code says which server it is for.
                        SetupAction(Icons.Outlined.QrCodeScanner, "Scan QR code", "From a device that's already signed in", enabled = !waiting, first = true, onClick = onQrLogin)
                        SetupAction(Icons.Outlined.Dns, "Use $DEFAULT_SERVER", "The largest public server", enabled = !waiting, last = true) { ask(DEFAULT_SERVER) }
                    }
                }
            }
            METHOD -> SetupPage(
                icon = Icons.Outlined.Person,
                title = "Sign in",
                description = "Signing in to ${serverLabel(homeserver)}",
                busy = waiting,
                error = error,
                secondary = stop,
                onBack = if (waiting) null else ({ back() }),
            ) {
                val found = ways ?: SignInWays(browser = true, password = true, qr = true)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (found.browser) SetupAction(
                        Icons.Outlined.OpenInBrowser, "Continue with SSO", "Sign in or make an account in your browser",
                        enabled = !waiting, first = true, last = !found.qr && !found.password, onClick = onSsoLogin,
                    )
                    if (found.qr) SetupAction(
                        Icons.Outlined.QrCodeScanner, "Scan QR code", "From a device that's already signed in",
                        enabled = !waiting, first = !found.browser, last = !found.password, onClick = onQrLogin,
                    )
                    if (found.password) SetupAction(
                        Icons.Outlined.Password, "Use username and password", null,
                        enabled = !waiting, first = !found.browser && !found.qr, last = true,
                    ) { step = PASSWORD }
                }
                // The browser comes back with the account only; a code brings the keys along.
                if (found.browser) GivenRecoveryKey(recoveryKey, onRecoveryKey, enabled = !waiting, Modifier.padding(top = 24.dp))
            }
            else -> {
                val ready = !waiting && user.isNotBlank() && password.isNotBlank() && effectiveServerInput(homeserver, user).isNotBlank()
                var visible by remember { mutableStateOf(false) }
                SetupPage(
                    icon = Icons.Outlined.Password,
                    title = "Enter your password",
                    description = "Signing in to ${serverLabel(homeserver)}",
                    busy = waiting,
                    error = error,
                    primary = SetupButton("Sign in", enabled = ready, onClick = onLogin),
                    secondary = stop,
                    onBack = if (waiting) null else ({ back() }),
                ) {
                    OutlinedTextField(
                        value = user,
                        onValueChange = onUser,
                        label = { Text("Username") },
                        placeholder = { Text("you or @you:example.org") },
                        singleLine = true,
                        enabled = !waiting,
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
                        enabled = !waiting,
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
                    GivenRecoveryKey(recoveryKey, onRecoveryKey, enabled = !waiting, Modifier.padding(top = 12.dp))
                }
            }
        }
    }
    if (showLegal) LegalNoticesDialog(onDismiss = { showLegal = false })
}

/** The recovery key, for whoever has it at hand: signing in then unlocks the earlier messages as well. */
@Composable
private fun GivenRecoveryKey(key: String, onKey: (String) -> Unit, enabled: Boolean, modifier: Modifier) {
    val mistyped = recoveryKeyShape(key) == RecoveryKeyShape.Mistyped
    OutlinedTextField(
        value = key,
        onValueChange = onKey,
        label = { Text("Recovery key (optional)") },
        supportingText = {
            Text(if (mistyped) "A character is wrong or missing. Compare it with the one you saved." else "Unlocks your earlier encrypted messages. You can also do this later.")
        },
        isError = mistyped,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth().testTag(RECOVERY_KEY_INPUT_TAG).semantics { contentType = RecoveryKeyBesidePassword },
    )
}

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
        description = "See who's writing or calling, and reply without opening Samtal. Messages are decrypted on this device, " +
            "and their text stays hidden on the lock screen.",
        art = { SetupArt(Icons.Filled.Notifications) },
        primary = SetupButton("Turn on", onClick = onTurnOn),
        secondary = SetupButton("Not now", onClick = onNotNow),
    )
}

internal class SetupButton(val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

/** The first page: a conversation around the stool, a greeting, and one wide button on. */
@Composable
private fun WelcomePage(greeted: Boolean, onGreeted: () -> Unit, onStart: () -> Unit, onAbout: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.surfaceContainer) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val words: @Composable () -> Unit = {
                Text("Welcome to Samtal", style = MaterialTheme.typography.displayMedium, color = colors.onSurface, modifier = Modifier.semantics { heading() })
                Text(
                    "Fast, end-to-end encrypted messages and calls, on the Matrix server you choose.",
                    style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp),
                )
            }
            val buttons: @Composable () -> Unit = {
                SetupPrimaryButton(SetupButton("Get started", onClick = onStart), Modifier.fillMaxWidth(), arrow = true)
                TextButton(onClick = onAbout, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("About & licenses") }
            }
            if (maxWidth >= 600.dp) Row(Modifier.fillMaxSize().padding(horizontal = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { WelcomeHero(greeted, onGreeted) }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 24.dp)) {
                    words()
                    Spacer(Modifier.height(32.dp))
                    buttons()
                }
            } else Column(Modifier.fillMaxSize()) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = 24.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) { WelcomeHero(greeted, onGreeted) }
                        Column { words() }
                    }
                }
                Column(Modifier.padding(horizontal = 24.dp).padding(top = 16.dp, bottom = 8.dp)) { buttons() }
            }
        }
    }
}

/** Material's cookies and clovers: a circle with [lobes] round bumps, [depth] of its radius deep. */
private class LobedShape(private val lobes: Int, private val depth: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val steps = lobes * 24
        val path = Path()
        for (step in 0..steps) {
            val angle = 2 * PI * step / steps
            val reach = 1f - depth * (0.5f - 0.5f * cos(lobes * angle).toFloat())
            val x = size.width / 2f * (1f + reach * cos(angle).toFloat())
            val y = size.height / 2f * (1f + reach * sin(angle).toFloat())
            if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return Outline.Generic(path)
    }
}

/** Android setup's waiting line: waves of 30dp, 3dp high, running along a thin track. */
@Composable
private fun WavyProgress(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "waiting")
    val along by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1_750, easing = LinearEasing)), label = "along")
    val phase by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1_000, easing = LinearEasing)), label = "phase")
    Canvas(modifier.progressSemantics().height(10.dp)) {
        val wave = 30.dp.toPx()
        val stroke = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val middle = size.height / 2f
        // The head sets off first and slows down; the tail catches up with it.
        val head = size.width * FastOutSlowInEasing.transform((along / 0.75f).coerceAtMost(1f))
        val tail = size.width * FastOutSlowInEasing.transform(((along - 0.25f) / 0.75f).coerceAtLeast(0f))
        val gap = 8.dp.toPx()
        if (tail > gap) drawLine(colors.secondaryContainer, Offset(0f, middle), Offset(tail - gap, middle), stroke.width, StrokeCap.Round)
        if (head < size.width - gap) drawLine(colors.secondaryContainer, Offset(head + gap, middle), Offset(size.width, middle), stroke.width, StrokeCap.Round)
        if (head - tail < 1f) return@Canvas
        val path = Path()
        var x = tail
        while (x <= head) {
            val y = middle + 3.dp.toPx() * sin(2 * PI * (x / wave - phase)).toFloat()
            if (x == tail) path.moveTo(x, y) else path.lineTo(x, y)
            x += 2f
        }
        drawPath(path, colors.primary, style = stroke)
    }
}

/** A page's picture: its glyph on a large tonal shape that settles into place. */
@Composable
private fun SetupArt(icon: ImageVector) {
    val colors = MaterialTheme.colorScheme
    val arrive = remember { Animatable(0f) }
    LaunchedEffect(Unit) { arrive.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 120f)) }
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(240.dp).graphicsLayer {
                scaleX = 0.7f + 0.3f * arrive.value
                scaleY = scaleX
                rotationZ = -60f * (1f - arrive.value)
            }.background(colors.primaryContainer, LobedShape(12, 0.08f)),
        )
        Icon(icon, contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.size(96.dp))
    }
}

/**
 * A page of Android's setup: the way back in the top corner, level with the icon in the middle; title and description
 * at the start, the content or a picture under them, and the buttons held at the bottom in equal widths: the way on at
 * the end, the way around at the start. Wide windows put the title beside the content.
 */
@Composable
internal fun SetupPage(
    title: String,
    description: String,
    icon: ImageVector,
    art: (@Composable () -> Unit)? = null,
    primary: SetupButton? = null,
    secondary: SetupButton? = null,
    onBack: (() -> Unit)? = null,
    busy: Boolean = false,
    error: String = "",
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    // A failure shows under the title, wherever the page was scrolled to.
    LaunchedEffect(error) { if (error.isNotBlank()) scroll.animateScrollTo(0) }
    val header: @Composable ColumnScope.() -> Unit = {
        Text(title, style = MaterialTheme.typography.headlineLarge, color = colors.onSurface, modifier = Modifier.semantics { heading() })
        Text(description, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
        AnimatedVisibility(
            visible = busy,
            enter = fadeIn(SendMotion.effectsDefault()) + expandVertically(SendMotion.sizeChange()),
            exit = fadeOut(SendMotion.effectsFast()) + shrinkVertically(SendMotion.sizeChange()),
        ) { WavyProgress(Modifier.fillMaxWidth().padding(top = 24.dp).semantics { contentDescription = "Connecting" }) }
        if (error.isNotBlank()) Surface(
            modifier = Modifier.fillMaxWidth().padding(top = 24.dp).semantics { liveRegion = LiveRegionMode.Polite },
            shape = RoundedCornerShape(20.dp),
            color = colors.errorContainer,
        ) { Text(error, color = colors.onErrorContainer, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp)) }
    }
    Surface(Modifier.fillMaxSize(), color = colors.surfaceContainer) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp).height(48.dp), contentAlignment = Alignment.Center) {
                if (onBack != null) FilledIconButton(
                    onClick = onBack,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.surfaceContainerHighest, contentColor = colors.onSurface),
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 20.dp).size(48.dp),
                ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", modifier = Modifier.size(20.dp)) }
                Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(48.dp))
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                if (maxWidth >= 600.dp && (content != null || art != null)) {
                    Row(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 40.dp, vertical = 24.dp), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                        Column(Modifier.weight(1f), content = header)
                        Column(Modifier.weight(1f)) {
                            if (art != null) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { art() }
                            content?.invoke(this)
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 24.dp).padding(top = 32.dp, bottom = 24.dp)) {
                        header()
                        if (art != null) Box(Modifier.fillMaxWidth().padding(top = 56.dp), contentAlignment = Alignment.Center) { art() }
                        if (content != null) {
                            Spacer(Modifier.height(32.dp))
                            content()
                        }
                    }
                }
            }
            if (primary != null || secondary != null) Row(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().align(Alignment.End).padding(horizontal = 24.dp).padding(top = 16.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (secondary != null) OutlinedButton(
                    onClick = secondary.onClick, enabled = secondary.enabled,
                    contentPadding = PaddingValues(horizontal = 20.dp), modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                ) { Text(secondary.label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center) }
                if (primary != null) SetupPrimaryButton(primary, Modifier.weight(1f))
            }
        }
    }
}

/** Setup's thick button, which squares off under the finger. */
@Composable
private fun SetupPrimaryButton(button: SetupButton, modifier: Modifier, arrow: Boolean = false) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateDpAsState(if (pressed) 16.dp else 28.dp, SendMotion.spatialFast(), label = "corner")
    Button(
        onClick = button.onClick, enabled = button.enabled, interactionSource = interaction, shape = RoundedCornerShape(corner),
        contentPadding = PaddingValues(horizontal = 20.dp), modifier = modifier.heightIn(min = 56.dp),
    ) {
        Text(button.label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (arrow) Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.padding(start = 12.dp).size(24.dp))
    }
}

/** Cards of one list: rounded outside, nearly square where they meet. */
private fun segment(first: Boolean, last: Boolean) = RoundedCornerShape(
    topStart = if (first) 24.dp else 4.dp, topEnd = if (first) 24.dp else 4.dp,
    bottomStart = if (last) 24.dp else 4.dp, bottomEnd = if (last) 24.dp else 4.dp,
)

@Composable
private fun SetupAction(icon: ImageVector, title: String, detail: String?, enabled: Boolean, first: Boolean = false, last: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ink = if (enabled) 1f else 0.38f
    Surface(shape = segment(first, last), color = colors.surfaceBright) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 72.dp).padding(horizontal = 20.dp, vertical = 12.dp),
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
