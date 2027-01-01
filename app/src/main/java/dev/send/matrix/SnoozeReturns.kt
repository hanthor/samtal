package dev.send.matrix

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.format.DateUtils
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.send.matrix.notifications.AccountGroups
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationActionReceiver
import dev.send.matrix.notifications.NotificationContent
import dev.send.matrix.notifications.NotificationRouter
import dev.send.matrix.notifications.accountNotifies
import dev.send.matrix.notifications.ofAccount
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/** What a device does about a conversation whose snooze has run out. */
internal enum class SnoozeReturn {
    /** Forgets the snooze: a message ended it early, or the conversation isn't in the list any more. */
    Drop,
    /** Marks it unread and notifies. */
    BringBack,
    /** Another device marked it unread already; this one only notifies. */
    Notify,
    /** Another device brought it back, and it has been read since. */
    Nothing,
}

/** [room] is null when this account isn't in it any more; [listed] is false when it is archived, in the Trash or blocked. */
internal fun snoozeReturn(snooze: Snooze, room: MatrixRoom?, listed: Boolean, nowMillis: Long): SnoozeReturn = when {
    snooze.returned -> {
        // The unread mark may still be on its way here just after the time.
        val age = nowMillis - snooze.untilMillis
        if (listed && room != null && (age < RETURN_FRESH_MS || age < DateUtils.DAY_IN_MILLIS && room.isUnread)) SnoozeReturn.Notify else SnoozeReturn.Nothing
    }
    room == null || !listed || snooze.endedEarly(room.lastTimestampMillis) -> SnoozeReturn.Drop
    else -> SnoozeReturn.BringBack
}

private const val RETURN_FRESH_MS = 10 * DateUtils.MINUTE_IN_MILLIS

/** What bringing conversations back needs of the account. */
internal interface SnoozedAccount {
    suspend fun chatSettings(): Map<String, ChatSettings>
    suspend fun trashed(): Set<String>
    suspend fun blocked(): Set<String>
    /** Null when the account isn't in it. */
    suspend fun conversation(roomId: String): MatrixRoom?
    suspend fun markUnread(roomIds: List<String>)
    suspend fun endSnoozes(ended: Map<String, Pair<Snooze, Snooze?>>)
}

private class RepositoryAccount(private val repository: MatrixRepository) : SnoozedAccount {
    override suspend fun chatSettings() = repository.refreshChatSettings()
    override suspend fun trashed() = repository.refreshTrash().keys
    override suspend fun blocked() = repository.refreshIgnoredUsers()
    override suspend fun conversation(roomId: String) = repository.conversation(roomId)
    override suspend fun markUnread(roomIds: List<String>) = repository.setMarkedUnread(roomIds, unread = true)
    override suspend fun endSnoozes(ended: Map<String, Pair<Snooze, Snooze?>>) = repository.endSnoozes(ended)
}

/**
 * Brings snoozed conversations back on time. The list does that by itself while Send is open; a WorkManager job for
 * each time marks them unread and notifies, with Send closed and after a restart of the phone too. Every account has
 * jobs of its own; each [Context] here is an account's, or stands for the active one.
 */
internal object SnoozeReturns {
    private const val TAG = "SnoozeReturns"
    private const val WORK_TAG = "snooze-return"

    /** The first account's jobs keep the name they had when there was only one. */
    internal fun workTag(context: Context) = context.accountKey(WORK_TAG)

    /**
     * Jobs this process has already handed WorkManager, by work name. [schedule] runs on every chat-settings
     * refresh, and enqueueing is a WorkManager database write even when KEEP then keeps the job that is
     * already there: with twenty snoozes, twenty writes a refresh to change nothing. A time that has come
     * due is forgotten again (its job may have run, or given up), so a later refresh enqueues it afresh;
     * [clear] forgets the account's, as it cancels them.
     */
    private val scheduled = HashSet<String>()

