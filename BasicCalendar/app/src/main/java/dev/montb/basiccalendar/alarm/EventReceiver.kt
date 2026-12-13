package dev.montb.basiccalendar.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.montb.basiccalendar.data.EventState
import dev.montb.basiccalendar.data.EventStore
import dev.montb.basiccalendar.data.Repeat
import java.time.Instant

/**
 * Woken by AlarmManager at an event's reminder, or at the end of a snooze. Keeps the schedule
 * honest first (a repeating event re-arms its next occurrence), and only then starts the ringing,
 * so nothing that goes wrong while starting it can cost a repeating event its future reminders.
 *
 * A one-off is no longer switched off when it rings. The switch says whether to be reminded, not
 * whether the event exists: switching it off made its day lose its dot in the month view, and the
 * next-event banner drop it between a lead reminder and the event's actual start.
 */
class EventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val event = EventStore.get(context, id) ?: return

        when (intent.action) {
            ACTION_FIRE -> {
                // Switched off (or made silent) after it was armed: the cancel lost a race.
                if (!event.enabled || !event.notify) return
                if (event.repeat == Repeat.NONE) {
                    EventScheduler.rang(context, event)
                } else {
                    // Re-arm from a minute past now, not from now. nextTrigger() skips an occurrence
                    // only while it is not still in the future, and AlarmManager can deliver this
                    // broadcast a hair early, in which case "now" would re-pick the slot that just
                    // rang and fire the event a second time. Events are minute-granular, so stepping
                    // forward a minute cannot skip a real occurrence.
                    EventScheduler.schedule(context, event, Instant.now().plusSeconds(60))
                }
            }
            // A snooze rings whether or not the reminder is still due.
            ACTION_SNOOZE -> EventState.clearSnooze(context, event.id)
            else -> return
        }

        // The foreground service plays the sound and shows the full-screen notification.
        // setAlarmClock briefly allowlists us, so starting it from here is normally permitted;
        // a ROM that refuses anyway must not swallow the reminder, so at least put it on screen.
        try {
            AlarmService.start(context, event.id)
        } catch (_: Exception) {
            AlarmNotifier.post(context, event)
        }
    }

    companion object {
        const val ACTION_FIRE = "dev.montb.basiccalendar.action.FIRE"
        const val ACTION_SNOOZE = "dev.montb.basiccalendar.action.SNOOZE_FIRE"
        const val EXTRA_ID = "event_id"
    }
}
