package dev.send.matrix

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.send.matrix.calls.CallActivity
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.accountLabel
import io.element.android.call.api.ElementCallSnapshot
import kotlinx.coroutines.delay

/**
 * The ringing screen the "Calls" notification opens full screen (over the lock screen too). It closes itself
 * once the ring stops for any reason; Answer hands over to [MainActivity], which joins the call.
 */
class IncomingCallActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val call = IncomingCalls.callFrom(intent)
        if (call == null) {
            finish()
            return
        }
        val account = AccountContext(this, intent.getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID) ?: FIRST_ACCOUNT)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        enableEdgeToEdge()
        setContent {
            SendTheme {
                val ended by IncomingCalls.ended.collectAsState()
                LaunchedEffect(ended) { if (account.accountKey(call.eventId) in ended) finish() }
                LaunchedEffect(call.expiresAtMillis) {
                    delay(call.expiresAtMillis - System.currentTimeMillis())
                    finish()
                }
                fun answer(video: Boolean) {
                    // Over the lock screen, or with the app or the conversation locked, the call opens by itself; otherwise with its conversation behind it.
                    val locked = getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked || AppLock.rules(account).answersAlone(call.roomId)
                    startActivity(if (locked) CallActivity.answerIntent(account, call.roomId, video) else IncomingCalls.answerIntent(account, call, video))
                    finish()
                }
                // The ring may be all that runs in this process: the session is restored before the picture is asked for.
                val repository = remember { MatrixRepository.get(account) }
                val pictures: AvatarLoader = remember { { url, size -> if (repository.restore()) repository.avatarBitmap(url, size) else null } }
                CompositionLocalProvider(LocalAvatarLoader provides pictures) { IncomingCallScreen(
                    callerName = call.callerName,
                    callerAvatarUrl = call.callerAvatarUrl,
                    roomName = call.roomName.takeIf { it != call.callerName },
                    video = call.video,
                    account = account.accountLabel(),
                    onAnswer = { answer(call.video) },
                    onAnswerWithoutVideo = { answer(video = false) },
                    onDecline = {
                        IncomingCalls.decline(account, call.roomId, call.eventId)
                        finish()
                    },
                ) }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // A newer ring replaces this one.
        if (IncomingCalls.callFrom(intent) != null) {
            setIntent(intent)
            recreate()
        }
    }
}

/**
 * [content] with the green "return to call" bar on top while a call runs on this device, as the phone app shows over
 * other apps: whose call it is, how long it has been on, and the way back.
 */
@Composable
internal fun ReturnToCallHost(call: ElementCallSnapshot?, onReturn: () -> Unit, content: @Composable (Modifier) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        var last by remember { mutableStateOf<ElementCallSnapshot?>(null) }
        LaunchedEffect(call) { if (call != null) last = call }
        val shown = call ?: last
        AnimatedVisibility(visible = call != null, enter = expandVertically(SendMotion.spatialDefault()), exit = shrinkVertically(SendMotion.spatialDefault())) {
            if (shown != null) ReturnToCallBar(shown.roomName.orEmpty().ifBlank { str(R.string.call) }, !shown.video, shown.connectedAtElapsedMs, onReturn)
        }
        // The bar has taken the status bar's place.
        content(Modifier.weight(1f).then(if (call != null) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier))
    }
}
