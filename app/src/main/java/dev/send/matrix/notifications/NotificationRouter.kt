package dev.send.matrix.notifications

import kotlinx.coroutines.sync.withLock
import dev.send.matrix.AccountRegistry
import dev.send.matrix.SendSettings
import android.content.Context
import android.graphics.Bitmap
import dev.send.matrix.AppLock
import android.os.SystemClock
import android.util.Log
import dev.send.matrix.AccountContext
import dev.send.matrix.FIRST_ACCOUNT
import dev.send.matrix.MatrixRepository
import dev.send.matrix.str
import dev.send.matrix.R
import dev.send.matrix.QuietHoursStore
import dev.send.matrix.accountId
import dev.send.matrix.calls.CallTimings
import dev.send.matrix.calls.probeBeside
import dev.send.matrix.calls.probeConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.matrix.rustcomponents.sdk.NotificationItem

/** A room picture fetched ahead of its message: [url] is where it came from, [picture] is null when there is none in time. */
internal class PrefetchedPicture<out T>(val url: String?, val picture: T?)

/** The pictures a message notification shows: the sender's, and the conversation's. */
internal class FetchedPictures<out T>(val sender: T?, val conversation: T?)

/**
 * Fetches a room's picture while its pushed event is still being read, so the thumbnail's round trip hides inside
 * that read instead of sitting between it and posting. The whole fetch, finding the picture as well as loading it,
 * is given [waitMs] from when it starts: one that is slower than that is left for the next message, and the
 * notification is not held for it. Null when [hidden]: nothing is fetched for a room whose content is hidden, and
 * whoever shows the message loads the picture then if it is shown by then. Never throws but for cancellation, so
 * the result can be awaited wherever the message is decided on; a message that turns out suppressed never awaits
 * it, and the fetch finishes in the background, leaving the thumbnail in the SDK's cache for the next one.
 */
