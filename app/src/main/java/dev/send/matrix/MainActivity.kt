package dev.send.matrix

import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.flow.collectLatest
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dev.send.matrix.calls.CallActivity
import dev.send.matrix.calls.callsNeedVerification
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationRouter
import dev.send.matrix.notifications.NotificationsDialog
import dev.send.matrix.notifications.PushRegistration
import dev.send.matrix.notifications.markNotificationPermissionPrompted
import dev.send.matrix.notifications.notificationPermissionPrompted
import dev.send.matrix.notifications.notificationSummary
import dev.send.matrix.notifications.notificationsAllowed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.matrix.rustcomponents.sdk.RecoveryState
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.VerificationState

/** A typing notice lapses after this long without changes to the draft. */
private const val TYPING_IDLE_MILLIS = 5_000L

open class MainActivity : ComponentActivity(), AccountWindow {
    private val accounts by lazy { AccountRegistry.get(applicationContext) }
    /** The account on screen: the active one, a bubble's own, or one that is being signed in. */
    private val shownAccount by lazy { mutableStateOf(accounts.state.value.activeId) }
    /** As [AccountHost] picks it, also in the moment after the account on screen was signed out. */
    override val shownAccountId: String get() = shownAccount.value.takeIf { bubble || accounts.state.value.run { accounts.any { known -> known.id == it } || it in joining } } ?: accounts.state.value.activeId
    /** Counts resumes: a window coming back to the front re-claims its conversation's timeline (see [SendApp]). */
    val resumes = mutableIntStateOf(0)
    /** True for the conversation shown inside a bubble ([BubbleActivity]): no list, back collapses the bubble. */
    open val bubble: Boolean get() = false
    /** Holds this window back while Send, or the conversation in it, is locked. */
    internal val gate by lazy { LockGate(this) }
    /** Each account's own: one's new recovery key must not show for another. */
    internal fun security(accountId: String): SecurityState =
        androidx.lifecycle.ViewModelProvider(this)["security-$accountId", SecurityState::class.java]
    val ssoCallback = mutableStateOf<Uri?>(null)
    /** Conversation to open from a notification tap or conversation shortcut, consumed by SendApp. */
    val pendingConversation = mutableStateOf<String?>(null)
    /** The thread to show in [pendingConversation], from a notification about a reply in it. */
    val pendingThread = mutableStateOf<String?>(null)
    /** The message to show in [pendingConversation], from a reminder. */
    val pendingMessage = mutableStateOf<String?>(null)
    /** "New chat" from the launcher shortcut or the widget, consumed by SendApp. */
    val pendingNewChat = mutableStateOf(false)
    /** What was typed in New chat before another account was chosen there. */
    internal var pendingNewChatText: String? = null
    /** The person a link asked to write to. */
    internal var pendingNewChatWith: String? = null
    /** Whose "Message on Samtal" was tapped in the contacts app: SendApp opens the chat with them. */
    internal val pendingContact = mutableStateOf<String?>(null)
    /** A place in Send asked for from Android: a launcher shortcut, its settings, or the keyboard. */
    internal val pendingPlace = mutableStateOf<Place?>(null)
    /** The message requests were asked for, from a notification. */
    val pendingRequests = mutableStateOf(false)
    /** Ring answered from the call notification or the incoming-call screen, joined by SendApp. */
    val pendingCall = mutableStateOf<PendingCall?>(null)
    /** After a call nobody answered: the conversation to leave a message in, and whether by video. */
    internal val pendingLeaveMessage = mutableStateOf<Pair<String, Boolean>?>(null)
    /** Content shared from another app (via [ShareActivity]), waiting for a recipient; consumed by SendApp. */
    internal val pendingShare = mutableStateOf<SharePayload?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (bubble) shownAccount.value = intent.accountId
        else savedInstanceState?.getString(MessageNotifier.EXTRA_ACCOUNT_ID)?.let { shownAccount.value = it }
        // A recreated activity restores the conversation it showed; only a fresh launch follows the intent.
        if (savedInstanceState == null) {
            if (!acceptCall(intent) && !acceptConversation(intent) && !acceptNewChat(intent) && !acceptContactRow(intent) && !acceptPerson(intent) && !acceptRequests(intent) && !acceptChats(intent) && !acceptPlace(intent)) acceptShare(intent)
            // The window that asked was closed while the browser was open.
            if (BrowserSignIns.waiting != null) acceptSsoCallback(intent.data)
        } else {
            savedInstanceState.getString(ShareTarget.EXTRA_SHARE_ID)?.let { id -> ShareTarget.load(this, id)?.let(::takeShare) }
        }
        LaunchLook.follow(this, SendSettings.get(this))
        enableEdgeToEdge()
        setContent {
            // Status/navigation bar icons follow Send's theme, which can differ from the system's.
            val dark = sendDarkTheme()
            LaunchedEffect(dark) {
                val style = androidx.activity.SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            SendTheme { Locked(gate) { AccountHost() } }
        }
    }

    /**
     * The app for the account on screen. Each account has a composition of its own, whose state (the open
     * conversation, scroll positions, unsent text) waits while another one shows.
     */
    @Composable
    private fun AccountHost() {
        val state by accounts.state.collectAsState()
        val ids = state.accounts.map { it.id }
        val wanted = shownAccount.value
        // An account that was signed out gives way to the one that is active now.
        val shown = if (wanted in ids || wanted in state.joining) wanted else state.activeId
        LaunchedEffect(shown) {
            // As it is now: another account may have been opened since this frame was put together.
            if (accounts.state.value.run { shownAccount.value in joining || accounts.any { it.id == shownAccount.value } }) return@LaunchedEffect
            if (bubble) finish() else shownAccount.value = accounts.state.value.activeId
        }
        LaunchedEffect(ids, shown, resumes.intValue) { AccountSync.keepUp(this@MainActivity, ids - shown) }
        if (!bubble) FollowOtherAccounts(this, ids - shown)
        val repository = remember(shown) { MatrixRepository.forAccount(this, shown) }
        // The shown account too: one whose sync died in the background restarts at once on coming to
        // the front, not when its restart backoff runs out. See MatrixRepository.nudgeSyncOnForeground.
        LaunchedEffect(repository, resumes.intValue) { repository.nudgeSyncOnForeground() }
        val choice = rememberAccountChoice(this, shown)
        val inbox = if (choice?.unified == true) remember(ids) { unifiedInbox(applicationContext, ids) }.collectAsState(null).value else null
        val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
        val filter = rememberFilterSelection()
        androidx.compose.runtime.CompositionLocalProvider(
            LocalAccountChoice provides choice, LocalUnifiedInbox provides inbox,
            LocalInboxScroll provides scroll.takeIf { inbox != null }, LocalInboxFilter provides filter.takeIf { inbox != null },
        ) {
            KeptPerAccount(shown, known = ids.toSet() + state.joining) { SendApp(repository, this, onLeaveSignIn = if (shown in state.joining) ::leaveSignIn else null) }
        }
    }

    /** Shows [id] in this window, from the next frame on; a bubble stays with its account. */
    internal fun showAccount(id: String) {
        if (bubble || accounts.account(id) == null) return
        shownAccount.value = id
        accounts.activate(id)
    }

    /** Opens a conversation of another account, from the list of all of them. */
    internal fun openConversationOf(id: String, roomId: String, eventId: String? = null) {
        showAccount(id)
        pendingMessage.value = eventId
        pendingThread.value = null
        pendingConversation.value = roomId
    }

    /** Calls in [roomId], and opens the conversation behind the call. */
    internal fun callFromList(id: String, roomId: String, video: Boolean) {
        dev.send.matrix.calls.CallTimings.shared.begin("call")
        pendingCall.value = PendingCall(roomId, video, outgoing = true)
        openConversationOf(id, roomId)
    }

    /** Opens the sign-in for another account; Back there returns to the one shown before. */
    internal fun addAccount() {
        if (!bubble) shownAccount.value = accounts.prepare()
    }

    private fun leaveSignIn() {
        val left = shownAccountId
        shownAccount.value = accounts.state.value.activeId
        lifecycleScope.launch(Dispatchers.IO) {
            MatrixRepository.forAccount(applicationContext, left).cancelSsoLogin()
            accounts.abandon(left)
        }
    }

    /** The account an intent is about; those made before Send had several name none. */
    private val android.content.Intent.accountId: String get() = getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID) ?: FIRST_ACCOUNT

    /** Shows the account [intent] is about; false when it was signed out since. */
    private fun showAccountOf(intent: android.content.Intent): Boolean {
        if (accounts.account(intent.accountId) == null) return false
        showAccount(intent.accountId)
        return true
    }

    @Deprecated("Android's own; pickers and the camera come through here")
    override fun startActivityForResult(intent: android.content.Intent, requestCode: Int, options: Bundle?) {
        @Suppress("DEPRECATION")
        super.startActivityForResult(intent, requestCode, options)
        // Plain startActivity comes through here too, with a negative code.
        if (requestCode >= 0) gate.lock.expectResult()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(MessageNotifier.EXTRA_ACCOUNT_ID, shownAccountId)
        pendingShare.value?.let { outState.putString(ShareTarget.EXTRA_SHARE_ID, it.id) }
    }

    override fun onResume() {
        super.onResume()
        NotificationRouter.activityResumed = true
        // Scheduled messages that come due while Send is on screen go out from here, on the minute.
        forEachAccount {
            ScheduledMessages.get(it).onForeground(true)
            LiveLocationSharing.get(it).resume()
        }
        resumes.intValue += 1
        // Someone may have just been added in the contacts app, or the permission taken back.
        if (SendSettings.get(this).contactRows.value) lifecycleScope.launch { ContactRows.reconcile(applicationContext) }
        else if (PhoneContacts.allowed(this) || PhoneContacts.people.value != null) lifecycleScope.launch { PhoneContacts.refresh(applicationContext) }
        conversationVisible(NotificationRouter.openRoomId)
    }

    override fun onPause() {
        NotificationRouter.activityResumed = false
        forEachAccount { ScheduledMessages.get(it).onForeground(false) }
        super.onPause()
    }

    private fun forEachAccount(action: (Context) -> Unit) = accounts.state.value.accounts.forEach { action(AccountContext(this, it.id)) }

    override fun onDestroy() {
        // A recreated activity's UI reports its conversation again.
        NotificationRouter.openRoomId = null
        NotificationRouter.openThreadRoot = null
        super.onDestroy()
    }

    /** Opens the call screen for the call just started, answered or already running. */
    internal fun showCall() = startActivity(CallActivity.intent(this))

    /** SendApp reports the conversation it shows (null for the list); see [NotificationRouter.visibleRoomId]. */
    internal fun showConversation(roomId: String?, threadRoot: String? = null) {
        NotificationRouter.openAccountId = shownAccountId
        NotificationRouter.openRoomId = roomId
        NotificationRouter.openThreadRoot = threadRoot
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) conversationVisible(roomId)
    }

    /** The user sees [roomId]: its notification goes, and the system ties its shortcut/notification to this screen. */
    private fun conversationVisible(roomId: String?) {
        if (roomId != null) {
            // Read as one account is read; the notification may be another's.
            MessageNotifier.cancelInAllAccounts(this, roomId, NotificationRouter.openThreadRoot)
            IncomingCalls.cancelMissed(this, roomId)
        }
        setLocusContext(roomId?.let { android.content.LocusId(accountKey(it)) }, null)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // Conversation and call requests are consumed into UI state, so they don't replace the launch intent.
        if (acceptCall(intent) || acceptConversation(intent) || acceptNewChat(intent) || acceptContactRow(intent) || acceptPerson(intent) || acceptRequests(intent) || acceptChats(intent) || acceptPlace(intent) || acceptShare(intent)) return
        setIntent(intent)
        acceptSsoCallback(intent.data)
    }

    /** Queues the conversation a notification tap or shortcut asks for; false for any other intent. */
    private fun acceptConversation(intent: android.content.Intent?): Boolean {
        if (intent?.action != MessageNotifier.ACTION_OPEN_CONVERSATION) return false
        if (!showAccountOf(intent)) return true
        pendingMessage.value = intent.getStringExtra(MessageNotifier.EXTRA_EVENT_ID)
        pendingThread.value = intent.getStringExtra(MessageNotifier.EXTRA_THREAD_ROOT)
        pendingConversation.value = intent.getStringExtra(MessageNotifier.EXTRA_ROOM_ID)
        pendingLeaveMessage.value = intent.getStringExtra(MessageNotifier.EXTRA_LEAVE_MESSAGE)?.let { kind -> pendingConversation.value?.let { it to (kind == "video") } }
        return true
    }

    private fun acceptNewChat(intent: android.content.Intent?): Boolean {
        if (intent?.action != ACTION_NEW_CHAT) return false
        pendingNewChat.value = true
        return true
    }

    /**
     * New chat opens with someone filled in: from their Matrix field in the contacts app (imto:), or from a link to
     * them (matrix: or matrix.to), as other apps have and contacts that Send saved before.
     */
    private fun acceptPerson(intent: android.content.Intent?): Boolean {
        if (intent?.action != android.content.Intent.ACTION_VIEW && intent?.action != android.content.Intent.ACTION_SENDTO) return false
        pendingNewChatWith = matrixIdIn(intent.dataString) ?: return false
        pendingNewChat.value = true
        return true
    }

    /** "Message on Samtal" on a contact's card. A row that isn't Send's own, or names nobody, does nothing. */
    private fun acceptContactRow(intent: android.content.Intent?): Boolean {
        if (intent == null || !ContactRows.isTap(intent)) return false
        lifecycleScope.launch { ContactRows.personIn(applicationContext, intent.data)?.let { pendingContact.value = it } }
        return true
    }

    private fun acceptRequests(intent: android.content.Intent?): Boolean {
        if (intent?.action != ACTION_OPEN_REQUESTS) return false
        if (!showAccountOf(intent)) return true
        pendingRequests.value = true
        return true
    }

    /** A group of notifications from several conversations: the list they are in. */
    private fun acceptChats(intent: android.content.Intent?): Boolean {
        if (intent?.action != ACTION_OPEN_CHATS) return false
        if (showAccountOf(intent)) pendingPlace.value = Place.Chats
        return true
    }

    /** Android's links to an app's settings, on its App info and notification pages, and the Search shortcut. */
    private fun acceptPlace(intent: android.content.Intent?): Boolean {
        val place = placeIn(intent) ?: return false
        if (intent?.action == ACTION_VERIFY && !showAccountOf(intent)) return true
        pendingPlace.value = place
        return true
    }

    /** With a keyboard: what [onKeyShortcut] does, for Android's list of shortcuts (Meta + /). */
    override fun onProvideKeyboardShortcuts(data: MutableList<android.view.KeyboardShortcutGroup>, menu: android.view.Menu?, deviceId: Int) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        data += android.view.KeyboardShortcutGroup("Samtal", buildList {
            if (!bubble) KeyShortcut.entries.forEach { add(android.view.KeyboardShortcutInfo(it.label, it.keyCode, android.view.KeyEvent.META_CTRL_ON)) }
            add(android.view.KeyboardShortcutInfo(str(R.string.send_selection), android.view.KeyEvent.KEYCODE_ENTER, 0))
            add(android.view.KeyboardShortcutInfo(str(R.string.new_line), android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.META_SHIFT_ON))
        })
    }

    override fun onKeyShortcut(keyCode: Int, event: android.view.KeyEvent): Boolean {
        val shortcut = if (bubble || !event.hasModifiers(android.view.KeyEvent.META_CTRL_ON)) null else KeyShortcut.entries.firstOrNull { it.keyCode == keyCode }
        when (shortcut) {
            null -> return super.onKeyShortcut(keyCode, event)
            KeyShortcut.NewChat -> pendingNewChat.value = true
            KeyShortcut.Search -> pendingPlace.value = Place.Search
            KeyShortcut.Settings -> pendingPlace.value = Place.Settings
        }
        return true
    }

    /** Queues a share staged by [ShareActivity] (a newer share replaces an unsent one); false for any other intent. */
    private fun acceptShare(intent: android.content.Intent?): Boolean {
        if (intent?.action != ShareTarget.ACTION_SHARE) return false
        val share = intent.getStringExtra(ShareTarget.EXTRA_SHARE_ID)?.let { ShareTarget.load(this, it) } ?: return true
        pendingShare.value?.takeIf { it.id != share.id }?.let { ShareTarget.discard(this, it.id) }
        takeShare(share)
        return true
    }

    /** A conversation picked in the system's share sheet brings its account along. */
    private fun takeShare(share: SharePayload) {
        val (account, roomId) = share.shortcutRoomId?.let(::splitAccountKey) ?: (null to null)
        if (account != null) showAccount(account)
        pendingShare.value = share.copy(shortcutRoomId = roomId)
    }

    /**
     * Answer from a ring: stops ringing, opens the conversation and queues the join. Call back from a missed-call
     * notification: opens the conversation and queues a new call. False for any other intent.
     */
    private fun acceptCall(intent: android.content.Intent?): Boolean {
        if (intent == null) return false
        val callBack = intent.action == IncomingCalls.ACTION_CALL_BACK
        if (intent.action != IncomingCalls.ACTION_ANSWER && !callBack) return false
        val roomId = intent.getStringExtra(MessageNotifier.EXTRA_ROOM_ID) ?: return true
        val account = intent.accountId
        if (accounts.account(account) == null) return true
        // A lock doesn't stop a call: it opens on its own screen, without the conversation.
        if (!callBack && (gate.lock.needsUnlock() || !gate.lock.mayShow(accountKey(account, roomId)))) {
            startActivity(CallActivity.answerIntent(AccountContext(this, account), roomId, intent.getBooleanExtra(IncomingCalls.EXTRA_VIDEO, false)))
            return true
        }
        showAccount(account)
        dev.send.matrix.calls.CallTimings.shared.begin(if (callBack) "call" else "answer")
        // For Android's call system the answered call goes on: it is the one that is joined next.
        if (callBack) IncomingCalls.cancelMissed(this, roomId) else IncomingCalls.stop(this, roomId, end = null)
        pendingCall.value = PendingCall(roomId, video = intent.getBooleanExtra(IncomingCalls.EXTRA_VIDEO, false), outgoing = callBack)
        pendingMessage.value = null
        pendingThread.value = null
        pendingConversation.value = roomId
        // Answered on the lock screen: the call (and the rest of Send) shows once the user unlocks.
        getSystemService(android.app.KeyguardManager::class.java).requestDismissKeyguard(this, null)
        return true
    }

    private fun acceptSsoCallback(uri: Uri?) {
        if (uri != null && isSignInCallback(uri)) {
            // Another account may have been opened meanwhile, from a notification for example.
            BrowserSignIns.waiting?.takeIf { accounts.state.value.run { it in joining || accounts.any { known -> known.id == it } } }?.let { shownAccount.value = it }
            ssoCallback.value = uri
        }
    }

    internal companion object {
        /** Opens New chat; also in res/xml/shortcuts.xml. */
        const val ACTION_OPEN_REQUESTS = "dev.send.matrix.action.OPEN_REQUESTS"
        /** Opens the conversation list. */
        const val ACTION_OPEN_CHATS = "dev.send.matrix.action.OPEN_CHATS"

        /** The conversation list of [context]'s account. */
        internal fun chatsIntent(context: android.content.Context): android.content.Intent =
            android.content.Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_CHATS)
                // Data of its own for each account keeps their intents apart.
                .setData(Uri.Builder().scheme("dev.send.matrix").authority("chats").appendPath(context.accountId()).build())
                .putExtra(MessageNotifier.EXTRA_ACCOUNT_ID, context.accountId()).addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /** Opens the search; also in res/xml/shortcuts.xml. */
        const val ACTION_SEARCH = "dev.send.matrix.action.SEARCH"
        /** Opens New call; also in res/xml/shortcuts.xml. */
        const val ACTION_NEW_CALL = "dev.send.matrix.action.NEW_CALL"
        const val ACTION_VERIFY = "dev.send.matrix.action.VERIFY_SESSION"

        /** The Security page of [context]'s account. */
        internal fun verifyIntent(context: android.content.Context): android.content.Intent =
            android.content.Intent(context, MainActivity::class.java).setAction(ACTION_VERIFY)
                .putExtra(MessageNotifier.EXTRA_ACCOUNT_ID, context.accountId())
        const val ACTION_NEW_CHAT = "dev.send.matrix.action.NEW_CHAT"
    }
}