    /** Makes sure there is a job for every snooze in [settings]. One that finds nothing to bring back does nothing. */
    fun schedule(context: Context, settings: Map<String, ChatSettings>, nowMillis: Long = System.currentTimeMillis()) {
        val tag = workTag(context)
        val due = settings.values.mapNotNull { it.snooze }.filter { !it.returned }.map { it.untilMillis }.distinct()
        val fresh = synchronized(scheduled) {
            scheduled.removeAll { it.startsWith("$tag-") && it.removePrefix("$tag-").toLongOrNull()?.let { at -> at <= nowMillis } == true }
            due.filter { at -> at <= nowMillis || "$tag-$at" !in scheduled }
        }
        fresh.forEach { at ->
            val request = OneTimeWorkRequestBuilder<SnoozeReturnWorker>()
                .setInitialDelay((at - nowMillis).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .setInputData(workDataOf(WORK_ACCOUNT to context.accountId()))
                .addTag(tag)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("$tag-$at", ExistingWorkPolicy.KEEP, request)
            // Remembered only once WorkManager has it, so a failed enqueue is tried again next refresh.
            if (at > nowMillis) synchronized(scheduled) { scheduled += "$tag-$at" }
        }
    }

    /** Sign-out: nothing of the old account comes up later; the others' snoozes go on. */
    fun clear(context: Context) {
        synchronized(scheduled) { scheduled.removeAll { it.startsWith("${workTag(context)}-") } }
        WorkManager.getInstance(context).cancelAllWorkByTag(workTag(context))
    }

    /** Brings back what is due. Throws while the homeserver can't be told; the notifications are out by then. */
    suspend fun bringBack(context: Context, account: SnoozedAccount, now: Long = System.currentTimeMillis()) {
        val due = account.chatSettings().mapNotNull { (id, chat) -> chat.snooze?.takeIf { it.untilMillis <= now }?.let { id to it } }
        if (due.isEmpty()) return
        val trashed = account.trashed()
        val blocked = account.blocked()
        val ended = mutableMapOf<String, Pair<Snooze, Snooze?>>()
        val unread = mutableListOf<String>()
        for ((id, snooze) in due) {
            val room = account.conversation(id)
            val listed = room != null && !room.archived && id !in trashed && (room.dmUserId == null || room.dmUserId !in blocked)
            val action = snoozeReturn(snooze, room, listed, now)
            val onScreen = NotificationRouter.visibleRoomId == id && NotificationRouter.openAccountId == context.accountId()
            if (action == SnoozeReturn.Drop) ended[id] = snooze to null
            if (action == SnoozeReturn.BringBack) {
                ended[id] = snooze to snooze.copy(returned = true)
                if (!onScreen && room?.isUnread == false) unread += id
            }
            // Each device says so once, also when this is tried again.
            if (room != null && !onScreen && (action == SnoozeReturn.BringBack || action == SnoozeReturn.Notify) &&
                NotificationRouter.claimSnoozeReturn(context, id, snooze.untilMillis)
            ) showReturned(context, room)
        }
        if (unread.isNotEmpty()) account.markUnread(unread)
        if (ended.isNotEmpty()) account.endSnoozes(ended)
    }

    /** Takes the place of the conversation's message notification, so opening it clears this one as well. */
    fun showReturned(context: Context, room: MatrixRoom) {
        // Its conversations still come back; it just doesn't say so.
        if (!context.accountNotifies()) return
        MessageNotifier.ensureRemindersChannel(context)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        fun builder() = NotificationCompat.Builder(context, MessageNotifier.CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_stat_message)
            .setColor(MessageNotifier.ACCENT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
        val open = MessageNotifier.conversationIntent(context, room.id)
        val content = AppLock.rules(context).contentFor(room.id)
        NotificationManagerCompat.from(context).notify(
            context.accountKey(room.id), MessageNotifier.NOTIFICATION_ID,
            builder()
                .setContentTitle(if (content == NotificationContent.Hidden) "Samtal" else room.name)
                .setContentText(
                    when (content) {
                        NotificationContent.Full -> room.lastMessage ?: str(R.string.back_in_your_conversations)
                        NotificationContent.Name -> str(R.string.back_in_your_conversations)
                        NotificationContent.Hidden -> str(R.string.a_snoozed_conversation_is_back)
                    },
                )
                .ofAccount(context, detail = str(R.string.snoozed_until_now))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(builder().setContentTitle("Samtal").setContentText(str(R.string.a_snoozed_conversation_is_back)).build())
                .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build(),
        )
        AccountGroups.posted(context, context.accountKey(room.id), MessageNotifier.NOTIFICATION_ID)
    }

    internal suspend fun run(context: Context): Boolean {
        val repository = MatrixRepository.get(context)
        return try {
            if (repository.restore()) bringBack(context, RepositoryAccount(repository))
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Snoozed conversations could not be brought back", error)
            false
        }
    }
}

class SnoozeReturnWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when {
        SnoozeReturns.run(applicationContext.forWork(inputData)) -> Result.success()
        // The next start of Send schedules it again.
        runAttemptCount >= MAX_ATTEMPTS -> Result.failure()
        else -> Result.retry()
    }

    private companion object {
        const val MAX_ATTEMPTS = 8
    }
}

/** A message notification's Snooze: asks until when, over whatever is on screen. */
class SnoozeActivity : ComponentActivity(), AccountWindow {
    override val shownAccountId: String get() = intent.getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID) ?: FIRST_ACCOUNT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val roomId = intent.getStringExtra(MessageNotifier.EXTRA_ROOM_ID) ?: return finish()
        // Notifications have Snooze only without the app lock; this stops one that is still in the shade.
        if (!AppLock.rules(this).allowsActions) {
            MessageNotifier.showActionFailed(AccountContext.of(this), roomId, str(R.string.open_samtal_to_do_this))
            return finish()
        }
        setContent {
            SendTheme {
                SnoozeSheet(1, onPick = { choice ->
                    NotificationActionReceiver.enqueueSnooze(this, roomId, choice)
                    finish()
                }, onDismiss = ::finish)
            }
        }
    }

    internal companion object {
        fun intent(context: Context, roomId: String): Intent = Intent(context, SnoozeActivity::class.java)
            .setData(MessageNotifier.roomUri(context.accountKey(roomId)))
            .putExtra(MessageNotifier.EXTRA_ROOM_ID, roomId)
            .putExtra(MessageNotifier.EXTRA_ACCOUNT_ID, context.accountId())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }
}
