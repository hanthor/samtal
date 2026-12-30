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
import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateValueAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.cos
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
    val manager = context.getSystemService(LocationManager::class.java) ?: error(str(R.string.this_device_has_no_location_service))
    check(manager.isLocationEnabled) { str(R.string.turn_on_location_in_your_devices_settings) }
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
    error(str(R.string.your_location_couldnt_be_found_try_again))
}

/** Opens the place in the maps app. */
internal fun openLocation(context: Context, location: SharedLocation) {
    val point = String.format(Locale.ROOT, "%.6f,%.6f", location.latitude, location.longitude)
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$point?q=$point")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, str(R.string.no_maps_app_is_available), Toast.LENGTH_LONG).show()
    }
}

/** The green of a running share, as in Messages. */
private val LiveGreen = Color(0xFF188038)

/** Someone on the drawn map. */
private class MapPerson(val key: String, val name: String, val place: SharedLocation, val live: Boolean, val avatarUrl: String? = null, val dot: Boolean = false)

/** Where each place goes on a map drawn around all of them: fractions of its shorter side from the middle, north up. */
internal fun placeOnMap(places: List<SharedLocation>): List<Offset> {
    if (places.isEmpty()) return emptyList()
    val origin = places.first()
    // East and north of the first place in meters; the shorter way round the globe.
    val meters = places.map { place ->
        val east = ((place.longitude - origin.longitude + 540) % 360 - 180) * METERS_PER_DEGREE * cos(Math.toRadians(origin.latitude))
        east to (place.latitude - origin.latitude) * METERS_PER_DEGREE
    }
    val middleEast = (meters.minOf { it.first } + meters.maxOf { it.first }) / 2
    val middleNorth = (meters.minOf { it.second } + meters.maxOf { it.second }) / 2
    val reach = meters.maxOf { maxOf(abs(it.first - middleEast), abs(it.second - middleNorth)) }.coerceAtLeast(MIN_MAP_METERS)
    return meters.map { (east, north) -> Offset(((east - middleEast) / reach * MAP_REACH).toFloat(), ((middleNorth - north) / reach * MAP_REACH).toFloat()) }
}

private const val METERS_PER_DEGREE = 111_195.0

/** People nearer to each other than this stay close together on the map. */
private const val MIN_MAP_METERS = 60.0
private const val MAP_REACH = 0.3

/**
 * Whoever shares, or a [pin], on a map: streets where [LocalStreetMaps] allows them, to pan and zoom when [live], over a
 * drawn stand-in that shows until they have loaded, and instead of them without a connection. On the sketch people
 * stand as they do to each other. They glide when they move.
 */
