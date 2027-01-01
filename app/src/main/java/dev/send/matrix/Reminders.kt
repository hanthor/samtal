package dev.send.matrix

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.send.matrix.notifications.MessageNotifier
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A message to be reminded of: which one, and what the notification says about it. */
internal data class MessageReminder(val roomId: String, val eventId: String, val conversation: String, val text: String, val atMillis: Long)

/**
 * Messages' "Remind me": a notification about one message at a chosen time. Kept on this device only, like
 * scheduled messages; a WorkManager job shows it, also after a restart.
 */
internal class MessageReminders private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("message_reminders", Context.MODE_PRIVATE)
    private val _reminders = MutableStateFlow(parseReminders(prefs.getString(KEY, null)))
    val reminders: StateFlow<List<MessageReminder>> = _reminders.asStateFlow()

    /** Sets a message's reminder, in place of one it has already. */
    fun set(reminder: MessageReminder) {
        change { list -> list.filterNot { it.eventId == reminder.eventId } + reminder }
        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInputData(workDataOf(ReminderWorker.EVENT_ID to reminder.eventId, WORK_ACCOUNT to context.accountId()))
            .setInitialDelay((reminder.atMillis - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(context.accountKey(reminder.eventId)), ExistingWorkPolicy.REPLACE, request)
    }

    fun remove(eventId: String) {
        change { list -> list.filterNot { it.eventId == eventId } }
        WorkManager.getInstance(context).cancelUniqueWork(workName(context.accountKey(eventId)))
    }

    /** Sign-out: nothing of the old account comes up later. One write, however many there are. */
    fun clear() {
        val eventIds = _reminders.value.map { it.eventId }
        if (eventIds.isEmpty()) return
        // Off the list first: a job that fires meanwhile finds nothing due.
        change { emptyList() }
        val manager = WorkManager.getInstance(context)
        eventIds.forEach { manager.cancelUniqueWork(workName(context.accountKey(it))) }
    }

    /** Takes a reminder whose time has come off the list; null when it was removed meanwhile. */
    fun due(eventId: String): MessageReminder? {
        val reminder = _reminders.value.firstOrNull { it.eventId == eventId } ?: return null
        change { list -> list.filterNot { it.eventId == eventId } }
        return reminder
    }

    private fun change(transform: (List<MessageReminder>) -> List<MessageReminder>) = synchronized(this) {
        val next = transform(_reminders.value)
        // Removing one that is not there writes nothing: the whole list is one blob.
        if (next != _reminders.value) {
            _reminders.value = next
            prefs.edit().putString(KEY, remindersJson(next)).apply()
        }
    }

    companion object {
        private const val KEY = "reminders"
        private val instances = PerAccount(::MessageReminders)

        fun get(context: Context): MessageReminders = instances.get(context)

        private fun workName(eventId: String) = "reminder-$eventId"
    }
}

internal fun remindersJson(reminders: List<MessageReminder>): String = JSONArray().also { array ->
    reminders.forEach {
        array.put(JSONObject().put("room", it.roomId).put("event", it.eventId).put("conversation", it.conversation).put("text", it.text).put("at", it.atMillis))
    }
}.toString()

internal fun parseReminders(json: String?): List<MessageReminder> = runCatching {
    val array = JSONArray(json ?: return emptyList())
    List(array.length()) { index ->
        array.getJSONObject(index).run { MessageReminder(getString("room"), getString("event"), getString("conversation"), getString("text"), getLong("at")) }
    }
}.getOrDefault(emptyList())

/** Shows a reminder when its time comes. */
class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val eventId = inputData.getString(EVENT_ID) ?: return Result.success()
        val account = applicationContext.forWork(inputData)
        MessageReminders.get(account).due(eventId)?.let { MessageNotifier.showReminder(account, it) }
        return Result.success()
    }

    internal companion object {
        const val EVENT_ID = "event_id"
    }
}
