package dev.send.matrix

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationActionReceiver
import dev.send.matrix.notifications.ParsedNotification
import dev.send.matrix.notifications.notificationText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.MessageLikeEventContent
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.TextMessageContent
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class NotificationsTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val room = "!a:example.org"

    private fun request(direct: Boolean, roomId: String = room) = ParsedNotification.Request(roomId, "@maya:example.org", "Maya", "Camping", direct)
    private fun shown(roomId: String = room): Notification? = manager.activeNotifications.singleOrNull { it.id == MessageNotifier.REQUEST_ID && it.tag == roomId }?.notification
    private fun Notification.says(key: String) = extras.getCharSequence(key)?.toString()

    @Test
    fun whatNotifiesAndWhatItSays() {
        assertEquals("Hello", notificationText(MessageLikeEventContent.RoomMessage(MessageType.Text(TextMessageContent("Hello", null)), null)))
        assertEquals("Sticker", notificationText(MessageLikeEventContent.Sticker))
        assertEquals("Poll: Where shall we eat?", notificationText(MessageLikeEventContent.Poll("Where shall we eat?")))
        assertEquals("Call that Samtal can't answer", notificationText(MessageLikeEventContent.CallInvite))
        assertNull("Hanging up isn't news", notificationText(MessageLikeEventContent.CallHangup))
    }

    @Test
    fun aRequestNamesWhoAsksAndCanBeAnswered() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        MessageNotifier.showRequest(context, request(direct = true))
        val chat = checkNotNull(shown())
        assertEquals("Maya", chat.says(Notification.EXTRA_TITLE))
        assertEquals("Wants to chat with you", chat.says(Notification.EXTRA_TEXT))
        assertEquals("Anyone can take any name", "@maya:example.org", chat.says(Notification.EXTRA_SUB_TEXT))
        assertEquals(MainActivity.ACTION_OPEN_REQUESTS, shadowOf(chat.contentIntent).savedIntent.action)
        assertEquals(listOf("Accept", "Decline"), chat.actions.map { it.title.toString() })
        val answers = chat.actions.map { shadowOf(it.actionIntent).savedIntent }
        assertEquals(listOf(NotificationActionReceiver.ACTION_ACCEPT_REQUEST, NotificationActionReceiver.ACTION_DECLINE_REQUEST), answers.map { it.action })
        assertTrue(answers.all { it.getStringExtra(MessageNotifier.EXTRA_ROOM_ID) == room })
        // The lock screen names nobody.
        assertEquals("Message request", checkNotNull(chat.publicVersion).says(Notification.EXTRA_TEXT))

        MessageNotifier.showRequest(context, request(direct = false, roomId = "!b:example.org"))
        assertEquals("Invites you to “Camping”", shown("!b:example.org")?.says(Notification.EXTRA_TEXT))
    }

    @Test
    fun aRequestThatCouldNotBeAnsweredSaysSoAndOneThatWasGoes() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        MessageNotifier.showRequestFailed(context, room, "Couldn't accept")
        assertNull("Nothing comes back for a request that is gone", shown())
        MessageNotifier.showRequest(context, request(direct = true))
        MessageNotifier.showRequest(context, request(direct = true, roomId = "!b:example.org"))
        MessageNotifier.showRequestFailed(context, room, "Couldn't accept")
        assertEquals("Couldn't accept", shown()?.says(Notification.EXTRA_SUB_TEXT))
        assertEquals(2, shown()?.actions?.size)
        MessageNotifier.cancelRequest(context, room)
        assertNull(shown())
        assertNotNull(shown("!b:example.org"))
    }

    @Test
    fun aBusyConversationCarriesOnlyItsNewestMessages() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // Nobody opens it: 25 messages arrive, each re-posting the conversation's notification.
        repeat(25) { n ->
            MessageNotifier.showMessage(
                context,
                ParsedNotification.Message(room, "\$e$n", "@maya:example.org", "Maya", "Maya", false, "message $n", 1_000L + n),
                ownUserId = "@me:example.org",
            )
        }
        val shown = checkNotNull(manager.activeNotifications.singleOrNull { it.id == MessageNotifier.NOTIFICATION_ID && it.tag == room }).notification
        val style = checkNotNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(shown))
        assertEquals(MessageNotifier.MAX_STYLE_MESSAGES, style.messages.size)
        assertEquals("message 24", style.messages.last().text.toString())
        assertEquals("message 15", style.messages.first().text.toString())
        // The lock screen still counts all of them.
        assertEquals("25 new messages", checkNotNull(shown.publicVersion).says(Notification.EXTRA_TEXT))
        // The letter avatar is drawn once and reused.
        assertTrue(MessageNotifier.avatarBitmap("Maya", adaptive = true) === MessageNotifier.avatarBitmap("Maya", adaptive = true))
    }

    @Test
    fun aPersonsIconIsNoWiderThanItsSlotAndIsShrunkOnce() {
        val picture = android.graphics.Bitmap.createBitmap(144, 144, android.graphics.Bitmap.Config.ARGB_8888)
        val icon = MessageNotifier.personIcon(picture, "Maya")
        assertEquals(MessageNotifier.PERSON_ICON_PX, icon.width)
        assertEquals(MessageNotifier.PERSON_ICON_PX, icon.height)
        // A burst from the same sender reuses the shrunk picture instead of rescaling it per message.
        assertTrue(icon === MessageNotifier.personIcon(picture, "Maya"))
        // A picture already at icon size, and the letter that stands in for none, are as they are.
        val small = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        assertTrue(small === MessageNotifier.personIcon(small, "Maya"))
        assertEquals(MessageNotifier.PERSON_ICON_PX, MessageNotifier.personIcon(null, "Maya").width)
    }

    @Test
    fun withoutPermissionNothingIsShown() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        MessageNotifier.showRequest(context, request(direct = true))
        assertNull(shown())
    }
}
