package dev.send.matrix

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.CancellationSignal
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** A place shared in a message (`m.location`, MSC3488). */
data class SharedLocation(val latitude: Double, val longitude: Double, val accuracyMeters: Double? = null) {
    val geoUri: String
        get() = String.format(Locale.ROOT, "geo:%.6f,%.6f", latitude, longitude) + (accuracyMeters?.let { ";u=${it.roundToInt()}" } ?: "")

    /** "48.85837° N, 2.29448° E" */
    fun label(): String = String.format(
        Locale.ROOT, "%.5f° %s, %.5f° %s", abs(latitude), if (latitude < 0) "S" else "N", abs(longitude), if (longitude < 0) "W" else "E",
    )
}

/** Reads an RFC 5870 `geo:` URI; null when it isn't one or isn't a place on Earth. */
internal fun parseGeoUri(uri: String): SharedLocation? {
    if (!uri.startsWith("geo:", ignoreCase = true)) return null
    val parts = uri.substring(4).substringBefore('?').split(';')
    val numbers = parts.first().split(',').map { it.trim().toDoubleOrNull() ?: return null }
    if (numbers.size !in 2..3) return null
    val (latitude, longitude) = numbers
    if (!(latitude in -90.0..90.0 && longitude in -180.0..180.0)) return null
    val accuracy = parts.drop(1).firstOrNull { it.startsWith("u=", ignoreCase = true) }?.substring(2)?.toDoubleOrNull()
    return SharedLocation(latitude, longitude, accuracy?.takeIf { it.isFinite() && it >= 0 })
}

internal val LOCATION_PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

/** One fix from the device's location providers; throws with a message to show when there is none. */
@SuppressLint("MissingPermission") // Only called once the user granted it.
internal suspend fun currentLocation(context: Context): SharedLocation {
    val manager = context.getSystemService(LocationManager::class.java) ?: error("This device has no location service.")
    check(manager.isLocationEnabled) { "Turn on Location in your device's settings, then try again." }
    val providers = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        .filter { it in manager.allProviders && manager.isProviderEnabled(it) }
    for (provider in providers) {
        val fix = try {
            withTimeoutOrNull(20_000) {
                suspendCancellableCoroutine<Location?> { waiting ->
                    val cancel = CancellationSignal()
                    waiting.invokeOnCancellation { cancel.cancel() }
                    manager.getCurrentLocation(provider, cancel, context.mainExecutor) { if (waiting.isActive) waiting.resume(it) }
                }
            }
        } catch (denied: SecurityException) {
            // "Approximate" only: GPS is off limits, another provider may do.
            null
        }
        if (fix != null) return SharedLocation(fix.latitude, fix.longitude, fix.accuracy.toDouble().takeIf { fix.hasAccuracy() })
    }
    error("Your location couldn't be found. Try again outdoors or near a window.")
}

/** Opens the place in the maps app. */
internal fun openLocation(context: Context, location: SharedLocation) {
    val point = String.format(Locale.ROOT, "%.6f,%.6f", location.latitude, location.longitude)
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$point?q=$point")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No maps app is available.", Toast.LENGTH_LONG).show()
    }
}

/** A drawn stand-in for a map (streets, blocks and a pin): Send asks no map service about shared places. */
@Composable
private fun MapSketch(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val land = colors.surfaceContainerHighest
    val street = colors.surface
    val water = colors.secondaryContainer
    Box(
        modifier.background(land).drawBehind {
            fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, color: Color) =
                drawLine(color, Offset(size.width * x1, size.height * y1), Offset(size.width * x2, size.height * y2), width.dp.toPx())
            line(-.1f, .95f, 1.1f, .72f, 26f, water)
            line(-.1f, .30f, 1.1f, .12f, 8f, street)
            line(-.1f, .62f, 1.1f, .44f, 5f, street)
            line(.18f, -.1f, .30f, 1.1f, 5f, street)
            line(.52f, -.1f, .64f, 1.1f, 8f, street)
            line(.84f, -.1f, .92f, 1.1f, 4f, street)
        },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.LocationOn, contentDescription = null, tint = colors.error, modifier = Modifier.padding(bottom = 20.dp).size(40.dp))
    }
}

/** A shared location in the timeline: a small map card that opens the maps app. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LocationBubble(location: SharedLocation, isFromMe: Boolean, shape: Shape, onLongPress: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    Surface(
        shape = shape,
        color = if (isFromMe) colors.primaryContainer else colors.surfaceContainer,
        contentColor = if (isFromMe) colors.onPrimaryContainer else colors.onSurface,
        modifier = modifier.width(240.dp).clip(shape).combinedClickable(
            onClickLabel = "Open in Maps",
            onClick = { openLocation(context, location) },
            onLongClickLabel = "Select message",
            onLongClick = onLongPress,
        ),
    ) {
        Column {
            MapSketch(Modifier.fillMaxWidth().height(132.dp))
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text("Location", style = MaterialTheme.typography.bodyLarge)
                Text(location.label(), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private sealed interface LocationSearch {
    data object Looking : LocationSearch
    data class Found(val location: SharedLocation) : LocationSearch
    data class Failed(val reason: String) : LocationSearch
}

internal const val LOCATION_SHEET_TAG = "locationSheet"

/** + → Location: finds where this device is and sends it once the user says so. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShareLocationSheet(find: suspend () -> SharedLocation, onSend: (SharedLocation) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        ShareLocationContent(find, onSend, onDismiss)
    }
}

@Composable
internal fun ShareLocationContent(find: suspend () -> SharedLocation, onSend: (SharedLocation) -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val search by produceState<LocationSearch>(LocationSearch.Looking) {
        value = try {
            LocationSearch.Found(find())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            LocationSearch.Failed(failure.message ?: "Your location couldn't be found.")
        }
    }
    Column(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 16.dp).testTag(LOCATION_SHEET_TAG),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Send your location", style = MaterialTheme.typography.titleLarge)
        MapSketch(Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(20.dp)))
        when (val state = search) {
            LocationSearch.Looking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text("Finding your location…", color = colors.onSurfaceVariant)
            }
            is LocationSearch.Found -> Column {
                Text(state.location.label(), style = MaterialTheme.typography.bodyLarge)
                state.location.accuracyMeters?.let {
                    Text("Accurate to about ${it.roundToInt().coerceAtLeast(1)} m", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
            is LocationSearch.Failed -> Text(state.reason, color = colors.error)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onDismiss) { Text("Cancel") }
            Button(
                onClick = { (search as? LocationSearch.Found)?.let { onSend(it.location) } },
                enabled = search is LocationSearch.Found,
                modifier = Modifier.padding(start = 8.dp),
            ) { Text("Send") }
        }
    }
}
