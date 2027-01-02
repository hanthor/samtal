package dev.send.matrix

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.IBinder
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationContent
import java.time.ZonedDateTime
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.toKotlinDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Someone in the open conversation who shares where they are as they move (MSC3489). */
data class LiveShare(
    val userId: String,
    val name: String,
    val own: Boolean,
    /** Their latest place; null until the first one arrives. */
    val location: SharedLocation?,
    val updatedMillis: Long?,
    val endsMillis: Long,
)

/** What a live location message says besides the place: when it ends, or that it was stopped before that. */
data class LiveLocationMessage(val endsMillis: Long, val stopped: Boolean) {
    fun active(nowMillis: Long): Boolean = !stopped && nowMillis < endsMillis
}

/** Live location in the open conversation: who shares, and what this account can do. */
class LiveLocationActions(
    val shares: List<LiveShare>,
    /** Shares this device's place for a while, starting from the given one; null where the conversation doesn't allow it. */
    val onShare: ((SharedLocation, Duration) -> Unit)?,
    val onStop: () -> Unit,
    /** This account as it looks on the map. */
    val me: OwnProfile = OwnProfile(null, null),
)

/** How long a live location can be shared for. */
internal enum class LiveDuration(@StringRes private val labelRes: Int) {
    Hour(R.string.for_1_hour),
    Today(R.string.today_only),
    Custom(R.string.custom);
    val label: String get() = str(labelRes)

    /** The share's length when it starts at [now]. */
    fun from(now: ZonedDateTime, customMinutes: Int): Duration = when (this) {
        Hour -> 1.hours
        Today -> java.time.Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(now.zone)).toKotlinDuration()
        Custom -> customMinutes.minutes
    }
}

/** This device sharing its place in a conversation until [endsMillis]. */
internal data class OwnLiveShare(val roomId: String, val title: String, val endsMillis: Long)

internal fun ownSharesJson(shares: Collection<OwnLiveShare>): String =
    JSONArray(shares.map { JSONObject().put("room", it.roomId).put("title", it.title).put("ends", it.endsMillis) }).toString()

/** The shares saved by [ownSharesJson] that still run at [nowMillis]. */
internal fun ownSharesFrom(json: String?, nowMillis: Long): List<OwnLiveShare> {
    val saved = try { JSONArray(json ?: return emptyList()) } catch (_: org.json.JSONException) { return emptyList() }
    return (0 until saved.length()).mapNotNull { index ->
        val share = saved.optJSONObject(index) ?: return@mapNotNull null
        OwnLiveShare(share.optString("room"), share.optString("title"), share.optLong("ends"))
            .takeIf { it.roomId.isNotEmpty() && it.endsMillis > nowMillis }
    }
}

internal fun metersBetween(a: SharedLocation, b: SharedLocation): Double {
    val lat1 = Math.toRadians(a.latitude)
    val lat2 = Math.toRadians(b.latitude)
    val dLat = sin((lat2 - lat1) / 2)
    val dLon = sin(Math.toRadians(b.longitude - a.longitude) / 2)
    val h = dLat * dLat + cos(lat1) * cos(lat2) * dLon * dLon
    return 2 * 6_371_000.0 * atan2(sqrt(h), sqrt(1 - h))
}

/**
 * Whether [next] is news to the others: this device moved, or nothing was said for a while. The first place is worth
 * saying twice: apps can miss it when it overtakes the key that decrypts it, and would show none until the next.
 */
internal fun worthSending(last: SharedLocation?, next: SharedLocation, sinceLastMillis: Long, saidOnce: Boolean = false): Boolean =
    last == null || saidOnce && sinceLastMillis >= AGAIN_MS || sinceLastMillis >= HEARTBEAT_MS || metersBetween(last, next) >= MOVED_METERS

private const val MOVED_METERS = 15.0
private const val AGAIN_MS = 5_000L
private const val HEARTBEAT_MS = 3 * 60_000L
private const val TAG = "SendLiveLocation"

/** How often the provider is asked for a fix while sharing. */
internal const val FIX_INTERVAL_MS = 15_000L

/** The longest the sending loop sleeps between rounds, however far off the next one is due. */
internal const val LIVE_WAKE_MAX_MS = 60_000L

