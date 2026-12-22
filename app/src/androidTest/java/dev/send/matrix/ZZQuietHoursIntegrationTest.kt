package dev.send.matrix

import android.app.Notification
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.core.app.NotificationManagerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dev.send.matrix.notifications.MessageNotifier
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Bob writes during Alice's quiet hours: his message arrives and shows silently, and alerts once he is let through. */
@RunWith(AndroidJUnit4::class)
class ZZQuietHoursIntegrationTest {
    @get:Rule val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = MatrixRepository.get(context)
    private val bob by lazy { BobClient(context, "matrix-quiet-bob") }

    @After
    fun cleanUp() {
        QuietHoursStore.get(context).clear()
        bob.close()
    }

    @Test
    fun messagesShowSilentlyExceptFromThoseLetThrough() {
        composeRule.signInAsAliceIfNeeded()
        waitForUi("Alice's session", 60_000) { repository.account.value != null }
        val stamp = System.currentTimeMillis()
        val quietRoom = runBlocking { repository.createEncryptedGroup("Quiet $stamp", listOf(BOB)) }
        val loudRoom = runBlocking { repository.createEncryptedGroup("Loud $stamp", listOf(BOB)) }
        bob.start(quietRoom, loudRoom)
        waitForUi("both conversations", 60_000) { listOf("Quiet $stamp", "Loud $stamp").all { composeRule.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() } }

        // Around the clock, so that the test can run at any time.
        QuietHoursStore.get(context).set(checkNotNull(repository.ownUserId()), QuietHours(enabled = true, startMinute = 0, endMinute = 0, allowedRooms = setOf(loudRoom)))
        bob.sends(quietRoom, "Psst $stamp")
        bob.sends(loudRoom, "Hey $stamp")
        waitForUi("both notifications", 60_000) { notification(quietRoom) != null && notification(loudRoom) != null }
        assertEquals(listOf(true, false), listOf(quietRoom, loudRoom).map { notification(it)?.groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY })
    }

    private fun notification(roomId: String): Notification? =
        NotificationManagerCompat.from(context).activeNotifications.firstOrNull { it.id == MessageNotifier.NOTIFICATION_ID && it.tag == roomId }?.notification

    private fun waitForUi(what: String, timeoutMillis: Long, condition: () -> Boolean) {
        try {
            composeRule.waitUntil(timeoutMillis = timeoutMillis, condition = condition)
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Timed out waiting for $what", timeout)
        }
    }
}
