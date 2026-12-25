package dev.send.matrix

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/** Google Sans Flex, the typeface Messages uses (SIL OFL 1.1); scripts it lacks fall back to the system's fonts. */
internal val GoogleSans = FontFamily(
    Font(R.font.google_sans_flex_regular, FontWeight.Normal),
    Font(R.font.google_sans_flex_medium, FontWeight.Medium),
    Font(R.font.google_sans_flex_bold, FontWeight.Bold),
)

/** Whether Send draws dark: Settings → Choose theme, or the system's night mode for "System default". */
@Composable
internal fun sendDarkTheme(theme: ThemeChoice? = null): Boolean {
    val context = LocalContext.current
    val saved by remember(context) { SendSettings.get(context) }.theme.collectAsState()
    return when (theme ?: saved) {
        ThemeChoice.Light -> false
        ThemeChoice.Dark -> true
        ThemeChoice.System -> isSystemInDarkTheme()
    }
}

/** The phone's palette (Material You), or Send's own where Settings → Wallpaper colors is off. */
@Composable
internal fun sendColors(dark: Boolean): ColorScheme {
    val context = LocalContext.current
    val wallpaper by remember(context) { SendSettings.get(context) }.wallpaperColors.collectAsState()
    if (!wallpaper) return if (dark) PlumDarkColors else PlumLightColors
    // The phone's palette also follows its contrast setting; a new configuration comes with every change.
    val configuration = LocalConfiguration.current
    return remember(context, configuration, dark) { if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context) }
}

/** Send's colours and type; [theme] overrides the saved choice (fixtures), null follows Settings. */
@Composable
internal fun SendTheme(theme: ThemeChoice? = null, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = sendColors(sendDarkTheme(theme)),
        typography = SendTypography,
        content = content,
    )
}
