package dev.send.matrix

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

/** The rules behind chat themes, muting for a time, shared places and contacts, large emoji and full-screen effects. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class ChatFeaturesTest {
    private val now = 1_000_000L

    @Test
    fun chatSettingsSurviveTheRoundTripWithoutEndedMutes() {
        val settings = mapOf(
            "!a:x" to ChatSettings(theme = "Teal"),
            "!b:x" to ChatSettings(mutedUntilMillis = now + 1),
            "!c:x" to ChatSettings(mutedUntilMillis = now - 1),
            "!d:x" to ChatSettings(mutedUntilMillis = MUTE_FOREVER),
            "!e:x" to ChatSettings(translate = TranslateOffer.Always),
            "!f:x" to ChatSettings(theme = "Rose", translate = TranslateOffer.Never),
        )
        assertEquals(settings - "!c:x", parseChatSettings(chatSettingsJson(settings, now), now))
    }

    @Test
    fun chatSettingsReadFromParsedAccountDataMatchTheText() {
        // The server's copy arrives already parsed; reading it must not need it turned back into text.
        val json = chatSettingsJson(mapOf("!a:x" to ChatSettings(theme = "Teal", mutedUntilMillis = now + 1)), now)
        assertEquals(parseChatSettings(json, now), parseChatSettings(org.json.JSONObject(json), now))
        assertEquals(emptyMap<String, ChatSettings>(), parseChatSettings(null as org.json.JSONObject?, now))
        assertEquals(emptyMap<String, ChatSettings>(), parseChatSettings(org.json.JSONObject("{}"), now))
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
    fun timedMutesEnd() {
        assertTrue(ChatSettings(mutedUntilMillis = now + 1).mutedAt(now))
        assertFalse(ChatSettings(mutedUntilMillis = now).mutedAt(now))
        assertFalse(ChatSettings().mutedAt(now))
        assertEquals(now + 3_600_000, MuteForChoice.entries.first().until(now))
        assertEquals(MUTE_FOREVER, MuteForChoice.entries.last().until(now))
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
        // Plain words take the shortcut past the emoji machinery; a variation selector still counts.
        for (text in listOf("hello", "see you at five!", "a+b=c")) assertEquals(text, 0, jumboEmoji(text))
        assertEquals(1, jumboEmoji("©️"))
        assertEquals(1, jumboEmoji("1️⃣"))
        assertEquals(1, jumboEmoji("#️⃣"))
    }

    @Test
    fun onlyTextThatCouldHoldALinkIsSearchedForOne() {
        // Plain words and a sentence's full stop cannot hold a web link, so they are not searched.
        for (text in listOf("", "ok thanks", "See you at five.", "Wait... really?", "call me at home")) {
            assertFalse(text, mayContainLink(text))
            assertEquals(text, emptyList<TextLink>(), findLinks(text))
        }
        // Anything that could hold one is searched exactly as before, scheme or dotted host alike.
        for (text in listOf("see example.com/x", "www.example.org", "go to https://localhost:8080/a", "meet at 5.30")) {
            assertTrue(text, mayContainLink(text))
        }
        assertEquals(listOf("http://example.com/x"), findLinks("see example.com/x").map { it.url })
        assertEquals(listOf("https://example.org/a"), findLinks("see https://example.org/a now").map { it.url })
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
    fun onlyANewestMessageThatJustArrivedHasAnEffect() {
        fun message(id: String, text: String, at: Long) =
            MatrixMessage(id = id, sender = "@maya:example.org", text = text, own = false, timestampMillis = at, reactions = emptyList())
        val watcher = ScreenEffectWatcher(openedAt = 1_000)
        val old = message("\$1", "Happy Birthday!", at = 500)
        // What was there when the conversation opened stays still, however festive.
        assertNull(watcher.onMessages(listOf(old)))
        // Older history paged in above it is not the newest message.
        assertNull(watcher.onMessages(listOf(message("\$0", "Happy Birthday!", at = 400), old)))
        val fresh = message("\$2", "Happy Birthday!", at = 1_500)
        assertEquals("\$2" to ScreenEffect.Balloons, watcher.onMessages(listOf(old, fresh)))
        // The same list again (a reaction, a receipt) doesn't play it twice.
        assertNull(watcher.onMessages(listOf(old, fresh)))
        // Nor does deleting what came after it.
        val after = message("\$3", "thanks", at = 1_600)
        assertNull(watcher.onMessages(listOf(old, fresh, after)))
        assertNull(watcher.onMessages(listOf(old, fresh)))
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
