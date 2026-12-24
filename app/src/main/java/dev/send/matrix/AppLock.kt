package dev.send.matrix

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationContent
import dev.send.matrix.notifications.NotificationRouter
import dev.send.matrix.notifications.NotificationRules
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine

/** When Send asks again after it was left. */
enum class LockAfter(@StringRes private val labelRes: Int, internal val millis: Long?) {
    Off(R.string.off, null),
    AtOnce(R.string.at_once, 0),
    Minute(R.string.after_1_minute, DateUtils.MINUTE_IN_MILLIS),
    Hour(R.string.after_1_hour, DateUtils.HOUR_IN_MILLIS),
    ;

    val label: String get() = str(labelRes)
}

/** How asking for the fingerprint, face or screen lock ended. */
internal sealed interface Unlock {
    data object Done : Unlock
    data object Cancelled : Unlock
    /** The phone has no screen lock, so there is nothing to ask for. */
    data object NoScreenLock : Unlock
    data class Failed(val message: String) : Unlock
}

internal fun interface Authenticator {
    suspend fun ask(activity: Activity, title: String): Unlock

    /** For what hands the account over: a fingerprint (or a face that Android rates as safe) wherever one is set up. */
    suspend fun askStrictly(activity: Activity, title: String): Unlock = ask(activity, title)
}

/** The screen lock is always among the choices, so the lock works without a fingerprint reader too. */
internal const val UNLOCK_WITH = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

/** Android's own prompt: fingerprint or face, or the screen lock's PIN, pattern or password. */
internal object SystemAuthenticator : Authenticator {
    override suspend fun ask(activity: Activity, title: String): Unlock = ask(activity, title, UNLOCK_WITH)

    override suspend fun askStrictly(activity: Activity, title: String): Unlock = ask(activity, title, strictly(activity))

    /** The screen lock's PIN only stands in on phones without a fingerprint set up. */
    internal fun strictly(context: Context): Int {
        val strong = BiometricManager.Authenticators.BIOMETRIC_STRONG
        return if (context.getSystemService(BiometricManager::class.java)?.canAuthenticate(strong) == BiometricManager.BIOMETRIC_SUCCESS) strong
        else BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }

    private suspend fun ask(activity: Activity, title: String, with: Int): Unlock {
        if (!activity.getSystemService(KeyguardManager::class.java).isDeviceSecure) return Unlock.NoScreenLock
        return suspendCancellableCoroutine { waiting ->
            val cancel = CancellationSignal()
            waiting.invokeOnCancellation { cancel.cancel() }
            fun end(result: Unlock) { if (waiting.isActive) waiting.resume(result) }
            BiometricPrompt.Builder(activity)
                .setTitle(title)
                .setAllowedAuthenticators(with)
                .apply {
                    // Android wants a way out where the screen lock isn't one.
                    if (with and BiometricManager.Authenticators.DEVICE_CREDENTIAL == 0) setNegativeButton(str(R.string.cancel), activity.mainExecutor) { _, _ -> end(Unlock.Cancelled) }
                }
                .setConfirmationRequired(false)
                .build()
                .authenticate(cancel, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = end(Unlock.Done)
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = end(
                        when (errorCode) {
                            BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_CANCELED -> Unlock.Cancelled
                            BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL -> Unlock.NoScreenLock
                            else -> Unlock.Failed(errString?.toString().orEmpty().ifBlank { str(R.string.that_didnt_work_try_again) })
                        },
                    )
                })
        }
    }
}

/**
 * The app lock, the locked conversations and what notifications may say. It keeps people who hold the unlocked phone
 * out of Send's screens; it encrypts nothing, and whoever knows the phone's screen lock can open it. Kept on this
 * device only.
 *
 * Send counts as left when none of its windows with conversations ([MainActivity], its bubbles) is on screen any more;
 * a call isn't one of them. A new process always asks.
 */