@Composable
private fun PlaceMap(
    modifier: Modifier = Modifier,
    people: List<MapPerson> = emptyList(),
    markerSize: Dp = 40.dp,
    pin: SharedLocation? = null,
    live: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val land = colors.surfaceContainerHighest
    val street = colors.surface
    val water = colors.secondaryContainer
    val park = colors.tertiaryContainer
    val places = remember(people.map { it.place }, pin) { people.map { it.place } + listOfNotNull(pin) }
    var projection by remember { mutableStateOf<StreetProjection?>(null) }
    var streetsShown by remember { mutableStateOf(false) }
    val streets by animateFloatAsState(if (streetsShown) 1f else 0f, SendMotion.effectsSlow(), label = "streets")
    BoxWithConstraints(
        modifier.clipToBounds().background(land).drawBehind {
            fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, color: Color) =
                drawLine(color, Offset(size.width * x1, size.height * y1), Offset(size.width * x2, size.height * y2), width.dp.toPx())
            line(-.1f, .95f, 1.1f, .72f, 26f, water)
            drawRoundRect(park, Offset(size.width * .66f, size.height * .24f), Size(size.width * .15f, size.height * .2f), CornerRadius(8.dp.toPx()), alpha = 0.6f)
            line(-.1f, .30f, 1.1f, .12f, 8f, street)
            line(-.1f, .62f, 1.1f, .44f, 5f, street)
            line(.18f, -.1f, .30f, 1.1f, 5f, street)
            line(.52f, -.1f, .64f, 1.1f, 8f, street)
            line(.84f, -.1f, .92f, 1.1f, 4f, street)
        },
        contentAlignment = Alignment.Center,
    ) {
        val side = minOf(maxWidth, maxHeight)
        if (LocalStreetMaps.current && places.isNotEmpty()) {
            val dark = colors.surface.luminance() < 0.5f
            val faded = Modifier.matchParentSize().graphicsLayer { alpha = streets }
            if (live) LiveStreetMap(places, dark, onReady = { projection = it; streetsShown = true }, faded)
            else StillStreetMap(places.first(), maxWidth, maxHeight, dark, onShown = { streetsShown = true }, faded)
        }
        val onStreets = projection
        val spots = remember(people.map { it.place }) { placeOnMap(people.map { it.place }) }
        people.zip(spots).forEach { (person, spot) ->
            key(person.key) {
                if (onStreets != null) {
                    val north by animateFloatAsState(person.place.latitude.toFloat(), SendMotion.spatialSlow(), visibilityThreshold = 1e-6f, label = "north")
                    val east by animateFloatAsState(person.place.longitude.toFloat(), SendMotion.spatialSlow(), visibilityThreshold = 1e-6f, label = "east")
                    Box(Modifier.graphicsLayer { onStreets.at(north.toDouble(), east.toDouble()).let { translationX = it.x; translationY = it.y } }) {
                        PersonMarker(person, markerSize)
                    }
                } else {
                    // Offset's own threshold is half a pixel; these are fractions of the map.
                    val at by animateValueAsState(spot, Offset.VectorConverter, SendMotion.spatialSlow(), Offset(1e-3f, 1e-3f), label = "place")
                    Box(Modifier.graphicsLayer { translationX = at.x * side.toPx(); translationY = at.y * side.toPx() }) {
                        PersonMarker(person, markerSize)
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = pin != null,
            modifier = Modifier.graphicsLayer {
                if (onStreets != null && pin != null) onStreets.at(pin.latitude, pin.longitude).let { translationX = it.x; translationY = it.y }
            },
            // The pin drops onto its place.
            enter = slideInVertically(SendMotion.spatialSlow()) { -it } + fadeIn(SendMotion.effectsDefault()),
            exit = fadeOut(SendMotion.effectsFast()),
            label = "pin",
        ) { Icon(Icons.Filled.LocationOn, contentDescription = null, tint = colors.error, modifier = Modifier.padding(bottom = 36.dp).size(40.dp)) }
        if (streetsShown) {
            val context = LocalContext.current
            // In a sheet the lower edge can lie under a card.
            Text(
                MAP_CREDIT,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurface,
                modifier = Modifier.align(if (live) Alignment.TopEnd else Alignment.BottomEnd)
                    .padding(top = if (live) 20.dp else 0.dp, end = if (live) 12.dp else 0.dp)
                    .background(colors.surface.copy(alpha = 0.75f), RoundedCornerShape(4.dp))
                    .then(if (live) Modifier.clickable(onClickLabel = str(R.string.about_the_map_data)) { openCopyright(context) } else Modifier)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}

private fun openCopyright(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, str(R.string.no_browser_is_available), Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun PersonMarker(person: MapPerson, size: Dp) =
    if (person.dot) PositionDot() else LiveMarker(person.name, person.avatarUrl, size, person.live)

/** Someone's picture in a white ring; while they share live, rings spread from it. */
@Composable
private fun LiveMarker(name: String, avatarUrl: String?, size: Dp, live: Boolean) {
    val pulse = if (live) rememberInfiniteTransition(label = "live").animateFloat(
        0f, 1f, infiniteRepeatable(tween(2_000, easing = LinearOutSlowInEasing), RepeatMode.Restart), label = "pulse",
    ) else null
    Box(
        Modifier.fadeInOnce().drawBehind {
            val spread = pulse?.value ?: return@drawBehind
            drawCircle(LiveGreen, radius = this.size.minDimension / 2f * (1f + 0.9f * spread), alpha = 0.35f * (1f - spread))
        }.shadow(3.dp, CircleShape).background(if (live) LiveGreen else Color.White, CircleShape).padding(3.dp),
    ) { Avatar(name = name, size = size, url = avatarUrl) }
}

/** A shared location in the timeline: a map card that opens the maps app, or the live map while the place is live. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LocationBubble(
    location: SharedLocation?,
    isFromMe: Boolean,
    shape: Shape,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    live: LiveLocationMessage? = null,
    /** Who shares, unless it is this account. */
    senderName: String? = null,
    /** Shows the live map; without it a live place opens in the maps app. */
    onOpenLive: (() -> Unit)? = null,
    /** This account as it looks on the map. */
    me: OwnProfile = OwnProfile(null, null),
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val now by rememberNow(live?.endsMillis ?: 0)
    val active = live != null && live.active(now)
    val ended = live != null && !active
    val open = when {
        active && onOpenLive != null -> onOpenLive
        !ended && location != null -> ({ openLocation(context, location) })
        else -> null
    }
    val whose = if (isFromMe || senderName == null) str(R.string.your_location) else str(R.string.s_location, senderName)
    Surface(
        shape = shape,
        color = colors.surface,
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = modifier.clip(shape).combinedClickable(
            onClickLabel = if (open == null) null else if (active && onOpenLive != null) str(R.string.show_the_live_map) else str(R.string.open_in_maps),
            onClick = { open?.invoke() },
            onLongClickLabel = str(R.string.select_message),
            onLongClick = onLongPress,
        ),
    ) {
        // Messages: once a share is over, its card closes to one line.
        AnimatedContent(
            ended,
            transitionSpec = {
                (fadeIn(SendMotion.effectsDefault()) togetherWith fadeOut(SendMotion.effectsFast())).using(SizeTransform { _, _ -> SendMotion.sizeChange() })
            },
            label = "location card",
        ) { over ->
            if (over) Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.LocationOff, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Text(str(R.string.location_share_ended), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
            } else Column(Modifier.width(240.dp)) {
                PlaceMap(
                    Modifier.fillMaxWidth().height(200.dp),
                    people = if (live != null && location != null) listOf(
                        if (isFromMe) MapPerson("sender", me.displayName ?: str(R.string.you), location, live = false, me.avatarUrl) else MapPerson("sender", senderName ?: "?", location, live = false),
                    ) else emptyList(),
                    pin = location.takeIf { live == null },
                )
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(if (live == null) str(R.string.location) else whose, style = MaterialTheme.typography.titleMedium)
                    val detail = when {
                        live == null -> location?.label()
                        location == null -> str(R.string.waiting_for_the_first_place)
                        else -> sharingUntil(context, live.endsMillis, now)
                    }
                    if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

/** The time of day, with 12 or 24 hours as set on the phone. */
internal fun clockTime(context: Context, millis: Long): String = DateFormat.getTimeFormat(context).format(Date(millis))

/** "Sharing until 3:20 PM"; a share picked to run until it is turned off names no time. */
internal fun sharingUntil(context: Context, endsMillis: Long, nowMillis: Long): String =
    if (endsMillis - nowMillis > OPEN_ENDED_MS) str(R.string.sharing_until_turned_off) else str(R.string.sharing_until, clockTime(context, endsMillis))

private const val OPEN_ENDED_MS = 7 * 24 * 3_600_000L

/** The time, looked at again every half minute until [untilMillis] has passed. */
@Composable
internal fun rememberNow(untilMillis: Long): State<Long> = produceState(System.currentTimeMillis(), untilMillis) {
    while (value < untilMillis) {
        delay((untilMillis - value).coerceIn(1, 30_000))
        value = System.currentTimeMillis()
    }
}

/** Over the messages while someone here shares their live location: one line that opens the live map. */
@Composable
internal fun LiveLocationBanner(live: LiveLocationActions, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val context = LocalContext.current
    val now by rememberNow(live.shares.maxOfOrNull { it.endsMillis } ?: 0)
    val running = live.shares.filter { it.endsMillis > now }
    // What it said last, for its way out.
    val shown = remember { arrayOf("") }
    val single = running.singleOrNull()
    if (running.isNotEmpty()) shown[0] = when {
        single == null -> plural(R.plurals.people_are_sharing_their_location, running.size)
        single.own -> "${str(R.string.your_location)} • ${sharingUntil(context, single.endsMillis, now)}"
        else -> "${str(R.string.s_location, single.name)} • ${sharingUntil(context, single.endsMillis, now)}"
    }
    val colors = MaterialTheme.colorScheme
    AnimatedVisibility(
        visible = running.isNotEmpty(),
        modifier = modifier,
        enter = fadeIn(SendMotion.effectsDefault()) + expandVertically(SendMotion.spatialDefault(), expandFrom = Alignment.Top),
        exit = fadeOut(SendMotion.effectsFast()) + shrinkVertically(SendMotion.snappy(), shrinkTowards = Alignment.Top),
    ) {
        Surface(
            onClick = onOpen,
            color = colors.surfaceContainer,
            contentColor = colors.onSurface,
            shape = RoundedCornerShape(28.dp),
            border = BorderStroke(1.dp, colors.outlineVariant),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Row(Modifier.heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                SharingBadge()
                Text(shown[0], style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp))
            }
        }
    }
}

/** A green pin in a dashed ring: a share that is running. */
@Composable
private fun SharingBadge() = Box(
    Modifier.size(40.dp).background(MaterialTheme.colorScheme.surface, CircleShape).drawBehind {
        drawCircle(LiveGreen, radius = 11.dp.toPx(), style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 3.dp.toPx()))))
    },
    contentAlignment = Alignment.Center,
) { Icon(Icons.Filled.LocationOn, contentDescription = null, tint = LiveGreen, modifier = Modifier.size(14.dp)) }

internal fun sharedSummary(context: Context, share: LiveShare, nowMillis: Long): String {
    val updated = share.updatedMillis ?: return str(R.string.waiting_for_the_first_place)
    val minutes = ((nowMillis - updated) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> str(R.string.updated_just_now)
        minutes < 60 -> str(R.string.updated_min_ago, minutes)
        else -> str(R.string.updated_h_ago, minutes / 60)
    } + if (share.endsMillis - nowMillis > OPEN_ENDED_MS) "" else " · " + str(R.string.until, clockTime(context, share.endsMillis))
}

/** A sheet whose map reaches its top edge. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MapSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        dragHandle = null,
        content = content,
    )
}

@Composable
private fun DragHandle(modifier: Modifier) =
    Box(modifier.padding(top = 12.dp).size(width = 32.dp, height = 4.dp).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), CircleShape))

/** The live map: everyone sharing here, this account's own share with the way to stop it, or the offer to share back. */
@Composable
internal fun LiveLocationSheet(live: LiveLocationActions, onShareBack: (() -> Unit)?, onDismiss: () -> Unit) {
    val now by rememberNow(live.shares.maxOfOrNull { it.endsMillis } ?: 0)
    val running = live.shares.filter { it.endsMillis > now }
    LaunchedEffect(running.isEmpty()) { if (running.isEmpty()) onDismiss() }
    MapSheet(onDismiss) { LiveLocationContent(running, now, live.onStop, onShareBack, live.me) }
}

@Composable
internal fun LiveLocationContent(running: List<LiveShare>, now: Long, onStop: () -> Unit, onShareBack: (() -> Unit)?, me: OwnProfile = OwnProfile(null, null)) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val own = running.firstOrNull { it.own }
    var stopping by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth()) {
            PlaceMap(
                Modifier.fillMaxWidth().height(fullMapHeight()),
                people = running.mapNotNull { share -> share.location?.let { MapPerson(share.userId, share.name, it, live = true, dot = share.own) } },
                markerSize = 48.dp,
                live = true,
            )
            DragHandle(Modifier.align(Alignment.TopCenter))
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 12.dp)) {
            running.filterNot { it.own }.forEach { share ->
                key(share.userId) {
                    val place = share.location
                    SharerRow(share.name, share.name, sharedSummary(context, share, now)) {
                        if (place != null) FilledTonalButton(onClick = { openLocation(context, place) }) { Text(str(R.string.open_in_maps)) }
                    }
                }
            }
            if (own != null) OwnShareCard(own, now, me) { stopping = true }
            else if (onShareBack != null) SharerRow(me.displayName ?: str(R.string.you), str(R.string.you), str(R.string.not_sharing_your_location), me.avatarUrl) {
                Button(onClick = onShareBack) { Text(str(R.string.share)) }
            }
        }
    }
    if (stopping) AlertDialog(
        onDismissRequest = { stopping = false },
        title = { Text(str(R.string.stop_sharing_your_location)) },
        text = { Text(str(R.string.people_in_this_conversation_will_no_longer)) },
        confirmButton = { TextButton(onClick = { stopping = false; onStop() }) { Text(str(R.string.stop)) } },
        dismissButton = { TextButton(onClick = { stopping = false }) { Text(str(R.string.cancel)) } },
    )
}

/** This account's own share: where it is, until when, a link to that spot and the way to stop. */
@Composable
private fun OwnShareCard(own: LiveShare, now: Long, me: OwnProfile, onStop: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val address = rememberPlaceName(own.location)
    Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(name = me.displayName ?: own.name, size = 40.dp, url = me.avatarUrl)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(str(R.string.you), style = MaterialTheme.typography.titleMedium)
                if (address != null) Text(address, style = MaterialTheme.typography.bodyMedium)
                Text(sharingUntil(context, own.endsMillis, now), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            val place = own.location
            IconButton(onClick = { if (place != null) copyMapLink(context, place) }, enabled = place != null) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = str(R.string.copy_map_link))
            }
            Button(onClick = onStop) { Text(str(R.string.stop)) }
        }
    }
}

