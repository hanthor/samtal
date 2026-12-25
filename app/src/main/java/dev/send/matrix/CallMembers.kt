package dev.send.matrix

import org.json.JSONException
import org.json.JSONObject

internal val CALL_MEMBER_EVENT_TYPES = setOf("org.matrix.msc3401.call.member", "m.call.member")

/** Reads a call-member state event's JSON; null when it isn't one. */
internal fun callMemberChange(eventJson: String): CallMemberChange? = try {
    val event = JSONObject(eventJson)
    if (event.optString("type") !in CALL_MEMBER_EVENT_TYPES) {
        null
    } else {
        val content = event.optJSONObject("content")
        // Element Call's per-device state is `{}` once the device left; the older per-user form lists memberships.
        val joined = content != null && content.length() > 0 && (content.optJSONArray("memberships")?.length() ?: 1) > 0
        CallMemberChange(
            timestampMillis = event.optLong("origin_server_ts"),
            stateKey = event.optString("state_key"),
            userId = event.optString("sender"),
            joined = joined,
        )
    }
} catch (_: JSONException) {
    null
}
