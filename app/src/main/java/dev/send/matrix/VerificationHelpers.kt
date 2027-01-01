package dev.send.matrix

import org.json.JSONObject

/**
 * Which of an account's other devices a request to verify this one reaches. The SDK asks only those that the account's
 * present identity has signed; after the identity was reset, an app that is still signed in may not be one of them.
 */
data class VerificationHelpers(val userId: String, val asked: List<String>, val notAsked: List<String>)

/** Reads them from a `/keys/query` response, with [names] by device ID where that has none. Only for telling the user: nothing is trusted for it. */
internal fun parseVerificationHelpers(response: JSONObject, userId: String, ownDeviceId: String, names: Map<String, String> = emptyMap()): VerificationHelpers {
    val signer = response.optJSONObject("self_signing_keys")?.optJSONObject(userId)?.optJSONObject("keys")?.keys()?.asSequence()?.firstOrNull()
    val devices = response.optJSONObject("device_keys")?.optJSONObject(userId)
    val asked = mutableListOf<String>()
    val notAsked = mutableListOf<String>()
    for (id in devices?.keys()?.asSequence().orEmpty()) {
        val device = devices?.optJSONObject(id) ?: continue
        // A dehydrated device only collects keys while the account is signed out; no one can answer there.
        if (id == ownDeviceId || device.optBoolean("dehydrated")) continue
        val name = device.optJSONObject("unsigned")?.optString("device_display_name")?.trim().orEmpty().ifEmpty { names[id] ?: str(R.string.unnamed_device) }
        val signed = signer != null && device.optJSONObject("signatures")?.optJSONObject(userId)?.has(signer) == true
        (if (signed) asked else notAsked) += name
    }
    return VerificationHelpers(userId, asked.countedNames(), notAsked.countedNames())
}

/**
 * Whether [parseVerificationHelpers] would leave a shown device unnamed without the device list:
 * some other device (not this one, not dehydrated, as there) carries no display name in its keys.
 * The device list is a second request asked only for those names, so it is fetched only then.
 */
internal fun verificationHelpersNeedNames(response: JSONObject, userId: String, ownDeviceId: String): Boolean {
    val devices = response.optJSONObject("device_keys")?.optJSONObject(userId) ?: return false
    return devices.keys().asSequence().any { id ->
        val device = devices.optJSONObject(id)
        device != null && id != ownDeviceId && !device.optBoolean("dehydrated") &&
            device.optJSONObject("unsigned")?.optString("device_display_name")?.trim().isNullOrEmpty()
    }
}

/** "Element X Android (2)" for two of the same name. */
private fun List<String>.countedNames() = groupingBy { it }.eachCount().map { (name, count) -> if (count > 1) "$name ($count)" else name }.sorted()
