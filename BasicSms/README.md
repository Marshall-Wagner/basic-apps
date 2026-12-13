# BasicSms

A minimal **default SMS/MMS app** with reliable background receipt, fully offline.

> Part of the [Basic Apps suite](../README.md). No `INTERNET` permission.

## Screenshots

| Conversations | New message |
|---|---|
| <img src="docs/messages-list.png" width="250" alt="Conversation list"> | <img src="docs/new-message.png" width="250" alt="New message"> |

> Demo data, fictional 555-01xx numbers, captured on an emulator.

## Features

- **Conversation list & threads**: streamed with Paging 3, contact-name resolution, unread badges. Both update live: a message that arrives while a conversation is open appears straight away, is marked read, and the view follows it to the bottom unless you have scrolled up to read older messages
- **Reliable background receipt**: a manifest `SMS_DELIVER` receiver that wakes even when the app was killed, with the notification posted before storage so a login code is never lost to a failed write
- **Multi-SIM send** with a SIM picker. A text shows "Sending…" until the network accepts it, and one that never left (no signal, no credit) shows "Not sent. Tap to retry" instead of looking delivered
- **Backup import**: restore the SMS from an "SMS Import / Export" `.zip` into the system SMS store, skipping duplicates. Picture messages (MMS) are counted but not imported
- **Notifications**: per-conversation, cleared automatically when you read the thread; a banner warns if notifications are switched off
- **Copy** any message's text (handy for OTP codes)

## Notable implementation

- Holds the default-SMS role; reads and writes everything (received, sent, imported) in the system SMS provider, so messages survive reinstalls. A received text is dated by the phone's clock on arrival, with the network's timestamp kept as `date_sent`, so a delayed text lands at the bottom of the thread rather than hours up
- Self-heals the CN-ROM "default-SMS setting drift" that can silently stop incoming texts
- Foreground-gated mark-as-read via `repeatOnLifecycle(RESUMED)` so a message arriving while backgrounded keeps its notification
- Live updates cost nothing in the background: the SMS-store observer is collected lifecycle-aware (`collectAsStateWithLifecycle`, `repeatOnLifecycle(STARTED)`) and unregisters when the app leaves the screen, and a burst of store writes is debounced into one re-query
- `POST_NOTIFICATIONS` correctly guarded so notifications work on Android 11-15 alike

## Requirements

Set as the default SMS app. `minSdk 26`. Key permissions: `SEND_SMS`, `RECEIVE_SMS`, `READ_SMS`, `RECEIVE_MMS`, `RECEIVE_WAP_PUSH`, `READ_CONTACTS`, `READ_PHONE_STATE`, `POST_NOTIFICATIONS` (13+).
