package dev.send.matrix

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Shared places on real street maps: MapLibre's native part and OpenFreeMap, which only a device can try. */
class StreetMapUiTest {
    @get:Rule val composeRule = createComposeRule()

    private val now = System.currentTimeMillis()
    private val berlin = SharedLocation(52.5163, 13.3777, 12.0)

    private fun mapServiceAnswers() = try {
        val connection = URL("https://tiles.openfreemap.org/styles/liberty").openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        try { connection.responseCode == HttpURLConnection.HTTP_OK } finally { connection.disconnect() }
    } catch (_: java.io.IOException) {
        false
    }

    @Test
    fun theLiveMapShowsStreetsUnderThePeople() {
        val maya = LiveShare("@maya:example.org", "Maya", false, berlin, now, now + 3_600_000)
        val me = LiveShare("@me:example.org", "Me", true, berlin.copy(latitude = 52.5186, longitude = 13.3761), now, now + 3_600_000)
        composeRule.setContent {
            SendTheme(ThemeChoice.Light) { CompositionLocalProvider(LocalStreetMaps provides true) { Surface { LiveLocationContent(listOf(maya, me), now, {}, null) } } }
        }
        composeRule.onNodeWithText("Maya").assertIsDisplayed()
        awaitStreets(1)
        composeRule.auditShot("street-map-live")
    }

    @Test
    fun cardsInTheTimelineShowStreets() {
        composeRule.setContent {
            SendTheme(ThemeChoice.Dark) {
                CompositionLocalProvider(LocalStreetMaps provides true) {
                    Column {
                        LocationBubble(berlin, true, RoundedCornerShape(20.dp), {})
                        LocationBubble(berlin.copy(longitude = 13.4094), false, RoundedCornerShape(20.dp), {}, live = LiveLocationMessage(now + 3_600_000, stopped = false), senderName = "Maya")
                    }
                }
            }
        }
        composeRule.onNodeWithText("Maya's location").assertIsDisplayed()
        awaitStreets(2)
        composeRule.auditShot("street-map-cards")
    }

    private fun awaitStreets(maps: Int) {
        assumeTrue("OpenFreeMap can't be reached from here", mapServiceAnswers())
        composeRule.waitUntil(60_000) { composeRule.onAllNodesWithText(MAP_CREDIT).fetchSemanticsNodes().size == maps }
    }
}
