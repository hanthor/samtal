package dev.send.matrix

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The opening screen: morphing shapes while connecting, error under them when there is one. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class ConnectingPaneTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun connectingShowsTheShapes() {
        compose.setContent { SendTheme { ConnectingPane("") } }
        compose.onNodeWithContentDescription("Connecting").assertIsDisplayed()
        compose.onNodeWithText("Connecting to Matrix…").assertIsDisplayed()
        saveScreenshot(compose, "connecting")
    }

    @Test
    fun connectingShowsTheError() {
        compose.setContent { SendTheme { ConnectingPane("No route to host") } }
        compose.onNodeWithText("No route to host").assertIsDisplayed()
    }
}
