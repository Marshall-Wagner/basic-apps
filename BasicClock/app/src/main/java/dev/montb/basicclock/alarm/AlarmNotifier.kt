package dev.montb.basicclock.alarm

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.montb.basicclock.BasicClockApp
import dev.montb.basicclock.R
import dev.montb.basicclock.data.Alarm
import dev.montb.basicclock.ui.MainActivity
import dev.montb.basicclock.ui.RingActivity
import dev.montb.basicclock.util.Zones

/**
 * Builds the ongoing alarm notification the [AlarmService] runs in the foreground with. Its
 * full-screen intent brings up [RingActivity] over the lock screen (when the app has been
 * granted full-screen-intent access); tapping it opens the same screen otherwise. Also reports
 * alarms that could not ring at all.
 */
object AlarmNotifier {
    const val NOTIF_ID = 42
    private const val MISSED_TAG = "missed"
    private const val TIMER_MISSED_ID = 0x7133

    fun build(context: Context, alarm: Alarm?, label: String? = null): Notification {
        val ring = Intent(context, RingActivity::class.java)
            .putExtra(RingActivity.EXTRA_ID, alarm?.id)
            .putExtra(RingActivity.EXTRA_LABEL, label)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = PendingIntent.getActivity(
            context, alarm?.requestCode ?: 0, ring,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // Stop straight from the notification. Without this the ONLY way to silence a ringing
        // alarm was RingActivity via the full-screen intent, which Android 14+ downgrades to a
        // heads-up notification unless full-screen-intent access is granted, leaving an ongoing,
        // non-dismissible notification and no off switch.
        val stop = PendingIntent.getService(
            context, 0,
            Intent(context, AlarmService::class.java).setAction(AlarmService.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, BasicClockApp.CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .addAction(0, "Stop", stop)
            .setContentTitle(label ?: alarm?.label?.takeIf { it.isNotBlank() } ?: "Alarm")
            .setContentText(
                when {
                    label != null -> "Time's up"
                    alarm != null -> "%02d:%02d  ·  %s".format(alarm.hour, alarm.minute, alarm.zoneId)
                    else -> ""
                }
            )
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

    /** The ringing service could not be started: still put the alarm on screen, so it is at least
     *  seen. Without notification permission there is nothing more an app can do. */
    @SuppressLint("MissingPermission")
    fun post(context: Context, alarm: Alarm) {
        AlarmService.announce(AlarmService.Ringing(alarm.id, null))
        try {
            NotificationManagerCompat.from(context).notify(NOTIF_ID, build(context, alarm))
        } catch (_: SecurityException) {
        }
    }

    /**
     * An alarm that should have rung and couldn't: the phone was off, or the ROM had force-stopped
     * the app, when it was due. Said once, on a quiet channel of its own, instead of the alarm
     * quietly moving to the next day as if nothing had happened.
     */
    fun missed(context: Context, alarm: Alarm, snoozed: Boolean = false) {
        val time = "%02d:%02d  ·  %s".format(alarm.hour, alarm.minute, Zones.cityLabel(alarm.zoneId))
        val what = alarm.label.takeIf { it.isNotBlank() }?.let { "$it, $time" } ?: time
        quiet(
            context, alarm.requestCode,
            if (snoozed) "Missed snoozed alarm" else "Missed alarm",
            "$what. The phone was off, or the app had been stopped, when it was due."
        )
    }

    fun missedTimer(context: Context) =
        quiet(context, TIMER_MISSED_ID, "Timer finished", "It ran out while the phone was off.")

    @SuppressLint("MissingPermission")
    private fun quiet(context: Context, id: Int, title: String, text: String) {
        val open = PendingIntent.getActivity(
            context, id, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, BasicClockApp.CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(MISSED_TAG, id, n)
        } catch (_: SecurityException) {
        }
    }
}
