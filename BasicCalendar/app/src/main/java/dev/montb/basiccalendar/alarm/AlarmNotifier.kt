package dev.montb.basiccalendar.alarm

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.montb.basiccalendar.BasicCalendarApp
import dev.montb.basiccalendar.R
import dev.montb.basiccalendar.data.CalendarEvent
import dev.montb.basiccalendar.ui.MainActivity
import dev.montb.basiccalendar.ui.RingActivity
import dev.montb.basiccalendar.util.Zones

/**
 * Builds the ongoing event notification the [AlarmService] runs in the foreground with. Its
 * full-screen intent brings up [RingActivity] over the lock screen (when the app has been
 * granted full-screen-intent access); tapping it opens the same screen otherwise. Also reports
 * reminders that could not ring at all.
 */
object AlarmNotifier {
    const val NOTIF_ID = 42
    private const val MISSED_TAG = "missed"

    fun build(context: Context, event: CalendarEvent?): Notification {
        val ring = Intent(context, RingActivity::class.java)
            .putExtra(RingActivity.EXTRA_ID, event?.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = PendingIntent.getActivity(
            context, event?.requestCode ?: 0, ring,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // Stop straight from the notification. Without this the ONLY way to silence a ringing
        // event was RingActivity via the full-screen intent, which Android 14+ downgrades to a
        // heads-up notification unless full-screen-intent access is granted, leaving an ongoing,
        // non-dismissible notification and no off switch.
        val stop = PendingIntent.getService(
            context, 0,
            Intent(context, AlarmService::class.java).setAction(AlarmService.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, BasicCalendarApp.CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .addAction(0, "Stop", stop)
            .setContentTitle(event?.label?.takeIf { it.isNotBlank() } ?: "Event")
            .setContentText(event?.let { whenText(it) } ?: "")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setAutoCancel(false)
            .setFullScreenIntent(pending, true)
            .setContentIntent(pending)
            .build()
    }

    fun dismiss(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIF_ID)
    }

    /** The ringing service could not be started: still put the reminder on screen, so it is at
     *  least seen. Without notification permission there is nothing more an app can do. */
    @SuppressLint("MissingPermission")
    fun post(context: Context, event: CalendarEvent) {
        AlarmService.announce(event.id)
        try {
            NotificationManagerCompat.from(context).notify(NOTIF_ID, build(context, event))
        } catch (_: SecurityException) {
        }
    }

    /**
     * A reminder that should have rung and couldn't: the phone was off, or the ROM had
     * force-stopped the app, when it was due. Said once, on a quiet channel of its own.
     */
    @SuppressLint("MissingPermission")
    fun missed(context: Context, event: CalendarEvent, snoozed: Boolean = false) {
        val what = event.label.takeIf { it.isNotBlank() }?.let { "$it, ${whenText(event)}" } ?: whenText(event)
        val text = "$what. The phone was off, or the app had been stopped, when it was due."
        val open = PendingIntent.getActivity(
            context, event.requestCode, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, BasicCalendarApp.CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(if (snoozed) "Missed snoozed reminder" else "Missed reminder")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(MISSED_TAG, event.requestCode, n)
        } catch (_: SecurityException) {
        }
    }

    private fun whenText(e: CalendarEvent) =
        "%02d:%02d  ·  %s".format(e.hour, e.minute, Zones.cityLabel(e.zoneId))
}
