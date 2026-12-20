package net.pretoriusse.xtlogger;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import net.pretoriusse.xtlogger.core.DriveLog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** One screen: pick the adapter, start a drive log or power run, add notes, stop, share the zip. */
public class MainActivity extends Activity {
    private static final String DEFAULT_MAC = "00:10:CC:4F:36:03";
    private static final int BG = Color.rgb(0x1D, 0x23, 0x2B), PANEL = Color.rgb(0x25, 0x2D, 0x37);
    private static final int TEXT = Color.rgb(0xE8, 0xEC, 0xF0), MUTED = Color.rgb(0x8C, 0x99, 0xA8);
    private static final int TEAL = Color.rgb(0x4F, 0xC1, 0xB0), AMBER = Color.rgb(0xF0, 0xA8, 0x30);

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private EditText mac;
    private Button bDrive, bPower, bStop, bNote, bShare;
    private TextView state, big, details, logView, loadTotal;
    private EditText carKg, people, personKg, luggageKg, trailerKg;
    private CheckBox trailer;
    private Button bLoad;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("xt", MODE_PRIVATE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        col.setPadding(pad, dp(24), pad, pad);
        col.setBackgroundColor(BG);

        col.addView(text("X-Trail drive logger", 26, TEXT, true));
        col.addView(text("T32 1.6 dCi R9M · read-only logging of the engine ECU + phone GPS", 14, MUTED, false));
        space(col, 14);

        col.addView(text("Adapter Bluetooth address", 13, MUTED, false));
        mac = new EditText(this);
        mac.setText(prefs.getString("mac", DEFAULT_MAC));
        mac.setTextColor(TEXT);
        mac.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        mac.setSingleLine(true);
        col.addView(mac);
        col.addView(button("Find adapter", false, v -> scan()));
        space(col, 10);

        // ---- load: what the car weighs on this drive (for working out force and power)
        col.addView(text("Load on this drive", 16, TEXT, true));
        carKg = number(prefs.getString("car_kg", "1550"));
        people = number(prefs.getString("people", "1"));
        personKg = number(prefs.getString("person_kg", "80"));
        luggageKg = number(prefs.getString("luggage_kg", "0"));
        trailerKg = number(prefs.getString("trailer_kg", "680"));
        col.addView(row("Car, empty (tare on the licence disc), kg", carKg));
        col.addView(row("People in the car, driver included", people));
        col.addView(row("Average kg per person", personKg));
        col.addView(row("Luggage, kg", luggageKg));
        trailer = new CheckBox(this);
        trailer.setText("Towing the trailer");
        trailer.setTextColor(TEXT);
        trailer.setChecked(prefs.getBoolean("trailer", false));
        col.addView(trailer);
        col.addView(row("Trailer with its load, kg", trailerKg));
        loadTotal = text("", 15, TEAL, true);
        col.addView(loadTotal);
        bLoad = button("Load changed: apply it now", false, v -> applyLoad());
        col.addView(bLoad);
        TextWatcher w = new TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) {
            }

            public void onTextChanged(CharSequence c, int a, int b, int d) {
            }

