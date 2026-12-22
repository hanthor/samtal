package dev.send.matrix

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import android.view.MotionEvent
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.snapshotter.MapSnapshotter

/** Whether places show on street maps (Settings → Automatic previews); without them Send draws its own sketch. */
internal val LocalStreetMaps = staticCompositionLocalOf { false }

/** Whom the maps come from; their licences ask for it on every map. */
internal const val MAP_CREDIT = "© OpenMapTiles © OpenStreetMap"

/**
 * Street maps: OpenStreetMap's data as OpenFreeMap serves it, which needs no key and keeps no addresses of who asked,
 * drawn on the phone by MapLibre.
 */
internal object StreetMaps {
    private const val STYLES = "https://tiles.openfreemap.org/styles"
    private const val TAG = "SendMaps"
    private const val STILL_TIMEOUT_MS = 20_000L
    const val STREET_ZOOM = 15.0

    private val stills = LruCache<String, ImageBitmap>(12)
    private val one = Mutex()

    fun style(dark: Boolean) = if (dark) "$STYLES/dark" else "$STYLES/liberty"

    /** False where MapLibre's native part doesn't run on this phone. */
    fun start(context: Context): Boolean = try {
        MapLibre.getInstance(context.applicationContext)
        true
    } catch (failure: Exception) {
        Log.w(TAG, "No street maps here", failure)
        false
    } catch (missing: LinkageError) {
        Log.w(TAG, "No street maps here", missing)
        false
    }

    /** Removes the map areas kept on this phone, which tell where people were. */
    fun forget(context: Context) {
        stills.evictAll()
        // MapLibre wants the main thread; signing out doesn't wait for it.
        Handler(Looper.getMainLooper()).post {
            if (!start(context)) return@post
            OfflineManager.getInstance(context.applicationContext).resetDatabase(object : OfflineManager.FileSourceCallback {
                override fun onSuccess() = Unit

                override fun onError(message: String) {
                    Log.w(TAG, "Map areas were not removed: $message")
                }
            })
        }
    }

    private fun key(place: SharedLocation, width: Int, height: Int, ratio: Float, dark: Boolean) = "${place.geoUri.substringBefore(';')} $width $height $ratio $dark"

    fun cached(place: SharedLocation, width: Int, height: Int, ratio: Float, dark: Boolean): ImageBitmap? = stills[key(place, width, height, ratio, dark)]

    /** A picture of the streets around [place], [width] by [height] dp; null when it couldn't be fetched. One at a time. */
    suspend fun still(context: Context, place: SharedLocation, width: Int, height: Int, ratio: Float, dark: Boolean): ImageBitmap? = one.withLock {
        cached(place, width, height, ratio, dark)?.let { return@withLock it }
        if (!start(context)) return@withLock null
        val options = MapSnapshotter.Options(width, height).withPixelRatio(ratio).withStyleBuilder(Style.Builder().fromUri(style(dark))).withLogo(false).withAttribution(false)
            .withCameraPosition(CameraPosition.Builder().target(LatLng(place.latitude, place.longitude)).zoom(STREET_ZOOM).build())
        withTimeoutOrNull(STILL_TIMEOUT_MS) {
            suspendCancellableCoroutine<ImageBitmap?> { waiting ->
                val snapshotter = MapSnapshotter(context.applicationContext, options)
                waiting.invokeOnCancellation { snapshotter.cancel() }
                snapshotter.start({ if (waiting.isActive) waiting.resume(it.bitmap.asImageBitmap()) }, { reason ->
                    Log.i(TAG, "No map picture: $reason")
                    if (waiting.isActive) waiting.resume(null)
                })
            }
        }?.also { stills.put(key(place, width, height, ratio, dark), it) }
    }
}

