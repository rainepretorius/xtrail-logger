# X-Trail drive logger (Android)

Phone version of the drive log from the desktop X-Trail diagnostics tool. It runs in the background with the screen
off, reads everything the engine ECU (Bosch EDC17C84, R9M 1.6 dCi) answers, read-only, over the Bluetooth LE ELM327,
logs the phone's GPS on the same clock, and saves one zip per drive.

## Use
1. Close the Torque app: only one app can use the adapter at a time.
2. Open **X-Trail logger**, allow Bluetooth, location and notifications. Tap **Let it run in the background** once.
3. Phone on the car charger, engine running, tap **Start drive log** (or **Start power run** for full-throttle pulls).
4. Lock the phone and drive. The notification shows it is logging and has a **Stop and save** button.
5. The zip is saved in **Downloads/XTrail** (`drive_YYYYMMDD_HHMMSS.zip`). **Share last log** sends it anywhere.

A passenger can tap **Add note** (trailer on, fuel stop, long climb) to mark the log at that moment.

## Files in the zip
Same as the desktop program, so the same analysis works on both:
`raw.jsonl` (every request and the exact answer), `values.csv` (every decoded value), `drive.csv` (one row per
cycle), `meta.json` (car, adapter, plan, statistics, events, notes) and `gps.csv` (position, altitude, speed).

## Safety
Only read requests are possible (OBD modes 01, 02, 03, 06, 07, 09, 0A and UDS 22). Nothing in the car is changed.
Do not use the phone while driving.

## Build
GitHub Actions builds the APK on every push to `main` and puts it, with the build log, on the `build` branch.
Locally: open in Android Studio, or `gradle assembleRelease` (Gradle 8.11, JDK 17).
The logging logic in `app/src/main/java/net/pretoriusse/xtlogger/core` is plain Java and is tested on a PC against
a simulated car.
