# ehOverlay

A floating, see-through overlay for Android that shows your phone's temperatures while you play.

- **Compact pill**: a ring gauge with the battery temperature, plus CPU temperature when your phone exposes it, and a dot for Android's own thermal status (cool / warm / hot).
- **Tap to expand**: a card with current, max and min values and a line chart of the history, up to the last hour.
- **Drag** the pill or the card anywhere on screen. Its position is remembered.
- Tap the card to shrink it back, or tap **×** to close the overlay. You can also stop it from the notification.

## Install

1. Download the APK (from the `latest` release, or the build artifact of the latest workflow run).
2. Open it on your phone and allow installing from that source when Android asks.
3. Open **ehOverlay**, tap **Allow display over other apps**, switch it on for ehOverlay, and come back.
4. Tap **Start overlay**.

## What it can read

| Reading | Source | Notes |
|---|---|---|
| Battery temperature | `BatteryManager` | Works on every phone. |
| CPU / SoC temperature | `/sys/class/thermal/thermal_zone*` | Hottest CPU-like zone. Many phones block this for normal apps; the CPU value is hidden when nothing is readable. No root needed or used. |
| Thermal status | `PowerManager.getCurrentThermalStatus()` | Android 10+. |

Readings are taken every 2 seconds and kept in memory for one hour while the overlay runs.

## Build

```
./gradlew assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`. Requires Android SDK 35 and JDK 17+.
The **Build APK** GitHub Actions workflow builds it on every push and pull request.
