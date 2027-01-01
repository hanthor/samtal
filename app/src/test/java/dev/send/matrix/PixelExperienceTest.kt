package dev.send.matrix

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.UiModeManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.KeyEvent
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.core.app.ApplicationProvider
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationActionReceiver
import dev.send.matrix.notifications.ParsedNotification
import dev.send.matrix.notifications.oneTimeCode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What makes Send feel like one of the phone's own apps: its colours, clock, keyboard, menus and Quick Settings. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class PixelExperienceTest {
    @get:Rule val compose = createComposeRule()
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val settings get() = SendSettings.get(context)

    @After
    fun back() {
        settings.setWallpaperColors(true)
        settings.setTheme(ThemeChoice.System)
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, null)
    }

    @Test
    fun wallpaperColorsReplaceThePaletteAtOnce() {
        lateinit var colors: ColorScheme
        compose.setContent { SendTheme(ThemeChoice.Light) { colors = MaterialTheme.colorScheme } }
        // On from the start.
        // Some of the default wallpaper's colors are Send's own; its primary isn't.
        val phone = androidx.compose.material3.dynamicLightColorScheme(context)
        assertNotEquals(PlumLightColors.primary, phone.primary)
        compose.runOnIdle { assertEquals(listOf(phone.primary, phone.surfaceContainer, phone.primaryContainer), listOf(colors.primary, colors.surfaceContainer, colors.primaryContainer)) }
        settings.setWallpaperColors(false)
        compose.runOnIdle { assertEquals(PlumLightColors.primary, colors.primary) }
    }

    @Test
    fun theLaunchScreenFollowsTheChosenTheme() {
        assertEquals(
            listOf(UiModeManager.MODE_NIGHT_AUTO, UiModeManager.MODE_NIGHT_NO, UiModeManager.MODE_NIGHT_YES),
            listOf(ThemeChoice.System, ThemeChoice.Light, ThemeChoice.Dark).map(LaunchLook::nightMode),
        )
        val activity = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        assertEquals(R.style.Theme_Send_Wallpaper, activity.themeResource)
    }

    @Test
    fun timesFollowThePhonesClock() {
        val evening = java.time.LocalDate.of(2026, 3, 2).atTime(9, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        assertEquals(listOf("Later today, 17:00", "Later tonight, 21:00", "Tomorrow, 08:00"), scheduleOptions(context, evening).map { it.label })
        assertEquals("09:00", clockTime(context, evening))
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
        assertEquals("Later today, 5:00 PM", scheduleOptions(context, evening).first().label.replace('\u202f', ' '))
    }

    @Test
    fun emojiGoWhereTheCursorIs() {
        val text = TextFieldValue("Hello world", TextRange(5))
        assertEquals(TextFieldValue("Hello👋 world", TextRange(7)), text.typed("👋"))
        assertEquals(TextFieldValue("👋 world", TextRange(2)), text.copy(selection = TextRange(5, 0)).typed("👋"))
        assertEquals(text, text.typed("👨‍👩‍👧").backspaced())
        assertEquals(TextFieldValue(" world", TextRange(0)), text.copy(selection = TextRange(0, 5)).backspaced())
        assertEquals(TextFieldValue("a", TextRange(0)), TextFieldValue("a", TextRange(0)).backspaced())
    }

    @Test
    fun onlyAKeyboardWithKeysSendsWithEnter() {
        fun key(code: Int, meta: Int = 0, flags: Int = 0) = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta, 7, 0, flags)
        assertTrue(sendsMessage(key(KeyEvent.KEYCODE_ENTER)))
        assertTrue(sendsMessage(key(KeyEvent.KEYCODE_NUMPAD_ENTER)))
        assertFalse(sendsMessage(key(KeyEvent.KEYCODE_ENTER, meta = KeyEvent.META_SHIFT_ON)))
        assertFalse(sendsMessage(key(KeyEvent.KEYCODE_ENTER, flags = KeyEvent.FLAG_SOFT_KEYBOARD)))
        assertFalse(sendsMessage(key(KeyEvent.KEYCODE_A)))
    }

    @Test
    fun enterSendsFromTheComposer() {
        var draft by mutableStateOf("See you there")
        val sent = mutableListOf<String>()
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                ConversationScreen(
                    title = "Maya", isDirect = true, draft = draft, onDraft = { draft = it }, messages = emptyList(), onBack = {},
                    onSend = { sent += draft; draft = "" }, onOlder = {}, onReact = { _, _ -> }, onCall = {}, onSendAttachment = {}, onSendVoice = {},
                    loadMedia = { _, _ -> error("unused") }, uploading = false, error = "", decryptionActionLabel = null, onDecryptionAction = {},
                )
            }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        field.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) } }
        compose.runOnIdle { assertEquals(emptyList<String>(), sent) }
        field.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals("See you there" to 1, sent.single().replace("\n", "") to sent.single().count { it == '\n' }) }
        // Nothing to send: no empty message, and no empty line either.
        field.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals(1 to "", sent.size to draft) }
    }

    @Test
    fun whatIsDroppedIsSortedAndSendsOwnFilesAreRefused() {
        val photo = Uri.parse("content://media/external/images/1")
        val clip = ClipData(ClipDescription("", arrayOf("image/png", "text/plain")), ClipData.Item(photo)).apply {
            addItem(ClipData.Item("Look"))
            addItem(ClipData.Item(Uri.parse("file:///data/data/dev.send.matrix/files/session")))
            addItem(ClipData.Item(Uri.parse("content://${context.packageName}.media/media/secret")))
        }
        assertEquals(Dropped("Look", listOf(photo), refused = 2), dropped(clip, context.packageName))
        assertEquals(Dropped(null, emptyList(), 0), dropped(null, context.packageName))
    }

    @Test
    fun androidFindsSendsSettings() {
        assertEquals(Place.Settings, placeIn(Intent(Intent.ACTION_APPLICATION_PREFERENCES)))
        assertEquals(Place.Notifications, placeIn(Intent(Intent.ACTION_MAIN).addCategory(Notification.INTENT_CATEGORY_NOTIFICATION_PREFERENCES)))
        assertEquals(Place.Search, placeIn(Intent(MainActivity.ACTION_SEARCH)))
        assertEquals(Place.NewCall, placeIn(Intent(MainActivity.ACTION_NEW_CALL)))
        assertNull(placeIn(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)))
        fun leadsTo(intent: Intent) = context.packageManager.queryIntentActivities(intent.setPackage(context.packageName), 0).map { it.activityInfo.name }
        assertEquals(listOf(MainActivity::class.java.name), leadsTo(Intent(Intent.ACTION_APPLICATION_PREFERENCES)))
        assertEquals(listOf(MainActivity::class.java.name), leadsTo(Intent(Intent.ACTION_MAIN).addCategory(Notification.INTENT_CATEGORY_NOTIFICATION_PREFERENCES)))
        assertEquals(listOf(ShareActivity::class.java.name), leadsTo(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")))
    }

    @Test
    fun textSelectedElsewhereIsSharedAsText() {
        val share = checkNotNull(kotlinx.coroutines.runBlocking { ShareTarget.stage(context, Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").putExtra(Intent.EXTRA_PROCESS_TEXT, " Platform 4 ")) })
        assertEquals("Platform 4" to emptyList<SharedFile>(), share.text to share.files)
        ShareTarget.discard(context, share.id)
    }

    @Test
    fun theTileIsAndroidsToBind() {
        val tile = context.packageManager.getServiceInfo(ComponentName(context, NewChatTile::class.java), PackageManager.GET_META_DATA)
        assertEquals(android.Manifest.permission.BIND_QUICK_SETTINGS_TILE, tile.permission)
    }

    @Test
    fun theWidgetPickerShowsConversations() {
        val preview = LayoutInflater.from(context).inflate(R.layout.widget_preview, FrameLayout(context))
        val texts = ArrayList<android.view.View>().also { preview.findViewsWithText(it, "Maya", android.view.View.FIND_VIEWS_WITH_TEXT) }
        assertEquals(1, texts.size)
    }

    @Test
    fun codesAreFoundAndOtherNumbersAreNot() {
        assertEquals("482913", oneTimeCode("Your verification code is 482913. Don't share it."))
        assertEquals("482913", oneTimeCode("G-482913 is your Google verification code."))
        assertEquals("482913", oneTimeCode("Code: 482-913"))
        assertEquals("0417", oneTimeCode("0417 is your PIN"))
        for (none in listOf(
            "See you at 1830", "The code review is at 14:30", "Code for the $1200 bike", "Use code 1234 or 5678", "Verify at https://x.org/123456",
            "The code is ABC", "Verification costs 12.5000", "PIN on 2026-03-02",
        )) assertNull(none, oneTimeCode(none))
    }

    @Test
    fun aCodeIsCopiedFromTheNotification() {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        fun show(id: String, body: String) = MessageNotifier.showMessage(
            context,
            ParsedNotification.Message("!bank:example.org", id, "@bank:example.org", "Bank", "Bank", isGroup = false, body = body, timestampMillis = 1_000, threadRoot = null),
            "@me:example.org",
        )
        fun actions() = manager.activeNotifications.single().notification.actions.toList()
        show("\$1", "Your code is 482913")
        assertEquals(listOf("Mark as read", "Reply", "Copy 482913"), actions().map { it.title.toString() })
        assertTrue(actions().last().isAuthenticationRequired)
        NotificationActionReceiver().onReceive(context, shadowOf(actions().last().actionIntent).savedIntent)
        val clip = checkNotNull(context.getSystemService(ClipboardManager::class.java).primaryClip)
        assertEquals("482913", clip.getItemAt(0).text)
        assertTrue(clip.description.extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
        show("\$2", "Thanks for signing in")
        assertEquals("Snooze", actions().last().title.toString())
    }
}
