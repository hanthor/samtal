package dev.send.matrix

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.util.Log
import dev.send.matrix.notifications.NotificationRouter
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The account Send held before it could hold several, and the first one on a new install. Its files, preferences and
 * Keystore key keep the places and names they always had, so an update moves nothing: the store with the encryption
 * keys can't get lost on the way.
 */
internal const val FIRST_ACCOUNT = "first"

/** Every signed-in account keeps a connection of its own while Send runs, so there is an end to how many. */
internal const val MAX_ACCOUNTS = 5

/** WorkManager input naming the account a job is for. Jobs queued before there were several don't have it. */
internal const val WORK_ACCOUNT = "account"

/** A window showing one account; what is asked for with it as the [Context] is that account's. */
internal interface AccountWindow {
    val shownAccountId: String
}

/**
 * The app's context as [accountId] has it: files and preferences opened through it are that account's own. The cache
 * and [getApplicationContext] stay the app's, for libraries and app-wide settings.
 */
internal class AccountContext(context: Context, val accountId: String) : ContextWrapper(context.applicationContext) {
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        super.getSharedPreferences(accountPreferences(accountId, name), mode)

    override fun getFilesDir(): File = accountDir(super.getFilesDir(), accountId)

    companion object {
        /** [context] itself when it is an account's already, otherwise that of the account it shows, or of the active one. */
        fun of(context: Context): AccountContext = context as? AccountContext ?: AccountContext(context, context.accountId())
    }
}

/** The account [this] stands for: its own, the one its window shows, or else the active one. */
internal fun Context.accountId(): String {
    var context: Context? = this
    while (context != null) {
        if (context is AccountContext) return context.accountId
        if (context is AccountWindow) return context.shownAccountId
        context = (context as? ContextWrapper)?.baseContext
    }
    return AccountRegistry.get(this).state.value.activeId
}

/** The account a job was queued for. */
internal fun Context.forWork(input: androidx.work.Data): AccountContext = AccountContext(this, input.getString(WORK_ACCOUNT) ?: FIRST_ACCOUNT)

/** One [T] for each account, made when first asked for. */
internal class PerAccount<T : Any>(private val create: (AccountContext) -> T) {
    private val instances = HashMap<String, T>()
    private var app: Context? = null

    fun get(context: Context): T {
        val account = AccountContext.of(context)
        return synchronized(instances) {
            // Those of one run of the app; tests have several in one process.
            if (app !== account.applicationContext) {
                app = account.applicationContext
                instances.clear()
            }
            instances.getOrPut(account.accountId) { create(account) }
        }
    }

    /** Those made so far. */
    fun made(): List<T> = synchronized(instances) { instances.values.toList() }
}

/**
 * [id] (of a room or an event) as it is known outside its account: in notifications, shortcuts and jobs, where two
 * accounts can be in the same room. The first account's stay as they were.
 */
internal fun accountKey(accountId: String, id: String): String = if (accountId == FIRST_ACCOUNT) id else "$accountId|$id"

internal fun Context.accountKey(id: String): String = accountKey(accountId(), id)

/** The account and the ID in an [accountKey]. */
internal fun splitAccountKey(key: String): Pair<String, String> {
    val end = key.indexOf('|')
    return if (end > 0 && isAccountId(key.substring(0, end))) key.substring(0, end) to key.substring(end + 1) else FIRST_ACCOUNT to key
}

private fun isAccountId(value: String): Boolean = value.length == ID_LENGTH && value.all { it in '0'..'9' || it in 'a'..'f' }

private const val ID_LENGTH = 12

private fun accountPreferences(accountId: String, name: String) = if (accountId == FIRST_ACCOUNT) name else "$name.$accountId"

private fun accountDir(files: File, accountId: String) = if (accountId == FIRST_ACCOUNT) files else files.resolve("accounts/$accountId")

/** Decrypted media of [accountId], kept apart so that signing one account out leaves the others' alone. */
internal fun accountMediaDir(context: Context, accountId: String): File =
    context.cacheDir.resolve(if (accountId == FIRST_ACCOUNT) "media" else "account-media/$accountId")

