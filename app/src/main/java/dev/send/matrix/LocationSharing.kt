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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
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
private fun MapSketch(modifier: Modifier = Modifier, pin: Boolean = true) {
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
        if (pin) Icon(Icons.Filled.LocationOn, contentDescription = null, tint = colors.error, modifier = Modifier.padding(bottom = 20.dp).size(40.dp))
    }
}

/** A shared location in the timeline: a small map card that opens the maps app. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LocationBubble(
    location: SharedLocation?,
    isFromMe: Boolean,
    shape: Shape,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    live: LiveLocationMessage? = null,
    /** Ends this account's running live location; null leaves the button out. */
    onStop: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    Surface(
        shape = shape,
        color = if (isFromMe) colors.primaryContainer else colors.surfaceContainer,
        contentColor = if (isFromMe) colors.onPrimaryContainer else colors.onSurface,
        modifier = modifier.width(240.dp).clip(shape).combinedClickable(
            onClickLabel = if (location != null) "Open in Maps" else null,
            onClick = { if (location != null) openLocation(context, location) },
            onLongClickLabel = "Select message",
            onLongClick = onLongPress,
        ),
    ) {
        Column {
            MapSketch(Modifier.fillMaxWidth().height(132.dp), pin = location != null)
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                if (live == null) {
                    Text("Location", style = MaterialTheme.typography.bodyLarge)
                    if (location != null) Text(location.label(), style = MaterialTheme.typography.bodySmall)
                } else {
                    val now by rememberNow(live.endsMillis)
                    val active = live.active(now)
                    Text(if (active) "Live location" else "Live location ended", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        when {
                            active && location == null -> "Waiting for the first place…"
                            active -> "Until ${clockTime(live.endsMillis)}"
                            else -> location?.label() ?: "No place was shared"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (onStop != null && live != null) {
                val now by rememberNow(live.endsMillis)
                if (live.active(now)) TextButton(onClick = onStop, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)) { Text("Stop sharing") }
            }
        }
    }
}

internal fun clockTime(millis: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(millis))

/** The time, looked at again every half minute until [untilMillis] has passed. */
@Composable
internal fun rememberNow(untilMillis: Long): State<Long> = produceState(System.currentTimeMillis(), untilMillis) {
    while (value < untilMillis) {
        delay((untilMillis - value).coerceIn(1, 30_000))
        value = System.currentTimeMillis()
    }
}

/** Over the messages while someone here shares their live location: who, until when, and the way to it or to stop. */
@Composable
internal fun LiveLocationBanner(live: LiveLocationActions, modifier: Modifier = Modifier) {
    val now by rememberNow(live.shares.maxOfOrNull { it.endsMillis } ?: 0)
    val running = live.shares.filter { it.endsMillis > now }
    val own = running.firstOrNull { it.own }
    val others = running.filterNot { it.own }
    var listing by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Column(modifier) {
        if (own != null) LiveLocationRow("You're sharing your live location", "Until ${clockTime(own.endsMillis)}", "Stop", live.onStop)
        if (others.isNotEmpty()) {
            val single = others.singleOrNull()
            LiveLocationRow(
                title = if (single != null) "${single.name} is sharing their live location" else "${others.size} people are sharing their live location",
                detail = if (single != null) sharedSummary(single, now) else others.joinToString { it.name },
                action = if (single != null && single.location == null) null else "View",
                onAction = { if (single != null) single.location?.let { openLocation(context, it) } else listing = true },
            )
        }
    }
    if (listing && others.isNotEmpty()) LiveLocationSheet(others, now, onOpen = { openLocation(context, it) }, onDismiss = { listing = false })
}

internal fun sharedSummary(share: LiveShare, nowMillis: Long): String {
    val updated = share.updatedMillis ?: return "Waiting for the first place…"
    val minutes = ((nowMillis - updated) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> "Updated just now"
        minutes < 60 -> "Updated $minutes min ago"
        else -> "Updated ${minutes / 60} h ago"
    } + " · Until ${clockTime(share.endsMillis)}"
}

@Composable
private fun LiveLocationRow(title: String, detail: String, action: String?, onAction: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(Modifier.heightIn(min = 60.dp).padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.LocationOn, contentDescription = null, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (action != null) TextButton(onClick = onAction) { Text(action, fontWeight = FontWeight.SemiBold) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LiveLocationSheet(shares: List<LiveShare>, now: Long, onOpen: (SharedLocation) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Live locations", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            shares.forEach { share ->
                val place = share.location
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = place != null, onClickLabel = "Open in Maps") { if (place != null) onOpen(place) }
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Avatar(name = share.name, size = 40.dp)
                    Column(Modifier.weight(1f)) {
                        Text(share.name, style = MaterialTheme.typography.bodyLarge)
                        Text(sharedSummary(share, now), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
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
internal fun ShareLocationSheet(
    find: suspend () -> SharedLocation,
    onSend: (SharedLocation) -> Unit,
    onDismiss: () -> Unit,
    onShareLive: ((SharedLocation, Duration) -> Unit)? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        ShareLocationContent(find, onSend, onDismiss, onShareLive)
    }
}

@Composable
internal fun ShareLocationContent(
    find: suspend () -> SharedLocation,
    onSend: (SharedLocation) -> Unit,
    onDismiss: () -> Unit,
    /** Shares the place live for a while; null offers only sending it once. */
    onShareLive: ((SharedLocation, Duration) -> Unit)? = null,
) {
    var liveFor by rememberSaveable { mutableStateOf<LiveDuration?>(null) }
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
        if (onShareLive != null) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = liveFor == null, onClick = { liveFor = null }, label = { Text("Just once") })
                LiveDuration.entries.forEach { choice ->
                    FilterChip(selected = liveFor == choice, onClick = { liveFor = choice }, label = { Text(choice.label) })
                }
            }
            Text(
                liveFor?.let { "Everyone here can follow where you are for ${it.label}, also while Send is closed. You can stop at any time." }
                    ?: "Sends where you are now. Pick a time to share your live location instead.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onDismiss) { Text("Cancel") }
            Button(
                onClick = {
                    (search as? LocationSearch.Found)?.let { found ->
                        val live = liveFor
                        if (live != null && onShareLive != null) onShareLive(found.location, live.duration) else onSend(found.location)
                    }
                },
                enabled = search is LocationSearch.Found,
                modifier = Modifier.padding(start = 8.dp),
            ) { Text(if (liveFor != null) "Share live" else "Send") }
        }
    }
}
