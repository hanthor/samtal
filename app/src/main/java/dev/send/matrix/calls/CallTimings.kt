package dev.send.matrix.calls

import android.os.SystemClock
import android.util.Log

/**
 * When each step of setting up a call, or of ringing for one, was reached. A step is logged as it happens
 * (`adb logcat -s SendCallTiming`), with the milliseconds since the call was asked for and nothing that says whose call it
 * is; dev/calls reads these lines to find the slow steps. Only a step's first time counts: requests that a running call
 * repeats aren't part of setting it up.
 */
internal class CallTimings(private val now: () -> Long = SystemClock::elapsedRealtime, private val log: (String) -> Unit = { Log.i(TAG, it) }) {
    data class Step(val name: String, val atMillis: Long)

    private class Timeline(val kind: String, val since: Long) {
        val steps = LinkedHashMap<String, Long>()
    }

    private val lock = Any()
    private var call: Timeline? = null
    /** By ring event. What a push is about is known only once its event is read, so most of these turn out to be messages. */
    private val arrivals = LinkedHashMap<String, Timeline>()

    /** A call of this [kind] ("call", "answer") was asked for: its steps count from here. */
    fun begin(kind: String) {
        synchronized(lock) { call = Timeline(kind, now()) }
        log("$kind +0 asked for")
    }

    /** The session takes over a call that [begin] announced earlier (a tap on Answer opens Send first), or was asked for one here. */
    fun started(kind: String) {
        if (synchronized(lock) { call?.let { it.kind != kind || it.steps.isNotEmpty() } ?: true }) begin(kind)
        reached("started")
    }

    /** The call being set up has reached [step]. */
    fun reached(step: String) = synchronized(lock) { call?.let { it.reach(step)?.let { at -> log("${it.kind} +$at $step") } } } ?: Unit

    /** A to-device message of [eventType] arrived. The first media key is a step: what is waited for before it is the way here. */
    fun received(eventType: String) {
        if ("encryption_key" in eventType) reached("media key received")
    }

    /** The event [eventId] was announced by a push or came with sync; logged only if it turns out to ring ([ringing]). */
    fun arrived(eventId: String, how: String) = synchronized(lock) {
        if (eventId in arrivals) return
        while (arrivals.size >= ARRIVALS_KEPT) arrivals.remove(arrivals.keys.first())
        arrivals[eventId] = Timeline(how, now())
    }

    fun arrival(eventId: String, step: String) { synchronized(lock) { arrivals[eventId]?.reach(step) } }

    /** The phone rings for [eventId]. */
    fun ringing(eventId: String) = synchronized(lock) {
        val arrival = arrivals[eventId] ?: return
        if (arrival.reach("ringing") != null) log(arrival.steps.entries.joinToString(prefix = "ring by ${arrival.kind}: ") { "+${it.value} ${it.key}" })
    }

    /** The steps of the call asked for last. */
    fun callSteps(): List<Step> = synchronized(lock) { call?.list().orEmpty() }

    /** When the call asked for last was asked for, in the clock of `SystemClock.elapsedRealtime`. */
    fun callSince(): Long = synchronized(lock) { call?.since ?: 0 }

    fun ringSince(eventId: String): Long = synchronized(lock) { arrivals[eventId]?.since ?: 0 }

    fun ringSteps(eventId: String): List<Step> = synchronized(lock) { arrivals[eventId]?.list().orEmpty() }

    private fun Timeline.reach(step: String): Long? = if (step in steps) null else (now() - since).also { steps[step] = it }

    private fun Timeline.list() = steps.map { (name, at) -> Step(name, at) }

    companion object {
        const val TAG = "SendCallTiming"

        /** Asked for with `adb shell setprop log.tag.SendCallTiming DEBUG` before Send is started: Element Call's core logs too (`matrix-rtc`). */
        val isDetailed: Boolean get() = Log.isLoggable(TAG, Log.DEBUG)

        /** What of the core tells how the connection to the media server is made. The rest logs every frame. */
        const val MEDIA_LOG = "matrix_rtc_livekit=debug,matrix_rtc_transport=debug,livekit=debug,livekit::rtc_engine=debug,libwebrtc=warn,webrtc_sys=warn"
        private const val ARRIVALS_KEPT = 20

        val shared = CallTimings()
    }
}
