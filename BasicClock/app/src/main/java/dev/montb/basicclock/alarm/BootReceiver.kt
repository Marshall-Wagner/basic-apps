package dev.montb.basicclock.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.montb.basicclock.data.Storage

/**
 * AlarmManager forgets alarms on reboot, and a clock / time-zone change can move an alarm's next
 * instant, so re-arm everything (alarms, snoozes and the timer) on boot, TIME_SET and
 * TIMEZONE_CHANGED.
 *
 * LOCKED_BOOT_COMPLETED arrives right after a reboot, before anyone unlocks the phone, and the
 * alarm data is kept in device-protected storage so it can be read then. Without it, a phone that
 * rebooted overnight and sat locked had no alarms at all until it was unlocked.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        // Once unlocked, bring over anything an earlier version kept in ordinary storage.
        Storage.migrate(context)
        AlarmScheduler.rescheduleAll(context)
        TimerScheduler.rearm(context)
    }

    private companion object {
        val ACTIONS = setOf(
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            // Android 12 lets the user revoke exact alarms; granting them back re-arms everything.
            android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )
    }
}
