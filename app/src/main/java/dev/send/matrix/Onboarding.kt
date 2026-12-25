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
import androidx.compose.material.icons.outlined.MailOutline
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
private const val BEEPER_EMAIL = 4
private const val BEEPER_CODE = 5

private val SignInWaysSaver = listSaver<SignInWays?, Boolean>(
    save = { ways -> ways?.let { listOf(it.browser, it.password, it.qr, it.beeper) }.orEmpty() },
    restore = { if (it.size == 4) SignInWays(browser = it[0], password = it[1], qr = it[2], beeper = it[3]) else null },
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
    /** The key came out of the password manager, so there is nothing to offer saving. */
    onSavedKeyUsed: (String) -> Unit = {},
    /** Asks a server how it signs people in; its failures are for the user to read. */
    findWays: suspend (String) -> SignInWays = { SignInWays(browser = true, password = true, qr = true) },
    beeper: BeeperSignIn = remember { BeeperSignIn() },
    /** Signs in with the token Beeper gave for the code. */
    onBeeperLogin: (String) -> Unit = {},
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
    var beeperEmail by rememberSaveable { mutableStateOf("") }
    var beeperCode by remember { mutableStateOf("") }
    // Which code Beeper is waiting for; kept while the mail app is in front. Empty once nothing can be done with it.
    var beeperRequest by rememberSaveable { mutableStateOf("") }

    /** Has something answered while the page waits; [work] says by itself or by failing what is wrong. */
    fun wait(name: String, work: suspend () -> Unit) {
        askingFailed = ""
        asking?.cancel()
        // Held before it runs: the answer may be there at once.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                askingFailed = failure.message ?: str(R.string.couldnt_be_reached, name)
            } finally {
                if (asking === coroutineContext[Job]) asking = null
            }
        }
        asking = job
        job.start()
    }
    fun ask(typed: String) {
        val server = typed.trim()
        onHomeserver(server)
        // Whoever was typed for another server isn't on this one.
        val mxid = typedMxid(server)
        if (mxid != null) onUser(mxid) else if (serverNameFromMxid(user) != null) onUser("")
        wait(serverLabel(server)) {
            val found = findWays(server)
            ways = found
            step = if (found.onlyPassword) PASSWORD else METHOD
        }
    }
    fun sendBeeperCode() = wait("Beeper") {
        beeperRequest = beeper.sendCode(beeperEmail)
        beeperCode = ""
        step = BEEPER_CODE
    }
    fun answerBeeper() = wait("Beeper") {
        when (val answer = beeper.answer(beeperRequest, beeperCode)) {
            is BeeperAnswer.SignedIn -> {
                beeperRequest = ""
                beeperCode = ""
                onBeeperLogin(answer.token)
            }
            is BeeperAnswer.WrongCode -> askingFailed = plural(R.plurals.that_code_isnt_right, answer.triesLeft)
            BeeperAnswer.Spent -> {
                beeperRequest = ""
                beeperCode = ""
                askingFailed = str(R.string.that_code_cant_be_used_any_more)
            }
        }
    }
    fun back() {
        when (step) {
            WHO -> if (onLeave != null) onLeave() else step = WELCOME
            METHOD -> step = WHO
            PASSWORD -> step = if (ways?.onlyPassword != false) WHO else METHOD
            BEEPER_EMAIL -> { askingFailed = ""; step = if (ways?.beeper == true && isBeeper(homeserver)) METHOD else WHO }
            BEEPER_CODE -> { askingFailed = ""; step = BEEPER_EMAIL }
        }
    }
    val waiting = busy || ssoPending || asking != null
    val stop = when {
        asking != null -> SetupButton(str(R.string.cancel)) { asking?.cancel(); asking = null }
        ssoPending -> SetupButton(str(R.string.cancel_sso_sign_in), onClick = onCancelSso)
        busy -> SetupButton(str(R.string.cancel_sign_in), onClick = onCancel)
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
                    title = if (onLeave != null) str(R.string.add_another_account) else str(R.string.sign_in),
                    description = if (onLeave != null) str(R.string.its_conversations_stay_apart_from_those_of)
                    else str(R.string.with_your_matrix_account_on_any_server),
                    busy = waiting,
                    error = askingFailed.ifBlank { error },
                    primary = SetupButton(str(R.string.next), enabled = ready) { ask(homeserver) },
                    secondary = stop,
                    onBack = if (waiting) null else ({ back() }),
                ) {
                    val alone = homeserver.isNotBlank() && !namesServer(homeserver)
                    OutlinedTextField(
                        value = homeserver,
                        onValueChange = { askingFailed = ""; onHomeserver(it) },
                        label = { Text(str(R.string.matrix_id_or_server)) },
                        placeholder = { Text("@you:example.org") },
                        supportingText = {
                            Text(if (alone) str(R.string.add_your_server_as_in_example_org, homeserver.trim().trimStart('@').trimEnd(':').ifBlank { "you" }) else str(R.string.or_just_your_server_such_as_example))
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
                        SetupAction(Icons.Outlined.QrCodeScanner, str(R.string.scan_qr_code), str(R.string.from_a_device_thats_already_signed_in), enabled = !waiting, first = true, onClick = onQrLogin)
                        SetupAction(Icons.Outlined.Dns, str(R.string.use, DEFAULT_SERVER), str(R.string.the_largest_public_server), enabled = !waiting) { ask(DEFAULT_SERVER) }
                        SetupAction(Icons.Outlined.MailOutline, str(R.string.sign_in_with_beeper), str(R.string.with_a_code_sent_to_your_email), enabled = !waiting, last = true) { askingFailed = ""; step = BEEPER_EMAIL }
                    }
                }
            }
            METHOD -> SetupPage(
                icon = Icons.Outlined.Person,
                title = str(R.string.sign_in),
                description = str(R.string.signing_in_to, serverLabel(homeserver)),
                busy = waiting,
                error = error,
                secondary = stop,
                onBack = if (waiting) null else ({ back() }),
            ) {
                val found = ways ?: SignInWays(browser = true, password = true, qr = true)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (found.beeper) SetupAction(
                        Icons.Outlined.MailOutline, str(R.string.sign_in_with_beeper), str(R.string.with_a_code_sent_to_your_email),
                        enabled = !waiting, first = true, last = !found.browser && !found.qr && !found.password,
                    ) { step = BEEPER_EMAIL }
                    if (found.browser) SetupAction(
                        Icons.Outlined.OpenInBrowser, str(R.string.continue_with_sso), str(R.string.sign_in_or_make_an_account_in),
                        enabled = !waiting, first = !found.beeper, last = !found.qr && !found.password, onClick = onSsoLogin,
                    )
                    if (found.qr) SetupAction(
                        Icons.Outlined.QrCodeScanner, str(R.string.scan_qr_code), str(R.string.from_a_device_thats_already_signed_in),
                        enabled = !waiting, first = !found.browser && !found.beeper, last = !found.password, onClick = onQrLogin,
                    )
                    if (found.password) SetupAction(
                        Icons.Outlined.Password, str(R.string.use_username_and_password), null,
                        enabled = !waiting, first = !found.browser && !found.qr && !found.beeper, last = true,
                    ) { step = PASSWORD }
                }
                // The browser comes back with the account only; a code brings the keys along.
                if (found.browser) GivenRecoveryKey(recoveryKey, onRecoveryKey, onSavedKeyUsed, enabled = !waiting, Modifier.padding(top = 24.dp))
            }
            BEEPER_EMAIL -> {
                val ready = !waiting && EMAIL.matches(beeperEmail.trim())
                SetupPage(
                    icon = Icons.Outlined.MailOutline,
                    title = str(R.string.sign_in_with_beeper),
                    description = str(R.string.enter_the_email_address_of_your_beeper),
                    busy = waiting,
                    error = askingFailed,
                    primary = SetupButton(str(R.string.send_code), enabled = ready) { sendBeeperCode() },
                    secondary = stop,
                    onBack = if (waiting) null else ({ back() }),
                ) {
                    OutlinedTextField(
                        value = beeperEmail,
                        onValueChange = { askingFailed = ""; beeperEmail = it },
                        label = { Text(str(R.string.email_address)) },
                        singleLine = true,
                        enabled = !waiting,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, keyboardType = KeyboardType.Email, imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { if (ready) sendBeeperCode() }),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.EmailAddress },
                    )
                    BeeperNotice(Modifier.padding(top = 24.dp))
                }
            }
            BEEPER_CODE -> {
                // Nothing to type a code for once Beeper is done with it.
                val open = beeperRequest.isNotEmpty()
                val ready = !waiting && beeperCode.isNotBlank()
                SetupPage(
                    icon = Icons.Outlined.MailOutline,
                    title = str(R.string.check_your_email),
                    description = str(R.string.beeper_sent_a_code_to, beeperEmail.trim()),
                    busy = waiting,
                    error = askingFailed.ifBlank { error },
                    primary = if (open) SetupButton(str(R.string.sign_in), enabled = ready) { answerBeeper() }
                    else SetupButton(str(R.string.send_a_new_code), enabled = !waiting) { sendBeeperCode() },
                    secondary = stop ?: if (open) SetupButton(str(R.string.send_a_new_code)) { sendBeeperCode() } else null,
                    onBack = if (waiting) null else ({ back() }),
                ) {
                    OutlinedTextField(
                        value = beeperCode,
                        onValueChange = { askingFailed = ""; beeperCode = it },
                        label = { Text(str(R.string.sign_in_code)) },
                        singleLine = true,
                        enabled = !waiting && open,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (ready) answerBeeper() }),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.SmsOtpCode },
                    )
                    GivenRecoveryKey(recoveryKey, onRecoveryKey, onSavedKeyUsed, enabled = !waiting, Modifier.padding(top = 12.dp))
                    BeeperNotice(Modifier.padding(top = 24.dp))
                }
            }
            else -> {
                val ready = !waiting && user.isNotBlank() && password.isNotBlank() && effectiveServerInput(homeserver, user).isNotBlank()
                var visible by remember { mutableStateOf(false) }
                SetupPage(
                    icon = Icons.Outlined.Password,
                    title = str(R.string.enter_your_password),
                    description = str(R.string.signing_in_to, serverLabel(homeserver)),
                    busy = waiting,
                    error = error,
                    primary = SetupButton(str(R.string.sign_in), enabled = ready, onClick = onLogin),
                    secondary = stop,
                    onBack = if (waiting) null else ({ back() }),
                ) {
                    OutlinedTextField(
                        value = user,
                        onValueChange = onUser,
                        label = { Text(str(R.string.username)) },
                        placeholder = { Text(str(R.string.you_or_you_example_org)) },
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
                        label = { Text(str(R.string.password)) },
                        singleLine = true,
                        enabled = !waiting,
                        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { visible = !visible }) {
                                Icon(if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = if (visible) str(R.string.hide_password) else str(R.string.show_password))
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (ready) onLogin() }),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
                    )
                    GivenRecoveryKey(recoveryKey, onRecoveryKey, onSavedKeyUsed, enabled = !waiting, Modifier.padding(top = 12.dp))
                }
            }
        }
    }
    if (showLegal) LegalNoticesDialog(onDismiss = { showLegal = false })
}