internal suspend fun <T> prefetchRoomPicture(
    hidden: Boolean,
    waitMs: Long,
    pictureUrl: suspend () -> String?,
    onError: (Exception) -> Unit = {},
    load: suspend (String) -> T?,
): PrefetchedPicture<T>? {
    if (hidden) return null
    // Kept outside the wait, so a picture that runs out of time still says where it would have come from: a sender
    // with the same picture then reuses the answer instead of asking again and holding the notification a second time.
    var url: String? = null
    val picture = withTimeoutOrNull(waitMs) {
        try {
            url = pictureUrl()
            url?.let { load(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onError(error)
            null
        }
    }
    return PrefetchedPicture(url, picture)
}

/**
 * The pictures for a message, from [prefetched] where the push path started one. A prefetched room picture is
 * neither fetched nor decoded again, and a sender whose picture is that same one reuses it as it stands, picture
 * or none. A sender picture that is still being prefetched is asked for alongside, as before: the avatar fetch
 * behind [load] is shared between those who ask at once, so that is one fetch, and neither picture waits for the
 * other to start. Without a prefetch (a sync-delivered message, or a room hidden when the push arrived) the room
 * picture is loaded here as it always was, its loading given [waitMs].
 */
internal suspend fun <T> fetchNotificationPictures(
    isGroup: Boolean,
    senderAvatarUrl: String?,
    prefetched: Deferred<PrefetchedPicture<T>?>?,
    waitMs: Long,
    roomPictureUrl: suspend () -> String?,
    onError: (Exception) -> Unit = {},
    load: suspend (String) -> T?,
): FetchedPictures<T> = coroutineScope {
    suspend fun loadInTime(url: String?): T? = url?.let {
        withTimeoutOrNull(waitMs) {
            try {
                load(it)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onError(error)
                null
            }
        }
    }
    val room = async {
        val ahead = prefetched?.await()
        if (ahead != null) {
            ahead.picture
        } else {
            val url = try {
                roomPictureUrl()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onError(error)
                null
            }
            loadInTime(url)
        }
    }
    val sender = async {
        val url = senderAvatarUrl ?: return@async null
        // Only a prefetch that is already done can be reused without making the sender wait for the room.
        val ahead = prefetched?.takeIf { it.isCompleted }?.await()
        if (ahead != null && ahead.url == url) ahead.picture else loadInTime(url)
    }
    val conversation = room.await()
    // In a 1:1 the conversation's picture is the other person's, where they have none of their own here.
    FetchedPictures(sender = sender.await() ?: conversation.takeUnless { isGroup }, conversation = conversation)
}

/**
 * Single entry point for every notification source — the SDK's sync notification handler (app running or
 * kept alive in the background), UnifiedPush messages and the periodic background sync — so each event is
 * decided on once: calls go to [IncomingCalls], messages through the filters below to [MessageNotifier].
 */
internal object NotificationRouter {
    private const val PREFS = "send_notifications"
    private const val KEY_SINCE = "notify_since"
    private const val KEY_NOTIFIED = "notified_events"
    private const val NOTIFIED_LIMIT = 300
    private const val PICTURE_WAIT_MS = 2_000L
    private const val PICTURE_SIZE_PX = 144

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val notifiedLock = Any()
    /** One account at a time decides about a message that others may have as well. */
    private val sharedRooms = kotlinx.coroutines.sync.Mutex()
    /** Events handled already, by account. */
    private val notified = HashMap<String, LinkedHashSet<String>>()

    /** Conversation the activity shows (UI state), whether or not the activity is in the foreground. */
    @Volatile var openRoomId: String? = null
    /** The thread it shows over that conversation, if any. */
    @Volatile var openThreadRoot: String? = null
    /** The account [openRoomId] is open in. */
    @Volatile var openAccountId: String = FIRST_ACCOUNT
    /** Set from MainActivity's onResume/onPause, so it is current even while Compose isn't drawing. */
    @Volatile var activityResumed = false

    /** The conversation the user is looking at: its messages show there, so they don't notify. */
    val visibleRoomId: String? get() = openRoomId.takeIf { activityResumed }

    // Every [Context] below is an account's (AccountContext), or stands for the active one.

    /** Called on the SDK's sync thread: copies the event out, then decides off that thread. */
    fun onSyncNotification(context: Context, item: NotificationItem, roomId: String) {
        val parsed = parseNotification(item, roomId) ?: return
        val account = AccountContext.of(context)
        (parsed as? ParsedNotification.IncomingCall)?.let { CallTimings.shared.arrived(it.eventId, "sync") }
        (parsed as? ParsedNotification.Encrypted)?.let { CallTimings.shared.arrived(it.eventId, "sync, before its key") }
        scope.launch { route(account, parsed) }
    }

    /**
     * Push or background fetch of one event: restores the session if the process was cold, decrypts the event
     * with the SDK notification client and routes it. Returns false when there was no session to use.
     */
    suspend fun fetchAndRoute(context: Context, roomId: String, eventId: String): Boolean {
        val repository = MatrixRepository.get(context)
        val restored = repository.restore { homeserver ->
            scope.probeBeside(CallTimings.isDetailed) {
                probeConnection(homeserver, SystemClock::elapsedRealtime) { Log.i(CallTimings.TAG, it) }
            }
        }
        if (!restored) {
            PushLog.add(context, "not signed in")
            return false
        }
        CallTimings.shared.arrival(eventId, "session open")
        logPerfStep("session open")
        if (!context.accountNotifies()) return true
        if (isNotified(context, eventId)) return true
        return coroutineScope {
            val ahead = launch { repository.readAheadForNotification() }
            // The room is known from the push before its event is read, so its picture starts now and its round trip
            // hides inside that read. In the router's scope, not this one: a message that turns out suppressed, a
            // ring, or nothing to notify must not hold the push open for a picture nobody is waiting for.
            val picture = scope.async {
                prefetchRoomPicture(
                    hidden = AppLock.rules(context).contentFor(roomId) == NotificationContent.Hidden,
                    waitMs = PICTURE_WAIT_MS,
                    pictureUrl = { repository.pictureOf(roomId) },
                    onError = { Log.w(TAG, "No picture for the notification of $eventId", it) },
                ) { repository.avatarBitmap(it, PICTURE_SIZE_PX) }
            }
            // The notification client syncs before it answers. That suits messages; a ring can't wait for it, and mostly needn't.
            val ring = launch { repository.readRing(roomId, eventId)?.takeIf { it.expiresAtMillis > System.currentTimeMillis() }?.let { CallTimings.shared.arrival(eventId, "ring read"); route(context, it) } }
            repository.readMessage(roomId, eventId)?.let { message ->
                logPerfStep("event read")
                ahead.join()
                PushLog.add(context, "read by itself${sentAgo(message)}: handed to notifications")
                route(context, message, picture)
                ring.cancel()
                return@coroutineScope true
            }
            val item = repository.fetchNotification(roomId, eventId)
            CallTimings.shared.arrival(eventId, "event read")
            logPerfStep("event read")
            // Whichever comes second finds the ring claimed.
            val parsed = item?.let { parseNotification(it, roomId) }
            PushLog.add(context, if (parsed == null) "read: nothing to notify (push rules, or gone)" else "read${sentAgo(parsed)}: handed to notifications")
            // Only a message waits for them; a ring goes on at once.
            if (parsed is ParsedNotification.Message) ahead.join()
            if (parsed == null) ahead.cancel()
            parsed?.let { route(context, it, picture) }
            ring.cancel()
            true
        }
    }

    /**
     * How old a message is when it is read, for the push history: it tells a push that came late from one that took
     * long to read. Empty for what has no time of its own.
     */
    internal fun sentAgo(parsed: ParsedNotification, now: Long = System.currentTimeMillis()): String {
        val sent = when (parsed) {
            is ParsedNotification.Message -> parsed.timestampMillis
            is ParsedNotification.Encrypted -> parsed.undecrypted.timestampMillis
            is ParsedNotification.IncomingCall -> parsed.sentAtMillis
            is ParsedNotification.Request -> return ""
        }
        return ", sent ${(now - sent).coerceAtLeast(0) / 1000} s ago"
    }

    /**
     * The pushed [event] couldn't be fetched or decrypted however often it was tried: says that a message arrived,
     * without what it says, unless it was told of already or its conversation is quiet.
     */
    internal suspend fun notifyUnfetched(context: Context, event: PushedEvent) {
        if (!context.accountNotifies() || isNotified(context, event.eventId) || event.roomId == visibleRoomId) return
        val repository = MatrixRepository.get(context)
        // What can't be read either is left out: better a notification too many than none.
        val muted = runCatching { repository.isRoomMuted(event.roomId) || repository.isHeldBack(event.roomId) }.getOrDefault(false)
        if (muted) return
        val name = runCatching { repository.conversation(event.roomId)?.name }.getOrNull() ?: "Samtal"
        val message = ParsedNotification.Message(
            roomId = event.roomId, eventId = event.eventId, senderId = "", senderName = name, roomName = name, isGroup = false,
            body = str(R.string.new_message), timestampMillis = System.currentTimeMillis(),
        )
        val quiet = runCatching { isQuiet(context, repository.ownUserId(), message) }.getOrDefault(false)
        MessageNotifier.showMessage(context, message, runCatching { repository.ownUserId() }.getOrNull(), silent = quiet, pictures = pictures(context, repository, message))
        PushLog.add(context, "shown without its text")
    }

    /** [picture] is the room picture the push path started fetching before the event was read, where there is one. */
    internal suspend fun route(context: Context, parsed: ParsedNotification, picture: Deferred<PrefetchedPicture<Bitmap>?>? = null) {
        if (!context.accountNotifies()) return
        val repository = MatrixRepository.get(context)
        try {
            when (parsed) {
                is ParsedNotification.Encrypted -> {
                    // Sync had the event before its room key: the notification client waits for the key.
                    val resolved = try {
                        repository.fetchNotification(parsed.roomId, parsed.eventId)?.let { parseNotification(it, parsed.roomId) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(TAG, "Could not decrypt ${parsed.eventId} for its notification", error)
                        parsed.undecrypted
                    }
                    // Null: redacted, gone, or filtered out by push rules once decrypted.
                    if (resolved is ParsedNotification.Encrypted) {
                        notifyMessage(context, repository, resolved.undecrypted, picture)
                    } else if (resolved != null) {
                        route(context, resolved, picture)
                    }
                }
                is ParsedNotification.Message -> notifyMessage(context, repository, parsed, picture)
                is ParsedNotification.Request ->
                    if (parsed.inviterId !in repository.ignoredUsers.value && claim(context, parsed.eventId)) {
                        MessageNotifier.showRequest(context, parsed, silent = isQuiet(context, repository.ownUserId(), parsed))
                    }
                is ParsedNotification.IncomingCall ->
                    if (parsed.callerId != repository.ownUserId()) {
                        val call = parsed.asListed(repository.listedAs(parsed.roomId))
                        val quiet = isQuiet(context, repository.ownUserId(), parsed)
                        when {
                            !parsed.ring -> callStarted(context, repository, call, quiet)
                            !claim(context, parsed.eventId) -> Unit
                            parsed.expiresAtMillis <= System.currentTimeMillis() ->
                                // A new device doesn't tell of the calls in the history it syncs.
                                if (parsed.sentAtMillis >= since(context)) IncomingCalls.onLateRing(context, call, silent = quiet)
                            else -> IncomingCalls.onIncomingCall(context, call, silent = quiet)
                        }
                    }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Notification for ${parsed.eventId} failed", error)
        }
    }

    /** A group's call doesn't ring; it is told as a message there is, and once however many accounts are in the group. */
    private suspend fun callStarted(context: Context, repository: MatrixRepository, call: ParsedNotification.IncomingCall, silent: Boolean) {
        val skip = call.roomId == visibleRoomId ||
            call.sentAtMillis < since(context) ||
            repository.isRoomMuted(call.roomId) ||
            repository.isHeldBack(call.roomId) ||
            !repository.roomMarks.current().allowNotification(call.roomId, false) ||
            repository.hasReadSince(call.roomId, call.sentAtMillis)
        if (skip) return
        sharedRooms.withLock {
            if (!claim(context, call.eventId)) return
            val told = AccountRegistry.get(context).state.value.accounts.any { it.id != context.accountId() && isNotified(AccountContext(context, it.id), call.eventId) }
            if (!told) IncomingCalls.onIncomingCall(context, call, silent)
        }
    }

    private suspend fun notifyMessage(
        context: Context,
        repository: MatrixRepository,
        message: ParsedNotification.Message,
        picture: Deferred<PrefetchedPicture<Bitmap>?>? = null,
    ) {
        val ownUserId = repository.ownUserId()
        // Its thread waits to be read even when nothing is shown for it, such as while the conversation around it is open.
        message.threadRoot?.let { root ->
            val seenThere = message.roomId == visibleRoomId && context.accountId() == openAccountId && openThreadRoot == root
            if (message.senderId != ownUserId && !seenThere && message.timestampMillis >= since(context) &&
                !repository.hasReadSince(message.roomId, message.timestampMillis, root)
            ) repository.noteThreadReply(message.roomId, root, message.timestampMillis)
        }
        val skip = message.senderId == ownUserId ||
            // Seen there, by whichever account; a conversation behind one of its threads isn't.
            (message.roomId == visibleRoomId && openThreadRoot.let { it == null || it == message.threadRoot }) ||
            // A new device doesn't replay the history it syncs.
            message.timestampMillis < since(context) ||
            isNotified(context, message.eventId) ||
            repository.isRoomMuted(message.roomId) ||
            repository.isHeldBack(message.roomId) ||
            !repository.roomMarks.current().allowNotification(message.roomId, message.mention) ||
            // Read on this or another device already.
            repository.hasReadSince(message.roomId, message.timestampMillis, message.threadRoot)
        // A skipped message never awaits the picture the push started: it finishes behind this, cached for the next.
        if (skip) return
        val named = message.asListed(repository.listedAs(message.roomId))
        val pictures = pictures(context, repository, named, picture)
        sharedRooms.withLock { showOnce(context, named, ownUserId, pictures) }
    }

    /**
     * The pictures for [message]'s notification. One that isn't there in time is left for the next message: the
     * notification matters more than its picture.
     */
    private suspend fun pictures(
        context: Context,
        repository: MatrixRepository,
        message: ParsedNotification.Message,
        prefetched: Deferred<PrefetchedPicture<Bitmap>?>? = null,
    ): MessagePictures {
        // Hidden by now, whatever was started before the event was read: nothing is shown, and nothing is awaited.
        if (AppLock.rules(context).contentFor(message.roomId) == NotificationContent.Hidden) return MessagePictures()
        val fetched = fetchNotificationPictures(
            isGroup = message.isGroup,
            senderAvatarUrl = message.senderAvatarUrl,
            prefetched = prefetched,
            waitMs = PICTURE_WAIT_MS,
            roomPictureUrl = { repository.pictureOf(message.roomId) },
            onError = { Log.w(TAG, "No picture for the notification of ${message.eventId}", it) },
        ) { repository.avatarBitmap(it, PICTURE_SIZE_PX) }
        return MessagePictures(sender = fetched.sender, conversation = fetched.conversation)
    }

    /**
     * Two accounts in the same room both get the message; it is told once, by the first that has it. The other takes
     * over when it is the one this person writes from there ([SendSettings.sendAs]), without another sound, or when
     * the first had to be quiet and it doesn't.
     */
    internal fun showOnce(context: Context, message: ParsedNotification.Message, ownUserId: String?, pictures: MessagePictures = MessagePictures()) {
        if (!claim(context, message.eventId)) return
        val quiet = isQuiet(context, ownUserId, message)
        val told = AccountRegistry.get(context).state.value.accounts.filter { it.id != context.accountId() }
            .firstOrNull { isNotified(AccountContext(context, it.id), message.eventId) }
        if (told == null) return MessageNotifier.showMessage(context, message, ownUserId, silent = quiet, pictures = pictures)
        val other = AccountContext(context, told.id)
        val sounded = !isQuiet(other, told.userId, message)
        val writesHere = SendSettings.get(context).sendAs.value[message.roomId] == context.accountId() && MessageNotifier.shows(other, message.roomId, message.threadRoot)
        if (!writesHere && (sounded || quiet)) return
        MessageNotifier.cancelThread(other, message.roomId, message.threadRoot)
        MessageNotifier.showMessage(context, message, ownUserId, silent = sounded || quiet, pictures = pictures)
    }

    /** Whether the quiet hours of [accountId] keep [parsed] silent now. */
    internal fun isQuiet(context: Context, accountId: String?, parsed: ParsedNotification): Boolean {
        val quiet = QuietHoursStore.get(context).of(accountId)
        return when (parsed) {
            is ParsedNotification.Message -> quiet.silences(parsed.roomId, parsed.senderId, call = false)
            is ParsedNotification.Encrypted -> isQuiet(context, accountId, parsed.undecrypted)
            is ParsedNotification.Request -> quiet.silences(parsed.roomId, parsed.inviterId, call = false)
            is ParsedNotification.IncomingCall -> quiet.silences(parsed.roomId, parsed.callerId, call = true)
        }
    }

    /** An invitation was answered or withdrawn: its notification goes, and a new one to the same place notifies again. */
    fun onRequestGone(context: Context, roomId: String) {
        MessageNotifier.cancelRequest(context, roomId)
        synchronized(notifiedLock) {
            val ids = loadNotified(context)
            if (ids.remove(requestKey(roomId))) state(context).edit().putString(KEY_NOTIFIED, ids.joinToString("\n")).apply()
        }
    }

    /** Whether [roomId]'s return at [untilMillis] is still to be told here; true only once. */
    fun claimSnoozeReturn(context: Context, roomId: String, untilMillis: Long): Boolean = claim(context, "snooze:$roomId:$untilMillis")

    fun onSignedIn(context: Context) {
        synchronized(notifiedLock) {
            state(context).edit().putLong(KEY_SINCE, System.currentTimeMillis()).remove(KEY_NOTIFIED).commit()
            notified[context.accountId()] = LinkedHashSet()
        }
    }

    fun onSignedOut(context: Context) {
        synchronized(notifiedLock) {
            state(context).edit().remove(KEY_SINCE).remove(KEY_NOTIFIED).commit()
            notified.remove(context.accountId())
        }
        if (context.accountId() == openAccountId) openRoomId = null
    }

    private fun since(context: Context): Long {
        val prefs = state(context)
        if (!prefs.contains(KEY_SINCE)) prefs.edit().putLong(KEY_SINCE, System.currentTimeMillis()).apply()
        return prefs.getLong(KEY_SINCE, System.currentTimeMillis())
    }

    private fun isNotified(context: Context, eventId: String): Boolean = synchronized(notifiedLock) {
        eventId in loadNotified(context)
    }

    /** Records [eventId] as handled; false if another source (sync vs push) already did. */
    private fun claim(context: Context, eventId: String): Boolean = synchronized(notifiedLock) {
        val ids = loadNotified(context)
        if (!ids.add(eventId)) return false
        while (ids.size > NOTIFIED_LIMIT) ids.remove(ids.first())
        state(context).edit().putString(KEY_NOTIFIED, ids.joinToString("\n")).apply()
        true
    }

    private fun loadNotified(context: Context): LinkedHashSet<String> = notified.getOrPut(context.accountId()) {
        LinkedHashSet(state(context).getString(KEY_NOTIFIED, null)?.split('\n')?.filter { it.isNotBlank() }.orEmpty())
    }

    private fun state(context: Context) = AccountContext.of(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Deletes the first account's part of the file it shares with [prefs]; the others' files go as a whole. */
    internal fun wipeFirst(app: Context) {
        prefs(app).edit().remove(KEY_SINCE).remove(KEY_NOTIFIED).commit()
    }

    /** Whether Send asked for the notification permission: the app's, not an account's. */
    internal fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
