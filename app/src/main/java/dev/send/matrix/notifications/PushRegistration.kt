package dev.send.matrix.notifications

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.send.matrix.AccountContext
import dev.send.matrix.AccountRegistry
import dev.send.matrix.FIRST_ACCOUNT
import dev.send.matrix.MatrixRepository
import dev.send.matrix.R
import dev.send.matrix.WORK_ACCOUNT
import dev.send.matrix.accountId
import dev.send.matrix.accountKey
import dev.send.matrix.calls.CallTimings
import dev.send.matrix.forWork
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.TimeUnit
import dev.send.matrix.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.RoomListServiceState
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PublicKeySet
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage
import org.unifiedpush.android.connector.keys.DefaultKeyManager
import org.unifiedpush.android.connector.keys.KeyManager

/** How new messages reach this device. */
internal data class PushStatus(
    /** Package of the UnifiedPush distributor Send registered with, if any. */
    val distributor: String?,
    /** UnifiedPush endpoint registered as this device's Matrix pusher (its pushkey). */
    val endpoint: String?,
    /** Matrix push gateway the homeserver posts to for [endpoint]. */
    val gateway: String?,
    /** Why push isn't working, when the last registration failed. */
    val error: String?,
) {
    /** Push is live; otherwise the periodic background sync is scheduled. */
    val pushActive: Boolean get() = endpoint != null
}

/**
 * UnifiedPush first: with a distributor (e.g. ntfy) installed, Send registers for an endpoint and sets it as an
 * HTTP pusher (`Client.setPusher`) whose gateway is the distributor's Matrix gateway. Without one, Google Play services
 * deliver ([GooglePush]). Where neither works — or until registration succeeds — [BackgroundSyncWorker] runs every 15 minutes. While the process is alive, the SDK
 * sync's notification handler delivers notifications either way.
 *
 * A homeserver drops a pusher whose endpoint its gateway reports gone, without telling the phone, and nothing would
 * wake the app again: [PushCheckWorker] asks every few hours and registers anew.
 *
 * Each account has a registration (UnifiedPush's "instance"), an endpoint and a pusher of its own; the distributor is
 * the same for all of them.
 */
internal object PushRegistration {
    private const val PREFS = "send_push"
    private const val KEY_ENDPOINT = "endpoint"
    private const val KEY_GATEWAY = "gateway"
    private const val KEY_ERROR = "error"
    /** The gateway's key the last registration with Google named. */
    private const val KEY_VAPID = "vapid"
    /** [SUBSCRIPTION] of the last registration with Google. */
    private const val KEY_SUBSCRIPTION = "subscription"
    /** Raised when what earlier versions subscribed can't be trusted: 2, as they could lose an endpoint right after getting it. */
    private const val SUBSCRIPTION = 2
    /** An endpoint that was given up: kept until its pusher is gone, but no push any more. */
    private const val KEY_STALE = "stale_endpoint"
    /** Kept with the first account's, for all of them: background sync was chosen over push. */
    private const val KEY_BACKGROUND = "background_chosen"
    private const val BACKGROUND_SYNC_WORK = "background-sync"
    private const val PUSH_CHECK_WORK = "push-check"
    private const val PUSH_CHECK_HOURS = 3L
    /** Gateway for endpoints whose push server has no Matrix gateway of its own (UnifiedPush spec). */
    const val DEFAULT_MATRIX_GATEWAY = "https://matrix.gateway.unifiedpush.org/_matrix/push/v1/notify"

