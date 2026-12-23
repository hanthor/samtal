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

// Static palette measured from Google Messages on the comparison emulator (cool neutral surfaces, periwinkle accents,
// pink voice button). Messages does not follow the wallpaper there; Send does, as Android's own apps do, and uses this
// palette once Settings → Wallpaper colors is off. Tokens Messages doesn't show
// come from the same tonal scheme (seed #495D92) instead of M3's purple baseline, so dark and light stay one family;
// docs/accessibility.md lists the contrast of every text pair and ThemeContrastTest checks them.
internal val GoogleLightColors = lightColorScheme(
    primary = Color(0xFF495D92),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDAE2FF),
    onPrimaryContainer = Color(0xFF00184A),
    inversePrimary = Color(0xFFB2C5FF),
    secondary = Color(0xFF585E71),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDDE2F9),
    onSecondaryContainer = Color(0xFF151B2C),
    tertiary = Color(0xFF735471),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFED6F9),
    onTertiaryContainer = Color(0xFF2B122B),
    surface = Color(0xFFFAF8FF),
    onSurface = Color(0xFF1A1B21),
    surfaceVariant = Color(0xFFE1E2EC),
    onSurfaceVariant = Color(0xFF45464F),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F3FA),
    surfaceContainer = Color(0xFFEEEDF4),
    surfaceContainerHigh = Color(0xFFE8E7EF),
    surfaceContainerHighest = Color(0xFFE2E2E9),
    surfaceDim = Color(0xFFDAD9E0),
    surfaceBright = Color(0xFFFAF8FF),
    background = Color(0xFFFAF8FF),
    onBackground = Color(0xFF1A1B21),
    outline = Color(0xFF757680),
    outlineVariant = Color(0xFFC5C6D0),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A),
    inverseSurface = Color(0xFF2F3036),
    inverseOnSurface = Color(0xFFF1F0F7),
)

internal val GoogleDarkColors = darkColorScheme(
    primary = Color(0xFFB2C5FF),
    onPrimary = Color(0xFF182E60),
    primaryContainer = Color(0xFF304578),
    onPrimaryContainer = Color(0xFFDAE2FF),
    inversePrimary = Color(0xFF495D92),
    secondary = Color(0xFFC0C6DD),
    onSecondary = Color(0xFF2A3042),
    secondaryContainer = Color(0xFF404659),
    onSecondaryContainer = Color(0xFFDDE2F9),
    tertiary = Color(0xFFE1BBDC),
    onTertiary = Color(0xFF422741),
    tertiaryContainer = Color(0xFF5A3D58),
    onTertiaryContainer = Color(0xFFFED6F9),
    surface = Color(0xFF121318),
    onSurface = Color(0xFFE2E2E9),
    surfaceVariant = Color(0xFF45464F),
    onSurfaceVariant = Color(0xFFC5C6D0),
    surfaceContainerLowest = Color(0xFF0D0E13),
    surfaceContainerLow = Color(0xFF1A1B21),
    surfaceContainer = Color(0xFF1E1F25),
    surfaceContainerHigh = Color(0xFF282A2F),
    surfaceContainerHighest = Color(0xFF33343A),
    surfaceDim = Color(0xFF121318),
    surfaceBright = Color(0xFF38393F),
    background = Color(0xFF121318),
    onBackground = Color(0xFFE2E2E9),
    outline = Color(0xFF8F909A),
    outlineVariant = Color(0xFF45464F),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFE2E2E9),
    inverseOnSurface = Color(0xFF2F3036),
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
    if (!wallpaper) return if (dark) GoogleDarkColors else GoogleLightColors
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
