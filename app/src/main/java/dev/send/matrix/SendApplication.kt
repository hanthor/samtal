package dev.send.matrix

import android.app.Application
import android.os.SystemClock
import androidx.work.Configuration
import org.matrix.rustcomponents.sdk.LogLevel
import org.matrix.rustcomponents.sdk.TracingConfiguration
import org.matrix.rustcomponents.sdk.TracingFileConfiguration
import org.matrix.rustcomponents.sdk.initPlatform
import org.matrix.rustsdk.Android

/**
 * One line for the log saying where [SendApplication.onCreate] spent its time on the main thread, before any
 * activity can be created. `rustMs` (loading the SDK's native library, registering the platform verifier, and
 * starting its tracing and runtime) is the most that moving the Rust bootstrap off the main thread could take
 * out of `onCreate`; the rest is what could run beside it while it loads. Whether either is worth doing is a
 * number first: a bootstrap that finishes after `onCreate` returns has to be waited for by everything that
 * touches the SDK, and every entry point (a push, a widget update, a ring, a notification reply) starts in a
 * process whose `onCreate` has already run.
 */
internal fun bootstrapLine(segments: List<Pair<String, Long>>, totalMs: Long, detailed: Boolean): String {
    val rustMs = segments.filter { it.first in setOf("loadLibrary", "androidInit", "initPlatform") }.sumOf { it.second }
    val rustPermille = if (totalMs > 0) rustMs * 1000 / totalMs else 0
    return "10WH bootstrap: totalMs=$totalMs rustMs=$rustMs rustPermille=$rustPermille detailed=$detailed " +
        segments.joinToString(" ") { "${it.first}Ms=${it.second}" }
}

/**
 * WorkManager starts on first use ([Configuration.Provider]), not at every process start: its jobs (scheduled
 * messages, reminders, background sync) ask for it themselves, and Android wakes those after a restart.
 */
class SendApplication : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration get() = Configuration.Builder().build()

    override fun onCreate() {
        val began = SystemClock.elapsedRealtime()
        super.onCreate()
        AppText.context = this

        // The SDK's JNI bootstrap registers Android's platform certificate verifier.
        // It must run before initPlatform() and before any ClientBuilder is used.
        System.loadLibrary("matrix_sdk_ffi")
        val loaded = SystemClock.elapsedRealtime()
        Android.init(this)
        val androidReady = SystemClock.elapsedRealtime()
        val detailed = SendSettings.get(this).detailedLogs.value
        val settingsRead = SystemClock.elapsedRealtime()
        initPlatform(
            config = TracingConfiguration(
                logLevel = if (detailed) LogLevel.DEBUG else LogLevel.WARN,
                traceLogPacks = emptyList(),
                extraTargets = emptyList(),
                writeToStdoutOrSystem = true,
                writeToFiles = if (!detailed) null else TracingFileConfiguration(
                    path = DebugLogs.dir(this).apply { mkdirs() }.absolutePath,
                    filePrefix = "send",
                    fileSuffix = ".log",
                    maxTotalSizeBytes = DebugLogs.MAX_BYTES.toULong(),
                    maxAgeSeconds = DebugLogs.MAX_AGE_SECONDS.toULong(),
                ),
                sentryConfig = null,
            ),
            useLightweightTokioRuntime = false,
        )
        val platformReady = SystemClock.elapsedRealtime()
        // Before the first activity, which it watches.
        AppLock.get(this)
        val lockReady = SystemClock.elapsedRealtime()
        // So the "Messages" and "Calls" channels are in system settings before the first use; off the main
        // thread, as every place that posts to them makes sure of its channel first anyway.
        Thread {
            // A channel that can't be made now is made again by whatever posts to it; it must not kill the process.
            runCatching { dev.send.matrix.notifications.MessageNotifier.ensureChannel(this) }
            runCatching { dev.send.matrix.notifications.IncomingCalls.ensureChannel(this) }
            // Staging a dead process left behind (a share mid-copy, an abandoned tray): swept
            // here, off the main thread, while anything staged by this process is still fresh.
            runCatching {
                val freed = sweepOrphanStaging(cacheDir, System.currentTimeMillis())
                if (freed > 0) android.util.Log.i("SendApplication", "Swept $freed bytes of orphan staging")
            }
        }.apply { name = "notification-channels"; isDaemon = true; start() }
        ConversationWidget.follow(this)
        val ended = SystemClock.elapsedRealtime()
        // Once per process, so a cold start's cost is a number in the log rather than a claim; see [bootstrapLine].
        android.util.Log.i(
            "SendApplication",
            bootstrapLine(
                listOf(
                    "loadLibrary" to loaded - began,
                    "androidInit" to androidReady - loaded,
                    "settings" to settingsRead - androidReady,
                    "initPlatform" to platformReady - settingsRead,
                    "appLock" to lockReady - platformReady,
                    "widget" to ended - lockReady,
                ),
                totalMs = ended - began,
                detailed = detailed,
            ),
        )
    }

    /**
     * Android asking for memory back: only at the critical levels are the decoded pictures shed
     * ([shedDecodedPicturesAt]) — earlier levels keep the instant scroll-back they exist for,
     * and at critical a re-decode from disk beats the process being killed and cold-restarted.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (shedDecodedPicturesAt(level)) forgetDecodedPictures()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        forgetDecodedPictures()
    }
}
