package dev.montb.basicclock.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists alarms as a small JSON array in SharedPreferences (device-protected, see [Storage]).
 * No database, no dependencies, a handful of alarms is tiny, so this keeps the app's footprint
 * minimal.
 *
 * Damage is contained to what is damaged. A single unreadable entry used to make the whole list
 * read as empty, and the next save then wrote that empty list over every alarm. Now each entry
 * is read on its own: one that can't be read is skipped and written back untouched, and a list
 * too damaged to parse at all is set aside under its own key before anything is saved over it.
 */
object AlarmStore {
    internal const val FILE = "alarms"
    private const val KEY = "list"
    private const val KEY_UNREADABLE = "unreadable"

    private fun prefs(c: Context) = Storage.prefs(c, FILE)

    fun getAll(context: Context): List<Alarm> {
        val arr = parse(prefs(context).getString(KEY, null)) ?: return emptyList()
        return entries(arr).mapNotNull { o -> runCatching { fromJson(o) }.getOrNull() }
    }

    fun get(context: Context, id: String): Alarm? = getAll(context).firstOrNull { it.id == id }

    fun saveAll(context: Context, alarms: List<Alarm>) {
        val p = prefs(context)
        val edit = p.edit()
        val arr = JSONArray()
        alarms.forEach { arr.put(toJson(it)) }
        val raw = p.getString(KEY, null)
        if (raw != null) {
            val old = parse(raw)
            if (old == null) {
                // Not even a list any more: keep the first such copy rather than lose it.
                if (!p.contains(KEY_UNREADABLE)) edit.putString(KEY_UNREADABLE, raw)
            } else {
                // Entries that couldn't be read go back as they were.
                entries(old).filter { runCatching { fromJson(it) }.isFailure }.forEach { arr.put(it) }
            }
        }
        edit.putString(KEY, arr.toString()).apply()
    }

    /** Insert or replace by id; returns the updated list. */
    fun upsert(context: Context, alarm: Alarm): List<Alarm> {
        val list = getAll(context).toMutableList()
        val idx = list.indexOfFirst { it.id == alarm.id }
        if (idx >= 0) list[idx] = alarm else list.add(alarm)
        saveAll(context, list)
        return list
    }

    fun delete(context: Context, id: String): List<Alarm> {
        val list = getAll(context).filterNot { it.id == id }
        saveAll(context, list)
        return list
    }

    private fun parse(raw: String?): JSONArray? = raw?.let { runCatching { JSONArray(it) }.getOrNull() }

    private fun entries(arr: JSONArray): List<JSONObject> =
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }

    private fun toJson(a: Alarm) = JSONObject().apply {
        put("id", a.id)
        put("hour", a.hour)
        put("minute", a.minute)
        put("zoneId", a.zoneId)
        put("label", a.label)
        put("days", JSONArray(a.days.toList()))
        put("enabled", a.enabled)
        if (a.soundUri != null) put("soundUri", a.soundUri)
    }

    private fun fromJson(o: JSONObject): Alarm {
        val daysArr = o.optJSONArray("days") ?: JSONArray()
        val days = (0 until daysArr.length()).map { daysArr.getInt(it) }.toSet()
        return Alarm(
            id = o.getString("id"),
            hour = o.getInt("hour"),
            minute = o.getInt("minute"),
            zoneId = o.getString("zoneId"),
            label = o.optString("label", ""),
            days = days,
            enabled = o.optBoolean("enabled", true),
            soundUri = o.optString("soundUri", "").ifBlank { null }
        )
    }
}
