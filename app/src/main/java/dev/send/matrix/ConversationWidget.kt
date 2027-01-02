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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** What the widget's rows are worked out from, held until the debounce lets them through. */
private class WidgetInputs(val rooms: List<MatrixRoom>, val blocked: Set<String>, val trashed: Set<String>, val chats: Map<String, ChatSettings>?)

/** A conversation as the widget shows it. */
internal data class WidgetConversation(val roomId: String, val name: String, val snippet: String, val timestampMillis: Long?, val unread: Int, val pinned: Boolean = false, /** Null: the account the widget shows. */ val accountId: String? = null)

/** The newest conversations of the main list, as the widget shows them. */
internal fun widgetConversations(rooms: List<MatrixRoom>, blockedUserIds: Set<String>, trashedRoomIds: Set<String>): List<WidgetConversation> =
    inboxConversations(rooms, blockedUserIds, trashedRoomIds).take(MAX_WIDGET_ROWS).map {
        WidgetConversation(it.id, it.name, it.lastMessage.orEmpty(), it.lastTimestampMillis, if (it.unreadCount == 0 && it.markedUnread) 1 else it.unreadCount, it.pinned)
    }

/** The newest of every account's rows, by account; pinned ones first and each room once, as in the list. */
internal fun mergeWidgetRows(accounts: Map<String, List<WidgetConversation>>, sendAs: Map<String, String> = emptyMap()): List<WidgetConversation> = accounts.flatMap { (id, rows) ->
    // Each account's rows keep their order: one that came back from a snooze stands above newer messages.
    rows.groupBy { it.pinned }.values.flatMap { group ->
        var newest = 0L
        group.asReversed().map { row -> newest = maxOf(newest, row.timestampMillis ?: 0L); newest to row.copy(accountId = id) }.asReversed()
    }
}.sortedWith(compareByDescending<Pair<Long, WidgetConversation>> { it.second.pinned }.thenByDescending { it.first }).map { it.second }.groupBy { it.roomId }.values.map { same ->
    // As [oneRowPerRoom]: read in one account is read.
    val shown = same.firstOrNull { it.accountId == sendAs[it.roomId] } ?: same.minBy { it.accountId != FIRST_ACCOUNT }
    same.first().copy(accountId = shown.accountId, name = shown.name, unread = same.minOf { it.unread })
}.take(MAX_WIDGET_ROWS)

internal fun widgetJson(rows: List<WidgetConversation>): String = JSONArray().also { array ->
    rows.forEach { array.put(JSONObject().put("room", it.roomId).put("name", it.name).put("snippet", it.snippet).put("at", it.timestampMillis ?: 0L).put("unread", it.unread).put("pinned", it.pinned)) }
}.toString()

internal fun parseWidget(json: String?): List<WidgetConversation> = runCatching {
    val array = JSONArray(json ?: return emptyList())
    List(array.length()) { index ->
        array.getJSONObject(index).run { WidgetConversation(getString("room"), getString("name"), getString("snippet"), getLong("at").takeIf { it > 0 }, getInt("unread"), optBoolean("pinned")) }
    }
}.getOrDefault(emptyList())

private const val MAX_WIDGET_ROWS = 12

/**
 * One account's widget rows, kept while what they were worked out from is the very same object. The
 * all-accounts widget used to work out (and seal and keep) every account's rows whenever any one account
 * changed: with five accounts of thousands of conversations, one account's new message re-sorted and
 * re-sealed the other four accounts' lists too, on every debounced publish. Inputs are the accounts' own
 * state flows' values, which are replaced rather than changed in place, so identity says "nothing moved".
 * The lock rules are not an input: following starts anew when they change, with a cache of its own.
 */
internal class WidgetAccountCache {
    private class Entry(val inputs: List<Any?>, val rows: List<WidgetConversation>)

    private val byAccount = mutableMapOf<String, Entry>()

    fun rows(accountId: String, vararg inputs: Any?, compute: () -> List<WidgetConversation>): List<WidgetConversation> {
        val kept = byAccount[accountId]
        if (kept != null && kept.inputs.size == inputs.size && kept.inputs.zip(inputs).all { (before, now) -> before === now }) {
            return kept.rows
        }
        return compute().also { byAccount[accountId] = Entry(inputs.toList(), it) }
    }
}

/**
 * Messages' home screen widget: the newest conversations, and a button to start one. It follows the conversation
 * list whenever Send runs, also in the background; for the time between, the last rows are kept encrypted with the
 * session ([MatrixRepository.saveSealed]) and go with it on sign-out.
 */
