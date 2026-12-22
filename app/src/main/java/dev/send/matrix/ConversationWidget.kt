package dev.send.matrix

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.text.format.DateUtils
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectIndexed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** A conversation as the widget shows it. */
internal data class WidgetConversation(val roomId: String, val name: String, val snippet: String, val timestampMillis: Long?, val unread: Int)

/** The newest conversations of the main list, as the widget shows them. */
internal fun widgetConversations(rooms: List<MatrixRoom>, blockedUserIds: Set<String>, trashedRoomIds: Set<String>): List<WidgetConversation> =
    inboxConversations(rooms, blockedUserIds, trashedRoomIds).take(MAX_WIDGET_ROWS).map {
        WidgetConversation(it.id, it.name, it.lastMessage.orEmpty(), it.lastTimestampMillis, if (it.unreadCount == 0 && it.markedUnread) 1 else it.unreadCount)
    }

internal fun widgetJson(rows: List<WidgetConversation>): String = JSONArray().also { array ->
    rows.forEach { array.put(JSONObject().put("room", it.roomId).put("name", it.name).put("snippet", it.snippet).put("at", it.timestampMillis ?: 0L).put("unread", it.unread)) }
}.toString()

internal fun parseWidget(json: String?): List<WidgetConversation> = runCatching {
    val array = JSONArray(json ?: return emptyList())
    List(array.length()) { index ->
        array.getJSONObject(index).run { WidgetConversation(getString("room"), getString("name"), getString("snippet"), getLong("at").takeIf { it > 0 }, getInt("unread")) }
    }
}.getOrDefault(emptyList())

private const val MAX_WIDGET_ROWS = 12

/**
 * Messages' home screen widget: the newest conversations, and a button to start one. It follows the conversation
 * list whenever Send runs, also in the background; for the time between, the last rows are kept encrypted with the
 * session ([MatrixRepository.saveSealed]) and go with it on sign-out.
 */
class ConversationWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        scope.launch {
            try {
                val repository = MatrixRepository.get(context)
                val rules = AppLock.get(context).rules.value
                val rows = if (rules.appLock) emptyList()
                else if (repository.joinedRooms.value.isEmpty()) parseWidget(repository.loadSealed(SNAPSHOT)).filterNot { it.roomId in rules.lockedRooms }
                else widgetRows(rules, repository.joinedRooms.value, repository.ignoredUsers.value, repository.trashed.value.keys)
                    .also { repository.saveSealed(SNAPSHOT, widgetJson(it)) }
                manager.updateAppWidget(appWidgetIds, widgetViews(context, rows, rules.appLock))
            } catch (error: Exception) {
                android.util.Log.w("SendWidget", "The widget could not be drawn", error)
            } finally {
                pending.finish()
            }
        }
    }

    internal companion object {
        private const val SNAPSHOT = "widget"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** Keeps the widgets on the home screen up to date while the process lives. */
        @OptIn(FlowPreview::class)
        fun follow(context: Context) {
            val repository = MatrixRepository.get(context)
            scope.launch {
                var signedIn = false
                val rules = AppLock.get(context).rules
                // The widget can't ask who is looking, so with the app lock on it shows nothing, at once.
                launch {
                    rules.map { it.appLock to it.lockedRooms }.distinctUntilChanged().collectIndexed { index, (locked, _) ->
                        // A cold process may not know its conversations yet; their last picture stays until it does.
                        if (locked || index > 0) publish(context, widgetRows(rules.value, repository.joinedRooms.value, repository.ignoredUsers.value, repository.trashed.value.keys))
                    }
                }
                combine(repository.account, repository.joinedRooms, repository.ignoredUsers, repository.trashed, rules) { account, rooms, blocked, trashed, now ->
                    if (account == null || now.appLock) null else widgetRows(now, rooms, blocked, trashed.keys)
                }.distinctUntilChanged().debounce(1_000).collect { rows ->
                    try {
                        when {
                            // Before the session is restored the last rows stay.
                            rows == null && !signedIn -> Unit
                            rows == null -> { signedIn = false; publish(context, emptyList()) }
                            else -> {
                                signedIn = true
                                // An empty list may only not be loaded yet.
                                if (rows.isNotEmpty()) publish(context, rows)
                            }
                        }
                    } catch (error: Exception) {
                        android.util.Log.w("SendWidget", "The widget could not be updated", error)
                    }
                }
            }
        }

        private fun publish(context: Context, rows: List<WidgetConversation>) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, ConversationWidget::class.java))
            if (ids.isEmpty()) return
            val rules = AppLock.get(context).rules.value
            val locked = rules.appLock
            if (rows.isNotEmpty() || locked || rules.lockedRooms.isNotEmpty()) MatrixRepository.get(context).saveSealed(SNAPSHOT, widgetJson(rows))
            manager.updateAppWidget(ids, widgetViews(context, rows, locked))
        }
    }
}