    /** Holds the keys that pushes are encrypted for; tests have no Android keystore. */
    internal var keys: (Context) -> KeyManager = { DefaultKeyManager(it.applicationContext) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val registering = Any()
    /** Accounts whose pusher has been looked for. */
    internal val checked: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /** Whether the homeserver has the pusher of an endpoint; null when that can't be told. Tests have no homeserver. */
    internal var pusherListed: suspend (Context, String) -> Boolean? = { context, endpoint ->
        val repository = MatrixRepository.get(context)
        if (repository.restore()) repository.hasPusher(endpoint) else null
    }
    private val _status = MutableStateFlow(PushStatus(null, null, null, null))
    /** How messages of the account on screen arrive. */
    val status: StateFlow<PushStatus> = _status.asStateFlow()

    /**
     * Bumped whenever an endpoint is gained, given up or refused, so that [awaitEndpoint] sleeps until then
     * instead of asking the preferences twice a second for up to ninety seconds per account.
     */
    private val endpointChanges = MutableStateFlow(0L)

    private fun endpointChanged() = endpointChanges.update { it + 1 }

    /** UnifiedPush distributors to choose from (package names); Send's own stands for Google Play services. */
    fun distributors(context: Context): List<String> =
        UnifiedPush.getDistributors(context).filter { !GooglePush.isOwn(context, it) || GooglePush.gateway != null }.sortedBy { GooglePush.isOwn(context, it) }

    /**
     * Called whenever a session is live. Registers again with the chosen distributor (it answers with the current
     * endpoint, which may have changed); picks one by itself where it can ([automaticDistributor]); otherwise keeps
     * the periodic background sync.
     */
    fun start(context: Context) {
        val distributor = UnifiedPush.getAckDistributor(context)
            ?: UnifiedPush.getSavedDistributor(context)
            ?: automaticDistributor(distributors(context), context.packageName, devicePrefs(context).getBoolean(KEY_BACKGROUND, false))
                ?.also { UnifiedPush.saveDistributor(context, it) }
        if (distributor != null) {
            val endpoint = prefs(context).getString(KEY_ENDPOINT, null)
            if (endpoint != null && GooglePush.isOwn(context, distributor) && checked.add(context.accountId())) checkThenRegister(context, endpoint) else register(context)
        }
        updateBackgroundSync(context)
        refreshStatus(context)
    }

    /** [start] again for an account that has no push yet: registering may have failed, offline say, or never begun. */
    fun retry(context: Context) {
        if (prefs(context).getString(KEY_ENDPOINT, null) == null) start(context)
    }

    /** Whether this account has a push endpoint, read without opening its session. */
    internal fun hasEndpoint(context: Context): Boolean = prefs(context).getString(KEY_ENDPOINT, null) != null

    /** The user picked [packageName] in the Notifications dialog, for every account. */
    fun useDistributor(context: Context, packageName: String) {
        devicePrefs(context).edit().putBoolean(KEY_BACKGROUND, false).apply()
        // Choosing another one unregisters from Google.
        if (!GooglePush.isOwn(context, packageName)) accounts(context).forEach { leaveGoogle(context, it) }
        UnifiedPush.saveDistributor(context, packageName)
        accounts(context).forEach(::register)
        refreshStatus(context)
    }

    /** The user chose background sync: drops the distributor registrations and this device's pushers. */
    fun useBackgroundSync(context: Context) {
        devicePrefs(context).edit().putBoolean(KEY_BACKGROUND, true).apply()
        val accounts = accounts(context)
        accounts.forEach { leaveGoogle(context, it) }
        accounts.forEach { UnifiedPush.unregister(it.applicationContext, instanceOf(it.accountId), keys(context)) }
        UnifiedPush.removeDistributor(context.applicationContext)
        refreshStatus(context)
        scope.launch { accounts.forEach { onUnregistered(it) } }
    }

    /**
     * A distributor gave Send an endpoint: register it with the homeserver as this device's pusher. One of Google's needs
     * the [keys] that its messages are encrypted for.
     */
    suspend fun onNewEndpoint(context: Context, endpoint: String, keys: PublicKeySet? = null) = mutex.withLock {
        val prefs = prefs(context)
        val previous = pusherOf(prefs)
        try {
            val repository = MatrixRepository.get(context)
            if (!repository.restore()) return@withLock
            val google = GooglePush.handles(endpoint)
            val gateway = if (google) checkNotNull(GooglePush.gateway?.url) { str(R.string.this_version_of_samtal_has_no_gateway) } else discoverMatrixGateway(endpoint)
            val payload = if (google) GooglePush.payload(checkNotNull(keys) { str(R.string.the_push_registration_came_without_keys) }) else null
            repository.setHttpPusher(endpoint, gateway, payload)
            prefs.edit().putString(KEY_ENDPOINT, endpoint).putString(KEY_GATEWAY, gateway).remove(KEY_ERROR).remove(KEY_STALE).commit()
            endpointChanged()
            updateBackgroundSync(context)
            if (previous != null && previous != endpoint) {
                try {
                    repository.deletePusher(previous)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w(TAG, "Previous pusher could not be removed", error)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Pusher registration failed", error)
            markRegistrationFailed(context, error.message ?: str(R.string.the_homeserver_didnt_accept_the_push_endpoint))
            updateBackgroundSync(context)
        } finally {
            refreshStatus(context)
        }
    }

    /** The distributor dropped Send (or the user switched to background sync). */
    suspend fun onUnregistered(context: Context) = mutex.withLock {
        val repository = MatrixRepository.get(context)
        pusherOf(prefs(context))?.let { endpoint ->
            try {
                if (repository.restore()) repository.deletePusher(endpoint)
            } catch (error: Exception) {
                Log.w(TAG, "Pusher could not be removed", error)
            }
        }
        prefs(context).edit().remove(KEY_ENDPOINT).remove(KEY_STALE).remove(KEY_GATEWAY).remove(KEY_ERROR).commit()
        endpointChanged()
        updateBackgroundSync(context)
        refreshStatus(context)
    }

    fun onRegistrationFailed(context: Context, reason: FailedReason) {
        val google = GooglePush.isOwn(context, UnifiedPush.getSavedDistributor(context))
        val message = if (google) str(R.string.google_play_services_didnt_answer) else when (reason) {
            FailedReason.NETWORK -> str(R.string.the_push_distributor_couldnt_reach_its_server)
            FailedReason.ACTION_REQUIRED -> str(R.string.open_your_push_distributor_to_finish_setting)
            FailedReason.VAPID_REQUIRED, FailedReason.INTERNAL_ERROR -> str(R.string.the_push_distributor_refused_the_registration)
        }
        markRegistrationFailed(context, message)
        updateBackgroundSync(context)
        refreshStatus(context)
    }

    private fun markRegistrationFailed(context: Context, message: String) {
        val prefs = prefs(context)
        val previous = pusherOf(prefs)
        prefs.edit().apply {
            if (previous != null) putString(KEY_STALE, previous)
            remove(KEY_ENDPOINT)
            remove(KEY_GATEWAY)
            putString(KEY_ERROR, message)
        }.commit()
        endpointChanged()
    }

    /** Before a server-side sign-out: deletes this device's pusher while the session still works. */
    suspend fun removePusher(context: Context, repository: MatrixRepository) {
        val endpoint = pusherOf(prefs(context)) ?: return
        try {
            repository.deletePusher(endpoint)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Pusher could not be removed before sign-out", error)
        }
    }

    /** After sign-out: the distributor registration ends with the session, and background sync with the last one. */
    fun onSignedOut(context: Context) {
        leaveGoogle(context, context)
        if (UnifiedPush.getAckDistributor(context) != null) UnifiedPush.unregister(context.applicationContext, instanceOf(context.accountId()), keys(context))
        val background = devicePrefs(context).getBoolean(KEY_BACKGROUND, false)
        prefs(context).edit().clear().commit()
        endpointChanged()
        devicePrefs(context).edit().putBoolean(KEY_BACKGROUND, background).commit()
        updateBackgroundSync(context)
        refreshStatus(context)
    }

    /** Reads [status] again; nothing for an account that isn't on screen. */
    fun refreshStatus(context: Context) {
        if (context.accountId() != AccountRegistry.get(context).state.value.activeId) return
        val prefs = prefs(context)
        _status.value = PushStatus(
            distributor = UnifiedPush.getAckDistributor(context) ?: UnifiedPush.getSavedDistributor(context),
            endpoint = prefs.getString(KEY_ENDPOINT, null),
            gateway = prefs.getString(KEY_GATEWAY, null),
            error = prefs.getString(KEY_ERROR, null),
        )
    }

    internal fun launch(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    /**
     * A gateway that Google tells an endpoint is gone has the homeserver delete the pusher, and nothing tells the phone;
     * registering again would only bring the dead endpoint back. So, once per process, before registering: has the
     * homeserver still got the pusher? If not, the endpoint is given up for a new one.
     */
    private fun checkThenRegister(context: Context, endpoint: String) {
        scope.launch {
            val listed = listed(context, endpoint)
            synchronized(registering) {
                // Signed out, or push was changed, while asking.
                if (prefs(context).getString(KEY_ENDPOINT, null) != endpoint) return@synchronized
                if (listed == false) giveUpGoogle(context)
                register(context)
            }
            updateBackgroundSync(context)
            refreshStatus(context)
        }
    }

    /**
     * [checkThenRegister] for a process that nobody opened: registers only when the homeserver has dropped the pusher.
     * A Google endpoint is then dead and is given up; another distributor's is asked for again.
     */
    internal suspend fun recheck(context: Context) {
        val endpoint = prefs(context).getString(KEY_ENDPOINT, null) ?: return
        if (listed(context, endpoint) != false) return
        synchronized(registering) {
            if (prefs(context).getString(KEY_ENDPOINT, null) != endpoint) return
            PushLog.add(context, "the homeserver dropped the push registration: registering again")
            if (GooglePush.isOwn(context, UnifiedPush.getSavedDistributor(context))) giveUpGoogle(context)
            register(context)
        }
        updateBackgroundSync(context)
        refreshStatus(context)
    }

    /** Whether the account still waits for the endpoint that [register] asked for. */
    internal fun awaitsEndpoint(context: Context): Boolean =
        prefs(context).getString(KEY_ENDPOINT, null) == null && prefs(context).getString(KEY_STALE, null) != null &&
            prefs(context).getString(KEY_ERROR, null) == null

    /**
     * Sleeps until the account no longer [awaitsEndpoint] — the endpoint arrived, was refused, or the account
     * was signed out. Signalled by [endpointChanged] at every write that can end the wait, so nothing is
     * polled: this used to re-read the preferences every 500 ms for up to 90 s per account (180 readings to
     * learn what one signal says), and still noticed the endpoint up to half a second late.
     */
    internal suspend fun awaitEndpoint(context: Context) {
        while (true) {
            // Read before checking: a change in between is either seen by the check, or has already
            // moved the count past [seen], so the wait below ends at once and checks again.
            val seen = endpointChanges.value
            if (!awaitsEndpoint(context)) return
            endpointChanges.first { it != seen }
        }
    }

    private suspend fun listed(context: Context, endpoint: String): Boolean? = try {
        pusherListed(context, endpoint)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(TAG, "The pushers could not be read", error)
        null
    }

    /** Asks the saved distributor for an endpoint; it answers through [SendPushService.onNewEndpoint]. */
    private fun register(context: Context): Unit = synchronized(registering) {
        // Only Google's push takes signed pushes; other distributors would then refuse the unsigned ones they get.
        val distributor = UnifiedPush.getSavedDistributor(context) ?: return
        val vapid = GooglePush.gateway?.vapid?.takeIf { GooglePush.isOwn(context, distributor) }
        if (vapid != null) {
            val prefs = prefs(context)
            val had = prefs.getString(KEY_ENDPOINT, null) != null || prefs.getString(KEY_ERROR, null) != null
            // Google ties an endpoint to the key it was asked for with, and earlier versions could lose one as they got it.
            if (had && (prefs.getString(KEY_VAPID, null) != vapid || prefs.getInt(KEY_SUBSCRIPTION, 0) != SUBSCRIPTION)) giveUp(context)
            prefs.edit().putString(KEY_VAPID, vapid).putInt(KEY_SUBSCRIPTION, SUBSCRIPTION).commit()
            // Not while Google is still being told to drop one: it then drops the new one too.
            if (GoogleUnregistrations.defer(context)) return
        }
        UnifiedPush.register(context.applicationContext, instanceOf(context.accountId()), "Samtal", vapid, keys(context))
    }

    /**
     * Gives up [context]'s endpoint and every other account's with Google, and asks for the others' anew; the caller asks
     * for its own. All name the same key, so Google may drop one account's subscription along with another's, and asking
     * again without dropping it first can return the same dead endpoint: renewed one at a time, the accounts can go on
     * ending each other's. All the unregistrations are asked for before any registration, which waits for their answers.
     */
    private fun giveUpGoogle(context: Context) {
        val others = accounts(context).filter { it.accountId() != context.accountId() && prefs(it).getString(KEY_VAPID, null) != null }
        giveUp(context)
        others.forEach(::giveUp)
        others.forEach(::register)
    }

    /** Drops the account's registration with Google, so that the next one gets an endpoint of its own. */
    private fun giveUp(context: Context) {
        val distributor = UnifiedPush.getSavedDistributor(context) ?: return
        leaveGoogle(context, context)
        UnifiedPush.unregister(context.applicationContext, instanceOf(context.accountId()), keys(context))
        // Unregistering the last account forgets the distributor too.
        UnifiedPush.saveDistributor(context, distributor)
        val prefs = prefs(context)
        prefs.getString(KEY_ENDPOINT, null)?.let { prefs.edit().putString(KEY_STALE, it).remove(KEY_ENDPOINT).commit() }
        endpointChanged()
    }

    /** Before anything that unregisters [account] from Google: registering again has to wait for the answer. */
    private fun leaveGoogle(context: Context, account: Context) = synchronized(registering) {
        GoogleUnregistrations.forget(account)
        val prefs = prefs(account)
        val google = prefs.getString(KEY_VAPID, null) != null || prefs.getString(KEY_ENDPOINT, null)?.let(GooglePush::handles) == true
        if (google && GooglePush.isOwn(context, UnifiedPush.getSavedDistributor(context))) {
            prefs.edit().remove(KEY_VAPID).commit()
            GoogleUnregistrations.expect(context)
        }
    }

    /**
     * Google has answered. [waiting] registrations are made now, and the other accounts' made again: Google may have
     * dropped theirs along with the one unregistered, as they name the same key.
     */
    internal fun afterUnregistration(context: Context, waiting: List<Context>) {
        val others = accounts(context).filter { account -> prefs(account).getString(KEY_VAPID, null) != null && waiting.none { it.accountId() == account.accountId() } }
        (waiting + others).forEach(::register)
    }

    /** The endpoint a pusher of this device may be registered under. */
    private fun pusherOf(prefs: android.content.SharedPreferences): String? = prefs.getString(KEY_ENDPOINT, null) ?: prefs.getString(KEY_STALE, null)

    private fun accounts(context: Context): List<AccountContext> = AccountRegistry.get(context).state.value.accounts.map { AccountContext(context, it.id) }

    /** Background sync runs while an account that is signed in has no push; [PushCheckWorker] while one has. */
    private fun updateBackgroundSync(context: Context) {
        val signedIn = accounts(context).filter { MatrixRepository.get(it).isSignedIn }
        if (signedIn.any { prefs(it).getString(KEY_ENDPOINT, null) == null }) scheduleBackgroundSync(context) else cancelBackgroundSync(context)
        val check = pushCheckNeeded(
            signedIn = signedIn.isNotEmpty(),
            backgroundChosen = devicePrefs(context).getBoolean(KEY_BACKGROUND, false),
            hasEndpoint = signedIn.any { prefs(it).getString(KEY_ENDPOINT, null) != null },
        )
        when (check) {
            true -> schedulePushCheck(context)
            false -> WorkManager.getInstance(context).cancelUniqueWork(PUSH_CHECK_WORK)
            null -> Unit
        }
    }

    private fun schedulePushCheck(context: Context) {
        val request = PeriodicWorkRequestBuilder<PushCheckWorker>(PUSH_CHECK_HOURS, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PUSH_CHECK_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun scheduleBackgroundSync(context: Context) {
        val request = PeriodicWorkRequestBuilder<BackgroundSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(BACKGROUND_SYNC_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun cancelBackgroundSync(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(BACKGROUND_SYNC_WORK)
    }

    private fun devicePrefs(context: Context) = prefs(AccountContext(context, FIRST_ACCOUNT))

    private fun prefs(context: Context) = AccountContext.of(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The instance Send registered before it could hold several accounts. */
    private const val FIRST_INSTANCE = "default"

    /** An account's UnifiedPush instance. */
    internal fun instanceOf(accountId: String): String = if (accountId == FIRST_ACCOUNT) FIRST_INSTANCE else accountId

    /** The account [instance] was registered for; null when it was signed out since. */
    internal fun accountOf(context: Context, instance: String): AccountContext? {
        val id = if (instance == FIRST_INSTANCE) FIRST_ACCOUNT else instance
        return AccountRegistry.get(context).account(id)?.let { AccountContext(context, id) }
    }
}

/** `scheme://host[:port]/_matrix/push/v1/notify` on the endpoint's push server, or null for a non-HTTP endpoint. */
internal fun matrixGatewayCandidate(endpoint: String): String? {
    val uri = try {
        URI(endpoint)
    } catch (_: Exception) {
        return null
    }
    val scheme = uri.scheme?.lowercase()
    if ((scheme != "https" && scheme != "http") || uri.host.isNullOrBlank()) return null
    val port = if (uri.port == -1) "" else ":${uri.port}"
    return "$scheme://${uri.host}$port/_matrix/push/v1/notify"
}

/**
 * UnifiedPush Matrix gateway discovery: the endpoint's push server is its own gateway when
 * `GET /_matrix/push/v1/notify` answers `{"unifiedpush":{"gateway":"matrix"}}`; otherwise the public
 * UnifiedPush gateway forwards pushes to the endpoint.
 */
internal suspend fun discoverMatrixGateway(endpoint: String): String = withContext(Dispatchers.IO) {
    val candidate = matrixGatewayCandidate(endpoint) ?: return@withContext PushRegistration.DEFAULT_MATRIX_GATEWAY
    try {
        val connection = URL(candidate).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("Accept", "application/json")
            if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                if (JSONObject(body).optJSONObject("unifiedpush")?.optString("gateway") == "matrix") return@withContext candidate
            }
        } finally {
            connection.disconnect()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.i(TAG, "No Matrix gateway at $candidate", error)
    }
    PushRegistration.DEFAULT_MATRIX_GATEWAY
}

/**
 * Whether [PushCheckWorker] should be scheduled; null leaves it as it is. It isn't cancelled just because no account
 * has an endpoint: that is so while the worker itself registers anew, and cancelling would stop it half way.
 */
internal fun pushCheckNeeded(signedIn: Boolean, backgroundChosen: Boolean, hasEndpoint: Boolean): Boolean? = when {
    !signedIn || backgroundChosen -> false
    hasEndpoint -> true
    else -> null
}

/**
 * Which of [accounts] a periodic worker should open. Background sync is scheduled because some signed-in account
 * has no push, but only those accounts need it: one with push is woken by its pushes, exactly as when every account
 * has push and the worker isn't scheduled at all. The push check is the mirror image: only an account with an
 * endpoint has a pusher to look for, and opening the others' sessions to learn that is the waste. Signed-out
 * accounts need neither.
 */
internal fun <T> accountsNeedingBackgroundSync(accounts: List<T>, signedIn: (T) -> Boolean, hasEndpoint: (T) -> Boolean): List<T> =
    accounts.filter { signedIn(it) && !hasEndpoint(it) }

internal fun <T> accountsNeedingPushCheck(accounts: List<T>, signedIn: (T) -> Boolean, hasEndpoint: (T) -> Boolean): List<T> =
    accounts.filter { signedIn(it) && hasEndpoint(it) }

/** The app's UnifiedPush receiver: endpoints become pushers, messages become notifications. */
class SendPushService : PushService() {
    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        val account = PushRegistration.accountOf(this, instance) ?: return
        PushRegistration.launch { PushRegistration.onNewEndpoint(account, endpoint.url, endpoint.pubKeySet) }
    }

    override fun onMessage(message: PushMessage, instance: String) {
        val event = parsePushPayload(message.content)
        // Kept in the history too: a push that can't be used is not the same as none.
        if (event == null) return PushLog.add(this, if (message.decrypted) "push arrived without an event" else "push arrived that couldn't be decrypted")
        onPushed(PushRegistration.accountOf(this, instance) ?: return, event)
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        PushRegistration.onRegistrationFailed(PushRegistration.accountOf(this, instance) ?: return, reason)
    }

    override fun onUnregistered(instance: String) {
        val account = PushRegistration.accountOf(this, instance) ?: return
        PushRegistration.launch { PushRegistration.onUnregistered(account) }
    }
}

/** A push says that [event] waits at the homeserver. */
internal fun onPushed(context: Context, event: PushedEvent) {
    logPerfStep("push received")
    PushLog.add(context, "push arrived for account ${context.accountId()}")
    CallTimings.shared.arrived(event.eventId, "push")
    PushedEvents.fetch(context, event)
    PushEventWorker.enqueue(context, event)
}

/**
 * Fetches, decrypts and shows pushed events. That begins the moment a push arrives, since a caller is waiting;
 * [PushEventWorker] only keeps the process alive until it is done, and tries again when it failed.
 */
internal object PushedEvents {
    private const val KEPT = 50
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** The latest ones, by account and event: at work or done. */
    private val fetches = object : LinkedHashMap<String, Deferred<Unit>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Deferred<Unit>>) = size > KEPT
    }

    /** The one fetch of [event], begun now unless it was before; one that failed is begun again. */
    fun fetch(context: Context, event: PushedEvent): Deferred<Unit> = synchronized(fetches) {
        val key = context.accountKey(event.eventId)
        fetches[key]?.takeUnless { it.isCancelled } ?: scope.async {
            NotificationRouter.fetchAndRoute(context, event.roomId, event.eventId)
            Unit
        }.also { fetches[key] = it }
    }
}

/** Sees one of [PushedEvents] through; expedited so that Android lets the process go on even from a cold start. */
class PushEventWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val roomId = inputData.getString(KEY_ROOM_ID) ?: return Result.failure()
        val eventId = inputData.getString(KEY_EVENT_ID) ?: return Result.failure()
        return try {
            PushedEvents.fetch(applicationContext.forWork(inputData), PushedEvent(roomId, eventId)).await()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Pushed event $eventId could not be fetched", error)
            PushLog.add(applicationContext, "attempt ${runAttemptCount + 1} failed: ${error.javaClass.simpleName}")
            if (runAttemptCount < 2) return Result.retry()
            // A push that can't be read still says that something arrived.
            NotificationRouter.notifyUnfetched(applicationContext.forWork(inputData), PushedEvent(roomId, eventId))
            Result.failure()
        }
    }

    companion object {
        private const val KEY_ROOM_ID = "roomId"
        private const val KEY_EVENT_ID = "eventId"

        internal fun enqueue(context: Context, event: PushedEvent) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "push-${context.accountKey(event.eventId)}",
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<PushEventWorker>()
                    .setInputData(workDataOf(KEY_ROOM_ID to event.roomId, KEY_EVENT_ID to event.eventId, WORK_ACCOUNT to context.accountId()))
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build(),
            )
        }
    }
}

/**
 * With push: every few hours, has each account's homeserver still got the pusher? See [PushRegistration.recheck].
 * Waits for the new endpoint, so that the process lives until the new pusher is set.
 */
class PushCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = coroutineScope {
        // Only accounts with an endpoint have a pusher to look for; the rest aren't even restored.
        val accounts = accountsNeedingPushCheck(
            MatrixRepository.accountRepositories(applicationContext),
            signedIn = { it.isSignedIn },
            hasEndpoint = { PushRegistration.hasEndpoint(it.accountContext) },
        )
        accounts.map { async { check(it) } }.awaitAll()
        // What failed is asked again in a few hours.
        Result.success()
    }