/** Places in Send that Android can lead to. */
internal enum class Place { Chats, Search, NewCall, Settings, Notifications, Profile, Security, SignOut }

/** The place [intent] asks for; null for any other intent. */
internal fun placeIn(intent: android.content.Intent?): Place? = when {
    intent == null -> null
    intent.action == MainActivity.ACTION_SEARCH -> Place.Search
    intent.action == MainActivity.ACTION_NEW_CALL -> Place.NewCall
    intent.action == MainActivity.ACTION_VERIFY -> Place.Security
    intent.action == android.content.Intent.ACTION_APPLICATION_PREFERENCES -> Place.Settings
    intent.hasCategory(android.app.Notification.INTENT_CATEGORY_NOTIFICATION_PREFERENCES) -> Place.Notifications
    else -> null
}

/** How long the list rests before its rows are asked about. */
private const val ROWS_SETTLE_MS = 300L

/** What Ctrl and a key do anywhere in Send. */
private enum class KeyShortcut(@StringRes private val labelRes: Int, val keyCode: Int) {
    NewChat(R.string.start_chat, android.view.KeyEvent.KEYCODE_N),
    Search(R.string.search, android.view.KeyEvent.KEYCODE_F),
    Settings(R.string.settings, android.view.KeyEvent.KEYCODE_COMMA),
    ;

    val label: String get() = str(labelRes)
}

/**
 * One conversation in an Android bubble (Messages' bubbles): launched by a notification's bubble metadata into
 * its own floating document with the conversation to show in the intent. Only that conversation is shown; back
 * closes it, which collapses the bubble.
 */
class BubbleActivity : MainActivity() {
    override val bubble: Boolean get() = true
}

/**
 * The list with "Draft: …" in place of a conversation's newest message where something unsent waits, as in Messages.
 * The open conversation's own draft never shows, so while only it is drafted — the typing case — the list is
 * returned as it is: checking the few drafts instead of mapping every conversation, and the same list, so
 * nothing downstream sees a new one.
 */
internal fun withDrafts(rooms: List<MatrixRoom>, drafts: Map<String, String>, openRoomId: String): List<MatrixRoom> =
    if (drafts.none { (roomId, draft) -> roomId != openRoomId && draft.isNotBlank() }) rooms else rooms.map { room ->
        val draft = drafts[room.id]
        if (draft.isNullOrBlank() || room.id == openRoomId) room
        else room.copy(lastMessage = str(R.string.draft, draft.trim().replace('\n', ' ')), lastMessageSpans = emptyList(), lastMessageFailed = false, hasDraft = true)
    }

