package dev.send.matrix

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every language in `res/values-*`: its texts take their values, and pages with long ones still draw. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class LanguagesTest(private val language: String, private val settings: String) {
    @get:Rule
    val compose = createComposeRule()

    /** Values for the most any text takes. */
    private val values = arrayOf<Any>("a%b", "c", "d", "e")

    @Test
    fun everyTextTakesItsValues() {
        RuntimeEnvironment.setQualifiers("+$language")
        val context = RuntimeEnvironment.getApplication()
        val english = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) })
        for (field in R.string::class.java.fields) {
            val id = field.getInt(null)
            val expected = english.getString(id)
            val said = context.getString(id)
            assertEquals("${field.name} names other values: $said", placeholders(expected), placeholders(said))
            if (placeholders(said).isNotEmpty()) str(id, *values)
        }
        for (field in R.plurals::class.java.fields) for (count in listOf(0, 1, 2, 3, 5, 11, 21, 22, 25, 100, 1_000_000)) {
            val said = plural(field.getInt(null), count, *values)
            assertTrue("${field.name} doesn't say $count: $said", "$count" in said)
        }
    }

    @Test
    fun settings() {
        show {
            SettingsScreen(
                notificationSummary = str(R.string.background_sync_only), onNotifications = {}, sounds = true, onSounds = {}, theme = ThemeChoice.System, onTheme = {},
                linkPreviews = true, onLinkPreviews = {}, securitySummary = str(R.string.device_verified), onSecurity = {}, onDevices = {}, onBlocked = {},
                onArchived = {}, onAbout = {}, onBack = {}, onBubbles = {},
            )
        }
        compose.onNodeWithText(settings).assertIsDisplayed()
        compose.onNodeWithText(str(R.string.language)).performScrollTo().assertIsDisplayed()
        saveScreenshot(compose, "$language-settings")
    }

    @Test
    fun signIn() {
        show {
            SignInScreen(
                homeserver = "@maya:example.org", onHomeserver = {}, user = "", onUser = {}, password = "", onPassword = {}, busy = false, error = "",
                onCancel = {}, ssoPending = false, onCancelSso = {}, onQrLogin = {}, onSsoLogin = {}, onLogin = {}, onLeave = {},
            )
        }
        compose.onNodeWithText(str(R.string.scan_qr_code)).assertIsDisplayed()
        saveScreenshot(compose, "$language-sign-in")
    }

    @Test
    fun chatTheme() {
        show { ChatThemeScreen(ChatLook(ChatTheme.Rose, "Sunset"), photos = null, onApply = {}, onBack = {}) }
        compose.onNodeWithText(str(R.string.chat_theme)).assertIsDisplayed()
        saveScreenshot(compose, "$language-theme")
    }

    private fun show(content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("+$language")
        compose.setContent { SendTheme { content() } }
        compose.waitForIdle()
    }

    private fun placeholders(text: String) = Regex("""%\d\$[sd]""").findAll(text).map { it.value }.toSortedSet()

    companion object {
        /** Each with its word for Settings: a language that isn't there would show the English one. */
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun languages(): List<Array<String>> = listOf(
            arrayOf("en", "Settings"), arrayOf("de", "Einstellungen"), arrayOf("ru", "Настройки"), arrayOf("zh-rCN", "设置"), arrayOf("fr", "Paramètres"), arrayOf("sv", "Inställningar"),
        )
    }
}
