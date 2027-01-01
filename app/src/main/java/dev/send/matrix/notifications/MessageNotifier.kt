package dev.send.matrix.notifications

import dev.send.matrix.AccountContext
import dev.send.matrix.AccountRegistry
import dev.send.matrix.BridgedContacts
import dev.send.matrix.PhoneContacts
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.service.notification.StatusBarNotification
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.content.LocusIdCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import dev.send.matrix.AppLock
import dev.send.matrix.BubbleActivity
import dev.send.matrix.MainActivity
import dev.send.matrix.MessageReminder
import dev.send.matrix.R
import dev.send.matrix.SnoozeActivity
import dev.send.matrix.ShareTarget
import dev.send.matrix.accountId
import dev.send.matrix.accountKey
import dev.send.matrix.avatarPalette
import dev.send.matrix.plural
import dev.send.matrix.splitAccountKey
import dev.send.matrix.str

/** The pictures of a message's notification; null where there is none, and a letter stands in. */
internal data class MessagePictures(val sender: Bitmap? = null, val conversation: Bitmap? = null)

/**
 * Renders conversations as `MessagingStyle` notifications on the "Messages" channel, one per room (tagged with
 * the room ID) and one for each of its threads ([tag]), of the account its `context` stands for, backed by a long-lived conversation shortcut so they sit in the system's Conversations section.
 * Message text is private on the lock screen.
 */
