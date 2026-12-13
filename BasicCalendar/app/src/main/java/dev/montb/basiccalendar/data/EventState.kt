package dev.montb.basiccalendar.data

import android.content.Context

/**
 * Per-event scheduling facts that AlarmManager never tells us back: the instant each event's
 * reminder is armed for, and when a snooze is due. Both matter after a reboot or force-stop, when
 * AlarmManager has forgotten everything: a pending snooze has to be armed again, a reminder has to
 * be re-armed for the instant it was set for, and one whose time went by while the phone was off
 * has to be reported missed.
 */
internal object EventState {
    const val FILE = "event_state"
    private const val ARMED = "armed."
    private const val SNOOZE = "snooze."

    private fun prefs(c: Context) = Storage.prefs(c, FILE)

    fun armedFor(c: Context, id: String): Long? = prefs(c).getLong(ARMED + id, 0L).takeIf { it > 0L }
    fun setArmedFor(c: Context, id: String, at: Long) = prefs(c).edit().putLong(ARMED + id, at).apply()
    fun clearArmed(c: Context, id: String) = remove(c, ARMED + id)

    fun snoozeAt(c: Context, id: String): Long? = prefs(c).getLong(SNOOZE + id, 0L).takeIf { it > 0L }
    fun setSnooze(c: Context, id: String, at: Long) = prefs(c).edit().putLong(SNOOZE + id, at).apply()
    fun clearSnooze(c: Context, id: String) = remove(c, SNOOZE + id)

    /** Forget everything kept for events that no longer exist. Writes nothing if nothing is stale. */
    fun retainOnly(c: Context, ids: Set<String>) {
        val p = prefs(c)
        val stale = p.all.keys.filter { it.substringAfter('.') !in ids }
        if (stale.isEmpty()) return
        p.edit().apply { stale.forEach { remove(it) } }.apply()
    }

    private fun remove(c: Context, key: String) {
        val p = prefs(c)
        if (p.contains(key)) p.edit().remove(key).apply()
    }
}
