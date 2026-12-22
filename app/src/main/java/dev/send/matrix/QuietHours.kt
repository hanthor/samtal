package dev.send.matrix

import android.content.Context
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Settings → Quiet hours: when messages arrive without sound, vibration or a pop-up. One schedule per account. */
data class QuietHours(
    val enabled: Boolean = false,
    /** Minutes into the day, by the phone's clock. */
    val startMinute: Int = 22 * 60,
    /** At or before [startMinute] this is on the next day; the same time makes it a whole day. */
    val endMinute: Int = 7 * 60,
    /** The days quiet hours start on: Friday's go on into Saturday morning. */
    val days: Set<DayOfWeek> = DayOfWeek.entries.toSet(),
    /** Groups that still alert. */
    val allowedRooms: Set<String> = emptySet(),
    /** People who still alert, wherever they write. */
    val allowedPeople: Set<String> = emptySet(),
    /** Calls have a switch of their own. */
    val callsRing: Boolean = true,
) {
    fun activeAt(millis: Long, zone: ZoneId): Boolean {
        if (!enabled) return false
        val now = Instant.ofEpochMilli(millis)
        val today = now.atZone(zone).toLocalDate()
        // Only what started today or yesterday can still go on.
        return listOf(today.minusDays(1), today).any { day ->
            day.dayOfWeek in days &&
                now >= clockTime(day, startMinute, zone) &&
                now < clockTime(if (endMinute <= startMinute) day.plusDays(1) else day, endMinute, zone)
        }
    }

    /** Whether a message of [senderId] in [roomId], or their [call], has to stay silent. */
    fun silences(roomId: String, senderId: String?, call: Boolean, millis: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Boolean =
        !(call && callsRing) && roomId !in allowedRooms && senderId !in allowedPeople && activeAt(millis, zone)
}

/** When the clock shows [minute] on [day]: the first time if it does twice, and the moment of the jump if it skips it. */
private fun clockTime(day: LocalDate, minute: Int, zone: ZoneId): Instant {
    val local = day.atTime(minute / 60, minute % 60)
    val offset = zone.rules.getValidOffsets(local).firstOrNull() ?: return zone.rules.getTransition(local).instant
    return local.toInstant(offset)
}

internal fun quietHoursJson(quiet: QuietHours): String = JSONObject()
    .put("enabled", quiet.enabled)
    .put("start", quiet.startMinute)
    .put("end", quiet.endMinute)
    .put("days", JSONArray(quiet.days.map { it.value }.sorted()))
    .put("rooms", JSONArray(quiet.allowedRooms))
    .put("people", JSONArray(quiet.allowedPeople))
    .put("calls_ring", quiet.callsRing)
    .toString()

internal fun parseQuietHours(json: String?): QuietHours = runCatching {
    val saved = JSONObject(json ?: return QuietHours())
    fun strings(key: String) = saved.getJSONArray(key).let { array -> List(array.length()) { array.getString(it) }.toSet() }
    QuietHours(
        enabled = saved.getBoolean("enabled"),
        startMinute = saved.getInt("start").coerceIn(0, LAST_MINUTE),
        endMinute = saved.getInt("end").coerceIn(0, LAST_MINUTE),
        days = saved.getJSONArray("days").let { array -> List(array.length()) { DayOfWeek.of(array.getInt(it)) }.toSet() },
        allowedRooms = strings("rooms"),
        allowedPeople = strings("people"),
        callsRing = saved.getBoolean("calls_ring"),
    )
}.getOrDefault(QuietHours())

private const val LAST_MINUTE = 24 * 60 - 1

/** Each account's [QuietHours], on this phone only: another device may well be in another room. */
internal class QuietHoursStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("quiet_hours", Context.MODE_PRIVATE)
    private val _schedules = MutableStateFlow(prefs.all.mapValues { (_, json) -> parseQuietHours(json as? String) })
    /** By user ID; an account without an entry has the default, which is off. */
    val schedules: StateFlow<Map<String, QuietHours>> = _schedules.asStateFlow()

    fun of(accountId: String?): QuietHours = _schedules.value[accountId] ?: QuietHours()

    fun set(accountId: String, quiet: QuietHours) = synchronized(this) {
        _schedules.value += accountId to quiet
        prefs.edit().putString(accountId, quietHoursJson(quiet)).apply()
    }

    /** Sign-out: whom this account let through isn't kept. */
    fun clear() = synchronized(this) {
        _schedules.value = emptyMap()
        prefs.edit().clear().apply()
    }

    companion object {
        @Volatile private var instance: QuietHoursStore? = null

        fun get(context: Context): QuietHoursStore = instance ?: synchronized(this) {
            instance ?: QuietHoursStore(context.applicationContext).also { instance = it }
        }
    }
}
