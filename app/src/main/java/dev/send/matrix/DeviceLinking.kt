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
        "That code didn't match, so nothing was shared. Check that your own device scanned the QR code, then start again."
    is HumanQrGrantLoginException.Expired, is HumanQrGrantLoginException.NotFound -> "The QR code ran out. Show a new one."
    is HumanQrGrantLoginException.Cancelled -> "It was cancelled on the other device."
    is HumanQrGrantLoginException.MissingSecretsBackup -> "Verify this device first: only then does it have the keys to share."
    is HumanQrGrantLoginException.OtherDeviceAlreadySignedIn -> "The other device is signed in already."
    is HumanQrGrantLoginException.UnsupportedProtocol, is HumanQrGrantLoginException.UnsupportedQrCodeType ->
        "The other app or your server can't do this yet. Sign in there another way."
    is HumanQrGrantLoginException.DeviceNotFound -> "The other device didn't finish signing in. Try again."
    else -> "The other device couldn't be signed in. Check both connections and try again."
}

/** The same for this device, when it scanned the code. */
internal fun qrSignInFailure(error: Throwable): String = when (error) {
    is HumanQrLoginException.OtherDeviceNotSignedIn -> "That device isn't signed in. Show the code on one that is."
    is HumanQrLoginException.Expired, is HumanQrLoginException.NotFound -> "That code ran out. Show a new one on the other device."
    is HumanQrLoginException.Cancelled, is HumanQrLoginException.Declined -> "It was cancelled on the other device."
    is HumanQrLoginException.ConnectionInsecure -> "The codes didn't match. Start again on the other device."
    is HumanQrLoginException.UnsupportedQrCodeType, is HumanQrLoginException.LinkingNotSupported ->
        "The other app or your server can't do this yet. Sign in another way."
    is HumanQrLoginException -> "QR sign-in failed. Check both connections and try again."
    else -> error.message ?: "QR sign-in failed."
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
        Canvas(Modifier.fillMaxWidth().aspectRatio(1f).semantics { contentDescription = "QR code for your other device" }) {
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
                        error = "Set up a screen lock or fingerprint on this phone first. Without one, anyone holding it could take over your account."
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
    val cancel = SetupButton("Cancel", onClick = leave)
    when (now) {
        null -> SetupPage(
            icon = Icons.Outlined.QrCode2,
            title = "Link a device",
            description = "Show a QR code and scan it with Samtal or another Matrix app on your other device. It is signed in and verified in one go, and can read your messages.",
            error = if (possible == false) "Your server can't sign devices in with a QR code. Sign in on the other device another way, then use your recovery key." else error,
            primary = SetupButton("Show QR code", enabled = possible == true) { start() },
            onBack = leave,
        ) {
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                Text(
                    "Only for a device you have in your hands. Whoever scans the code gets your whole account, so never show it because someone in a chat or on the phone asks you to.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        LinkStep.Starting -> SetupPage(icon = Icons.Outlined.QrCode2, title = "Making a code", description = "One moment…", busy = true, secondary = cancel)
        is LinkStep.Code -> SetupPage(
            icon = Icons.Outlined.QrCode2,
            title = "Scan this code",
            description = "On the other device, choose to sign in with a QR code and point its camera here.",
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
                        error = "The code couldn't be checked. Start again."
                    }
                }
            }
            SetupPage(
                icon = Icons.Outlined.Password,
                title = "Enter the code",
                description = "Type the two digits that your other device shows. They prove that it, and no one else, scanned the QR code.",
                busy = sent,
                primary = SetupButton("Continue", enabled = digits.length == 2 && !sent, onClick = ::send),
                secondary = cancel,
            ) {
                OutlinedTextField(
                    value = digits,
                    onValueChange = { typed -> digits = typed.filter { it in '0'..'9' }.take(2) },
                    label = { Text("Two digits") },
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
                title = "Approve the sign-in",
                description = if (page == null) "The other device sent an address that can't be opened safely. Cancel and start again."
                else "Your server asks whether to let the new device in, on ${page.host}. Check that the code there is the one on the other device.",
                busy = told,
                primary = SetupButton(if (told) "Open again" else "Open page", enabled = page != null) {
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
        LinkStep.Sharing -> SetupPage(icon = Icons.Outlined.Devices, title = "Almost there", description = "Sharing the keys to your messages with the new device. Keep both open.", busy = true)
        LinkStep.Done -> SetupPage(
            icon = Icons.Outlined.CheckCircle,
            title = "Device linked",
            description = "It is signed in and verified. You can sign it out again under Devices.",
            primary = SetupButton("Done", onClick = onLinked),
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
            is QrSignInStep.Digits -> "Enter this code on the other device"
            is QrSignInStep.Compare -> "Approve on the other device"
            QrSignInStep.Finishing -> "Almost there"
        },
        description = when (step) {
            is QrSignInStep.Digits -> "It proves that you scanned the right QR code."
            is QrSignInStep.Compare -> "Check that the page there shows this code, then approve."
            QrSignInStep.Finishing -> "Getting the keys to your messages. Keep both devices open."
        },
        busy = true,
        secondary = SetupButton("Cancel sign-in", onClick = onCancel),
        content = if (code == null) null else {
            {
                Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(code, style = MaterialTheme.typography.displayLarge, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center)
                }
            }
        },
    )
}
