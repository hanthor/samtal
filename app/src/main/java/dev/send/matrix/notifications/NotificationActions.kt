package dev.send.matrix.notifications

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.util.Log
import androidx.core.app.RemoteInput
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.send.matrix.AccountContext
import dev.send.matrix.FIRST_ACCOUNT
import dev.send.matrix.AppLock
import dev.send.matrix.MatrixRepository
import dev.send.matrix.R
import dev.send.matrix.SnoozeFor
import dev.send.matrix.WORK_ACCOUNT
import dev.send.matrix.accountId
import dev.send.matrix.forWork
import dev.send.matrix.str
import kotlinx.coroutines.CancellationException

/**
 * Receives the notification's Reply and Mark as read actions and an incoming call's Decline. The work runs as
 * an expedited WorkManager job, so it completes even when no activity exists and the process was started
 * just for it.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val roomId = intent.getStringExtra(MessageNotifier.EXTRA_ROOM_ID) ?: return
        val account = AccountContext(context, intent.getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID) ?: FIRST_ACCOUNT)
        val threadRoot = intent.getStringExtra(MessageNotifier.EXTRA_THREAD_ROOT)
        // Notifications have these buttons only without the app lock; this stops one that is still in the shade.
        if (intent.action != ACTION_DECLINE_CALL && !AppLock.rules(account).allowsActions) {
            MessageNotifier.showActionFailed(account, roomId, str(R.string.open_samtal_to_do_this), threadRoot)
            MessageNotifier.showRequestFailed(account, roomId, str(R.string.open_samtal_to_do_this))
            return
        }
        val input = when (intent.action) {
            ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(MessageNotifier.REMOTE_INPUT_REPLY)?.toString()?.trim()
                if (text.isNullOrEmpty()) return
                workDataOf(KEY_ACTION to ACTION_REPLY, KEY_ROOM_ID to roomId, KEY_TEXT to text, KEY_THREAD_ROOT to threadRoot)
            }
            ACTION_MARK_READ -> workDataOf(
                KEY_ACTION to ACTION_MARK_READ,
                KEY_ROOM_ID to roomId,
                KEY_EVENT_ID to intent.getStringExtra(MessageNotifier.EXTRA_EVENT_ID),
                KEY_THREAD_ROOT to threadRoot,
            )
            ACTION_COPY_CODE -> {
                val clip = ClipData.newPlainText(str(R.string.code), intent.getStringExtra(MessageNotifier.EXTRA_CODE) ?: return)
                // Android's preview of what was copied leaves it out.
                clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                return
            }
            ACTION_ACCEPT_REQUEST, ACTION_DECLINE_REQUEST -> workDataOf(KEY_ACTION to intent.action, KEY_ROOM_ID to roomId)
            ACTION_DECLINE_CALL -> {
                val eventId = intent.getStringExtra(MessageNotifier.EXTRA_EVENT_ID) ?: return
                // Ringing stops at once; the decline event follows from the worker.
                IncomingCalls.decline(account, roomId, eventId)
                return
            }
            else -> return
        }
        enqueue(account, input)
    }

    companion object {
        const val ACTION_REPLY = "dev.send.matrix.action.NOTIFICATION_REPLY"
        const val ACTION_MARK_READ = "dev.send.matrix.action.NOTIFICATION_MARK_READ"
        const val ACTION_COPY_CODE = "dev.send.matrix.action.COPY_CODE"
        const val ACTION_DECLINE_CALL = "dev.send.matrix.action.DECLINE_CALL"
        const val ACTION_ACCEPT_REQUEST = "dev.send.matrix.action.ACCEPT_REQUEST"
        const val ACTION_DECLINE_REQUEST = "dev.send.matrix.action.DECLINE_REQUEST"
        internal const val KEY_ACTION = "action"
        internal const val KEY_ROOM_ID = "roomId"
        internal const val KEY_EVENT_ID = "eventId"
        internal const val KEY_TEXT = "text"
        internal const val KEY_THREAD_ROOT = "threadRoot"
        internal const val ACTION_SNOOZE = "dev.send.matrix.action.SNOOZE"
        internal const val KEY_UNTIL = "until"
        internal const val KEY_KEEP = "keep"

        internal fun declineIntent(context: Context, roomId: String, eventId: String): Intent =
            Intent(context, NotificationActionReceiver::class.java)
                .setAction(ACTION_DECLINE_CALL)
                .putExtra(MessageNotifier.EXTRA_ROOM_ID, roomId)
                .putExtra(MessageNotifier.EXTRA_ACCOUNT_ID, context.accountId())
                .putExtra(MessageNotifier.EXTRA_EVENT_ID, eventId)

        /** Sends `m.rtc.decline` for the ring [eventId] in [roomId] (`Room.declineCall`), restoring the session if needed. */
        internal fun enqueueDecline(context: Context, roomId: String, eventId: String) = enqueue(
            context,
            workDataOf(KEY_ACTION to ACTION_DECLINE_CALL, KEY_ROOM_ID to roomId, KEY_EVENT_ID to eventId),
        )

        /** The notification's Snooze, once its time is chosen. */
        internal fun enqueueSnooze(context: Context, roomId: String, choice: SnoozeFor) = enqueue(
            context,
            workDataOf(KEY_ACTION to ACTION_SNOOZE, KEY_ROOM_ID to roomId, KEY_UNTIL to choice.untilMillis, KEY_KEEP to choice.keep),
        )

        private fun enqueue(context: Context, input: androidx.work.Data) {
            WorkManager.getInstance(context).enqueue(
                OneTimeWorkRequestBuilder<NotificationActionWorker>()
                    .setInputData(androidx.work.Data.Builder().putAll(input).putString(WORK_ACCOUNT, context.accountId()).build())
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build(),
            )
        }
    }
}