    private suspend fun check(repository: MatrixRepository) {
        try {
            if (!repository.restore()) return
            val account = repository.accountContext
            PushRegistration.recheck(account)
            withTimeoutOrNull(ENDPOINT_WAIT_MS) { PushRegistration.awaitEndpoint(account) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "The push registration could not be checked", error)
        }
    }

    private companion object {
        const val ENDPOINT_WAIT_MS = 90_000L
    }
}

/**
 * Fallback without push: every 15 minutes, restores the session of each account that has no push if needed and
 * (re)starts its SDK sync, whose notification handler posts what arrived, then gives it time to catch up and
 * decrypt. Accounts with push are left to their pushes, as they are when no account needs this worker at all.
 * Sync keeps running for as long as Android keeps the process alive.
 */
class BackgroundSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    /** The accounts that need it at once: together they get no more time than one had. */
    override suspend fun doWork(): Result = coroutineScope {
        val accounts = accountsNeedingBackgroundSync(
            MatrixRepository.accountRepositories(applicationContext),
            signedIn = { it.isSignedIn },
            hasEndpoint = { PushRegistration.hasEndpoint(it.accountContext) },
        )
        val results = accounts.map { async { visit(it) } }.awaitAll()
        if (results.all { it }) Result.success() else Result.retry()
    }

    private suspend fun visit(repository: MatrixRepository): Boolean {
        return try {
            if (!repository.restore()) return true
            repository.startSync()
            PushRegistration.retry(repository.accountContext)
            withTimeoutOrNull(SYNC_READY_TIMEOUT_MS) { repository.roomListServiceState.first { it == RoomListServiceState.RUNNING } }
            delay(CATCH_UP_MS)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Background sync failed", error)
            false
        }
    }

    private companion object {
        const val SYNC_READY_TIMEOUT_MS = 60_000L
        const val CATCH_UP_MS = 20_000L
    }
}