internal class AppLock(
    private val context: Context,
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
    /** Runs on while the phone sleeps and can't be set by hand. */
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : Application.ActivityLifecycleCallbacks {
    var authenticator: Authenticator = SystemAuthenticator

    private val _after = MutableStateFlow(entry(KEY_AFTER, LockAfter.Off))
    val after: StateFlow<LockAfter> = _after.asStateFlow()

    private val _blockScreenshots = MutableStateFlow(prefs.getBoolean(KEY_SCREENSHOTS, false))
    val blockScreenshots: StateFlow<Boolean> = _blockScreenshots.asStateFlow()

    private val _rules = MutableStateFlow(
        NotificationRules(entry(KEY_CONTENT, NotificationContent.Full), _after.value != LockAfter.Off, prefs.getStringSet(KEY_CONVERSATIONS, null)?.toSet().orEmpty()),
    )
    /** What may show outside Send's own screens: notifications, the widget, shortcuts. */
    val rules: StateFlow<NotificationRules> = _rules.asStateFlow()

    /** Send has to be unlocked before it shows anything. */
    var locked by mutableStateOf(_after.value != LockAfter.Off)
        private set

    /** The locked conversations were opened, until they or Send are left. */
    var conversationsOpen by mutableStateOf(false)

    private val activities = LinkedHashSet<Activity>()
    private val shown = LinkedHashSet<Activity>()
    /** What Android was last told about each one's picture in Recents; it can't be asked. */
    internal val recentsPictures = HashMap<Activity, Boolean>()
    private var leftAt: Long? = null
    /** Send itself opened a picker or the camera, which hands something back. */
    private var expectingResult = false

    /** [room] is the room's [accountKey] here and wherever this file speaks of conversations: two accounts can be in one room. */
    fun isConversationLocked(room: String?): Boolean = room != null && room in _rules.value.lockedRooms

    /** Whether [room] may show now: it isn't locked, or the locked conversations are open. */
    fun mayShow(room: String): Boolean = conversationsOpen || !isConversationLocked(room)

    /** [locked], also right for a Send that has been away long enough but isn't back on screen yet. */
    fun needsUnlock(): Boolean = locked || (shown.isEmpty() && awayTooLong())

    private fun awayTooLong(): Boolean {
        val left = leftAt ?: return false
        return clock() - left >= patience(_after.value.millis ?: return false)
    }

    /** Coming back from a picker or the camera within [RESULT_MS] isn't coming back to Send: the picture would be lost. */
    private fun patience(millis: Long): Long = if (expectingResult) maxOf(millis, RESULT_MS) else millis

    fun unlocked() {
        locked = false
        leftAt = null
    }

    fun setAfter(after: LockAfter) {
        prefs.edit().putString(KEY_AFTER, after.name).apply()
        _after.value = after
        if (after == LockAfter.Off) locked = false
        changeRules { it.copy(appLock = after != LockAfter.Off) }
    }

    fun setNotificationContent(content: NotificationContent) {
        prefs.edit().putString(KEY_CONTENT, content.name).apply()
        changeRules { it.copy(content = content) }
    }

    fun setBlockScreenshots(block: Boolean) {
        prefs.edit().putBoolean(KEY_SCREENSHOTS, block).apply()
        _blockScreenshots.value = block
        activities.forEach(::protect)
    }

    /** Moves [room] to the locked conversations or back. The caller has asked for the fingerprint or screen lock. */
    fun setConversationLocked(room: String, locked: Boolean) {
        val rooms = _rules.value.lockedRooms.let { if (locked) it + room else it - room }
        prefs.edit().putStringSet(KEY_CONVERSATIONS, rooms).apply()
        _rules.value = _rules.value.copy(lockedRooms = rooms)
        val (account, roomId) = splitAccountKey(room)
        MessageNotifier.forget(AccountContext(context, account), roomId)
        activities.forEach(::protect)
    }

    /** [accountId]'s locked conversations are forgotten; the others', and the app lock itself, which is the phone's, stay. */
    fun onSignedOut(accountId: String) {
        val rooms = _rules.value.lockedRooms.filterTo(HashSet()) { splitAccountKey(it).first != accountId }
        prefs.edit().run { if (rooms.isEmpty()) remove(KEY_CONVERSATIONS) else putStringSet(KEY_CONVERSATIONS, rooms) }.commit()
        _rules.value = _rules.value.copy(lockedRooms = rooms)
        conversationsOpen = false
    }

    private fun changeRules(change: (NotificationRules) -> NotificationRules) {
        val before = _rules.value
        _rules.value = change(before)
        // What is already in the shade or on the home screen was made by the old rules. The list still counts it as unread.
        if (_rules.value != before) {
            AccountRegistry.get(context).state.value.accounts.forEach { MessageNotifier.clearShown(AccountContext(context, it.id)) }
        }
        activities.forEach(::protect)
    }

    /** Keeps [activity] out of Recents' pictures while there is a lock, and out of screenshots if that was asked for. */
    fun protect(activity: Activity) {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        if (_blockScreenshots.value) activity.window.addFlags(secure) else activity.window.clearFlags(secure)
        val picture = !_rules.value.appLock && (activity as? MainActivity)?.gate?.showsLocked != true
        activity.setRecentsScreenshotEnabled(picture)
        recentsPictures[activity] = picture
    }

    /** [activity] opens something that hands a result back. */
    fun expectResult() {
        expectingResult = true
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        activities += activity
        protect(activity)
    }

    override fun onActivityStarted(activity: Activity) {
        if (activity !is MainActivity) return
        if (shown.isEmpty() && awayTooLong()) lock()
        if (shown.isEmpty() && leftAt?.let { clock() - it >= patience(0) } == true) closeConversations()
        shown += activity
        expectingResult = false
        leftAt = null
        activity.gate.lockChanged()
    }

    override fun onActivityStopped(activity: Activity) {
        if (activity !is MainActivity) return
        shown -= activity
        // Turning the phone or changing the font size isn't leaving.
        if (shown.isNotEmpty() || activity.isChangingConfigurations) return
        leftAt = clock()
        if (expectingResult) return
        if (_after.value == LockAfter.AtOnce) lock()
        closeConversations()
    }

    override fun onActivityDestroyed(activity: Activity) {
        activities -= activity
        recentsPictures -= activity
        shown -= activity
    }

    override fun onActivityResumed(activity: Activity) {
        // Back from something that covered Send without hiding it.
        if (activity is MainActivity) expectingResult = false
    }

    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    private fun lock() {
        locked = true
        conversationsOpen = false
        gatesChanged()
    }

    private fun closeConversations() {
        conversationsOpen = false
        gatesChanged()
    }

    private fun gatesChanged() = activities.forEach { (it as? MainActivity)?.gate?.lockChanged() }

    private inline fun <reified T : Enum<T>> entry(key: String, default: T): T =
        prefs.getString(key, null)?.let { saved -> enumValues<T>().firstOrNull { it.name == saved } } ?: default

    companion object {
        private const val PREFS = "send_lock"
        private const val KEY_AFTER = "after"
        private const val KEY_SCREENSHOTS = "block_screenshots"
        private const val KEY_CONTENT = "notification_content"
        private const val KEY_CONVERSATIONS = "conversations"
        internal const val RESULT_MS = 2 * DateUtils.MINUTE_IN_MILLIS

        @Volatile private var instance: AppLock? = null

        fun get(context: Context): AppLock {
            // One for each run of the app; tests have several in one process.
            val app = context.applicationContext
            return instance?.takeIf { it.context === app } ?: synchronized(this) {
                instance?.takeIf { it.context === app } ?: AppLock(app).also(::use)
            }
        }

        /** What may show of the account [context] stands for; asked by that account's room IDs. */
        fun rules(context: Context): NotificationRules = get(context).rules.value.of(context.accountId())

        /** Makes [lock] the one everything asks; tests bring their own clock. */
        internal fun use(lock: AppLock) {
            val app = lock.context as Application
            instance?.takeIf { it.context === app }?.let(app::unregisterActivityLifecycleCallbacks)
            app.registerActivityLifecycleCallbacks(lock)
            instance = lock
        }
    }
}

/** What one window ([MainActivity] or a bubble) has to hold back, and unlocking it. */
internal class LockGate(private val activity: MainActivity) {
    enum class Reason(@StringRes private val titleRes: Int) {
        App(R.string.samtal_is_locked),
        Conversation(R.string.this_conversation_is_locked),
        List(R.string.these_conversations_are_locked),
        ;

        val title: String get() = str(titleRes)
    }

    val lock = AppLock.get(activity)

    private var roomId by mutableStateOf<String?>(null)
    private var lockedList by mutableStateOf(false)

    /** Something of the locked conversations is on this window, or was when it was covered. */
    val showsLocked: Boolean get() = lockedList || lock.isConversationLocked(roomId)

    val reason: Reason? get() = when {
        lock.locked -> Reason.App
        showsLocked && !lock.conversationsOpen -> if (lock.isConversationLocked(roomId)) Reason.Conversation else Reason.List
        else -> null
    }

    /** Counts [lockChanged]'s covers: each one needs its own recomposition to come off again. */
    var covers by mutableIntStateOf(0)
        private set
    private var hidden = emptyList<View>()
    /** What the window's content was last composed for; anything but null has nothing to hide. */
    private var composedFor: Reason? = null

    /** The window reports what it shows: the open conversation, and whether the list of locked ones is open. */
    fun showing(roomId: String?, lockedList: Boolean) {
        val before = showsLocked
        this.roomId = roomId
        this.lockedList = lockedList
        if (before && !showsLocked) lock.conversationsOpen = false
        lock.protect(activity)
    }

    /**
     * Compose draws the lock screen in the next frame at the earliest, and the window would first show its old picture:
     * so all of the window's views, dialogs and menus included, are hidden at once.
     */
    fun lockChanged() {
        if (reason == null) return
        // Nobody sees the conversation, so its messages notify and count as unread again.
        NotificationRouter.openRoomId = null
        NotificationRouter.openThreadRoot = null
        if (composedFor != null) return
        hidden = hidden + WindowInspector.getGlobalWindowViews()
            .filter { it.owner() === activity }
            .map { if (it === activity.window.decorView) activity.findViewById(android.R.id.content) else it }
            .filter { it.visibility == View.VISIBLE }
            .onEach { it.visibility = View.INVISIBLE }
        covers++
    }

    /** Compose is done and shows the lock screen for [reason], or Send for null: that may be seen. */
    fun composed(reason: Reason?) {
        composedFor = reason
        hidden.forEach { it.visibility = View.VISIBLE }
        hidden = emptyList()
    }

    /** Asks for the fingerprint or screen lock to open what [reason] holds back. */
    suspend fun unlock(): Unlock {
        val why = reason ?: return Unlock.Done
        val result = lock.authenticator.ask(activity, if (why == Reason.App) str(R.string.unlock_samtal) else str(R.string.unlock_conversations))
        if (result == Unlock.Done) {
            // Asked once, also when a locked conversation was open.
            if (showsLocked) lock.conversationsOpen = true
            if (why == Reason.App) lock.unlocked()
        }
        return result
    }

    /** Asks before the locked conversations open; true at once while they are. */
    suspend fun openConversations(): Boolean {
        if (lock.conversationsOpen) return true
        val open = lock.authenticator.ask(activity, str(R.string.unlock_conversations)) == Unlock.Done
        if (open) lock.conversationsOpen = true
        return open
    }

    /** Fails unless [roomId] may show, asking first where it is locked. */
    suspend fun requireOpen(roomId: String) {
        if (!lock.mayShow(roomId) && !openConversations()) error(str(R.string.this_conversation_is_locked_2))
    }

    /** Leaves the locked conversation this window is held back for, for the rest of Send. */
    fun leaveConversation() {
        roomId = null
        lockedList = false
        lock.protect(activity)
    }

    /** Locks or unlocks the open conversation for good, after asking who it is; it stays open meanwhile. */
    suspend fun changeConversation(roomId: String, locked: Boolean): Unlock {
        val result = lock.authenticator.ask(activity, if (locked) str(R.string.lock_this_conversation) else str(R.string.stop_locking_this_conversation))
        if (result == Unlock.Done) {
            if (locked) lock.conversationsOpen = true
            lock.setConversationLocked(roomId, locked)
        }
        return result
    }

    /** Asks who it is before the lock itself changes. */
    suspend fun confirm(title: String): Unlock = lock.authenticator.ask(activity, title)
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is android.content.ContextWrapper -> baseContext?.activity()
    else -> null
}

/** The activity a window's root view belongs to. The root itself only knows the application; what is inside it knows more. */
private fun View.owner(): Activity? = context.activity()
    ?: (this as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { group.getChildAt(it).owner() } }
