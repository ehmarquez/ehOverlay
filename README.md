# ehOverlay

A floating, see-through overlay for Android that shows your phone's temperatures while you play.

- **Compact pill**: a ring gauge plus one value per reading you pick (battery, CPU, surface), and a dot for Android's own thermal status (cool / warm / hot). Resize it from 25% to 125% in settings (100% is the original size).
- **Tap to expand**: a card with current, max and min values and a line chart of up to the last hour. Pick up to 3 readings and a 5 / 15 / 30 / 60 minute window.
- **Drag** the pill or the card anywhere on screen. Its position is remembered.
- **Hide without losing data**: long-press the pill, tap **—** on the card, or use the notification or app. The overlay disappears but recording continues (every 2 / 5 / 10 / 30 s while hidden, default 10 s). **×** or Stop ends recording; the last hour is saved and restored the next time you start it. *Clear history* wipes it.

## Battery stats

Open the **Battery** tab in the app to see charging speed and power use in watts and amps.

- **Charging sessions**: each plug-in is recorded (last 50), with its plug type (AC / USB / wireless). Name a session (e.g. "65W USB-C", "car") to tell chargers apart, and use **Export sessions as CSV** for analysis outside the app. Pick one, for example right after unplugging, to see its power curve (watts) over time or by charge %, with a battery, CPU or surface temperature line overlaid, the maximum power and when it happened, the time from 20% to 80%, and the average power in each 10% band.
- **Time ranges** (15m, 1h, 3h, 6h, 24h) show the power trend for a stretch such as a gaming session, with average and peak draw, and energy used in Wh and mAh. Touch the chart to read exact values.
- Recording happens while the recording service is running, including while the overlay is hidden. With **Auto-start recording when charging** on (default), recording starts hidden when you plug in and stops when you unplug, so sessions are captured even if you forget to start it; allow unrestricted battery use when asked so Android lets it start in the background. Recording does not need the display-over-other-apps permission — only the pill does. A minute-by-minute log of the last 24 hours is kept. Sessions include plugged-in hold/full time, short top-ups are kept, sessions cut off by stopping recording are marked partial, and energy totals only count recorded minutes (gaps are shaded on the chart and coverage is shown). Each minute also stores battery, CPU and surface temperatures (average and peak) and Android's thermal status, so a session keeps its full temperature picture, not just the last hour.
- Power is measured at the battery (voltage x current), so it is lower than what the charger supplies and includes what the phone uses at the same time. Dual-cell phones often report only one cell's current. The **Battery cells** setting on the Battery stats screen is Auto by default: it reads the rated capacity (design-capacity file or Android's power profile; you can type your own), estimates the actual capacity from the charge counter, and decides x1 or x2 from the pack voltage (7-9 V means series cells) and from a charging session of at least 10% compared with the rated capacity. Choose x1, x2 or a custom multiplier to override it. The multiplier scales amps and watts everywhere, including past sessions. Diagnostics at the bottom of the screen show the raw readings; the unit (mA or uA) and sign are detected automatically, with a switch to flip the sign if needed.

## Install

1. Download the APK (from the `latest` release, or the build artifact of the latest workflow run).
2. Open it on your phone and allow installing from that source when Android asks.
3. Open **ehOverlay**, tap **Allow display over other apps**, switch it on for ehOverlay, and come back.
4. Tap **Start recording** (or just plug in, with auto-start on).

## What it can read

| Reading | Source | Notes |
|---|---|---|
| Battery temperature | `BatteryManager` | Works on every phone. |
| CPU / SoC temperature | `/sys/class/thermal/thermal_zone*` | Average of the per-core CPU zones (SoC zones as a fallback). Many phones block this for normal apps; it is hidden when nothing is readable. No root needed or used. |
| Surface (skin) temperature | `/sys/class/thermal/thermal_zone*` | Android's skin API is system-only, so this reads a thermal zone. Auto prefers real skin sensors, then shell/back/case/frame sensors, then board sensors (`quiet-therm`, `xo-therm`, which read hot). Pick any sensor in settings to match another app. |
| Thermal status | `PowerManager.getCurrentThermalStatus()` | Android 10+. |

Readings are taken every 2 seconds while the overlay is showing and kept for one hour.

## Build

```
./gradlew assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`. Requires Android SDK 35 and JDK 17+.
The **Build APK** GitHub Actions workflow builds it on every push and pull request.
