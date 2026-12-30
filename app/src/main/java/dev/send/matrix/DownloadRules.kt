package dev.send.matrix

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** What the phone's connection costs: metered (mobile data, or a Wi-Fi marked so), and on someone else's network. */
internal data class NetworkCost(val metered: Boolean = false, val roaming: Boolean = false)

/** Whether a conversation's photos and videos are fetched unasked. Roaming has its own switch, whatever else holds. */
internal fun mayAutoDownload(cost: NetworkCost, onMobile: Boolean, roaming: Boolean): Boolean = when {
    cost.roaming -> roaming
    cost.metered -> onMobile
    else -> true
}

private fun costOf(capabilities: NetworkCapabilities?): NetworkCost = if (capabilities == null) NetworkCost() else NetworkCost(
    metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
    roaming = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING),
)

private fun networkCost(context: Context): NetworkCost {
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return NetworkCost()
    return costOf(connectivity.getNetworkCapabilities(connectivity.activeNetwork))
}

/** [networkCost], following the connection as it changes. */
@Composable
private fun rememberNetworkCost(): NetworkCost {
    val context = LocalContext.current.applicationContext
    val cost by produceState(remember { networkCost(context) }, context) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return@produceState
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                value = costOf(capabilities)
            }
        }
        // Android allows an app only so many of these; without one the cost is as it was when the screen opened.
        val watching = runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess
        awaitDispose { if (watching) connectivity.unregisterNetworkCallback(callback) }
    }
    return cost
}

/** Whether a photo or video on screen may be fetched now. The connection is only watched while a switch is off. */
@Composable
internal fun rememberAutoDownload(): Boolean {
    val context = LocalContext.current
    val settings = remember { SendSettings.get(context) }
    val onMobile by settings.downloadOnMobile.collectAsState()
    val roaming by settings.downloadRoaming.collectAsState()
    return if (onMobile && roaming) true else mayAutoDownload(rememberNetworkCost(), onMobile, roaming)
}

/** Settings → Automatic previews → Only on Wi-Fi: whether previews may be fetched now. */
internal fun previewsMayDownload(context: Context): Boolean =
    !SendSettings.get(context).previewsWifiOnly.value || !networkCost(context).metered

/** [previewsMayDownload], following the connection. */
@Composable
internal fun rememberPreviewsMayDownload(): Boolean {
    val context = LocalContext.current
    val wifiOnly by remember { SendSettings.get(context) }.previewsWifiOnly.collectAsState()
    return !wifiOnly || !rememberNetworkCost().metered
}
