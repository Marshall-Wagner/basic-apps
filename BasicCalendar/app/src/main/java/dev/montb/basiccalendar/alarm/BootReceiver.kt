package dev.montb.basiccalendar.alarm

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.montb.basiccalendar.data.Storage

/**
 * AlarmManager forgets events on reboot, a clock / time-zone change can move an event's next
 * instant, and on Android 12 a revoked exact-alarm permission refuses every reminder until it is
 * granted again, so re-arm everything (reminders and snoozes) on all of those.
 *
 * LOCKED_BOOT_COMPLETED arrives right after a reboot, before anyone unlocks the phone, and the
 * event data is kept in device-protected storage so it can be read then. Without it, a phone that
 * rebooted overnight and sat locked had no reminders at all until it was unlocked.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        // Once unlocked, bring over anything an earlier version kept in ordinary storage.
        Storage.migrate(context)
        EventScheduler.rescheduleAll(context)
    }

    private companion object {
        val ACTIONS = setOf(
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )
    }
}