private val EMAIL = Regex("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")

/** Beeper has no part in this and may put an end to it. */
@Composable
private fun BeeperNotice(modifier: Modifier) {
    Text(
        str(R.string.samtal_isnt_made_by_beeper), modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The recovery key, for whoever has it at hand: signing in then unlocks the earlier messages as well. */
@Composable
private fun GivenRecoveryKey(key: String, onKey: (String) -> Unit, onSaved: (String) -> Unit, enabled: Boolean, modifier: Modifier) {
    val mistyped = recoveryKeyShape(key) == RecoveryKeyShape.Mistyped
    OutlinedTextField(
        value = key,
        onValueChange = onKey,
        label = { Text(str(R.string.recovery_key_optional)) },
        supportingText = {
            Text(if (mistyped) str(R.string.a_character_is_wrong_or_missing_compare) else str(R.string.unlocks_your_earlier_encrypted_messages_you_can))
        },
        isError = mistyped,
        enabled = enabled,
        trailingIcon = { PasteRecoveryKeyButton(enabled, onKey) },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth().testTag(RECOVERY_KEY_INPUT_TAG).semantics { contentType = RecoveryKeyBesidePassword },
    )
    UseSavedRecoveryKeyButton(enabled, Modifier.padding(top = 4.dp)) {
        onSaved(it)
        onKey(it)
    }
}

/** "example.org" for a bare name, an address or a Matrix ID. */
internal fun serverLabel(server: String): String {
    val typed = server.trim()
    return (serverNameFromMxid(typed) ?: typed.substringAfter("://")).trimEnd('/').ifBlank { str(R.string.your_server) }
}

/** After the first sign-in: what notifications are for, before Android asks about them. */
@Composable
internal fun NotificationSetupPage(onTurnOn: () -> Unit, onNotNow: () -> Unit) {
    BackHandler(onBack = onNotNow)
    SetupPage(
        icon = Icons.Outlined.Notifications,
        title = str(R.string.get_notified_about_new_messages),
        description = str(R.string.see_whos_writing_or_calling_and_reply),
        art = { SetupArt(Icons.Filled.Notifications) },
        primary = SetupButton(str(R.string.turn_on), onClick = onTurnOn),
        secondary = SetupButton(str(R.string.not_now), onClick = onNotNow),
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
                Text(str(R.string.welcome_to_samtal), style = MaterialTheme.typography.displayMedium, color = colors.onSurface, modifier = Modifier.semantics { heading() })
                Text(
                    str(R.string.fast_end_to_end_encrypted_messages_and),
                    style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp),
                )
            }
            val buttons: @Composable () -> Unit = {
                SetupPrimaryButton(SetupButton(str(R.string.get_started), onClick = onStart), Modifier.fillMaxWidth(), arrow = true)
                TextButton(onClick = onAbout, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(str(R.string.about_licenses)) }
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
        ) { WavyProgress(Modifier.fillMaxWidth().padding(top = 24.dp).semantics { contentDescription = str(R.string.connecting_2) }) }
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
                ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back), modifier = Modifier.size(20.dp)) }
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
