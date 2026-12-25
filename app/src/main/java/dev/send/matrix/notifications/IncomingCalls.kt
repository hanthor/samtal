package dev.send.matrix.notifications

import dev.send.matrix.PhoneContacts
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import dev.send.matrix.AccountContext
import dev.send.matrix.FIRST_ACCOUNT
import dev.send.matrix.AppLock
import dev.send.matrix.IncomingCallActivity
import dev.send.matrix.MainActivity
import dev.send.matrix.MatrixRepository
import dev.send.matrix.R
import dev.send.matrix.accountId
import dev.send.matrix.accountKey
import dev.send.matrix.splitAccountKey
import dev.send.matrix.calls.CallActivity
import dev.send.matrix.calls.CallTimings
import dev.send.matrix.calls.SystemCall
import dev.send.matrix.calls.SystemCallEnd
import dev.send.matrix.calls.TelecomCalls
import java.util.concurrent.ConcurrentHashMap
import dev.send.matrix.str
import dev.send.matrix.timelineDiffItems
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.matrix.rustcomponents.sdk.CallDeclineListener
import org.matrix.rustcomponents.sdk.RoomInfo
import org.matrix.rustcomponents.sdk.RoomInfoListener
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.matrix.rustcomponents.sdk.TimelineListener

/**
 * Incoming MatrixRTC rings. Every `m.rtc.notification` that reaches a notification source — sync handler,
 * UnifiedPush, background sync — lands in [onIncomingCall], already decrypted, de-duplicated and with the
 * caller resolved. A RING becomes a full-screen `CallStyle` notification on the "Calls" channel (ringtone,
 * vibration, [IncomingCallActivity] over the lock screen) until it is answered or declined here, declined or
 * answered on another of the user's devices, the caller leaves, or the ring expires. One that arrives when it has
 * expired already (a slow push, a phone that was off) is told as a missed call; a NOTIFICATION, for a group's call,
 * as one that started.
 *
 * Answer opens [MainActivity], which joins the room's MatrixRTC session through Element Call; Decline sends
 * `m.rtc.decline` with `Room.declineCall`. The ring is also a call to Android itself ([TelecomCalls]), so a
 * watch, a car or a headset can answer or decline it.
 *
 * Every [Context] here is an account's; with several accounts, rooms are told apart by their [accountKey].
 */
