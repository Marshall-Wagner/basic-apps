package dev.montb.basicclock.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.montb.basicclock.data.Alarm
import dev.montb.basicclock.data.AlarmState
import dev.montb.basicclock.data.AlarmStore
import dev.montb.basicclock.data.Rearm
import dev.montb.basicclock.ui.MainActivity
import java.time.Instant

/**
 * Arms/cancels alarms via [AlarmManager.setAlarmClock], the exact, Doze-exempt API that
 * also shows the status-bar alarm icon and, unlike setExactAndAllowWhileIdle, needs no
 * SCHEDULE_EXACT_ALARM permission. While waiting, the app runs nothing; the OS holds the
 * schedule and wakes [AlarmReceiver] at the exact instant.
 *
 * Each alarm has two independent slots: its regular schedule and a snooze. They used to share
 * one, so re-arming the schedule (which happens on every app open) silently cancelled or
 * replaced a pending snooze, and the snoozed alarm never came back.
 */
object AlarmScheduler {

    private fun pending(context: Context, alarm: Alarm, action: String): PendingIntent {
        // A different action makes a different PendingIntent, even with the same request code.
        val intent = Intent(context, AlarmReceiver::class.java)
            .setAction(action)
            .putExtra(AlarmReceiver.EXTRA_ID, alarm.id)
        return PendingIntent.getBroadcast(
            context, alarm.requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun arm(context: Context, alarm: Alarm, at: Long, action: String) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        // Tapping the status-bar alarm icon opens the app.
        val show = PendingIntent.getActivity(
            context, alarm.requestCode,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // Guard against ROMs that still deny exact alarms despite USE_EXACT_ALARM, a no-op
        // beats a crash. On normal devices USE_EXACT_ALARM is auto-granted so this succeeds.
        runCatching {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pending(context, alarm, action))
        }
    }

    /**
     * Arm [alarm] for its next occurrence after [from].
     *
     * [from] exists for re-arming a repeating alarm the moment it fires. AlarmManager can deliver
     * the broadcast a hair before the exact instant, and [Alarm.nextTrigger] only skips an
     * occurrence that is not still in the future, so re-arming with a plain "now" can pick the
     * very slot that just rang and fire again immediately. Callers that have just fired pass a
     * time safely past it.
     */
    fun schedule(context: Context, alarm: Alarm, from: Instant = Instant.now()) {
        val trigger = alarm.nextTrigger(from) ?: run { cancelSchedule(context, alarm); return }
        val at = trigger.toEpochMilli()
        // Remembered even if a ROM refused the arm: then the alarm is reported missed later,
        // which is the truth, instead of silently never ringing.
        AlarmState.setArmedFor(context, alarm.id, at)
        arm(context, alarm, at, AlarmReceiver.ACTION_FIRE)
    }

    /** The alarm was switched off or deleted: nothing of it may ring, a pending snooze included. */
    fun cancel(context: Context, alarm: Alarm) {
        cancelSchedule(context, alarm)
        cancelSnooze(context, alarm)
    }

    private fun cancelSchedule(context: Context, alarm: Alarm) {
        context.getSystemService(AlarmManager::class.java)
            ?.cancel(pending(context, alarm, AlarmReceiver.ACTION_FIRE))
        AlarmState.clearArmed(context, alarm.id)
    }

    /** Re-fire this alarm [minutes] from now (Snooze), independent of its normal schedule. */
    fun snooze(context: Context, alarm: Alarm, minutes: Int = 9) {
        val at = System.currentTimeMillis() + minutes * 60_000L
        AlarmState.setSnooze(context, alarm.id, at)
        arm(context, alarm, at, AlarmReceiver.ACTION_SNOOZE)
    }

    fun cancelSnooze(context: Context, alarm: Alarm) {
        context.getSystemService(AlarmManager::class.java)
            ?.cancel(pending(context, alarm, AlarmReceiver.ACTION_SNOOZE))
        AlarmState.clearSnooze(context, alarm.id)
    }

    /** A one-off alarm has rung: switch it off. Its snooze slot, if one is taken, is untouched. */
    fun finishOneShot(context: Context, alarm: Alarm) {
        AlarmStore.upsert(context, alarm.copy(enabled = false))
        AlarmState.clearArmed(context, alarm.id)
    }

    /**
     * Re-arm every stored alarm: after a reboot (AlarmManager forgets everything), a force-stop
     * (which cancels everything), a clock or time-zone change, and on every app open. Snoozes
     * are re-armed too, and anything whose time went by unrung is reported as missed.
     */
    fun rescheduleAll(context: Context) {
        val now = System.currentTimeMillis()
        val alarms = AlarmStore.getAll(context)
        AlarmState.retainOnly(context, alarms.map { it.id }.toSet())
        for (alarm in alarms) {
            when (Rearm.plan(alarm, AlarmState.armedFor(context, alarm.id), now)) {
                Rearm.Plan.CANCEL -> cancelSchedule(context, alarm)
                Rearm.Plan.ARM -> schedule(context, alarm)
                Rearm.Plan.LEAVE -> Unit
                Rearm.Plan.MISSED_SWITCH_OFF -> {
                    AlarmNotifier.missed(context, alarm)
                    finishOneShot(context, alarm)
                }
                Rearm.Plan.MISSED_ARM_NEXT -> {
                    AlarmNotifier.missed(context, alarm)
                    schedule(context, alarm)
                }
            }
            val snoozeAt = AlarmState.snoozeAt(context, alarm.id)
            when (Rearm.planSnooze(snoozeAt, now)) {
                Rearm.SnoozePlan.ARM -> arm(context, alarm, snoozeAt!!, AlarmReceiver.ACTION_SNOOZE)
                Rearm.SnoozePlan.MISSED -> {
                    AlarmNotifier.missed(context, alarm, snoozed = true)
                    AlarmState.clearSnooze(context, alarm.id)
                }
                Rearm.SnoozePlan.NONE, Rearm.SnoozePlan.LEAVE -> Unit
            }
        }
    }
}
