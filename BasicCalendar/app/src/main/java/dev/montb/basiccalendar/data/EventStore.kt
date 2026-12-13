package dev.montb.basiccalendar.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists events as a small JSON array in SharedPreferences (device-protected, see [Storage]).
 * No database, no dependencies, a handful of events is tiny, so this keeps the app's footprint
 * minimal.
 *
 * Damage is contained to what is damaged. A single unreadable entry used to make the whole list
 * read as empty, and the next save (one firing reminder is enough) then wrote that over every
 * event. Now each entry is read on its own: one that can't be read is skipped and written back
 * untouched, and a list too damaged to parse at all is set aside under its own key before
 * anything is saved over it.
 */
object EventStore {
    internal const val FILE = "events"
    private const val KEY = "list"
    private const val KEY_UNREADABLE = "unreadable"

    private fun prefs(c: Context) = Storage.prefs(c, FILE)

    fun getAll(context: Context): List<CalendarEvent> {
        val arr = parse(prefs(context).getString(KEY, null)) ?: return emptyList()
        return entries(arr).mapNotNull { o -> runCatching { fromJson(o) }.getOrNull() }
    }

    fun get(context: Context, id: String): CalendarEvent? =
        getAll(context).firstOrNull { it.id == id }

    fun saveAll(context: Context, events: List<CalendarEvent>) {
        val p = prefs(context)
        val edit = p.edit()
        val arr = JSONArray()
        events.forEach { arr.put(toJson(it)) }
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
    fun upsert(context: Context, event: CalendarEvent): List<CalendarEvent> {
        val list = getAll(context).toMutableList()
        val idx = list.indexOfFirst { it.id == event.id }
        if (idx >= 0) list[idx] = event else list.add(event)
        saveAll(context, list)
        return list
    }

    fun delete(context: Context, id: String): List<CalendarEvent> {
        val list = getAll(context).filterNot { it.id == id }
        saveAll(context, list)
        return list
    }

    private fun parse(raw: String?): JSONArray? = raw?.let { runCatching { JSONArray(it) }.getOrNull() }

    private fun entries(arr: JSONArray): List<JSONObject> =
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }

    private fun toJson(e: CalendarEvent) = JSONObject().apply {
        put("id", e.id)
        put("year", e.year)
        put("month", e.month)
        put("day", e.day)
        put("hour", e.hour)
        put("minute", e.minute)
        put("zoneId", e.zoneId)
        put("label", e.label)
        put("repeat", e.repeat.name)
        put("leadMinutes", e.leadMinutes)
        put("notify", e.notify)
        put("enabled", e.enabled)
        if (e.soundUri != null) put("soundUri", e.soundUri)
    }

    private fun fromJson(o: JSONObject): CalendarEvent = CalendarEvent(
        id = o.getString("id"),
        year = o.getInt("year"),
        month = o.getInt("month"),
        day = o.getInt("day"),
        hour = o.getInt("hour"),
        minute = o.getInt("minute"),
        zoneId = o.getString("zoneId"),
        label = o.optString("label", ""),
        repeat = runCatching { Repeat.valueOf(o.optString("repeat", "NONE")) }
            .getOrDefault(Repeat.NONE),
        leadMinutes = o.optInt("leadMinutes", 0),
        notify = o.optBoolean("notify", true),
        enabled = o.optBoolean("enabled", true),
        soundUri = o.optString("soundUri", "").ifBlank { null }
    )
}
