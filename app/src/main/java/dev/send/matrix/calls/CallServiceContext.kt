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
        // Once the service has shown its notification it stays shown, so that half of the question
        // is asked only until it first answers no; after that only the leave is waited on, and the
        // running-services call (an IPC, on the main thread) is not made again.
        var startingPossible = isStarting(name)
        if (!startingPossible && !MembershipSends.underWay) return super.stopService(name)
        val since = SystemClock.elapsedRealtime()
        var looks = 0
        val later = object : Runnable {
            override fun run() {
                synchronized(this@CallServiceContext) {
                    if (stopping !== this) return
                    if (startingPossible) startingPossible = isStarting(name)
                    if ((startingPossible || MembershipSends.underWay) && SystemClock.elapsedRealtime() - since < GIVE_UP_AFTER_MS) {
                        main.postDelayed(this, callServiceLookAgainMs(looks++))
                    } else {
                        stopping = null
                        super@CallServiceContext.stopService(name)
                    }
                }
            }
        }
        stopping = later
        main.postDelayed(later, callServiceLookAgainMs(looks++))
        true
    }

    private fun cancelStopping() {
        stopping?.let(main::removeCallbacks)
        stopping = null
    }

    /**
     * Whether the service was started and hasn't shown its notification yet. The service also stays
     * until the others have been told of the leave: without it Android may end the app first.
     */
    @Suppress("DEPRECATION") // Still tells an app about its own services, and nothing else does.
    private fun isStarting(service: Intent): Boolean =
        getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE).any { it.service == service.component && !it.foreground }

    private companion object {
        /** Android has ended the app by then if the service never came. */
        const val GIVE_UP_AFTER_MS = 15_000L
    }
}

/**
 * How long to wait before looking again at a service that may not be stopped yet: soon at first (it
 * usually shows its notification, or the leave lands, within a blink), then backing off to twice a
 * second. Looking every 50 ms for the whole give-up window woke the main thread 300 times a hang-up;
 * this schedule looks about 33 times, at the price of the service lingering up to half a second
 * longer once the wait is already a long one.
 */
internal fun callServiceLookAgainMs(looks: Int): Long = minOf(50L shl looks.coerceIn(0, 4), 500L)
