package dev.send.matrix

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class LiveLocationTest {
    @get:Rule val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val now = System.currentTimeMillis()
    private val berlin = SharedLocation(52.52, 13.405, 12.0)
    private val calls = mutableListOf<String>()

    private fun share(name: String, own: Boolean = false, location: SharedLocation? = berlin, updated: Long? = now - 130_000, ends: Long = now + 3_600_000) =
        LiveShare("@${name.lowercase()}:example.org", name, own, location, updated, ends)

    private fun show(content: @Composable () -> Unit) = compose.setContent { SendTheme(ThemeChoice.Light) { content() } }

    private fun actions(vararg shares: LiveShare) = LiveLocationActions(shares.toList(), onShare = null, onStop = { calls += "stop" })

    @Test
    fun distancesAreInMeters() {
        assertEquals(0.0, metersBetween(berlin, berlin), 1e-6)
        // A degree of latitude is about 111 km, and one of longitude at 60° north half of that.
        assertEquals(111_195.0, metersBetween(SharedLocation(0.0, 0.0), SharedLocation(1.0, 0.0)), 10.0)
        assertEquals(55_597.0, metersBetween(SharedLocation(60.0, 179.5), SharedLocation(60.0, -179.5)), 20.0)
    }

    @Test
    fun aPlaceIsSentWhenItIsNews() {
        val across = berlin.copy(latitude = berlin.latitude + 0.0002)
        assertTrue(worthSending(null, berlin, 0))
        assertFalse(worthSending(berlin, berlin, 60_000))
        assertTrue(worthSending(berlin, across, 1_000))
        // Standing still, the others still learn that the place is current.
        assertTrue(worthSending(berlin, berlin, 180_000))
        // The first place once more, for those it reached before its key did.
        assertTrue(worthSending(berlin, berlin, 15_000, saidOnce = true))
        assertFalse(worthSending(berlin, berlin, 1_000, saidOnce = true))
    }

    @Test
    fun aStaleFixIsNotSaidAgainAndTheLoopSleepsUntilDue() {
        // Fixes are asked for every 15 s; one older than a heartbeat means the provider has stalled, and
        // re-saying that place every 3 minutes for the rest of the share would pass it off as current.
        assertFalse(fixIsStale(now, now + 60_000))
        assertFalse(fixIsStale(now, now + 180_000))
        assertTrue(fixIsStale(now, now + 180_001))
        // The loop used to wake every 15 s for the whole share (240 times an hour). It now sleeps until
        // the next round is due, at most a minute (60 times an hour), and a heartbeat still goes on time.
        assertEquals(60_000L, liveWakeDelayMs(now, now + 180_000, retrying = false))
        assertEquals(45_000L, liveWakeDelayMs(now, now + 45_000, retrying = false))
        assertEquals(60_000L, liveWakeDelayMs(now, null, retrying = false))
        // The first place's second saying is due in 5 s and is not held to the old round.
        assertEquals(5_000L, liveWakeDelayMs(now, now + 5_000, retrying = false))
        // A failed sending keeps the old 15 s retry round, and nothing spins.
        assertEquals(FIX_INTERVAL_MS, liveWakeDelayMs(now, now - 1_000, retrying = true))
        assertEquals(1_000L, liveWakeDelayMs(now, now - 1_000, retrying = false))
    }

    @Test
    fun sharesSurviveARestartUntilTheyEnd() {
        val running = OwnLiveShare("!a:x", "Maya \"M\"", now + 1)
        val saved = ownSharesJson(listOf(running, OwnLiveShare("!b:x", "Sam", now)))
        assertEquals(listOf(running), ownSharesFrom(saved, now))
        for (broken in listOf(null, "", "{}", "[7]", """[{"title":"x","ends":9}]""")) assertEquals(broken, emptyList<OwnLiveShare>(), ownSharesFrom(broken, 0))
    }

    @Test
    fun theNotificationNamesTheConversationOrCountsThem() {
        val one = OwnLiveShare("!a:x", "Maya", 5)
        assertEquals("With Maya until 5", liveNotificationText(listOf(one)) { "$it" })
        assertEquals("In 2 conversations until 9", liveNotificationText(listOf(one, OwnLiveShare("!b:x", "Sam", 9))) { "$it" })
    }

    @Test
    fun sharesLastAsLongAsPicked() {
        val evening = ZonedDateTime.of(2026, 3, 20, 21, 30, 0, 0, ZoneId.of("Europe/Berlin"))
        assertEquals(1.hours, LiveDuration.Hour.from(evening, 5))
        assertEquals(150.minutes, LiveDuration.Today.from(evening, 5))
        assertEquals(5.minutes, LiveDuration.Custom.from(evening, 5))
        // The night the clocks go forward is an hour shorter.
        assertEquals(23.hours, LiveDuration.Today.from(ZonedDateTime.of(2026, 3, 29, 0, 0, 0, 0, ZoneId.of("Europe/Berlin")), 5))
        // A share another app made without an end in sight.
        assertEquals("Sharing until turned off", sharingUntil(context, now + 365 * 24 * 3_600_000L, now))
        assertEquals("Sharing until ${clockTime(context, now + 60_000)}", sharingUntil(context, now + 60_000, now))
        assertEquals(listOf("2 h 15 min", "1 h", "30 min"), listOf(135, 60, 30).map(::durationLabel))
    }

    @Test
    fun theMapKeepsPeopleWhereTheyStandToEachOther() {
        assertEquals(listOf(Offset.Zero), placeOnMap(listOf(berlin)))
        val (south, north) = placeOnMap(listOf(berlin, berlin.copy(latitude = berlin.latitude + 0.01)))
        assertEquals(0.3f, south.y, 1e-3f)
        assertEquals(-0.3f, north.y, 1e-3f)
        // Across the date line is next door, and neighbours don't fly to the edges.
        val (west, east) = placeOnMap(listOf(SharedLocation(0.0, 179.9999), SharedLocation(0.0, -179.9999)))
        assertTrue(west.x < 0 && east.x > 0 && east.x < 0.1f)
    }

    @Test
    fun aRealTimeLocationIsSharedForTheTimePicked() {
        show { ShareLocationContent(find = { berlin }, onSend = { calls += "once" }, onShareLive = { place, duration -> calls += "live:${place.geoUri}:$duration" }) }
        saveScreenshot(compose, "live-share")
        compose.onNodeWithText("Send").performClick()
        compose.onNodeWithText("For 1 hour").performClick()
        for (label in listOf("Today only", "Custom duration")) compose.onNodeWithText(label).assertIsDisplayed()
        saveScreenshot(compose, "live-durations")
        compose.onNodeWithText("Custom duration").performClick()
        compose.onNodeWithText("Set custom duration").assertIsDisplayed()
        saveScreenshot(compose, "live-custom")
        compose.onNodeWithText("Set").performClick()
        compose.onNodeWithText("For 30 min").assertIsDisplayed()
        compose.onNodeWithText("Send").performClick()
        assertEquals(listOf("live:${berlin.geoUri}:${1.hours}", "live:${berlin.geoUri}:${30.minutes}"), calls)
    }

    @Test
    fun aOneTimeLocationIsSentOnce() {
        show { ShareLocationContent(find = { berlin }, onSend = { calls += "once" }) }
        compose.onAllNodesWithText("For 1 hour").assertCountEquals(0)
        saveScreenshot(compose, "location-once")
        compose.onNodeWithText("Send").performClick()
        assertEquals(listOf("once"), calls)
    }

    @Test
    fun aPlaceThatIsNotFoundCannotBeSent() {
        show { ShareLocationContent(find = { error("Turn on Location.") }, onSend = { calls += "once" }) }
        compose.onNodeWithText("Turn on Location.").assertIsDisplayed()
        compose.onNodeWithText("Send").assertIsNotEnabled()
    }

    @Test
    fun theBannerSaysWhoSharesAndOpensTheMap() {
        var live by mutableStateOf(actions(share("Me", own = true), share("Sam", ends = now - 1)))
        show { Column { LiveLocationBanner(live) { calls += "open" } } }
        compose.onNodeWithText("Your location • Sharing until ${clockTime(context, now + 3_600_000)}").assertIsDisplayed()
        saveScreenshot(compose, "live-banner")
        compose.onNodeWithText("Your location", substring = true).performClick()
        assertEquals(listOf("open"), calls)
        live = actions(share("Maya"))
        compose.onNodeWithText("Maya's location • Sharing until ${clockTime(context, now + 3_600_000)}").assertIsDisplayed()
        live = actions(share("Maya"), share("Me", own = true))
        compose.onNodeWithText("2 people are sharing their location").assertIsDisplayed()
        live = actions(share("Maya", ends = now - 1))
        compose.onAllNodesWithText("location", substring = true).assertCountEquals(0)
    }

    @Test
    fun theLiveMapStopsOwnSharingOnceConfirmed() {
        val near = berlin.copy(latitude = berlin.latitude + 0.004, longitude = berlin.longitude + 0.006)
        show { Surface { LiveLocationContent(listOf(share("Maya"), share("Sam", location = null, updated = null), share("Me", own = true, location = near)), now, { calls += "stop" }, null) } }
        compose.onNodeWithText("Updated 2 min ago", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Waiting for the first place…").assertIsDisplayed()
        compose.onAllNodesWithText("Open in Maps").assertCountEquals(1)
        saveScreenshot(compose, "live-map")
        compose.onNodeWithText("Stop").performClick()
        assertEquals(emptyList<String>(), calls)
        compose.onNodeWithText("People in this conversation will no longer be able to see your live location.", substring = true).assertIsDisplayed()
        compose.onNode(hasText("Stop") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf("stop"), calls)
    }

    @Test
    fun theOwnCardNamesTheAddressAndCopiesALinkToTheSpot() {
        show {
            CompositionLocalProvider(LocalStreetMaps provides true, LocalPlaceNames provides { _, _ -> "1 Example Street" }) {
                Surface { LiveLocationContent(listOf(share("Me", own = true)), now, {}, null) }
            }
        }
        compose.onNodeWithText("1 Example Street").assertIsDisplayed()
        compose.onNodeWithContentDescription("Copy map link").performClick()
        val clip = context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!
        assertEquals("https://www.openstreetmap.org/?mlat=52.520000&mlon=13.405000#map=17/52.520000/13.405000", clip.getItemAt(0).text.toString())
    }

    @Test
    fun noAddressIsAskedForWithStreetMapsOff() {
        show { CompositionLocalProvider(LocalPlaceNames provides { _, _ -> error("asked") }) { ShareLocationContent(find = { berlin }, onSend = {}) } }
        compose.onNodeWithText("Accurate to about 12 m").assertIsDisplayed()
    }

    @Test
    fun theSheetWarnsWhatOthersSeeAndKeepsTheBatteryToItself() {
        shadowOf(context.getSystemService(android.os.BatteryManager::class.java)).setIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY, 71)
        show { ShareLocationContent(find = { berlin }, onSend = {}, onShareLive = { _, _ -> }) }
        compose.onNodeWithText("real-time location", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Battery 71% · not shared").assertIsDisplayed()
    }

    @Test
    fun theIntroExplainsSharingBeforeItIsUsed() {
        show { Surface { LocationIntroContent { calls += "continue" } } }
        compose.onNodeWithText("Share your location in chats").assertIsDisplayed()
        compose.onNodeWithText("How location sharing works").assertExists()
        saveScreenshot(compose, "location-intro")
        compose.onNodeWithText("Continue").performClick()
        assertEquals(listOf("continue"), calls)
    }

    @Test
    fun withoutMapLibreTheSketchStays() {
        // The JVM can't load MapLibre's native library, like a phone it doesn't run on.
        show { CompositionLocalProvider(LocalStreetMaps provides true) { LiveLocationContent(listOf(share("Maya")), now, {}, null) } }
        compose.onNodeWithText("Maya").assertIsDisplayed()
        compose.onAllNodesWithText(MAP_CREDIT).assertCountEquals(0)
    }

    @Test
    fun whoeverSeesALiveLocationCanShareBack() {
        show { LiveLocationContent(listOf(share("Maya")), now, {}, { calls += "share" }) }
        compose.onNodeWithText("Share").performClick()
        assertEquals(listOf("share"), calls)
    }

    @Test
    fun aLiveLocationCardClosesToALineWhenItEnds() {
        val shape = RoundedCornerShape(20.dp)
        var stopped by mutableStateOf(false)
        show {
            Column {
                LocationBubble(berlin, true, shape, {}, live = LiveLocationMessage(now + 3_600_000, stopped), onOpenLive = { calls += "open" })
                LocationBubble(null, false, shape, {}, live = LiveLocationMessage(now + 3_600_000, stopped = false), senderName = "Maya")
                LocationBubble(null, false, shape, {}, live = LiveLocationMessage(now - 1, stopped = false))
            }
        }
        saveScreenshot(compose, "live-bubbles")
        compose.onNodeWithText("Maya's location").assertIsDisplayed()
        compose.onNodeWithText("Waiting for the first place…").assertIsDisplayed()
        compose.onAllNodesWithText("Location share ended").assertCountEquals(1)
        compose.onNodeWithText("Your location").performClick()
        assertEquals(listOf("open"), calls)
        stopped = true
        compose.onAllNodesWithText("Location share ended").assertCountEquals(2)
        compose.onNodeWithText("Your location").assertDoesNotExist()
    }

    @Test
    fun withoutAnythingToShareTheServiceEndsItself() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        val service = Robolectric.buildService(LiveLocationService::class.java, Intent(context, LiveLocationService::class.java)).create().startCommand(0, 1)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        service.destroy()
        // And nothing starts it again.
        LiveLocationSharing.get(context).resume()
        assertNull(shadowOf(context).nextStartedService)
        assertEquals("Live location", context.getSystemService(NotificationManager::class.java).getNotificationChannel("live_location").name)
    }
}
