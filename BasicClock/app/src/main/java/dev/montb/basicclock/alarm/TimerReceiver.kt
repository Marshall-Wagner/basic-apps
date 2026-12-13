package dev.montb.basicclock.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Woken by AlarmManager when the countdown reaches zero. Clears the stored running state first,
 * so the countdown can never be left stuck, then rings via the shared [AlarmService] (labelled
 * "Timer").
 */
class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE) return
        TimerScheduler.onFired(context)
        try {
            AlarmService.startTimer(context, "Timer")
        } catch (_: Exception) {
            // A ROM refusing the foreground start: say so rather than end in silence.
            AlarmNotifier.missedTimer(context)
        }
    }

    companion object {
        const val ACTION_FIRE = "dev.montb.basicclock.action.TIMER_FIRE"
    }
}
