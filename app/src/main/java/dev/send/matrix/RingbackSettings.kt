package dev.send.matrix

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Whether calls placed here play what the other person chose. */
@Composable
internal fun TheirRingbacksRow() {
    val context = LocalContext.current
    val settings = remember { SendSettings.get(context) }
    val on by settings.theirRingbacks.collectAsState()
    SettingsSwitchRow(str(R.string.play_ringtones_others_chose), on, settings::setTheirRingbacks, str(R.string.while_their_phone_rings))
}

/** This account's ringback for those who call it: pick a clip, or go back to the usual one. */
@Composable
internal fun OwnRingbackRow() {
    val context = LocalContext.current
    val repository = remember { MatrixRepository.get(context) }
    val scope = rememberCoroutineScope()
    var own by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Without a session, or a server that has no such profile fields, it is the usual one.
        own = runCatching { repository.hasOwnRingback() }.getOrDefault(false)
    }
    fun change(to: Boolean, how: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                how()
                own = to
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("RingbackSettings", "The ringback could not be changed", failure)
                Toast.makeText(context, str(R.string.that_clip_cant_be_used), Toast.LENGTH_LONG).show()
            }
            busy = false
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) change(true) { repository.setOwnRingback(uri) }
    }
    SettingsRow(
        str(R.string.your_ringtone_for_callers),
        if (own) str(R.string.your_own_clip_is_public) else str(R.string.the_usual_ringtone),
        onClick = { if (!busy) { if (own) asking = true else pick.launch("audio/*") } },
    )
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(str(R.string.your_ringtone_for_callers)) },
            text = { Text(str(R.string.your_own_clip_is_public)) },
            confirmButton = { TextButton(onClick = { asking = false; pick.launch("audio/*") }) { Text(str(R.string.choose_a_clip)) } },
            dismissButton = { TextButton(onClick = { asking = false; change(false) { repository.removeOwnRingback() } }) { Text(str(R.string.use_the_usual_ringtone)) } },
        )
    }
}
