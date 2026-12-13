package dev.montb.basiccalendar.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.montb.basiccalendar.data.CalendarEvent
import dev.montb.basiccalendar.data.EventState
import dev.montb.basiccalendar.data.EventStore
import dev.montb.basiccalendar.data.Rearm
import dev.montb.basiccalendar.ui.MainActivity
import java.time.Instant

/**
 * Arms/cancels events via [AlarmManager.setAlarmClock], the exact, Doze-exempt API that also
 * shows the status-bar alarm icon and needs no SCHEDULE_EXACT_ALARM permission (USE_EXACT_ALARM
 * is auto-granted). While waiting, the app runs nothing; the OS holds the schedule and wakes
 * [EventReceiver] at the event's exact instant.
 *
 * Each event has two independent slots: its reminder and a snooze. They used to share one, so
 * re-arming (which happens on every app open) silently cancelled or replaced a pending snooze.
 */
object EventScheduler {

    private fun pending(context: Context, event: CalendarEvent, action: String): PendingIntent {
        // A different action makes a different PendingIntent, even with the same request code.
        val intent = Intent(context, EventReceiver::class.java)
            .setAction(action)
            .putExtra(EventReceiver.EXTRA_ID, event.id)
        return PendingIntent.getBroadcast(
            context, event.requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun arm(context: Context, event: CalendarEvent, at: Long, action: String) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        // Tapping the status-bar alarm icon opens the app.
        val show = PendingIntent.getActivity(
            context, event.requestCode,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // A ROM can still refuse exact alarms (or, on Android 12, the user can revoke them). A
        // no-op beats a crash; the time is remembered regardless, so a refused reminder is later
        // reported missed instead of silently never ringing, and the app shows a banner.
        runCatching {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pending(context, event, action))
        }
    }

    /**
     * Arm [event]'s next reminder after [from].
     *
     * [from] exists for re-arming a repeating event the moment it fires. AlarmManager can deliver
     * the broadcast a hair before the exact instant, and [CalendarEvent.nextTrigger] only skips an
     * occurrence that is not still in the future, so re-arming with a plain "now" can pick the
     * very slot that just rang and fire again immediately. Callers that have just fired pass a
     * time safely past it.
     *
     * [catchUp]: an event just saved or switched on whose reminder time has already gone by rings
     * at its start instead (see [CalendarEvent.nextTrigger]).
     */
    fun schedule(
        context: Context,
        event: CalendarEvent,
        from: Instant = Instant.now(),
        catchUp: Boolean = false
    ) {
        // A silent event (notify = false) shows on the calendar but arms no alarm / notification.
        if (!event.notify) { cancelSchedule(context, event); return }
        val trigger = event.nextTrigger(from, startIfReminderPassed = catchUp)
            ?: run { cancelSchedule(context, event); return }
        armAt(context, event, trigger.toEpochMilli())
    }

    private fun armAt(context: Context, event: CalendarEvent, at: Long) {
        EventState.setArmedFor(context, event.id, at)
        arm(context, event, at, EventReceiver.ACTION_FIRE)
    }

    /** The event's reminder was switched off or the event deleted: nothing of it may ring, a
     *  pending snooze included. */
    fun cancel(context: Context, event: CalendarEvent) {
        cancelSchedule(context, event)
        cancelSnooze(context, event)
    }

    private fun cancelSchedule(context: Context, event: CalendarEvent) {
        context.getSystemService(AlarmManager::class.java)
            ?.cancel(pending(context, event, EventReceiver.ACTION_FIRE))
        EventState.clearArmed(context, event.id)
    }

    /** Re-fire this event [minutes] from now (Snooze), independent of its normal schedule. */
    fun snooze(context: Context, event: CalendarEvent, minutes: Int = 9) {
        val at = System.currentTimeMillis() + minutes * 60_000L
        EventState.setSnooze(context, event.id, at)
        arm(context, event, at, EventReceiver.ACTION_SNOOZE)
    }

    fun cancelSnooze(context: Context, event: CalendarEvent) {
        context.getSystemService(AlarmManager::class.java)
            ?.cancel(pending(context, event, EventReceiver.ACTION_SNOOZE))
        EventState.clearSnooze(context, event.id)
    }

    /** A reminder has rung and nothing more is due from it (a one-off). */
    fun rang(context: Context, event: CalendarEvent) = EventState.clearArmed(context, event.id)

    /**
     * Re-arm every stored event: after a reboot (AlarmManager forgets everything), a force-stop
     * (which cancels everything), a clock or time-zone change, an exact-alarm permission being
     * granted, and on every app open. Snoozes are re-armed too, and a reminder whose time went by
     * unrung is reported as missed.
     */
    fun rescheduleAll(context: Context) {
        val now = System.currentTimeMillis()
        val events = EventStore.getAll(context)
        EventState.retainOnly(context, events.map { it.id }.toSet())
        for (event in events) {
            val armedFor = EventState.armedFor(context, event.id)
            when (Rearm.plan(event, armedFor, now)) {
                Rearm.Plan.CANCEL -> cancelSchedule(context, event)
                Rearm.Plan.KEEP -> armAt(context, event, armedFor!!)
                Rearm.Plan.ARM -> schedule(context, event)
                Rearm.Plan.LEAVE -> Unit
                Rearm.Plan.MISSED -> {
                    AlarmNotifier.missed(context, event)
                    // The reminder is gone, but if the event itself is still ahead, ring at its start.
                    schedule(context, event, catchUp = true)
                }
            }
            val snoozeAt = EventState.snoozeAt(context, event.id)
            when (Rearm.planSnooze(snoozeAt, now)) {
                Rearm.SnoozePlan.ARM -> arm(context, event, snoozeAt!!, EventReceiver.ACTION_SNOOZE)
                Rearm.SnoozePlan.MISSED -> {
                    AlarmNotifier.missed(context, event, snoozed = true)
                    EventState.clearSnooze(context, event.id)
                }
                Rearm.SnoozePlan.NONE, Rearm.SnoozePlan.LEAVE -> Unit
            }
        }
    }
}