@Composable
private fun SharerRow(avatar: String, name: String, detail: String, avatarUrl: String? = null, action: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 24.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp),
) {
    Avatar(name = avatar, size = 40.dp, url = avatarUrl)
    Column(Modifier.weight(1f)) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    action()
}

private sealed interface LocationSearch {
    data object Looking : LocationSearch
    data class Found(val location: SharedLocation) : LocationSearch
    data class Failed(val reason: String) : LocationSearch
}

internal const val LOCATION_SHEET_TAG = "locationSheet"

/** + → Real-time or One-time location: finds where this device is and sends it once the user says so. */
@Composable
internal fun ShareLocationSheet(
    find: suspend () -> SharedLocation,
    onSend: (SharedLocation) -> Unit,
    onDismiss: () -> Unit,
    onShareLive: ((SharedLocation, Duration) -> Unit)? = null,
    me: OwnProfile = OwnProfile(null, null),
) {
    val context = LocalContext.current
    var introduced by remember { mutableStateOf(locationIntroSeen(context)) }
    if (introduced) MapSheet(onDismiss) { ShareLocationContent(find, onSend, onShareLive, me) }
    else LocationIntroSheet(onDismiss) { setLocationIntroSeen(context); introduced = true }
}

/** Most of the sheet on a phone, less where the window is low. */
@Composable
private fun mapHeight(): Dp = minOf(360.dp, windowHeight() * 0.42f)

