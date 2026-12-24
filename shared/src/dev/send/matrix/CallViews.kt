package dev.send.matrix

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.send.matrix.calls.callTimer
import kotlinx.coroutines.delay

/** Dark enough for white text. */
private val ReturnGreen = Color(0xFF146C2E)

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
            clockTime(timestampMillis),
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

@Composable
internal fun ReturnToCallBar(name: String, voice: Boolean, connectedAt: Long?, onReturn: () -> Unit) {
    var now by remember { mutableLongStateOf(sinceBoot()) }
    LaunchedEffect(connectedAt) {
        while (connectedAt != null) {
            now = sinceBoot()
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
