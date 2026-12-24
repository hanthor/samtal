package dev.send.matrix.notifications

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.send.matrix.R
import dev.send.matrix.str

internal fun notificationsAllowed(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

internal fun distributorLabel(context: Context, packageName: String): String = try {
    val packageManager = context.packageManager
    if (GooglePush.isOwn(context, packageName)) str(R.string.google_play_services)
    else packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
} catch (_: PackageManager.NameNotFoundException) {
    packageName
}

/** One line for the account card's Notifications row. */
internal fun notificationSummary(context: Context, allowed: Boolean, status: PushStatus): String = when {
    !allowed -> str(R.string.off)
    status.pushActive && status.distributor != null -> str(R.string.push_via, distributorLabel(context, status.distributor))
    status.distributor != null && status.error == null -> str(R.string.connecting_to, distributorLabel(context, status.distributor))
    else -> str(R.string.background_sync_every_15_minutes)
}

private const val PERMISSION_PROMPTED = "permission_prompted"

/** Whether Send already explained notifications and asked for the permission once. */
internal fun notificationPermissionPrompted(context: Context): Boolean =
    NotificationRouter.prefs(context).getBoolean(PERMISSION_PROMPTED, false)

internal fun markNotificationPermissionPrompted(context: Context) {
    NotificationRouter.prefs(context).edit().putBoolean(PERMISSION_PROMPTED, true).apply()
}

/**
 * Notifications status from the account card: whether Android lets Send notify, how messages arrive (UnifiedPush
 * distributor or background sync), and the choice between installed distributors.
 */
@Composable
internal fun NotificationsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    // Re-read on resume: the user may come back from system settings or install a distributor.
    val allowed = remember(lifecycleState) { notificationsAllowed(context) }
    val fullScreenCalls = remember(lifecycleState) { IncomingCalls.canRingFullScreen(context) }
    val distributors = remember(lifecycleState) { PushRegistration.distributors(context) }
    LaunchedEffect(lifecycleState) { PushRegistration.refreshStatus(context) }
    val status by PushRegistration.status.collectAsState()
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        PushRegistration.refreshStatus(context)
    }
    val delivery = when {
        status.pushActive && status.distributor != null ->
            str(R.string.new_messages_arrive_instantly_through, distributorLabel(context, status.distributor!!))
        status.distributor != null && status.error == null ->
            str(R.string.connecting_to_until_push_is_set_up, distributorLabel(context, status.distributor!!))
        status.error != null -> str(R.string.push_isnt_working_samtal_checks_for_new, status.error.orEmpty())
        else -> str(R.string.samtal_checks_for_new_messages_about_every)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Notifications, contentDescription = null) },
        title = { Text(str(R.string.notifications)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!allowed) {
                    Text(str(R.string.notifications_are_off_for_samtal), color = MaterialTheme.colorScheme.error)
                    TextButton(
                        onClick = {
                            val activity = context as? android.app.Activity
                            if (activity != null && (!notificationPermissionPrompted(context) || activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
                                markNotificationPermissionPrompted(context)
                                requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                context.startActivity(
                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                )
                            }
                        },
                    ) { Text(str(R.string.turn_on_notifications)) }
                }
                Text(delivery, style = MaterialTheme.typography.bodyMedium)
                if (allowed) {
                    // Android's per-app page: the Messages / Calls channels' sounds, pop-up and lock-screen settings.
                    TextButton(
                        onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                            )
                        },
                    ) { Text(str(R.string.sounds_pop_ups_and_lock_screen)) }
                }
                if (allowed && !fullScreenCalls) {
                    // Android 14+ special access: without it a ring is only a heads-up notification.
                    Text(
                        str(R.string.incoming_calls_cant_take_over_the_screen),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(
                        onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}")),
                            )
                        },
                    ) { Text(str(R.string.allow_full_screen_calls)) }
                }
                AccountNotificationSwitches()
                Text(str(R.string.deliver_new_messages_with), style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup()) {
                    distributors.forEach { packageName ->
                        DeliveryOption(
                            label = distributorLabel(context, packageName),
                            selected = status.distributor == packageName,
                            onSelect = { PushRegistration.useDistributor(context, packageName) },
                        )
                    }
                    DeliveryOption(
                        label = str(R.string.background_sync_only),
                        selected = status.distributor == null || status.distributor !in distributors,
                        onSelect = { PushRegistration.useBackgroundSync(context) },
                    )
                }
                val google = distributors.any { GooglePush.isOwn(context, it) }
                if (google || distributors.isEmpty()) {
                    Text(
                        if (google) str(R.string.google_learns_when_this_phone_gets_a)
                        else str(R.string.for_instant_notifications_install_a_unifiedpush_distributor),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(str(R.string.done)) } },
    )
}

@Composable
private fun DeliveryOption(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .selectable(selected = selected, onClick = { if (!selected) onSelect() }, role = Role.RadioButton)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, modifier = Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
    }
}
