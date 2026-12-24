package dev.send.matrix.calls

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger

/**
 * The call membership events on their way to the homeserver, the leave above all. A homeserver without delayed events
 * (matrix.org) has nothing else to take this device out of the call: lost, it stays in until the membership runs out.
 */
internal object MembershipSends {
    private val pending = AtomicInteger()
    val underWay: Boolean get() = pending.get() > 0

    suspend fun <T> track(eventType: String, send: suspend () -> T): T {
        if (!eventType.endsWith("call.member") && !eventType.endsWith("rtc.member")) return send()
        pending.incrementAndGet()
        return try {
            send()
        } finally {
            pending.decrementAndGet()
        }
    }
}

/**
 * The context Element Call starts and stops its service with. It stops the service the moment a call ends; if the call
 * was hung up at once, the service hasn't got round to showing its notification yet, and Android ends an app that stops a
 * foreground service before that (ForegroundServiceDidNotStartInTimeException). So such a service is stopped a moment
 * later, when it has.
 */
internal class CallServiceContext(context: Context) : ContextWrapper(context.applicationContext) {
    private val main = Handler(Looper.getMainLooper())
    private var stopping: Runnable? = null

    /** Element Call goes on with the application's context, which has to be this one. */
    override fun getApplicationContext(): Context = this

    override fun startForegroundService(service: Intent): ComponentName? = synchronized(this) {
        // The next call needs what the one before was about to stop.
        cancelStopping()
        super.startForegroundService(service)
    }

    override fun stopService(name: Intent): Boolean = synchronized(this) {
        cancelStopping()
        if (!mustKeep(name)) return super.stopService(name)
        val since = SystemClock.elapsedRealtime()
        val later = object : Runnable {
            override fun run() {
                synchronized(this@CallServiceContext) {
                    if (stopping !== this) return
                    if (mustKeep(name) && SystemClock.elapsedRealtime() - since < GIVE_UP_AFTER_MS) {
                        main.postDelayed(this, LOOK_AGAIN_MS)
                    } else {
                        stopping = null
                        super@CallServiceContext.stopService(name)
                    }
                }
            }
        }
        stopping = later
        main.postDelayed(later, LOOK_AGAIN_MS)
        true
    }

    private fun cancelStopping() {
        stopping?.let(main::removeCallbacks)
        stopping = null
    }

    /** The service also stays until the others have been told of the leave: without it Android may end the app first. */
    private fun mustKeep(service: Intent): Boolean = isStarting(service) || MembershipSends.underWay

    /** Whether the service was started and hasn't shown its notification yet. */
    @Suppress("DEPRECATION") // Still tells an app about its own services, and nothing else does.
    private fun isStarting(service: Intent): Boolean =
        getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE).any { it.service == service.component && !it.foreground }

    private companion object {
        const val LOOK_AGAIN_MS = 50L
        /** Android has ended the app by then if the service never came. */
        const val GIVE_UP_AFTER_MS = 15_000L
    }
}