/** The widget can't ask who is looking: nothing while the app lock is on, and never a locked conversation. */
internal fun widgetRows(rules: NotificationRules, rooms: List<MatrixRoom>, blocked: Set<String>, trashed: Set<String>): List<WidgetConversation> =
    if (rules.appLock) emptyList() else widgetConversations(rooms.filterNot { it.id in rules.lockedRooms }, blocked, trashed)

internal fun widgetViews(context: Context, rows: List<WidgetConversation>, locked: Boolean = false): RemoteViews {
    val open = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val newChat = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_NEW_CHAT).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    // Each row adds its room; that needs a mutable intent, which names Send's own activity.
    val row = PendingIntent.getActivity(
        context, 1, Intent(context, MainActivity::class.java).setAction(MessageNotifier.ACTION_OPEN_CONVERSATION).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )
    val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
    rows.forEach { items.addItem(it.roomId.hashCode().toLong(), widgetRow(context, it)) }
    return RemoteViews(context.packageName, R.layout.widget_conversations).apply {
        setOnClickPendingIntent(R.id.widget_title, open)
        setOnClickPendingIntent(R.id.widget_empty, open)
        setOnClickPendingIntent(R.id.widget_new_chat, newChat)
        setPendingIntentTemplate(R.id.widget_list, row)
        setRemoteAdapter(R.id.widget_list, items.build())
        setEmptyView(R.id.widget_list, R.id.widget_empty)
        setTextViewText(R.id.widget_empty, context.getString(if (locked) R.string.widget_locked else R.string.widget_empty))
    }
}

internal fun widgetRow(context: Context, conversation: WidgetConversation): RemoteViews {
    val unread = conversation.unread > 0
    // One of two texts shows: RemoteViews can't change a text's weight.
    fun RemoteViews.text(plain: Int, bold: Int, value: CharSequence) {
        setTextViewText(if (unread) bold else plain, value)
        setViewVisibility(bold, if (unread) View.VISIBLE else View.GONE)
        setViewVisibility(plain, if (unread) View.GONE else View.VISIBLE)
    }
    return RemoteViews(context.packageName, R.layout.widget_conversation_row).apply {
        setTextViewText(R.id.widget_avatar, conversation.name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "#")
        setColorStateList(R.id.widget_avatar, "setBackgroundTintList", ColorStateList.valueOf(avatarPalette(conversation.name).first.toArgb()))
        text(R.id.widget_name, R.id.widget_name_unread, conversation.name)
        text(R.id.widget_snippet, R.id.widget_snippet_unread, conversation.snippet)
        setTextViewText(R.id.widget_time, conversation.timestampMillis?.let { widgetTime(context, it) }.orEmpty())
        setViewVisibility(R.id.widget_badge, if (unread) View.VISIBLE else View.GONE)
        setTextViewText(R.id.widget_badge, if (conversation.unread > 99) "99+" else conversation.unread.toString())
        setContentDescription(R.id.widget_badge, "${conversation.unread} unread")
        setOnClickFillInIntent(R.id.widget_row, Intent().putExtra(MessageNotifier.EXTRA_ROOM_ID, conversation.roomId))
    }
}

/** A time that stays right while the widget isn't redrawn: no "5 min". */
private fun widgetTime(context: Context, millis: Long): String = DateUtils.formatDateTime(
    context, millis,
    if (DateUtils.isToday(millis)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR,
)