/**
 * Whether the newest fix is too old to say again. Fixes are asked for every [FIX_INTERVAL_MS], so one older than a
 * heartbeat means the provider has stalled or died (location off, no signal indoors): saying that place again every
 * [HEARTBEAT_MS] for the rest of the share — up to some 480 sends over a day-long share — would tell the others it
 * is current when nothing has been measured since. A place that was never said is still said once, however old.
 */
internal fun fixIsStale(fixAtMillis: Long, nowMillis: Long): Boolean = nowMillis - fixAtMillis > HEARTBEAT_MS

/**
 * How long the sending loop may sleep at [nowMillis], given when the next round is due ([nextDueMillis]: a
 * heartbeat, the first place's second saying, or a share ending; null when nothing is due) and whether a sending
 * just failed ([retrying], which keeps the old [FIX_INTERVAL_MS] retry round). A new fix or a share changing wakes
 * it at once either way, so this only bounds the timer rounds: it used to wake every [FIX_INTERVAL_MS] for the
 * whole share (240 times an hour) whether or not anything could be due, where sleeping until due, at most
 * [LIVE_WAKE_MAX_MS], wakes at most 60 times an hour and still sends each heartbeat on its minute.
 */
internal fun liveWakeDelayMs(nowMillis: Long, nextDueMillis: Long?, retrying: Boolean): Long {
    val floor = if (retrying) FIX_INTERVAL_MS else 1_000L
    return (nextDueMillis?.let { it - nowMillis } ?: LIVE_WAKE_MAX_MS).coerceIn(floor, LIVE_WAKE_MAX_MS)
}

/**
 * The conversations this device shares its place in. Kept on disk, so that a share goes on when Send is opened again after
 * Android ended it. The places themselves go out from [LiveLocationService].
 */
internal class LiveLocationSharing private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefs = context.getSharedPreferences("live_location", Context.MODE_PRIVATE)
    private val _shares = MutableStateFlow(ownSharesFrom(prefs.getString(KEY, null), System.currentTimeMillis()))
    val shares: StateFlow<List<OwnLiveShare>> = _shares.asStateFlow()

    /** The newest place known, which the service starts from. */
    @Volatile var latest: SharedLocation? = null

    /** When [latest] was measured; see [fixIsStale]. */
    @Volatile var latestAtMillis: Long = 0L

    suspend fun start(roomId: String, title: String, from: SharedLocation, duration: Duration) {
        MatrixRepository.get(context).startLiveLocation(roomId, duration)
        latest = from
        latestAtMillis = System.currentTimeMillis()
        val share = OwnLiveShare(roomId, title, System.currentTimeMillis() + duration.inWholeMilliseconds)
        update { shares -> shares.filterNot { it.roomId == roomId } + share }
        resume()
    }

    /** No place leaves this device for [roomId] from here on, also when the homeserver can't be told right away. */
    fun stop(roomId: String) {
        drop(roomId)
        scope.launch {
            repeat(STOP_ATTEMPTS) { attempt ->
                // Shared again meanwhile: the new share isn't this one's to end.
                if (_shares.value.any { it.roomId == roomId }) return@launch
                try {
                    MatrixRepository.get(context).stopLiveLocation(roomId)
                    return@launch
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(TAG, "The end of a live location could not be sent", failure)
                    delay(5_000L shl attempt)
                }
            }
        }
    }

    /** Forgets the share without telling the homeserver: it ended there already, or by its own time. */
    fun drop(roomId: String) = update { shares -> shares.filterNot { it.roomId == roomId } }

    fun dropEnded(nowMillis: Long) = update { shares -> shares.filter { it.endsMillis > nowMillis } }

    /** Sign-out: says goodbye while the session still works, and forgets everything. */
    suspend fun stopAll() {
        val ending = _shares.value
        update { emptyList() }
        latest = null
        latestAtMillis = 0L
        withTimeoutOrNull(5_000) {
            for (share in ending) runCatching { MatrixRepository.get(context).stopLiveLocation(share.roomId) }
                .onFailure { if (it is CancellationException) throw it }
        }
    }

    /** Starts the service when there is something to share; only while Send is on screen, as Android demands. */
    fun resume() {
        dropEnded(System.currentTimeMillis())
        if (_shares.value.isEmpty() || !mayLocate(context)) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, LiveLocationService::class.java))
        } catch (refused: IllegalStateException) {
            Log.w(TAG, "Sharing goes on when Samtal is opened next", refused)
        }
    }

    @Synchronized
    private fun update(change: (List<OwnLiveShare>) -> List<OwnLiveShare>) {
        val next = change(_shares.value)
        if (next == _shares.value) return
        _shares.value = next
        prefs.edit().putString(KEY, ownSharesJson(next)).apply()
    }

    companion object {
        private const val KEY = "shares"
        private const val STOP_ATTEMPTS = 5

        private val instances = PerAccount(::LiveLocationSharing)

        fun get(context: Context): LiveLocationSharing = instances.get(context)
    }
}

