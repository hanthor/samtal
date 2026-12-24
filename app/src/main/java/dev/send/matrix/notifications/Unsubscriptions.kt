package dev.send.matrix.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper

/**
 * Unsubscriptions from Google's push that are under way. The embedded distributor unsubscribes in the background, and a
 * subscription asked for meanwhile can be dead from the start: FCM answers its endpoint with 410. So registrations are
 * [held][hold] until the distributor has said UNREGISTERED for each one. The connector has forgotten the token by then
 * and drops that broadcast, hence the receiver here.
 */
internal class Unsubscriptions {
    private var pending = 0
    private val held = LinkedHashMap<String, () -> Unit>()
    private var listening: Context? = null
    private val handler = Handler(Looper.getMainLooper())
    private val giveUp = Runnable { release() }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = confirmed()
    }

    /** [count] registrations are about to be unregistered. */
    @Synchronized
    fun began(context: Context, count: Int) {
        if (count <= 0) return
        if (listening == null) {
            listening = context.applicationContext.also {
                it.registerReceiver(receiver, IntentFilter(ACTION_UNREGISTERED), Context.RECEIVER_NOT_EXPORTED)
            }
        }
        pending += count
        handler.removeCallbacks(giveUp)
        handler.postDelayed(giveUp, TIMEOUT_MS)
    }

    /** Keeps [register] for later and says so, while unsubscribing; the last one for an [instance] counts. */
    @Synchronized
    fun hold(instance: String, register: () -> Unit): Boolean {
        if (pending == 0) return false
        held[instance] = register
        return true
    }

    @Synchronized
    fun forget() {
        held.clear()
        release()
    }

    @Synchronized
    private fun confirmed() {
        if (pending > 0 && --pending == 0) release()
    }

    @Synchronized
    private fun release() {
        pending = 0
        handler.removeCallbacks(giveUp)
        listening?.unregisterReceiver(receiver)
        listening = null
        val registrations = held.values.toList()
        held.clear()
        registrations.forEach { it() }
    }

    private companion object {
        const val ACTION_UNREGISTERED = "org.unifiedpush.android.connector.UNREGISTERED"
        /** For an answer that never comes. Registering 15 seconds after unregistering is known to work. */
        const val TIMEOUT_MS = 15_000L
    }
}
