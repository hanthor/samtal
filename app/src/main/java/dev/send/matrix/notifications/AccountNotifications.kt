package dev.send.matrix.notifications

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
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

/** With several accounts, names this one in the notification and keeps an account's notifications together. */
internal fun NotificationCompat.Builder.ofAccount(context: Context, detail: String? = null): NotificationCompat.Builder {
    val label = context.accountLabel()
    if (label != null) setGroup(groupKey(context)).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
    return setSubText(listOfNotNull(detail, label).joinToString(" · ").ifEmpty { null })
}

private fun groupKey(context: Context) = "account-${context.accountId()}"

/**
 * Android puts the notifications of a group together only under one that stands for them all: posted with the first,
 * gone with the last.
 */
internal object AccountGroups {
    /** After a notification of this context's account was posted. */
    fun posted(context: Context) {
        val label = context.accountLabel() ?: return
        // What was posted may be in another channel.
        MessageNotifier.ensureChannel(context)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val summary = NotificationCompat.Builder(context, MessageNotifier.CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_message)
            .setSubText(label)
            .setGroup(groupKey(context))
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(context.accountId(), SUMMARY_ID, summary)
    }

    /** After the notifications [tags] were taken away; they may still be listed for a moment. */
    fun cancelled(context: Context, tags: List<String>, id: Int) {
        val manager = NotificationManagerCompat.from(context)
        val account = context.accountId()
        val rest = manager.activeNotifications.any {
            it.id != SUMMARY_ID && it.notification.group == groupKey(context) && !(it.tag in tags && it.id == id) && it.tag != null && splitAccountKey(it.tag).first == account
        }
        if (!rest) manager.cancel(account, SUMMARY_ID)
    }

    fun clear(context: Context) = NotificationManagerCompat.from(context).cancel(context.accountId(), SUMMARY_ID)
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
