package dev.send.matrix.notifications

import android.content.Context
import android.util.Log
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A step of handling a push, for dev/perf to time: the step's name only. */
internal fun logPerfStep(step: String) {
    Log.i("SamtalPerf", step)
}

/**
 * What became of the latest pushes, for the debug log: logcat rarely reaches back to a message that was missed.
 * Times and outcomes only, nothing about who wrote or where.
 */
internal object PushLog {
    private const val PREFS = "send_push_log"
    private const val KEY = "lines"
    private const val KEPT = 60
    private val TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

    @Synchronized
    fun add(context: Context, what: String, atMillis: Long = System.currentTimeMillis()) {
        val line = "${TIME.format(Instant.ofEpochMilli(atMillis).atZone(ZoneId.systemDefault()))} $what"
        prefs(context).edit().putString(KEY, (lines(context) + line).takeLast(KEPT).joinToString("\n")).apply()
    }

    /** Oldest first. */
    fun lines(context: Context): List<String> = prefs(context).getString(KEY, null)?.split('\n').orEmpty()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
