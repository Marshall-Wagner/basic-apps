package dev.montb.basicclock.data

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager

/**
 * Where the alarm data lives: device-protected storage, which is readable before the phone is
 * first unlocked after a reboot.
 *
 * Ordinary app storage only opens at that first unlock. An alarm app keeping its list there
 * cannot re-arm anything for a phone that rebooted overnight (an update, a crash, a flat battery
 * then charging) and is still sitting locked: the 07:00 alarm waits for an unlock that comes too
 * late. Only alarm times, labels and timer state are kept here, nothing sensitive.
 */
internal object Storage {

    /** Every prefs file the alarm and timer path reads; moved out of ordinary storage once. */
    private val FILES = listOf(AlarmStore.FILE, TimerStore.FILE, AlarmState.FILE)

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
