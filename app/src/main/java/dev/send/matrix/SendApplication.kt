package dev.send.matrix

import android.app.Application
import androidx.work.Configuration
import org.matrix.rustcomponents.sdk.LogLevel
import org.matrix.rustcomponents.sdk.TracingConfiguration
import org.matrix.rustcomponents.sdk.TracingFileConfiguration
import org.matrix.rustcomponents.sdk.initPlatform
import org.matrix.rustsdk.Android

/**
 * WorkManager starts on first use ([Configuration.Provider]), not at every process start: its jobs (scheduled
 * messages, reminders, background sync) ask for it themselves, and Android wakes those after a restart.
 */
class SendApplication : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration get() = Configuration.Builder().build()

    override fun onCreate() {
        super.onCreate()
        AppText.context = this

        // The SDK's JNI bootstrap registers Android's platform certificate verifier.
        // It must run before initPlatform() and before any ClientBuilder is used.
        System.loadLibrary("matrix_sdk_ffi")
        Android.init(this)
        val detailed = SendSettings.get(this).detailedLogs.value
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
        // Before the first activity, which it watches.
        AppLock.get(this)
        // So the "Messages" and "Calls" channels are in system settings before the first use; off the main
        // thread, as every place that posts to them makes sure of its channel first anyway.
        Thread {
            // A channel that can't be made now is made again by whatever posts to it; it must not kill the process.
            runCatching { dev.send.matrix.notifications.MessageNotifier.ensureChannel(this) }
            runCatching { dev.send.matrix.notifications.IncomingCalls.ensureChannel(this) }
        }.apply { name = "notification-channels"; isDaemon = true; start() }
        ConversationWidget.follow(this)
    }
}
