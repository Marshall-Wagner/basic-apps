# BasicCalendar

A minimal **date and time-zone alarm calendar**: set an alarm for a specific future date and time in any city's zone, with optional weekly / monthly / yearly repeats, fully offline.

> Part of the [Basic Apps suite](../README.md). No `INTERNET` permission, so nothing you schedule leaves the device.

## Screenshots

| Month grid & upcoming | New event |
|---|---|
| <img src="docs/month-grid.png" width="250" alt="Month grid with event dots and the upcoming list"> | <img src="docs/editor.png" width="250" alt="New event editor with a live cross-time-zone conversion showing the local ring time"> |

> Demo events, captured on an emulator.

## Features

- **Next-event banner** at the top, showing the next event in your time and in the event's own zone side by side, with its reminder setting and how many events are on
- **Auto-silence** after 10 minutes, so an unattended reminder cannot ring indefinitely, and a **Stop** action on the notification itself, so it can always be silenced without relying on the full-screen alarm screen
- **Month grid + event list**: a tappable month calendar with today ringed, the selected day highlighted, and a dot on days that have an alarm; the list below shows that day's events in time order, or every event in calendar order (by when it happens, so a switched-off event keeps its place by date and a repeating one shows its next occurrence)
- **Date + time in a chosen time zone**: an event is anchored to a real calendar date and wall-clock time *in* a picked region, so it rings at the correct absolute moment across DST and even if the phone travels to another zone
- **Repeats**: once, weekly, monthly, or yearly; repeats re-arm their next occurrence. A one-off stays switched on after its reminder rings, since the switch says whether to be reminded, not whether the event exists, so its day keeps its dot and the banner keeps it until it starts
- **Reminder lead time**: ring at the event, or 30 or 60 minutes before it, for a heads-up ahead of time (repeats keep the same lead each occurrence); or **None** for a silent calendar entry that shows on the date but arms no alarm or notification. An event saved after its reminder time (a 10:00 event with a 30-minute reminder, saved at 09:45) rings at its start instead of not at all
- **Full-screen ring** over the lock screen with Snooze and Dismiss, plus a per-event ringtone picker
- **Survives reboot, clock, and time-zone changes**: reminders and snoozes are re-armed on `BOOT_COMPLETED`, `TIME_SET`, and `TIMEZONE_CHANGED`, and re-checked each time the app opens. A snooze has its own alarm slot and is saved, so re-arming can never cancel it
- **Rings after a reboot even before you unlock**: event data lives in device-protected storage and the reminder path is `directBootAware`, re-arming on `LOCKED_BOOT_COMPLETED`
- **Never loses a reminder quietly**: one whose time went by while the phone was off is reported in a "Missed reminder" notification (and still rings at the event's start if that is ahead), and the app warns when notifications, exact alarms (Android 12) or full-screen access are off

## Notable implementation

- Recurrence resolves through a small `java.time` engine (`CalendarEvent.nextTrigger`) that searches forward for the next valid instant; repeats skip dates the calendar doesn't have (a monthly-on-the-31st only fires in 31-day months, a yearly Feb-29 only in leap years) rather than sliding onto a day you didn't pick
- Rings via `AlarmManager.setAlarmClock`: exact and Doze-exempt, shows the status-bar alarm icon, and needs no `SCHEDULE_EXACT_ALARM` prompt (`USE_EXACT_ALARM` is auto-granted)
- A foreground media-playback service produces the looping alarm sound and vibration itself, so the event is still heard when Android downgrades the full-screen intent to a heads-up notification (14+ without full-screen-intent access). If the chosen ringtone can't play it falls back to the system alarm sound and then to a tone built into the app (`tools/make_fallback_tone.py`); two reminders at once replace each other rather than leaving one ringing with no way to stop it, and the ring screen closes itself when ringing ends
- Events persist as hand-encoded JSON in `SharedPreferences`, no database, no dependencies. One damaged entry is skipped and kept, never allowed to empty the whole list
- Fully offline by design: the missing `INTERNET` permission is the privacy guarantee

## Requirements

`minSdk 26`. Permissions: `POST_NOTIFICATIONS` (13+), `USE_EXACT_ALARM`, `USE_FULL_SCREEN_INTENT`, `RECEIVE_BOOT_COMPLETED`, `VIBRATE`, `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_MEDIA_PLAYBACK`. **No `INTERNET`.**