class ConversationWidget : AppWidgetProvider() {
    // A widget put on the home screen while Send runs: following starts then, not before there is one.
    override fun onEnabled(context: Context) = follow(context)

    // The last widget gone: nothing left to keep up, so following stops instead of running for the process.
    override fun onDisabled(context: Context) = stopFollowing()

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        follow(context)
        val pending = goAsync()
        scope.launch {
            try {
                val ids = shownAccounts(context)
                manager.updateAppWidget(appWidgetIds, widgetViews(context, currentRows(context, ids), AppLock.get(context).rules.value.appLock))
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
        private val following = AtomicBoolean(false)
        @Volatile private var followJob: Job? = null

        /** One account, or all of them while the list shows them all. */
        private fun shownAccounts(context: Context): List<String> = AccountRegistry.get(context).run {
            if (unified.value && state.value.several) state.value.accounts.map { it.id } else listOf(state.value.activeId)
        }

        /** An account's rows as they are now, or were when it was last open; without what is locked by now. */
        private fun currentRows(repository: MatrixRepository): List<WidgetConversation> {
            val rules = AppLock.rules(repository.accountContext)
            if (repository.joinedRooms.value.isEmpty()) return widgetRows(rules, parseWidget(repository.loadSealed(SNAPSHOT)))
            return widgetRows(rules, repository.joinedRooms.value, repository.ignoredUsers.value, repository.trashed.value.keys, repository.chatSettings.value)
                .also { repository.saveSealed(SNAPSHOT, widgetJson(it)) }
        }

        private fun currentRows(context: Context, ids: List<String>): List<WidgetConversation> =
            ids.singleOrNull()?.let { currentRows(MatrixRepository.forAccount(context, it)) }
                ?: mergeWidgetRows(ids.associateWith { currentRows(MatrixRepository.forAccount(context, it)) }, SendSettings.get(context).sendAs.value)

        /** Every account in one widget. Each one's rows are kept with its own session, and go with it. */
        @OptIn(FlowPreview::class)
        private suspend fun followAll(context: Context, ids: List<String>) {
            val repositories = ids.map { MatrixRepository.forAccount(context, it) }
            // The rows last drawn: a change below the widget's twelve, or in an account whose rows they push
            // out, redraws nothing. The one-account path gets this from distinctUntilChanged; here the merged
            // rows are the thing to compare, before the RemoteViews and the update IPC are paid for.
            var drawn: List<WidgetConversation>? = null
            // Only the account that changed is worked out (and sealed) anew; see [WidgetAccountCache].
            val cache = WidgetAccountCache()
            fun rowsOf(repository: MatrixRepository): List<WidgetConversation> = cache.rows(
                repository.accountId,
                repository.joinedRooms.value, repository.ignoredUsers.value, repository.trashed.value, repository.chatSettings.value,
            ) { currentRows(repository) }
            combine(repositories.map { repository -> combine(repository.joinedRooms, repository.ignoredUsers, repository.trashed, repository.chatSettings) { _, _, _, _ -> } }) { }
                .debounce(1_000).collect {
                    try {
                        val rows = mergeWidgetRows(repositories.associate { it.accountId to rowsOf(it) }, SendSettings.get(context).sendAs.value)
                        if (rows == drawn) return@collect
                        val manager = AppWidgetManager.getInstance(context) ?: return@collect
                        if (manager.getAppWidgetIds(ComponentName(context, ConversationWidget::class.java)).isEmpty()) return@collect
                        draw(context, rows)
                        drawn = rows
                    } catch (error: Exception) {
                        android.util.Log.w("SendWidget", "The widget could not be updated", error)
                    }
                }
        }

        /**
         * Keeps the widgets on the home screen up to date while the process lives. With no widget there is
         * nothing to keep up, and no account's conversations are followed for one: [onEnabled] and [onUpdate]
         * ask again when a widget appears.
         */
        fun follow(context: Context) {
            // Asked at every process start: a widget host that won't answer must not take startup with it.
            val hasWidget = runCatching {
                AppWidgetManager.getInstance(context)
                    ?.getAppWidgetIds(ComponentName(context, ConversationWidget::class.java))?.isNotEmpty() == true
            }.onFailure { android.util.Log.w("SendWidget", "Whether there is a widget could not be told", it) }
                .getOrDefault(false)
            if (!hasWidget) return
            if (!following.compareAndSet(false, true)) return
            val app = context.applicationContext
            val job = scope.launch {
                val self = currentCoroutineContext()[Job]
                try {
                    var first = true
                    val registry = AccountRegistry.get(app)
                    val lock = AppLock.get(app)
                    combine(registry.state, registry.unified, lock.rules) { _, _, rules -> Triple(shownAccounts(app), rules.appLock, rules.lockedRooms) }.distinctUntilChanged().collectLatest { (ids, locked, _) ->
                        // Another account's conversations, and locked ones, go at once, also before this one's are loaded. A
                        // process that just started may not know its conversations yet: their last picture stays until it does.
                        if (!first || locked) runCatching { draw(app, currentRows(app, ids)) }
                        first = false
                        ids.singleOrNull()?.let { followAccount(AccountContext(app, it)) } ?: followAll(app, ids)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    android.util.Log.w("SendWidget", "Following the conversations for the widget stopped", error)
                } finally {
                    // However it ended, a later widget (or update) may start following again; only this
                    // job's own ending clears the flag, not one that replaced it meanwhile.
                    synchronized(following) {
                        if (followJob === self) {
                            followJob = null
                            following.set(false)
                        }
                    }
                }
            }
            synchronized(following) {
                when {
                    job.isCompleted -> following.set(false)
                    // The last widget went while this was starting: don't leave it following nothing.
                    !following.get() -> job.cancel()
                    else -> followJob = job
                }
            }
        }

        /** The last widget was removed: stop following until one appears again. */
        fun stopFollowing() {
            val job = synchronized(following) {
                following.set(false)
                followJob.also { followJob = null }
            }
            job?.cancel()
        }

        @OptIn(FlowPreview::class)
        private suspend fun followAccount(context: AccountContext) {
            val repository = MatrixRepository.get(context)
            var signedIn = false
            combine(repository.account, repository.joinedRooms, repository.ignoredUsers, repository.trashed, repository.chatSettings) { account, rooms, blocked, trashed, chats ->
                // A snooze that ends changes the settings too ([SnoozeReturns]).
                if (account == null) null else WidgetInputs(rooms, blocked, trashed.keys, chats)
                // Rows are worked out after the debounce, not on every publish a sync burst brings.
            }.debounce(1_000).map { inputs -> inputs?.let { widgetRows(AppLock.rules(context), it.rooms, it.blocked, it.trashed, it.chats) } }
                .distinctUntilChanged().collect { rows ->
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

        private fun publish(context: Context, rows: List<WidgetConversation>) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, ConversationWidget::class.java))
            if (ids.isEmpty()) return
            if (rows.isNotEmpty()) MatrixRepository.get(context).saveSealed(SNAPSHOT, widgetJson(rows))
            draw(context, rows)
        }

        private fun draw(context: Context, rows: List<WidgetConversation>) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, ConversationWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, widgetViews(context, rows, AppLock.get(context).rules.value.appLock))
        }
    }
}

