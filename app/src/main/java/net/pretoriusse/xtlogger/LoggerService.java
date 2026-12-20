package net.pretoriusse.xtlogger;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;

import net.pretoriusse.xtlogger.core.DriveLog;
import net.pretoriusse.xtlogger.core.Elm;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Runs the drive log in the background with the screen off: a foreground service (ongoing notification), a partial
 * wake lock so the phone does not sleep, and the phone's GPS logged on the same clock.
 */
public class LoggerService extends Service {
    public static final String ACTION_START = "start";
    public static final String ACTION_STOP = "stop";
    public static final String EXTRA_MAC = "mac";
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_CAR_KG = "car_kg", EXTRA_PEOPLE = "people", EXTRA_PERSON_KG = "person_kg",
            EXTRA_LUGGAGE_KG = "luggage_kg", EXTRA_TRAILER = "trailer", EXTRA_TRAILER_KG = "trailer_kg";
    private static final String CHANNEL = "logging";
    private static final int NOTE_ID = 1;

    // read by the screen (MainActivity polls these)
    public static volatile boolean running = false;
    public static volatile String state = "Not running.";
    public static volatile DriveLog.Status status = null;
    public static volatile String lastZipName = null;
    public static volatile Uri lastZipUri = null;
    public static volatile DriveLog current = null;
    private static final ArrayDeque<String> LOG = new ArrayDeque<>();

    private volatile boolean stopFlag = false;
    private Thread worker;
    private PowerManager.WakeLock wakeLock;
    private LocationManager locationManager;
    private LocationListener locationListener;
    private long lastNotify = 0;
    private SensorManager sensorManager;
    private SensorEventListener sensorListener;
    private HandlerThread sensorThread;

