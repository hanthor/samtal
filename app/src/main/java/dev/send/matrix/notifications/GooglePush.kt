package dev.send.matrix.notifications

import android.content.Context
import dev.send.matrix.BuildConfig
import org.json.JSONObject
import org.unifiedpush.android.connector.data.PublicKeySet

/** Send's own push gateway (push-gateway/) and the public key it signs its pushes with. */
internal data class PushGateway(val url: String, val vapid: String)

/**
 * Push through Google Play services, for phones without another UnifiedPush distributor. To UnifiedPush it is a
 * distributor inside Send, so its "package" is Send's own. Google's Web Push server only takes encrypted messages
 * signed with the key an endpoint was registered with, which homeservers can't send; [gateway] does both. Google sees
 * neither IDs nor content.
 */
internal object GooglePush {
    /** Null in builds without a gateway, which don't offer it. */
    var gateway: PushGateway? = BuildConfig.PUSH_GATEWAY.takeIf { it.isNotEmpty() }?.let { PushGateway(it, BuildConfig.PUSH_VAPID) }

    private const val ENDPOINTS = "https://fcm.googleapis.com/"

    fun isOwn(context: Context, distributor: String?): Boolean = distributor == context.packageName

    fun handles(endpoint: String): Boolean = endpoint.startsWith(ENDPOINTS)

    /** What the gateway needs to encrypt for this phone; the homeserver passes it on with each push. */
    fun payload(keys: PublicKeySet): String = JSONObject().put("p256dh", keys.pubKey).put("auth", keys.auth).toString()
}

/**
 * The distributor to use when none was chosen: the only one that is installed, else Google Play services. With several
 * installed, or after choosing background sync, that is for the person to say.
 */
internal fun automaticDistributor(available: List<String>, own: String, backgroundChosen: Boolean): String? {
    if (backgroundChosen) return null
    val installed = available - own
    return if (installed.isEmpty()) own.takeIf { it in available } else installed.singleOrNull()
}
