#!/usr/bin/env python3
"""Build res/raw/fallback_alarm.wav: the tone an alarm plays when no other sound will.

The chosen ringtone can be deleted, unreadable, or (on a phone still locked after a reboot) not
openable yet, and the system alarm sound can fail the same ways. This tone ships inside the app,
so it always plays. Synthesised here rather than taken from anywhere, so there is no licence to
track: three short 880 Hz beeps and a pause, 1.2 s, looped by the player.

Usage: python3 tools/make_fallback_tone.py   (from the app's project folder)
"""
import math
import pathlib
import struct
import wave

RATE = 22050          # Hz, mono, 16-bit: plenty for a beep and keeps the file small
FREQ = 880.0          # A5: cuts through without being shrill
LEVEL = 0.6           # of full scale, leaving headroom
FADE = 0.005          # s of fade at each beep edge, so the beeps don't click

# (seconds, sounding?) in order; the player loops the whole pattern
PATTERN = [(0.12, True), (0.08, False), (0.12, True), (0.08, False),
           (0.12, True), (0.68, False)]


def samples():
    for seconds, on in PATTERN:
        n = int(seconds * RATE)
        fade = int(FADE * RATE)
        for i in range(n):
            if not on:
                yield 0
                continue
            env = min(1.0, i / fade, (n - 1 - i) / fade)
            yield int(32767 * LEVEL * env * math.sin(2 * math.pi * FREQ * i / RATE))


def main():
    out = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/res/raw/fallback_alarm.wav"
    out.parent.mkdir(parents=True, exist_ok=True)
    data = b"".join(struct.pack("<h", s) for s in samples())
    with wave.open(str(out), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(data)
    print(f"wrote {out} ({out.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
