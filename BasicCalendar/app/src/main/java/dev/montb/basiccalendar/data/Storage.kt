package dev.montb.basiccalendar.data

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager

/**
 * Where the event data lives: device-protected storage, which is readable before the phone is
 * first unlocked after a reboot.
 *
 * Ordinary app storage only opens at that first unlock. A calendar keeping its events there
 * cannot re-arm a single reminder for a phone that rebooted overnight (an update, a crash, a flat
 * battery then charging) and is still sitting locked. Only event dates, times and labels are kept
 * here, nothing more sensitive than a calendar entry.
 */
internal object Storage {

    /** Every prefs file the reminder path reads; moved out of ordinary storage once. */
    private val FILES = listOf(EventStore.FILE, EventState.FILE)

    fun prefs(context: Context, name: String): SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences(name, Context.MODE_PRIVATE)

    /**
     * Move files that earlier versions wrote to ordinary storage. That is only possible once the
     * phone has been unlocked, since until then the old files can't be read at all. Cheap when
     * there is nothing left to move, so it runs on every app start and at boot.
     */
    fun migrate(context: Context) {
        val app = context.applicationContext
        val users = app.getSystemService(UserManager::class.java)
        if (users != null && !users.isUserUnlocked) return
        val protected = app.createDeviceProtectedStorageContext()
        for (name in FILES) runCatching { protected.moveSharedPreferencesFrom(app, name) }
    }
}
