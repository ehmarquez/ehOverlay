# ehOverlay

A floating, see-through overlay for Android that shows your phone's temperatures while you play.

- **Compact pill**: a ring gauge plus one value per reading you pick (battery, CPU, surface), and a dot for Android's own thermal status (cool / warm / hot). Resize it from 25% to 125% in settings (100% is the original size).
- **Tap to expand**: a card with current, max and min values and a line chart of up to the last hour. Pick up to 3 readings and a 5 / 15 / 30 / 60 minute window.
- **Drag** the pill or the card anywhere on screen. Its position is remembered.
- **Hide without losing data**: long-press the pill, tap **—** on the card, or use the notification or app. The overlay disappears but recording continues (every 2 / 5 / 10 / 30 s while hidden, default 10 s). **×** or Stop ends recording; the last hour is saved and restored the next time you start it. *Clear history* wipes it.

## Install

1. Download the APK (from the `latest` release, or the build artifact of the latest workflow run).
2. Open it on your phone and allow installing from that source when Android asks.
3. Open **ehOverlay**, tap **Allow display over other apps**, switch it on for ehOverlay, and come back.
4. Tap **Start overlay**.

## What it can read

| Reading | Source | Notes |
|---|---|---|
| Battery temperature | `BatteryManager` | Works on every phone. |
| CPU / SoC temperature | `/sys/class/thermal/thermal_zone*` | Average of the per-core CPU zones (SoC zones as a fallback). Many phones block this for normal apps; it is hidden when nothing is readable. No root needed or used. |
| Surface (skin) temperature | `/sys/class/thermal/thermal_zone*` | Android's skin API is system-only, so this uses a skin-type zone (`skin-therm`, then `quiet-therm`, `xo-therm`, shell/back sensors) when the phone exposes one. The settings screen lists every readable zone. |
| Thermal status | `PowerManager.getCurrentThermalStatus()` | Android 10+. |

Readings are taken every 2 seconds while the overlay is showing and kept for one hour.

## Build

```
./gradlew assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`. Requires Android SDK 35 and JDK 17+.
The **Build APK** GitHub Actions workflow builds it on every push and pull request.
