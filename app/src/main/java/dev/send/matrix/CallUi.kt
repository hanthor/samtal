package dev.send.matrix

import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.send.matrix.calls.CallActivity
import dev.send.matrix.calls.callTimer
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.accountLabel
import io.element.android.call.api.ElementCallSnapshot
import kotlinx.coroutines.delay

private val AnswerGreen = Color(0xFF1E8E3E)
/** Dark enough for white text. */
private val ReturnGreen = Color(0xFF146C2E)
private val DeclineRed = Color(0xFFD93025)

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

/** Messages-style incoming call: caller's avatar and name, red Decline and green Answer circles. */
@Composable
internal fun IncomingCallScreen(
    callerName: String,
    roomName: String?,
    video: Boolean,
    onAnswer: () -> Unit,
    onDecline: () -> Unit,
    /** For a video call: to be seen or not is the answering one's choice. */
    onAnswerWithoutVideo: () -> Unit = {},
    /** Which account is called, where there are several. */
    account: String? = null,
    callerAvatarUrl: String? = null,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(72.dp))
            Text(
                text = if (video) str(R.string.incoming_video_call) else str(R.string.incoming_voice_call),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(40.dp))
            Avatar(name = callerName, size = 120.dp, url = callerAvatarUrl)
            Spacer(Modifier.height(24.dp))
            Text(
                text = callerName,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            if (roomName != null && roomName.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(roomName, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (account != null) {
                Spacer(Modifier.height(4.dp))
                Text(str(R.string.to, account), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.weight(1f))
            if (video) {
                FilledTonalButton(onClick = onAnswerWithoutVideo, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Filled.VideocamOff, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(str(R.string.answer_without_video))
                }
                Spacer(Modifier.height(40.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 64.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                CallActionCircle(icon = Icons.Filled.CallEnd, label = str(R.string.decline), color = DeclineRed, onClick = onDecline)
                CallActionCircle(icon = if (video) Icons.Filled.Videocam else Icons.Filled.Call, label = str(R.string.answer), color = AnswerGreen, onClick = onAnswer)
            }
        }
    }
}

@Composable
private fun CallActionCircle(icon: ImageVector, label: String, color: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(72.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = color, contentColor = Color.White),
        ) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * A call in the conversation, as Messages shows calls: a centred system row with the call's icon, what
 * happened ("Missed voice call", "Voice call · 2:31", "Call declined") and the time, plus Join for a running
 * call and Call back for a missed one in a 1:1 conversation.
 */
@Composable
internal fun CallEventRow(
    call: CallEvent,
    timestampMillis: Long,
    onJoin: (() -> Unit)?,
    onCallBack: (() -> Unit)?,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val icon = when {
        call.ongoing -> if (call.video) Icons.Filled.Videocam else Icons.Filled.Call
        call.declined -> Icons.Filled.CallEnd
        call.missed -> Icons.AutoMirrored.Filled.CallMissed
        call.outgoing -> Icons.AutoMirrored.Filled.CallMade
        else -> Icons.AutoMirrored.Filled.CallReceived
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = if (call.missed) colors.error else colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(call.label, style = MaterialTheme.typography.labelLarge, color = if (call.missed) colors.error else colors.onSurfaceVariant)
        }
        Text(
            DateUtils.formatDateTime(context, timestampMillis, DateUtils.FORMAT_SHOW_TIME),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
        )
        val action = when {
            call.ongoing && !call.joined && onJoin != null -> str(R.string.join) to onJoin
            call.missed && onCallBack != null -> str(R.string.call_back) to onCallBack
            else -> null
        }
        if (action != null) TextButton(onClick = action.second) { Text(action.first) }
    }
}

/** A MatrixRTC call running in a conversation this device isn't in. */
data class RoomCallBanner(val participantCount: Int, val video: Boolean)

/** "Call in progress" strip above a conversation's messages with Join (`activeRoomCallParticipants`). */
@Composable
internal fun RoomCallBannerRow(banner: RoomCallBanner, onJoin: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (banner.video) Icons.Filled.Videocam else Icons.Filled.Call, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (banner.video) str(R.string.video_call_in_progress) else str(R.string.voice_call_in_progress), style = MaterialTheme.typography.titleSmall)
                val people = banner.participantCount
                Text(plural(R.plurals.people, people), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = onJoin) { Text(str(R.string.join), fontWeight = FontWeight.SemiBold) }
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

@Composable
internal fun ReturnToCallBar(name: String, voice: Boolean, connectedAt: Long?, onReturn: () -> Unit) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(connectedAt) {
        while (connectedAt != null) {
            now = SystemClock.elapsedRealtime()
            delay(1_000 - (now - connectedAt).mod(1_000L))
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(ReturnGreen)
            .clickable(onClickLabel = str(R.string.return_to_call), role = Role.Button, onClick = onReturn)
            .statusBarsPadding()
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (voice) Icons.Filled.Call else Icons.Filled.Videocam, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(name, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(
            if (connectedAt != null) callTimer(now - connectedAt) else str(R.string.connecting),
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
        )
    }
}