    public static void log(String msg) {
        String line = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date()) + "  " + msg;
        synchronized (LOG) {
            LOG.addLast(line);
            while (LOG.size() > 60) LOG.removeFirst();
        }
        android.util.Log.i("XTrailLogger", msg);
    }

    public static List<String> logLines() {
        synchronized (LOG) {
            return new ArrayList<>(LOG);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopFlag = true;
            state = "Stopping: reading the end snapshot and saving…";
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action) && worker == null) {
            String mac = intent.getStringExtra(EXTRA_MAC);
            String mode = intent.getStringExtra(EXTRA_MODE);
            startInForeground("Starting…");
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xtlogger:drive");
            wakeLock.acquire(6 * 3600 * 1000L); // 6 h ceiling
            stopFlag = false;
            running = true;
            status = null;
            startGps();
            startSensors();
            final double carKg = intent.getDoubleExtra(EXTRA_CAR_KG, 1550), personKg = intent.getDoubleExtra(EXTRA_PERSON_KG, 80);
            final double luggageKg = intent.getDoubleExtra(EXTRA_LUGGAGE_KG, 0), trailerKg = intent.getDoubleExtra(EXTRA_TRAILER_KG, 680);
            final int people = intent.getIntExtra(EXTRA_PEOPLE, 1);
            final boolean trailer = intent.getBooleanExtra(EXTRA_TRAILER, false);
            worker = new Thread(() -> work(mac, mode == null ? "drive" : mode,
                    d -> d.setLoad(carKg, people, personKg, luggageKg, trailer, trailerKg)), "drive-log");
            worker.start();
        }
        return START_NOT_STICKY;
    }

    private void work(String mac, String mode, java.util.function.Consumer<DriveLog> setup) {
        Elm.Log lg = LoggerService::log;
        try {
            state = "Connecting to the adapter…";
            Elm elm = new Elm(() -> BleTransport.open(this, mac, lg), lg, () -> stopFlag);
            elm.connect();
            File root = new File(getExternalFilesDir(null), "drives");
            if (!root.isDirectory() && !root.mkdirs()) throw new java.io.IOException("cannot create " + root);
            state = "Starting: reading what the car supports…";
            DriveLog dl;
            try (InputStream dids = getAssets().open("dids.txt")) {
                dl = new DriveLog(elm, dids, root, mode, () -> stopFlag, this::onStatus, lg);
            }
            setup.accept(dl);
            current = dl;
            File zip = dl.run();
            elm.close();
            state = "Saving to Downloads…";
            Uri u = copyToDownloads(this, zip);
            lastZipName = zip.getName();
            lastZipUri = u;
            state = "Saved " + zip.getName() + (u != null ? " in Downloads/XTrail." : " (app folder).");
        } catch (Exception e) {
            log("Stopped: " + e);
            state = "Stopped: " + e.getMessage();
            packUnfinished(this);
        } finally {
            current = null;
            stopGps();
            stopSensors();
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
            running = false;
            worker = null;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void onStatus(DriveLog.Status s) {
        status = s;
        String car;
        switch (s.car) {
            case "answering": car = "Logging"; break;
            case "silent": car = "Car not answering (ignition off?), still trying"; break;
            case "link lost": car = "Adapter link lost, reconnecting"; break;
            default: car = s.car;
        }
        state = car;
        long now = System.currentTimeMillis();
        if (now - lastNotify > 5000) {
            lastNotify = now;
            int sec = (int) s.elapsedS;
            String text = String.format(Locale.ROOT, "%s · %d:%02d · %.1f km · %,d values", car, sec / 60, sec % 60,
                    s.distanceKm, s.values);
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.notify(NOTE_ID, buildNotification(text));
        }
    }

    // ------------------------------------------------------------------ notification
    private Notification buildNotification(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Drive logging", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pOpen = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, LoggerService.class).setAction(ACTION_STOP);
        PendingIntent pStop = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("X-Trail drive log")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pOpen)
                .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, "Stop and save", pStop).build())
                .build();
    }

    private void startInForeground(String text) {
        Notification n = buildNotification(text);
        int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
            types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
        startForeground(NOTE_ID, n, types);
    }

    // ------------------------------------------------------------------ GPS
    @SuppressLint("MissingPermission")
    private void startGps() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            log("No location permission: logging without GPS.");
            return;
        }
        locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        locationListener = new LocationListener() {
            @Override
            public void onLocationChanged(Location l) {
                DriveLog d = current;
                if (d == null) return;
                d.gps(l.getLatitude(), l.getLongitude(), l.hasAltitude() ? l.getAltitude() : null,
                        l.hasSpeed() ? l.getSpeed() * 3.6 : null, l.hasBearing() ? (double) l.getBearing() : null,
                        l.hasAccuracy() ? (double) l.getAccuracy() : null);
            }

            @Override
            public void onProviderEnabled(String provider) {
            }

            @Override
            public void onProviderDisabled(String provider) {
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onStatusChanged(String provider, int st, Bundle extras) {
            }
        };
        try {
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, locationListener,
                    Looper.getMainLooper());
        } catch (Exception e) {
            log("GPS not available: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ accelerometer
    /** The phone sits fixed in the car, so its accelerometer measures the car (100 Hz, averaged to 0.1 s). */
    private void startSensors() {
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        Sensor a = sensorManager == null ? null : sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (a == null) {
            log("No accelerometer on this phone.");
            return;
        }
        Sensor g = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY);
        sensorThread = new HandlerThread("sensors");
        sensorThread.start();
        Handler h = new Handler(sensorThread.getLooper());
        sensorListener = new SensorEventListener() {
            @Override
            public void onSensorChanged(SensorEvent e) {
                DriveLog d = current;
                if (d == null) return;
                if (e.sensor.getType() == Sensor.TYPE_ACCELEROMETER) d.accel(e.values[0], e.values[1], e.values[2]);
                else if (e.sensor.getType() == Sensor.TYPE_GRAVITY) d.gravity(e.values[0], e.values[1], e.values[2]);
            }

            @Override
            public void onAccuracyChanged(Sensor sensor, int accuracy) {
            }
        };
        sensorManager.registerListener(sensorListener, a, 10000, h);
        if (g != null) sensorManager.registerListener(sensorListener, g, 100000, h);
        else log("No gravity sensor: only the raw accelerometer is logged.");
    }

    private void stopSensors() {
        try {
            if (sensorManager != null && sensorListener != null) sensorManager.unregisterListener(sensorListener);
        } catch (Exception ignored) {
        }
        if (sensorThread != null) sensorThread.quitSafely();
    }

    private void stopGps() {
        try {
            if (locationManager != null && locationListener != null) locationManager.removeUpdates(locationListener);
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ files
    /** Copies a finished zip to Downloads/XTrail so it can be found and sent from any app. */
    public static Uri copyToDownloads(Context ctx, File zip) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, zip.getName());
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip");
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/XTrail");
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) return null;
            try (OutputStream os = cr.openOutputStream(uri); InputStream is = new FileInputStream(zip)) {
                byte[] b = new byte[65536];
                int n;
                while ((n = is.read(b)) > 0) os.write(b, 0, n);
            }
            log("Copied to Downloads/XTrail/" + zip.getName());
            return uri;
        } catch (Exception e) {
            log("Could not copy to Downloads: " + e.getMessage());
            return null;
        }
    }

    /** Zips and copies any drive folder left without a zip (app killed or phone restarted mid-drive). */
    public static void packUnfinished(Context ctx) {
        File root = new File(ctx.getExternalFilesDir(null), "drives");
        File[] ds = root.listFiles();
        if (ds == null) return;
        for (File d : ds) {
            if (!d.isDirectory() || new File(root, d.getName() + ".zip").exists()) continue;
            if (current != null && current.dir.equals(d)) continue;
            try {
                File z = DriveLog.zip(d);
                Uri u = copyToDownloads(ctx, z);
                lastZipName = z.getName();
                lastZipUri = u;
                log("Packed an unfinished drive log: " + z.getName());
            } catch (Exception e) {
                log("Could not pack " + d.getName() + ": " + e.getMessage());
            }
        }
    }
}
