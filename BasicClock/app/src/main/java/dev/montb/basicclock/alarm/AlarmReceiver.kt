package dev.montb.basicclock.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.montb.basicclock.data.AlarmState
import dev.montb.basicclock.data.AlarmStore
import java.time.Instant

/**
 * Woken by AlarmManager at an alarm's instant, or at the end of a snooze. Keeps the schedule
 * honest first (repeating alarms re-arm their next occurrence; one-shots flip off), and only then
 * starts the ringing, so nothing that goes wrong while starting it can cost a repeating alarm its
 * future occurrences.
 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val alarm = AlarmStore.get(context, id) ?: return

        when (intent.action) {
            ACTION_FIRE -> {
                // Switched off after it was armed: the cancel lost a race with the fire.
                if (!alarm.enabled) return
                if (alarm.days.isNotEmpty()) {
                    // Re-arm from a minute past now, not from now. Alarms are minute-granular, so
                    // this cannot skip a real occurrence, but it does guarantee we never re-pick
                    // the slot that just rang, which would fire the alarm a second time.
                    AlarmScheduler.schedule(context, alarm, Instant.now().plusSeconds(60))
                } else {
                    AlarmScheduler.finishOneShot(context, alarm)
                }
            }
            // A snooze rings whether or not the alarm is still on: a one-off switched itself off
            // when it first rang, and that must not swallow the snooze taken from it.
            ACTION_SNOOZE -> AlarmState.clearSnooze(context, alarm.id)
            else -> return
        }

        // The foreground service plays the sound and shows the full-screen alarm notification.
        // setAlarmClock briefly allowlists us, so starting it from here is normally permitted;
        // a ROM that refuses anyway must not swallow the alarm, so at least put up the alarm
        // notification and its full-screen screen.
        try {
            AlarmService.start(context, alarm.id)
        } catch (_: Exception) {
            AlarmNotifier.post(context, alarm)
        }
    }

    companion object {
        const val ACTION_FIRE = "dev.montb.basicclock.action.FIRE"
        const val ACTION_SNOOZE = "dev.montb.basicclock.action.SNOOZE_FIRE"
        const val EXTRA_ID = "alarm_id"
    }
}