/** The live map takes most of the screen, with the cards under it. */
@Composable
private fun fullMapHeight(): Dp = windowHeight() * 0.62f

@Composable
private fun windowHeight(): Dp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }

@Composable
internal fun ShareLocationContent(
    find: suspend () -> SharedLocation,
    onSend: (SharedLocation) -> Unit,
    /** Shares the place live for a while; null sends it once. */
    onShareLive: ((SharedLocation, Duration) -> Unit)? = null,
    me: OwnProfile = OwnProfile(null, null),
) {
    var lasting by rememberSaveable { mutableStateOf(LiveDuration.Hour) }
    var customMinutes by rememberSaveable { mutableIntStateOf(30) }
    var choosing by remember { mutableStateOf(false) }
    var settingCustom by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val search by produceState<LocationSearch>(LocationSearch.Looking) {
        value = try {
            LocationSearch.Found(find())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            LocationSearch.Failed(failure.message ?: str(R.string.your_location_couldnt_be_found))
        }
    }
    val found = (search as? LocationSearch.Found)?.location
    val context = LocalContext.current
    val address = rememberPlaceName(found)
    val battery = remember { batteryPercent(context) }
    val name = me.displayName ?: str(R.string.you)
    var explaining by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().testTag(LOCATION_SHEET_TAG)) {
        // The map runs on under the card.
        Box(Modifier.matchParentSize()) {
            PlaceMap(
                Modifier.fillMaxSize(),
                people = if (onShareLive != null && found != null) listOf(MapPerson("you", name, found, live = true, me.avatarUrl)) else emptyList(),
                markerSize = 52.dp,
                live = true,
                pin = found.takeIf { onShareLive == null },
            )
        }
        DragHandle(Modifier.align(Alignment.TopCenter))
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Spacer(Modifier.height(mapHeight() - 40.dp))
            Surface(shape = RoundedCornerShape(24.dp), color = colors.surface, shadowElevation = 2.dp, modifier = Modifier.weight(1f, fill = false).fillMaxWidth().padding(12.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            if (search is LocationSearch.Looking) LoadingShapes(size = 48.dp) else Avatar(name = name, size = 48.dp, url = me.avatarUrl)
                            Column(Modifier.weight(1f).animateContentSize(SendMotion.sizeChange())) {
                                Text(me.displayName ?: str(R.string.your_location), style = MaterialTheme.typography.titleMedium)
                                Text(
                                    when (val state = search) {
                                        LocationSearch.Looking -> str(R.string.finding_your_location)
                                        is LocationSearch.Found -> address
                                            ?: state.location.accuracyMeters?.let { str(R.string.accurate_to_about_m, it.roundToInt().coerceAtLeast(1)) }
                                            ?: state.location.label()
                                        is LocationSearch.Failed -> state.reason
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (search is LocationSearch.Failed) colors.error else colors.onSurfaceVariant,
                                )
                                if (battery != null) Text(str(R.string.battery_only_you, battery), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                        }
                        SharingWarning(live = onShareLive != null) { explaining = true }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (onShareLive != null) Box(Modifier.weight(1f)) {
                            OutlinedButton(onClick = { choosing = true }, contentPadding = PaddingValues(start = 20.dp, end = 12.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                                Text(if (lasting == LiveDuration.Custom) str(R.string.for_text, durationLabel(customMinutes)) else lasting.label, maxLines = 2, modifier = Modifier.weight(1f))
                                Icon(if (choosing) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp, contentDescription = str(R.string.change_how_long))
                            }
                            DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                                LiveDuration.entries.forEach { choice ->
                                    DropdownMenuItem(
                                        text = { Text(choice.label) },
                                        onClick = {
                                            choosing = false
                                            if (choice == LiveDuration.Custom) settingCustom = true else lasting = choice
                                        },
                                        trailingIcon = if (choice == lasting) ({ Icon(Icons.Filled.Check, contentDescription = str(R.string.is_selected)) }) else null,
                                    )
                                }
                            }
                        }
                        Button(
                            onClick = {
                                if (found != null) {
                                    if (onShareLive != null) onShareLive(found, lasting.from(ZonedDateTime.now(), customMinutes)) else onSend(found)
                                }
                            },
                            enabled = found != null,
                            modifier = (if (onShareLive != null) Modifier else Modifier.weight(1f)).heightIn(min = 56.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(20.dp))
                            Text(str(R.string.send), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        }
    }
    if (explaining) LocationIntroSheet({ explaining = false }) { explaining = false }
    if (settingCustom) CustomDurationDialog(customMinutes, onDismiss = { settingCustom = false }) { minutes ->
        settingCustom = false
        customMinutes = minutes
        lasting = LiveDuration.Custom
    }
}

/** "2 h 15 min" */
internal fun durationLabel(minutes: Int): String =
    listOfNotNull((minutes / 60).takeIf { it > 0 }?.let { "$it h" }, (minutes % 60).takeIf { it > 0 }?.let { str(R.string.min, it) }).joinToString(" ")

/** Hours and minutes on a clock face, up to 23:59, or typed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomDurationDialog(minutes: Int, onDismiss: () -> Unit, onSet: (Int) -> Unit) {
    val time = rememberTimePickerState(initialHour = minutes / 60, initialMinute = minutes % 60, is24Hour = true)
    var typing by rememberSaveable { mutableStateOf(false) }
    val chosen = time.hour * 60 + time.minute
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(str(R.string.set_custom_duration)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { if (typing) TimeInput(time) else TimePicker(time) } },
        confirmButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { typing = !typing }) {
                    Icon(if (typing) Icons.Outlined.Schedule else Icons.Outlined.Keyboard, contentDescription = if (typing) str(R.string.use_the_clock) else str(R.string.type_the_time))
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) }
                TextButton(onClick = { onSet(chosen) }, enabled = chosen > 0) { Text(str(R.string.set)) }
            }
        },
    )
}
