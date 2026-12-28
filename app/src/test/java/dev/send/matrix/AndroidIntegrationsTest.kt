package dev.send.matrix

import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.net.Uri
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.ParsedNotification
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Send's places in Android outside its own screens: shortcuts, the widget, channels, bubbles, shared files, and what a restart must not lose. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class AndroidIntegrationsTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val packages = context.packageManager

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        MessageReminders.get(context).clear()
    }

    private fun message(room: String = ROOM, thread: String? = null) = ParsedNotification.Message(
        roomId = room, eventId = "\$1", senderId = "@maya:example.org", senderName = "Maya", roomName = "Maya", isGroup = false,
        body = "Dinner?", timestampMillis = 1_000, threadRoot = thread,
    )

    @Test
    fun aConversationShortcutLeadsBackToItsConversationAndGoesOnSignOut() {
        MessageNotifier.publishConversationShortcut(context, ROOM, "Maya", "@maya:example.org")
        val shortcut = context.getSystemService(ShortcutManager::class.java).dynamicShortcuts.single()
        assertEquals(ROOM, shortcut.id)
        assertEquals("Maya", shortcut.shortLabel)
        assertEquals(setOf(ShortcutInfo.SHORTCUT_CATEGORY_CONVERSATION, ShareTarget.CATEGORY_SHARE_TARGET), shortcut.categories)
        assertEquals(ROOM, shortcut.locusId?.id)
        assertEquals(MessageNotifier.ACTION_OPEN_CONVERSATION, checkNotNull(shortcut.intent).action)
        assertEquals(ROOM, checkNotNull(shortcut.intent).getStringExtra(MessageNotifier.EXTRA_ROOM_ID))
        MessageNotifier.clearAll(context)
        assertTrue(ShortcutManagerCompat.getDynamicShortcuts(context).isEmpty())
    }

    @Test
    fun aBubbleOpensItsOwnConversationAndAThreadHasNone() {
        MessageNotifier.showMessage(context, message(), "@me:example.org")
        MessageNotifier.showMessage(context, message(thread = "\$root"), "@me:example.org")
        fun shown(thread: String?) = manager.activeNotifications.single { it.tag == MessageNotifier.tag(ROOM, thread) }.notification
        val bubble = checkNotNull(shown(null).bubbleMetadata)
        val intent = shadowOf(checkNotNull(bubble.intent)).savedIntent
        assertEquals(ComponentName(context, BubbleActivity::class.java), intent.component)
        assertEquals(ROOM, intent.getStringExtra(MessageNotifier.EXTRA_ROOM_ID))
        assertFalse("Android fills it in", checkNotNull(bubble.intent).isImmutable)
        assertNull(shown("\$root").bubbleMetadata)
        // As bubbles require of an activity.
        val activity = packages.getActivityInfo(ComponentName(context, BubbleActivity::class.java), 0)
        assertEquals(android.content.pm.ActivityInfo.DOCUMENT_LAUNCH_ALWAYS, activity.documentLaunchMode)
        assertFalse(activity.exported)
    }

    @Test
    fun channelsSortWhatSendHasToSay() {
        MessageNotifier.ensureChannel(context)
        IncomingCalls.ensureChannel(context)
        MessageNotifier.showReminder(context, MessageReminder(ROOM, "\$1", "Maya", "Dinner?", 0))
        val importance = manager.notificationChannels.associate { it.id to it.importance }
        assertEquals(
            mapOf(
                MessageNotifier.CHANNEL_MESSAGES to NotificationManager.IMPORTANCE_HIGH,
                IncomingCalls.CHANNEL_CALLS to NotificationManager.IMPORTANCE_HIGH,
                IncomingCalls.CHANNEL_MISSED_CALLS to NotificationManager.IMPORTANCE_DEFAULT,
                IncomingCalls.CHANNEL_GROUP_CALLS to NotificationManager.IMPORTANCE_DEFAULT,
                MessageNotifier.CHANNEL_REMINDERS to NotificationManager.IMPORTANCE_HIGH,
            ),
            importance,
        )
        val calls = manager.getNotificationChannel(IncomingCalls.CHANNEL_CALLS)
        assertEquals("rings with the phone's ringtone", android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE, calls.audioAttributes.usage)
        assertTrue(calls.shouldVibrate())
    }

    @Test
    fun anEmptyWidgetSaysSoAndIsForTheHomeScreenOnly() {
        val empty = widgetViews(context, emptyList()).apply(context, FrameLayout(context))
        assertEquals(context.getString(R.string.widget_empty), empty.findViewById<TextView>(R.id.widget_empty).text.toString())
        // Widgets for the lock screen would show conversations to anyone.
        val provider = packages.getReceiverInfo(ComponentName(context, ConversationWidget::class.java), PackageManager.GET_META_DATA)
        assertEquals(R.xml.conversation_widget, provider.metaData.getInt("android.appwidget.provider"))
        assertFalse(provider.exported)
        context.resources.getXml(R.xml.conversation_widget).use { xml ->
            while (xml.next() != org.xmlpull.v1.XmlPullParser.START_TAG) Unit
            val category = xml.getAttributeIntValue("http://schemas.android.com/apk/res/android", "widgetCategory", 0)
            assertEquals(android.appwidget.AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN, category)
        }
    }

    /** Startup pays for neither WorkManager's database nor its schedulers: the first job starts it (SendApplication). */
    @Test
    fun workManagerStartsOnFirstUseNotAtStartup() {
        val startup = packages.getProviderInfo(
            ComponentName(context, "androidx.startup.InitializationProvider"), PackageManager.GET_META_DATA,
        )
        assertFalse("WorkManagerInitializer", startup.metaData?.containsKey("androidx.work.WorkManagerInitializer") == true)
        assertNotNull((SendApplication() as androidx.work.Configuration.Provider).workManagerConfiguration)
    }

    /** No widget on the home screen: startup follows nothing for one, and stopping is harmless twice over. */
    @Test
    fun followingTheWidgetWithNoWidgetIsHarmless() {
        ConversationWidget.follow(context)
        ConversationWidget.stopFollowing()
        ConversationWidget.stopFollowing()
        ConversationWidget().onDisabled(context)
        ConversationWidget.follow(context)
    }

    @Test
    fun aReminderComesWhenItsTimeHasComeAndOnlyOnce() {
        val store = MessageReminders.get(context)
        store.set(MessageReminder(ROOM, "\$1", "Maya", "Dinner?", System.currentTimeMillis() + 3_600_000))
        val work = WorkManager.getInstance(context).getWorkInfosForUniqueWork("reminder-\$1").get().single()
        assertEquals(WorkInfo.State.ENQUEUED, work.state)
        assertTrue("shown early", manager.activeNotifications.isEmpty())
        checkNotNull(WorkManagerTestInitHelper.getTestDriver(context)).setInitialDelayMet(work.id)
        val deadline = System.currentTimeMillis() + 10_000
        while (WorkManager.getInstance(context).getWorkInfoById(work.id).get()?.state?.isFinished != true) {
            check(System.currentTimeMillis() < deadline) { "The reminder's job never ran" }
            Thread.sleep(20)
        }
        assertEquals("\$1", manager.activeNotifications.single { it.id == MessageNotifier.REMINDER_ID }.tag)
        assertTrue(store.reminders.value.isEmpty())
    }

    @Test
    fun aScheduledMessageWaitsForItsTimeAndNoJobOutlivesIt() {
        val store = ScheduledMessages.get(context)
        store.clear()
        val message = store.schedule(ROOM, " See you there ", System.currentTimeMillis() + 3_600_000)
        fun state() = WorkManager.getInstance(context).getWorkInfosForUniqueWork("scheduled-send-${message.id}").get().single().state
        assertEquals(WorkInfo.State.ENQUEUED, state())
        // Kept on disk: what a phone that was switched off reads when it is back.
        val kept = checkNotNull(context.getSharedPreferences("scheduled_messages", 0).getString("messages", null))
        assertTrue(kept, message.id in kept && "See you there" in kept)
        store.clear()
        assertEquals(WorkInfo.State.CANCELLED, state())
        assertTrue(store.messages.value.isEmpty())
    }

    /** Reminders, scheduled messages and background sync are WorkManager jobs, which it sets again after a restart. */
    @Test
    fun aRestartedPhoneSetsTheJobsAgain() {
        val requested = packages.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toList()
        assertTrue("$requested", android.Manifest.permission.RECEIVE_BOOT_COMPLETED in requested)
        // Disabled in the manifest; WorkManager enables it while it has work.
        val receivers = packages.queryBroadcastReceivers(Intent(Intent.ACTION_BOOT_COMPLETED), PackageManager.MATCH_DISABLED_COMPONENTS)
            .map { it.activityInfo.name }
        assertTrue("$receivers", receivers.any { it.startsWith("androidx.work.") })
    }

    @Test
    fun theAppsOwnShortcutsStartANewChatACallAndSearch() {
        val launcher = packages.getActivityInfo(ComponentName(context, MainActivity::class.java), PackageManager.GET_META_DATA)
        assertEquals(R.xml.shortcuts, launcher.metaData.getInt("android.app.shortcuts"))
        val android = "http://schemas.android.com/apk/res/android"
        val found = mutableMapOf<String, String?>()
        val actions = mutableListOf<String?>()
        context.resources.getXml(R.xml.shortcuts).use { xml ->
            while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (xml.eventType != org.xmlpull.v1.XmlPullParser.START_TAG) continue
                when (xml.name) {
                    "intent" -> {
                        actions += xml.getAttributeValue(android, "action")
                        found["package"] = xml.getAttributeValue(android, "targetPackage")
                        found["class"] = xml.getAttributeValue(android, "targetClass")
                    }
                    "share-target" -> found["share"] = xml.getAttributeValue(android, "targetClass")
                    "category" -> found["category"] = xml.getAttributeValue(android, "name")
                }
            }
        }
        assertEquals(listOf(MainActivity.ACTION_NEW_CHAT, MainActivity.ACTION_NEW_CALL, MainActivity.ACTION_SEARCH), actions)
        assertEquals(
            mapOf(
                "package" to context.packageName, "class" to MainActivity::class.java.name,
                "share" to ShareActivity::class.java.name, "category" to ShareTarget.CATEGORY_SHARE_TARGET,
            ),
            found,
        )
    }

    @Test
    fun theShareSheetOffersSendForAnythingAndLinksOnlyForSigningIn() {
        fun handlers(intent: Intent) = packages.queryIntentActivities(intent, 0).filter { it.activityInfo.packageName == context.packageName }.map { it.activityInfo.name }
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            for (type in listOf("text/plain", "image/jpeg", "video/mp4", "audio/ogg", "application/pdf")) {
                assertEquals("$action $type", listOf(ShareActivity::class.java.name), handlers(Intent(action).setType(type)))
            }
        }
        fun link(uri: String) = handlers(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals(listOf(MainActivity::class.java.name), link("io.github.hanthor.samtal://sso/callback?loginToken=x"))
        // A conversation's own address is for Send's intents, not for links on the web.
        assertTrue(link("dev.send.matrix://conversation/$ROOM").isEmpty())
    }

    /** Android keeps these for all apps together: with another app's names, one of the two wouldn't work. */
    @Test
    fun whatThePhoneKnowsByOneNameGoesByTheAppsId() {
        val own = context.packageName
        assertEquals("io.github.hanthor.samtal", own)
        for (redirect in listOf(SSO_REDIRECT_URI, OAUTH_REDIRECT_URI)) assertEquals(own, Uri.parse(redirect).scheme)
        assertEquals("$own.contacts", ContactRows.ACCOUNT_TYPE)
        assertEquals("vnd.android.cursor.item/vnd.$own.message", ContactRows.ROW_TYPE)
        assertEquals(own, MatrixRepository.PUSHER_APP_ID)
        // Links to an older Samtal, which may still be installed, aren't for this one.
        assertTrue(packages.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("dev.send.matrix://sso/callback")).addCategory(Intent.CATEGORY_BROWSABLE), 0).isEmpty())
        val providers = packages.getPackageInfo(own, PackageManager.GET_PROVIDERS).providers.orEmpty().flatMap { it.authority.split(";") }
        assertTrue("$providers", providers.isNotEmpty() && providers.all { it.startsWith("$own.") })
    }

    @Test
    fun onlyMediaCanLeaveThroughTheFileProvider() {
        val authority = "${context.packageName}.media"
        val photo = File(context.cacheDir, "media/photo.jpg").apply { parentFile?.mkdirs(); writeText("x") }
        val uri = FileProvider.getUriForFile(context, authority, photo)
        assertEquals("content", uri.scheme)
        assertEquals("x", context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() })
        for (private in listOf(File(context.filesDir, "store.db"), File(context.cacheDir, "other.txt"), File(context.cacheDir, "media/../../files/store.db"))) {
            assertThrows("$private", IllegalArgumentException::class.java) { FileProvider.getUriForFile(context, authority, private) }
        }
        val provider = checkNotNull(packages.resolveContentProvider(authority, 0))
        assertFalse(provider.exported)
        assertTrue(provider.grantUriPermissions)
        assertNotNull(uri.lastPathSegment)
    }

    private companion object {
        const val ROOM = "!dm:example.org"
    }
}
