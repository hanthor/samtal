package dev.send.matrix

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.location.Geocoder
import android.location.Address
import android.os.BatteryManager
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Names the street address of a place; replaced in tests. */
internal val LocalPlaceNames = staticCompositionLocalOf<suspend (Context, SharedLocation) -> String?> { ::placeName }

/** The address from the phone's own address service (Android's [Geocoder]); null when it has none. */
internal suspend fun placeName(context: Context, place: SharedLocation): String? {
    if (!Geocoder.isPresent()) return null
    return withTimeoutOrNull(5_000) {
        suspendCancellableCoroutine<String?> { waiting ->
            val listener = object : Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<Address>) {
                    if (waiting.isActive) waiting.resume(addresses.firstOrNull()?.getAddressLine(0))
                }

                override fun onError(errorMessage: String?) {
                    if (waiting.isActive) waiting.resume(null)
                }
            }
            try {
                Geocoder(context).getFromLocation(place.latitude, place.longitude, 1, listener)
            } catch (_: IllegalArgumentException) {
                waiting.resume(null)
            }
        }
    }
}

/**
 * The address of this account's own [place]. Asked only where street maps are on: with them off, Samtal tells no one
 * where a place is. Asked again once the place moved by some ten meters.
 */
@Composable
internal fun rememberPlaceName(place: SharedLocation?): String? {
    if (place == null || !LocalStreetMaps.current) return null
    val context = LocalContext.current
    val lookUp = LocalPlaceNames.current
    val spot = String.format(Locale.ROOT, "%.4f,%.4f", place.latitude, place.longitude)
    val name by produceState<String?>(null, spot) { value = lookUp(context, place) }
    return name
}

/** This phone's charge in percent, or null when it doesn't say. */
internal fun batteryPercent(context: Context): Int? =
    context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 1..100 }

/** A web map with a marker on [place]; it stays on that spot. */
internal fun mapLink(place: SharedLocation): String =
    String.format(Locale.ROOT, "https://www.openstreetmap.org/?mlat=%1$.6f&mlon=%2$.6f#map=17/%1$.6f/%2$.6f", place.latitude, place.longitude)

internal fun copyMapLink(context: Context, place: SharedLocation) {
    val clip = ClipData.newPlainText(str(R.string.your_location), mapLink(place))
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    Toast.makeText(context, str(R.string.map_link_copied), Toast.LENGTH_LONG).show()
}

private const val INTRO_PREFS = "location_intro"
private const val INTRO_SEEN = "seen"

internal fun locationIntroSeen(context: Context): Boolean =
    context.getSharedPreferences(INTRO_PREFS, Context.MODE_PRIVATE).getBoolean(INTRO_SEEN, false)

internal fun setLocationIntroSeen(context: Context) =
    context.getSharedPreferences(INTRO_PREFS, Context.MODE_PRIVATE).edit().putBoolean(INTRO_SEEN, true).apply()

/** Blue dot of this device's own position on the live map. */
@Composable
internal fun PositionDot() {
    val label = str(R.string.your_location)
    Box(Modifier.size(24.dp).semantics { contentDescription = label }.background(Color.White, CircleShape).padding(4.dp).background(Color(0xFF1A73E8), CircleShape))
}

/** Text with the parts between `**` in bold. */
internal fun boldParts(text: String): AnnotatedString = buildAnnotatedString {
    text.split("**").forEachIndexed { index, part ->
        if (index % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(part) } else append(part)
    }
}

/** Who will see what, on the sheet before sending. */
@Composable
internal fun SharingWarning(live: Boolean, onLearnMore: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerHigh, contentColor = colors.onSurface, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.padding(top = 2.dp).size(24.dp))
            Column {
                Text(boldParts(str(if (live) R.string.location_warning_live else R.string.location_warning_once)), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onLearnMore, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text(str(R.string.learn_more_location)) }
            }
        }
    }
}

/** Shown before the first share, and again from "Learn more". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocationIntroSheet(onDismiss: () -> Unit, onContinue: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LocationIntroContent(onContinue)
    }
}

@Composable
internal fun LocationIntroContent(onContinue: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 8.dp)) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(88.dp).background(colors.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.LocationOn, contentDescription = null, tint = Color(0xFF188038), modifier = Modifier.size(48.dp))
            }
            Text(str(R.string.location_intro_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Text(str(R.string.location_intro_body), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
            Text(str(R.string.location_intro_data), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(str(R.string.location_intro_how), style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth())
            for (paragraph in listOf(R.string.location_intro_real_time, R.string.location_intro_once, R.string.location_intro_stop)) {
                Text(str(paragraph), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth())
            }
        }
        Button(onClick = onContinue, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 56.dp)) { Text(str(R.string.location_intro_continue)) }
    }
}
