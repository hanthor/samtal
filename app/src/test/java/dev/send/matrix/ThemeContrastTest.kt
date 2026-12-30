package dev.send.matrix

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every text and icon colour pair Send draws meets WCAG AA in both palettes (docs/accessibility.md). */
class ThemeContrastTest {
    private fun contrast(a: Color, b: Color): Double {
        val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun check(palette: String, colors: ColorScheme) {
        fun atLeast(minimum: Double, name: String, foreground: Color, background: Color) {
            val ratio = contrast(foreground, background)
            println("%s %s %.2f".format(palette, name, ratio))
            assertTrue("$palette $name is only %.2f:1".format(ratio), ratio >= minimum)
        }
        with(colors) {
            atLeast(4.5, "text on the sheet", onSurface, surface)
            atLeast(4.5, "secondary text on the sheet", onSurfaceVariant, surface)
            atLeast(4.5, "text on incoming bubbles", onSurface, surfaceContainer)
            atLeast(4.5, "secondary text on incoming bubbles", onSurfaceVariant, surfaceContainer)
            atLeast(4.5, "secondary text on selected rows", onSurfaceVariant, surfaceContainerHigh)
            atLeast(4.5, "text on own bubbles", onPrimaryContainer, primaryContainer)
            atLeast(4.5, "links on incoming bubbles", primary, surfaceContainer)
            atLeast(4.5, "links on own bubbles", primary, primaryContainer)
            atLeast(4.5, "accent text on the sheet", primary, surface)
            atLeast(4.5, "filled buttons", onPrimary, primary)
            atLeast(4.5, "chosen panel tab", onSecondary, secondary)
            atLeast(4.5, "other panel tabs", onSurface, surfaceContainerLowest)
            atLeast(4.5, "tonal buttons", onSecondaryContainer, secondaryContainer)
            atLeast(4.5, "voice button", onTertiaryContainer, tertiaryContainer)
            atLeast(4.5, "errors on the sheet", error, surface)
            atLeast(4.5, "error banner", onErrorContainer, errorContainer)
        }
    }

    @Test fun lightPaletteMeetsAa() = check("light", PlumLightColors)

    @Test fun chatThemesMeetAa() = ChatTheme.entries.forEach {
        check("light $it", it.over(PlumLightColors))
        check("dark $it", it.over(PlumDarkColors))
    }

    @Test fun ownBubblesTakeTheAccentInTheLightThemeOnly() {
        assertEquals(PlumLightColors.inversePrimary, ChatTheme.Default.over(PlumLightColors).primaryContainer)
        assertEquals(PlumDarkColors.primaryContainer, ChatTheme.Default.over(PlumDarkColors).primaryContainer)
        // The reply snippet is drawn at 85% on its card, which is 8% of the text colour over the bubble.
        val own = ChatTheme.Default.over(PlumLightColors)
        val card = own.onPrimaryContainer.copy(alpha = 0.08f).compositeOver(own.primaryContainer)
        val snippet = own.onPrimaryContainer.copy(alpha = 0.85f).compositeOver(card)
        assertTrue(contrast(snippet, card) >= 4.5)
    }

    @Test fun darkPaletteMeetsAa() = check("dark", PlumDarkColors)
}
