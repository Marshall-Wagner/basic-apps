# BasicClock

A minimal **clock** app (time-zone-anchored alarms, world clock, stopwatch, and timer), fully offline.

> Part of the [Basic Apps suite](../README.md). No `INTERNET` permission.

## Screenshots

| Alarms | World clock | Time-zone picker |
|---|---|---|
| <img src="docs/alarms.png" width="250" alt="Time-zone-anchored alarms"> | <img src="docs/world-clock.png" width="250" alt="World clock"> | <img src="docs/timezone-picker.png" width="250" alt="Searchable time-zone picker"> |

| Stopwatch | Timer | Running timer |
|---|---|---|
| <img src="docs/stopwatch.png" width="250" alt="Stopwatch with lap splits"> | <img src="docs/timer-set.png" width="250" alt="Timer setup"> | <img src="docs/timer-running.png" width="250" alt="Running countdown timer"> |

## Features

- **Next-alarm banner** at the top of the list, showing when it rings in your time and in the alarm's own zone side by side (they can fall on different days), plus armed alarms sorted above switched-off ones, soonest first. An alarm that is on can never hide below a pile of disabled ones, which is how a forgotten one goes off in the middle of the night
- **Auto-silence** after 10 minutes, so an unattended alarm cannot ring indefinitely, and a **Stop** action on the notification itself, so it can always be silenced without relying on the full-screen alarm screen
- **Time-zone-anchored alarms**: set "9:00 AM New York time" and it rings at the correct *local* moment, staying right across DST changes and even if the phone travels to another zone
- **Full editor**: Material time picker, a searchable time-zone picker with a Recent list and city + country labels, repeat-day chips, a ringtone picker, and a label
- **Reliable ringing**: a foreground service plays the looping alarm sound + vibration behind a full-screen notification, so it's heard even when Android downgrades the full-screen intent to a heads-up
- **Dismiss / Snooze**, and a World Clock tab with live times, GMT offsets, and country names
- **Stopwatch**: start / pause, lap splits, and reset at centisecond precision; keeps running when you switch tabs
- **Timer**: set hours / minutes / seconds and count down, with pause / resume / cancel; it rings even when the app is closed, reusing the alarm's full-screen ring

## Notable implementation

- Fires via `AlarmManager.setAlarmClock()`: exact, Doze-exempt, needs no `SCHEDULE_EXACT_ALARM` (uses `USE_EXACT_ALARM`, the alarm-app permission)
- Next fire time is computed as an `Instant` from the target `ZonedDateTime`, which is what makes it DST- and travel-correct
- Re-arms on boot / clock / time-zone change, and on app open (self-heal against OEM force-stops that cancel pending alarms). Snoozes and the timer are re-armed too: a snooze has its own alarm slot and is saved, so re-arming can never cancel it
- **Rings after a reboot even before you unlock**: alarm data lives in device-protected storage and the alarm path is `directBootAware`, re-arming on `LOCKED_BOOT_COMPLETED`, so a phone that rebooted overnight still rings at 07:00
- **Never moves a missed alarm to tomorrow**: an alarm (or snooze, or timer) whose time went by while the phone was off is reported in a "Missed alarm" notification; a one-off is switched off rather than ringing a day late
- **Always makes a sound**: if the chosen ringtone can't be played (deleted, unreadable, or not yet readable before the first unlock), it falls back to the system alarm sound and then to a tone built into the app (`tools/make_fallback_tone.py`). Two alarms at once replace each other rather than leaving one ringing with no way to stop it, and the ring screen closes itself when ringing ends
- Persists a handful of alarms as JSON in SharedPreferences, no database, near-zero idle footprint. One damaged entry is skipped and kept, never allowed to empty the whole list
- The timer reuses the alarm's exact-schedule + foreground-ring path, so it fires reliably in the background with no extra permissions; the stopwatch derives elapsed time from `elapsedRealtime()` marks (not a ticker), so it stays accurate regardless of UI redraws

## Requirements

`minSdk 26`. Permissions: `USE_EXACT_ALARM`, `USE_FULL_SCREEN_INTENT`, `FOREGROUND_SERVICE(_MEDIA_PLAYBACK)`, `RECEIVE_BOOT_COMPLETED`, `VIBRATE`, `POST_NOTIFICATIONS` (13+). On Android 14+, grant full-screen intents so alarms take over the screen.