private fun mayLocate(context: Context): Boolean =
    LOCATION_PERMISSIONS.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

/** Sends this device's place to the conversations it is shared in, behind a notification that says so and can stop it. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LiveLocationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** One service sends for every account; each account's shares go out in its own name. */
    private val accounts get() = AccountRegistry.get(this).state.value.accounts.map { AccountContext(this, it.id) }
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var running = false
    private val ownShareUpdates = mutableMapOf<String, AutoCloseable>()

    private class Said(val place: SharedLocation, val atMillis: Long, val first: Boolean)

    /** What was last said in each account's share. */
    private val sent = mutableMapOf<Pair<String, OwnLiveShare>, Said>()

    private fun allShares(): Map<AccountContext, List<OwnLiveShare>> = accounts.associateWith { LiveLocationSharing.get(it).shares.value }

    private val listener = LocationListener { fix: Location ->
        val place = SharedLocation(fix.latitude, fix.longitude, fix.accuracy.toDouble().takeIf { fix.hasAccuracy() })
        val at = System.currentTimeMillis()
        accounts.forEach {
            LiveLocationSharing.get(it).latest = place
            LiveLocationSharing.get(it).latestAtMillis = at
        }
        wake.trySend(Unit)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            allShares().forEach { (account, shares) -> shares.forEach { LiveLocationSharing.get(account).stop(it.roomId) } }
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(allShares()), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (refused: RuntimeException) {
            // The permission went away, or Send left the screen in between.
            Log.w(TAG, "Live location can't run now", refused)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            listen()
            scope.launch {
                AccountRegistry.get(this@LiveLocationService).state.map { state -> state.accounts.map { it.id } }.distinctUntilChanged()
                    // The rules as well: a conversation locked meanwhile isn't named any longer.
                    .flatMapLatest { ids -> combine(ids.map { LiveLocationSharing.get(AccountContext(this@LiveLocationService, it)).shares } + AppLock.get(this@LiveLocationService).rules) { } }
                    .collect { onShares(allShares()) }
            }
            scope.launch { sendPlaces() }
        }
        return START_NOT_STICKY
    }

    private fun onShares(shares: Map<AccountContext, List<OwnLiveShare>>) {
        if (shares.values.all { it.isEmpty() }) {
            stopSelf()
            return
        }
        sent.keys.retainAll(shares.flatMapTo(HashSet()) { (account, list) -> list.map { account.accountId to it } })
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(shares))
        wake.trySend(Unit)
    }

    @SuppressLint("MissingPermission") // startForeground already refused without it.
    private fun listen() {
        val manager = getSystemService(LocationManager::class.java) ?: return
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { it in manager.allProviders } ?: return
        val request = LocationRequest.Builder(FIX_INTERVAL_MS).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
        try {
            manager.requestLocationUpdates(provider, request, mainExecutor, listener)
        } catch (denied: SecurityException) {
            Log.w(TAG, "No location updates", denied)
        }
    }

    /** One round's outcome: when the next is due, and whether a sending failed and is retried on the old round. */
    private class Round(var nextDueMillis: Long? = null, var retrying: Boolean = false) {
        fun due(atMillis: Long) {
            nextDueMillis = minOf(nextDueMillis ?: atMillis, atMillis)
        }
    }

    private suspend fun sendPlaces() {
        while (true) {
            val round = Round()
            accounts.forEach { sendPlaces(it, round) }
            withTimeoutOrNull(liveWakeDelayMs(System.currentTimeMillis(), round.nextDueMillis, round.retrying)) { wake.receive() }
        }
    }

    private suspend fun sendPlaces(account: AccountContext, round: Round) {
        val sharing = LiveLocationSharing.get(account)
        val repository = MatrixRepository.get(account)
        val id = account.accountId
        sharing.dropEnded(System.currentTimeMillis())
        val place = sharing.latest
        for (share in sharing.shares.value) {
            // Waking when the share ends drops it and stops the service, even if no fix ever comes.
            round.due(share.endsMillis)
            if (place == null) continue
            val now = System.currentTimeMillis()
            val last = sent[id to share]
            // A place already said, from a fix nothing has replaced since: saying it again on the heartbeat
            // would pass it off as current. It is said again once a new fix lands, however long that takes.
            val staleRepeat = last != null && place == last.place && fixIsStale(sharing.latestAtMillis, now)
            if (!staleRepeat && worthSending(last?.place, place, now - (last?.atMillis ?: 0), saidOnce = last?.first == true)) {
                try {
                    repository.sendLiveLocation(share.roomId, place)
                    sent[id to share] = Said(place, now, first = last == null)
                    if (id !in ownShareUpdates) {
                        // Stopped from another device of this account: this one stops too. A share that hasn't sent
                        // anything is newer than the end being told.
                        ownShareUpdates[id] = repository.onOwnLiveLocationEnded { roomId ->
                            scope.launch { if (sent.keys.any { it.first == id && it.second.roomId == roomId }) sharing.drop(roomId) }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // Offline, or the homeserver's echo of the start isn't here yet: the next round sends the newest place.
                    Log.w(TAG, "A place could not be sent", failure)
                    round.retrying = true
                }
            }
            val said = sent[id to share] ?: continue
            // Nothing is due while the fix is stale and already said: neither the second saying nor a
            // heartbeat would send on it, and a due time in the past would wake the loop every second.
            if (!(place == said.place && fixIsStale(sharing.latestAtMillis, System.currentTimeMillis()))) {
                if (said.first) round.due(said.atMillis + AGAIN_MS)
                round.due(said.atMillis + HEARTBEAT_MS)
            }
        }
    }

    private fun notification(byAccount: Map<AccountContext, List<OwnLiveShare>>): android.app.Notification {
        val shares = byAccount.values.flatten()
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, str(R.string.live_location), NotificationManager.IMPORTANCE_LOW).apply { description = str(R.string.while_you_share_where_you_are) },
            )
        }
        val open = byAccount.entries.singleOrNull { it.value.isNotEmpty() }?.let { (account, own) -> own.singleOrNull()?.let { MessageNotifier.conversationIntent(account, it.roomId) } } ?: Intent(this, MainActivity::class.java)
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_location)
            .setContentTitle(str(R.string.sharing_your_live_location))
            .setContentText(liveNotificationText(shares, named = byAccount.none { (account, own) -> own.any { AppLock.rules(account).contentFor(it.roomId) == NotificationContent.Hidden } }) { clockTime(this, it) })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_LOCATION_SHARING)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, immutable))
            .addAction(0, str(R.string.stop_sharing), PendingIntent.getService(this, 1, Intent(this, LiveLocationService::class.java).setAction(ACTION_STOP), immutable))
            .build()
    }

    override fun onDestroy() {
        getSystemService(LocationManager::class.java)?.removeUpdates(listener)
        ownShareUpdates.values.forEach { it.close() }
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "live_location"
        const val NOTIFICATION_ID = 40
        const val ACTION_STOP = "dev.send.matrix.action.STOP_LIVE_LOCATION"
    }
}

internal fun liveNotificationText(shares: List<OwnLiveShare>, named: Boolean = true, time: (Long) -> String): String {
    val last = shares.maxByOrNull { it.endsMillis } ?: return ""
    val where = if (shares.size == 1) (if (named) str(R.string.with, last.title) else str(R.string.in_a_conversation)) else plural(R.plurals.in_conversations, shares.size)
    return if (last.endsMillis - System.currentTimeMillis() > 7.days.inWholeMilliseconds) str(R.string.until_you_turn_it_off_2, where) else str(R.string.until_2, where, time(last.endsMillis))
}
