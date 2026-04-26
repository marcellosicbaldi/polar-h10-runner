# Polar H10 Runner

An Android app for streaming raw ECG and accelerometer data from a Polar H10 and turning the chest-worn accelerometer signal into simple running dynamics.

The app is built around the official [Polar BLE SDK](https://github.com/polarofficial/polar-ble-sdk). It connects directly to a real Polar H10 over Bluetooth LE, streams live ECG and ACC data, tracks a running session, and creates a compact run report when the session ends.

> Experimental project. This app is not a medical device, diagnostic tool, or lab-grade biomechanics system.

## What It Does

- Connects to a Polar H10 by device ID or nearby auto-connect.
- Requests Android Bluetooth permissions at runtime.
- Streams raw ECG and ACC data through the Polar BLE SDK Kotlin Flow APIs.
- Shows live ECG and accelerometer traces.
- Starts and stops a running session from the phone.
- Computes simple ACC-based running dynamics during the session.
- Builds a post-run report with summary metrics and minute-wise trends.

## Running Dynamics

The first version focuses on metrics that are reasonable to estimate from a chest-worn accelerometer without extra calibration.

| Metric | Resolution | Notes |
| --- | --- | --- |
| Cadence | Live and minute-wise | Estimated from acceleration peak timing, reported in steps per minute. |
| Estimated steps | Session total | Count of detected step-like acceleration peaks. |
| Cadence variability | Live and session summary | Coefficient of variation of step intervals. |
| Dynamic acceleration RMS | Live, minute-wise, and summary | Movement intensity after subtracting a slow gravity estimate. |
| Impact proxy | Minute-wise and summary | Average positive acceleration peak; useful for relative comparison, not force measurement. |

The app intentionally avoids overpromising advanced metrics such as ground-contact time, vertical oscillation, stride length, or running power. Those need stronger assumptions, calibration, additional sensors, or validation data.

## Screens And Flow

1. Wear and wake the Polar H10.
2. Connect the app to the H10.
3. Tap `Start Run Session` before starting.
4. Run as usual.
5. Tap `Stop + Report`.
6. Review the session summary and minute-wise trend chart.

## Tech Stack

- Kotlin
- Android native views
- Gradle wrapper
- Official Polar BLE SDK `7.1.0`
- Kotlin coroutines and Flow collection
- Minimum Android SDK 33

## Project Structure

```text
app/src/main/kotlin/com/example/polarh10streamer/
  MainActivity.kt                 Android UI, Polar SDK connection, streaming lifecycle
  RunningDynamicsAnalyzer.kt      ACC-based run metrics and session report model
  RunTrendChartView.kt            Minute-wise report chart
```

## Requirements

- Android Studio
- Android phone with Bluetooth LE
- Android 13 or newer recommended
- Polar H10 sensor and chest strap
- The H10 should be worn with good electrode contact before connecting

Do not pair the H10 manually from Android Bluetooth settings. Let the app connect through BLE.

## Build

Open the repository in Android Studio and run the `app` configuration, or build from PowerShell:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "C:\Users\marce\AppData\Local\Android\Sdk"
.\gradlew.bat assembleDebug
```

The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Current Status

This is an early working prototype:

- Real Polar H10 BLE connection works.
- Raw ECG and ACC streams work.
- Live sample counters and traces work.
- ACC-based session metrics compile and run in-app.
- Post-run report UI is available after stopping a session.

## Next Steps

- Tune cadence detection against real runs.
- Add CSV export for raw ACC, raw ECG, and computed metrics.
- Save session history locally.
- Add a cleaner dashboard-style UI.
- Add optional GPS distance/pace from the phone.
- Validate metrics against a running watch or foot pod.

## Notes On Accuracy

Cadence should be the first metric to validate. The H10 sits on the chest, so the accelerometer signal is excellent for torso motion but does not see foot strike directly. The dynamic RMS and impact proxy are best interpreted as relative trends across runs with the same sensor placement.

## License

No license has been selected yet.