/**
 * What the widget shows of one account, whether it shows that one or all of them. It can't ask who is looking: nothing
 * while the app lock is on, and never a locked conversation. [rules] are the account's ([AppLock.rules]).
 */
internal fun widgetRows(rules: NotificationRules, rooms: List<MatrixRoom>, blocked: Set<String>, trashed: Set<String>, chats: Map<String, ChatSettings>? = null): List<WidgetConversation> =
    if (rules.appLock) emptyList() else widgetConversations(withSnoozes(unlockedConversations(rooms, rules.lockedRooms), chats.orEmpty()), blocked, trashed)

/** The same for [rows] kept from an earlier time, when other conversations were locked. */
internal fun widgetRows(rules: NotificationRules, rows: List<WidgetConversation>): List<WidgetConversation> =
    if (rules.appLock) emptyList() else rows.filterNot { it.roomId in rules.lockedRooms }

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
    rows.forEach { items.addItem(accountKey(it.accountId ?: FIRST_ACCOUNT, it.roomId).hashCode().toLong(), widgetRow(context, it)) }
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
        setContentDescription(R.id.widget_badge, str(R.string.unread, conversation.unread))
        setOnClickFillInIntent(R.id.widget_row, Intent().putExtra(MessageNotifier.EXTRA_ROOM_ID, conversation.roomId).putExtra(MessageNotifier.EXTRA_ACCOUNT_ID, conversation.accountId ?: context.accountId()))
    }
}

/** A time that stays right while the widget isn't redrawn: no "5 min". */
private fun widgetTime(context: Context, millis: Long): String = DateUtils.formatDateTime(
    context, millis,
    if (DateUtils.isToday(millis)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR,
)
