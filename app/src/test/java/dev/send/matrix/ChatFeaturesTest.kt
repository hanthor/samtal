package dev.send.matrix

import android.app.Application
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The rules behind chat themes, snoozing, shared places and contacts, large emoji and full-screen effects. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatFeaturesTest {
    private val now = 1_000_000L

    @Test
    fun chatSettingsSurviveTheRoundTripWithoutEndedSnoozes() {
        val settings = mapOf(
            "!a:x" to ChatSettings(theme = "Teal"),
            "!b:x" to ChatSettings(snoozedUntilMillis = now + 1),
            "!c:x" to ChatSettings(snoozedUntilMillis = now - 1),
            "!d:x" to ChatSettings(snoozedUntilMillis = SNOOZE_FOREVER),
            "!e:x" to ChatSettings(translate = TranslateOffer.Always),
            "!f:x" to ChatSettings(theme = "Rose", translate = TranslateOffer.Never),
        )
        assertEquals(settings - "!c:x", parseChatSettings(chatSettingsJson(settings, now), now))
    }

    @Test
    fun unreadableChatSettingsCountAsNone() {
        for (json in listOf(null, "", "not json", "{}", """{"rooms":[]}""", """{"rooms":{"!a:x":7}}""")) {
            assertEquals(json, emptyMap<String, ChatSettings>(), parseChatSettings(json, now))
        }
    }

    @Test
    fun unknownThemesFallBackToTheDefault() {
        assertEquals(ChatTheme.Default, ChatTheme.of("Tartan"))
        assertEquals(ChatTheme.Default, ChatTheme.of(null))
        assertEquals(ChatTheme.Rose, ChatTheme.of("Rose"))
    }

    @Test
    fun snoozesEnd() {
        assertTrue(ChatSettings(snoozedUntilMillis = now + 1).snoozedAt(now))
        assertFalse(ChatSettings(snoozedUntilMillis = now).snoozedAt(now))
        assertFalse(ChatSettings().snoozedAt(now))
        assertEquals(now + 3_600_000, SnoozeChoice.entries.first().until(now))
        assertEquals(SNOOZE_FOREVER, SnoozeChoice.entries.last().until(now))
    }

    @Test
    fun geoUrisAreReadAndWritten() {
        val place = checkNotNull(parseGeoUri("geo:52.52,-13.405;u=12"))
        assertEquals(52.52, place.latitude, 1e-9)
        assertEquals(-13.405, place.longitude, 1e-9)
        assertEquals(place, parseGeoUri(place.geoUri))
        assertEquals(1.0, checkNotNull(parseGeoUri("geo:1,2,30?z=4")).latitude, 0.0)
        for (bad in listOf("", "geo:", "geo:1", "geo:91,0", "geo:0,181", "geo:x,y", "https://example.org", "geo:NaN,0")) assertNull(bad, parseGeoUri(bad))
    }

    @Test
    fun contactCardsEscapeWhatVCardsReserve() {
        val card = vCard("Maya; Chen, \\ Ltd\nEND:VCARD", "+49 30 1234")
        assertTrue(card, card.startsWith("BEGIN:VCARD\r\n") && card.trimEnd().endsWith("END:VCARD"))
        assertTrue(card, "Maya\\; Chen\\, \\\\ Ltd\\nEND:VCARD" in card)
        assertEquals("a name can't end the card early", 1, card.lines().count { it == "END:VCARD" })
        assertTrue(isContactCard("text/vcard", "x"))
        assertTrue(isContactCard(null, "Maya.vcf"))
        assertFalse(isContactCard("text/plain", "notes.txt"))
    }

    @Test
    fun onlyAFewEmojiAloneAreLarge() {
        assertEquals(1, jumboEmoji("👍🏽"))
        assertEquals(1, jumboEmoji("❤️"))
        assertEquals(2, jumboEmoji(" 🎉 🥳 "))
        assertEquals(3, jumboEmoji("👨‍👩‍👧🇩🇪😀"))
        for (text in listOf("", "1", "123", "ok 👍", "😀😀😀😀", "©", "#")) assertEquals(text, 0, jumboEmoji(text))
    }

    @Test
    fun festiveMessagesHaveEffects() {
        assertEquals(ScreenEffect.Balloons, screenEffectFor("Happy Birthday, Sam!"))
        assertEquals(ScreenEffect.Fireworks, screenEffectFor("happy new year"))
        assertEquals(ScreenEffect.Confetti, screenEffectFor("🎉"))
        assertEquals(ScreenEffect.Hearts, screenEffectFor("Love you"))
        for (text in listOf("See you 🎉 later", "I love your coat", "Dinner?", "")) assertNull(text, screenEffectFor(text))
    }

    @Test
    fun zoomChangesOnlyText() {
        with(ZoomedTextDensity(Density(2f, 1f), 1.5f)) {
            assertEquals(30f, 10.sp.toPx(), 0.01f)
            assertEquals(20f, 10.dp.toPx(), 0.01f)
            assertEquals(10f, 10.sp.toDp().toSp().value, 0.01f)
        }
    }
}
