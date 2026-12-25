package dev.send.matrix.calls

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.matrix.rtc.FfiEventIn

/**
 * Takes back what a lost leave left behind (the app killed while hanging up, on a homeserver without delayed events):
 * a membership of this device's in a call that no longer runs here. While it stands the call counts as going on, and
 * dialling joins it without ringing anyone. Other people's memberships, and those of this account's other devices,
 * which may well be in the call, are left alone.
 *
 * Returns once [states], the room's call member state, shows them gone.
 */
internal suspend fun clearStaleMembership(
    states: Flow<List<FfiEventIn>>,
    ownUserId: String,
    ownDeviceId: String,
    answering: Boolean,
    callRunningHere: Boolean,
    leave: suspend (stateKey: String) -> Unit,
) {
    // Joining what rings is no new call, and a running call's membership isn't stale.
    if (answering || callRunningHere) return
    fun stale(events: List<FfiEventIn>) = events.filter { it.sender == ownUserId && deviceId(it.contentJson) == ownDeviceId }.mapNotNull { it.stateKey }
    val left = stale(states.first())
    if (left.isEmpty()) return
    left.forEach { leave(it) }
    states.first { stale(it).isEmpty() }
}

/** The device a call membership is for; null once it has been left (`{}`). */
private fun deviceId(content: String): String? = runCatching { JSONObject(content).optString("device_id") }.getOrNull()?.takeUnless { it.isEmpty() }