            public void afterTextChanged(Editable e) {
                showTotal();
            }
        };
        for (EditText e : new EditText[]{carKg, people, personKg, luggageKg, trailerKg}) e.addTextChangedListener(w);
        trailer.setOnCheckedChangeListener((b, c) -> showTotal());
        showTotal();
        space(col, 10);

        bDrive = button("Start drive log", true, v -> start("drive"));
        bPower = button("Start power run", false, v -> start("power"));
        bStop = button("Stop and save", false, v -> stop());
        bNote = button("Add note (passenger)", false, v -> note());
        col.addView(bDrive);
        col.addView(bPower);
        col.addView(bStop);
        col.addView(bNote);
        space(col, 10);

        state = text("Not running.", 16, TEXT, true);
        col.addView(state);
        big = text("", 30, TEXT, true);
        big.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        col.addView(big);
        details = text("", 14, MUTED, false);
        col.addView(details);
        space(col, 10);

        bShare = button("Share last log", false, v -> share());
        col.addView(bShare);
        col.addView(button("Let it run in the background (battery)", false, v -> batteryExemption()));
        space(col, 8);
        col.addView(text("Before you drive: phone on the car charger and fixed in the centre console so it cannot slide "
                + "or tip (the accelerometer measures the car only if the phone moves with it), Torque app closed (only "
                + "one app can use the adapter), engine running, then Start. Lock the phone and drive; the notification "
                + "shows it is logging. If the load changes on the way (trailer on or off, someone gets out), change the "
                + "numbers above and tap Load changed. Stop from here or from the notification when parked. Logs are "
                + "saved in Downloads/XTrail.", 13, MUTED, false));
        space(col, 12);
        col.addView(text("Activity", 13, MUTED, true));
        logView = text("", 11, MUTED, false);
        logView.setTypeface(Typeface.MONOSPACE);
        col.addView(logView);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.addView(col);
        setContentView(sv);

        askPermissions();
        if (!LoggerService.running) new Thread(() -> LoggerService.packUnfinished(this)).start();
        tick();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ small view helpers
    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(2), 0, dp(2));
        return t;
    }

    private Button button(String s, boolean primary, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(primary ? Color.rgb(0x10, 0x22, 0x1F) : TEXT);
        b.setBackgroundColor(primary ? TEAL : PANEL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.setMargins(0, dp(4), 0, dp(4));
        b.setLayoutParams(lp);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        return b;
    }

    private EditText number(String value) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setTextColor(TEXT);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setMinWidth(dp(90));
        e.setGravity(Gravity.END);
        return e;
    }

    private LinearLayout row(String label, EditText e) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text(label, 14, MUTED, false);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(e, new LinearLayout.LayoutParams(dp(100), ViewGroup.LayoutParams.WRAP_CONTENT));
        return r;
    }

    private static double num(EditText e, double dflt) {
        try {
            return Double.parseDouble(e.getText().toString().trim().replace(',', '.'));
        } catch (NumberFormatException x) {
            return dflt;
        }
    }

    private double total() {
        return num(carKg, 1550) + (int) num(people, 1) * num(personKg, 80) + num(luggageKg, 0)
                + (trailer.isChecked() ? num(trailerKg, 680) : 0);
    }

    private String loadText() {
        int p = (int) num(people, 1);
        return String.format(Locale.ROOT, "%d %s, luggage %.0f kg, %s → %.0f kg in total", p, p == 1 ? "person" : "people",
                num(luggageKg, 0), trailer.isChecked() ? "trailer " + Math.round(num(trailerKg, 680)) + " kg" : "no trailer",
                total());
    }

    private void showTotal() {
        if (loadTotal != null) loadTotal.setText("Total: " + loadText());
    }

    private void saveLoad() {
        prefs.edit().putString("car_kg", carKg.getText().toString()).putString("people", people.getText().toString())
                .putString("person_kg", personKg.getText().toString()).putString("luggage_kg", luggageKg.getText().toString())
                .putString("trailer_kg", trailerKg.getText().toString()).putBoolean("trailer", trailer.isChecked()).apply();
    }

    private void applyLoad() {
        DriveLog d = LoggerService.current;
        if (d == null) return;
        saveLoad();
        d.setLoad(num(carKg, 1550), (int) num(people, 1), num(personKg, 80), num(luggageKg, 0), trailer.isChecked(),
                num(trailerKg, 680));
        Toast.makeText(this, "Load change logged: " + loadText(), Toast.LENGTH_LONG).show();
    }

    private void space(LinearLayout col, int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(h)));
        col.addView(v);
    }

    // ------------------------------------------------------------------ permissions
    private String[] needed() {
        List<String> p = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            p.add(Manifest.permission.BLUETOOTH_SCAN);
            p.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        p.add(Manifest.permission.ACCESS_FINE_LOCATION);
        p.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS);
        return p.toArray(new String[0]);
    }

    private boolean bluetoothAllowed() {
        return Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private void askPermissions() {
        List<String> missing = new ArrayList<>();
        for (String p : needed()) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        if (!missing.isEmpty()) requestPermissions(missing.toArray(new String[0]), 1);
    }

    // ------------------------------------------------------------------ actions
    private void start(String mode) {
        if (LoggerService.running) return;
        if (!bluetoothAllowed()) {
            Toast.makeText(this, "Allow Bluetooth (nearby devices) first.", Toast.LENGTH_LONG).show();
            askPermissions();
            return;
        }
        String m = mac.getText().toString().trim().toUpperCase(Locale.ROOT);
        if (!BluetoothAdapter.checkBluetoothAddress(m)) {
            Toast.makeText(this, "That is not a Bluetooth address (AA:BB:CC:DD:EE:FF).", Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Load for this drive")
                .setMessage(loadText() + "\n\nIs that right? The weight is what turns the accelerometer into force "
                        + "and power, so check the people and the trailer.")
                .setPositiveButton("Start", (dlg, w) -> {
                    prefs.edit().putString("mac", m).apply();
                    saveLoad();
                    Intent i = new Intent(this, LoggerService.class).setAction(LoggerService.ACTION_START)
                            .putExtra(LoggerService.EXTRA_MAC, m).putExtra(LoggerService.EXTRA_MODE, mode)
                            .putExtra(LoggerService.EXTRA_CAR_KG, num(carKg, 1550))
                            .putExtra(LoggerService.EXTRA_PEOPLE, (int) num(people, 1))
                            .putExtra(LoggerService.EXTRA_PERSON_KG, num(personKg, 80))
                            .putExtra(LoggerService.EXTRA_LUGGAGE_KG, num(luggageKg, 0))
                            .putExtra(LoggerService.EXTRA_TRAILER, trailer.isChecked())
                            .putExtra(LoggerService.EXTRA_TRAILER_KG, num(trailerKg, 680));
                    startForegroundService(i);
                    LoggerService.state = "Starting…";
                })
                .setNegativeButton("Change", null).show();
    }

    private void stop() {
        if (!LoggerService.running) return;
        startService(new Intent(this, LoggerService.class).setAction(LoggerService.ACTION_STOP));
    }

    private void note() {
        DriveLog d = LoggerService.current;
        if (d == null) return;
        EditText in = new EditText(this);
        in.setHint("trailer on, fuel stop, long climb …");
        new AlertDialog.Builder(this).setTitle("Add note").setView(in)
                .setPositiveButton("Add", (dlg, w) -> {
                    String t = in.getText().toString().trim();
                    if (!t.isEmpty() && LoggerService.current != null) {
                        LoggerService.current.note(t);
                        Toast.makeText(this, "Noted.", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void share() {
        Uri u = LoggerService.lastZipUri;
        if (u == null) {
            Toast.makeText(this, "No saved log yet in this session. Look in Downloads/XTrail.", Toast.LENGTH_LONG).show();
            return;
        }
        Intent s = new Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, u)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(s, "Send drive log"));
    }

    @SuppressLint("BatteryLife")
    private void batteryExemption() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm.isIgnoringBatteryOptimizations(getPackageName())) {
            Toast.makeText(this, "Already allowed to run in the background.", Toast.LENGTH_LONG).show();
            return;
        }
        startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
    }

    @SuppressLint("MissingPermission")
    private void scan() {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
            askPermissions();
            return;
        }
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null || !ad.isEnabled()) {
            Toast.makeText(this, "Switch Bluetooth on first.", Toast.LENGTH_LONG).show();
            return;
        }
        BluetoothLeScanner sc = ad.getBluetoothLeScanner();
        if (sc == null) return;
        Map<String, String> found = new LinkedHashMap<>();
        ScanCallback cb = new ScanCallback() {
            @Override
            public void onScanResult(int type, ScanResult r) {
                String n = r.getDevice().getName();
                if (n == null && r.getScanRecord() != null) n = r.getScanRecord().getDeviceName();
                found.put(r.getDevice().getAddress(), (n == null ? "No name" : n) + "   " + r.getDevice().getAddress()
                        + "   " + r.getRssi() + " dBm");
            }
        };
        Toast.makeText(this, "Looking for adapters for 8 seconds…", Toast.LENGTH_SHORT).show();
        sc.startScan(cb);
        ui.postDelayed(() -> {
            try {
                sc.stopScan(cb);
            } catch (Exception ignored) {
            }
            if (found.isEmpty()) {
                Toast.makeText(this, "Nothing found. Ignition on? Torque app closed?", Toast.LENGTH_LONG).show();
                return;
            }
            String[] addrs = found.keySet().toArray(new String[0]);
            String[] labels = found.values().toArray(new String[0]);
            new AlertDialog.Builder(this).setTitle("Pick the OBD adapter")
                    .setItems(labels, (d, w) -> mac.setText(addrs[w])).show();
        }, 8000);
    }

    // ------------------------------------------------------------------ live status
    private void tick() {
        boolean run = LoggerService.running;
        bDrive.setEnabled(!run);
        bPower.setEnabled(!run);
        bStop.setEnabled(run);
        bNote.setEnabled(run && LoggerService.current != null);
        bDrive.setAlpha(run ? 0.4f : 1f);
        bPower.setAlpha(run ? 0.4f : 1f);
        bStop.setAlpha(run ? 1f : 0.4f);
        bNote.setAlpha(bNote.isEnabled() ? 1f : 0.4f);
        bLoad.setEnabled(run && LoggerService.current != null);
        bLoad.setAlpha(bLoad.isEnabled() ? 1f : 0.4f);
        mac.setEnabled(!run);
        state.setText(LoggerService.state);
        state.setTextColor(LoggerService.state.startsWith("Logging") || LoggerService.state.startsWith("Saved") ? TEAL
                : LoggerService.state.startsWith("Car not") || LoggerService.state.startsWith("Adapter link") ? AMBER : TEXT);
        DriveLog.Status s = LoggerService.status;
        if (s != null && run) {
            int sec = (int) s.elapsedS;
            big.setText(String.format(Locale.ROOT, "%d:%02d:%02d   %.1f km", sec / 3600, sec / 60 % 60, sec % 60, s.distanceKm));
            Map<String, Double> l = s.latest;
            details.setText(String.format(Locale.ROOT,
                    "%,d values · %.1f requests/s · every-ID round %.0f%%%s · %d reconnects\n"
                            + "rpm %s · %s km/h · boost %s kPa · rail %s bar · coolant %s °C\n"
                            + "load %.0f kg · acceleration %s m/s²\nGPS %s\n%s",
                    s.values, s.rate, s.passPct, s.passes > 0 ? " ×" + s.passes : "", s.reconnects,
                    f(l.get("rpm")), f(l.get("speed_kmh")), f(l.get("map_kpa")), f(l.get("rail_bar")), f(l.get("coolant_C")),
                    s.totalKg, l.containsKey("acc_h") ? String.format(Locale.ROOT, "%.2f", l.get("acc_h")) : "–",
                    l.containsKey("gps_lat") ? String.format(Locale.ROOT, "%.5f, %.5f  alt %s m", l.get("gps_lat"),
                            l.get("gps_lon"), f(l.get("gps_alt_m"))) : "waiting for a fix",
                    s.lastEvent));
        } else if (!run) {
            big.setText(LoggerService.lastZipName == null ? "" : LoggerService.lastZipName);
            details.setText("");
        }
        StringBuilder b = new StringBuilder();
        List<String> lines = LoggerService.logLines();
        for (int i = Math.max(0, lines.size() - 14); i < lines.size(); i++) b.append(lines.get(i)).append('\n');
        logView.setText(b.toString());
        ui.postDelayed(this::tick, 1000);
    }

    private static String f(Double v) {
        if (v == null) return "–";
        return v == Math.rint(v) ? String.valueOf(v.longValue()) : String.format(Locale.ROOT, "%.1f", v);
    }
}
