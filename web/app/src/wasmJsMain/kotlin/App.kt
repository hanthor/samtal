package dev.send.matrix

import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
                        list = { ConversationList(account, onOpen = { scope.launch { account.open(it) } }, onSignOut = { scope.launch { account.signOut() } }) },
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
private fun ConversationList(account: Account, onOpen: (String) -> Unit, onSignOut: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val rooms = account.rooms
    // The SDK can hand out a new message before it moves its conversation up.
    val shown = remember(rooms) { inOrder(rooms.orEmpty().filter { !it.archived }) }
    Scaffold(
        containerColor = colors.surfaceContainer,
        topBar = {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(str(R.string.chats), style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp), color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                Box {
                    val user = account.session?.userId().orEmpty()
                    IconButton(onClick = { menu = true }) { Avatar(user.removePrefix("@"), 32.dp) }
                    SendDropdownMenu(menu, onDismissRequest = { menu = false }) {
                        Text(user, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                        SendMenuItem(str(R.string.sign_out)) { menu = false; onSignOut() }
                    }
                }
            }
        },
    ) { padding ->
        ContentSheet(padding) {
            if (rooms == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingShapes() }
            else LazyColumn(Modifier.fillMaxSize(), state = rememberTopAnchoredListState(shown.firstOrNull()?.id to account.needsRecoveryKey), contentPadding = sheetContentPadding(padding)) {
                if (account.needsRecoveryKey) item(key = "recovery") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(20.dp)).clickable { account.unlocking = true }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Key, contentDescription = null, tint = colors.primary)
                        Column(Modifier.padding(start = 16.dp)) {
                            Text(str(R.string.verify_this_device), style = MaterialTheme.typography.titleSmall)
                            Text(str(R.string.unlocks_your_earlier_encrypted_messages_you_can), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                }
                if (shown.isEmpty()) item(key = "empty") { Text(str(R.string.no_conversations_yet), color = colors.onSurfaceVariant, modifier = Modifier.padding(24.dp)) }
                items(shown, key = { it.id }) { room ->
                    ConversationRow(room, muted = false, open = room.id == account.openId, onClick = { onOpen(room.id) })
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

/**
 * Pinned conversations first, then the newest. One whose time isn't known yet, as while signing in, stays above the
 * one the SDK put it above.
 */
internal fun inOrder(rooms: List<MatrixRoom>): List<MatrixRoom> {
    var below = 0L
    val times = rooms.asReversed().associate { room -> room.id to (room.lastTimestampMillis ?: below).also { below = it } }
    return rooms.sortedWith(compareByDescending(MatrixRoom::pinned).thenByDescending { times.getValue(it.id) })
}
