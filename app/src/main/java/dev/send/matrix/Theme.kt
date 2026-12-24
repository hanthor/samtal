package dev.send.matrix

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

// Samtal's own palette, plum with peach accents: Material's tonal scheme for the launcher icon's plum (#7A3158), which is
// itself the light theme's primary colour. Samtal follows the wallpaper, as Android's own apps do, and uses this palette
// once Settings → Wallpaper colors is off; docs/accessibility.md lists the contrast of every text pair and
// ThemeContrastTest checks them.
internal val PlumLightColors = lightColorScheme(
    primary = Color(0xFF7A3158),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFD8E7),
    onPrimaryContainer = Color(0xFF6D3351),
    inversePrimary = Color(0xFFFEB0D3),
    secondary = Color(0xFF725762),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFDD9E7),
    onSecondaryContainer = Color(0xFF59404B),
    tertiary = Color(0xFF7F5539),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDBC7),
    onTertiaryContainer = Color(0xFF643E24),
    surface = Color(0xFFFFF8F8),
    onSurface = Color(0xFF21191C),
    surfaceVariant = Color(0xFFF1DEE4),
    onSurfaceVariant = Color(0xFF504348),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFF0F4),
    surfaceContainer = Color(0xFFFAEAEE),
    surfaceContainerHigh = Color(0xFFF4E4E8),
    surfaceContainerHighest = Color(0xFFEEDFE3),
    surfaceDim = Color(0xFFE5D6DA),
    surfaceBright = Color(0xFFFFF8F8),
    background = Color(0xFFFFF8F8),
    onBackground = Color(0xFF21191C),
    outline = Color(0xFF827378),
    outlineVariant = Color(0xFFD4C2C8),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A),
    inverseSurface = Color(0xFF372E31),
    inverseOnSurface = Color(0xFFFCEDF1),
)

internal val PlumDarkColors = darkColorScheme(
    primary = Color(0xFFFEB0D3),
    onPrimary = Color(0xFF521D3A),
    primaryContainer = Color(0xFF6D3351),
    onPrimaryContainer = Color(0xFFFFD8E7),
    inversePrimary = Color(0xFF7A3158),
    secondary = Color(0xFFE0BDCB),
    onSecondary = Color(0xFF412A34),
    secondaryContainer = Color(0xFF59404B),
    onSecondaryContainer = Color(0xFFFDD9E7),
    tertiary = Color(0xFFF2BB99),
    onTertiary = Color(0xFF4A2810),
    tertiaryContainer = Color(0xFF643E24),
    onTertiaryContainer = Color(0xFFFFDBC7),
    surface = Color(0xFF191114),
    onSurface = Color(0xFFEEDFE3),
    surfaceVariant = Color(0xFF504348),
    onSurfaceVariant = Color(0xFFD4C2C8),
    surfaceContainerLowest = Color(0xFF130C0F),
    surfaceContainerLow = Color(0xFF21191C),
    surfaceContainer = Color(0xFF251D21),
    surfaceContainerHigh = Color(0xFF30282B),
    surfaceContainerHighest = Color(0xFF3B3236),
    surfaceDim = Color(0xFF191114),
    surfaceBright = Color(0xFF40373A),
    background = Color(0xFF191114),
    onBackground = Color(0xFFEEDFE3),
    outline = Color(0xFF9D8D92),
    outlineVariant = Color(0xFF504348),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFEEDFE3),
    inverseOnSurface = Color(0xFF372E31),
)

/** Google Sans Flex, the typeface Messages uses (SIL OFL 1.1); scripts it lacks fall back to the system's fonts. */
private val GoogleSans = FontFamily(
    Font(R.font.google_sans_flex_regular, FontWeight.Normal),
    Font(R.font.google_sans_flex_medium, FontWeight.Medium),
    Font(R.font.google_sans_flex_bold, FontWeight.Bold),
)

/** Messages sets its text without extra tracking, and its titles in regular or medium weight. */
internal val SendTypography = Typography().run {
    fun TextStyle.sans(size: TextUnit = fontSize, line: TextUnit = lineHeight, weight: FontWeight? = fontWeight) =
        copy(fontFamily = GoogleSans, fontSize = size, lineHeight = line, fontWeight = weight, letterSpacing = 0.sp)
    Typography(
        displayLarge = displayLarge.sans(),
        displayMedium = displayMedium.sans(),
        displaySmall = displaySmall.sans(),
        headlineLarge = headlineLarge.sans(),
        headlineMedium = headlineMedium.sans(),
        headlineSmall = headlineSmall.sans(),
        titleLarge = titleLarge.sans(),
        titleMedium = titleMedium.sans(),
        titleSmall = titleSmall.sans(),
        bodyLarge = bodyLarge.sans(),
        bodyMedium = bodyMedium.sans(),
        bodySmall = bodySmall.sans(),
        labelLarge = labelLarge.sans(),
        labelMedium = labelMedium.sans(),
        labelSmall = labelSmall.sans(),
    )
}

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
