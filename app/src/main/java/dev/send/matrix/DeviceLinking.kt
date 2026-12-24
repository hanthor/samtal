package dev.send.matrix

import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.matrix.rustcomponents.sdk.HumanQrGrantLoginException
import org.matrix.rustcomponents.sdk.HumanQrLoginException

/** How far signing another device in from this one has come. */
internal sealed interface LinkStep {
    data object Starting : LinkStep
    /** What the QR code holds, for the other device to scan. */
    class Code(val data: ByteArray) : LinkStep
    /** It was scanned: the two digits that the other device shows go to [send]. */
    class EnterCode(val send: suspend (Int) -> Unit) : LinkStep
    /** The server's page at [url] asks whether to let the device in; [opened] once it is open. */
    class Approve(val url: String, val opened: suspend () -> Unit) : LinkStep
    /** The new device is signed in and is given the keys to old messages. */
    data object Sharing : LinkStep
    data object Done : LinkStep
}

/** What this device shows while it is signed in by scanning another one's code. */
internal sealed interface QrSignInStep {
    /** To be typed in on the other device. */
    data class Digits(val code: String) : QrSignInStep
    /** The server's page, open on the other device, shows the same code. */
    data class Compare(val code: String) : QrSignInStep
    data object Finishing : QrSignInStep
}

/** Why another device couldn't be signed in, in words that say what to do. */
internal fun linkFailure(error: Throwable): String = when (error) {
    is HumanQrGrantLoginException.InvalidCheckCode, is HumanQrGrantLoginException.ConnectionInsecure ->
        str(R.string.that_code_didnt_match_so_nothing_was)
    is HumanQrGrantLoginException.Expired, is HumanQrGrantLoginException.NotFound -> str(R.string.the_qr_code_ran_out_show_a)
    is HumanQrGrantLoginException.Cancelled -> str(R.string.it_was_cancelled_on_the_other_device)
    is HumanQrGrantLoginException.MissingSecretsBackup -> str(R.string.verify_this_device_first_only_then_does)
    is HumanQrGrantLoginException.OtherDeviceAlreadySignedIn -> str(R.string.the_other_device_is_signed_in_already)
    is HumanQrGrantLoginException.UnsupportedProtocol, is HumanQrGrantLoginException.UnsupportedQrCodeType ->
        str(R.string.the_other_app_or_your_server_cant)
    is HumanQrGrantLoginException.DeviceNotFound -> str(R.string.the_other_device_didnt_finish_signing_in)
    else -> str(R.string.the_other_device_couldnt_be_signed_in)
}

/** The same for this device, when it scanned the code. */
internal fun qrSignInFailure(error: Throwable): String = when (error) {
    is HumanQrLoginException.OtherDeviceNotSignedIn -> str(R.string.that_device_isnt_signed_in_show_the)
    is HumanQrLoginException.Expired, is HumanQrLoginException.NotFound -> str(R.string.that_code_ran_out_show_a_new)
    is HumanQrLoginException.Cancelled, is HumanQrLoginException.Declined -> str(R.string.it_was_cancelled_on_the_other_device)
    is HumanQrLoginException.ConnectionInsecure -> str(R.string.the_codes_didnt_match_start_again_on)
    is HumanQrLoginException.UnsupportedQrCodeType, is HumanQrLoginException.LinkingNotSupported ->
        str(R.string.the_other_app_or_your_server_cant_do)
    is HumanQrLoginException -> str(R.string.qr_sign_in_failed_check_both_connections)
    else -> error.message ?: str(R.string.qr_sign_in_failed)
}

/** The bytes in a scanned code. They aren't text: what the scanner makes of them as text has some of them changed. */
internal fun scannedBytes(result: Intent?, contents: String): ByteArray {
    val segments = generateSequence(0) { it + 1 }.map { result?.getByteArrayExtra("SCAN_RESULT_BYTE_SEGMENTS_$it") }.takeWhile { it != null }.filterNotNull().toList()
    return if (segments.isNotEmpty()) segments.reduce(ByteArray::plus) else contents.toByteArray(Charsets.ISO_8859_1)
}

