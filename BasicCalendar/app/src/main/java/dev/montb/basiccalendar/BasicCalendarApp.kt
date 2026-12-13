package dev.montb.basiccalendar

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import dev.montb.basiccalendar.data.Storage

/** Application singleton: creates the notification channels, and moves the event data into
 *  device-protected storage once the phone is unlocked (see [Storage]). */
class BasicCalendarApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Storage.migrate(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALARM,
                getString(R.string.channel_alarm_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.channel_alarm_desc)
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                // The AlarmService plays the looping alarm sound + vibration itself (on the
                // alarm audio stream), so the notification channel stays silent, otherwise
                // both would sound at once.
                setSound(null, null)
                enableVibration(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_MISSED,
                getString(R.string.channel_missed_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.channel_missed_desc)
            }
        )
    }

    companion object {
        const val CHANNEL_ALARM = "events"
        const val CHANNEL_MISSED = "missed"
    }
}
