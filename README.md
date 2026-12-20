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

Before starting, fill in the load: the car's tare (on the licence disc), people in the car, luggage and the trailer.
The app asks you to confirm it. If it changes on the way (trailer on or off, someone gets out), change the numbers
and tap **Load changed**. A passenger can tap **Add note** (fuel stop, long climb) to mark the log at that moment.

Keep the phone fixed in the centre console: its accelerometer is logged as the car's acceleration. Along the
direction of travel it reads a + g·sin(grade), which times the total mass is the force the drivetrain supplies
apart from air and rolling drag, so hills no longer spoil the torque and power estimates.

## Files in the zip
Same as the desktop program, so the same analysis works on both:
`raw.jsonl` (every request and the exact answer), `values.csv` (every decoded value), `drive.csv` (one row per
cycle), `meta.json` (car, adapter, plan, statistics, events, notes, load history), `gps.csv` (position, altitude,
speed) and `accel.csv` (accelerometer in phone axes, 0.1 s means, with Android's gravity estimate).

## Safety
Only read requests are possible (OBD modes 01, 02, 03, 06, 07, 09, 0A and UDS 22). Nothing in the car is changed.
Do not use the phone while driving.

## Build
GitHub Actions builds the APK on every push to `main` and puts it, with the build log, on the `build` branch.
Locally: open in Android Studio, or `gradle assembleRelease` (Gradle 8.11, JDK 17).
The logging logic in `app/src/main/java/net/pretoriusse/xtlogger/core` is plain Java and is tested on a PC against
a simulated car.