internal fun storeKeyAlias(accountId: String): String =
    if (accountId == FIRST_ACCOUNT) MatrixRepository.STORE_KEY_ALIAS else "${MatrixRepository.STORE_KEY_ALIAS}.$accountId"

/** An account this device holds, with what is needed to show it before its session is open. */
internal data class SavedAccount(
    val id: String,
    /** Null for the account of an older Send until its session was opened once, and while nobody is signed in. */
    val userId: String? = null,
    val name: String? = null,
    val avatarUrl: String? = null,
    /** New messages and calls of this account notify. */
    val notifies: Boolean = true,
)

internal data class AccountsState(
    /** Never empty: with nobody signed in it is the place the next sign-in goes to. */
    val accounts: List<SavedAccount>,
    val activeId: String,
    /** Places made for an account whose sign-in hasn't finished. */
    val joining: Set<String> = emptySet(),
    /** Accounts that are signed out, but whose data may not all be gone. */
    val leaving: Set<String> = emptySet(),
) {
    val active: SavedAccount get() = accounts.first { it.id == activeId }
    val several: Boolean get() = accounts.size > 1
}

/**
 * Which accounts this device holds, and which one Send shows. Kept in one preference that is replaced as a whole, so
 * it is always the state before or after a change. Each change that touches files is announced there first: what a
 * killed process left half done is finished on the next start, and no data is ever deleted that isn't named in
 * [AccountsState.joining] (without a session in it) or [AccountsState.leaving].
 *
 * An update from a Send with one account finds nothing written yet. That means [FIRST_ACCOUNT], where it is.
 */