/** Sends the inline reply, the read receipt or a call decline, restoring the session when cold. */
class NotificationActionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val roomId = inputData.getString(NotificationActionReceiver.KEY_ROOM_ID) ?: return Result.failure()
        val threadRoot = inputData.getString(NotificationActionReceiver.KEY_THREAD_ROOT)
        val account = applicationContext.forWork(inputData)
        val repository = MatrixRepository.get(account)
        return try {
            when (inputData.getString(NotificationActionReceiver.KEY_ACTION)) {
                NotificationActionReceiver.ACTION_REPLY -> {
                    val text = inputData.getString(NotificationActionReceiver.KEY_TEXT) ?: return Result.failure()
                    repository.sendNotificationReply(roomId, text, threadRoot)
                    MessageNotifier.showSentReply(account, roomId, text, threadRoot)
                }
                NotificationActionReceiver.ACTION_MARK_READ -> {
                    repository.markRoomRead(roomId, inputData.getString(NotificationActionReceiver.KEY_EVENT_ID), threadRoot)
                    MessageNotifier.cancelThread(account, roomId, threadRoot)
                }
                NotificationActionReceiver.ACTION_SNOOZE -> repository.snooze(
                    listOf(roomId),
                    SnoozeFor(inputData.getLong(NotificationActionReceiver.KEY_UNTIL, 0L), inputData.getBoolean(NotificationActionReceiver.KEY_KEEP, false)),
                )
                NotificationActionReceiver.ACTION_ACCEPT_REQUEST -> repository.acceptRequest(roomId)
                NotificationActionReceiver.ACTION_DECLINE_REQUEST -> repository.declineRequest(roomId)
                NotificationActionReceiver.ACTION_DECLINE_CALL -> {
                    val eventId = inputData.getString(NotificationActionReceiver.KEY_EVENT_ID) ?: return Result.failure()
                    repository.declineCall(roomId, eventId)
                }
                else -> return Result.failure()
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Notification action in $roomId failed", error)
            when (val action = inputData.getString(NotificationActionReceiver.KEY_ACTION)) {
                NotificationActionReceiver.ACTION_REPLY, NotificationActionReceiver.ACTION_MARK_READ -> MessageNotifier.showActionFailed(
                    account,
                    roomId,
                    if (action == NotificationActionReceiver.ACTION_REPLY) str(R.string.reply_not_sent) else str(R.string.couldnt_mark_as_read),
                    threadRoot,
                )
                NotificationActionReceiver.ACTION_SNOOZE -> MessageNotifier.showActionFailed(account, roomId, str(R.string.couldnt_snooze))
                NotificationActionReceiver.ACTION_ACCEPT_REQUEST -> MessageNotifier.showRequestFailed(account, roomId, str(R.string.couldnt_accept))
                NotificationActionReceiver.ACTION_DECLINE_REQUEST -> MessageNotifier.showRequestFailed(account, roomId, str(R.string.couldnt_decline))
            }
            Result.failure()
        }
    }
}
