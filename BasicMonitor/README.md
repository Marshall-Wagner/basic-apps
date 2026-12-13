# BasicMonitor

A minimal, zero-permission **hardware monitor**, a portable, offline stand-in for gaming-phone dashboards like ASUS Armoury Crate.

> Part of the [Basic Apps suite](../README.md). No permissions at all; every stat comes from a public API or a world-readable file. No `INTERNET`.

## Screenshots

| Snapdragon 8+ Gen 1 (ROG Phone 6) | Snapdragon 888 (ROG Phone 5) |
|---|---|
| <img src="docs/dashboard-rog6.png" width="250" alt="Dashboard on ROG Phone 6"> | <img src="docs/dashboard-rog5.png" width="250" alt="Dashboard on ROG Phone 5"> |

> The same zero-permission APK on two devices; note the CPU/GPU model fallbacks resolve correctly on each.

## Features

Live dashboard (refreshes ~1×/second):

- **CPU**: model (e.g. "Snapdragon 8+ Gen 1"), current top clock, per-core MHz, core count
- **GPU**: model via OpenGL (e.g. "Adreno 730"); clock shown when the kernel exposes it, else an honest "hidden (root required)"
- **Memory**: used / total + free
- **Swap**: combined zram / virtual-RAM usage (or "None active")
- **Storage**: free / total
- **Battery**: level, temperature, charging state
- **Thermal**: Android's throttling status and headroom (Android 10/11+), plus the CPU and GPU temperature sensors on phones whose ROM lets apps read them (most don't without root)

**Thermal test** (with a baseline):

- Runs all cores flat out for 15 minutes (20 threads, the same shape as the CPU Throttling Test app reviewers use) and measures how much of its top speed the phone keeps as it heats up, with a live chart
- Checks for a fair start (unplugged, at least 30% battery, battery at 35 °C or cooler); the first fair run becomes the phone's **baseline**, and any run can be made the baseline later
- Later runs are compared with the baseline: same, slightly worse, worse or better, with notes that separate a warm start or a system update from signs of worn cooling (slowing sooner; slowing more without getting warmer; the chip running hotter against the battery)
- Shows what reviewers measured on **new** phones of the same model (speed kept and outside temperatures) for the ROG Phone 5/6, Galaxy S22+ (Snapdragon), S23/S24/S25 Ultra and Pixel 9 Pro/10 Pro, plus a guide to normal battery, outside and chip temperatures
- Stops if the app leaves the screen (Android slows apps it can't see); runs are stored only in the app's private storage

## Notable implementation

- **Reads only what a non-root app truly can**, and degrades honestly where the OS locks things down:
  - CPU clock from `/sys/.../cpufreq/scaling_cur_freq`; CPU model from `Build.SOC_MODEL` (12+) with `/proc/cpuinfo` + board-codename fallbacks
  - GPU model from a 1×1 offscreen EGL context reading `GL_RENDERER`; GPU clock is usually SELinux-blocked, and the app says so rather than faking it
  - RAM/swap from `ActivityManager` + `/proc/meminfo`, storage from `StatFs`, battery from `BatteryManager`
  - Thermal status and headroom from `PowerManager`; chip temperatures from `/sys/class/thermal` zones only where the ROM leaves them readable
- Portable where OEM tools aren't: because it needs no vendor hooks, the same APK runs on any phone from Android 8 (API 26) up

## Requirements

`minSdk 26`. **No permissions.**
