package dev.send.matrix

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlin.time.Duration.Companion.hours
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class LiveLocationTest {
    @get:Rule val compose = createComposeRule()

    private val now = System.currentTimeMillis()
    private val berlin = SharedLocation(52.52, 13.405, 12.0)
    private val calls = mutableListOf<String>()

    private fun share(name: String, own: Boolean = false, location: SharedLocation? = berlin, updated: Long? = now - 130_000, ends: Long = now + 3_600_000) =
        LiveShare("@${name.lowercase()}:example.org", name, own, location, updated, ends)

    private fun show(content: @Composable () -> Unit) = compose.setContent { SendTheme(ThemeChoice.Light) { content() } }

    private fun showBanner(vararg shares: LiveShare) =
        show { LiveLocationBanner(LiveLocationActions(shares.toList(), onShare = null, onStop = { calls += "stop" })) }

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
    fun aPlaceIsSentOnceUnlessATimeIsPicked() {
        show {
            ShareLocationContent(
                find = { berlin }, onSend = { calls += "once" }, onDismiss = {},
                onShareLive = { place, duration -> calls += "live:${place.geoUri}:$duration" },
            )
        }
        compose.onNodeWithText("Send").performClick()
        compose.onNodeWithText("1 hour").performClick()
        compose.onNodeWithText("follow where you are for 1 hour", substring = true).assertIsDisplayed()
        saveScreenshot(compose, "live-share")
        compose.onNodeWithText("Share live").performClick()
        assertEquals(listOf("once", "live:${berlin.geoUri}:${1.hours}"), calls)
    }

    @Test
    fun withoutPermissionOnlySendingOnceIsOffered() {
        show { ShareLocationContent(find = { berlin }, onSend = {}, onDismiss = {}) }
        compose.onAllNodesWithText("1 hour").assertCountEquals(0)
    }

    @Test
    fun theBannerShowsWhoSharesAndStopsOwnSharing() {
        showBanner(share("Maya"), share("Me", own = true), share("Sam", ends = now - 1))
        compose.onNodeWithText("Maya is sharing their live location").assertIsDisplayed()
        compose.onNodeWithText("Updated 2 min ago", substring = true).assertIsDisplayed()
        compose.onNodeWithText("You're sharing your live location").assertIsDisplayed()
        saveScreenshot(compose, "live-banner")
        compose.onNodeWithText("Stop").performClick()
        assertEquals(listOf("stop"), calls)
    }

    @Test
    fun severalPeopleAreListed() {
        showBanner(share("Maya"), share("Sam", location = null, updated = null))
        compose.onNodeWithText("2 people are sharing their live location").assertIsDisplayed()
        compose.onNodeWithText("View").performClick()
        compose.onNodeWithText("Live locations").assertIsDisplayed()
        compose.onNodeWithText("Waiting for the first place…").assertIsDisplayed()
    }

    @Test
    fun theBannerGoesWhenEveryoneIsDone() {
        showBanner(share("Maya", ends = now - 1))
        compose.onAllNodesWithText("live location", substring = true).assertCountEquals(0)
    }

    @Test
    fun aLiveLocationMessageSaysWhetherItStillRuns() {
        val shape = RoundedCornerShape(20.dp)
        show {
            Column {
                LocationBubble(berlin, true, shape, {}, live = LiveLocationMessage(now + 3_600_000, stopped = false), onStop = { calls += "stop" })
                LocationBubble(null, false, shape, {}, live = LiveLocationMessage(now + 3_600_000, stopped = false))
                LocationBubble(berlin, true, shape, {}, live = LiveLocationMessage(now + 3_600_000, stopped = true), onStop = { calls += "no" })
                LocationBubble(null, false, shape, {}, live = LiveLocationMessage(now - 1, stopped = false))
            }
        }
        saveScreenshot(compose, "live-bubbles")
        compose.onAllNodesWithText("Live location").assertCountEquals(2)
        compose.onAllNodesWithText("Live location ended").assertCountEquals(2)
        compose.onNodeWithText("Waiting for the first place…").assertExists()
        compose.onNodeWithText("Stop sharing").performClick()
        assertEquals(listOf("stop"), calls)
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