@Composable
private fun SendApp(
    repository: MatrixRepository,
    activity: MainActivity,
    /** Set while another account is being signed in: Back leads out of it. */
    onLeaveSignIn: (() -> Unit)? = null,
) {
    var signedIn by rememberSaveable { mutableStateOf(false) }
    var homeserver by rememberSaveable { mutableStateOf("") }
    var user by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    /** Given along with signing in, and used up right after it; never saved. */
    var recoveryKey by remember { mutableStateOf("") }
    var keyFromManager by remember { mutableStateOf("") }
    /** A key typed while signing in that worked: offered to the password manager once. */
    var keyToSave by remember { mutableStateOf<String?>(null) }
    var loading by rememberSaveable { mutableStateOf(true) }
    var error by rememberSaveable { mutableStateOf("") }
    var waitingForSso by rememberSaveable { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var creatingRoom by remember { mutableStateOf(false) }
    var room by remember { mutableStateOf<Room?>(null) }
    var timeline by remember { mutableStateOf<Timeline?>(null) }
    /** The open timeline reached the start of its room's history: scrolling up loads nothing more. */
    var historyStartReached by remember { mutableStateOf(false) }
    var activeRoomId by rememberSaveable { mutableStateOf("") }
    var roomTitle by rememberSaveable { mutableStateOf("") }
    var activeRoomIsDirect by rememberSaveable { mutableStateOf(false) }
    /** The thread open over the conversation, by its first message. */
    var openThread by rememberSaveable { mutableStateOf<String?>(null) }
    /** A message to show in that thread. */
    var threadJump by remember { mutableStateOf<String?>(null) }
    var drafts by rememberSaveable { mutableStateOf<Map<String, String>>(emptyMap()) }
    /**
     * Rooms whose draft was moved to another account to send from there. The leaving conversation keeps its
     * draft on the way out, which must not bring the moved text back here; opening the room again, or its
     * next blank draft, ends the move.
     */
    val draftMovedAway = remember { mutableSetOf<String>() }
    var notice by rememberSaveable { mutableStateOf("") }
    var pendingUploads by remember { mutableIntStateOf(0) }
    val rooms by repository.joinedRooms.collectAsState()
    val ownListLoad by repository.listLoad.collectAsState()
    val scheduledStore = remember(activity) { ScheduledMessages.get(activity) }
    val scheduledMessages by scheduledStore.messages.collectAsState()
    // Only once a call needed it: building the Element Call stack is not part of showing the list.
    val callSession by repository.existingCallSession.collectAsState()
    val account by repository.account.collectAsState()
    val recoveryState by repository.recoveryState.collectAsState()
    val backupState by repository.backupState.collectAsState()
    val backupUploading by repository.backupUploading.collectAsState()
    val verificationState by repository.verificationState.collectAsState()
    val hasDevicesToVerifyAgainst by repository.hasDevicesToVerifyAgainst.collectAsState()
    val verificationFlow by repository.verificationFlow.collectAsState()
    val verificationPeer by repository.verificationPeer.collectAsState()
    val keptDrafts by repository.drafts.collectAsState()
    val reminders by remember(activity) { MessageReminders.get(activity) }.reminders.collectAsState()
    var showAccount by rememberSaveable { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showSecurity by rememberSaveable { mutableStateOf(false) }
    var showSignOut by rememberSaveable { mutableStateOf(false) }
    var signingOut by remember { mutableStateOf(false) }
    var signOutError by rememberSaveable { mutableStateOf("") }
    var showNotifications by rememberSaveable { mutableStateOf(false) }
    var showNotificationPrompt by rememberSaveable { mutableStateOf(false) }
    val mutedRoomIds by repository.mutedRoomIds.collectAsState()
    val ignoredUsers by repository.ignoredUsers.collectAsState()
    val starredEvents by repository.starredEvents.collectAsState()
    val trashed by repository.trashed.collectAsState()
    val storedChatSettings = repository.chatSettings.collectAsState().value.orEmpty()
    val chatSettings = remember(storedChatSettings, rooms) { withoutEndedSnoozes(storedChatSettings, rooms) }
    // While the list shows every account, its rows go by account and room, and each acts for its own.
    val unified = LocalUnifiedInbox.current
    /**
     * Whatever lists conversations on screen takes them from here: forwarding and sharing from [ownRooms], since they go
     * out from this account; the list, search, Archived, Snoozed and Trash from [allRooms]. The widget has [widgetRows].
     * Neither has the locked conversations, which have a list of their own.
     */
    val lock = activity.gate.lock
    val lockRules by lock.rules.collectAsState()
    val ownLocked = remember(lockRules, repository) { lockRules.of(repository.accountId).lockedRooms }
    val ownRooms = remember(rooms, ownLocked) { unlockedConversations(rooms, ownLocked) }
    /** The locked ones the list would have; in one list for every account they go by [accountKey] too. */
    val lockedInLists = if (unified == null) ownLocked else lockRules.lockedRooms
    // Merging takes a moment; what was locked just now is gone at once.
    val allRooms = remember(unified, ownRooms, lockedInLists) { unified?.let { unlockedConversations(it.rooms, lockedInLists) } ?: ownRooms }
    /** Merging left out whom each account blocked. */
    val blockedInLists = if (unified == null) ignoredUsers else emptySet()
    val listSettings = unified?.settings ?: chatSettings
    val chatClock = rememberChatClock(listSettings)
    val mutedForNowIds = remember(listSettings, chatClock) { listSettings.filterValues { it.mutedAt(chatClock) }.keys }
    /** What the list shows: snoozed conversations are marked, those that came back are where they belong. */
    val snoozedRooms = remember(allRooms, listSettings, chatClock) { withSnoozes(allRooms, listSettings, chatClock) }
    val nudgeStore = remember { NudgeStore.get(activity) }
    val nudges by nudgeStore.settings.collectAsState()
    val today = rememberToday()
    val listedRooms = remember(snoozedRooms, unified, nudges, today, mutedRoomIds, mutedForNowIds, trashed, ignoredUsers, scheduledMessages) {
        if (unified != null) withNudges(snoozedRooms, nudges.copy(dismissed = unified.dismissedNudges), skip = unified.muted + mutedForNowIds + unified.trashed.keys + unified.scheduled, today)
        else {
            val blocked = snoozedRooms.filter { it.dmUserId in ignoredUsers }.map { it.id }
            withNudges(snoozedRooms, nudges, skip = mutedRoomIds + mutedForNowIds + trashed.keys + blocked + scheduledMessages.map { it.roomId }, today)
        }
    }
    var showSnoozed by rememberSaveable { mutableStateOf(false) }
    val spaces by repository.spaces.collectAsState()
    val roomMarks by repository.roomMarks.marks.collectAsState()
    val listGroups = remember(ownRooms, spaces, roomMarks, unified) { unified?.groups ?: ListGroups(spaces, listLabels(ownRooms, roomMarks.labelSettings), listNetworks(ownRooms)) }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var showPrivacy by rememberSaveable { mutableStateOf(false) }
    var showLockedList by rememberSaveable { mutableStateOf(false) }
    val lockedListOpen = showLockedList && lock.conversationsOpen
    // The rest of Send was asked for instead (or it was closed meanwhile): the locked conversation isn't opened again.
    remember {
        if (!lock.mayShow(accountKey(repository.accountId, activeRoomId))) {
            activeRoomId = ""
            roomTitle = ""
        }
        true
    }
    var showRequests by rememberSaveable { mutableStateOf(false) }
    var showTrash by rememberSaveable { mutableStateOf(false) }
    var showBlocked by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showProfile by rememberSaveable { mutableStateOf(false) }
    var showDevices by rememberSaveable { mutableStateOf(false) }
    var linkingDevice by remember { mutableStateOf(false) }
    var qrSignIn by remember { mutableStateOf<QrSignInStep?>(null) }
    val settings = remember { SendSettings.get(activity) }
    val theme by settings.theme.collectAsState()
    val wallpaperColors by settings.wallpaperColors.collectAsState()
    val sounds by settings.sounds.collectAsState()
    val linkPreviews by settings.linkPreviews.collectAsState()
    val swipeActions by settings.swipeActions.collectAsState()
    val pinchToZoom by settings.pinchToZoom.collectAsState()
    val streetMaps by settings.streetMaps.collectAsState()
    val textZoom by settings.textZoom.collectAsState()
    val expressive by settings.expressiveAnimations.collectAsState()
    val suggestReplies by settings.smartReplies.collectAsState()
    val readReceipts by settings.readReceipts.collectAsState()
    val typingIndicators by settings.typingIndicators.collectAsState()
    val photoQuality by settings.photoQuality.collectAsState()
    val undoSendSeconds by settings.undoSendSeconds.collectAsState()
    val contactRows by settings.contactRows.collectAsState()
    val contactRowsLost by settings.contactRowsLost.collectAsState()
    var contactsRefused by rememberSaveable { mutableStateOf(false) }
    // The window's scope: leaving Settings doesn't stop it halfway.
    val contactsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (ContactRows.allowed(activity)) activity.lifecycleScope.launch { ContactRows.turnOn(activity.applicationContext) } else contactsRefused = true
    }
    val ownProfile by repository.ownProfile.collectAsState()
    val pushStatus by PushRegistration.status.collectAsState()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val notificationsOn = remember(lifecycleState) { notificationsAllowed(activity) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        PushRegistration.refreshStatus(activity)
    }
    LaunchedEffect(showSecurity) { if (showSecurity) repository.refreshSecurityStatus() }
    // Keyed on the repository's live session, not the saved signedIn flag: after process death signedIn is
    // restored as true before restore() has reopened the client.
    val sessionLive = account != null
    LaunchedEffect(sessionLive) {
        if (sessionLive) repository.loadDrafts()
    }
    // Answer from the call notification or the incoming-call screen: join once the session is live, building
    // the call stack then if the ring hasn't already.
    val answeredCall = activity.pendingCall.value
    LaunchedEffect(sessionLive, answeredCall) {
        val call = answeredCall ?: return@LaunchedEffect
        if (!sessionLive) return@LaunchedEffect
        try {
            val session = repository.callSession()
            // Calling back opens the conversation, which asks where it is locked; the call waits for that.
            if (call.outgoing) snapshotFlow { lock.mayShow(accountKey(repository.accountId, call.roomId)) }.first { it }
            if (call.outgoing) session.startCall(call.roomId, call.video) else session.answer(call.roomId, call.video)
            activity.showCall()
            activity.pendingCall.value = null
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Building the call stack here (where startup used to) must not crash the list if it fails,
            // nor leave the pending call to be retried on every recomposition.
            android.util.Log.w("SendApp", "The call could not be started", failure)
            activity.pendingCall.value = null
        }
    }
    LaunchedEffect(sessionLive, activeRoomId, activeRoomIsDirect) {
        // Long enough to have come here for a while, not only past it. Reading a DM is where a call is likely
        // next, so the stack is built then rather than at startup.
        if (!sessionLive || activeRoomId.isBlank() || !activeRoomIsDirect) return@LaunchedEffect
        delay(500)
        // Off the main thread, and a failure only means the call is built when it is actually started.
        try {
            withContext(Dispatchers.IO) { repository.callSession().prepare() }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("SendApp", "Calls could not be got ready", failure)
        }
    }
    // Whichever account it is with: the way back to it stays when another one is shown.
    val callInProgress by CallInProgress.session.collectAsState()
    val runningCall = (callInProgress ?: callSession)?.controller?.state?.collectAsState()?.value
    // Labels may change on another device, bridges with a conversation: asked for while Send is in front, sooner when conversations come or go.
    val inFront = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(sessionLive, inFront, remember(rooms) { conversationSetKey(rooms) }) {
        if (sessionLive && inFront) repository.roomMarks.follow()
    }
    val callNotices = remember { androidx.compose.material3.SnackbarHostState() }
    LaunchedEffect(callSession) {
        callSession?.notices?.collect { callNotices.showSnackbar(it) }
    }
    // With a live session: UnifiedPush registration (or the background-sync fallback) and, once after the
    // first sign-in, an explanation before Android's notification permission prompt.
    LaunchedEffect(sessionLive) {
        if (!sessionLive) return@LaunchedEffect
        // Distributor questions, preferences and WorkManager's first start: none of it belongs before the list.
        val accountContext = AccountContext.of(activity)
        try {
            withContext(Dispatchers.IO) { PushRegistration.start(accountContext) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Push registration failing must not take the conversation list (or the prompt below) with it.
            android.util.Log.w("SendApp", "Push could not be registered", failure)
        }
        if (!notificationsAllowed(activity) && !notificationPermissionPrompted(activity)) showNotificationPrompt = true
    }
    // Read receipts follow the conversation the user is looking at.
    val conversationOnScreen = activeRoomId.takeIf {
        it.isNotBlank() && timeline != null && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    }
    val onScreen = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(sessionLive, onScreen) { if (sessionLive && onScreen) repository.followChatSettings() }
    // What was read elsewhere while the app was away, or here just now, needs no notification.
    LaunchedEffect(rooms, onScreen) { if (sessionLive && onScreen) repository.clearReadNotifications() }
    val conversationShown = activeRoomId.takeIf { it.isNotBlank() && timeline != null }
    LaunchedEffect(conversationShown, openThread) { activity.showConversation(conversationShown, openThread) }
    // Opened from another account's list, where the locked conversations were open: they stay so until it shows here.
    val opening = activity.pendingConversation.value?.takeIf { lock.conversationsOpen }
    LaunchedEffect(activeRoomId, lockedListOpen, opening) {
        activity.gate.showing(activeRoomId.ifBlank { opening.orEmpty() }.takeIf { it.isNotBlank() }?.let { accountKey(repository.accountId, it) }, lockedListOpen)
        if (!lock.conversationsOpen) showLockedList = false
    }
    val timelineMessages by repository.messages.collectAsState()
    val messages = rememberBridgeNotes(
        repository, activeRoomId,
        rememberSendStatuses(repository, activeRoomId, timelineMessages, lifecycleState.isAtLeast(Lifecycle.State.RESUMED)),
    )
    var liveShares by remember { mutableStateOf(emptyList<LiveShare>()) }
    var canShareLive by remember { mutableStateOf(false) }
    LaunchedEffect(room) {
        liveShares = emptyList()
        canShareLive = false
        val current = room ?: return@LaunchedEffect
        // The rules of a room joined a moment ago may still be on their way.
        launch {
            for (attempt in 0 until 5) {
                try {
                    canShareLive = repository.canShareLiveLocation(current)
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (unknown: Exception) {
                    delay(2_000L shl attempt)
                }
            }
        }
        try {
            repository.liveShares(current).collect { liveShares = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("SendApp", "Live locations are unavailable", failure)
        }
    }
    // Opening a conversation (and every new arrival while it is open) sends a read receipt so unread badges clear.
    // The repository coalesces a burst into one trailing receipt and holds it past this effect, so leaving right
    // after opening cannot cancel it mid-request and leave the badge stuck.
    val latestMessageId = messages.lastOrNull()?.id
    var atNewest by remember(activeRoomId) { mutableStateOf(true) }
    LaunchedEffect(conversationOnScreen, latestMessageId, openThread, atNewest) {
        val current = timeline ?: return@LaunchedEffect
        // Behind a thread nobody sees it.
        // Nor what arrived below what is on screen. A conversation with nothing to show is read by opening it.
        if (conversationOnScreen == null || openThread != null || !atNewest) return@LaunchedEffect
        repository.markAsRead(current, activeRoomId)
    }
    // A receipt still held goes when the app is left, not later for whatever has arrived by then.
    LaunchedEffect(onScreen) { if (!onScreen && activeRoomId.isNotEmpty()) repository.flushReadReceipt(activeRoomId) }
    // The activity's, not the composition's: what is being sent goes on while another account, or the lock screen, shows.
    val scope = activity.lifecycleScope
    val typingUsers by repository.typingUsers.collectAsState()
    // Typing notices follow the open conversation's draft: typing while it has text, stopped once it is empty
    // (sent or cleared) or after a few idle seconds. The SDK only sends a notice when the state changes or
    // the previous one is about to expire.
    val activeDraft = drafts[activeRoomId].orEmpty()
    /** The draft a conversation opened with: text waiting there isn't being typed. */
    var draftOnOpen by remember { mutableStateOf("") }
    LaunchedEffect(room, conversationOnScreen, activeDraft) {
        val current = room ?: return@LaunchedEffect
        val typing = conversationOnScreen != null && activeDraft.isNotBlank() && activeDraft != draftOnOpen
        repository.setTyping(current, typing)
        if (typing) {
            delay(TYPING_IDLE_MILLIS)
            repository.setTyping(current, false)
        }
    }
    val pins = rememberPinActions(repository, room, timeline, onError = { error = it })
    /** Messages picked for forwarding (one from the long-press menu, several from "Select more"). */
    var forwarding by remember { mutableStateOf<List<MatrixMessage>?>(null) }
    /** The thread they are from; null for the conversation itself. */
    var forwardingFrom by remember { mutableStateOf<Timeline?>(null) }
    val threads = rememberThreadActions(repository, room, timeline, activeRoomId, messages, recheck = activity.resumes.intValue, open = { openThread = it })
    val decryptionActionLabel = when {
        verificationState == VerificationState.UNVERIFIED -> str(R.string.verify_this_device)
        recoveryState == RecoveryState.INCOMPLETE -> str(R.string.enter_recovery_key)
        else -> null
    }
    // Wide windows (tablets, unfolded foldables) show the list beside the open conversation; see AdaptiveScreenHost.
    // A bubble is one conversation on one pane, whatever its window size.
    val paneWidth = if (activity.bubble) null else listPaneWidth()
    // Each window (the app, an expanded bubble) claims its conversation's timeline when it comes to the front:
    // the repository follows one timeline at a time, so the window in front is the one that is live.
    LaunchedEffect(activity.resumes.intValue) {
        val current = timeline ?: return@LaunchedEffect
        val currentRoom = room ?: return@LaunchedEffect
        if (!repository.isObserving(current)) {
            repository.observeTimeline(current)
            repository.observeTyping(currentRoom)
        }
    }
    val twoPane = paneWidth != null
    /**
     * Beside the list, full-width pages (Settings, Archived, …) give way when a conversation opens so it shows; on
     * one pane they only step aside while it is open (see their visibility below).
     */
    fun showConversationBesideList() {
        if (twoPane) {
            showSettings = false; showDevices = false; showProfile = false; showRequests = false; showArchived = false; showBlocked = false; showTrash = false; showSnoozed = false
            showPrivacy = false; showLockedList = false
        }
    }
    /** Unread messages in the open conversation when it was opened; its "Unread" line marks the first of them. */
    var unreadOnOpen by remember { mutableStateOf(0) }
    val opener = remember { ConversationOpener() }
    /** Tap → shown → first messages, logged: the shell at the tap, the first messages behind it. */
    val openTimings = remember { OpenTimings { android.os.SystemClock.elapsedRealtime() } }
    /**
     * The conversation a tap is opening, shown from its row in the tap's own frame while the gate,
     * drafts, openRoom and the timeline run behind it ([OpeningShell]); null once it is on screen,
     * failed, or was backed out of. The token of the last shell backed out of, whose open must not
     * show its conversation after all.
     */
    var openingShell by remember { mutableStateOf<OpeningShell?>(null) }
    var dismissedShellToken by remember { mutableLongStateOf(0L) }
    var nextShellToken by remember { mutableLongStateOf(0L) }
    LaunchedEffect(messages, activeRoomId) {
        openTimings.firstMessages(activeRoomId, messages.size)?.let { android.util.Log.i("Send", it) }
    }
    /**
     * Opens [roomId] (encrypted rooms only); title and kind come from the list when known, else from the SDK. What is
     * returned is that conversation, whichever one shows by then.
     */
    suspend fun openConversation(roomId: String, title: String?, direct: Boolean?, shellToken: Long? = null): Triple<Room, Timeline, Boolean> = opener.open(
        load = {
            activity.gate.requireOpen(accountKey(repository.accountId, roomId))
            repository.loadDrafts()
            val selectedRoom = repository.openRoom(roomId)
            Triple(selectedRoom, repository.timeline(selectedRoom), direct ?: repository.isDirectRoom(selectedRoom))
        },
        follow = { (selectedRoom, selectedTimeline) ->
            repository.observeTimeline(selectedTimeline)
            repository.observeTyping(selectedRoom)
        },
        show = { (selectedRoom, selectedTimeline, isDirect) ->
            // Backed out of while its shell showed: the conversation does not appear after all.
            // (Its timeline is followed already; nothing reads it, and the next open re-follows.)
            if (shellWasDismissed(shellToken, dismissedShellToken)) return@open
            openingShell = shellAfterShown(openingShell, roomId)
            room = selectedRoom
            timeline = selectedTimeline
            historyStartReached = false
            openThread = null
            threadJump = null
            // What was being written here, also before Send was last closed or in its bubble.
            draftOnOpen = repository.drafts.value[roomId].orEmpty()
            drafts = drafts + (roomId to draftOnOpen)
            draftMovedAway -= roomId
            unreadOnOpen = rooms.firstOrNull { it.id == roomId }?.unreadCount ?: 0
            openTimings.shown(roomId)?.let { android.util.Log.i("Send", it) }
            activeRoomId = roomId
            roomTitle = title ?: selectedRoom.displayName().orEmpty().ifBlank { roomId }
            activeRoomIsDirect = isDirect
            showConversationBesideList()
        },
    )
    /** The message to show once its conversation is open, from a search or a reminder: room ID to event ID. */
    var jumpTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    // Notification tap or conversation shortcut: open that conversation once the session is live.
    val requestedConversation = activity.pendingConversation.value
    LaunchedEffect(sessionLive, requestedConversation) {
        val roomId = requestedConversation ?: return@LaunchedEffect
        if (!sessionLive) return@LaunchedEffect
        activity.pendingMessage.value?.let { jumpTarget = roomId to it }
        activity.pendingMessage.value = null
        try {
            if (roomId != activeRoomId || timeline == null) {
                val known = rooms.firstOrNull { it.id == roomId }
                openConversation(roomId, known?.name, known?.direct)
                error = ""
            }
            // A notification about the conversation itself leaves the thread that was open.
            if (activeRoomId == roomId) openThread = activity.pendingThread.value
            activity.pendingThread.value = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: str(R.string.conversation_could_not_be_opened)
            if (activity.pendingCall.value?.run { outgoing && this.roomId == roomId } == true) activity.pendingCall.value = null
        } finally {
            // Cleared only once handled: clearing the key earlier would cancel this effect mid-open.
            if (activity.pendingConversation.value == roomId) activity.pendingConversation.value = null
        }
    }
    /** Runs a list or star action; a failure is reported above the conversation list. */
    fun listAction(failure: String, action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: Exception) {
                error = problem.message ?: failure
            }
        }
    }
    val openFromList: (MatrixRoom) -> Unit = open@{ selected ->
        openTimings.tap(selected.id)
        if (jumpTarget?.first != selected.id) jumpTarget = null
        // Beside the list the open conversation's row (in the list or Archived) just shows it as it is.
        if (selected.id == activeRoomId && timeline != null) {
            showConversationBesideList()
            return@open
        }
        // The shell, in this frame: the conversation as its row knows it, while the gate, drafts,
        // openRoom and the timeline run behind it. A locked conversation the gate has not opened
        // gets none — nothing of it shows before the unlock, as before.
        val shell = openingShellFor(
            selected,
            mayShow = lock.mayShow(accountKey(repository.accountId, selected.id)),
            draft = drafts[selected.id].orEmpty(),
            token = ++nextShellToken,
        )
        openingShell = shell
        if (shell != null) openTimings.shown(selected.id)?.let { android.util.Log.i("Send", it) }
        scope.launch {
            error = ""
            try {
                openConversation(selected.id, selected.name, selected.direct, shellToken = shell?.token)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Only this tap's shell goes; a newer tap's is not this failure's to clear.
                if (shell != null) openingShell = shellAfterFailure(openingShell, shell.token)
                error = failure.message ?: str(R.string.conversation_could_not_be_opened)
            }
        }
    }
    /** Leaves the open conversation for the list; in a bubble, closes the bubble's window instead. */
    fun closeConversation() {
        room?.let { left -> repository.setTyping(left, false) }
        // Settle a coalesced read receipt now rather than when its quiet spell runs out.
        if (activeRoomId.isNotEmpty()) repository.flushReadReceipt(activeRoomId)
        if (activity.bubble) {
            activity.finish()
            return
        }
        openThread = null; threadJump = null
        openingShell = null
        room = null; timeline = null; activeRoomId = ""; roomTitle = ""; activeRoomIsDirect = false; error = ""
    }
    // New chat asked for outside the app: it opens over the conversation list.
    val newChatRequested = activity.pendingNewChat.value
    LaunchedEffect(sessionLive, newChatRequested) {
        if (!sessionLive || !newChatRequested) return@LaunchedEffect
        showAccount = false; showSecurity = false
        showSettings = false; showDevices = false; showProfile = false; showRequests = false; showArchived = false; showBlocked = false; showTrash = false; showSnoozed = false
        showPrivacy = false; showLockedList = false
        if (!twoPane && timeline != null) closeConversation()
    }
    // "Message on Samtal" in the contacts app: the chat there is, or New chat with them filled in.
    val contactRequested = activity.pendingContact.value
    LaunchedEffect(sessionLive, contactRequested) {
        val userId = contactRequested ?: return@LaunchedEffect
        if (!sessionLive) return@LaunchedEffect
        val chat = chatOfContact(userId, repository.accountId, AccountRegistry.get(activity).state.value.accounts.map { it.id }) { accountId, person ->
            // Another account's session may not be open yet.
            MatrixRepository.forAccount(activity, accountId).takeIf { it.restore() }?.existingDirectRoom(person)
        }
        if (chat != null) activity.openConversationOf(chat.first, chat.second)
        else {
            activity.pendingNewChatWith = userId
            activity.pendingNewChat.value = true
        }
        // Cleared only once handled, as clearing it ends this.
        activity.pendingContact.value = null
    }
    // Search, Settings or its notifications page, asked for outside the app or with a key.
    val placeRequested = activity.pendingPlace.value
    LaunchedEffect(sessionLive, placeRequested) {
        if (!sessionLive || placeRequested == null) return@LaunchedEffect
        showAccount = false; showSecurity = false; showNotifications = false
        showSettings = false; showDevices = false; showProfile = false; showRequests = false; showArchived = false; showBlocked = false; showTrash = false; showSnoozed = false
        showPrivacy = false; showLockedList = false
        if (!twoPane && timeline != null) closeConversation()
        // The list takes these from here.
        if (placeRequested == Place.Search || placeRequested == Place.NewCall) return@LaunchedEffect
        when (placeRequested) {
            Place.Chats -> Unit
            Place.Profile -> showProfile = true
            Place.Security -> showSecurity = true
            Place.SignOut -> { signOutError = ""; showSignOut = true }
            else -> showSettings = true
        }
        showNotifications = placeRequested == Place.Notifications
        activity.pendingPlace.value = null
    }
    // A message request's notification: the requests open over the conversation list.
    val requestsRequested = activity.pendingRequests.value
    LaunchedEffect(sessionLive, requestsRequested) {
        if (!sessionLive || !requestsRequested) return@LaunchedEffect
        showAccount = false; showSecurity = false
        showSettings = false; showDevices = false; showProfile = false; showArchived = false; showBlocked = false; showTrash = false; showSnoozed = false
        showPrivacy = false; showLockedList = false
        if (timeline != null) closeConversation()
        showRequests = true
        activity.pendingRequests.value = false
    }
    val allRequests by repository.messageRequests.collectAsState()
    val messageRequests = remember(allRequests, ignoredUsers) { openRequests(allRequests, ignoredUsers) }
    val requestsInLists = unified?.requests ?: messageRequests
    /** An invitation back into a locked conversation waits in the list of those. */
    val listedRequests = remember(requestsInLists, lockedInLists) { requestsInLists.filterNot { it.roomId in lockedInLists } }
    val requestActions = remember(repository) {
        MessageRequestActions(
            accept = { request ->
                error = ""
                listAction(str(R.string.the_invitation_could_not_be_accepted)) {
                    repository.acceptRequest(request.roomId)
                    // It opens once sync has brought the conversation.
                    val joined = withTimeoutOrNull(REQUEST_SYNC_MS) { repository.joinedRooms.first { list -> list.any { it.id == request.roomId } } }
                    if (joined != null) {
                        openConversation(request.roomId, null, request.direct)
                        showRequests = false
                    }
                }
            },
            decline = { request -> listAction(str(R.string.the_invitation_could_not_be_declined)) { repository.declineRequest(request.roomId) } },
            block = { request, report ->
                request.inviterId?.let { userId -> listAction(str(R.string.could_not_be_blocked, userId)) { repository.blockRequest(request.roomId, userId, report) } }
            },
        )
    }
    // Archive, pin, unread and delete are tags/flags/membership on each room; block is the account's ignore list.
    // Beside the list, archiving, deleting or blocking the open conversation there closes it, as from its details.
    val listActions = remember(repository) {
        ConversationListActions(
            setArchived = { picked, archived ->
                listAction(if (archived) str(R.string.conversation_could_not_be_archived) else str(R.string.conversation_could_not_be_unarchived)) {
                    repository.setArchived(picked.map { it.id }, archived)
                }
                if (archived && picked.any { it.id == activeRoomId }) closeConversation()
            },
            setPinned = { picked, pinned ->
                listAction(if (pinned) str(R.string.conversation_could_not_be_pinned) else str(R.string.conversation_could_not_be_unpinned)) {
                    repository.setPinned(picked.map { it.id }, pinned)
                }
            },
            setUnread = { picked, unread ->
                listAction(if (unread) str(R.string.conversation_could_not_be_marked_unread) else str(R.string.conversation_could_not_be_marked_read)) {
                    repository.setMarkedUnread(picked.map { it.id }, unread)
                }
            },
            setMuted = { picked, muted ->
                listAction(if (muted) str(R.string.conversation_could_not_be_muted) else str(R.string.conversation_could_not_be_unmuted)) {
                    repository.setRoomsMuted(picked.map { it.id }, muted)
                }
            },
            setMutedUntil = { picked, until ->
                listAction(if (until != null) str(R.string.conversation_could_not_be_muted) else str(R.string.conversation_could_not_be_unmuted)) {
                    repository.setMutedUntil(picked.map { it.id }, until)
                }
            },
            labels = LabelActions(
                set = { picked, add, remove -> listAction(str(R.string.the_labels_could_not_be_changed)) { repository.roomMarks.setLabels(picked.map { it.id }, add, remove) } },
                change = { tag, settings -> listAction(str(R.string.the_label_could_not_be_changed)) { repository.roomMarks.setLabelSettings(tag, settings) } },
                rename = { tag, name -> listAction(str(R.string.the_label_could_not_be_renamed)) { repository.roomMarks.renameLabel(tag, name) } },
                delete = { tag -> listAction(str(R.string.the_label_could_not_be_deleted)) { repository.roomMarks.deleteLabel(tag) } },
            ),
            snooze = { picked, choice ->
                listAction(if (choice != null) str(R.string.conversation_could_not_be_snoozed) else str(R.string.conversation_could_not_be_unsnoozed)) {
                    repository.snooze(picked.map { it.id }, choice)
                }
                if (choice != null && picked.any { it.id == activeRoomId }) closeConversation()
            },
            dismissNudge = nudgeStore::dismiss,
            // Messages: Delete moves the conversation to the Trash for 30 days; the Trash deletes for good.
            delete = { picked ->
                listAction(str(R.string.conversation_could_not_be_deleted)) { repository.trashConversations(picked.map { it.id }) }
                if (picked.any { it.id == activeRoomId }) closeConversation()
            },
            block = { userId ->
                listAction(str(R.string.could_not_be_blocked, userId)) { repository.blockUser(userId) }
                if (rooms.firstOrNull { it.id == activeRoomId }?.dmUserId == userId) closeConversation()
            },
            reportSpam = spam@{ picked ->
                val userId = picked.dmUserId ?: return@spam
                listAction(str(R.string.the_conversation_could_not_be_reported)) { repository.reportSpam(picked.id, userId) }
                if (picked.id == activeRoomId) closeConversation()
            },
        )
    }
    val rowAccounts = LocalAccountChoice.current.takeIf { unified != null }
    val inboxActions = if (unified == null) listActions else remember(repository, listActions) {
        unifiedListActions(repository.accountId, listActions, account = { MatrixRepository.forAccount(activity, it) }, RepositoryOperations, ::listAction)
    }
    /** Carries out [action] for each account with its part of [picked]. */
    fun forEachAccount(picked: List<MatrixRoom>, failure: String, action: suspend MatrixRepository.(List<String>) -> Unit) {
        val parts = if (unified == null) mapOf(repository.accountId to picked) else roomsByAccount(picked)
        parts.forEach { (id, part) -> listAction(failure) { MatrixRepository.forAccount(activity, id).action(part.map { it.id }) } }
    }
    fun openFromInbox(selected: MatrixRoom, eventId: String? = null) {
        val (accountId, roomId) = if (unified == null) repository.accountId to selected.id else splitAccountKey(selected.id)
        if (accountId == repository.accountId) {
            if (eventId != null) jumpTarget = roomId to eventId
            // A row for several accounts says what all of them have; this is the one it opens in.
            openFromList((rooms.firstOrNull { it.id == roomId } ?: selected).copy(id = roomId, alsoIn = emptyList()))
        } else {
            showArchived = false; showRequests = false; showTrash = false; showSnoozed = false; showLockedList = false
            activity.openConversationOf(accountId, roomId, eventId)
        }
    }
    /** One row for a room that several accounts are in, in the lists of all accounts. */
    fun together(listed: List<MatrixRoom>) = if (rowAccounts == null) listed else oneRowPerRoom(listed, rowAccounts.sendAs)
    val inboxRequestActions = if (unified == null) requestActions else remember(repository) {
        /** The account a request was sent to, and the request as it knows it. */
        fun MessageRequest.own() = splitAccountKey(roomId).let { (id, room) -> MatrixRepository.forAccount(activity, id) to copy(roomId = room) }
        MessageRequestActions(
            accept = { keyed ->
                val (invited, request) = keyed.own()
                if (invited === repository) requestActions.accept(request) else listAction(str(R.string.the_invitation_could_not_be_accepted)) {
                    invited.acceptRequest(request.roomId)
                    val joined = withTimeoutOrNull(REQUEST_SYNC_MS) { invited.joinedRooms.first { list -> list.any { it.id == request.roomId } } }
                    if (joined != null) {
                        showRequests = false
                        activity.openConversationOf(invited.accountId, request.roomId)
                    }
                }
            },
            decline = { keyed -> keyed.own().let { (invited, request) -> listAction(str(R.string.the_invitation_could_not_be_declined)) { invited.declineRequest(request.roomId) } } },
            block = { keyed, report ->
                val (invited, request) = keyed.own()
                request.inviterId?.let { userId -> listAction(str(R.string.could_not_be_blocked, userId)) { invited.blockRequest(request.roomId, userId, report) } }
            },
        )
    }
    var identityNotice by remember { mutableStateOf<IdentityNotice?>(null) }
    // Unencrypted rooms aren't subscribed to (see identityNotices); if this one becomes encrypted while
    // it is open, the list entry flipping is what starts following its identities.
    val openEncrypted = rooms.firstOrNull { it.id == activeRoomId }?.encrypted
    LaunchedEffect(room, openEncrypted) {
        identityNotice = null
        val open = room ?: return@LaunchedEffect
        repository.identityNotices(open)
            .catch { android.util.Log.w("SendApp", "Identity changes are not followed", it) }
            .collect { identityNotice = it.firstOrNull() }
    }
    // Conversation details act on the open room; archive, delete and blocking the DM's person return to the list.
    val canVerifyPeople = verificationState == VerificationState.VERIFIED
    val activeRoomLocked = activeRoomId in ownLocked
    val detailsActions = remember(activeRoomId, canVerifyPeople, activeRoomLocked) {
        val roomId = activeRoomId
        if (roomId.isBlank()) null else ConversationDetailsActions(
            load = { repository.roomDetails(roomId) },
            loadIdentifiers = { userId -> repository.bridgeIdentifiersFor(userId) },
            openShared = { repository.openSharedContent(roomId) },
            setNotifications = { level -> repository.setRoomNotifications(roomId, level) },
            invite = { userId -> repository.inviteToRoom(roomId, userId) },
            rename = { name -> repository.renameRoom(roomId, name) },
            setTopic = { topic -> repository.setRoomTopic(roomId, topic) },
            setAvatar = { uri -> repository.setRoomAvatar(roomId, uri) },
            archive = {
                listAction(str(R.string.conversation_could_not_be_archived)) { repository.setArchived(listOf(roomId), true) }
                closeConversation()
            },
            delete = {
                listAction(str(R.string.conversation_could_not_be_deleted)) { repository.trashConversations(listOf(roomId)) }
                closeConversation()
            },
            block = { userId ->
                listAction(str(R.string.could_not_be_blocked, userId)) { repository.blockUser(userId) }
                if (rooms.firstOrNull { it.id == roomId }?.dmUserId == userId) closeConversation()
            },
            reportSpam = { userId ->
                listAction(str(R.string.the_conversation_could_not_be_reported)) { repository.reportSpam(roomId, userId) }
                if (rooms.firstOrNull { it.id == roomId }?.dmUserId == userId) closeConversation()
            },
            leave = {
                listAction(str(R.string.the_group_could_not_be_left)) { repository.deleteForever(listOf(roomId)) }
                closeConversation()
            },
            createGroup = { userIds -> openConversation(repository.createEncryptedGroup("", userIds), null, false) },
            verify = if (canVerifyPeople) ({ userId -> scope.launch { repository.requestUserVerification(userId) } }) else null,
            setTheme = { look -> listAction(str(R.string.the_chat_theme_could_not_be_saved)) { repository.setChatLook(roomId, look) } },
            wallpaperPhotos = repository.wallpaperPhotos,
            setTranslate = { offer -> listAction(str(R.string.the_translation_setting_could_not_be_saved)) { repository.setTranslateOffer(roomId, offer) } },
            muteUntil = { until ->
                listAction(if (until != null) str(R.string.conversation_could_not_be_muted) else str(R.string.conversation_could_not_be_unmuted)) { repository.setMutedUntil(listOf(roomId), until) }
            },
            snooze = { choice ->
                listAction(if (choice != null) str(R.string.conversation_could_not_be_snoozed) else str(R.string.conversation_could_not_be_unsnoozed)) { repository.snooze(listOf(roomId), choice) }
                if (choice != null) closeConversation()
            },
            lock = if (activity.bubble) null else ConversationLock(activeRoomLocked) { locked -> activity.gate.changeConversation(accountKey(repository.accountId, roomId), locked) },
            message = { userId ->
                scope.launch {
                    error = ""
                    try {
                        openConversation(repository.directRoomWith(userId), null, true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        error = failure.message ?: str(R.string.conversation_could_not_be_opened)
                    }
                }
            },
        )
    }
    fun signOut(serverSide: Boolean) {
        signingOut = true
        signOutError = ""
        scope.launch {
            try {
                repository.logout(serverSide)
                // Back to the sign-in hero with nothing from the old session left in UI state.
                showSignOut = false
                showNotifications = false
                showSecurity = false
                showSettings = false
                showProfile = false
                showDevices = false
                showPrivacy = false
                showLockedList = false
                activity.security(repository.accountId).clear()
                room = null
                timeline = null
                activeRoomId = ""
                roomTitle = ""
                activeRoomIsDirect = false
                drafts = emptyMap()
                notice = ""
                error = ""
                homeserver = ""
                user = ""
                password = ""
                recoveryKey = ""
                keyFromManager = ""
                keyToSave = null
                signedIn = false
                activity.pendingShare.value = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                signOutError = failure.message ?: str(R.string.your_homeserver_couldnt_be_reached)
            } finally {
                signingOut = false
            }
        }
    }
    /** Signed in is signed in: a wrong key says so on the list, where Security takes another one. */
    fun unlockWithGivenKey() {
        val key = recoveryKey
        recoveryKey = ""
        if (key.isBlank()) return
        notice = str(R.string.unlocking_your_earlier_messages)
        scope.launch {
            try {
                repository.recoverAfterSignIn(key)
                notice = ""
                if (key != keyFromManager) keyToSave = key
                keyFromManager = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                notice = ""
                error = str(R.string.youre_signed_in_but_your_earlier_messages, recoveryFailure(key, failure))
            }
        }
    }
    val qrScanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val payload = result.contents
        if (payload.isNullOrBlank()) {
            error = str(R.string.qr_scanning_was_cancelled)
        } else {
            error = ""
            activeJob = scope.launch {
                try {
                    repository.qrLogin(scannedBytes(result.originalIntent, payload)) { step -> scope.launch { if (activeJob?.isActive == true) qrSignIn = step } }
                    // The other device handed over the keys themselves.
                    recoveryKey = ""
                    signedIn = true
                    repository.startSync()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = qrSignInFailure(failure)
                } finally {
                    qrSignIn = null
                }
            }
        }
    }
    val requestCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            qrScanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt(str(R.string.scan_the_matrix_login_qr_code)).setBeepEnabled(false))
        } else error = str(R.string.camera_permission_is_required_to_scan_a)
    }

    LaunchedEffect(repository, activity.ssoCallback.value) {
        val callback = activity.ssoCallback.value ?: return@LaunchedEffect
        // Of an account that is giving way to the one that asked.
        if (repository.accountId != activity.shownAccountId) return@LaunchedEffect
        // Answered once, by the account that asked: another one shown later must not try it again.
        activity.ssoCallback.value = null
        if (signedIn) return@LaunchedEffect
        waitingForSso = false
        activeJob = scope.launch {
            try {
                repository.finishSsoLogin(callback.toString())
                signedIn = true
                repository.startSync()
                unlockWithGivenKey()
            } catch (failure: Exception) {
                repository.cancelSsoLogin()
                error = failure.message ?: str(R.string.sso_sign_in_was_cancelled_or_could)
            }
        }
    }

    LaunchedEffect(repository) {
        // Back from another account: the session is open, and what was being written is with the repository.
        val open = repository.account.value != null
        loading = !open
        try {
            signedIn = repository.restore()
            if (signedIn) {
                repository.startSync()
                if (opener.asked > 0 || activity.pendingConversation.value != null) {
                    // Another conversation was asked for: this one isn't opened again, but that one may show already.
                    if (timeline == null) activeRoomId = ""
                } else if (activeRoomId.isNotBlank()) {
                    val restoredId = activeRoomId
                    if (open) drafts = drafts + (restoredId to repository.drafts.value[restoredId].orEmpty())
                    draftMovedAway -= restoredId
                    val (restoredRoom) = opener.open(
                        load = { repository.openRoom(restoredId).let { it to repository.timeline(it) } },
                        follow = { (restored, restoredTimeline) ->
                            repository.observeTimeline(restoredTimeline)
                            repository.observeTyping(restored)
                        },
                        show = { (restored, restoredTimeline) ->
                            room = restored
                            timeline = restoredTimeline
                            historyStartReached = false
                        },
                    )
                    val direct = repository.isDirectRoom(restoredRoom)
                    if (activeRoomId == restoredId) activeRoomIsDirect = direct
                }
            }
        } catch (failure: Exception) {
            error = failure.message ?: str(R.string.could_not_restore_the_matrix_session)
        } finally { loading = false }
    }

    val avatarLoader: AvatarLoader? = remember(sessionLive) { if (sessionLive) repository::avatarBitmap else null }
    // Like the avatar loader, only with a live session: signed out, previews load as before rather than
    // asking a client that isn't there (and falling back) for every picture.
    val mediaPreviewLoader: MediaLoader? = remember(sessionLive) { if (sessionLive) { source, name -> repository.mediaPreviewFile(source, name) } else null }
    val mediaThumbnailLoader: MediaThumbnailLoader? = remember(sessionLive) { if (sessionLive) repository::mediaPreviewFile else null }
    androidx.compose.runtime.CompositionLocalProvider(LocalAvatarLoader provides avatarLoader, LocalStreetMaps provides (streetMaps && rememberPreviewsMayDownload()), LocalMediaPreviewLoader provides mediaPreviewLoader, LocalMediaThumbnailLoader provides mediaThumbnailLoader) {
    Box(Modifier.fillMaxSize()) {
    ReturnToCallHost(call = runningCall, onReturn = activity::showCall) { overlayModifier ->
    Surface(Modifier.fillMaxSize().then(overlayModifier), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        // Messages' fragment-style open/close transitions between top-level screens; the conversation's avatar and
        // name travel between its list row and its header.
        // A shell is the conversation screen already: the transition starts at the tap, and the
        // real conversation replaces the shell in place when it lands, with no second transition.
        val shell = openingShell?.takeIf { it.roomId != activeRoomId }
        val screen = when {
            loading -> 0
            !signedIn -> 1
            room != null && timeline != null -> 3
            shell != null -> 3
            else -> 2
        }
        // Closing clears the active room at once; the leaving conversation keeps its room's name, avatar and shared
        // element keys through the close transition.
        val shownRoomId = remember { mutableStateOf(activeRoomId) }.apply { if (activeRoomId.isNotBlank()) value = activeRoomId }.value
        val shownTitle = remember { mutableStateOf(roomTitle) }.apply { if (roomTitle.isNotBlank()) value = roomTitle }.value
        // The open conversation's entry in the list, found once: each of the dozen things below that asks
        // about it used to scan every conversation for it, on every recomposition (a keystroke in the
        // composer recomposes this). The same for the sets handed to the conversation screen.
        val shownRoom = remember(rooms, shownRoomId) { rooms.firstOrNull { it.id == shownRoomId } }
        val activeRoom = remember(rooms, activeRoomId) { rooms.firstOrNull { it.id == activeRoomId } }
        val earlierRoom = remember(rooms, shownRoom, shownRoomId) { shownRoom?.movedFrom?.let { from -> rooms.firstOrNull { it.id == from && it.movedTo == shownRoomId } } }
        val remindedIds = remember(reminders) { reminders.mapTo(HashSet()) { it.eventId } }
        val starredIds = remember(starredEvents, activeRoomId) { starredEvents[activeRoomId].orEmpty().toSet() }
        val starredRoomIds = remember(starredEvents) { starredEvents.filterValues { it.isNotEmpty() }.keys }
        val accountChoice = LocalAccountChoice.current
        val signedInIds = accountChoice?.takeIf { it.several && !activity.bubble }?.entries.orEmpty().map { it.id }
        val inThisRoom by remember(signedInIds, shownRoomId, lockRules.lockedRooms) {
            accountsInRoom(signedInIds.map { MatrixRepository.forAccount(activity, it) }, shownRoomId, lockRules.lockedRooms, current = repository.accountId)
        }.collectAsState(emptyList())
        val senders = if (inThisRoom.size < 2) null else SenderChoice(inThisRoom) { accountId, typed ->
            val roomId = shownRoomId
            settings.setSendAs(roomId, accountId)
            // From now, not from when the switch lands: the leaving conversation keeps its draft on the way
            // out, and the moved text must not come back here with it.
            draftMovedAway += roomId
            scope.launch {
                try {
                    // What was typed goes along, over a draft that waits there; it doesn't stay here as well.
                    val other = MatrixRepository.forAccount(activity, accountId)
                    other.loadDrafts()
                    if (typed.isNotBlank()) other.setDraft(roomId, typed)
                    repository.setDraft(roomId, "")
                    drafts = drafts + (roomId to "")
                    closeConversation()
                    activity.openConversationOf(accountId, roomId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // The text stays here after all.
                    draftMovedAway -= roomId
                    repository.setDraft(roomId, drafts[roomId].orEmpty())
                    error = failure.message ?: str(R.string.conversation_could_not_be_opened)
                }
            }
        }
        var following by remember { mutableStateOf<String?>(null) }
        val moved = if (shownRoom?.movedTo == null) null else MovedActions(going = following == shownRoomId) {
            val from = shownRoomId
            following = from
            error = ""
            scope.launch {
                try {
                    val to = repository.followMove(from)
                    // Unless they went elsewhere while it was joining.
                    if (activeRoomId == from) openConversation(to, rooms.firstOrNull { it.id == to }?.name, null)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = failure.message ?: str(R.string.the_new_conversation_could_not_be_opened)
                } finally {
                    if (following == from) following = null
                }
            }
        }
        // The conversation list: the list screen on one pane, the start pane beside the conversation on two.
        // Calls break per account, so the list warns about any of them, not only the one shown.
        val signedInAccounts by AccountRegistry.get(activity).state.collectAsState()
        val others = signedInAccounts.accounts.filter { it.id != repository.accountId }.map { other ->
            key(other.id) {
                val its = remember { MatrixRepository.forAccount(activity, other.id) }
                Triple(other.id, its.verificationState.collectAsState().value, its.account.collectAsState().value?.userId)
            }
        }
        val unverified = others.firstOrNull { callsNeedVerification(it.second) }
        val otherUnverified = unverified?.first
        val otherUnverifiedUser = unverified?.third
        val conversationList: @Composable () -> Unit = {
            if (activity.bubble) BubbleOpeningPane(error = error, onClose = { activity.finish() })
            else androidx.compose.runtime.CompositionLocalProvider(LocalRowAccounts provides rowAccounts) { HomeScreen(
                rooms = remember(listedRooms, keptDrafts, activeRoomId, unified) {
                    if (unified == null) withDrafts(listedRooms, keptDrafts, openRoomId = activeRoomId)
                    else withDrafts(listedRooms, unified.drafts, openRoomId = accountKey(repository.accountId, activeRoomId))
                },
                messageRequests = listedRequests,
                onRoomsShown = { shown ->
                    if (unified == null) repository.showRooms(shown)
                    else {
                        val parts = shown.map(::splitAccountKey).groupBy({ it.first }, { it.second })
                        MatrixRepository.accountRepositories(activity).forEach { it.showRooms(parts[it.accountId].orEmpty()) }
                    }
                },
                onMessageRequests = { showRequests = true },
                newChatRequested = newChatRequested,
                takeNewChatWith = { activity.pendingNewChatWith.also { activity.pendingNewChatWith = null } },
                onNewChatShown = { activity.pendingNewChat.value = false },
                searchRequested = placeRequested == Place.Search,
                onSearchShown = { activity.pendingPlace.value = null },
                newCallRequested = placeRequested == Place.NewCall,
                onNewCallShown = { activity.pendingPlace.value = null },
                onCall = { called, video ->
                    val (accountId, roomId) = if (unified == null) repository.accountId to called.id else splitAccountKey(called.id)
                    activity.callFromList(accountId, roomId, video)
                },
                mutedRoomIds = unified?.muted ?: mutedRoomIds,
                blockedUserIds = blockedInLists,
                trashedRoomIds = (unified?.trashed ?: trashed).keys,
                groups = listGroups,
                listActions = inboxActions,
                swipeActions = swipeActions,
                mutedForNowIds = mutedForNowIds,
                starredRoomIds = unified?.starred ?: starredRoomIds,
                openMessageSearch = if (unified == null) repository::openMessageSearch else ({
                    UnifiedMessageSearch.open(MatrixRepository.accountRepositories(activity).associate { it.accountId to it::openMessageSearch })
                }),
                onOpenMessage = { found, hit -> openFromInbox(found, hit.eventId) },
                onOpen = { openFromInbox(it) },
                error = error,
                notice = notice,
                creatingDirectRoom = creatingRoom,
                people = remember(repository, unified == null) {
                    // The list of one account keeps to whom that one knows.
                    fun accounts() = if (unified == null) listOf(repository) else MatrixRepository.accountRepositories(activity)
                    PeopleSource(
                        known = knownPeople(activity.applicationContext, accounts()),
                        search = { typed -> searchDirectories(accounts(), typed) },
                        open = { accountId, roomId, name ->
                            openFromInbox(MatrixRoom(if (unified == null) roomId else accountKey(accountId, roomId), name, encrypted = true, direct = true))
                        },
                        phone = PhoneChats(
                            bridges = {
                                val byId = accounts().associateBy { it.accountId }
                                lookUpPhoneBridges(byId.keys.toList()) { byId.getValue(it).phoneChatBridges() }
                            },
                            start = { accountId, bridge, number ->
                                error = ""
                                val (chat, arrived) = MatrixRepository.forAccount(activity, accountId).startPhoneChat(bridge, number)
                                if (arrived) {
                                    notice = ""
                                    openFromInbox(MatrixRoom(if (unified == null) chat.roomId else accountKey(accountId, chat.roomId), chat.name ?: number, encrypted = true, direct = true))
                                } else {
                                    notice = str(R.string.the_chat_was_created_shortly)
                                }
                            },
                        ),
                    )
                },
                onCreateDirectRoom = { matrixUserId, accountId ->
                    error = ""
                    notice = str(R.string.creating_encrypted_conversation)
                    creatingRoom = true
                    scope.launch {
                        try {
                            val from = accountId?.let { MatrixRepository.forAccount(activity, it) } ?: repository
                            // Never a second conversation with someone, also one that is locked, archived or in the Trash.
                            val existing = from.existingDirectRoom(matrixUserId.trim())
                            if (existing != null) {
                                notice = ""
                                openFromInbox(MatrixRoom(if (unified == null) existing else accountKey(from.accountId, existing), localPart(matrixUserId.trim()), encrypted = true, direct = true))
                            } else {
                                from.createEncryptedDirectRoom(matrixUserId)
                                notice = str(R.string.encrypted_conversation_created)
                            }
                        } catch (failure: Exception) {
                            error = failure.message ?: str(R.string.conversation_could_not_be_created)
                        } finally {
                            creatingRoom = false
                        }
                    }
                },
                onCreateGroup = { name, members, accountId ->
                    error = ""
                    notice = str(R.string.creating_encrypted_group)
                    creatingRoom = true
                    scope.launch {
                        try {
                            (accountId?.let { MatrixRepository.forAccount(activity, it) } ?: repository).createEncryptedGroup(name, members)
                            notice = str(R.string.encrypted_group_created)
                        } catch (failure: Exception) {
                            error = failure.message ?: str(R.string.group_could_not_be_created)
                        } finally {
                            creatingRoom = false
                        }
                    }
                },
                onAccount = { showAccount = true },
                onVerifyDevice = when {
                    callsNeedVerification(verificationState) -> ({ showSecurity = true })
                    otherUnverified != null -> ({ activity.startActivity(MainActivity.verifyIntent(AccountContext(activity, otherUnverified))) })
                    else -> null
                },
                verifyAccount = otherUnverifiedUser.takeIf { !callsNeedVerification(verificationState) },
                openRoomId = activeRoomId.takeIf { twoPane && it.isNotBlank() }?.let { if (unified == null) it else accountKey(repository.accountId, it) },
                listLoad = unified?.listLoad ?: ownListLoad,
            ) }
        }
        AdaptiveScreenHost(screen, paneWidth, list = conversationList) { target ->
        when (target) {
            0 -> ConnectingPane(error)
            1 -> qrSignIn?.let { step -> QrSignInPage(step, onCancel = { activeJob?.cancel(); activeJob = null }) } ?: SignInScreen(
                homeserver = homeserver,
                onHomeserver = { homeserver = it },
                user = user,
                onUser = { user = it },
                password = password,
                onPassword = { password = it },
                busy = activeJob?.isActive == true,
                error = error,
                onCancel = { activeJob?.cancel(); activeJob = null; waitingForSso = false; repository.cancelSsoLogin() },
                ssoPending = waitingForSso,
                onCancelSso = { waitingForSso = false; repository.cancelSsoLogin(); error = str(R.string.sso_sign_in_was_cancelled) },
                onQrLogin = {
                    error = ""
                    if (ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        qrScanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt(str(R.string.scan_the_matrix_login_qr_code)).setBeepEnabled(false))
                    } else requestCamera.launch(Manifest.permission.CAMERA)
                },
                onSsoLogin = {
                    error = ""
                    activeJob = scope.launch {
                        try {
                            val url = repository.beginSsoLogin(homeserver)
                            waitingForSso = true
                            CustomTabsIntent.Builder().build().launchUrl(activity, Uri.parse(url))
                        } catch (failure: Exception) {
                            waitingForSso = false
                            repository.cancelSsoLogin()
                            error = failure.message ?: str(R.string.could_not_start_sso_sign_in)
                        }
                    }
                },
                onLogin = {
                    error = ""
                    activeJob = scope.launch {
                        try {
                            repository.passwordLogin(homeserver, user, password)
                            signedIn = true
                            password = ""
                            repository.startSync()
                            unlockWithGivenKey()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = failure.message ?: str(R.string.matrix_sign_in_failed)
                        }
                    }
                },
                onLeave = onLeaveSignIn,
                recoveryKey = recoveryKey,
                onRecoveryKey = { recoveryKey = it },
                onSavedKeyUsed = { keyFromManager = it },
                findWays = repository::signInWays,
                onBeeperLogin = { token ->
                    error = ""
                    activeJob = scope.launch {
                        try {
                            repository.beeperLogin(token)
                            signedIn = true
                            repository.startSync()
                            unlockWithGivenKey()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = failure.message ?: str(R.string.matrix_sign_in_failed)
                        }
                    }
                },
            )
            // Keyed by room: beside the list another conversation can open in place of this one. The draft is the
            // shown room's, not the active one's: closing clears the active room first, and the leaving
            // conversation keeps its text (and can still keep its draft) through the close transition.
            // The shell until the conversation lands, then the conversation in its place.
            else -> if (shell != null) androidx.compose.runtime.key(shell.roomId) {
                ConversationOpeningShell(
                    shell,
                    sharedKey = if (unified == null) shell.roomId else accountKey(repository.accountId, shell.roomId),
                    onBack = {
                        // Backed out of: this tap's open must not show the conversation after all.
                        dismissedShellToken = shell.token
                        openingShell = null
                    },
                )
            } else androidx.compose.runtime.key(shownRoomId) { ChatThemed(ChatTheme.of(chatSettings[shownRoomId]?.theme)) { ConversationScreen(
                    onAtNewest = { atNewest = it },
                features = repository.roomMarks.marks.collectAsState().value.features(shownRoomId.orEmpty()),
                // The list entry follows renames (here or by others); the title from opening covers new rooms.
                title = shownRoom?.name ?: shownTitle,
                isDirect = activeRoomIsDirect,
                encrypted = shownRoom?.encrypted != false,
                callsReach = shownRoom?.callsReach != false,
                unreadCount = unreadOnOpen,
                jumpToEventId = jumpTarget?.takeIf { it.first == shownRoomId }?.second,
                onJumped = { jumpTarget = null },
                dmUserId = shownRoom?.dmUserId,
                // The row may not be a chat of two yet where the screen already is one: that is the bridge's word too.
                directByBridge = shownRoom?.matrixDirect != true,
                onResend = { message ->
                    val currentRoom = room
                    if (currentRoom != null) listAction(str(R.string.message_could_not_be_sent)) { repository.resend(currentRoom, message.id) }
                },
                senders = senders?.takeIf { shownRoomId == activeRoomId },
                moved = moved,
                leaveMessage = activity.pendingLeaveMessage.value?.takeIf { it.first == shownRoomId && shownRoomId == activeRoomId }?.second,
                onLeavingMessage = { activity.pendingLeaveMessage.value = null },
                onEarlier = earlierRoom?.let { old -> { openFromList(old) } },
                draft = drafts[shownRoomId].orEmpty(),
                onDraft = { value -> drafts = drafts + (shownRoomId to value) },
                onKeepDraft = { value ->
                    if (value.isBlank()) draftMovedAway -= shownRoomId
                    if (shownRoomId !in draftMovedAway) repository.setDraft(shownRoomId, value)
                },
                messages = messages,
                onBack = { closeConversation() },
                onSend = {},
                onSendMentioning = { replyTo, mentions ->
                    val currentRoom = room
                    val currentTimeline = timeline
                    val roomId = activeRoomId
                    val sentText = drafts[roomId].orEmpty()
                    if (currentRoom != null && currentTimeline != null && sentText.isNotBlank()) {
                        // Taken now, not once it is sent, as the captioned-photo path already did: the
                        // composer empties at the tap and the next message may be begun while this queues.
                        drafts = drafts + (roomId to "")
                        repository.setDraft(roomId, "")
                        scope.launch {
                            error = ""
                            try {
                                repository.sendText(currentTimeline, currentRoom, sentText, replyTo?.id, mentions)
                                // Recently messaged conversations are offered in the system share sheet.
                                rooms.firstOrNull { it.id == roomId }?.let { offerToShare(repository, it.id, it.name, it.dmUserId, it.avatarUrl) }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                error = failure.message ?: str(R.string.message_could_not_be_sent)
                                // What was written isn't lost: it comes back ahead of anything begun since.
                                val restored = draftAfterFailedSend(drafts[roomId].orEmpty(), sentText)
                                drafts = drafts + (roomId to restored)
                                repository.setDraft(roomId, restored)
                            }
                        }
                    }
                },
                onEdit = { message, text ->
                    val currentRoom = room
                    val currentTimeline = timeline
                    if (currentRoom != null && currentTimeline != null) scope.launch {
                        error = ""
                        try { repository.editText(currentTimeline, currentRoom, message.id, text) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { error = failure.message ?: str(R.string.message_could_not_be_edited) }
                    }
                },
                onDelete = { message ->
                    val currentRoom = room
                    val currentTimeline = timeline
                    if (currentRoom != null && currentTimeline != null) scope.launch {
                        error = ""
                        try { repository.redact(currentTimeline, currentRoom, message.id) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { error = failure.message ?: str(R.string.message_could_not_be_deleted) }
                    }
                },
                onForward = { picked -> forwardingFrom = null; forwarding = picked },
                onLoadUntil = { eventId ->
                    val currentTimeline = timeline
                    val currentRoom = room
                    if (currentTimeline != null && currentRoom != null) scope.launch {
                        try {
                            // A reply in a thread is only there.
                            val thread = repository.threadRootOf(currentRoom, eventId)
                            if (thread != null) {
                                threadJump = eventId
                                openThread = thread
                            } else if (!repository.paginateUntil(currentTimeline, eventId)) error = str(R.string.the_original_message_isnt_available)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = failure.message ?: str(R.string.older_messages_could_not_be_loaded)
                        }
                    }
                },
                typingUsers = typingUsers,
                loadLinkPreview = if (linkPreviews) repository::linkPreview else null,
                bridge = remember(repository, shownRoomId, roomMarks) { shownRoomId?.let { repository.bridgeActions(it, roomMarks.bridge(it)) } },
                onOlder = {
                    val current = timeline
                    if (current != null) scope.launch {
                        try {
                            if (repository.paginateOlder(current) && timeline === current) historyStartReached = true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            // Pages are requested by scrolling, not by a tap, so a failed page (offline, a timeline
                            // closed on leaving or signing out) is logged and asked for again on the next scroll
                            // rather than reported under the composer, where the text would outlive the request.
                            android.util.Log.w("Send", "Older messages for $activeRoomId could not be loaded", failure)
                        }
                    }
                },
                hasOlder = !historyStartReached,
                onReact = { eventId, emoji ->
                    val currentRoom = room
                    val currentTimeline = timeline
                    if (currentRoom != null && currentTimeline != null) scope.launch {
                        try { repository.react(currentTimeline, currentRoom, eventId, emoji) }
                        catch (failure: Exception) { error = failure.message ?: str(R.string.reaction_could_not_be_sent) }
                    }
                },
                // Messages' Schedule send: kept on this device and sent through the encrypted path when due.
                scheduled = scheduledMessages.filter { it.roomId == activeRoomId && (!it.held || it.failed) },
                undoSend = UndoSendActions(
                    held = scheduledMessages.filter { it.roomId == activeRoomId && it.threadRoot == null && it.held && !it.failed },
                    hold = if (undoSendSeconds == 0) null else ({ draft ->
                        shownRoom?.let { scope.launch { offerToShare(repository, it.id, it.name, it.dmUserId, it.avatarUrl) } }
                        // Last, and the draft goes only once the message is safe here.
                        scheduledStore.hold(shownRoomId, draft, undoSendSeconds * 1_000L)
                        repository.setDraft(shownRoomId, "")
                    }),
                    undo = scheduledStore::undo,
                ),
                onSchedule = { text, sendAt, files ->
                    val roomId = activeRoomId
                    scope.launch(Dispatchers.IO) { scheduledStore.schedule(roomId, text, sendAt, files) }
                },
                onScheduledAction = { pending, action ->
                    when (action) {
                        ScheduledAction.SendNow -> scheduledStore.sendNow(pending.id)
                        ScheduledAction.Delete -> scheduledStore.cancel(pending.id)
                        is ScheduledAction.Update -> scheduledStore.update(pending.id, action.text, action.sendAtMillis)
                    }
                },
                // GIFs and stickers come from Matrix image packs (yours, this room's, packs enabled from other rooms).
                stickers = remember(repository, activeRoomId) {
                    StickerActions(
                        loadPacks = { repository.imagePacks(activeRoomId) },
                        send = { image, asGif ->
                            val currentRoom = room ?: error(str(R.string.open_a_conversation_first))
                            if (asGif) repository.sendGif(currentRoom, image) else repository.sendSticker(currentRoom, image)
                        },
                        add = { uri -> repository.addToUserPack(uri) },
                        remove = { shortcode -> repository.removeFromUserPack(shortcode) },
                    )
                },
                onCall = { video ->
                    // The stack is built on this tap now, not at startup: a failure is a call that
                    // doesn't start, not a crash, and no call screen for a call that isn't there.
                    if (sessionLive && runCatching { repository.callSession().startCall(activeRoomId, video) }
                            .onFailure { android.util.Log.w("SendApp", "The call could not be started", it) }.isSuccess
                    ) activity.showCall()
                },
                identityNotice = identityNotice?.let { notice ->
                    {
                        IdentityNoticeRow(
                            notice,
                            onAccept = { listAction(str(R.string.s_identity_could_not_be_accepted, notice.name)) { repository.acceptIdentity(notice) } },
                            onVerify = if (canVerifyPeople) ({ scope.launch { repository.requestUserVerification(notice.userId) } }) else null,
                        )
                    }
                },
                callBanner = activeRoom
                    ?.takeIf { it.callActive && it.callParticipants.none { member -> member == account?.userId } && runningCall?.callData?.roomId?.value != activeRoomId }
                    ?.let { RoomCallBanner(participantCount = it.callParticipants.size, video = it.callVideo) },
                onJoinCall = {
                    val video = activeRoom?.callVideo == true
                    if (sessionLive && runCatching { repository.callSession().answer(activeRoomId, video) }
                            .onFailure { android.util.Log.w("SendApp", "The call could not be joined", it) }.isSuccess
                    ) activity.showCall()
                },
                onSendAttachment = { staged ->
                    val currentRoom = room
                    val currentTimeline = timeline
                    if (currentRoom != null && currentTimeline != null) scope.launch {
                        error = ""
                        pendingUploads += 1
                        try { repository.sendStaged(currentTimeline, currentRoom, staged) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { error = failure.message ?: str(R.string.attachment_could_not_be_sent) }
                        finally { pendingUploads -= 1 }
                    }
                },
                onSendCaptioned = { staged, replyTo, mentions ->
                    val currentRoom = room
                    val currentTimeline = timeline
                    val roomId = activeRoomId
                    val caption = drafts[roomId].orEmpty()
                    if (currentRoom != null && currentTimeline != null) {
                        // Taken now, not once it is sent: an upload takes a while, and the next message may be begun.
                        drafts = drafts + (roomId to "")
                        repository.setDraft(roomId, "")
                        scope.launch {
                            error = ""
                            pendingUploads += 1
                            try { repository.sendStaged(currentTimeline, currentRoom, staged, caption, mentions, replyTo?.id) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Exception) {
                                error = failure.message ?: str(R.string.attachment_could_not_be_sent)
                                // What was written isn't lost with the photo.
                                if (repository.drafts.value[roomId].isNullOrBlank()) {
                                    drafts = drafts + (roomId to caption)
                                    repository.setDraft(roomId, caption)
                                }
                            } finally { pendingUploads -= 1 }
                        }
                    }
                },
                onSendVoice = { recording ->
                    val currentRoom = room
                    val currentTimeline = timeline
                    if (currentRoom != null && currentTimeline != null) scope.launch {
                        error = ""
                        pendingUploads += 1
                        try { repository.sendVoiceMessage(currentTimeline, currentRoom, recording) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { error = failure.message ?: str(R.string.voice_message_could_not_be_sent) }
                        finally { pendingUploads -= 1 }
                    } else recording.file.delete()
                },
                loadMedia = repository::mediaFile,
                uploading = pendingUploads > 0,
                error = error,
                decryptionActionLabel = decryptionActionLabel,
                onDecryptionAction = { showSecurity = true },
                muted = activeRoomId in mutedRoomIds,
                onToggleMute = {
                    val roomId = activeRoomId
                    val mute = roomId !in mutedRoomIds
                    scope.launch {
                        try {
                            repository.setRoomMuted(roomId, mute)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = failure.message ?: if (mute) str(R.string.conversation_could_not_be_muted) else str(R.string.conversation_could_not_be_unmuted)
                        }
                    }
                },
                starredIds = starredIds,
                onToggleStar = { eventId, star ->
                    val roomId = activeRoomId
                    listAction(if (star) str(R.string.message_could_not_be_starred) else str(R.string.message_could_not_be_unstarred)) {
                        repository.setStarred(roomId, eventId, star)
                    }
                },
                remindedIds = remindedIds,
                onRemind = { message, at ->
                    val store = MessageReminders.get(activity)
                    if (at == null) store.remove(message.id)
                    else store.set(MessageReminder(shownRoomId, message.id, shownRoom?.name ?: roomTitle, messagePreviewText(message), at))
                },
                loadStarred = { repository.starredMessages(activeRoomId) },
                pins = pins,
                threads = threads,
                avatarUrl = shownRoom?.avatarUrl,
                details = detailsActions,
                // Who is in the room, not the room entry whole: that changes with every message, and each
                // change would reload every member into the open details page (see MatrixRoom.detailsKey).
                detailsRefreshKey = activeRoom?.detailsKey to (verificationFlow == VerificationFlow.Verified),
                sounds = sounds,
                sharedKey = if (unified == null) shownRoomId else accountKey(repository.accountId, shownRoomId),
                chatSettings = chatSettings[shownRoomId] ?: ChatSettings(),
                ownUserId = account?.userId,
                textZoom = if (pinchToZoom) textZoom else 1f,
                onTextZoom = if (pinchToZoom) settings::setTextZoom else null,
                expressive = expressive,
                suggestReplies = suggestReplies,
                largeRoom = isLargeRoom(shownRoom?.people ?: 0),
                live = LiveLocationActions(
                    shares = liveShares,
                    onShare = if (!canShareLive) null else ({ place, duration ->
                        scope.launch {
                            error = ""
                            try { LiveLocationSharing.get(activity).start(shownRoomId, roomTitle, place, duration) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Exception) { error = failure.message ?: str(R.string.your_live_location_could_not_be_shared) }
                        }
                    }),
                    onStop = { LiveLocationSharing.get(activity).stop(shownRoomId) },
                    me = OwnProfile(ownProfile?.displayName?.takeIf { it.isNotBlank() } ?: account?.userId, ownProfile?.avatarUrl),
                ),
                onSendLocation = { place ->
                    val currentRoom = room
                    val currentTimeline = timeline
                    if (currentRoom != null && currentTimeline != null) scope.launch {
                        error = ""
                        try { repository.sendLocation(currentTimeline, currentRoom, place) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { error = failure.message ?: str(R.string.your_location_could_not_be_sent) }
                    }
                },
                polls = PollActions(
                    create = { poll -> checkNotNull(timeline) { str(R.string.open_a_conversation_first) }.startPoll(checkNotNull(room), poll) },
                    vote = { pollId, answers ->
                        val currentRoom = room
                        val currentTimeline = timeline
                        if (currentRoom != null && currentTimeline != null) scope.launch {
                            error = ""
                            try { currentTimeline.vote(currentRoom, pollId, answers) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Exception) { error = failure.message ?: str(R.string.your_vote_could_not_be_sent) }
                        }
                    },
                    end = { pollId ->
                        val currentRoom = room
                        if (currentRoom != null) scope.launch {
                            error = ""
                            try { currentRoom.finishPoll(pollId) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Exception) { error = failure.message ?: str(R.string.the_poll_could_not_be_ended) }
                        }
                    },
                ),
            )
            ThreadOverlay(
                moved = moved,
                rootId = openThread,
                repository = repository,
                room = room,
                roomId = shownRoomId,
                title = shownRoom?.name ?: shownTitle,
                isDirect = activeRoomIsDirect,
                dmUserId = shownRoom?.dmUserId,
                encrypted = shownRoom?.encrypted != false,
                scope = scope,
                onScreen = conversationOnScreen != null,
                jumpToEventId = threadJump,
                onJumped = { threadJump = null },
                onForward = { from, picked -> forwardingFrom = from; forwarding = picked },
                decryptionActionLabel = decryptionActionLabel,
                onDecryptionAction = { showSecurity = true },
                details = detailsActions,
                pins = pins,
                starredIds = starredIds,
                remindedIds = remindedIds,
                ownUserId = account?.userId,
                chatSettings = chatSettings[shownRoomId] ?: ChatSettings(),
                textZoom = if (pinchToZoom) textZoom else 1f,
                onTextZoom = if (pinchToZoom) settings::setTextZoom else null,
                linkPreviews = linkPreviews,
                sounds = sounds,
                expressive = expressive,
                suggestReplies = suggestReplies,
                largeRoom = isLargeRoom(shownRoom?.people ?: 0),
                scheduled = scheduledMessages,
                holdSeconds = undoSendSeconds,
                onClose = { openThread = null },
            )
            } }
        }
        }
        if (signedIn) {
            // Forward: pick another encrypted conversation; the copy is sent there and that conversation opens.
            val forwardTarget = forwarding
            val shownForward = remember { mutableStateOf<List<MatrixMessage>?>(null) }.apply { if (forwardTarget != null) value = forwardTarget }
            AnimatedVisibility(visible = forwardTarget != null && timeline != null, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                ForwardScreen(
                    rooms = shareTargets(ownRooms, ignoredUsers, exclude = activeRoomId),
                    mutedRoomIds = mutedRoomIds,
                    preview = shownForward.value?.let { picked -> picked.singleOrNull()?.let(::messagePreviewText) ?: plural(R.plurals.messages_2, picked.size) }.orEmpty(),
                    onPick = { target ->
                        val currentTimeline = forwardingFrom ?: timeline
                        val picked = forwardTarget
                        forwarding = null
                        if (currentTimeline != null && picked != null) scope.launch {
                            error = ""
                            try {
                                for (message in picked) repository.forward(currentTimeline, message.id, target.id)
                                openConversation(target.id, target.name, target.direct)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                error = failure.message ?: str(R.string.message_could_not_be_forwarded)
                            }
                        }
                    },
                    onBack = { forwarding = null },
                    loading = ownListLoad != ConversationListLoad.Ready,
                )
            }
            // Shared from another app: once signed in, pick an encrypted conversation (or the direct-share one) and
            // confirm; the content goes out through the encrypted send paths and that conversation opens.
            val share = activity.pendingShare.value
            if (share != null && sessionLive) {
                /** Sends what was shared to the conversation [roomId] finds or makes, and opens it. */
                fun sendTo(name: String, direct: Boolean, dmUserId: String?, roomId: suspend () -> String) {
                    activity.pendingShare.value = null
                    scope.launch {
                        error = ""
                        pendingUploads += 1
                        try {
                            val id = roomId()
                            val (targetRoom, targetTimeline) = openConversation(id, name, direct)
                            repository.sendShared(targetTimeline, targetRoom, share.text, share.files)
                            offerToShare(repository, id, name, dmUserId, rooms.firstOrNull { it.id == id }?.avatarUrl)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = failure.message ?: str(R.string.couldnt_share_to, name)
                        } finally {
                            pendingUploads -= 1
                            ShareTarget.discard(activity, share.id)
                        }
                    }
                }
                ShareFlow(
                    share = share,
                    rooms = shareTargets(ownRooms, ignoredUsers),
                    mutedRoomIds = mutedRoomIds,
                    onSend = { target -> sendTo(target.name, target.direct, target.dmUserId) { target.id } },
                    // From the account the share is from, so only whom that one knows and its own homeserver's directory.
                    people = remember(repository) {
                        PeopleSource(known = knownPeople(activity.applicationContext, listOf(repository)), search = { typed -> searchDirectories(listOf(repository), typed) })
                    },
                    // Whoever is blocked, or has a locked conversation, isn't offered as someone new either.
                    hiddenPeople = remember(rooms, ownRooms, ignoredUsers, account) {
                        val open = ownRooms.mapTo(HashSet()) { it.id }
                        rooms.filter { it.id !in open }.mapNotNullTo(HashSet(ignoredUsers)) { it.dmUserId }.apply { account?.userId?.let(::add) }
                    },
                    onSendToPerson = { person -> sendTo(person.name, true, person.userId) { repository.directRoomWith(person.userId) } },
                    onDiscard = {
                        activity.pendingShare.value = null
                        ShareTarget.discard(activity, share.id)
                    },
                    listLoad = ownListLoad,
                )
            }
            // Account menu → Settings (and its Devices page) and the account card's Profile open full-width. On one
            // pane they, like Archived, step aside while a conversation opened from them is on screen; beside the
            // list they show over it (opening a conversation there closes them, see openConversation).
            val pagesShown = timeline == null || twoPane
            AnimatedVisibility(visible = showSettings && pagesShown, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                SettingsScreen(
                    notificationSummary = notificationSummary(activity, notificationsOn, pushStatus),
                    onNotifications = { showNotifications = true },
                    sounds = sounds,
                    onSounds = settings::setSounds,
                    theme = theme,
                    onTheme = { choice ->
                        settings.setTheme(choice)
                        LaunchLook.follow(activity, settings)
                    },
                    wallpaperColors = wallpaperColors,
                    onWallpaperColors = { on ->
                        settings.setWallpaperColors(on)
                        LaunchLook.follow(activity, settings)
                    },
                    linkPreviews = linkPreviews,
                    onLinkPreviews = settings::setLinkPreviews,
                    streetMaps = streetMaps,
                    onStreetMaps = settings::setStreetMaps,
                    swipeActions = swipeActions,
                    onSwipeActions = settings::setSwipeActions,
                    pinchToZoom = pinchToZoom,
                    onPinchToZoom = settings::setPinchToZoom,
                    expressive = expressive,
                    onExpressive = settings::setExpressiveAnimations,
                    smartReplies = suggestReplies,
                    onSmartReplies = settings::setSmartReplies,
                    readReceipts = readReceipts,
                    onReadReceipts = settings::setReadReceipts,
                    typingIndicators = typingIndicators,
                    photoQuality = photoQuality,
                    onPhotoQuality = settings::setPhotoQuality,
                    onTypingIndicators = settings::setTypingIndicators,
                    undoSendSeconds = undoSendSeconds,
                    onUndoSend = settings::setUndoSendSeconds,
                    contactRows = contactRows,
                    onContactRows = { on ->
                        if (on) contactsPermission.launch(ContactRows.PERMISSIONS)
                        else activity.lifecycleScope.launch(Dispatchers.IO) { ContactRows.turnOff(activity.applicationContext) }
                    },
                    onBubbles = { openBubbleSettings(activity) },
                    securitySummary = securitySummary(verificationState, recoveryState),
                    onSecurity = { showSecurity = true },
                    onPrivacy = { showPrivacy = true },
                    privacySummary = privacySummary(lock.after.collectAsState().value, lockRules.content),
                    onDevices = { showDevices = true },
                    onBlocked = { showBlocked = true },
                    onArchived = { showArchived = true },
                    onTrash = { showTrash = true },
                    onAbout = { showAbout = true },
                    conversations = ownRooms,
                    accountId = account?.userId,
                    status = repository::status,
                    bridges = if (repository.isBeeperAccount) repository::bridgeStatuses else null,
                    contactNames = if (repository.isBeeperAccount) repository.contactNames else null,
                    onProfile = { showProfile = true },
                    connection = repository.roomListServiceState,
                    // Like the account sheet's per-account places: switch window (unified stays on), Settings reopens there.
                    onAccountSettings = { id ->
                        activity.pendingPlace.value = Place.Settings
                        activity.showAccount(id)
                    },
                    onBack = { showSettings = false },
                )
            }
            AnimatedVisibility(visible = showPrivacy && pagesShown, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                PrivacyScreen(
                    after = lock.after.collectAsState().value,
                    onAfter = lock::setAfter,
                    blockScreenshots = lock.blockScreenshots.collectAsState().value,
                    onBlockScreenshots = lock::setBlockScreenshots,
                    content = lockRules.content,
                    onContent = lock::setNotificationContent,
                    lockedCount = lockedInLists.size,
                    onLockedConversations = { scope.launch { showLockedList = activity.gate.openConversations() } },
                    confirm = activity.gate::confirm,
                    onBack = { showPrivacy = false },
                )
            }
            AnimatedVisibility(visible = lockedListOpen && pagesShown, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                androidx.compose.runtime.CompositionLocalProvider(LocalRowAccounts provides rowAccounts) { LockedConversationsScreen(
                    rooms = together(withSnoozes(lockedConversations(unified?.locked ?: rooms, lockedInLists, blockedInLists), listSettings, chatClock)),
                    trashedRoomIds = (unified?.trashed ?: trashed).keys,
                    onRestore = { picked -> forEachAccount(listOf(picked), str(R.string.conversation_could_not_be_restored)) { restoreFromTrash(it) } },
                    mutedRoomIds = unified?.muted ?: mutedRoomIds,
                    onOpen = { openFromInbox(it) },
                    onBack = { showLockedList = false },
                    requests = requestsInLists - listedRequests.toSet(),
                    onRequests = { showRequests = true },
                ) }
            }
            AnimatedVisibility(visible = showDevices && pagesShown, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                DevicesScreen(
                    load = repository::devices,
                    signOut = { deviceId, password, session -> repository.signOutDevice(deviceId, password, session) },
                    onBack = { showDevices = false },
                    accountPage = repository::devicesPage,
                    onLink = { linkingDevice = true },
                )
            }
            AnimatedVisibility(visible = showDevices && linkingDevice && pagesShown, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                LinkDevicePage(
                    link = repository::linkDevice,
                    authenticate = { AppLock.get(activity).authenticator.askStrictly(activity, str(R.string.link_a_device_to_your_account)) },
                    supported = repository::canLinkDevices,
                    onBack = { linkingDevice = false },
                    // Opens the list again, with the new device in it.
                    onLinked = { linkingDevice = false; showDevices = false },
                )
            }
            AnimatedVisibility(visible = showProfile && pagesShown, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                ProfileScreen(
                    userId = account?.userId.orEmpty(),
                    profile = ownProfile,
                    setName = { name -> repository.setDisplayName(name) },
                    setAvatar = { uri -> repository.setProfileAvatar(uri) },
                    removeAvatar = { repository.removeProfileAvatar() },
                    onBack = { showProfile = false },
                )
            }
            AnimatedVisibility(visible = showRequests && pagesShown, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                val knownUserIds = remember(ownRooms) { ownRooms.mapNotNullTo(HashSet()) { it.dmUserId } }
                androidx.compose.runtime.CompositionLocalProvider(LocalRowAccounts provides rowAccounts) { MessageRequestsScreen(
                    requests = if (lockedListOpen) requestsInLists else listedRequests,
                    knownUserIds = knownUserIds,
                    actions = inboxRequestActions,
                    error = error,
                    onBack = { showRequests = false },
                    known = { if (unified == null) it.inviterId in knownUserIds else it.roomId in unified.knownRequests },
                ) }
            }
            // Account menu → Archived; on one pane hidden (not closed) while a conversation opened from it is on screen.
            AnimatedVisibility(visible = showArchived && pagesShown, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                androidx.compose.runtime.CompositionLocalProvider(LocalRowAccounts provides rowAccounts) { ArchivedScreen(
                    rooms = together(archivedConversations(allRooms, blockedInLists, (unified?.trashed ?: trashed).keys)),
                    mutedRoomIds = unified?.muted ?: mutedRoomIds,
                    actions = inboxActions,
                    onOpen = { openFromInbox(it) },
                    onBack = { showArchived = false },
                ) }
            }
            // Account menu → Snoozed: conversations out of the list until later.
            AnimatedVisibility(visible = showSnoozed && pagesShown, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                androidx.compose.runtime.CompositionLocalProvider(LocalRowAccounts provides rowAccounts) { SnoozedScreen(
                    rooms = together(snoozedConversations(listedRooms, blockedInLists, (unified?.trashed ?: trashed).keys)),
                    mutedRoomIds = unified?.muted ?: mutedRoomIds,
                    snooze = { picked, choice -> inboxActions.snooze(listOf(picked), choice) },
                    onOpen = { openFromInbox(it) },
                    onBack = { showSnoozed = false },
                ) }
            }
            // Account menu → Trash: deleted conversations for 30 days, with Restore and Delete forever.
            AnimatedVisibility(visible = showTrash && pagesShown, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                androidx.compose.runtime.CompositionLocalProvider(LocalRowAccounts provides rowAccounts) { TrashScreen(
                    rooms = together(trashedConversations(allRooms, unified?.trashed ?: trashed)),
                    trashed = unified?.trashed ?: trashed,
                    mutedRoomIds = unified?.muted ?: mutedRoomIds,
                    onRestore = { picked -> forEachAccount(picked, str(R.string.conversation_could_not_be_restored)) { restoreFromTrash(it) } },
                    onDeleteForever = { picked -> forEachAccount(picked, str(R.string.conversation_could_not_be_deleted)) { deleteForever(it) } },
                    onBack = { showTrash = false },
                ) }
            }
            AnimatedVisibility(visible = showBlocked, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                BlockedContactsScreen(
                    userIds = ignoredUsers.sorted(),
                    onUnblock = { userId -> listAction(str(R.string.could_not_be_unblocked, userId)) { repository.unblockUser(userId) } },
                    onBack = { showBlocked = false },
                )
            }
            // Security and verification sit above both the list and an open conversation.
            AnimatedVisibility(visible = showSecurity, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                SecurityScreen(
                    account = account,
                    verification = verificationState,
                    recovery = recoveryState,
                    backup = backupState,
                    backupUploading = backupUploading,
                    hasOtherDevices = hasDevicesToVerifyAgainst,
                    onBack = { showSecurity = false },
                    onVerifyWithDevice = { scope.launch { repository.requestDeviceVerification() } },
                    enableRecovery = { onProgress -> repository.enableRecovery(onProgress) },
                    recover = { key -> repository.recover(key) },
                    changeKey = { repository.changeRecoveryKey() },
                    startReset = { repository.startIdentityReset() },
                    state = remember(repository) { activity.security(repository.accountId) },
                )
            }
            val flow = verificationFlow
            val verificationName = verificationPeer?.let { userId -> ownRooms.firstOrNull { it.dmUserId == userId }?.name ?: userId }
            AnimatedVisibility(
                visible = flow != VerificationFlow.Idle && flow !is VerificationFlow.Incoming,
                enter = SendMotion.openEnter,
                exit = SendMotion.closeExit,
            ) {
                VerificationScreen(
                    peer = verificationName,
                    flow = flow,
                    onMatch = { scope.launch { repository.confirmVerification(matches = true) } },
                    onMismatch = { scope.launch { repository.confirmVerification(matches = false) } },
                    onCancel = { scope.launch { repository.cancelVerification() } },
                    onDone = repository::dismissVerification,
                    loadHelpers = repository::verificationHelpers,
                    onAskAgain = { scope.launch { repository.repeatDeviceVerification() } },
                )
            }
            if (flow is VerificationFlow.Incoming) {
                VerificationRequestDialog(
                    peer = verificationName,
                    request = flow,
                    onAccept = { scope.launch { repository.acceptVerificationRequest() } },
                    onDecline = { scope.launch { repository.cancelVerification() } },
                )
            }
            AnimatedVisibility(visible = showAccount, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
                val unread = allRooms.filter { it.unreadCount > 0 || it.markedUnread }
                AccountSheet(
                    userId = account?.userId.orEmpty(),
                    profile = ownProfile,
                    onProfile = { showAccount = false; showProfile = true },
                    securitySummary = securitySummary(verificationState, recoveryState),
                    onSecurity = { showAccount = false; showSecurity = true },
                    onSettings = { showAccount = false; showSettings = true },
                    onArchived = { showAccount = false; showArchived = true },
                    onSnoozed = { showAccount = false; showSnoozed = true },
                    onLocked = if (lockedInLists.isEmpty()) null else ({
                        scope.launch { if (activity.gate.openConversations()) { showAccount = false; showLockedList = true } }
                    }),
                    onBlocked = { showAccount = false; showBlocked = true },
                    onTrash = { showAccount = false; showTrash = true },
                    onMarkAllRead = if (unread.isEmpty()) null else ({
                        showAccount = false
                        forEachAccount(unread, str(R.string.conversations_could_not_be_marked_as_read)) { setMarkedUnread(it, unread = false) }
                    }),
                    onSignOut = { showAccount = false; signOutError = ""; showSignOut = true },
                    onDismiss = { showAccount = false },
                    onAccountPlace = { id, place ->
                        showAccount = false
                        activity.pendingPlace.value = place
                        activity.showAccount(id)
                    },
                )
            }
            if (showAbout) LegalNoticesDialog(onDismiss = { showAbout = false })
            if (showNotifications) NotificationsDialog(onDismiss = { showNotifications = false })
            if (showNotificationPrompt) {
                NotificationSetupPage(
                    onTurnOn = {
                        markNotificationPermissionPrompted(activity)
                        showNotificationPrompt = false
                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    },
                    onNotNow = {
                        markNotificationPermissionPrompted(activity)
                        showNotificationPrompt = false
                    },
                )
            }
            if (contactsRefused) ContactRowsDialog(takenBack = false, onDismiss = { contactsRefused = false })
            else if (contactRowsLost && !activity.bubble) ContactRowsDialog(takenBack = true, onDismiss = { settings.setContactRowsLost(false) })
            val typedKey = keyToSave
            val ownId = account?.userId
            if (typedKey != null && ownId != null) SaveTypedKeyDialog(ownId, typedKey, onDismiss = { keyToSave = null })
            if (showSignOut) {
                val security = remember(repository) { activity.security(repository.accountId) }
                SignOutDialog(
                    recoveryEnabled = recoveryState == RecoveryState.ENABLED,
                    busy = signingOut,
                    backupUploading = backupUploading,
                    error = signOutError,
                    onSetUpRecovery = { showSignOut = false; showSecurity = true },
                    onSignOut = { signOut(serverSide = true) },
                    onSignOutLocally = { signOut(serverSide = false) },
                    onDismiss = { showSignOut = false },
                    onCheckKey = if (recoveryState == RecoveryState.ENABLED || recoveryState == RecoveryState.INCOMPLETE) {
                        { showSignOut = false; security.open(SecurityPage.EnterKey); showSecurity = true }
                    } else null,
                )
            }
        }
    }
    }
    androidx.compose.material3.SnackbarHost(
        hostState = callNotices,
        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 88.dp),
    )
    }
    }
}

@Composable
internal fun HomeScreen(
    rooms: List<MatrixRoom>,
    onOpen: (MatrixRoom) -> Unit,
    error: String,
    notice: String,
    creatingDirectRoom: Boolean,
    /** [accountId] is the one to write from, where the list holds several. */
    onCreateDirectRoom: (userId: String, accountId: String?) -> Unit,
    onCreateGroup: (name: String, members: List<String>, accountId: String?) -> Unit,
    onAccount: () -> Unit,
    /** The rows on screen, once scrolling rests: their newest messages are fetched. */
    onRoomsShown: (List<String>) -> Unit = {},
    /** Non-null while a session on this phone is unverified, so its calls don't work; shows the banner. */
    onVerifyDevice: (() -> Unit)?,
    /** Whose session the banner is about, when it isn't the account shown. */
    verifyAccount: String? = null,
    /** Invitations that wait for an answer; a row above the conversations leads to them. */
    messageRequests: List<MessageRequest> = emptyList(),
    onMessageRequests: () -> Unit = {},
    /** New chat was asked for from outside (launcher shortcut, widget); [onNewChatShown] once it is open. */
    newChatRequested: Boolean = false,
    onNewChatShown: () -> Unit = {},
    /** The search was asked for from outside (launcher shortcut, Ctrl + F); [onSearchShown] once it is open. */
    searchRequested: Boolean = false,
    onSearchShown: () -> Unit = {},
    /** New call was asked for from outside (launcher shortcut); [onNewCallShown] once it is open. */
    newCallRequested: Boolean = false,
    onNewCallShown: () -> Unit = {},
    /** Calls someone from New call; without it there is no New call. */
    onCall: ((room: MatrixRoom, video: Boolean) -> Unit)? = null,
    /** Whom the new chat that was asked for is with, if that was said. */
    takeNewChatWith: () -> String? = { null },
    /** Conversations muted with a MUTE push rule; their rows show the muted icon. */
    mutedRoomIds: Set<String> = emptySet(),
    /** People this account blocked; their DMs stay out of the list. */
    blockedUserIds: Set<String> = emptySet(),
    /** Conversations in the Trash; out of the list until restored. */
    trashedRoomIds: Set<String> = emptySet(),
    /** What the chips above the list and in search filter by. */
    groups: ListGroups = ListGroups(),
    /** Swipe-to-archive, long-press selection and its bar; without them rows only open. */
    listActions: ConversationListActions? = null,
    /** The conversation open beside the list (two panes); its row is highlighted. */
    openRoomId: String? = null,
    /** Settings → Swipe actions. */
    swipeActions: SwipeActions = SwipeActions(),
    /** Conversations muted for a time ("Mute for…"); their rows show it. */
    mutedForNowIds: Set<String> = emptySet(),
    /** Conversations with starred messages, for the search's Starred filter. */
    starredRoomIds: Set<String> = emptySet(),
    /** Searches the text of all messages as well; without it the search finds conversations by name. */
    openMessageSearch: (suspend () -> MessageSearch)? = null,
    onOpenMessage: (MatrixRoom, MessageHit) -> Unit = { room, _ -> onOpen(room) },
    /** Whom New chat offers; without it a Matrix ID has to be typed. */
    people: PeopleSource? = null,
    /** How much of the list is here yet: skeleton rows and a loading footer instead of a false empty. */
    listLoad: ConversationListLoad = ConversationListLoad.Ready,
) {
    var showingNewChat by rememberSaveable { mutableStateOf(false) }
    var showingNewCall by rememberSaveable { mutableStateOf(false) }
    var matrixUserId by rememberSaveable { mutableStateOf("") }
    val accountChoice = LocalAccountChoice.current
    LaunchedEffect(newChatRequested) {
        if (newChatRequested) {
            accountChoice?.takeTyped?.invoke()?.let { typed -> matrixUserId = typed }
            takeNewChatWith()?.let { matrixUserId = it }
            showingNewCall = false
            showingNewChat = true
            onNewChatShown()
        }
    }
    var verifyBannerDismissed by rememberSaveable { mutableStateOf(false) }
    var showingLabels by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    // The list keeps its filter; the search starts with it and has its own from there.
    val severalAccounts = LocalRowAccounts.current != null
    val ownSelection = rememberFilterSelection()
    var listSelection by LocalInboxFilter.current ?: ownSelection
    var searchSelection by rememberFilterSelection()
    val filter = (if (searching) searchSelection else listSelection).among(groups)
    val searchScope = rememberCoroutineScope()
    val sendAs = LocalRowAccounts.current?.sendAs.orEmpty()
    // Deriving the list is several passes over every conversation; it only changes with these inputs, not
    // with every recomposition the rest of the screen asks for. The inbox itself only cares whether
    // anything was typed (snoozed and moved conversations join a search), so it is keyed on that, not
    // the text: keyed on the text, each of eight keystrokes re-derived it whole to narrow it by one
    // more letter. The narrowing below is the only part that follows the typing.
    val queryBlank = query.isBlank()
    val inboxRooms = remember(rooms, blockedUserIds, trashedRoomIds, searching, filter, queryBlank, severalAccounts, sendAs, openRoomId) {
        inboxConversations(rooms, blockedUserIds, trashedRoomIds, withHidden = searching || !filter.isEmpty, withSnoozed = !queryBlank || !filter.isEmpty, withMoved = !queryBlank)
            .let { if (severalAccounts) oneRowPerRoom(it, sendAs, openRoomId) else it }
    }
    val visibleRooms = remember(inboxRooms, query, filter, groups, starredRoomIds) {
        visibleConversations(inboxRooms, query, filter, groups, starredRoomIds)
    }
    val colors = MaterialTheme.colorScheme
    val listState = rememberConversationListState()
    val filters = if (searching) emptyList() else groupFilters(groups, filter)
    // What a label does is each account's own: with several in the list, labels are changed in the account's.
    val editLabels = !searching && listActions?.labels != null && groups.labels.isNotEmpty() && !severalAccounts
    val showsFilters = filters.isNotEmpty() || editLabels
    val showsRequests = messageRequests.isNotEmpty() && !searching && filter.isEmpty
    // Messages: pinned conversations stand above the list as large pictures; narrowed down, they are rows like any other.
    val (pinnedTiles, listRooms) = remember(visibleRooms, searching, filter) { splitPinned(visibleRooms, showTiles = !searching && filter.isEmpty) }
    // The rows above the conversations count too, or the first filter would arrive out of sight.
    val rows = rememberTopAnchoredListState(listOf(showsFilters, showsRequests, pinnedTiles.isNotEmpty(), visibleRooms.firstOrNull()?.id), LocalInboxScroll.current)
    val fabExpanded = rememberFabExpanded(rows)
    // Built when the shown list changes, not on every recomposition: rememberUpdatedState's argument is
    // evaluated each time this screen recomposes, and at thousands of conversations that was a fresh
    // HashSet of every ID per recomposition.
    val shownIds by rememberUpdatedState(remember(visibleRooms) { visibleRooms.mapTo(HashSet()) { it.id } })
    val tileIds by rememberUpdatedState(remember(pinnedTiles) { pinnedTiles.map { it.id } })
    LaunchedEffect(rows) {
        snapshotFlow { shownRooms(rows.layoutInfo.visibleItemsInfo.map { it.key }, shownIds, tileIds) }
            .collectLatest {
                delay(ROWS_SETTLE_MS)
                onRoomsShown(it)
            }
    }
    PruneSelection(listState, visibleRooms)
    val selectedRooms = remember(visibleRooms, listState.selectedIds) {
        if (listState.selectedIds.isEmpty()) emptyList()
        else visibleRooms.associateBy { it.id }.let { byId -> listState.selectedIds.mapNotNull { byId[it] } }
    }
    // Opening message search starts a foreground backfill of older history into the index, for every
    // account at once. That is only worth it once messages are actually being searched for, so it
    // waits for a query long enough to search messages with, then stays open for the rest of the
    // search (deleting back below that length doesn't restart it); closing the search resets it.
    var messageSearchWanted by remember { mutableStateOf(false) }
    val messageQuery = query.trim().takeIf { it.length >= MIN_MESSAGE_QUERY && searching }.orEmpty()
    LaunchedEffect(messageQuery) { if (messageQuery.isNotEmpty()) messageSearchWanted = true }
    fun closeSearch() {
        searching = false
        query = ""
        messageSearchWanted = false
    }
    BackHandler(enabled = searching && !listState.selecting) { closeSearch() }
    BackHandler(enabled = !searching && !filter.isEmpty && !listState.selecting) { listSelection = FilterSelection() }
    LaunchedEffect(newCallRequested) {
        if (!newCallRequested) return@LaunchedEffect
        showingNewChat = false
        showingLabels = false
        listState.clearSelection()
        closeSearch()
        showingNewCall = true
        onNewCallShown()
    }
    LaunchedEffect(searchRequested) {
        if (!searchRequested) return@LaunchedEffect
        showingNewChat = false
        showingNewCall = false
        showingLabels = false
        listState.clearSelection()
        if (!searching) searchSelection = listSelection
        searching = true
        onSearchShown()
    }
    // The index opens once messages are searched for (above) and follows the typing.
    var messageSearch by remember { mutableStateOf<MessageSearch?>(null) }
    if (searching && messageSearchWanted && openMessageSearch != null) DisposableEffect(Unit) {
        val opening = searchScope.launch {
            try {
                val opened = openMessageSearch()
                // Closed again while it was opening: nothing is left to close it.
                if (isActive) messageSearch = opened else opened.close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("Send", "Messages can't be searched", failure)
            }
        }
        onDispose {
            opening.cancel()
            messageSearch?.close()
            messageSearch = null
        }
    }
    // The last text actually handed to the index. Between typing and issuing sit the debounce and
    // the index opening; that gap says "Searching…", never "No results" (the debounce itself stays).
    var issuedMessageQuery by remember { mutableStateOf("") }
    LaunchedEffect(messageSearch, messageQuery) {
        val search = messageSearch ?: return@LaunchedEffect
        kotlinx.coroutines.delay(200)
        issuedMessageQuery = messageQuery
        try {
            search.query(messageQuery)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("Send", "Message search failed", failure)
        }
    }
    val foundMessages = if (messageQuery.isEmpty()) MessageSearchState() else messageSearch?.state?.collectAsState()?.value ?: MessageSearchState()
    val stillSearching = searchStillSearching(
        messageQuery = if (openMessageSearch == null) "" else messageQuery,
        issuedQuery = issuedMessageQuery,
        messageLoading = foundMessages.loading,
        listLoad = listLoad,
    )
    // Archived conversations are found too, as in Messages; blocked and trashed ones aren't. Only once
    // messages are actually being searched for: built unconditionally, this was a map of every
    // conversation rebuilt on every publish of the list even with the search closed. Keyed on whether
    // there is a message query, not its text, so typing doesn't rebuild it either.
    val searchableRooms = remember(rooms, blockedUserIds, trashedRoomIds, filter, starredRoomIds, groups, messageQuery.isNotEmpty()) {
        searchableConversations(rooms, blockedUserIds, trashedRoomIds, filter, groups, starredRoomIds, wanted = messageQuery.isNotEmpty())
    }
    val messagesFound = foundMessages.hits.any { it.roomId in searchableRooms }
    Scaffold(
        containerColor = colors.surfaceContainer,
        snackbarHost = { androidx.compose.material3.SnackbarHost(listState.snackbar) },
        topBar = { if (listActions != null && listState.selecting) {
            ConversationSelectionBar(selectedRooms, mutedRoomIds, listState, listActions, archivedView = false, mutedForNowIds = mutedForNowIds,
                pinned = pinnedCount(if (severalAccounts) oneRowPerRoom(rooms, sendAs, openRoomId) else rooms, blockedUserIds, trashedRoomIds))
        } else {
            Crossfade(searching, animationSpec = SendMotion.effectsDefault(), label = "homeTopBar") { search ->
                if (search) HomeSearchBar(query, { query = it }, StateFilters + groupFilters(groups, filter), filter, { searchSelection = it }, onClose = ::closeSearch)
                // A plain top bar: the title left, search and account right; no pill.
                else Row(
                    modifier = Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 64.dp).padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = str(R.string.chats),
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { searchSelection = listSelection; searching = true }) {
                        Icon(imageVector = Icons.Filled.Search, contentDescription = str(R.string.search), tint = colors.onSurface)
                    }
                    AccountButton(onAccount)
                }
            }
        } },
        floatingActionButton = {
            if (!searching)
            // Messages: search and "Start chat" side by side, as pills. "Start chat" collapses to its icon while scrolling down and expands scrolling up or at the top.
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (onCall != null) androidx.compose.material3.SmallFloatingActionButton(
                    onClick = { showingNewCall = true },
                    containerColor = colors.tertiaryContainer,
                    contentColor = colors.onTertiaryContainer,
                    modifier = Modifier.size(48.dp),
                    shape = RoundedCornerShape(16.dp),
                ) { Icon(Icons.Filled.Call, contentDescription = str(R.string.new_call)) }
                HomeFabs(fabExpanded, onSearch = { searchSelection = listSelection; searching = true }, onStartChat = { showingNewChat = true })
            }
        },
    ) { innerPadding ->
        // List sits on a rounded-top sheet below the header, as in Messages.
        ContentSheet(innerPadding) {
        LazyColumn(
            state = rows,
            modifier = Modifier.fillMaxSize(),
            contentPadding = sheetContentPadding(innerPadding, top = if (pinnedTiles.isEmpty()) 8.dp else 0.dp, bottom = if (onCall != null) 156.dp else 96.dp),
        ) {
            if (pinnedTiles.isNotEmpty()) item(key = PINNED_TILES_KEY, contentType = PINNED_TILES_KEY) {
                PinnedConversations(pinnedTiles, mutedRoomIds, mutedForNowIds, listState, canPin = listActions != null, openRoomId = openRoomId, onOpen = onOpen,
                    onDismissNudge = listActions?.let { actions -> { room -> actions.dismissNudge(room) } })
            }
            if (onVerifyDevice != null && !verifyBannerDismissed) {
                item(key = "verify-banner", contentType = "verify-banner") {
                    VerifyDeviceBanner(onVerify = onVerifyDevice, onDismiss = { verifyBannerDismissed = true }, account = verifyAccount)
                }
            }
            if (showsFilters) item(key = "filters", contentType = "filters") {
                FilterChips(filters, filter, { listSelection = it }, sendItemPlacement()) {
                    if (editLabels) IconButton(onClick = { showingLabels = true }) { Icon(Icons.Outlined.Edit, contentDescription = str(R.string.edit_labels), tint = colors.onSurfaceVariant) }
                }
            }
            if (showsRequests) {
                item(key = "message-requests", contentType = "message-requests") { MessageRequestsRow(messageRequests, onMessageRequests, sendItemPlacement()) }
            }
            if (error.isNotBlank()) item { Text(error, color = colors.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
            if (notice.isNotBlank()) item { Text(notice, color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
            if (visibleRooms.isEmpty()) {
                // Still arriving is not empty, and still searching is not no results: skeleton rows
                // for the first, "Searching…" for the second, the true empty only once ready.
                if (rooms.isEmpty() && query.isBlank() && listLoad != ConversationListLoad.Ready) {
                    item(key = "loading", contentType = "loading") { ConversationSkeletonRows() }
                } else if (rooms.isEmpty() && query.isBlank() && filter.isEmpty) item(key = "empty", contentType = "empty") { EmptyInbox(Modifier.fillParentMaxWidth().fillParentMaxHeight(0.7f)) }
                else if (!messagesFound && stillSearching) item(key = "searching", contentType = "searching") {
                    Text(
                        str(if (query.isBlank()) R.string.loading_more_conversations else R.string.searching),
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                    )
                } else if (!messagesFound && !foundMessages.loading) item {
                    Text(
                        when {
                            inboxRooms.isNotEmpty() && query.isBlank() -> str(R.string.no_conversations_here)
                            inboxRooms.isNotEmpty() -> if (openMessageSearch != null) str(R.string.no_results_for, query) else str(R.string.no_conversations_match, query)
                            rooms.any { it.hiddenByLabel && !it.archived } -> str(R.string.your_labels_keep_the_conversations_out_of)
                            rooms.any { it.archived } -> str(R.string.no_conversations_here_archived_conversations_are_under)
                            rooms.any { it.snoozedUntilMillis != null } -> str(R.string.no_conversations_here_snoozed_conversations_are_under)
                            else -> str(R.string.no_conversations_are_available_yet)
                        },
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                    )
                }
            } else {
                if (messagesFound) item(key = "rooms-title", contentType = "rooms-title") { SearchSectionTitle(str(R.string.conversations)) }
                managedConversationRows(listRooms, mutedRoomIds, listState, listActions, archivedView = false, onOpen = onOpen, openRoomId = openRoomId, swipeActions = swipeActions, mutedForNowIds = mutedForNowIds)
            }
            // Rows that are here, with more on the way, say so underneath rather than looking complete.
            if (visibleRooms.isNotEmpty() && listLoad != ConversationListLoad.Ready) {
                item(key = "loading-more", contentType = "loading-more") { ConversationListLoadingFooter() }
            }
            // Conversations matched, messages not yet searched: that half is still searching.
            if (visibleRooms.isNotEmpty() && messageQuery.isNotEmpty() && stillSearching && !foundMessages.loading && !messagesFound) {
                item(key = "searching-messages", contentType = "searching") {
                    Text(
                        str(R.string.searching),
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                    )
                }
            }
            if (messageQuery.isNotEmpty()) messageHitRows(
                foundMessages, searchableRooms, messageQuery,
                onMore = { searchScope.launch { runCatching { messageSearch?.more() } } },
                onOpen = onOpenMessage,
            )
        }
        }
    }
    if (listActions != null) ConversationListDialogs(listState, listActions)
    val labelActions = listActions?.labels
    if (labelActions != null) {
        listState.labelling?.let { picked ->
            LabelDialog(picked, groups.labels, onSave = { add, remove ->
                listState.labelling = null
                listState.clearSelection()
                labelActions.set(picked, add, remove)
            }, onDismiss = { listState.labelling = null })
        }
        AnimatedVisibility(visible = showingLabels, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
            LabelsScreen(groups.labels, labelActions, onBack = { showingLabels = false })
        }
    }
    BackHandler(enabled = showingNewCall) { showingNewCall = false }
    AnimatedVisibility(visible = showingNewCall && onCall != null, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
        val people = remember(rooms, blockedUserIds, trashedRoomIds, severalAccounts, sendAs) {
            callable(rooms, blockedUserIds, trashedRoomIds).let { if (severalAccounts) oneRowPerRoom(it, sendAs) else it }
        }
        NewCallScreen(people, onCall = { room, video -> showingNewCall = false; onCall?.invoke(room, video) }, onBack = { showingNewCall = false })
    }
    BackHandler(enabled = showingNewChat && !creatingDirectRoom) { showingNewChat = false }
    // Messages opens "New chat" with its fragment open transition and closes it with the close one.
    AnimatedVisibility(visible = showingNewChat, enter = SendMotion.openEnter, exit = SendMotion.closeExit) {
        NewConversationScreen(
            value = matrixUserId,
            onValue = { matrixUserId = it },
            creating = creatingDirectRoom,
            onBack = { if (!creatingDirectRoom) showingNewChat = false },
            onCreate = { userId, accountId ->
                onCreateDirectRoom(userId, accountId)
                showingNewChat = false
            },
            onCreateGroup = { name, members, accountId ->
                onCreateGroup(name, members, accountId)
                matrixUserId = ""
                showingNewChat = false
            },
            people = people,
            onOpen = { accountId, roomId, name ->
                matrixUserId = ""
                showingNewChat = false
                people?.open?.invoke(accountId, roomId, name)
            },
        )
    }
}

/** The list before there is anything in it: what to do about that. */
@Composable
private fun EmptyInbox(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.padding(horizontal = 40.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(96.dp).background(colors.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(StartChatGlyph, contentDescription = null, tint = colors.onSecondaryContainer, modifier = Modifier.size(40.dp))
        }
        Spacer(Modifier.height(24.dp))
        Text(str(R.string.no_conversations_are_available_yet), style = MaterialTheme.typography.titleMedium, color = colors.onSurface, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            str(R.string.tap_start_chat_to_write_to_someone),
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/** How long an accepted conversation may take to come through sync before it is left to the list. */
private const val REQUEST_SYNC_MS = 20_000L

/** The list's search: a field in a pill with the filters under it, ready to type in. */
@Composable
private fun HomeSearchBar(query: String, onQuery: (String) -> Unit, filters: List<ListFilter>, filter: FilterSelection, onFilter: (FilterSelection) -> Unit, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        Surface(shape = CircleShape, color = colors.surface, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.close_search)) }
                TextField(
                    value = query,
                    onValueChange = onQuery,
                    placeholder = { Text(str(R.string.search_messages)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f).focusRequester(focus),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
                if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Filled.Close, contentDescription = str(R.string.clear)) }
            }
        }
        FilterChips(filters, filter, onFilter, Modifier.padding(bottom = 8.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
/** The opening screen while connecting: morphing shapes over the connecting text. */
@Composable
internal fun ConnectingPane(error: String) {
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Perceived speed: the morphing shapes make the wait feel alive.
        // No minimum display time — this leaves the moment loading ends.
        LoadingShapes(Modifier.semantics { contentDescription = str(R.string.bridge_connecting) })
        Spacer(Modifier.height(16.dp))
        Text(str(R.string.connecting_to_matrix), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
    }
}

/** What a bubble shows until its conversation is open (or when it couldn't open). */
@Composable
private fun BubbleOpeningPane(error: String, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (error.isBlank()) {
            LoadingShapes()
            Spacer(Modifier.height(16.dp))
            Text(str(R.string.opening_conversation), color = colors.onSurfaceVariant)
        } else {
            Text(error, color = colors.error, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            androidx.compose.material3.TextButton(onClick = onClose) { Text(str(R.string.close)) }
        }
    }
}

@Composable
private fun NewConversationScreen(
    value: String,
    onValue: (String) -> Unit,
    creating: Boolean,
    onBack: () -> Unit,
    /** With the account to write from, where the list holds several. */
    onCreate: (userId: String, accountId: String?) -> Unit,
    onCreateGroup: (name: String, members: List<String>, accountId: String?) -> Unit,
    people: PeopleSource? = null,
    /** Opens the conversation there is with someone already. */
    onOpen: (accountId: String, roomId: String, name: String) -> Unit = { _, _, _ -> },
) {
    // Full-screen Messages-style picker: To: bar on top, contact row below. No popup dialog.
    val colors = MaterialTheme.colorScheme
    var groupMode by rememberSaveable { mutableStateOf(false) }
    var members by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var groupName by rememberSaveable { mutableStateOf("") }
    val typed = value.trim()
    val typedValid = isMatrixUserId(typed)
    val contacts by PhoneContacts.people.collectAsState()
    val known by remember(people) { people?.known ?: kotlinx.coroutines.flow.flowOf(emptyList()) }.collectAsState(emptyList())
    val knownById = remember(known) { known.associateBy { it.userId } }
    val directory = rememberDirectorySearch(people, typed)
    val accountChoice = LocalAccountChoice.current
    /** In the one list of all accounts, whom it is with says which account to write from. */
    val anyAccount = accountChoice?.unified == true
    val accountIds = accountChoice?.entries.orEmpty().map { it.id }
    var asking by remember { mutableStateOf<Pair<List<String>, (String) -> Unit>?>(null) }
    val number = if (groupMode || people?.phone == null) null else phoneNumber(typed)
    /** What a number can be written to through; asked for once a number is typed, null until there is an answer. */
    var phoneLookup by remember(people) { mutableStateOf<PhoneLookup?>(null) }
    var phoneLookupAttempt by remember { mutableStateOf(0) }
    LaunchedEffect(number != null, people, phoneLookupAttempt) {
        if (number == null) return@LaunchedEffect
        if (phoneLookup?.failed == true) phoneLookup = null
        phoneLookup = people?.phone?.bridges?.invoke()
    }
    var startingPhoneChat by remember { mutableStateOf(false) }
    var phoneError by remember { mutableStateOf("") }
    // Not keyed on the text: a start that fails after it changed still has to say so.
    LaunchedEffect(typed) { phoneError = "" }
    val phoneScope = rememberCoroutineScope()
    fun startPhoneChat(accounts: List<String>, bridge: PhoneBridge, number: String) {
        fun from(accountId: String) {
            if (startingPhoneChat) return
            startingPhoneChat = true
            phoneError = ""
            phoneScope.launch {
                try {
                    people?.phone?.start?.invoke(accountId, bridge, number)
                    onValue("")
                    onBack()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    phoneError = failure.message ?: str(R.string.conversation_could_not_be_created)
                } finally {
                    startingPhoneChat = false
                }
            }
        }
        accounts.singleOrNull()?.let { return from(it) }
        asking = accounts to ::from
    }
    asking?.let { (ids, onPick) -> ChooseAccountDialog(ids, onPick = { asking = null; onPick(it) }, onDismiss = { asking = null }) }
    /** Not from the account that is this person. */
    fun accountsFor(userId: String) = if (anyAccount) accountChoice?.entries.orEmpty().filter { it.userId != userId }.map { it.id }.ifEmpty { accountIds } else listOf(accountChoice?.currentId ?: known.firstNotNullOfOrNull { it.pictureFrom }.orEmpty())
    fun start(userId: String) {
        val person = knownById[userId]
        fun from(accountId: String) {
            val roomId = person?.conversations?.get(accountId)
            if (roomId != null) onOpen(accountId, roomId, person.name) else onCreate(userId, accountId.takeIf { anyAccount })
        }
        when (val start = startWith(person, accountsFor(userId))) {
            is ChatStart.Open -> from(start.accountId)
            is ChatStart.Create -> from(start.accountId)
            is ChatStart.Ask -> asking = start.accountIds to ::from
        }
    }
    fun startGroup(everyone: List<String>) {
        if (!anyAccount) return onCreateGroup(groupName, everyone, null)
        val ids = accountsForGroup(everyone.mapNotNull { knownById[it] }, accountIds)
        ids.singleOrNull()?.let { return onCreateGroup(groupName, everyone, it) }
        asking = ids to { onCreateGroup(groupName, everyone, it) }
    }
    val valid = !creating && if (groupMode) members.isNotEmpty() || typedValid else typedValid
    fun addTypedMember() {
        if (typedValid && typed !in members) members = members + typed
        if (typedValid) onValue("")
    }
    fun leaveGroupMode() {
        groupMode = false
        members = emptyList()
        groupName = ""
    }
    val create = {
        if (groupMode) {
            val everyone = if (typedValid) (members + typed).distinct() else members
            startGroup(everyone)
        } else start(typed)
    }
    BackHandler(enabled = groupMode && !creating) { leaveGroupMode() }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val fieldColors = TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
    )
    Scaffold(
        containerColor = colors.surfaceContainer,
        topBar = {
            Surface(color = colors.surfaceContainer, modifier = Modifier.statusBarsPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { if (groupMode) leaveGroupMode() else onBack() }, enabled = !creating) {
                        Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back))
                    }
                    Text(
                        text = if (groupMode) str(R.string.new_group_chat) else str(R.string.new_chat),
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = create, enabled = valid) {
                        Text(if (creating) str(R.string.creating) else str(R.string.create))
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding).imePadding().padding(horizontal = 16.dp).padding(top = 8.dp),
        ) {
            if (accountChoice != null && accountChoice.several && !anyAccount && !groupMode) {
                AccountPicker(
                    onPick = { id ->
                        val typedSoFar = value
                        onValue("")
                        onBack()
                        accountChoice.onNewChatFrom(id, typedSoFar)
                    },
                    enabled = !creating && !startingPhoneChat,
                )
                Spacer(Modifier.height(12.dp))
            }
            // Messages: light "To:" pill on the tinted page, keyboard up immediately; group members become chips.
            Surface(
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                shape = RoundedCornerShape(28.dp),
                color = colors.surface,
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.Center,
                    itemVerticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(text = str(R.string.to_2), style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                    members.forEach { member ->
                        InputChip(
                            selected = false,
                            onClick = { members = members - member },
                            enabled = !creating,
                            label = { Text(knownById[member]?.name ?: member, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                            trailingIcon = { Icon(Icons.Filled.Close, contentDescription = str(R.string.remove, member), modifier = Modifier.size(18.dp)) },
                            shape = RoundedCornerShape(50),
                        )
                    }
                    TextField(
                        value = value,
                        onValueChange = onValue,
                        placeholder = { Text(str(R.string.name_or_matrix_id)) },
                        singleLine = true,
                        enabled = !creating,
                        keyboardOptions = KeyboardOptions(imeAction = if (groupMode) ImeAction.Next else ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onNext = { addTypedMember() },
                            onDone = { if (valid) create() },
                        ),
                        modifier = Modifier.weight(1f).widthIn(min = 160.dp).focusRequester(focus),
                        colors = fieldColors,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            if (groupMode) {
                Surface(
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = RoundedCornerShape(28.dp),
                    color = colors.surface,
                ) {
                    TextField(
                        value = groupName,
                        onValueChange = { groupName = it },
                        placeholder = { Text(str(R.string.group_name_optional)) },
                        singleLine = true,
                        enabled = !creating,
                        leadingIcon = { Icon(Icons.Outlined.Groups, contentDescription = null) },
                        modifier = Modifier.fillMaxSize(),
                        colors = fieldColors,
                    )
                }
                Spacer(Modifier.height(12.dp))
            } else {
                // Messages: tonal "Create group" pill under the To: field.
                FilledTonalButton(
                    onClick = {
                        groupMode = true
                        addTypedMember()
                    },
                    // A chat being started closes this screen when it is there, and a group begun meanwhile with it.
                    enabled = !creating && !startingPhoneChat,
                    shape = RoundedCornerShape(50),
                ) {
                    Icon(Icons.Outlined.GroupAdd, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(str(R.string.create_group))
                }
                Spacer(Modifier.height(12.dp))
            }
            // Worked out when its inputs change, not on every recomposition of the picker.
            val (left, more) = remember(known, directory.found, knownById, members, typed, contacts, groupMode) {
                pickerPeople(known, directory.found, knownById.keys, members.toSet(), typed, contacts?.keys.orEmpty(), groupMode)
            }
            if (typed.isBlank()) {
                if (groupMode || known.isEmpty()) Text(
                    text = if (groupMode) {
                        str(R.string.add_everyone_who_should_be_in_it)
                    } else {
                        str(R.string.enter_a_full_matrix_id_like_bob)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            } else if (typedValid) {
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                        .clickable(enabled = !creating) { if (groupMode) addTypedMember() else start(typed) }
                        .padding(horizontal = 4.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val (avatarBg, avatarFg) = avatarPalette(typed)
                    Box(
                        modifier = Modifier.size(48.dp).background(avatarBg, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = "?", style = MaterialTheme.typography.titleMedium, color = avatarFg)
                    }
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (groupMode) str(R.string.add, typed) else if (knownById[typed]?.conversations.isNullOrEmpty()) str(R.string.create_chat_with, typed) else str(R.string.open_chat_with, typed),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.onSurface,
                        )
                        Text(
                            text = if (groupMode || knownById[typed]?.conversations.isNullOrEmpty()) str(R.string.end_to_end_encrypted) else knownById[typed]?.name.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                        )
                    }
                }
            } else if (phoneLookup?.takeIf { number != null }?.let { it.failed || it.byAccount.isNotEmpty() } != true && left.isEmpty() && more.isEmpty() && contacts?.values.orEmpty().none { matchesContact(it, typed) }) {
                Text(
                    text = if (directory.searching || number != null && phoneLookup == null) str(R.string.searching) else str(R.string.nobody_found_by_that_name_a_full),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            if (creating) {
                Spacer(Modifier.height(12.dp))
                Text(text = str(R.string.creating_encrypted_conversation), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            if (number != null) {
                phoneChoices(phoneLookup?.byAccount.orEmpty()).forEach { (bridge, accounts) ->
                    Text(
                        text = str(R.string.message_number_on, number, bridge.label),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                            .clickable(enabled = !creating && !startingPhoneChat) { startPhoneChat(accounts, bridge, number) }
                            .heightIn(min = 56.dp).padding(horizontal = 4.dp, vertical = 16.dp),
                    )
                }
                if (phoneLookup?.failed == true) {
                    Text(str(R.string.couldnt_check_which_networks), style = MaterialTheme.typography.bodyMedium, color = colors.error)
                    TextButton(onClick = { phoneLookupAttempt++ }) { Text(str(R.string.try_again)) }
                }
            }
            // Whatever has become of the text since, what was started is told.
            if (startingPhoneChat) Text(str(R.string.starting_the_chat), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (phoneError.isNotEmpty()) Text(phoneError, style = MaterialTheme.typography.bodyMedium, color = colors.error)
            fun pick(userId: String) {
                if (!groupMode) return start(userId)
                members = members + userId
                onValue("")
            }
            /** Shown where it isn't the same for everyone and nothing will be asked. */
            fun from(person: KnownPerson): AccountEntry? {
                if (!anyAccount || groupMode) return null
                val id = when (val start = startWith(person, accountsFor(person.userId))) {
                    is ChatStart.Open -> start.accountId
                    is ChatStart.Create -> start.accountId
                    is ChatStart.Ask -> return null
                }
                return accountChoice?.entries?.firstOrNull { it.id == id }
            }
            PhoneContactPicker(typed, leaveOut = members, enabled = !creating, modifier = Modifier.padding(top = 8.dp), onPick = { pick(it.userId) }) {
                peopleSection(str(R.string.people_you_know), left, enabled = !creating, from = ::from, onPick = { pick(it.userId) })
                peopleSection(str(R.string.from_the_directory), more, enabled = !creating, from = ::from, onPick = { pick(it.userId) })
            }
        }
    }
}

/** Messages-style list timestamp: "Now", "5 min" within the hour, time today, weekday this week, otherwise the date. */
internal fun conversationTimestamp(context: android.content.Context, timestampMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
    val age = nowMillis - timestampMillis
    if (age in -DateUtils.MINUTE_IN_MILLIS until DateUtils.MINUTE_IN_MILLIS) return str(R.string.now)
    if (age in 0 until DateUtils.HOUR_IN_MILLIS) return str(R.string.min, age / DateUtils.MINUTE_IN_MILLIS)
    if (DateUtils.isToday(timestampMillis)) return DateUtils.formatDateTime(context, timestampMillis, DateUtils.FORMAT_SHOW_TIME)
    if (age in 0 until 6 * DateUtils.DAY_IN_MILLIS) {
        return DateUtils.formatDateTime(context, timestampMillis, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY)
    }
    val sameYear = java.util.Calendar.getInstance().run {
        timeInMillis = nowMillis
        val year = get(java.util.Calendar.YEAR)
        timeInMillis = timestampMillis
        year == get(java.util.Calendar.YEAR)
    }
    val yearFlag = if (sameYear) DateUtils.FORMAT_NO_YEAR else DateUtils.FORMAT_SHOW_YEAR
    return DateUtils.formatDateTime(context, timestampMillis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or yearFlag)
}

/** Offers the conversation just written to in the share sheet, under its picture where that can be had. */
private suspend fun offerToShare(repository: MatrixRepository, roomId: String, name: String, dmUserId: String?, avatarUrl: String?) {
    val picture = avatarUrl?.let {
        try {
            repository.avatarBitmap(it, 144)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("MainActivity", "No picture for $roomId", error)
            null
        }
    }
    MessageNotifier.publishConversationShortcut(repository.accountContext, roomId, name, dmUserId, picture)
}
