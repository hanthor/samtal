package dev.send.matrix

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.send.matrix.notifications.MessageNotifier
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** A photo, video or file kept with a scheduled message until it goes (a copy under the app's files). */
data class ScheduledAttachment(val path: String, val name: String, val mimeType: String) {
    internal fun asShared() = SharedFile(File(path), name, mimeType)
}

/**
 * A message written now to be sent later (Messages' "Schedule send"): text, attachments or both; [failed] once
 * every attempt at its time failed.
 */
data class ScheduledMessage(
    val id: String,
    val roomId: String,
    val text: String,
    val sendAtMillis: Long,
    val createdAtMillis: Long,
    val failed: Boolean = false,
    val attachments: List<ScheduledAttachment> = emptyList(),
    /** Sent by tapping Send, and held for a moment so that it can be taken back (Undo send). */
    val held: Boolean = false,
    /** What a [held] message answers, and whom it mentions. */
    val replyToEventId: String? = null,
    val mentions: List<RoomPerson> = emptyList(),
    /** The first message of the thread a [held] message goes into; null for the conversation itself. */
    val threadRoot: String? = null,
    /** How many of its [parts] the SDK's send queue has; those are out of our hands and never handed over again. */
    val queuedParts: Int = 0,
    /** When handing over the next part began, noted before it does; 0 when none is under way. */
    val startedAtMillis: Long = 0L,
) {
    /** The events it is sent as: the files, then the text, which is the caption of a [held] single photo or video. */
    internal val parts: List<ScheduledPart> get() {
        val captioned = if (held) captionedPhoto(attachments.map { it.asShared() }, text) else null
        if (captioned != null) return listOf(ScheduledPart(attachments.single(), text))
        return attachments.map { ScheduledPart(it, null) } + listOfNotNull(text.takeIf { it.isNotBlank() }?.let { ScheduledPart(null, it) })
    }
    internal val queued: Boolean get() = queuedParts >= parts.size
    /** Nothing of it has left Send. */
    internal val undoable: Boolean get() = held && !failed && queuedParts == 0 && startedAtMillis == 0L
}

/** What the composer holds when Send is tapped, and gets back with Undo. */
internal data class HeldDraft(val text: String, val files: List<SharedFile>, val replyToEventId: String?, val mentions: List<RoomPerson>, val threadRoot: String? = null)

/**
 * Messages' scheduled send, kept on this device as Messages keeps it: the text and its time live here, and the
 * message is sent through the normal encrypted path when the time comes — by the open app if it is running
 * (woken when the next one comes due, so an on-screen schedule goes out on the minute) and otherwise by a WorkManager
 * job that restores the session, so a phone that was off sends it once it is back. Matrix's delayed events
 * (MSC4140) can't carry encrypted content from this client, so nothing is handed to the server early.
 *
 * Undo send holds messages in here too, for some seconds. Every message goes out once: each part is noted before and
 * after it is handed to the SDK's send queue, and after a crash in between the queue is asked first ([ScheduledSender]).
 */
class ScheduledMessages internal constructor(
    private val context: Context,
    private val sender: ScheduledSender = MatrixScheduledSender(context),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    /** Every message in here, soonest first, with those that only wait for the SDK to get them to the homeserver. */
    @Volatile private var all = load()
    private val _messages = MutableStateFlow(all.filterNot { it.queued })
    /** The messages still held on this device, soonest first; the conversation itself shows the ones handed over. */
    val messages: StateFlow<List<ScheduledMessage>> = _messages.asStateFlow()
    private val sending = Mutex()
    private val confirmations = HashMap<String, Deferred<Boolean>>()
    private var foregroundTicker: Job? = null

    /**
     * Schedules [text] and the staged [attachments] for [roomId] at [sendAtMillis]; it shows in the conversation
     * until it is sent. The staged copies move under the app's files so they outlive the cache and the process.
     */
    internal fun schedule(roomId: String, text: String, sendAtMillis: Long, attachments: List<SharedFile> = emptyList()): ScheduledMessage {
        val id = java.util.UUID.randomUUID().toString()
        val message = ScheduledMessage(
            id = id,
            roomId = roomId,
            text = text.trim(),
            sendAtMillis = sendAtMillis,
            createdAtMillis = now(),
            attachments = attachments.mapIndexed { index, shared -> keep(id, index, shared) },
        )
        change { it + message }
        enqueue(message, sendAtMillis - now())
        return message
    }

    /** Holds what Send was tapped on for [holdMillis]; until then [undo] takes it back. On disk when this returns. */
    internal fun hold(roomId: String, draft: HeldDraft, holdMillis: Long): ScheduledMessage {
        val id = java.util.UUID.randomUUID().toString()
        val start = now()
        val message = ScheduledMessage(
            id = id,
            roomId = roomId,
            text = draft.text,
            sendAtMillis = start + holdMillis,
            createdAtMillis = start,
            attachments = draft.files.mapIndexed { index, shared -> keep(id, index, shared) },
            held = true,
            replyToEventId = draft.replyToEventId,
            mentions = draft.mentions,
            threadRoot = draft.threadRoot,
        )
        change { it + message }
        // The job sends it when Send is closed meanwhile; an open Send does so to the second.
        enqueue(message, holdMillis)
        // Undispatched: the wait begins now, not when a thread is free.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            while (now() < message.sendAtMillis) delay((message.sendAtMillis - now()).coerceAtLeast(1L))
            sendDue()
        }
        return message
    }

    /** Takes a held message back, files and all, before anything of it was sent; null when it is too late. */
    internal fun undo(id: String): HeldDraft? {
        var taken: ScheduledMessage? = null
        change { list ->
            taken = list.firstOrNull { it.id == id && it.undoable }
            list.filterNot { it === taken }
        }
        val message = taken ?: return null
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        val files = message.attachments.map { kept ->
            val dir = context.cacheDir.resolve("composer/${java.util.UUID.randomUUID()}").apply { mkdirs() }
            SharedFile(move(File(kept.path), dir.resolve(kept.name)), kept.name, kept.mimeType)
        }
        attachmentsDir(id).deleteRecursively()
        return HeldDraft(message.text, files, message.replyToEventId, message.mentions, message.threadRoot)
    }

    /** Moves a staged file into this message's own directory (same filesystem; copied when a move isn't possible). */
    private fun keep(id: String, index: Int, shared: SharedFile): ScheduledAttachment {
        val dir = attachmentsDir(id).resolve(index.toString()).apply { mkdirs() }
        val target = move(shared.file, dir.resolve(shared.name))
        shared.file.parentFile?.takeIf { it.list()?.isEmpty() == true }?.delete()
        return ScheduledAttachment(target.absolutePath, shared.name, shared.mimeType)
    }

    private fun move(from: File, to: File): File {
        if (!from.renameTo(to)) {
            from.copyTo(to, overwrite = true, bufferSize = MEDIA_COPY_BUFFER_BYTES)
            from.delete()
        }
        return to
    }

    private fun attachmentsDir(id: String) = context.filesDir.resolve("scheduled/$id")

    /** Changes a scheduled message's text and time (Messages' "Update message"); its attachments stay. */
    fun update(id: String, text: String, sendAtMillis: Long) {
        val current = _messages.value.firstOrNull { it.id == id } ?: return
        val updated = current.copy(text = text.trim(), sendAtMillis = sendAtMillis, failed = false, held = false)
        change { list -> list.map { if (it.id == id) updated else it } }
        enqueue(updated, sendAtMillis - now())
    }

    /** Deletes a scheduled message without sending it. */
    fun cancel(id: String) {
        change { list -> list.filterNot { it.id == id } }
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        attachmentsDir(id).deleteRecursively()
    }

    /** Drops every scheduled message, its job and its attachments (sign-out). */
    fun clear() {
        val manager = WorkManager.getInstance(context)
        all.forEach { manager.cancelUniqueWork(workName(it.id)) }
        change { emptyList() }
        context.filesDir.resolve("scheduled").deleteRecursively()
    }

    /** Sends a scheduled message right away (Messages' "Send now"). */
    fun sendNow(id: String) {
        val current = _messages.value.firstOrNull { it.id == id } ?: return
        val due = current.copy(sendAtMillis = now(), failed = false)
        change { list -> list.map { if (it.id == id) due else it } }
        scope.launch { sendDue() }
        enqueue(due, 0L)
    }

    /** Scheduled messages of one conversation, soonest first. */
    fun forRoom(roomId: String): List<ScheduledMessage> = _messages.value.filter { it.roomId == roomId }

    /**
     * While the app is on screen, due messages go out from here as they come due; WorkManager's job stays
     * enqueued as the fallback and finds nothing left to do. Nothing is polled: with nothing scheduled this
     * sleeps until the list changes (it used to wake every [FOREGROUND_TICK_MS] — 720 times an hour per
     * account, empty or not), and with something scheduled it sleeps until that one's time, waking early
     * only if the list changes. A wall-clock jump is WorkManager's to notice, as before for a closed app.
     */
    fun onForeground(active: Boolean) {
        // A message the SDK's queue holds but whose job gave up confirming (see [MAX_CONFIRM_ATTEMPTS]) is
        // asked about again while Send is open anyway, so it is forgotten once it has gone out.
        if (active) all.filter { it.queued }.forEach { confirmation(it.id) }
        foregroundTicker?.cancel()
        foregroundTicker = if (active) scope.launch {
            while (true) {
                val messages = _messages.value
                when (val wait = foregroundWaitMs(messages, now())) {
                    // Nothing that can come due: sleep until something is scheduled, updated or taken back.
                    null -> _messages.first { it != messages }
                    0L -> {
                        sendDue()
                        // Still due: handing over failed, so try again after a tick rather than spin on it.
                        val after = _messages.value
                        if (foregroundWaitMs(after, now()) == 0L) {
                            withTimeoutOrNull(FOREGROUND_TICK_MS) { _messages.first { it != after } }
                        }
                    }
                    else -> withTimeoutOrNull(wait) { _messages.first { it != messages } }
                }
            }
        } else null
    }

    /**
     * Hands every message whose time has come to the SDK's send queue, one at a time. One that couldn't be is tried
     * again; after the last of the tries of its own job ([lastTryOf]) it is marked [ScheduledMessage.failed] and shown
     * as "Not sent".
     */
    suspend fun sendDue(lastTryOf: String? = null) = sending.withLock {
        for (message in all.filter { !it.failed && !it.queued && it.sendAtMillis <= now() }) {
            try {
                handOver(message.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Scheduled message ${message.id} for ${message.roomId} not sent", error)
                if (message.id == lastTryOf) {
                    change { list -> list.map { if (it.id == message.id) it.copy(failed = true) else it } }
                    MessageNotifier.showActionFailed(context, message.roomId, if (message.held) str(R.string.message_not_sent) else str(R.string.scheduled_message_not_sent))
                }
            }
        }
    }

    private suspend fun handOver(id: String) {
        while (true) {
            val message = find(id) ?: return
            val part = message.parts.getOrNull(message.queuedParts) ?: break
            if (message.startedAtMillis == 0L || !sender.wasEnqueued(message, part)) {
                // From here on it can't be undone; null when it was undone or deleted just now.
                val started = start(id) ?: return
                sender.enqueue(started, part)
            }
            // Noted, but not waited on: if this write is lost with the process, the started note
            // above is still there, recovery asks the queue first, and the part is not sent again.
            change(durable = false) { list -> list.map { if (it.id == id) it.copy(queuedParts = it.queuedParts + 1, startedAtMillis = 0L) else it } }
        }
        attachmentsDir(id).deleteRecursively()
        confirmation(id)
    }

    private fun start(id: String): ScheduledMessage? {
        change { list -> list.map { if (it.id == id) it.copy(startedAtMillis = now()) else it } }
        return find(id)
    }

    /**
     * Waits until the homeserver has a message that was handed over, and forgets it then. False when it takes too
     * long, such as offline: the message's job then comes back, since the SDK only sends while Send runs.
     */
    internal suspend fun confirmSent(id: String): Boolean = confirmation(id).await()

    private fun confirmation(id: String): Deferred<Boolean> = synchronized(confirmations) {
        confirmations[id]?.takeUnless { it.isCompleted } ?: scope.async {
            val message = find(id)?.takeIf { it.queued } ?: return@async true
            val sent = try {
                sender.awaitSent(message)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Not known yet whether scheduled message $id was sent", error)
                false
            }
            // Likewise: a lost removal only asks again whether it was sent; it is never handed over again.
            if (sent) change(durable = false) { list -> list.filterNot { it.id == id } }
            sent
        }.also { confirmations[id] = it }
    }

    internal fun find(id: String): ScheduledMessage? = all.firstOrNull { it.id == id }

    private fun enqueue(message: ScheduledMessage, delayMillis: Long) {
        val request = OneTimeWorkRequestBuilder<ScheduledSendWorker>()
            .setInputData(workDataOf(KEY_ID to message.id, WORK_ACCOUNT to context.accountId()))
            .setInitialDelay(delayMillis.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            // Without a connection it waits for one, instead of using up its tries.
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag(WORK_TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(message.id), ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Read-modify-write of the list under one lock (schedules arrive from an IO thread, the rest from the UI).
     * [durable] changes are on disk when this returns; the rest are only noted, for steps recovery can
     * safely redo (see [handOver] and [confirmation]).
     */
    private fun change(durable: Boolean = true, transform: (List<ScheduledMessage>) -> List<ScheduledMessage>) =
        synchronized(this) { save(transform(all), durable) }

    private fun save(messages: List<ScheduledMessage>, durable: Boolean) {
        val sorted = messages.sortedBy { it.sendAtMillis }
        // Nothing changed (cancelling one already gone, clearing an empty list): the whole
        // list is one blob, so writing it again is the expensive part.
        if (sorted == all) return
        all = sorted
        _messages.value = sorted.filterNot { it.queued }
        val array = JSONArray()
        sorted.forEach { message ->
            array.put(
                JSONObject()
                    .put("id", message.id)
                    .put("roomId", message.roomId)
                    .put("text", message.text)
                    .put("sendAt", message.sendAtMillis)
                    .put("createdAt", message.createdAtMillis)
                    .put("failed", message.failed)
                    .put("held", message.held)
                    .put("replyTo", message.replyToEventId)
                    .put("mentions", JSONArray().also { people -> message.mentions.forEach { people.put(JSONObject().put("id", it.userId).put("name", it.displayName)) } })
                    .put("thread", message.threadRoot)
                    .put("queued", message.queuedParts)
                    .put("startedAt", message.startedAtMillis)
                    .put(
                        "attachments",
                        JSONArray().also { files ->
                            message.attachments.forEach { files.put(JSONObject().put("path", it.path).put("name", it.name).put("mime", it.mimeType)) }
                        },
                    ),
            )
        }
        val editor = prefs.edit().putString(KEY_MESSAGES, array.toString())
        // Written before going on, not at some point: this is what survives the process. The
        // noted-only steps above may ride along with the next durable write instead.
        if (durable) {
            if (!editor.commit()) Log.w(TAG, "Scheduled messages could not be saved")
        } else {
            editor.apply()
        }
    }

    private fun load(): List<ScheduledMessage> = runCatching {
        val array = JSONArray(prefs.getString(KEY_MESSAGES, null) ?: return emptyList())
        List(array.length()) { index ->
            val item = array.getJSONObject(index)
            ScheduledMessage(
                id = item.getString("id"),
                roomId = item.getString("roomId"),
                text = item.getString("text"),
                sendAtMillis = item.getLong("sendAt"),
                createdAtMillis = item.optLong("createdAt", 0L),
                failed = item.optBoolean("failed", false),
                attachments = item.optJSONArray("attachments")?.let { files ->
                    List(files.length()) { i -> files.getJSONObject(i).let { ScheduledAttachment(it.getString("path"), it.getString("name"), it.getString("mime")) } }
                } ?: emptyList(),
                held = item.optBoolean("held", false),
                replyToEventId = item.optString("replyTo").ifEmpty { null },
                mentions = item.optJSONArray("mentions")?.let { people ->
                    List(people.length()) { i -> people.getJSONObject(i).let { RoomPerson(it.getString("id"), it.optString("name").ifEmpty { null }, null) } }
                } ?: emptyList(),
                threadRoot = item.optString("thread").ifEmpty { null },
                queuedParts = item.optInt("queued", 0),
                startedAtMillis = item.optLong("startedAt", 0L),
            )
        }.sortedBy { it.sendAtMillis }
    }.getOrDefault(emptyList())

    companion object {
        private const val TAG = "ScheduledMessages"
        private const val PREFS = "scheduled_messages"
        private const val KEY_MESSAGES = "messages"
        internal const val KEY_ID = "scheduled_message_id"
        private const val WORK_TAG = "scheduled-send"
        internal const val MAX_ATTEMPTS = 3

        /**
         * How many times a message's job comes back to confirm the homeserver has it before giving up and
         * saying so. Confirming holds the phone awake for up to 30 s (plus two minutes a file) a try, and it
         * used to retry for ever: at the backoff's five-hour cap that is some 12 wakelock-minutes a day,
         * indefinitely, for one stuck message. Twelve tries on the 30 s-doubling backoff span about 13 hours
         * of a homeserver that cannot be reached, which rides out an outage; the message stays in the SDK's
         * send queue either way and still goes out when Send next runs and syncs, and [onForeground] asks
         * about it again then. Only tries with a connection count: without one the job waits, as before.
         */
        internal const val MAX_CONFIRM_ATTEMPTS = 12

        /** Whether confirm try number [runAttemptCount] (from 0) failing is retried, or is the last. */
        internal fun confirmRetried(runAttemptCount: Int): Boolean = runAttemptCount + 1 < MAX_CONFIRM_ATTEMPTS

        /** How long the open app waits before trying again to hand over a due message that failed. */
        internal const val FOREGROUND_TICK_MS = 5_000L

        /**
         * How long the foreground ticker may sleep at [nowMillis]: null when nothing in [messages] can come
         * due (empty, or only failed ones), 0 when something is due now, else until the next one's time.
         */
        internal fun foregroundWaitMs(messages: List<ScheduledMessage>, nowMillis: Long): Long? {
            val next = messages.filterNot { it.failed }.minOfOrNull { it.sendAtMillis } ?: return null
            return (next - nowMillis).coerceAtLeast(0L)
        }

        /** Tests put their own in here. */
        @Volatile internal var instance: ScheduledMessages? = null
        private val instances = PerAccount { ScheduledMessages(it) }

        /** The scheduled messages of the account [context] stands for. */
        fun get(context: Context): ScheduledMessages = instance ?: instances.get(context)

        private fun workName(id: String) = "$WORK_TAG-$id"
    }
}

/**
 * WorkManager's side of a scheduled message: hands it over when it is due (restoring the session when cold) and stays
 * until the homeserver has it, retrying on failure.
 */
class ScheduledSendWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val store = ScheduledMessages.get(applicationContext.forWork(inputData))
        val id = inputData.getString(ScheduledMessages.KEY_ID) ?: return Result.failure()
        // Already sent by the open app (or deleted): nothing to do.
        val message = store.find(id) ?: return Result.success()
        if (!message.queued) store.sendDue(lastTryOf = id.takeIf { runAttemptCount + 1 >= ScheduledMessages.MAX_ATTEMPTS })
        val now = store.find(id) ?: return Result.success()
        return when {
            now.failed -> Result.failure()
            !now.queued -> Result.retry()
            store.confirmSent(id) -> Result.success()
            // The SDK has it, and needs Send to run to get it out — but not at any cost in wakelocks:
            // after [ScheduledMessages.MAX_CONFIRM_ATTEMPTS] tries the job gives up and says so, and the
            // queue still holds the message for the next time Send runs.
            ScheduledMessages.confirmRetried(runAttemptCount) -> Result.retry()
            else -> {
                MessageNotifier.showActionFailed(
                    applicationContext,
                    now.roomId,
                    if (now.held) str(R.string.message_not_sent) else str(R.string.scheduled_message_not_sent),
                )
                Result.failure()
            }
        }
    }
}