internal class AccountRegistry(
    context: Context,
    /** Called after every durable step; tests end the process there. */
    private val step: (String) -> Unit = {},
) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AccountsState> = _state.asStateFlow()

    private val _unified = MutableStateFlow(prefs.getBoolean(KEY_UNIFIED, true))
    /** Whether the list shows every account at once, as it does until one is picked; it has a meaning only with several. */
    val unified: StateFlow<Boolean> = _unified.asStateFlow()

    fun setUnified(on: Boolean) {
        prefs.edit().putBoolean(KEY_UNIFIED, on).apply()
        _unified.value = on
    }

    init {
        finishInterrupted()
    }

    /** Makes room for another account and returns its ID; it counts once [signedIn] is told of it. */
    @Synchronized
    fun prepare(): String {
        val current = _state.value
        check(current.accounts.size < MAX_ACCOUNTS) { plural(R.plurals.samtal_holds_up_to_accounts, MAX_ACCOUNTS) }
        val id = UUID.randomUUID().toString().replace("-", "").take(ID_LENGTH)
        save(current.copy(joining = current.joining + id))
        return id
    }

    /** The session of [id] is saved: from here on the account stays, and a new one is shown. */
    @Synchronized
    fun signedIn(id: String, userId: String) {
        val current = _state.value
        val known = current.accounts.firstOrNull { it.id == id }
        val next = when {
            known == null -> current.copy(accounts = current.accounts + SavedAccount(id, userId), activeId = id, joining = current.joining - id)
            known.userId == userId -> return
            else -> current.copy(accounts = current.accounts.map { if (it.id == id) SavedAccount(id, userId) else it })
        }
        save(next)
    }

    /** The sign-in into [id] was given up; false when it had gone through already. */
    @Synchronized
    fun abandon(id: String): Boolean {
        if (id !in _state.value.joining) return false
        wipe(id)
        save(_state.value.run { copy(joining = joining - id) })
        return true
    }

    /** [id] is signed out: whatever happens, its data goes from here on. */
    @Synchronized
    fun leaving(id: String) = save(_state.value.run { copy(leaving = leaving + id) })

    /** Deletes what is left of [id] and forgets it; another account is shown in its place. */
    @Synchronized
    fun left(id: String) {
        wipe(id)
        // The rows in the phone's contacts are for all accounts. Before it is saved: an interruption comes back here.
        if (_state.value.accounts.none { it.id != id }) {
            ContactRows.turnOff(app)
            step("contacts")
        }
        save(_state.value.without(id))
    }

    @Synchronized
    fun activate(id: String) {
        val current = _state.value
        if (id != current.activeId && current.accounts.any { it.id == id }) save(current.copy(activeId = id))
    }

    @Synchronized
    fun setProfile(id: String, name: String?, avatarUrl: String?) = change(id) { it.copy(name = name, avatarUrl = avatarUrl) }

    @Synchronized
    fun setNotifies(id: String, notifies: Boolean) = change(id) { it.copy(notifies = notifies) }

    fun account(id: String): SavedAccount? = _state.value.accounts.firstOrNull { it.id == id }

    private fun change(id: String, transform: (SavedAccount) -> SavedAccount) {
        val current = _state.value
        val next = current.copy(accounts = current.accounts.map { if (it.id == id) transform(it) else it })
        if (next != current) save(next)
    }

    /** Runs before anything opens a session: nothing uses the places it deletes. */
    private fun finishInterrupted() {
        for (id in _state.value.leaving) left(id)
        for (id in _state.value.joining) {
            // Killed after the session was saved: the homeserver knows this device, so it is an account.
            if (hasSession(app, id)) save(_state.value.run { copy(accounts = accounts + SavedAccount(id), joining = joining - id) }) else abandon(id)
        }
    }

    private fun wipe(id: String) = wipeAccount(app, id, step)

    private fun load(): AccountsState = parseAccounts(prefs.getString(KEY, null)) ?: run {
        // Nothing written yet, or unreadable: the accounts are those whose sessions are here.
        val others = app.filesDir.resolve("accounts").list().orEmpty().filter { isAccountId(it) && hasSession(app, it) }.sorted()
        val ids = if (others.isEmpty() || hasSession(app, FIRST_ACCOUNT)) listOf(FIRST_ACCOUNT) + others else others
        AccountsState(ids.map { SavedAccount(it) }, ids.first())
    }

    private fun save(next: AccountsState) {
        check(prefs.edit().putString(KEY, accountsJson(next)).commit()) { str(R.string.the_accounts_could_not_be_saved) }
        _state.value = next
        step("saved")
    }

    companion object {
        internal const val PREFS = "accounts"
        private const val KEY = "state"
        private const val KEY_UNIFIED = "unified"

        @Volatile private var instance: AccountRegistry? = null

        fun get(context: Context): AccountRegistry {
            // One for each run of the app; tests have several in one process.
            val app = context.applicationContext
            return instance?.takeIf { it.app === app } ?: synchronized(this) {
                instance?.takeIf { it.app === app } ?: AccountRegistry(app).also { instance = it }
            }
        }
    }
}

/** The state once [id] is gone. */
internal fun AccountsState.without(id: String): AccountsState {
    val rest = accounts.filterNot { it.id == id }.ifEmpty { listOf(SavedAccount(FIRST_ACCOUNT)) }
    return copy(
        accounts = rest,
        activeId = if (rest.any { it.id == activeId }) activeId else rest.first().id,
        joining = joining - id,
        leaving = leaving - id,
    )
}

internal fun accountsJson(state: AccountsState): String = JSONObject()
    .put("active", state.activeId)
    .put("joining", JSONArray(state.joining))
    .put("leaving", JSONArray(state.leaving))
    .put(
        "accounts",
        JSONArray(state.accounts.map { JSONObject().put("id", it.id).put("user", it.userId).put("name", it.name).put("avatar", it.avatarUrl).put("notifies", it.notifies) }),
    )
    .toString()