/** [data] as a QR code. One byte is one character here, which is also what a code without a named character set means. */
internal fun qrMatrix(data: ByteArray): BitMatrix = QRCodeWriter().encode(
    String(data, Charsets.ISO_8859_1), BarcodeFormat.QR_CODE, 0, 0,
    mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0),
)

/** Black on white in every theme: not every scanner reads it the other way round. */
@Composable
internal fun QrCode(data: ByteArray, modifier: Modifier = Modifier) {
    val matrix = remember(data) { qrMatrix(data) }
    Box(modifier.clip(RoundedCornerShape(24.dp)).background(Color.White)) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(1f).semantics { contentDescription = str(R.string.qr_code_for_your_other_device) }) {
            // The empty edge, four modules wide, belongs to the code. Whole pixels leave no hairlines between modules.
            val module = floor(size.minDimension / (matrix.width + 8))
            val edge = ceil((size.minDimension - module * matrix.width) / 2)
            for (y in 0 until matrix.height) for (x in 0 until matrix.width) if (matrix[x, y]) {
                drawRect(Color.Black, Offset(edge + x * module, edge + y * module), Size(module, module))
            }
        }
    }
}

internal const val LINK_CODE_TAG = "linkCode"

/**
 * Settings → Devices → Link a device. Whoever scans the code gets the account with all its keys, so [authenticate]
 * comes before every code, and a code goes away when Send is left.
 */
@Composable
internal fun LinkDevicePage(
    /** Signs the other device in; returns when that is done, and stops when cancelled. */
    link: suspend (onStep: (LinkStep) -> Unit) -> Unit,
    authenticate: suspend () -> Unlock,
    /** Whether the server can do this. */
    supported: suspend () -> Boolean,
    onBack: () -> Unit,
    onLinked: () -> Unit,
    openPage: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<LinkStep?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf("") }
    var possible by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) {
        possible = try {
            supported()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Starting says what is wrong.
            true
        }
    }
    fun stop() {
        job?.cancel()
        job = null
        step = null
    }
    fun start() {
        if (job?.isActive == true) return
        error = ""
        job = scope.launch {
            try {
                when (val answer = authenticate()) {
                    Unlock.Done -> Unit
                    Unlock.Cancelled -> return@launch
                    Unlock.NoScreenLock -> {
                        error = str(R.string.set_up_a_screen_lock_or_fingerprint)
                        return@launch
                    }
                    is Unlock.Failed -> {
                        error = answer.message
                        return@launch
                    }
                }
                step = LinkStep.Starting
                link { next -> scope.launch { if (job?.isActive == true) step = next } }
                step = LinkStep.Done
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                step = null
                error = linkFailure(failure)
            }
        }
    }
    val now = step
    // Left with a code on the screen: whoever picks the phone up has to prove who they are again.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (step is LinkStep.Starting || step is LinkStep.Code || step is LinkStep.EnterCode) stop() }
    if (now != null && now != LinkStep.Done) KeepOffPictures()
    val leave = { stop(); onBack() }
    BackHandler { if (now == LinkStep.Done) onLinked() else leave() }
    val cancel = SetupButton(str(R.string.cancel), onClick = leave)
    when (now) {
        null -> SetupPage(
            icon = Icons.Outlined.QrCode2,
            title = str(R.string.link_a_device),
            description = str(R.string.show_a_qr_code_and_scan_it),
            error = if (possible == false) str(R.string.your_server_cant_sign_devices_in_with) else error,
            primary = SetupButton(str(R.string.show_qr_code), enabled = possible == true) { start() },
            onBack = leave,
        ) {
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                Text(
                    str(R.string.only_for_a_device_you_have_in),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        LinkStep.Starting -> SetupPage(icon = Icons.Outlined.QrCode2, title = str(R.string.making_a_code), description = str(R.string.one_moment), busy = true, secondary = cancel)
        is LinkStep.Code -> SetupPage(
            icon = Icons.Outlined.QrCode2,
            title = str(R.string.scan_this_code),
            description = str(R.string.on_the_other_device_choose_to_sign),
            secondary = cancel,
        ) { QrCode(now.data, Modifier.align(Alignment.CenterHorizontally).widthIn(max = 320.dp)) }
        is LinkStep.EnterCode -> {
            var digits by remember(now) { mutableStateOf("") }
            var sent by remember(now) { mutableStateOf(false) }
            fun send() {
                if (sent || digits.length != 2) return
                sent = true
                scope.launch {
                    try {
                        now.send(digits.toInt())
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        stop()
                        error = str(R.string.the_code_couldnt_be_checked_start_again)
                    }
                }
            }
            SetupPage(
                icon = Icons.Outlined.Password,
                title = str(R.string.enter_the_code),
                description = str(R.string.type_the_two_digits_that_your_other),
                busy = sent,
                primary = SetupButton(str(R.string.continue_text), enabled = digits.length == 2 && !sent, onClick = ::send),
                secondary = cancel,
            ) {
                OutlinedTextField(
                    value = digits,
                    onValueChange = { typed -> digits = typed.filter { it in '0'..'9' }.take(2) },
                    label = { Text(str(R.string.two_digits)) },
                    singleLine = true,
                    enabled = !sent,
                    textStyle = MaterialTheme.typography.displaySmall.copy(textAlign = TextAlign.Center),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { send() }),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().testTag(LINK_CODE_TAG),
                )
            }
        }
        is LinkStep.Approve -> {
            val page = remember(now) { Uri.parse(now.url).takeIf { it.scheme == "https" && !it.host.isNullOrBlank() } }
            var told by remember(now) { mutableStateOf(false) }
            SetupPage(
                icon = Icons.Outlined.OpenInBrowser,
                title = str(R.string.approve_the_sign_in),
                description = if (page == null) str(R.string.the_other_device_sent_an_address_that)
                else str(R.string.your_server_asks_whether_to_let_the, page.host.orEmpty()),
                busy = told,
                primary = SetupButton(if (told) str(R.string.open_again) else str(R.string.open_page), enabled = page != null) {
                    AppLock.get(context).expectResult()
                    if (openPage != null) openPage(now.url) else CustomTabsIntent.Builder().build().launchUrl(context, page!!)
                    if (!told) {
                        told = true
                        scope.launch { runCatching { now.opened() } }
                    }
                },
                secondary = cancel,
            )
        }
        LinkStep.Sharing -> SetupPage(icon = Icons.Outlined.Devices, title = str(R.string.almost_there), description = str(R.string.sharing_the_keys_to_your_messages_with), busy = true)
        LinkStep.Done -> SetupPage(
            icon = Icons.Outlined.CheckCircle,
            title = str(R.string.device_linked),
            description = str(R.string.it_is_signed_in_and_verified_you),
            primary = SetupButton(str(R.string.done), onClick = onLinked),
        )
    }
}

