package dev.montb.basicclock.alarm

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import dev.montb.basicclock.R
import dev.montb.basicclock.data.Alarm
import dev.montb.basicclock.data.AlarmStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Foreground service that actually rings: it plays the looping alarm sound (on the alarm
 * audio stream) and vibrates, and runs in the foreground behind the full-screen alarm
 * notification. Because the *service*, not the activity, produces the sound and vibration,
 * the alarm is heard even when Android downgrades the full-screen intent to a heads-up
 * notification (which it does on 14+ unless full-screen-intent access is granted).
 */
class AlarmService : Service() {

    /** What is ringing: a stored alarm, or a finished timer (no alarm, just a [label]). */
    data class Ringing(val alarmId: String?, val label: String?)

    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val autoSilence = Handler(Looper.getMainLooper())
    private val silenceRunnable = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A null intent means the system recreated us on its own rather than an alarm firing.
        // Treat it exactly like a stop: there is no alarm to ring, and ringing anyway is how a
        // killed service turns into a phantom alarm nobody can silence.
        if (intent == null || intent.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val alarm = intent.getStringExtra(EXTRA_ID)?.let { AlarmStore.get(this, it) }
        val label = intent.getStringExtra(EXTRA_LABEL)
        // Published before the notification goes up, so the ring screen it opens has something
        // to show, and so a second alarm replaces the first on that screen as well as in sound.
        announce(Ringing(alarm?.id, label))
        val notification = AlarmNotifier.build(this, alarm, label)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(AlarmNotifier.NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(AlarmNotifier.NOTIF_ID, notification)
        }

        startRinging(alarm)
        // Stop ringing on our own after a while. An alarm that rings until somebody finds the
        // off switch is the worst failure mode this app has, so it is bounded.
        autoSilence.removeCallbacks(silenceRunnable)
        autoSilence.postDelayed(silenceRunnable, AUTO_SILENCE_MS)

        // NOT sticky. START_STICKY asks Android to recreate this service after it is killed,
        // handing it a null intent: no alarm id, so it would ring the default tone with no way
        // to tell which alarm it was, and survive being dismissed. An alarm must only ever ring
        // because AlarmManager fired, and AlarmManager owns that schedule, not this service.
        return START_NOT_STICKY
    }

    private fun startRinging(alarm: Alarm?) {
        // A second alarm (or a timer, or a snooze) can start while one already rings. Stop the
        // first player before starting the next: overwriting it left the first looping with
        // nothing that could ever stop it, not even Stop or the auto-silence.
        stopPlayer()
        // The chosen sound first, then the system's alarm sound, then a tone built into the app.
        // A deleted ringtone, an unreadable file, or a phone still locked after a reboot (when a
        // ringtone kept in media storage can't be opened yet) must not leave the alarm silent.
        player = soundsFor(alarm).firstNotNullOfOrNull { play(it) }
        @Suppress("DEPRECATION")
        vibrator = getSystemService(VIBRATOR_SERVICE) as? Vibrator
        // Repeat the on/off pattern from index 0 until cancelled.
        vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 700), 0))
    }

    private fun soundsFor(alarm: Alarm?): List<Uri> = listOfNotNull(
        alarm?.soundUri?.let { runCatching { Uri.parse(it) }.getOrNull() },
        runCatching { RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM) }.getOrNull(),
        Settings.System.DEFAULT_ALARM_ALERT_URI,
        Uri.parse("android.resource://$packageName/${R.raw.fallback_alarm}")
    ).distinct()

    /** A started, looping player for [uri], or null (and nothing left open) if it won't play. */
    private fun play(uri: Uri): MediaPlayer? {
        val p = MediaPlayer()
        return try {
            p.setDataSource(this, uri)
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            p.isLooping = true
            p.prepare()
            p.start()
            p
        } catch (_: Exception) {
            p.release()
            null
        }
    }

    private fun stopPlayer() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
    }

    override fun onDestroy() {
        autoSilence.removeCallbacks(silenceRunnable)
        stopPlayer()
        vibrator?.cancel()
        vibrator = null
        // Clear the ongoing notification too. It is setOngoing/setAutoCancel(false), so if the
        // service goes away without this it can be left on screen with nothing behind it.
        AlarmNotifier.dismiss(this)
        // Nothing rings any more: the ring screen closes itself, whatever ended the ringing.
        announce(null)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "dev.montb.basicclock.action.STOP"
        const val EXTRA_ID = "alarm_id"
        const val EXTRA_LABEL = "label"

        /** How long an unattended alarm rings before silencing itself. */
        const val AUTO_SILENCE_MS = 10 * 60 * 1000L

        private val state = MutableStateFlow<Ringing?>(null)

        /** What is ringing right now, or null. The ring screen shows this and closes when it ends. */
        val ringing: StateFlow<Ringing?> = state

        internal fun announce(now: Ringing?) {
            state.value = now
        }

        fun start(context: Context, alarmId: String) {
            val i = Intent(context, AlarmService::class.java).putExtra(EXTRA_ID, alarmId)
            context.startForegroundService(i)
        }

        /** Ring for a finished countdown timer (no stored alarm; shows [label] on the ring). */
        fun startTimer(context: Context, label: String) {
            val i = Intent(context, AlarmService::class.java).putExtra(EXTRA_LABEL, label)
            context.startForegroundService(i)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, AlarmService::class.java).setAction(ACTION_STOP))
        }
    }
}
