package dev.send.matrix.notifications

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.notification.StatusBarNotification
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.send.matrix.AccountRegistry
import dev.send.matrix.AccountsState
import dev.send.matrix.MainActivity
import dev.send.matrix.R
import dev.send.matrix.RowSwitch
import dev.send.matrix.accountId
import dev.send.matrix.rememberHaptics
import dev.send.matrix.splitAccountKey
import dev.send.matrix.str

private const val SUMMARY_ID = 22

/**
 * What tells an account from the others: its server, as one person's accounts tend to share a name. Where [others] has
 * one on the same server, its Matrix ID; [name] only while the ID isn't known.
 */
internal fun accountTag(userId: String?, others: List<String?>, name: String): String {
    val server = userId?.substringAfter(':', "")?.takeIf { it.isNotEmpty() } ?: return userId ?: name
    return if (others.none { it?.substringAfter(':', "") == server }) server else userId
}

/** [accountTag] of [accountId], for a notification. Null with only one account. */
internal fun accountLabel(state: AccountsState, accountId: String): String? {
    if (!state.several) return null
    val account = state.accounts.firstOrNull { it.id == accountId } ?: return null
    val others = state.accounts.filter { it.id != accountId }.map { it.userId }
    return accountTag(account.userId, others, account.name.orEmpty()).takeIf { it.isNotBlank() }
}

/** See [accountLabel]; for the account of this context. */
internal fun Context.accountLabel(): String? = accountLabel(AccountRegistry.get(this).state.value, accountId())

/** Whether the account of this context may notify and ring. */
internal fun Context.accountNotifies(): Boolean = AccountRegistry.get(this).account(accountId())?.notifies != false

/** Keeps an account's notifications together. They don't say which account they are of; [detail] is what they add. */
internal fun NotificationCompat.Builder.ofAccount(context: Context, detail: String? = null): NotificationCompat.Builder {
    setGroup(groupKey(context)).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
    return setSubText(detail)
}

private fun groupKey(context: Context) = "account-${context.accountId()}"

/** The room a group's summary opens; absent when it opens the conversation list. */
private const val EXTRA_SUMMARY_ROOM = "dev.send.matrix.extra.SUMMARY_ROOM"

/** A notification of a group, by what Android knows it by. */
private data class Child(val tag: String, val id: Int)

/**
 * Android puts the notifications of a group together only under one that stands for them all. With several accounts it
 * is posted with the first notification, else with the second, and it goes with the last. Tapping it opens the room
 * they are all from, or the conversation list when they are from several.
 */
internal object AccountGroups {
    /**
     * After the notification [tag] with [id] of this context's account was posted. [known] is the shade as the
     * caller already fetched it for this event: asking the system again parcels every notification up, each
     * with its messages and their pictures, and this ran twice more per message on top of the caller's fetch.
     * The summary is as it was in [known], as posting a child does not change it.
     */
    fun posted(context: Context, tag: String, id: Int, known: Array<StatusBarNotification>? = null) {
        val up = known ?: NotificationManagerCompat.from(context).activeNotifications
        // It may not be listed yet.
        val children = (children(context, up) + Child(tag, id)).distinct()
        if (children.size > 1 || context.accountLabel() != null) summarize(context, children, summary(context, up))
    }

    /** After the notifications [tags] were taken away; they may still be listed for a moment. [known] as [posted]. */
    fun cancelled(context: Context, tags: List<String>, id: Int, known: Array<StatusBarNotification>? = null) {
        val up = known ?: NotificationManagerCompat.from(context).activeNotifications
        val rest = children(context, up).filterNot { it.tag in tags && it.id == id }
        // Taking the summary away takes what is left under it, so it stays while anything is.
        if (rest.isEmpty()) clear(context) else summary(context, up)?.let { summarize(context, rest, it) }
    }

    fun clear(context: Context) = NotificationManagerCompat.from(context).cancel(context.accountId(), SUMMARY_ID)

    private fun children(context: Context, up: Array<StatusBarNotification>): List<Child> = up.mapNotNull {
        val tag = it.tag ?: return@mapNotNull null
        if (it.id == SUMMARY_ID || it.notification.group != groupKey(context) || splitAccountKey(tag).first != context.accountId()) null else Child(tag, it.id)
    }

    private fun summary(context: Context, up: Array<StatusBarNotification>) =
        up.firstOrNull { it.id == SUMMARY_ID && it.tag == context.accountId() }?.notification

    private fun summarize(context: Context, children: List<Child>, up: Notification?) {
        // What was posted may be in another channel.
        MessageNotifier.ensureChannel(context)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        // Invitations are of no conversation yet.
        val room = children.map { if (it.id == MessageNotifier.NOTIFICATION_ID) splitAccountKey(it.tag).second.substringBefore(" thread ") else null }.distinct().singleOrNull()
        // Android limits how often an app may post, so only a summary that would differ is posted again.
        if (up != null && up.extras.getString(EXTRA_SUMMARY_ROOM) == room) return
        val open = if (room != null) MessageNotifier.conversationIntent(context, room) else MainActivity.chatsIntent(context)
        val summary = NotificationCompat.Builder(context, MessageNotifier.CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_message)
            .setColor(MessageNotifier.ACCENT)
            .setGroup(groupKey(context))
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .addExtras(Bundle().apply { putString(EXTRA_SUMMARY_ROOM, room) })
            .build()
        NotificationManagerCompat.from(context).notify(context.accountId(), SUMMARY_ID, summary)
    }
}

/** Which accounts notify and ring at all; nothing with only one, where Android's own switch does it. */
@Composable
internal fun AccountNotificationSwitches() {
    val registry = AccountRegistry.get(LocalContext.current)
    val state by registry.state.collectAsState()
    if (!state.several) return
    val haptics = rememberHaptics()
    Column {
        Text(str(R.string.notify_for), style = MaterialTheme.typography.titleSmall)
        state.accounts.forEach { account ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(account.notifies, role = Role.Switch) {
                    haptics.toggle(it)
                    registry.setNotifies(account.id, it)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp, top = 4.dp, bottom = 4.dp)) {
                    val userId = account.userId.orEmpty()
                    Text(account.name?.takeIf(String::isNotBlank) ?: userId.removePrefix("@").substringBefore(':'), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(userId, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                RowSwitch(account.notifies)
            }
        }
    }
}
