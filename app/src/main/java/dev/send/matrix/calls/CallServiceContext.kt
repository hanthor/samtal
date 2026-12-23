package dev.send.matrix.calls

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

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
        if (!isStarting(name)) return super.stopService(name)
        val since = SystemClock.elapsedRealtime()
        val later = object : Runnable {
            override fun run() {
                synchronized(this@CallServiceContext) {
                    if (stopping !== this) return
                    if (isStarting(name) && SystemClock.elapsedRealtime() - since < GIVE_UP_AFTER_MS) {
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
