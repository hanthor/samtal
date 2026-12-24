package dev.send.matrix

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowTextToSpeech

/** Reading messages aloud, with a voice that says what it is told and stops when the test lets it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class ReadAloudTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val locale = Locale.getDefault()

    @Before fun english() = Locale.setDefault(Locale.UK)
    @After fun restore() {
        Locale.setDefault(locale)
        ShadowTextToSpeech.reset()
    }

    private class StandInVoice(val voices: List<SpeechVoice> = listOf(SpeechVoice("local", "en-GB", online = false))) : ReadingVoice {
        val begun = mutableListOf<String>()
        var saying = CompletableDeferred<Unit>()
        var closed = false
        override val available = true
        override val engine = "Some engine"
        override suspend fun connect() = Unit
        override fun choose(language: String) = readingVoice(language, voices, null)
        override suspend fun say(text: String, voice: VoiceChoice) {
            begun += text
            saying.await()
        }
        override fun close() { closed = true }
        /** The sentence is over; the next one waits again. */
        fun said() { saying.also { saying = CompletableDeferred() }.complete(Unit) }
    }

    private class StandInSound(var free: Boolean = true) : ReadingSound {
        var tell: ((SoundChange) -> Unit)? = null
        override fun take(changed: (SoundChange) -> Unit): Boolean { if (free) tell = changed; return free }
        override fun release() { tell = null }
    }

    private fun TestScope.reader(voice: ReadingVoice, sound: ReadingSound = StandInSound(), language: MessageLanguage = MessageLanguage { null }) =
        ReadAloud(voice, sound, language, backgroundScope)

    private val two = listOf(SpokenMessage("a", "First. Second."), SpokenMessage("b", "Third", speaker = "Sam"))

    @Test
    fun messagesAreReadInTurnAndTheSoundIsGivenBack() = runTest(UnconfinedTestDispatcher()) {
        val voice = StandInVoice()
        val sound = StandInSound()
        val reader = reader(voice, sound)
        reader.start(two)
        assertEquals(Reading("a", playing = true), reader.reading)
        repeat(2) { voice.said() }
        assertEquals(Reading("b", playing = true), reader.reading)
        repeat(2) { voice.said() }
        assertEquals(listOf("First.", "Second.", "Sam", "Third"), voice.begun)
        assertNull(reader.reading)
        assertNull("the sound is free again", sound.tell)
        assertEquals("", reader.problem)
    }

    @Test
    fun readingGoesOnFromTheSentenceItWasPausedIn() = runTest(UnconfinedTestDispatcher()) {
        val voice = StandInVoice()
        val sound = StandInSound()
        val reader = reader(voice, sound)
        reader.start(two)
        voice.said()
        reader.pause()
        assertEquals(Reading("a", playing = false), reader.reading)
        assertNull("others may play meanwhile", sound.tell)
        voice.said()
        assertEquals("nothing is said while paused", listOf("First.", "Second."), voice.begun)
        reader.resume()
        assertEquals(listOf("First.", "Second.", "Second."), voice.begun)
        reader.stop()
        assertNull(reader.reading)
        reader.resume()
        assertNull("stopped is stopped", reader.reading)
    }

    @Test
    fun itWaitsForOtherVoicesButNotWhenPausedByHand() = runTest(UnconfinedTestDispatcher()) {
        val voice = StandInVoice()
        val sound = StandInSound()
        val reader = reader(voice, sound)
        reader.start(two)
        val phone = checkNotNull(sound.tell)
        phone(SoundChange.Wait)
        assertEquals(Reading("a", playing = false), reader.reading)
        phone(SoundChange.GoOn)
        assertEquals(Reading("a", playing = true), reader.reading)
        reader.pause()
        phone(SoundChange.GoOn)
        assertEquals(Reading("a", playing = false), reader.reading)
        reader.resume()
        checkNotNull(sound.tell)(SoundChange.Stop)
        assertNull(reader.reading)
    }

    @Test
    fun nothingIsReadWhileTheSoundIsTaken() = runTest(UnconfinedTestDispatcher()) {
        val voice = StandInVoice()
        val reader = reader(voice, StandInSound(free = false))
        reader.start(two)
        assertNull(reader.reading)
        assertTrue(voice.begun.isEmpty())
        assertEquals("Something else is using the phone's sound. Try again after it.", reader.problem)
    }

    @Test
    fun anOnlineVoiceNeedsAYesFirst() = runTest(UnconfinedTestDispatcher()) {
        val voice = StandInVoice(listOf(SpeechVoice("cloud", "en-GB", online = true)))
        val reader = reader(voice)
        reader.start(two)
        assertTrue("nothing went out", voice.begun.isEmpty())
        assertNull(reader.reading)
        assertEquals("Some engine", reader.question?.engine)
        reader.answer(false)
        assertNull(reader.question)
        assertTrue(voice.begun.isEmpty())
        reader.start(two)
        reader.answer(true)
        assertEquals(listOf("First."), voice.begun)
        reader.start(two)
        assertNull("asked once", reader.question)
    }

    @Test
    fun aLanguageWithoutAVoiceIsLeftOutAndSaidSo() = runTest(UnconfinedTestDispatcher()) {
        val voice = StandInVoice()
        val reader = reader(voice, language = { if (it.startsWith("Guten")) "de" else null })
        val german = SpokenMessage("de", "Guten Morgen")
        reader.start(listOf(german))
        assertNull(reader.reading)
        assertTrue(reader.problem.startsWith("This phone has no voice for German."))
        reader.start(listOf(german, SpokenMessage("en", "Morning")))
        voice.said()
        assertEquals(listOf("Morning"), voice.begun)
        assertTrue(reader.problem.startsWith("This phone has no voice for German."))
    }

    @Test
    fun voicesThatNeedNoNetworkComeFirst() {
        val voices = listOf(
            SpeechVoice("us-cloud", "en-GB", online = true, quality = 500),
            SpeechVoice("us", "en-US", online = false, quality = 400),
            SpeechVoice("gb-missing", "en-GB", online = false, installed = false),
            SpeechVoice("gb", "eng-GB", online = false, quality = 300),
            SpeechVoice("de-cloud", "de-DE", online = true),
        )
        assertEquals("us", readingVoice("en-US", voices, null)?.name)
        assertEquals("the one chosen in Android's settings", "us", readingVoice("en-GB", voices, "us")?.name)
        assertEquals("unless it is online", false, readingVoice("en-GB", voices, "us-cloud")?.online)
        assertEquals(VoiceChoice("de-cloud", "de-DE", online = true), readingVoice("de", voices, null))
        assertNull(readingVoice("nl", voices, null))
        assertTrue("three-letter codes", sameLanguage("eng-GB", "en"))
    }

    @Test
    fun sentencesAreReadOnTheirOwnAndLinksByTheirSite() {
        assertEquals(listOf("Look at this.", "Go!"), spokenSentences("Look at this. Go!", Locale.UK))
        assertEquals(listOf("It's at example.org then."), spokenSentences("It's at https://www.example.org/a/very/long?address=1 then.", Locale.UK))
        assertEquals(listOf("aaaa", "aa"), spokenSentences("aaaaaa", Locale.UK, limit = 4))
        assertTrue(spokenSentences("  \n", Locale.UK).isEmpty())
    }

    @Test
    fun groupsAreReadWithNames() {
        fun message(id: String, who: String, text: String) = MatrixMessage(id, "@$who:example.org", text, own = false, timestampMillis = 0, reactions = emptyList(), senderName = who)
        val messages = listOf(message("1", "Sam", "One"), message("2", "Sam", "Two"), message("3", "Maya", "").copy(deleted = true), message("4", "Maya", "Four"))
        assertEquals(listOf(SpokenMessage("1", "One", "Sam"), SpokenMessage("2", "Two"), SpokenMessage("4", "Four", "Maya")), spokenMessages(messages, nameSpeakers = true))
        assertEquals(listOf(null, null, null), spokenMessages(messages, nameSpeakers = false).map { it.speaker })
    }

    // ---- With Android's own parts -----------------------------------------------------------------------------

    @Test
    fun thePhonesEngineReadsWithAnOfflineVoice() {
        ShadowTextToSpeech.addVoice(Voice("cloud", Locale.UK, Voice.QUALITY_VERY_HIGH, Voice.LATENCY_NORMAL, true, emptySet()))
        ShadowTextToSpeech.addVoice(Voice("local", Locale.UK, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, emptySet()))
        val scope = TestScope(UnconfinedTestDispatcher())
        val voice = DeviceVoice(context)
        val connecting = scope.async { voice.connect() }
        val engine = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        repeat(50) { if (!connecting.isCompleted) { Thread.sleep(20); ShadowLooper.idleMainLooper(); scope.testScheduler.runCurrent() } }
        assertTrue("connected", connecting.isCompleted)
        val chosen = checkNotNull(voice.choose("en-GB"))
        assertEquals(VoiceChoice("local", "en-GB", online = false), chosen)
        val saying = scope.async { voice.say("Hello", chosen) }
        assertEquals("Hello", engine.lastSpokenText)
        assertEquals("local", engine.currentVoice?.name)
        ShadowLooper.idleMainLooper()
        assertTrue("finished with the engine", saying.isCompleted)
        voice.close()
        assertTrue(engine.isShutdown)
    }

    @Test
    fun aPhoneWithoutASpeechEngineDoesNotOfferIt() = assertFalse(DeviceVoice(context).available)

    @Test
    fun unpluggedHeadphonesAndCallsStopIt() {
        val changes = mutableListOf<SoundChange>()
        val sound = DeviceSound(context)
        assertTrue(sound.take { changes += it })
        assertNotNull(shadowOf(audio).lastAudioFocusRequest)
        context.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(SoundChange.Stop), changes)
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(SoundChange.Stop, SoundChange.Stop), changes)
        assertFalse("not during a call", sound.take { changes += it })
        audio.mode = AudioManager.MODE_NORMAL
        assertTrue(sound.take { changes += it })
        val focus = shadowOf(audio).lastAudioFocusRequest.listener
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(listOf(SoundChange.Wait, SoundChange.GoOn, SoundChange.Stop), changes.drop(2))
        sound.release()
        context.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        ShadowLooper.idleMainLooper()
        assertEquals("nothing is heard after letting go", 5, changes.size)
    }
}