/** Null for anything [accountsJson] didn't write. */
internal fun parseAccounts(json: String?): AccountsState? = runCatching {
    val root = JSONObject(json ?: return null)
    fun ids(name: String) = root.getJSONArray(name).let { array -> List(array.length()) { array.getString(it) } }.filterTo(LinkedHashSet()) { it == FIRST_ACCOUNT || isAccountId(it) }
    val list = root.getJSONArray("accounts")
    val accounts = List(list.length()) { index ->
        list.getJSONObject(index).run {
            fun text(name: String) = if (isNull(name)) null else getString(name)
            SavedAccount(getString("id"), text("user"), text("name"), text("avatar"), optBoolean("notifies", true))
        }
    }.filter { it.id == FIRST_ACCOUNT || isAccountId(it.id) }
    if (accounts.isEmpty()) return null
    val active = root.getString("active")
    AccountsState(accounts, if (accounts.any { it.id == active }) active else accounts.first().id, ids("joining"), ids("leaving"))
}.getOrNull()

/** Whether [id] has a saved session, without opening it. */
private fun hasSession(app: Context, id: String): Boolean =
    app.getSharedPreferences(accountPreferences(id, MatrixRepository.PREFS), Context.MODE_PRIVATE).contains(MatrixRepository.KEY_SESSION)

/** The first account's preferences; the others' are found by their name. */
private val FIRST_ACCOUNT_PREFERENCES = listOf(MatrixRepository.PREFS, "scheduled_messages", "message_reminders", "live_location", "send_push", "quiet_hours") +
    MatrixRepository.SEALED_NAMES.map { "sealed_$it" }

/**
 * Deletes a store the SDK may still be writing to: what it was doing when it was closed runs on for a moment, and a file
 * written while the folder is emptied would stay behind with it. The search index even makes the folder anew when it comes
 * to a room it had nothing of yet, so it has to stay away for a moment before it counts as deleted.
 */
internal fun File.deleteStore() {
    if (!exists()) return
    var gone = 0
    repeat(STORE_DELETIONS) {
        val away = !exists()
        if (!away) deleteRecursively()
        gone = if (away) gone + 1 else 0
        if (gone == STORE_GONE_LOOKS) return
        Thread.sleep(STORE_DELETION_PAUSE_MS)
    }
    if (exists()) android.util.Log.w("Accounts", "A signed-out account's store is still there: ${walk().count()} files")
}

private const val STORE_DELETIONS = 40
private const val STORE_DELETION_PAUSE_MS = 50L

/** How many looks in a row, [STORE_DELETION_PAUSE_MS] apart, have to find nothing. */
private const val STORE_GONE_LOOKS = 8

/** Deletes everything [id] kept on this device. Can be repeated after an interruption. */
internal fun wipeAccount(app: Context, id: String, step: (String) -> Unit = {}) {
    if (id == FIRST_ACCOUNT) {
        app.filesDir.resolve(MatrixRepository.STORE_DIR).deleteStore()
        step("store")
        app.filesDir.resolve("scheduled").deleteRecursively()
        app.filesDir.resolve(WALLPAPER_DIR).deleteRecursively()
        step("files")
        FIRST_ACCOUNT_PREFERENCES.forEach {
            app.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
            step(it)
        }
        // These two files hold something of the phone's as well.
        NudgeStore.wipeFirst(app)
        step("nudges")
        NotificationRouter.wipeFirst(app)
        step("notified")
    } else {
        accountDir(app.filesDir, id).deleteStore()
        step("files")
        val suffix = ".$id.xml"
        app.dataDir.resolve("shared_prefs").list().orEmpty().filter { it.endsWith(suffix) }.forEach { file ->
            val name = file.removeSuffix(".xml")
            // Emptied first: something may still hold it open.
            app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
            app.deleteSharedPreferences(name)
            step(name)
        }
    }
    // The lock's file is the phone's, with every account's locked conversations in it.
    AppLock.get(app).onSignedOut(id)
    SendSettings.get(app).forgetSender(id)
    step("locked")
    accountMediaDir(app, id).deleteRecursively()
    step("media")
    try {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(storeKeyAlias(id))
    } catch (failure: Exception) {
        // The key alone opens nothing.
        Log.w("SendAccounts", "The key of a signed-out account could not be removed", failure)
    }
    // After the entry is gone: the instance made for this account, if any, must not keep the deleted key cached
    // for a later sign-in, nor what its sealed values were last kept as for files just emptied.
    MatrixRepository.forgetSealedCaches(id)
    step("key")
}