internal object IncomingCalls {
    private const val PICTURE_WAIT_MS = 10_000L
    private const val PICTURE_SIZE_PX = 192
    const val CHANNEL_CALLS = "calls"
    const val CHANNEL_MISSED_CALLS = "missed_calls"
    const val CHANNEL_GROUP_CALLS = "group_calls"
    const val NOTIFICATION_ID = 2
    const val MISSED_NOTIFICATION_ID = 3
    const val STARTED_NOTIFICATION_ID = 6
    /** A group's call is mostly over by then. */
    private const val STARTED_SHOWN_MS = 60 * 60_000L
    const val ACTION_ANSWER = "dev.send.matrix.action.ANSWER_CALL"
    const val ACTION_CALL_BACK = "dev.send.matrix.action.CALL_BACK"
    const val EXTRA_VIDEO = "dev.send.matrix.extra.VIDEO"
    private const val EXTRA_CALLER_ID = "dev.send.matrix.extra.CALLER_ID"
    private const val EXTRA_CALLER_NAME = "dev.send.matrix.extra.CALLER_NAME"
    private const val EXTRA_ROOM_NAME = "dev.send.matrix.extra.ROOM_NAME"
    private const val EXTRA_CALLER_AVATAR = "dev.send.matrix.extra.CALLER_AVATAR"
    private const val EXTRA_EXPIRES_AT = "dev.send.matrix.extra.EXPIRES_AT"
    private const val ACCENT = 0xFF7A3158.toInt()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val watchers = ConcurrentHashMap<String, Job>()
    private val ringLock = Any()
    private val _ringing = MutableStateFlow<Map<String, ParsedNotification.IncomingCall>>(emptyMap())
    /** Rings shown right now, by the room's [accountKey]. */
    val ringing: StateFlow<Map<String, ParsedNotification.IncomingCall>> = _ringing.asStateFlow()
    private val _ended = MutableStateFlow<Set<String>>(emptySet())
    /** Ring events (their [accountKey]) that stopped (answered, declined, expired, joined elsewhere) during this process. */
    val ended: StateFlow<Set<String>> = _ended.asStateFlow()

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_MISSED_CALLS) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_MISSED_CALLS, str(R.string.missed_calls), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = str(R.string.calls_you_didnt_answer)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
            )
        }
        if (manager.getNotificationChannel(CHANNEL_GROUP_CALLS) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_GROUP_CALLS, str(R.string.group_calls), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = str(R.string.calls_that_started_in_your_groups)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
            )
        }
        if (manager.getNotificationChannel(CHANNEL_CALLS) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_CALLS, str(R.string.calls), NotificationManager.IMPORTANCE_HIGH).apply {
                description = str(R.string.incoming_voice_and_video_calls)
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 1_000, 1_000)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    /** Whether Android lets Send take over the screen for a ring (special app access on Android 14+). */
    fun canRingFullScreen(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    /** [silent]: the call shows, but nothing rings (quiet hours). */
    fun onIncomingCall(context: Context, call: ParsedNotification.IncomingCall, silent: Boolean = false) {
        val remaining = call.expiresAtMillis - System.currentTimeMillis()
        val repository = MatrixRepository.get(context)
        when {
            repository.activeCallRoomId() == call.roomId -> Log.i(TAG, "Already in the call ringing in ${call.roomId}")
            !call.ring -> showStarted(context, call, silent)
            remaining <= 0 -> Log.i(TAG, "Ring ${call.eventId} in ${call.roomId} already expired")
            else -> {
                _ringing.update { it + (context.accountKey(call.roomId) to call) }
                val shown = AppLock.rules(context).apply(call)
                show(context, shown, remaining, silent)
                showPicture(context, call, shown, silent)
                CallTimings.shared.ringing(call.eventId)
                repository.expectCall(call.roomId)
                // Telecom would ring on a watch or in a car.
                if (!silent) TelecomCalls.get(context).ring(SystemCall(shown.roomId, shown.callerName, shown.callerId, shown.video, incoming = true, accountId = context.accountId()))
                watch(context, call, remaining, silent)
            }
        }
    }

    /** The ring was over before it got here: a missed call, unless the person took it, or saw it, on another device. */
    suspend fun onLateRing(context: Context, call: ParsedNotification.IncomingCall, silent: Boolean = false) {
        Log.i(TAG, "Ring ${call.eventId} in ${call.roomId} came ${System.currentTimeMillis() - call.expiresAtMillis} ms too late")
        val repository = MatrixRepository.get(context)
        val settled = try {
            repository.ringSettled(call.roomId, call.eventId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "What became of ring ${call.eventId} is unknown", error)
            false
        }
        if (settled || repository.hasReadSince(call.roomId, call.sentAtMillis) || NotificationRouter.visibleRoomId == call.roomId) return
        showMissed(context, call, silent, at = call.sentAtMillis)
    }

    fun isRinging(context: Context, roomId: String): Boolean = context.accountKey(roomId) in _ringing.value

    /**
     * Ends the ring for [roomId], if any: notification, full-screen screen and watcher. [end] is what Telecom hears;
     * null when the call goes on, answered on this device.
     */
    fun stop(context: Context, roomId: String, end: SystemCallEnd? = SystemCallEnd.Remote) {
        val key = context.accountKey(roomId)
        val call = synchronized(ringLock) { _ringing.value[key].also { _ringing.update { it - key } } }
        if (call != null) _ended.update { it + context.accountKey(call.eventId) }
        if (call != null && end != null) {
            TelecomCalls.get(context).end(key, end)
            MatrixRepository.get(context).callMissed(roomId)
        }
        watchers.remove(key)?.cancel()
        NotificationManagerCompat.from(context).cancel(key, NOTIFICATION_ID)
        NotificationManagerCompat.from(context).cancel(key, STARTED_NOTIFICATION_ID)
        // The same call ringing for another account in the room is answered too.
        if (end == null) _ringing.value.keys.map(::splitAccountKey).filter { it.second == roomId }.forEach { (account, room) ->
            stop(AccountContext(context, account), room, SystemCallEnd.Remote)
        }
    }

    /** Sign-out: nothing of this context's account rings on, and no caller's name stays behind. */
    fun clearAll(context: Context) {
        val account = context.accountId()
        _ringing.value.keys.map(::splitAccountKey).filter { it.first == account }.forEach { (_, roomId) -> stop(context, roomId) }
        val manager = NotificationManagerCompat.from(context)
        manager.activeNotifications.filter { (it.id == MISSED_NOTIFICATION_ID || it.id == STARTED_NOTIFICATION_ID) && it.tag != null && splitAccountKey(it.tag).first == account }.forEach { manager.cancel(it.tag, it.id) }
    }

    /** Removes the notification of a missed or started call in [roomId] (the conversation opened, or Call back was tapped). */
    fun cancelMissed(context: Context, roomId: String) {
        NotificationManagerCompat.from(context).cancel(context.accountKey(roomId), STARTED_NOTIFICATION_ID)
        NotificationManagerCompat.from(context).cancel(context.accountKey(roomId), MISSED_NOTIFICATION_ID)
    }

    /** Opens the conversation and places a call there (the missed-call notification's Call back). */
    fun callBackIntent(context: Context, roomId: String, video: Boolean): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_CALL_BACK)
            .setData(Uri.Builder().scheme("dev.send.matrix").authority("callback").appendPath(context.accountKey(roomId)).build())
            .putExtra(MessageNotifier.EXTRA_ROOM_ID, roomId)
            .putExtra(MessageNotifier.EXTRA_ACCOUNT_ID, context.accountId())
            .putExtra(EXTRA_VIDEO, video)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** Decline from the notification or the incoming-call screen: stops ringing now, then sends `m.rtc.decline`. */
    fun decline(context: Context, roomId: String, eventId: String) {
        stop(context, roomId, SystemCallEnd.Rejected)
        NotificationActionReceiver.enqueueDecline(context, roomId, eventId)
    }

    /** Opens Send and joins the call (the notification's Answer and the incoming-call screen). */
    fun answerIntent(context: Context, call: ParsedNotification.IncomingCall, video: Boolean = call.video): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_ANSWER)
            .setData(callUri(call, context.accountId()))
            .putExtra(MessageNotifier.EXTRA_ROOM_ID, call.roomId)
            .putExtra(MessageNotifier.EXTRA_ACCOUNT_ID, context.accountId())
            .putExtra(MessageNotifier.EXTRA_EVENT_ID, call.eventId)
            .putExtra(EXTRA_VIDEO, video)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

    fun putCall(intent: Intent, call: ParsedNotification.IncomingCall, accountId: String = FIRST_ACCOUNT): Intent = intent
        .setData(callUri(call, accountId))
        .putExtra(MessageNotifier.EXTRA_ACCOUNT_ID, accountId)
        .putExtra(MessageNotifier.EXTRA_ROOM_ID, call.roomId)
        .putExtra(MessageNotifier.EXTRA_EVENT_ID, call.eventId)
        .putExtra(EXTRA_CALLER_ID, call.callerId)
        .putExtra(EXTRA_CALLER_NAME, call.callerName)
        .putExtra(EXTRA_ROOM_NAME, call.roomName)
        .putExtra(EXTRA_CALLER_AVATAR, call.callerAvatarUrl)
        .putExtra(EXTRA_VIDEO, call.video)
        .putExtra(EXTRA_EXPIRES_AT, call.expiresAtMillis)

    fun callFrom(intent: Intent): ParsedNotification.IncomingCall? {
        val roomId = intent.getStringExtra(MessageNotifier.EXTRA_ROOM_ID) ?: return null
        val eventId = intent.getStringExtra(MessageNotifier.EXTRA_EVENT_ID) ?: return null
        val callerId = intent.getStringExtra(EXTRA_CALLER_ID) ?: return null
        return ParsedNotification.IncomingCall(
            roomId = roomId,
            eventId = eventId,
            callerId = callerId,
            callerName = intent.getStringExtra(EXTRA_CALLER_NAME) ?: callerId,
            roomName = intent.getStringExtra(EXTRA_ROOM_NAME).orEmpty(),
            callerAvatarUrl = intent.getStringExtra(EXTRA_CALLER_AVATAR),
            ring = true,
            video = intent.getBooleanExtra(EXTRA_VIDEO, false),
            expiresAtMillis = intent.getLongExtra(EXTRA_EXPIRES_AT, 0L),
        )
    }

    /**
     * The ring is up at once with the caller's initial; their picture joins it when it is here, without ringing anew.
     * Not for a ring the app lock shows under no name.
     */
    private fun showPicture(context: Context, call: ParsedNotification.IncomingCall, shown: ParsedNotification.IncomingCall, silent: Boolean) {
        val url = call.callerAvatarUrl ?: return
        if (shown.callerName != call.callerName) return
        val appContext = AccountContext.of(context)
        scope.launch {
            val picture = try {
                withTimeoutOrNull(PICTURE_WAIT_MS) { MatrixRepository.get(appContext).avatarBitmap(url, PICTURE_SIZE_PX) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "The caller's picture could not be read", error)
                null
            } ?: return@launch
            // Under the lock that stop() takes, so an ended ring isn't posted again.
            synchronized(ringLock) {
                val remaining = call.expiresAtMillis - System.currentTimeMillis()
                if (_ringing.value[appContext.accountKey(call.roomId)]?.eventId == call.eventId && remaining > 0) {
                    show(appContext, shown, remaining, silent, picture)
                }
            }
        }
    }

    internal fun show(context: Context, call: ParsedNotification.IncomingCall, remaining: Long, silent: Boolean = false, picture: Bitmap? = null) {
        ensureChannel(context)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val caller = Person.Builder()
            .setKey(call.callerId)
            .setUri(PhoneContacts.find(context, call.callerId)?.lookupUri?.toString())
            .setName(call.callerName)
            .setIcon(IconCompat.createWithBitmap(picture ?: MessageNotifier.avatarBitmap(call.callerName, adaptive = false)))
            .setImportant(true)
            .build()
        // A lock doesn't stop a call: it opens on its own screen, without the conversation.
        fun answer(requestCode: Int, video: Boolean) = PendingIntent.getActivity(
            context, requestCode,
            if (AppLock.rules(context).answersAlone(call.roomId)) CallActivity.answerIntent(context, call.roomId, video).setData(callUri(call, context.accountId())) else answerIntent(context, call, video),
            flags,
        )
        val decline = PendingIntent.getBroadcast(
            context,
            0,
            NotificationActionReceiver.declineIntent(context, call.roomId, call.eventId).setData(callUri(call, context.accountId())),
            flags,
        )
        // Without the full-screen permission (Android 14+ special access) Android shows this as a heads-up instead.
        val fullScreen = PendingIntent.getActivity(
            context,
            0,
            putCall(Intent(context, IncomingCallActivity::class.java), call, context.accountId()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            flags,
        )
        val kind = if (call.video) str(R.string.incoming_video_call) else str(R.string.incoming_voice_call)
        val notification = NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_stat_call)
            .setColor(ACCENT)
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, decline, answer(0, call.video)).setIsVideo(call.video))
            .setContentTitle(call.callerName)
            .setContentText(kind)
            .setSubText(listOfNotNull(call.roomName.takeIf { it.isNotBlank() && it != call.callerName }, context.accountLabel()).joinToString(" · ").ifEmpty { null })
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(fullScreen)
            // A call notification has to have one; Android leaves it alone for a silent one.
            .setFullScreenIntent(fullScreen, true)
            .setSilent(silent)
            .setOngoing(true)
            .setAutoCancel(false)
            // The picture arriving is no second ring.
            .setOnlyAlertOnce(picture != null)
            .setTimeoutAfter(remaining)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .apply { if (call.video) addAction(NotificationCompat.Action.Builder(R.drawable.ic_stat_call, str(R.string.audio), answer(1, video = false)).build()) }
            .build()
        // Rings until answered, declined or timed out rather than playing the ringtone once.
        if (!silent) notification.flags = notification.flags or Notification.FLAG_INSISTENT
        NotificationManagerCompat.from(context).notify(context.accountKey(call.roomId), NOTIFICATION_ID, notification)
    }

    /**
     * Messages' "Missed call" notification, posted when a ring ended without an answer or decline on any of the
     * user's devices: tap opens the conversation (its call row says "Missed voice call"), Call back places a call
     * of the same kind, Message opens the conversation to reply. One per room; a newer missed call replaces it.
     */
    internal fun showMissed(context: Context, missed: ParsedNotification.IncomingCall, silent: Boolean = false, at: Long = System.currentTimeMillis()) {
        val call = AppLock.rules(context).apply(missed)
        ensureChannel(context)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(context, 0, MessageNotifier.conversationIntent(context, call.roomId), flags)
        val callBack = PendingIntent.getActivity(context, 0, callBackIntent(context, call.roomId, call.video), flags)
        val kind = if (call.video) str(R.string.missed_video_call) else str(R.string.missed_voice_call)
        val caller = Person.Builder()
            .setKey(call.callerId)
            .setUri(PhoneContacts.find(context, call.callerId)?.lookupUri?.toString())
            .setName(call.callerName)
            .setIcon(IconCompat.createWithBitmap(MessageNotifier.avatarBitmap(call.callerName, adaptive = false)))
            .build()
        val notification = NotificationCompat.Builder(context, CHANNEL_MISSED_CALLS)
            .setSmallIcon(R.drawable.ic_stat_call)
            .setColor(ACCENT)
            .setContentTitle(kind)
            .setContentText(call.callerName + call.roomName.takeIf { it.isNotBlank() && it != call.callerName }?.let { " · $it" }.orEmpty())
            .setSubText(context.accountLabel())
            .setLargeIcon(MessageNotifier.avatarBitmap(call.callerName, adaptive = false))
            .addPerson(caller)
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setSilent(silent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .addAction(NotificationCompat.Action.Builder(R.drawable.ic_stat_call, str(R.string.call_back), callBack).build())
            .addAction(NotificationCompat.Action.Builder(R.drawable.ic_action_reply, str(R.string.message_verb), open).build())
            .setAutoCancel(true)
            .setWhen(at)
            .setShowWhen(true)
            .build()
        NotificationManagerCompat.from(context).notify(context.accountKey(call.roomId), MISSED_NOTIFICATION_ID, notification)
    }

    /** "Maya started a video call" in a group: tap opens the conversation, which offers to join. */
    private fun showStarted(context: Context, started: ParsedNotification.IncomingCall, silent: Boolean) {
        val call = AppLock.rules(context).apply(started)
        ensureChannel(context)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(
            context, 0, MessageNotifier.conversationIntent(context, call.roomId), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_GROUP_CALLS)
            .setSmallIcon(R.drawable.ic_stat_call)
            .setColor(ACCENT)
            .setContentTitle(call.roomName.ifBlank { "Samtal" })
            .setContentText(if (call.video) str(R.string.started_a_video_call, call.callerName) else str(R.string.started_a_voice_call, call.callerName))
            .setSubText(context.accountLabel())
            .setLargeIcon(MessageNotifier.avatarBitmap(call.roomName.ifBlank { call.callerName }, adaptive = false))
            .setSilent(silent)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(STARTED_SHOWN_MS)
            .setWhen(call.sentAtMillis)
            .setShowWhen(true)
            .build()
        NotificationManagerCompat.from(context).notify(context.accountKey(call.roomId), STARTED_NOTIFICATION_ID, notification)
    }

    /**
     * Stops the ring when it no longer applies: declined on another of the user's devices (`m.rtc.decline` from
     * the user), joined on any device (the user in `activeRoomCallParticipants`),
     * the caller gone from the call, or the ring's lifetime over. The last two leave a missed-call notification.
     */
    private fun watch(context: Context, call: ParsedNotification.IncomingCall, remaining: Long, silent: Boolean) {
        val appContext = AccountContext.of(context)
        val key = appContext.accountKey(call.roomId)
        watchers.remove(key)?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val repository = MatrixRepository.get(appContext)
            val ownUserId = repository.ownUserId()
            val done = CompletableDeferred<String>()
            val handles = mutableListOf<TaskHandle>()
            val room = repository.sdkRoom(call.roomId)
            var timeline: Timeline? = null
            var callerSeen = false
            var missed = false
            fun check(info: RoomInfo) {
                val participants = info.activeRoomCallParticipants
                if (ownUserId != null && ownUserId in participants) done.complete("joined on a device")
                if (call.callerId in participants) callerSeen = true
                if (callerSeen && !info.hasRoomCall) done.complete("the caller left")
            }
            try {
                if (room != null) {
                    handles += room.subscribeToCallDeclineEvents(call.eventId, object : CallDeclineListener {
                        override fun call(userId: String) {
                            if (userId == ownUserId) done.complete("declined on a device")
                        }
                    })
                    handles += room.subscribeToRoomInfoUpdates(object : RoomInfoListener {
                        override fun call(roomInfo: RoomInfo) = check(roomInfo)
                    })
                    check(room.roomInfo())
                    // The subscription above misses a decline whose key arrives after it; the timeline doesn't.
                    try {
                        timeline = room.timeline().also { opened ->
                            handles += opened.addListener(object : TimelineListener {
                                override fun onUpdate(diffs: List<TimelineDiff>) {
                                    if (ownUserId != null && ownUserId in declinedBy(diffs, call.eventId)) done.complete("declined on a device")
                                }
                            })
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(TAG, "No timeline to watch ring ${call.eventId} in", error)
                    }
                }
                val reason = withTimeoutOrNull(remaining) { done.await() } ?: "expired"
                Log.i(TAG, "Ring ${call.eventId} in ${call.roomId} stopped: $reason")
                missed = reason == "expired" || reason == "the caller left"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Watching ring ${call.eventId} failed", error)
                missed = withTimeoutOrNull(remaining) { done.await() } == null
            } finally {
                handles.forEach { it.close() }
                timeline?.close()
                room?.close()
            }
            if (watchers[key] === coroutineContext[Job]) {
                stop(appContext, call.roomId, if (missed) SystemCallEnd.Missed else SystemCallEnd.Remote)
                // Answered or declined here cancels this watcher first, so reaching this with the ring still up
                // means nobody picked up on any device.
                if (missed) showMissed(appContext, call, silent)
            }
        }
        watchers[key] = job
        job.start()
    }

    private fun callUri(call: ParsedNotification.IncomingCall, accountId: String): Uri =
        Uri.Builder().scheme("dev.send.matrix").authority("call").appendPath(accountKey(accountId, call.roomId)).appendPath(call.eventId).build()
}

/** Who declined the ring [eventId], as far as [diffs] of its conversation's timeline say. */
internal fun declinedBy(diffs: List<TimelineDiff>, eventId: String): List<String> = diffs.flatMap(::timelineDiffItems).flatMap { item ->
    val event = item.asEvent()?.takeIf { (it.eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId == eventId }
    (event?.content as? TimelineItemContent.RtcNotification)?.declinedBy.orEmpty()
}
