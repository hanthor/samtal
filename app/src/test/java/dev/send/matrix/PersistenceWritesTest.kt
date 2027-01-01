package dev.send.matrix

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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

/**
 * Whole-blob persistence writes (10WH): clearing reminders is one write, the two scheduled-send
 * steps recovery can redo are noted rather than waited on, and the per-room sender picks live in
 * their own file instead of dragging along with every setting.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class PersistenceWritesTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val scopes = mutableListOf<CoroutineScope>()
    @Volatile private var now = 1_800_000_000_000L

    /** The SDK's queue, and what the scheduled list on disk said when each step reached it. */
    private inner class FakeQueue : ScheduledSender {
        val queued = mutableListOf<String>()
        var atEnqueue: String? = null
        var atAwait: String? = null
        private fun disk() = context.getSharedPreferences("scheduled_messages", Context.MODE_PRIVATE).getString("messages", null)
        override suspend fun enqueue(message: ScheduledMessage, part: ScheduledPart) {
            atEnqueue = disk()
            queued += part.text.orEmpty()
        }
        override suspend fun wasEnqueued(message: ScheduledMessage, part: ScheduledPart) = part.text.orEmpty() in queued
        override suspend fun awaitSent(message: ScheduledMessage): Boolean {
            atAwait = disk()
            return true
        }
    }

    private val queue = FakeQueue()

    private fun start(): ScheduledMessages {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        return ScheduledMessages(context, queue, scope) { now }.also { ScheduledMessages.instance = it }
    }

    /** Puts the scheduled list back to what [disk] said: the writes after it were lost with the process. */
    private fun loseWritesAfter(disk: String?) {
        context.getSharedPreferences("scheduled_messages", Context.MODE_PRIVATE).edit().putString("messages", disk).commit()
    }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        context.getSharedPreferences("scheduled_messages", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        ScheduledMessages.instance = null
    }

    @Test
    fun clearingRemindersEmptiesTheListAndCancelsEveryJob() {
        val reminders = MessageReminders.get(context)
        reminders.clear()
        repeat(50) { reminders.set(MessageReminder("!room:example.org", "\$event$it", "Alice", "Hi $it", now + 60_000 + it)) }
        assertEquals(50, reminders.reminders.value.size)
        reminders.clear()
        assertEquals(emptyList<MessageReminder>(), reminders.reminders.value)
        assertEquals("[]", context.getSharedPreferences("message_reminders", Context.MODE_PRIVATE).getString("reminders", null))
        val work = WorkManager.getInstance(context).getWorkInfosForUniqueWork("reminder-\$event7").get()
        assertTrue(work.all { it.state == WorkInfo.State.CANCELLED })
        // Clearing again, and removing one that is not there, change nothing.
        reminders.clear()
        reminders.remove("\$never-there")
        assertEquals(emptyList<MessageReminder>(), reminders.reminders.value)
    }

    @Test
    fun losingTheNotedWritesAfterHandOverDoesNotSendAgain() = runBlocking {
        val store = start()
        val held = store.hold("!room:example.org", HeldDraft("On my way", emptyList(), null, emptyList()), 5_000)
        now += 5_000
        store.sendDue()
        assertTrue(store.confirmSent(held.id))
        assertEquals(listOf("On my way"), queue.queued)
        assertNull(store.find(held.id))

        // The process ended before the queued note and the removal reached disk: only the
        // started note (committed before hand-over) is there. Recovery asks the queue first.
        loseWritesAfter(queue.atEnqueue)
        val restarted = start()
        assertEquals(1, restarted.messages.value.size)
        assertNull("too late to undo", restarted.undo(held.id))
        restarted.sendDue()
        assertTrue(restarted.confirmSent(held.id))
        assertEquals("not sent again", listOf("On my way"), queue.queued)
        assertNull(restarted.find(held.id))
    }

    @Test
    fun losingOnlyTheRemovalAsksAgainAndForgets() = runBlocking {
        val store = start()
        val held = store.hold("!room:example.org", HeldDraft("On my way", emptyList(), null, emptyList()), 5_000)
        now += 5_000
        store.sendDue()
        assertTrue(store.confirmSent(held.id))
        assertEquals(listOf("On my way"), queue.queued)

        // The queued note reached disk, the removal after confirmation did not.
        loseWritesAfter(queue.atAwait)
        val restarted = start()
        assertEquals("handed over, so not shown as held", emptyList<ScheduledMessage>(), restarted.messages.value)
        assertTrue(restarted.confirmSent(held.id))
        assertEquals("not sent again", listOf("On my way"), queue.queued)
        assertNull(restarted.find(held.id))
    }

    @Test
    fun changingNothingWritesNothing() {
        val store = start()
        val scheduled = store.schedule("!room:example.org", "Later", now + 60_000)
        var writes = 0
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> writes++ }
        val prefs = context.getSharedPreferences("scheduled_messages", Context.MODE_PRIVATE)
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            store.cancel("no-such-message")
            store.update(scheduled.id, "Later", now + 60_000)
            assertEquals(0, writes)
            store.cancel(scheduled.id)
            assertEquals(1, writes)
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    private fun prefs(name: String): SharedPreferences =
        context.getSharedPreferences(name, Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    @Test
    fun senderPicksMoveOutOfTheSettingsFile() {
        val settings = prefs("test_settings_move")
        val sendAs = prefs("test_send_as_move")
        settings.edit().putString("theme", "Dark").putString(SendSettings.KEY_SEND_AS, """{"!a:example.org":"first","!b:example.org":"work"}""").commit()

        val (senders, leftBehind) = loadSenders(settings, sendAs)
        assertEquals(mapOf("!a:example.org" to "first", "!b:example.org" to "work"), senders)
        assertFalse(leftBehind)
        assertFalse("gone from the settings file", settings.contains(SendSettings.KEY_SEND_AS))
        assertEquals("the rest of the settings stay", "Dark", settings.getString("theme", null))
        assertEquals(senders, parseSenders(sendAs.getString(SendSettings.KEY_SEND_AS, null)))

        // And from then on the new file is the one read.
        assertEquals(senders to false, loadSenders(settings, sendAs))
    }

    @Test
    fun aMoveInterruptedHalfwayLosesNothing() {
        val settings = prefs("test_settings_halfway")
        val sendAs = prefs("test_send_as_halfway")
        // Both copies there (the process ended after the new one was committed): the new one wins.
        settings.edit().putString(SendSettings.KEY_SEND_AS, """{"!a:example.org":"first"}""").commit()
        sendAs.edit().putString(SendSettings.KEY_SEND_AS, """{"!a:example.org":"work"}""").commit()
        assertEquals(mapOf("!a:example.org" to "work") to false, loadSenders(settings, sendAs))
        assertFalse(settings.contains(SendSettings.KEY_SEND_AS))

        // An empty map in the new file is a finished move, not a missing one: no resurrection.
        settings.edit().putString(SendSettings.KEY_SEND_AS, """{"!a:example.org":"first"}""").commit()
        sendAs.edit().putString(SendSettings.KEY_SEND_AS, "{}").commit()
        assertEquals(emptyMap<String, String>() to false, loadSenders(settings, sendAs))
        assertFalse(settings.contains(SendSettings.KEY_SEND_AS))
    }

    @Test
    fun anUnreadableCopyFallsBackToTheOther() {
        val settings = prefs("test_settings_corrupt")
        val sendAs = prefs("test_send_as_corrupt")
        settings.edit().putString(SendSettings.KEY_SEND_AS, """{"!a:example.org":"first"}""").commit()
        sendAs.edit().putString(SendSettings.KEY_SEND_AS, "not json").commit()
        assertEquals(mapOf("!a:example.org" to "first") to false, loadSenders(settings, sendAs))
        assertEquals(mapOf("!a:example.org" to "first"), parseSenders(sendAs.getString(SendSettings.KEY_SEND_AS, null)))

        // An unreadable old copy with nothing new is left where it is, not thrown away.
        val settingsOnly = prefs("test_settings_corrupt_only")
        val empty = prefs("test_send_as_corrupt_only")
        settingsOnly.edit().putString(SendSettings.KEY_SEND_AS, "not json").commit()
        assertEquals(emptyMap<String, String>() to true, loadSenders(settingsOnly, empty))
        assertEquals("not json", settingsOnly.getString(SendSettings.KEY_SEND_AS, null))
        assertFalse(empty.contains(SendSettings.KEY_SEND_AS))
    }

    @Test
    fun senderPicksAreReadFromTheirOwnFileAndUnchangedOnesWriteNothing() {
        // A fresh instance, as at app start: the old copy in the settings file moves over.
        val room = "!room-${java.util.UUID.randomUUID()}:example.org"
        val account = "account-${java.util.UUID.randomUUID()}"
        val settingsPrefs = prefs("send_settings")
        val sendAsPrefs = prefs("send_as")
        settingsPrefs.edit().putString(SendSettings.KEY_SEND_AS, """{"$room":"$account"}""").commit()

        val settings = SendSettings(context)
        assertEquals(account, settings.sendAs.value[room])
        assertEquals("not in the settings file", null, settingsPrefs.getString(SendSettings.KEY_SEND_AS, null))
        val stored = sendAsPrefs.getString(SendSettings.KEY_SEND_AS, null)
        assertEquals(account, parseSenders(stored)?.get(room))

        // Picking the same sender again, forgetting an account that is not there, and
        // re-setting a setting to its current value write nothing.
        settings.setSendAs(room, account)
        settings.forgetSender("no-such-account")
        settings.setSounds(settings.sounds.value)
        settings.setTheme(settings.theme.value)
        assertEquals(stored, sendAsPrefs.getString(SendSettings.KEY_SEND_AS, null))
        assertFalse(settingsPrefs.contains("conversation_sounds"))
        assertFalse(settingsPrefs.contains("theme"))

        settings.forgetSender(account)
        assertFalse(settings.sendAs.value.containsKey(room))
        assertEquals("{}", sendAsPrefs.getString(SendSettings.KEY_SEND_AS, null))
    }
}
