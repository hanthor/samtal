package dev.send.matrix.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import dev.send.matrix.accountId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The embedded distributor tells Google to drop a subscription and to make one each on its own, side by side. A
 * registration made while an unregistration is still under way gets an endpoint that Google then says is gone (410). The
 * distributor broadcasts that it has unregistered once Google has answered; registering waits for that here.
 */
internal object GoogleUnregistrations {
    private const val UNREGISTERED = "org.unifiedpush.android.connector.UNREGISTERED"

    /** How long an answer is waited for, and how long after it. Shorter in tests. */
    var timeoutMs = 20_000L
    var settleMs = 2_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val owed = MutableStateFlow(0)
    private val waiting = LinkedHashMap<String, Context>()
    private var underWay = false
    private var job: Job? = null
    private var listening: Context? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            synchronized(this@GoogleUnregistrations) { if (owed.value > 0) owed.value -= 1 }
        }
    }

    /** One more unregistration is about to be asked for. */
    @Synchronized
    fun expect(context: Context) {
        val app = context.applicationContext
        if (listening !== app) {
            ContextCompat.registerReceiver(app, receiver, IntentFilter(UNREGISTERED), ContextCompat.RECEIVER_NOT_EXPORTED)
            listening = app
        }
        owed.value += 1
        if (underWay) return
        underWay = true
        job = scope.launch {
            // Until every answer is in, or there has been none for too long.
            withTimeoutOrNull(timeoutMs) { owed.first { it <= 0 } }
            delay(settleMs)
            val due = synchronized(this@GoogleUnregistrations) {
                underWay = false
                owed.value = 0
                waiting.values.toList().also { waiting.clear() }
            }
            PushRegistration.afterUnregistration(app, due)
        }
    }

    /** Whether registering still waits, the registrations after it included. */
    val busy: Boolean get() = job?.isCompleted == false

    /** True while one is under way; [account] is then registered when it is over. */
    @Synchronized
    fun defer(account: Context): Boolean {
        if (underWay) waiting[account.accountId()] = account
        return underWay
    }

    /** [account] isn't to be registered any more. */
    @Synchronized
    fun forget(account: Context) {
        waiting.remove(account.accountId())
    }
}