/** The streets around one place, for a card in the timeline. [onShown] is told once they are there. */
@Composable
internal fun StillStreetMap(place: SharedLocation, width: Dp, height: Dp, dark: Boolean, onShown: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val ratio = LocalDensity.current.density
    val w = width.value.roundToInt()
    val h = height.value.roundToInt()
    // While someone moves, the last picture stays until the next one is ready.
    var picture by remember(dark) { mutableStateOf(StreetMaps.cached(place, w, h, ratio, dark)) }
    LaunchedEffect(place.latitude, place.longitude, w, h, ratio, dark) { StreetMaps.still(context, place, w, h, ratio, dark)?.let { picture = it } }
    val shown by rememberUpdatedState(onShown)
    LaunchedEffect(picture != null) { if (picture != null) shown() }
    picture?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier) }
}

/** Where a place is on a live map right now, in pixels from its middle; reading it follows the map as it moves. */
internal class StreetProjection(private val map: MapLibreMap, private val width: Int, private val height: Int, private val moves: () -> Int) {
    fun at(latitude: Double, longitude: Double): Offset {
        moves()
        val point: PointF = map.projection.toScreenLocation(LatLng(latitude, longitude))
        return Offset(point.x - width / 2f, point.y - height / 2f)
    }
}

/**
 * A map to pan and zoom, which keeps all of [places] in view until it is touched. [onReady] gets its projection once
 * the streets are drawn; without a connection that never comes.
 */
@SuppressLint("ClickableViewAccessibility") // The listener only keeps the sheet from taking the map's gestures.
@Composable
internal fun LiveStreetMap(places: List<SharedLocation>, dark: Boolean, onReady: (StreetProjection) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    if (!remember { StreetMaps.start(context) }) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val padding = with(LocalDensity.current) { 72.dp.roundToPx() }
    val ready by rememberUpdatedState(onReady)
    var moves by remember { mutableIntStateOf(0) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var touched by remember { mutableStateOf(false) }
    val view = remember {
        // A texture, unlike a surface, fades and is clipped with the sheet it is in.
        val options = MapLibreMapOptions.createFromAttributes(context).textureMode(true).logoEnabled(false).attributionEnabled(false).compassEnabled(false)
            .rotateGesturesEnabled(false).tiltGesturesEnabled(false)
        places.firstOrNull()?.let { options.camera(CameraPosition.Builder().target(LatLng(it.latitude, it.longitude)).zoom(StreetMaps.STREET_ZOOM).build()) }
        MapView(context, options).apply {
            onCreate(null)
            setOnTouchListener { view, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    touched = true
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
            addOnDidFinishRenderingMapListener { fully -> if (fully) map?.let { ready(StreetProjection(it, width, height) { moves }) } }
            getMapAsync { loaded ->
                loaded.addOnCameraMoveListener { moves++ }
                loaded.addOnCameraIdleListener { moves++ }
                map = loaded
            }
        }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
            view.onDestroy()
        }
    }
    LaunchedEffect(map, dark) { map?.setStyle(StreetMaps.style(dark)) }
    var fitted by remember { mutableStateOf(false) }
    LaunchedEffect(map, places) {
        val shown = map ?: return@LaunchedEffect
        if (touched || places.isEmpty()) return@LaunchedEffect
        val camera = cameraFor(shown, places, padding)
        if (fitted) shown.animateCamera(CameraUpdateFactory.newCameraPosition(camera), 800) else shown.moveCamera(CameraUpdateFactory.newCameraPosition(camera))
        fitted = true
    }
    AndroidView(factory = { view }, modifier = modifier)
}

private fun cameraFor(map: MapLibreMap, places: List<SharedLocation>, padding: Int): CameraPosition {
    val points = places.map { LatLng(it.latitude, it.longitude) }
    val around = if (points.distinct().size < 2) null
    else map.getCameraForLatLngBounds(LatLngBounds.Builder().includes(points).build(), intArrayOf(padding, padding, padding, padding))
    return CameraPosition.Builder().target(around?.target ?: points.first()).zoom((around?.zoom ?: StreetMaps.STREET_ZOOM).coerceAtMost(StreetMaps.STREET_ZOOM + 1)).build()
}