internal object MessageNotifier {
    const val CHANNEL_MESSAGES = "messages"
    const val NOTIFICATION_ID = 1
    const val CHANNEL_REMINDERS = "reminders"
    const val REMINDER_ID = 20
    const val REQUEST_ID = 21
    const val EXTRA_ROOM_ID = "dev.send.matrix.extra.ROOM_ID"
    /** The account of [EXTRA_ROOM_ID]; without it, the first one. */
    const val EXTRA_ACCOUNT_ID = "dev.send.matrix.extra.ACCOUNT_ID"
    const val EXTRA_EVENT_ID = "dev.send.matrix.extra.EVENT_ID"
    internal const val EXTRA_CODE = "dev.send.matrix.extra.CODE"
    const val EXTRA_THREAD_ROOT = "dev.send.matrix.extra.THREAD_ROOT"
    const val REMOTE_INPUT_REPLY = "dev.send.matrix.REPLY_TEXT"
    const val ACTION_OPEN_CONVERSATION = "dev.send.matrix.action.OPEN_CONVERSATION"
    /** With [conversationIntent]: "voice" or "video", the message to leave there after a call nobody answered. */
    const val EXTRA_LEAVE_MESSAGE = "dev.send.matrix.extra.LEAVE_MESSAGE"
    private const val EXTRA_LAST_EVENT_ID = "dev.send.matrix.extra.LAST_EVENT_ID"
    private const val EXTRA_MESSAGE_COUNT = "dev.send.matrix.extra.MESSAGE_COUNT"
    /** The newest messages a notification carries; Android's shade shows no more, and each re-post parcels all of them. */
    internal const val MAX_STYLE_MESSAGES = 10
    /** An unchanged shortcut is pushed again at most this often, however busy the conversation. */
    private const val SHORTCUT_REPUBLISH_MS = 10 * 60_000L
    /** Letter avatars by name and shape, and contact pictures by their URL: a burst reuses them instead of redrawing. */
    private val avatarBitmaps = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>) = size > 24
    }
    private val contactPictures = object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>) = size > 16
    }
    /** Conversations' pictures by account and room, for what is posted again without loading them. */
    private val conversationPictures = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>) = size > 32
    }
    /** Conversation icons drawn for bubbles and shortcuts, by account, room and name, with the picture they were drawn from. */
    private val conversationIcons = object : LinkedHashMap<String, Pair<Bitmap?, Bitmap>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Bitmap?, Bitmap>>) = size > 32
    }
    /** Pictures shrunk to a person's icon, by the picture they came from: a burst reuses them instead of rescaling. */
    private val personIcons = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Bitmap, Bitmap>())
    /** The widest a person's icon in a notification is drawn; each message of the style parcels its own copy. */
    internal const val PERSON_ICON_PX = 96
    private class PublishedShortcut(val roomName: String, val personKey: String?, val personName: String?, val atMillis: Long, val picture: Bitmap?)
    private val publishedShortcuts = HashMap<String, PublishedShortcut>()
    internal const val ACCENT = 0xFF7A3158.toInt()
    private const val BUBBLE_HEIGHT_DP = 600

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_MESSAGES) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, str(R.string.messages), NotificationManager.IMPORTANCE_HIGH).apply {
                description = str(R.string.new_messages_in_your_conversations)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            },
        )
    }

    /** Opens [roomId] in Send, with the thread [threadRoot] over it; used by the notification tap and the conversation shortcut. */
    fun conversationIntent(context: Context, roomId: String, threadRoot: String? = null): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_CONVERSATION)
            // Distinct data per room keeps one PendingIntent per conversation.
            .setData(roomUri(context.accountKey(roomId), threadRoot))
            .putExtra(EXTRA_ROOM_ID, roomId)
            .putExtra(EXTRA_THREAD_ROOT, threadRoot)
            .putExtra(EXTRA_ACCOUNT_ID, context.accountId())
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** [silent]: no sound, vibration or pop-up (quiet hours). */
    fun showMessage(context: Context, received: ParsedNotification.Message, ownUserId: String?, silent: Boolean = false, pictures: MessagePictures = MessagePictures()) {
        val rules = AppLock.rules(context)
        val message = rules.apply(received.withContactName(context))
        val visible = if (rules.contentFor(message.roomId) == NotificationContent.Hidden) MessagePictures() else pictures
        remember(context, message.roomId, visible.conversation)
        val sender = person(context, message.senderId, message.senderName, visible.sender)
        // The shade once for this message: it parcels every notification up, and the group summary reuses it.
        val up = NotificationManagerCompat.from(context).activeNotifications
        val active = activeNotification(context, tag(message.roomId, message.threadRoot), up)
        val style = active?.let { messagingStyle(it) }
            ?: NotificationCompat.MessagingStyle(Person.Builder().setName(str(R.string.you)).setKey(ownUserId ?: "self").build())
        val messageCount = messageCount(active, style) + 1
        style.addMessage(NotificationCompat.MessagingStyle.Message(message.body, message.timestampMillis, sender))
        style.setConversationTitle(if (message.isGroup) message.roomName else null)
        style.setGroupConversation(message.isGroup)
        if (rules.allowsShortcut(message.roomId)) publishShortcut(context, message.roomId, message.roomName, if (message.isGroup) null else sender)
        post(context, message.roomId, capped(style), messageCount, lastEventId = message.eventId, alert = true, status = null, threadRoot = message.threadRoot, silent = silent, known = up)
    }

    /** Adds the user's sent inline reply to the conversation and stops the reply spinner, silently. */
    fun showSentReply(context: Context, roomId: String, text: String, threadRoot: String? = null) {
        val up = NotificationManagerCompat.from(context).activeNotifications
        val active = activeNotification(context, tag(roomId, threadRoot), up) ?: return
        val style = messagingStyle(active) ?: return
        style.addMessage(NotificationCompat.MessagingStyle.Message(AppLock.rules(context).ownText(roomId, text), System.currentTimeMillis(), null as Person?))
        post(context, roomId, capped(style), messageCount(active, style), lastEventId(active), alert = false, status = null, threadRoot = threadRoot, known = up)
    }

    /** Re-posts the conversation (ending the reply spinner) with why the action didn't go through. */
    fun showActionFailed(context: Context, roomId: String, status: String, threadRoot: String? = null) {
        val up = NotificationManagerCompat.from(context).activeNotifications
        val active = activeNotification(context, tag(roomId, threadRoot), up) ?: return
        val style = messagingStyle(active) ?: return
        post(context, roomId, capped(style), messageCount(active, style), lastEventId(active), alert = false, status = status, threadRoot = threadRoot, known = up)
    }

    /** For what was asked to come up at a time: reminders, and snoozed conversations. */
    internal fun ensureRemindersChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_REMINDERS, str(R.string.reminders), NotificationManager.IMPORTANCE_HIGH).apply {
                description = str(R.string.messages_you_asked_to_be_reminded_of)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            },
        )
    }

    /** The reminder someone set on a message; tapping it opens the conversation at that message. */
    fun showReminder(context: Context, reminder: MessageReminder) {
        ensureRemindersChannel(context)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        fun builder() = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_stat_message)
            .setColor(ACCENT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
        val content = AppLock.rules(context).contentFor(reminder.roomId)
        val title = if (content == NotificationContent.Hidden) str(R.string.reminder) else str(R.string.reminder_2, reminder.conversation)
        val text = if (content == NotificationContent.Full) reminder.text else str(R.string.tap_to_see_the_message)
        val open = conversationIntent(context, reminder.roomId)
            // Its own data, or it would share (and change) the conversation's own intent.
            .setData(roomUri(context.accountKey(reminder.roomId)).buildUpon().appendPath(reminder.eventId).build())
            .putExtra(EXTRA_EVENT_ID, reminder.eventId)
        NotificationManagerCompat.from(context).notify(
            context.accountKey(reminder.eventId), REMINDER_ID,
            builder()
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(builder().setContentTitle("Samtal").setContentText(str(R.string.reminder)).build())
                .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build(),
        )
    }

    /** An invitation: tapping it opens the message requests, where whoever invites can also be blocked. */
    internal fun showRequest(context: Context, request: ParsedNotification.Request, silent: Boolean = false) {
        ensureChannel(context)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val rules = AppLock.rules(context)
        val hidden = rules.contentFor(request.roomId) == NotificationContent.Hidden
        val text = if (hidden) str(R.string.message_request) else if (request.direct) str(R.string.wants_to_chat_with_you) else str(R.string.invites_you_to, request.roomName)
        fun action(icon: Int, label: String, action: String) = NotificationCompat.Action.Builder(
            icon, label,
            PendingIntent.getBroadcast(context, 0, actionIntent(context, action, request.roomId), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
        ).setShowsUserInterface(false).build()
        val open = Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_REQUESTS)
            // Data of its own for each account keeps their intents apart.
            .setData(Uri.Builder().scheme("dev.send.matrix").authority("requests").appendPath(context.accountId()).build())
            .putExtra(EXTRA_ACCOUNT_ID, context.accountId()).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        fun builder() = NotificationCompat.Builder(context, CHANNEL_MESSAGES).setSmallIcon(R.drawable.ic_stat_message).setColor(ACCENT)
        NotificationManagerCompat.from(context).notify(
            context.accountKey(request.roomId), REQUEST_ID,
            builder()
                .setContentTitle(if (hidden) "Samtal" else request.inviterName)
                .setContentText(text)
                // Anyone can take any name.
                .ofAccount(context, detail = request.inviterId.takeUnless { hidden })
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setSilent(silent)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(builder().setContentTitle("Samtal").setContentText(str(R.string.message_request)).build())
                .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .apply {
                    if (!rules.allowsActions) return@apply
                    addAction(action(R.drawable.ic_stat_message, str(R.string.accept), NotificationActionReceiver.ACTION_ACCEPT_REQUEST))
                    addAction(action(R.drawable.ic_stat_message, str(R.string.decline), NotificationActionReceiver.ACTION_DECLINE_REQUEST))
                }
                .build(),
        )
        AccountGroups.posted(context, context.accountKey(request.roomId), REQUEST_ID)
    }

    fun cancelRequest(context: Context, roomId: String) {
        NotificationManagerCompat.from(context).cancel(context.accountKey(roomId), REQUEST_ID)
        AccountGroups.cancelled(context, listOf(context.accountKey(roomId)), REQUEST_ID)
    }

    /** Says on the invitation's notification why the answer didn't go through. */
    fun showRequestFailed(context: Context, roomId: String, status: String) {
        val manager = NotificationManagerCompat.from(context)
        val active = manager.activeNotifications.firstOrNull { it.id == REQUEST_ID && it.tag == context.accountKey(roomId) } ?: return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        manager.notify(context.accountKey(roomId), REQUEST_ID, NotificationCompat.Builder(context, active.notification).setSubText(status).setOnlyAlertOnce(true).build())
    }

    /** Takes away everything about new messages in [roomId], in its threads as well. */
    fun cancel(context: Context, roomId: String) {
        val manager = NotificationManagerCompat.from(context)
        val threads = context.accountKey(tag(roomId, ""))
        val up = manager.activeNotifications
        val tags = up.filter { it.id == NOTIFICATION_ID && it.tag?.startsWith(threads) == true }.map { it.tag } + context.accountKey(roomId)
        tags.forEach { manager.cancel(it, NOTIFICATION_ID) }
        AccountGroups.cancelled(context, tags, NOTIFICATION_ID, known = up)
    }

    /** Takes away the thread [threadRoot]'s notification only; with null, the conversation's without its threads. */
    fun cancelThread(context: Context, roomId: String, threadRoot: String?) {
        val tag = context.accountKey(tag(roomId, threadRoot))
        NotificationManagerCompat.from(context).cancel(tag, NOTIFICATION_ID)
        AccountGroups.cancelled(context, listOf(tag), NOTIFICATION_ID)
    }

    /** A conversation's or thread's message notification that is up, and when its newest message was sent. */
    data class Shown(val roomId: String, val threadRoot: String?, val newestMillis: Long)

    /** Those of this context's account. */
    fun shown(context: Context): List<Shown> = NotificationManagerCompat.from(context).activeNotifications.mapNotNull { posted ->
        if (posted.id != NOTIFICATION_ID) return@mapNotNull null
        val (account, tag) = splitAccountKey(posted.tag ?: return@mapNotNull null)
        if (account != context.accountId()) return@mapNotNull null
        val newest = messagingStyle(posted)?.messages?.maxOfOrNull { it.timestamp } ?: return@mapNotNull null
        Shown(tag.substringBefore(" thread "), tag.substringAfter(" thread ", "").ifEmpty { null }, newest)
    }

    /** As [cancelThread] for every account in the room: what was read in one is read. */
    fun cancelInAllAccounts(context: Context, roomId: String, threadRoot: String?) =
        AccountRegistry.get(context).state.value.accounts.forEach { cancelThread(AccountContext(context, it.id), roomId, threadRoot) }

    /** Whether a notification for [roomId], or its thread [threadRoot], is there now. */
    fun shows(context: Context, roomId: String, threadRoot: String?): Boolean = activeNotification(context, tag(roomId, threadRoot)) != null

    /** The tag of the notification for [roomId], or for one of its threads, within its account; see [accountKey]. */
    internal fun tag(roomId: String, threadRoot: String?): String = if (threadRoot == null) roomId else "$roomId thread $threadRoot"

    /** [roomId] was locked or unlocked: what already shows of it outside Send goes. */
    fun forget(context: Context, roomId: String) {
        val manager = NotificationManagerCompat.from(context)
        cancel(context, roomId)
        cancelRequest(context, roomId)
        IncomingCalls.cancelMissed(context, roomId)
        // A reminder's notification doesn't say which conversation it is from.
        manager.activeNotifications.filter { it.id == REMINDER_ID && it.tag != null && splitAccountKey(it.tag).first == context.accountId() }.forEach { manager.cancel(it.tag, it.id) }
        val shortcut = listOf(context.accountKey(roomId))
        synchronized(publishedShortcuts) { publishedShortcuts.remove(context.accountKey(roomId)) }
        synchronized(conversationPictures) { conversationPictures.remove(context.accountKey(roomId)) }
        synchronized(conversationIcons) { conversationIcons.keys.removeAll { it.startsWith(context.accountKey(roomId) + "\u0000") } }
        ShortcutManagerCompat.removeDynamicShortcuts(context, shortcut)
        ShortcutManagerCompat.removeLongLivedShortcuts(context, shortcut)
    }

    /** Sign-out: removes every notification (calls included) and conversation shortcut of the old session; other accounts keep theirs. */
    fun clearAll(context: Context) {
        IncomingCalls.clearAll(context)
        clearShown(context)
    }

    /** New rules for what may show, or sign-out: everything of this account that already shows goes, but a call rings on. */
    fun clearShown(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        val account = context.accountId()
        manager.activeNotifications.filter { (it.id == NOTIFICATION_ID || it.id == REMINDER_ID || it.id == REQUEST_ID || it.id == IncomingCalls.MISSED_NOTIFICATION_ID || it.id == IncomingCalls.STARTED_NOTIFICATION_ID) && it.tag != null && splitAccountKey(it.tag).first == account }.forEach { manager.cancel(it.tag, it.id) }
        AccountGroups.clear(context)
        val ids = ShortcutManagerCompat.getShortcuts(
            context,
            // Android keeps those with a notification or a bubble also after newer ones took their place.
            ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_CACHED,
        ).map { it.id }.filter { splitAccountKey(it).first == account }
        // Every remembered shortcut of the account, not only the ones the system still has: one it trimmed
        // must not be remembered as published once the account signs out or locks.
        synchronized(publishedShortcuts) { publishedShortcuts.keys.removeAll { splitAccountKey(it).first == account } }
        synchronized(conversationPictures) { conversationPictures.keys.removeAll { splitAccountKey(it).first == account } }
        synchronized(conversationIcons) { conversationIcons.keys.removeAll { splitAccountKey(it.substringBefore("\u0000")).first == account } }
        if (ids.isEmpty()) return
        ShortcutManagerCompat.removeDynamicShortcuts(context, ids)
        ShortcutManagerCompat.removeLongLivedShortcuts(context, ids)
    }

    private fun post(
        context: Context,
        roomId: String,
        style: NotificationCompat.MessagingStyle,
        messageCount: Int,
        lastEventId: String?,
        alert: Boolean,
        status: String?,
        threadRoot: String?,
        silent: Boolean = false,
        known: Array<StatusBarNotification>? = null,
    ) {
        ensureChannel(context)
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_message)
            .setColor(ACCENT)
            .setContentTitle("Samtal")
            .setContentText(if (messageCount <= 1) str(R.string.new_message) else plural(R.plurals.new_messages, messageCount))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .build()
        val rules = AppLock.rules(context)
        val hidden = rules.contentFor(roomId) == NotificationContent.Hidden
        val builder = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_message)
            .setColor(ACCENT)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    0,
                    conversationIntent(context, roomId, threadRoot),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setAutoCancel(true)
            .setOnlyAlertOnce(!alert)
            .setSilent(silent)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setWhen(style.messages.lastOrNull()?.timestamp ?: System.currentTimeMillis())
            .setShowWhen(true)
            .addExtras(android.os.Bundle().apply { putString(EXTRA_LAST_EVENT_ID, lastEventId); putInt(EXTRA_MESSAGE_COUNT, messageCount) })
        // Messages orders the actions "Mark as read", then "Reply"; Send adds Snooze. Nobody answers someone they can't see.
        if (rules.allowsActions) builder.addAction(markReadAction(context, roomId, lastEventId, threadRoot))
        // Android shows three, so a code to copy takes Snooze's place.
        val code = style.messages.lastOrNull()?.takeIf { it.person != null && it.person?.key != style.user.key }?.text?.let { oneTimeCode(it.toString()) }
        if (rules.allowsActions && !hidden) {
            builder.addAction(replyAction(context, roomId, threadRoot))
            if (code != null) builder.addAction(copyCodeAction(context, roomId, code, threadRoot))
            else builder.addAction(
                R.drawable.ic_action_snooze, str(R.string.snooze),
                PendingIntent.getActivity(context, 0, SnoozeActivity.intent(context, roomId), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )
        }
        if (rules.allowsShortcut(roomId)) {
            builder.setShortcutId(context.accountKey(roomId)).setLocusId(LocusIdCompat(context.accountKey(roomId)))
                // Messages' bubbles: the conversation can float over other apps (Android asks the user once per app).
                // A bubble is the whole conversation, so a thread doesn't get one.
                .setBubbleMetadata(if (threadRoot == null) bubbleMetadata(context, roomId, style) else null)
        }
        builder.ofAccount(context, detail = status ?: str(R.string.thread).takeIf { threadRoot != null })
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        NotificationManagerCompat.from(context).notify(context.accountKey(tag(roomId, threadRoot)), NOTIFICATION_ID, builder.build())
        AccountGroups.posted(context, context.accountKey(tag(roomId, threadRoot)), NOTIFICATION_ID, known = known)
    }

    /** Opens [roomId] in [BubbleActivity]; the bubble's icon is the conversation's avatar. */
    fun bubbleIntent(context: Context, roomId: String): Intent =
        Intent(context, BubbleActivity::class.java)
            .setAction(ACTION_OPEN_CONVERSATION)
            .setData(roomUri(context.accountKey(roomId)))
            .putExtra(EXTRA_ROOM_ID, roomId)
            .putExtra(EXTRA_ACCOUNT_ID, context.accountId())

    private fun bubbleMetadata(context: Context, roomId: String, style: NotificationCompat.MessagingStyle): NotificationCompat.BubbleMetadata {
        val name = style.conversationTitle?.toString()
            ?: style.messages.lastOrNull { it.person != null && it.person?.key != style.user.key }?.person?.name?.toString()
            ?: str(R.string.conversation)
        val target = PendingIntent.getActivity(
            context,
            0,
            bubbleIntent(context, roomId),
            // Bubble intents must be mutable so the system can add its own flags when it expands the bubble.
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        return NotificationCompat.BubbleMetadata.Builder(target, IconCompat.createWithAdaptiveBitmap(conversationIcon(context, roomId, name)))
            .setDesiredHeight(BUBBLE_HEIGHT_DP)
            .setAutoExpandBubble(false)
            .setSuppressNotification(false)
            .build()
    }

    private fun replyAction(context: Context, roomId: String, threadRoot: String?): NotificationCompat.Action {
        val intent = actionIntent(context, NotificationActionReceiver.ACTION_REPLY, roomId, threadRoot)
        // Mutable so the system can attach the RemoteInput text; the intent is explicit.
        val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        return NotificationCompat.Action.Builder(R.drawable.ic_action_reply, str(R.string.reply), pending)
            .addRemoteInput(RemoteInput.Builder(REMOTE_INPUT_REPLY).setLabel(str(R.string.message)).build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .setAllowGeneratedReplies(true)
            .build()
    }

    private fun markReadAction(context: Context, roomId: String, lastEventId: String?, threadRoot: String?): NotificationCompat.Action {
        val intent = actionIntent(context, NotificationActionReceiver.ACTION_MARK_READ, roomId, threadRoot).putExtra(EXTRA_EVENT_ID, lastEventId)
        val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Action.Builder(R.drawable.ic_action_mark_read, str(R.string.mark_as_read), pending)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
    }

    /** As Messages offers for a one-time code; on a locked phone Android asks to unlock it first. */
    private fun copyCodeAction(context: Context, roomId: String, code: String, threadRoot: String?): NotificationCompat.Action {
        val intent = actionIntent(context, NotificationActionReceiver.ACTION_COPY_CODE, roomId, threadRoot).putExtra(EXTRA_CODE, code)
        val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Action.Builder(R.drawable.ic_action_copy, str(R.string.copy_2, code), pending)
            .setShowsUserInterface(false)
            .setAuthenticationRequired(true)
            .build()
    }

    private fun actionIntent(context: Context, action: String, roomId: String, threadRoot: String? = null): Intent =
        Intent(context, NotificationActionReceiver::class.java)
            .setAction(action)
            .setData(roomUri(context.accountKey(roomId), threadRoot))
            .putExtra(EXTRA_ROOM_ID, roomId)
            .putExtra(EXTRA_THREAD_ROOT, threadRoot)
            .putExtra(EXTRA_ACCOUNT_ID, context.accountId())

    /**
     * Pushes (or refreshes and ranks up) [roomId]'s long-lived conversation shortcut when the user sends there, so
     * recent conversations show in the system share sheet; [dmUserId] gives a DM its person like a notification does.
     */
    fun publishConversationShortcut(context: Context, roomId: String, roomName: String, dmUserId: String?, picture: Bitmap? = null) {
        if (!AppLock.rules(context).allowsShortcut(roomId)) return
        remember(context, roomId, picture)
        publishShortcut(context, roomId, roomName, dmUserId?.let { person(context, it, roomName, picture ?: conversationPicture(context, roomId)) })
    }

    private fun remember(context: Context, roomId: String, picture: Bitmap?) {
        if (picture != null) synchronized(conversationPictures) { conversationPictures[context.accountKey(roomId)] = picture }
    }

    private fun conversationPicture(context: Context, roomId: String): Bitmap? =
        synchronized(conversationPictures) { conversationPictures[context.accountKey(roomId)] }

    /**
     * A square for the launcher to mask: the conversation's picture within the part that stays, or its letter.
     * Drawn once per picture and name, then reused: every message's bubble asked for a fresh 216px canvas.
     */
    internal fun conversationIcon(context: Context, roomId: String, name: String): Bitmap {
        val picture = conversationPicture(context, roomId) ?: return avatarBitmap(name, adaptive = true)
        val key = context.accountKey(roomId) + "\u0000" + name
        synchronized(conversationIcons) { conversationIcons[key]?.takeIf { it.first === picture }?.let { return it.second } }
        val size = 216
        val inset = size / 6
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(avatarPalette(name).first.toArgb())
        canvas.drawBitmap(picture, null, Rect(inset, inset, size - inset, size - inset), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        synchronized(conversationIcons) { conversationIcons[key] = picture to bitmap }
        return bitmap
    }

    /**
     * [style] with only its newest [MAX_STYLE_MESSAGES] messages. Without this a conversation nobody has opened
     * re-parcels every unread message on each new one: k messages cost O(k²) bytes through the notification
     * service, on the process a push just woke. The full count rides in the extras for the lock-screen text.
     */
    internal fun capped(style: NotificationCompat.MessagingStyle): NotificationCompat.MessagingStyle {
        if (style.messages.size <= MAX_STYLE_MESSAGES) return style
        return NotificationCompat.MessagingStyle(style.user).also { kept ->
            kept.setConversationTitle(style.conversationTitle)
            kept.setGroupConversation(style.isGroupConversation)
            style.messages.takeLast(MAX_STYLE_MESSAGES).forEach { kept.addMessage(it) }
        }
    }

    /** How many messages from other people [active] stands for, counted before the style was capped. */
    private fun messageCount(active: StatusBarNotification?, style: NotificationCompat.MessagingStyle): Int =
        active?.notification?.extras?.getInt(EXTRA_MESSAGE_COUNT, -1)?.takeIf { it >= 0 }
            ?: style.messages.count { it.person != null && it.person?.key != style.user.key }

    private fun publishShortcut(context: Context, roomId: String, roomName: String, person: Person?) {
        // Pushing a shortcut is an IPC and a 216px icon; in a burst the same one went out per message.
        val key = context.accountKey(roomId)
        val now = System.currentTimeMillis()
        val picture = conversationPicture(context, roomId)
        synchronized(publishedShortcuts) {
            val published = publishedShortcuts[key]
            // No asking the system whether it is still there: that IPC returns every dynamic shortcut, and it
            // ran under this lock on every message of a burst, just to decide to skip. Locking, sign-out and
            // forgetting a conversation clear [publishedShortcuts] themselves, so those still republish at once;
            // one the system trimmed on its own comes back at the republish below, at most
            // [SHORTCUT_REPUBLISH_MS] later.
            if (published != null && published.roomName == roomName && published.personKey == person?.key &&
                published.personName == person?.name?.toString() && now - published.atMillis < SHORTCUT_REPUBLISH_MS &&
                // A picture that came, or another one (the same one loaded again is just republished).
                published.picture === picture
            ) return
            publishedShortcuts[key] = PublishedShortcut(roomName, person?.key, person?.name?.toString(), now, picture)
        }
        val shortcut = ShortcutInfoCompat.Builder(context, key)
            .setShortLabel(roomName)
            .setLongLabel(roomName)
            .setIcon(IconCompat.createWithAdaptiveBitmap(conversationIcon(context, roomId, roomName)))
            .setIntent(conversationIntent(context, roomId))
            .setLongLived(true)
            .setLocusId(LocusIdCompat(key))
            // Conversation shortcut, and a direct-share target (res/xml/shortcuts.xml) for the same room.
            .setCategories(setOf(ShortcutInfo.SHORTCUT_CATEGORY_CONVERSATION, ShareTarget.CATEGORY_SHARE_TARGET))
            .setIsConversation()
            .apply { if (person != null) setPerson(person) }
            .build()
        ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
    }

    /** Someone in the phone's contacts is named as that contact, so that Do Not Disturb lets through whom it should. */
    private fun person(context: Context, userId: String, name: String, picture: Bitmap? = null): Person =
        Person.Builder()
            .setKey(userId)
            .setUri(PhoneContacts.find(context, userId)?.lookupUri?.toString())
            .setName(name)
            .setIcon(IconCompat.createWithBitmap(personIcon(contactPicture(context, userId) ?: picture, name)))
            .build()

    /**
     * [picture] at a person's icon size, or [name]'s letter at that size. The style parcels one icon per
     * message it carries, so a 144px picture went out up to [MAX_STYLE_MESSAGES] times in every post (and
     * Android Auto and Wear read the same notification); the slot it fills is no wider than this.
     */
    internal fun personIcon(picture: Bitmap?, name: String): Bitmap {
        if (picture == null) return avatarBitmap(name, adaptive = false, sizePx = PERSON_ICON_PX)
        if (picture.width <= PERSON_ICON_PX && picture.height <= PERSON_ICON_PX) return picture
        personIcons[picture]?.let { return it }
        val scale = PERSON_ICON_PX.toFloat() / maxOf(picture.width, picture.height)
        val shrunk = Bitmap.createScaledBitmap(picture, (picture.width * scale).toInt().coerceAtLeast(1), (picture.height * scale).toInt().coerceAtLeast(1), true)
        personIcons[picture] = shrunk
        return shrunk
    }

    private fun contactPicture(context: Context, userId: String): Bitmap? =
        BridgedContacts.find(context, userId)?.photo?.let { url ->
            synchronized(contactPictures) { contactPictures[url] }
                ?: runCatching { BridgedContacts.photo(context, url, 128) }.getOrNull()
                    ?.also { synchronized(contactPictures) { contactPictures[url] = it } }
        }

    /**
     * Send's conversation-list avatar as a bitmap: the same palette colour for [name] with its white initial —
     * a circle for people in the notification, a full-bleed square for the launcher-masked shortcut icon.
     */
    internal fun avatarBitmap(name: String, adaptive: Boolean, sizePx: Int = if (adaptive) 216 else 128): Bitmap {
        val cacheKey = "$adaptive\u0000$sizePx\u0000$name"
        synchronized(avatarBitmaps) { avatarBitmaps[cacheKey]?.let { return it } }
        val drawn = drawAvatarBitmap(name, adaptive, sizePx)
        synchronized(avatarBitmaps) { avatarBitmaps[cacheKey] = drawn }
        return drawn
    }

    private fun drawAvatarBitmap(name: String, adaptive: Boolean, size: Int): Bitmap {
        // Adaptive icons keep their content inside the middle 72 of 108 units.
        val glyphBox = if (adaptive) size * 72f / 108f else size.toFloat()
        val (background, foreground) = avatarPalette(name)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background.toArgb() }
        if (adaptive) canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        else canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        val initial = name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: return bitmap
        paint.apply {
            color = foreground.toArgb()
            textSize = glyphBox * 0.45f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val baseline = size / 2f - (paint.descent() + paint.ascent()) / 2f
        canvas.drawText(initial, size / 2f, baseline, paint)
        return bitmap
    }

    private fun activeNotification(
        context: Context,
        tag: String,
        up: Array<StatusBarNotification> = NotificationManagerCompat.from(context).activeNotifications,
    ): StatusBarNotification? =
        up.firstOrNull { it.id == NOTIFICATION_ID && it.tag == context.accountKey(tag) }

    private fun messagingStyle(active: StatusBarNotification): NotificationCompat.MessagingStyle? =
        NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(active.notification)

    private fun lastEventId(active: StatusBarNotification): String? = active.notification.extras.getString(EXTRA_LAST_EVENT_ID)

    /** [roomId] with its account; see [accountKey]. */
    internal fun roomUri(roomId: String, threadRoot: String? = null): Uri = Uri.Builder().scheme("dev.send.matrix").authority("conversation").appendPath(roomId)
        .apply { if (threadRoot != null) appendPath("thread").appendPath(threadRoot) }.build()
}
