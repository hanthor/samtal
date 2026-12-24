package dev.send.matrix

import android.app.Application
import android.icu.util.ULocale
import android.view.translation.TranslationCapability
import android.view.translation.TranslationManager
import android.view.translation.TranslationSpec
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowTranslationManager

/** Translations of messages, with a stand-in for the phone's translation. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class TranslationTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val locale = Locale.getDefault()

    @Before fun english() = Locale.setDefault(Locale.UK)
    @After fun restore() = Locale.setDefault(locale)

    private class StandIn(var from: List<SourceLanguage>) : MessageTranslator {
        val asked = mutableListOf<Pair<String, String>>()
        var answer = CompletableDeferred<String>()
        override suspend fun sources() = from
        override suspend fun translate(text: String, from: String): String { asked += text to from; return answer.await() }
        override fun settings() = null
    }

    private fun message(text: String, own: Boolean = false) =
        MatrixMessage("\$1", "@maya:example.org", text, own = own, timestampMillis = 0, reactions = emptyList())

    private val german = message("Guten Morgen")
    private val language = MessageLanguage { if (it.startsWith("Guten")) "de" else if (it.startsWith("Hei")) "fi" else "en" }

    @Test
    fun aMessageIsTranslatedOnceAndTheOriginalComesBack() = runTest(UnconfinedTestDispatcher()) {
        val phone = StandIn(listOf(SourceLanguage("de", ModelState.OnPhone)))
        val translations = Translations(phone, language, backgroundScope)
        assertFalse(translations.available)
        translations.load()
        assertTrue(translations.available)
        assertNull("not looked at yet", translations.from(german))
        translations.look(german)
        assertEquals("de", translations.from(german))
        translations.translate(german)
        translations.translate(german)
        assertEquals(Translation.Working, translations[german])
        assertNull(translations.shown(german))
        phone.answer.complete("Good morning")
        assertEquals("Good morning", translations.shown(german))
        assertEquals(listOf("Guten Morgen" to "de"), phone.asked)
        translations.toggle(german)
        assertNull(translations.shown(german))
        translations.translate(german)
        assertEquals("Good morning", translations.shown(german))
        assertEquals("not asked again", 1, phone.asked.size)
        assertNull("an edit is another text", translations.shown(german.copy(text = "Guten Abend")))
    }

    @Test
    fun onlyWhatThePhoneCanTranslateIsOffered() = runTest(UnconfinedTestDispatcher()) {
        val translations = Translations(StandIn(listOf(SourceLanguage("de-DE", ModelState.OnPhone))), language, backgroundScope)
        translations.load()
        for (text in listOf("Good morning", "Hei")) message(text).let { translations.look(it); assertNull(text, translations.from(it)) }
        val mine = german.copy(own = true, text = "Guten Tag")
        translations.look(mine)
        assertNull("not one's own messages", translations.from(mine))
    }

    @Test
    fun aMissingLanguageCanBeDownloadedAndTriedAgain() = runTest(UnconfinedTestDispatcher()) {
        val phone = StandIn(listOf(SourceLanguage("de", ModelState.NotDownloaded)))
        val translations = Translations(phone, language, backgroundScope)
        translations.load()
        translations.look(german)
        translations.translate(german)
        assertEquals(Translation.Failed("German isn't on this phone yet. Download it in Android's translation settings.", download = true), translations[german])
        phone.from = listOf(SourceLanguage("de", ModelState.Downloading))
        translations.translate(german)
        assertEquals(Translation.Failed("Your phone is still downloading German. Try again in a while."), translations[german])
        assertTrue("nothing was handed over", phone.asked.isEmpty())
        phone.from = listOf(SourceLanguage("de", ModelState.OnPhone))
        phone.answer.completeExceptionally(IllegalStateException("Busy"))
        translations.translate(german)
        assertEquals(Translation.Failed("Busy"), translations[german])
        phone.answer = CompletableDeferred("Good morning")
        translations.translate(german)
        assertEquals("Good morning", translations.shown(german))
    }

    // ---- With Android's own parts -----------------------------------------------------------------------------

    /** Its constructor isn't public; this is how it comes from the system. */
    private fun capability(state: Int, from: String, to: String): TranslationCapability {
        val spec = { tag: String -> TranslationSpec(ULocale.forLanguageTag(tag), TranslationSpec.DATA_FORMAT_TEXT) }
        return TranslationCapability::class.java
            .getDeclaredConstructor(Int::class.java, TranslationSpec::class.java, TranslationSpec::class.java, Boolean::class.java, Int::class.java)
            .apply { isAccessible = true }.newInstance(state, spec(from), spec(to), true, 0)
    }

    @Test
    fun thePhoneSaysWhatItCanTranslateIntoItsLanguage() {
        val capabilities = setOf(
            capability(TranslationCapability.STATE_ON_DEVICE, "de", "en"),
            capability(TranslationCapability.STATE_AVAILABLE_TO_DOWNLOAD, "fr", "en"),
            capability(TranslationCapability.STATE_DOWNLOADING, "es", "en"),
            capability(TranslationCapability.STATE_NOT_AVAILABLE, "nl", "en"),
            capability(TranslationCapability.STATE_ON_DEVICE, "de", "it"),
            capability(TranslationCapability.STATE_ON_DEVICE, "en", "de"),
            capability(TranslationCapability.STATE_ON_DEVICE, "ja", "ko"),
        )
        val expected = mapOf("de" to ModelState.OnPhone, "fr" to ModelState.NotDownloaded, "es" to ModelState.Downloading)
        assertEquals(expected, sourceLanguages(capabilities, "en-GB").associate { it.tag to it.state })

        val format = TranslationSpec.DATA_FORMAT_TEXT
        val manager = context.getSystemService(TranslationManager::class.java)
        if (manager != null) Shadow.extract<ShadowTranslationManager>(manager).setOnDeviceTranslationCapabilities(format, format, capabilities)
        assertEquals(if (manager == null) emptySet() else expected.keys, runBlocking { DeviceTranslator(context).sources() }.map { it.tag }.toSet())
    }

    @Test
    fun aPhoneWithoutTranslationHasNoLanguages() = assertEquals(emptyList<SourceLanguage>(), runBlocking { DeviceTranslator(context).sources() })
}