/** No screenshots or recordings, and nothing in Recents, while this is on the screen. */
@Composable
private fun KeepOffPictures() {
    val activity = LocalContext.current.let { context -> generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<android.app.Activity>().firstOrNull() } ?: return
    DisposableEffect(activity) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { AppLock.get(activity).protect(activity) }
    }
}

/** Signing in with another device's code, from the scan to the first conversations. */
@Composable
internal fun QrSignInPage(step: QrSignInStep, onCancel: () -> Unit) {
    BackHandler(onBack = onCancel)
    val code = when (step) {
        is QrSignInStep.Digits -> step.code
        is QrSignInStep.Compare -> step.code
        QrSignInStep.Finishing -> null
    }
    SetupPage(
        icon = if (code == null) Icons.Outlined.Devices else Icons.Outlined.Password,
        title = when (step) {
            is QrSignInStep.Digits -> str(R.string.enter_this_code_on_the_other_device)
            is QrSignInStep.Compare -> str(R.string.approve_on_the_other_device)
            QrSignInStep.Finishing -> str(R.string.almost_there)
        },
        description = when (step) {
            is QrSignInStep.Digits -> str(R.string.it_proves_that_you_scanned_the_right)
            is QrSignInStep.Compare -> str(R.string.check_that_the_page_there_shows_this)
            QrSignInStep.Finishing -> str(R.string.getting_the_keys_to_your_messages_keep)
        },
        busy = true,
        secondary = SetupButton(str(R.string.cancel_sign_in), onClick = onCancel),
        content = if (code == null) null else {
            {
                Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(code, style = MaterialTheme.typography.displayLarge, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center)
                }
            }
        },
    )
}
