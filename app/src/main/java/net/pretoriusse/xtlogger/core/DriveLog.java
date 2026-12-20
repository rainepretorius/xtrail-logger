package net.pretoriusse.xtlogger.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Whole-drive logger for the engine ECU, read-only. A port of xt_drive.py from the desktop program, writing the
 * same files (raw.jsonl, values.csv, drive.csv, meta.json) plus gps.csv from the phone's GPS, all on one clock.
 */
public class DriveLog {
    public static final String VERSION = "drive-log android 2";
    static final String ENGINE = "7E0/7E8";
    static final String ENGINE_RX = "7E8";

    static final int[] PID_LEN = new int[256];

    static {
        Arrays.fill(PID_LEN, -1);
        int[][] t = {{0x00, 4}, {0x01, 4}, {0x02, 2}, {0x03, 2}, {0x04, 1}, {0x05, 1}, {0x06, 1}, {0x07, 1}, {0x08, 1},
                {0x09, 1}, {0x0A, 1}, {0x0B, 1}, {0x0C, 2}, {0x0D, 1}, {0x0E, 1}, {0x0F, 1}, {0x10, 2}, {0x11, 1},
                {0x12, 1}, {0x13, 1}, {0x14, 2}, {0x15, 2}, {0x16, 2}, {0x17, 2}, {0x18, 2}, {0x19, 2}, {0x1A, 2},
                {0x1B, 2}, {0x1C, 1}, {0x1D, 1}, {0x1E, 1}, {0x1F, 2}, {0x20, 4}, {0x21, 2}, {0x22, 2}, {0x23, 2},
                {0x24, 4}, {0x25, 4}, {0x26, 4}, {0x27, 4}, {0x28, 4}, {0x29, 4}, {0x2A, 4}, {0x2B, 4}, {0x2C, 1},
                {0x2D, 1}, {0x2E, 1}, {0x2F, 1}, {0x30, 1}, {0x31, 2}, {0x32, 2}, {0x33, 1}, {0x34, 4}, {0x35, 4},
                {0x36, 4}, {0x37, 4}, {0x38, 4}, {0x39, 4}, {0x3A, 4}, {0x3B, 4}, {0x3C, 2}, {0x3D, 2}, {0x3E, 2},
                {0x3F, 2}, {0x40, 4}, {0x41, 4}, {0x42, 2}, {0x43, 2}, {0x44, 2}, {0x45, 1}, {0x46, 1}, {0x47, 1},
                {0x48, 1}, {0x49, 1}, {0x4A, 1}, {0x4B, 1}, {0x4C, 1}, {0x4D, 2}, {0x4E, 2}, {0x4F, 4}, {0x50, 4},
                {0x51, 1}, {0x52, 1}, {0x53, 2}, {0x54, 2}, {0x55, 2}, {0x56, 2}, {0x57, 2}, {0x58, 2}, {0x59, 2},
                {0x5A, 1}, {0x5B, 1}, {0x5C, 1}, {0x5D, 2}, {0x5E, 2}, {0x5F, 1}};
        for (int[] x : t) PID_LEN[x[0]] = x[1];
    }

    static final int[] FAST_PIDS = {0x0C, 0x0D, 0x0B, 0x10, 0x23};
    static final String[] FAST_DIDS = {"FD96", "2069", "FDE6"};
    static final int[] KEY_PIDS = {0x49, 0x04, 0x05, 0x0F, 0x2C, 0x42, 0x33, 0x46, 0x3E, 0x4A, 0x24};
    static final String[] KEY_DIDS = {"FDF0"};
    static final String[] IDENT_DIDS = {"F197", "F18A", "F187", "F188", "F191", "F18C", "F195", "F180"};
    static final Map<String, String> KNOWN_DIDS = new LinkedHashMap<>();

    static {
        KNOWN_DIDS.put("FDE6", "rail pressure target, 0.1 bar (tracks PID 23 x10)");
        KNOWN_DIDS.put("FDF0", "signed 16-bit, centred on 0 (a pressure deviation in hPa?)");
    }

    /** Standard PID name, unit and decoder, matching the desktop program's column names. */
    static String pidKey(int pid) {
        switch (pid) {
            case 0x04: return "load_pct";
            case 0x05: return "coolant_C";
            case 0x0B: return "map_kpa";
            case 0x0C: return "rpm";
            case 0x0D: return "speed_kmh";
            case 0x0F: return "iat_C";
            case 0x10: return "maf_gps";
            case 0x11: return "throttle_pct";
            case 0x1F: return "runtime_s";
            case 0x21: return "dist_mil_km";
            case 0x23: return "rail_bar";
            case 0x24: return "lambda";
            case 0x2C: return "egr_cmd_pct";
            case 0x2D: return "egr_err_pct";
            case 0x30: return "warmups_since_clear";
            case 0x31: return "km_since_clear";
            case 0x33: return "baro_kpa";
            case 0x3C: return "egt1_C";
            case 0x3E: return "egt2_C";
            case 0x42: return "ecu_volts";
            case 0x45: return "rel_throttle_pct";
            case 0x46: return "ambient_C";
            case 0x49: return "pedal_pct";
            case 0x4A: return "pedal_e_pct";
            case 0x4C: return "cmd_throttle_pct";
            default: return null;
        }
    }

    static String pidUnit(int pid) {
        String k = pidKey(pid);
        if (k == null) return "hex";
        if (k.endsWith("_pct")) return "%";
        if (k.endsWith("_C")) return "°C";
        switch (k) {
            case "map_kpa": case "baro_kpa": return "kPa";
            case "rpm": return "rpm";
            case "speed_kmh": return "km/h";
            case "maf_gps": return "g/s";
            case "rail_bar": return "bar";
            case "runtime_s": return "s";
            case "dist_mil_km": case "km_since_clear": return "km";
            case "ecu_volts": return "V";
            default: return "";
        }
    }

    static double r(double v, int places) {
        double f = Math.pow(10, places);
        return Math.round(v * f) / f;
    }

    static Double decodePid(int pid, byte[] d) {
        if (d.length < 1) return null;
        int a = d[0] & 0xFF;
        int u16 = d.length >= 2 ? (a << 8) | (d[1] & 0xFF) : -1;
        double pct = r(a * 100.0 / 255, 1);
        switch (pid) {
            case 0x04: case 0x11: case 0x2C: case 0x45: case 0x49: case 0x4A: case 0x4C: return pct;
            case 0x05: case 0x0F: case 0x46: return (double) (a - 40);
            case 0x0B: return (double) (a * 10); // this ECU: 1 count = 10 kPa (PID 4F)
            case 0x0D: case 0x30: case 0x33: return (double) a;
            case 0x0C: return u16 < 0 ? null : u16 / 4.0;
            case 0x10: return u16 < 0 ? null : u16 / 100.0;
            case 0x1F: case 0x21: case 0x31: return u16 < 0 ? null : (double) u16;
            case 0x23: return u16 < 0 ? null : u16 / 10.0;
            case 0x24: return u16 < 0 ? null : r(u16 / 32768.0, 3);
            case 0x2D: return r(a * 100.0 / 128 - 100, 1);
            case 0x3C: case 0x3E: return u16 < 0 ? null : r(u16 / 10.0 - 40, 1);
            case 0x42: return u16 < 0 ? null : r(u16 / 1000.0, 2);
            default: return null;
        }
    }

    // ------------------------------------------------------------------ status, shown by the app
    public static final class Status {
        public double elapsedS, distanceKm, rate, passPct, totalKg;
        public long requests, values, unanswered;
        public int cycles, reconnects, passes;
        public String car = "starting", folder = "", lastEvent = "";
        public Map<String, Double> latest = new HashMap<>();
    }

    public interface Listener {
        void status(Status s);
    }

    // ------------------------------------------------------------------ state
    private final Elm elm;
    private final java.util.function.BooleanSupplier stop;
    private final Listener listener;
    private final Elm.Log log;
    public final String mode;
    public final String name;
    public final File root;
    public final File dir;
    private final long t0 = System.nanoTime();
    private final String started;
    private long nReq, nVal, nBad, nHang;
    private int cycles, passes, slowPos, slowN;
    private double distKm;
    private String car = "starting";
    private final Map<String, Double> latest = new HashMap<>();
    private final List<Map<String, Object>> events = new ArrayList<>();
    private final ArrayDeque<Long> rate = new ArrayDeque<>();
    private boolean expectOk, expectMulti, lastHang, lastPending;
    private int pidBatch = 1, didBatch = 1;
    private final int[] hangs = new int[2]; // 0 pid, 1 did
    private final Map<String, Integer> didLen = new TreeMap<>();
    private final Set<String> changing = new LinkedHashSet<>();
    private final Map<String, String> didNote = new HashMap<>();
    private final Set<Integer> sup = new java.util.TreeSet<>();
    private final Map<String, Map<String, Object>> snap = new LinkedHashMap<>();
    private final Map<String, String> ident = new LinkedHashMap<>();
    private Map<String, Object> planInfo = new LinkedHashMap<>();
    private List<String> wideCols = new ArrayList<>();
    private final ConcurrentLinkedQueue<String> notes = new ConcurrentLinkedQueue<>();
    private Writer raw, vals, wide, gps;
    private volatile Map<String, Double> gpsLast = null;
    private int gpsFixes;
    // load (car + people + luggage + trailer), set before the drive and whenever it changes
    private final ConcurrentLinkedQueue<Map<String, Object>> loads = new ConcurrentLinkedQueue<>();
    private final List<Map<String, Object>> loadHistory = new ArrayList<>();
    private double totalKg = 0;
    // phone accelerometer, averaged into 0.1 s bins, plus the gravity direction (to find "down" and "forward" later)
    private Writer acc;
    private double sx, sy, sz, binStart = -1;
    private int sn;
    private long accRows;
    private double gx = Double.NaN, gy = Double.NaN, gz = Double.NaN;
    private volatile Double accH = null;

    /** A batch: OBD PIDs or data IDs read in one request. */
    static final class Batch {
        final boolean pid;
        final int[] pids;
        final String[] dids;

        Batch(int[] pids) {
            pid = true;
            this.pids = pids;
            dids = null;
        }

        Batch(String[] dids) {
            pid = false;
            pids = null;
            this.dids = dids;
        }

        int size() {
            return pid ? pids.length : dids.length;
        }
    }

    /**
     * @param dids  the bundled data-ID list (assets/dids.txt): "DID length changing note"
     * @param root  folder that receives drive_YYYYMMDD_HHMMSS/ and its zip
     * @param mode  "drive" (everything) or "power" (only the values for a full-throttle pull, faster)
     */
    public DriveLog(Elm elm, InputStream dids, File root, String mode, java.util.function.BooleanSupplier stop,
                    Listener listener, Elm.Log log) throws IOException {
        this.elm = elm;
        this.stop = stop;
        this.listener = listener;
        this.log = log;
        this.mode = mode;
        this.root = root;
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date());
        this.name = ("power".equals(mode) ? "power_" : "drive_") + stamp;
        this.dir = new File(root, name);
        this.started = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).format(new Date());
        snap.put("start", new LinkedHashMap<>());
        snap.put("end", new LinkedHashMap<>());
        if (dids != null) {
            BufferedReader br = new BufferedReader(new InputStreamReader(dids, StandardCharsets.UTF_8));
            String ln;
            while ((ln = br.readLine()) != null) {
                ln = ln.trim();
                if (ln.isEmpty() || ln.startsWith("#")) continue;
                String[] p = ln.split("\\s+", 4);
                if (p.length < 3) continue;
                didLen.put(p[0], Integer.parseInt(p[1]));
                if ("1".equals(p[2])) changing.add(p[0]);
                if (p.length == 4) didNote.put(p[0], p[3]);
            }
        }
    }

    // ------------------------------------------------------------------ helpers
    public double now() {
        return (System.nanoTime() - t0) / 1e9;
    }

    /** From any thread: note typed by the passenger (trailer on, fuel stop ...). */
    public void note(String text) {
        notes.add(text);
    }

    /**
     * Car load. Called before the drive starts and whenever it changes (trailer hitched, passenger out).
     * Logged as an event and in meta.json "load_history", on the same clock.
     */
    public void setLoad(double carKg, int people, double personKg, double luggageKg, boolean trailer, double trailerKg) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("car_kg", carKg);
        m.put("people", people);
        m.put("person_kg", personKg);
        m.put("luggage_kg", luggageKg);
        m.put("trailer", trailer);
        m.put("trailer_kg", trailer ? trailerKg : 0);
        m.put("total_kg", carKg + people * personKg + luggageKg + (trailer ? trailerKg : 0));
        loads.add(m);
    }

    private void drainLoads() {
        Map<String, Object> m;
        while ((m = loads.poll()) != null) {
            m.put("t", r(now(), 3));
            synchronized (this) {
                loadHistory.add(m);
            }
            totalKg = ((Number) m.get("total_kg")).doubleValue();
            event(String.format(Locale.ROOT, "load: car %s kg + %s people x %s kg + luggage %s kg%s = %s kg",
                    Json.num((Double) m.get("car_kg")), m.get("people"), Json.num((Double) m.get("person_kg")),
                    Json.num((Double) m.get("luggage_kg")),
                    Boolean.TRUE.equals(m.get("trailer")) ? " + trailer " + Json.num(((Number) m.get("trailer_kg")).doubleValue()) + " kg" : ", no trailer",
                    Json.num(totalKg)));
        }
    }

    /** From the sensor thread: one accelerometer reading in m/s2, phone axes (includes gravity). */
    public synchronized void accel(double ax, double ay, double az) {
        double t = now();
        if (binStart < 0) binStart = t;
        sx += ax;
        sy += ay;
        sz += az;
        sn++;
        if (t - binStart < 0.1) return;
        double mx = sx / sn, my = sy / sn, mz = sz / sn;
        if (!Double.isNaN(gx)) { // horizontal part of the car's acceleration, for the screen
            double g = Math.sqrt(gx * gx + gy * gy + gz * gz);
            if (g > 1) {
                double lx = mx - gx, ly = my - gy, lz = mz - gz;
                double up = (lx * gx + ly * gy + lz * gz) / g;
                double hx = lx - up * gx / g, hy = ly - up * gy / g, hz = lz - up * gz / g;
                accH = Math.sqrt(hx * hx + hy * hy + hz * hz);
            }
        }
        if (acc != null) {
            try {
                acc.write(Json.num(r((binStart + t) / 2, 3)) + "," + Json.num(r(mx, 4)) + "," + Json.num(r(my, 4)) + ","
                        + Json.num(r(mz, 4)) + "," + (Double.isNaN(gx) ? ",," : Json.num(r(gx, 4)) + "," + Json.num(r(gy, 4))
                        + "," + Json.num(r(gz, 4))) + "," + sn + "\n");
                accRows++;
            } catch (IOException ignored) {
            }
        }
        sx = sy = sz = 0;
        sn = 0;
        binStart = t;
    }

    /** From the sensor thread: Android's gravity estimate in phone axes (points up, about 9.81 m/s2). */
    public synchronized void gravity(double x, double y, double z) {
        gx = x;
        gy = y;
        gz = z;
    }

    /** From the GPS thread: one position fix. Written to gps.csv on the logger's clock. */
    public synchronized void gps(double lat, double lon, Double altM, Double speedKmh, Double bearing, Double accM) {
        Map<String, Double> g = new HashMap<>();
        g.put("gps_lat", lat);
        g.put("gps_lon", lon);
        if (altM != null) g.put("gps_alt_m", altM);
        if (speedKmh != null) g.put("gps_speed_kmh", speedKmh);
        gpsLast = g;
        gpsFixes++;
        if (gps == null) return;
        try {
            gps.write(Json.num(r(now(), 3)) + "," + lat + "," + lon + "," + (altM == null ? "" : Json.num(r(altM, 1))) + ","
                    + (speedKmh == null ? "" : Json.num(r(speedKmh, 2))) + "," + (bearing == null ? "" : Json.num(r(bearing, 1)))
                    + "," + (accM == null ? "" : Json.num(r(accM, 1))) + "\n");
        } catch (IOException ignored) {
        }
    }

    private synchronized void event(String text) {
        double t = r(now(), 3);
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("t", t);
        e.put("event", text);
        events.add(e);
        if (raw != null) {
            try {
                raw.write(Json.of(e) + "\n");
            } catch (IOException ignored) {
            }
        }
        log.log("  drive log: " + text);
    }

    private static byte[] hexBytes(String h) {
        h = h.replace(" ", "");
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    private static boolean pending(byte[] p) {
        return p.length >= 3 && (p[0] & 0xFF) == 0x7F && (p[2] & 0xFF) == 0x78;
    }

    /** One request to the engine ECU; everything goes into raw.jsonl. Returns the answer payload or empty. */
    private byte[] ask(byte[] req, String phase, Integer size, long timeoutMs) throws IOException {
        double t = now();
        boolean early = size != null && ((size <= 7 && expectOk) || (size > 7 && expectMulti));
        Elm.Answer a = elm.request(ENGINE, req, timeoutMs, early ? 1 : 0);
        List<byte[]> mine = new ArrayList<>();
        for (Elm.Msg m : a.msgs) if (ENGINE_RX.equals(m.cid)) mine.add(m.data);
        byte[] p = new byte[0];
        boolean anyPending = false;
        for (byte[] m : mine) {
            if (pending(m)) anyPending = true;
            else p = m;
        }
        lastPending = p.length == 0 && anyPending;
        lastHang = a.text.trim().isEmpty();
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("t", r(t, 3));
        rec.put("req", Elm.hex(req));
        rec.put("ms", Math.round((now() - t) * 1000));
        if (p.length > 0) rec.put("ans", Elm.hex(p));
        else {
            String txt = a.text.replace("\n", " | ");
            rec.put("text", txt.isEmpty() ? "nothing" : txt.substring(0, Math.min(160, txt.length())));
        }
        if (!"loop".equals(phase)) rec.put("phase", phase);
        synchronized (this) {
            raw.write(Json.of(rec) + "\n");
        }
        nReq++;
        long nowMs = System.currentTimeMillis();
        rate.addLast(nowMs);
        while (!rate.isEmpty() && nowMs - rate.peekFirst() > 10000) rate.removeFirst();
        if (p.length == 0 || (p[0] & 0xFF) == 0x7F) nBad++;
        if (lastHang) {
            // the adapter sent nothing back at all, not even NO DATA: a harmless command gets it back in step
            nHang++;
            elm.at("ATI", 3000);
        }
        return p;
    }

    private byte[] ask(byte[] req, String phase, Integer size) throws IOException {
        return ask(req, phase, size, 2000);
    }

    private void put(String name, Object value, String unit, Map<String, Object> row) throws IOException {
        String v = value instanceof Double ? Json.num((Double) value) : value instanceof Number
                ? Json.num(((Number) value).doubleValue()) : String.valueOf(value);
        vals.write(Json.num(r(now(), 3)) + "," + name + "," + v + "," + unit + "\n");
        nVal++;
        row.put(name, value);
        if (value instanceof Number) latest.put(name, ((Number) value).doubleValue());
    }

    // ------------------------------------------------------------------ mode 01
    static Map<Integer, byte[]> splitPids(byte[] p) {
        Map<Integer, byte[]> out = new LinkedHashMap<>();
        if (p.length == 0 || (p[0] & 0xFF) != 0x41) return out;
        int i = 1;
        while (i < p.length) {
            int pid = p[i] & 0xFF;
            int n = PID_LEN[pid];
            if (n < 0 || i + 1 + n > p.length) break;
            out.put(pid, Arrays.copyOfRange(p, i + 1, i + 1 + n));
            i += 1 + n;
        }
        return out;
    }

    private void storePid(int pid, byte[] data, Map<String, Object> row) throws IOException {
        Double v = decodePid(pid, data);
        String key = pidKey(pid);
        if (v != null && key != null) put(key, v, pidUnit(pid), row);
        else put(String.format("pid_%02X", pid), Elm.hex(data), "hex", row);
    }

    private Map<Integer, byte[]> readPids(int[] pids, Map<String, Object> row, String phase, long timeoutMs) throws IOException {
        byte[] req = new byte[pids.length + 1];
        req[0] = 0x01;
        int size = 1;
        for (int i = 0; i < pids.length; i++) {
            req[i + 1] = (byte) pids[i];
            size += 1 + (PID_LEN[pids[i]] < 0 ? 4 : PID_LEN[pids[i]]);
        }
        Map<Integer, byte[]> got = splitPids(ask(req, phase, size, timeoutMs));
        for (Map.Entry<Integer, byte[]> e : got.entrySet()) storePid(e.getKey(), e.getValue(), row);
        return got;
    }

    // ------------------------------------------------------------------ UDS 22
    Map<String, byte[]> splitDids(byte[] p, String[] asked) {
        Map<String, byte[]> out = new LinkedHashMap<>();
        if (p.length == 0 || (p[0] & 0xFF) != 0x62) return out;
        if (asked.length == 1) { // one ID: the whole answer, whatever its length
            byte[] id = hexBytes(asked[0]);
            if (p.length >= 3 && p[1] == id[0] && p[2] == id[1]) out.put(asked[0], Arrays.copyOfRange(p, 3, p.length));
            return out;
        }
        int i = 1;
        while (i + 2 <= p.length) {
            String did = String.format("%02X%02X", p[i] & 0xFF, p[i + 1] & 0xFF);
            Integer n = didLen.get(did);
            if (n == null || i + 2 + n > p.length) break;
            out.put(did, Arrays.copyOfRange(p, i + 2, i + 2 + n));
            i += 2 + n;
        }
        return out;
    }

    private void storeDid(String did, byte[] data, Map<String, Object> row) throws IOException {
        String name = "7E0_" + did;
        if (data.length <= 4) {
            long v = 0;
            for (byte b : data) v = (v << 8) | (b & 0xFF);
            put(name, v, "raw", row);
        } else put(name, Elm.hex(data), "hex", row);
    }

    private Map<String, byte[]> readDids(String[] dids, Map<String, Object> row, String phase) throws IOException {
        byte[] req = new byte[1 + 2 * dids.length];
        req[0] = 0x22;
        Integer size = 1;
        for (int i = 0; i < dids.length; i++) {
            byte[] id = hexBytes(dids[i]);
            req[1 + 2 * i] = id[0];
            req[2 + 2 * i] = id[1];
            Integer n = didLen.get(dids[i]);
            size = (size == null || n == null) ? null : size + 2 + n;
        }
        Map<String, byte[]> got = splitDids(ask(req, phase, size), dids);
        for (Map.Entry<String, byte[]> e : got.entrySet()) storeDid(e.getKey(), e.getValue(), row);
        return got;
    }

    private int readBatch(Batch b, Map<String, Object> row) throws IOException {
        int n = b.pid ? readPids(b.pids, row, "loop", 2000).size() : readDids(b.dids, row, "loop").size();
        if (b.size() > 1 && lastHang) hangs[b.pid ? 0 : 1]++;
        return n;
    }

    // ------------------------------------------------------------------ setup
    private void supportedPids() throws IOException {
        int base = 0;
        while (base <= 0xE0) {
            byte[] p = ask(new byte[]{0x01, (byte) base}, "setup", 6);
            if (p.length < 6 || (p[0] & 0xFF) != 0x41 || (p[1] & 0xFF) != base) break;
            long mask = ((long) (p[2] & 0xFF) << 24) | ((p[3] & 0xFF) << 16) | ((p[4] & 0xFF) << 8) | (p[5] & 0xFF);
            for (int i = 0; i < 32; i++) if ((mask & (1L << (31 - i))) != 0) sup.add(base + i + 1);
            if (!sup.contains(base + 0x20)) break;
            base += 0x20;
        }
    }

    private void capabilities() throws IOException {
        expectOk = true;
        byte[] p = ask(new byte[]{0x01, 0x00}, "setup", 6);
        expectOk = p.length >= 2 && (p[0] & 0xFF) == 0x41 && p[1] == 0;
        if (!expectOk) ask(new byte[]{0x01, 0x00}, "setup", null);
        List<Integer> fast = new ArrayList<>();
        for (int x : FAST_PIDS) if (sup.contains(x)) fast.add(x);
        if (fast.isEmpty()) fast = Arrays.asList(0x0C, 0x0D);
        for (int n : new int[]{6, 4, 3, 2}) {
            if (n > fast.size()) continue;
            int[] pids = new int[n];
            for (int i = 0; i < n; i++) pids[i] = fast.get(i);
            if (readPids(pids, new HashMap<>(), "setup", 1500).size() == n) {
                pidBatch = n;
                break;
            }
        }
        int size = 1;
        int[] pids = new int[pidBatch];
        for (int i = 0; i < pidBatch; i++) {
            pids[i] = fast.get(i);
            size += 1 + PID_LEN[pids[i]];
        }
        if (pidBatch > 1 && expectOk && size > 7) {
            expectMulti = true; // does early return also work for answers that span several CAN frames?
            byte[] req = new byte[pidBatch + 1];
            req[0] = 0x01;
            for (int i = 0; i < pidBatch; i++) req[i + 1] = (byte) pids[i];
            expectMulti = splitPids(ask(req, "setup", size, 1500)).size() == pidBatch;
            if (!expectMulti) ask(new byte[]{0x01, 0x00}, "setup", null);
        }
        List<String> small = new ArrayList<>();
        List<String> cands = new ArrayList<>(Arrays.asList(FAST_DIDS));
        cands.addAll(changing);
        for (String d : cands) if (didLen.containsKey(d) && didLen.get(d) <= 4 && small.size() < 3) small.add(d);
        for (int n : new int[]{3, 2}) {
            if (n > small.size()) continue;
            didBatch = n;
            if (readDids(small.subList(0, n).toArray(new String[0]), new HashMap<>(), "setup").size() == n) break;
            didBatch = 1;
        }
        event("adapter returns early: " + expectOk + " (multi-frame: " + expectMulti + "); values per request: OBD "
                + pidBatch + ", data IDs " + didBatch);
    }

    private byte[] sask(String reqHex, String phase) throws IOException {
        byte[] req = hexBytes(reqHex);
        byte[] p = ask(req, phase, null, 5000);
        for (int i = 0; i < 3 && p.length == 0 && lastPending; i++) {
            sleep(1500); // the ECU is still working on it: ask again
            p = ask(req, phase, null, 5000);
        }
        return p;
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Status, fault codes, monitor results and vehicle information, at the start and the end. */
    private void snapshot(String phase) throws IOException {
        elm.setTarget(ENGINE);
        elm.setTimeout("64"); // the calibration checksum (09 06) makes the ECU answer 'busy, wait' first
        try {
            Map<String, Object> out = snap.get(phase);
            for (String r : new String[]{"0101", "03", "07", "0A", "0900"}) out.put(r, Elm.hex(sask(r, phase)));
            byte[] p = hexBytes((String) out.get("0900"));
            if (p.length >= 6 && (p[0] & 0xFF) == 0x49 && p[1] == 0) {
                long m = ((long) (p[2] & 0xFF) << 24) | ((p[3] & 0xFF) << 16) | ((p[4] & 0xFF) << 8) | (p[5] & 0xFF);
                for (int i = 0; i < 32; i++)
                    if ((m & (1L << (31 - i))) != 0) {
                        String r = String.format("09%02X", i + 1);
                        out.put(r, Elm.hex(sask(r, phase)));
                    }
            }
            List<Integer> mids = new ArrayList<>();
            for (int base = 0; base <= 0xE0; base += 0x20) {
                String r = String.format("06%02X", base);
                byte[] q = sask(r, phase);
                out.put(r, Elm.hex(q));
                if (q.length >= 6 && (q[0] & 0xFF) == 0x46 && (q[1] & 0xFF) == base) {
                    long m = ((long) (q[2] & 0xFF) << 24) | ((q[3] & 0xFF) << 16) | ((q[4] & 0xFF) << 8) | (q[5] & 0xFF);
                    for (int i = 0; i < 32; i++)
                        if ((m & (1L << (31 - i))) != 0 && (base + i + 1) % 0x20 != 0) mids.add(base + i + 1);
                }
            }
            for (int m : mids) {
                String r = String.format("06%02X", m);
                out.put(r, Elm.hex(sask(r, phase)));
            }
            byte[] st = hexBytes((String) out.get("0101"));
            if (st.length >= 3 && (st[0] & 0xFF) == 0x41 && (st[2] & 0x7F) != 0) { // codes stored: freeze frame too
                byte[] f = sask("020000", phase);
                out.put("020000", Elm.hex(f));
                if (f.length >= 7 && (f[0] & 0xFF) == 0x42) {
                    long m = ((long) (f[3] & 0xFF) << 24) | ((f[4] & 0xFF) << 16) | ((f[5] & 0xFF) << 8) | (f[6] & 0xFF);
                    for (int i = 0; i < 32; i++)
                        if ((m & (1L << (31 - i))) != 0) {
                            String r = String.format("02%02X00", i + 1);
                            out.put(r, Elm.hex(sask(r, phase)));
                        }
                }
            }
            if ("start".equals(phase)) {
                for (String d : IDENT_DIDS) {
                    if (!didLen.isEmpty() && !didLen.containsKey(d)) continue;
                    byte[] q = sask("22" + d, phase);
                    if (q.length > 3 && (q[0] & 0xFF) == 0x62) ident.put(d, ascii(Arrays.copyOfRange(q, 3, q.length)));
                }
            }
            out.put("battery_V", elm.voltage());
        } finally {
            elm.setTimeout("19");
        }
    }

    static String ascii(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) {
            int c = x & 0xFF;
            s.append(c >= 32 && c < 127 ? (char) c : ' ');
        }
        String t = s.toString().trim().replaceAll("\\s+", " ");
        return t.isEmpty() ? Elm.hex(b) : t;
    }

    // ------------------------------------------------------------------ plan
    private List<Batch> pidBatches(List<Integer> ps) {
        List<Batch> out = new ArrayList<>();
        for (int i = 0; i < ps.size(); i += pidBatch) {
            List<Integer> sub = ps.subList(i, Math.min(ps.size(), i + pidBatch));
            int[] a = new int[sub.size()];
            for (int j = 0; j < a.length; j++) a[j] = sub.get(j);
            out.add(new Batch(a));
        }
        return out;
    }

    private List<Batch> didBatches(List<String> ds) {
        List<Batch> out = new ArrayList<>();
        List<String> cur = new ArrayList<>();
        int size = 0;
        for (String d : ds) {
            int n = didLen.getOrDefault(d, 99);
            if (didBatch <= 1 || n > 20) {
                out.add(new Batch(new String[]{d}));
                continue;
            }
            if (!cur.isEmpty() && (cur.size() >= didBatch || size + n + 2 > 40)) {
                out.add(new Batch(cur.toArray(new String[0])));
                cur = new ArrayList<>();
                size = 0;
            }
            cur.add(d);
            size += n + 2;
        }
        if (!cur.isEmpty()) out.add(new Batch(cur.toArray(new String[0])));
        return out;
    }

    private static List<Batch> mix(List<Batch> a, List<Batch> b) {
        List<Batch> out = new ArrayList<>();
        int i = 0, j = 0;
        while (i < a.size() || j < b.size()) {
            if (i < a.size()) out.add(a.get(i++));
            if (j < b.size()) out.add(b.get(j++));
        }
        return out;
    }

    private List<List<Batch>> makePlan() {
        boolean power = "power".equals(mode);
        List<Integer> fastP = new ArrayList<>(), keyP = new ArrayList<>(), medP = new ArrayList<>();
        List<String> fastD = new ArrayList<>(), keyD = new ArrayList<>(), medD = new ArrayList<>(), slowD = new ArrayList<>();
        for (int p : FAST_PIDS) if (sup.contains(p)) fastP.add(p);
        for (String d : FAST_DIDS) if (didLen.getOrDefault(d, 99) <= 4) fastD.add(d);
        if (power) {
            for (int p : new int[]{0x49, 0x4A}) if (sup.contains(p)) keyP.add(p);
            if (didLen.containsKey("FDF0")) keyD.add("FDF0");
        } else {
            for (int p : KEY_PIDS) if (sup.contains(p) && !fastP.contains(p)) keyP.add(p);
            List<String> manual = new ArrayList<>();
            for (Map.Entry<String, String> e : didNote.entrySet()) if (e.getValue().startsWith("manual")) manual.add(e.getKey());
            java.util.Collections.sort(manual);
            Set<String> kd = new LinkedHashSet<>(Arrays.asList(KEY_DIDS));
            kd.addAll(manual);
            for (String d : kd) if (didLen.containsKey(d) && !fastD.contains(d)) keyD.add(d);
            for (int p : sup)
                if (!fastP.contains(p) && !keyP.contains(p) && p % 0x20 != 0 && p != 0x01 && p < 256 && PID_LEN[p] > 0) medP.add(p);
            for (String d : new java.util.TreeSet<>(changing))
                if (didLen.containsKey(d) && !fastD.contains(d) && !keyD.contains(d) && !d.startsWith("F4")) medD.add(d);
            for (String d : didLen.keySet()) if (!fastD.contains(d) && !keyD.contains(d) && !medD.contains(d)) slowD.add(d);
        }
        if (didLen.isEmpty()) event("no data-ID list: logging standard OBD values only");
        List<Batch> fast = new ArrayList<>(pidBatches(fastP));
        fast.addAll(didBatches(fastD));
        List<Batch> key = mix(pidBatches(keyP), didBatches(keyD));
        List<Batch> med = mix(pidBatches(medP), didBatches(medD));
        List<Batch> slow = didBatches(slowD);
        slowN = slow.size();
        List<String> cols = new ArrayList<>();
        cols.add("t_s");
        for (List<Integer> l : Arrays.asList(fastP, keyP, medP))
            for (int p : l) if (pidKey(p) != null) cols.add(pidKey(p));
        for (List<String> l : Arrays.asList(fastD, keyD, medD))
            for (String d : l) if (didLen.getOrDefault(d, 99) <= 4) cols.add("7E0_" + d);
        wideCols = cols;
        planInfo = new LinkedHashMap<>();
        planInfo.put("mode", mode);
        planInfo.put("fast_pids", hexList(fastP));
        planInfo.put("fast_dids", fastD);
        planInfo.put("key_pids", hexList(keyP));
        planInfo.put("key_dids", keyD);
        planInfo.put("medium_pids", hexList(medP));
        planInfo.put("medium_dids", medD);
        planInfo.put("slow_dids", slowD.size());
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("fast", fast.size());
        b.put("key", key.size());
        b.put("medium", med.size());
        b.put("slow", slow.size());
        planInfo.put("batches", b);
        event("plan (" + mode + "): " + fast.size() + " fast requests every cycle; " + key.size() + " key and " + med.size()
                + " medium in rotation, 2 of each per cycle; " + slow.size() + " slow, one every 3rd cycle");
        return Arrays.asList(fast, key, med, slow);
    }

    private static List<String> hexList(List<Integer> ps) {
        List<String> out = new ArrayList<>();
        for (int p : ps) out.add(String.format("%02X", p));
        return out;
    }

    // ------------------------------------------------------------------ the drive
    /** Runs until stop() is true, then writes meta.json and the zip. Returns the zip. */
    public File run() throws IOException {
        if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("cannot create " + dir);
        raw = writer("raw.jsonl");
        vals = writer("values.csv");
        vals.write("t_s,name,value,unit\n");
        gps = writer("gps.csv");
        gps.write("t_s,lat,lon,alt_m,speed_kmh,bearing,accuracy_m\n");
        synchronized (this) {
            acc = writer("accel.csv");
            acc.write("t_s,ax,ay,az,gx,gy,gz,n\n");
        }
        event("started " + started + ", adapter " + elm.adapterId + ", " + VERSION);
        drainLoads();
        try {
            elm.setTarget(ENGINE);
            elm.setTimeout("19"); // 100 ms: the ECU answers well inside that
            supportedPids();
            capabilities();
            snapshot("start");
            List<List<Batch>> plan = makePlan();
            wide = writer("drive.csv");
            wide.write(String.join(",", wideCols) + "\n");
            loop(plan.get(0), plan.get(1), plan.get(2), plan.get(3));
        } finally {
            if ("answering".equals(car)) {
                try {
                    snapshot("end");
                } catch (Exception e) {
                    event("end snapshot skipped: " + e);
                }
            }
            try {
                elm.setTimeout("32");
            } catch (Exception ignored) {
            }
        }
        return finish();
    }

    private Writer writer(String fn) throws IOException {
        return new OutputStreamWriter(new FileOutputStream(new File(dir, fn)), StandardCharsets.UTF_8);
    }

    private void loop(List<Batch> fast, List<Batch> key, List<Batch> med, List<Batch> slow) throws IOException {
        int mi = 0, ki = 0, silent = 0, reconnects = elm.reconnects;
        double lastV = -1e9, lastDtc = -1e9, lastStatus = -1e9, lastFlush = -1e9;
        Double lastT = null;
        car = "answering";
        while (!stop.getAsBoolean()) {
            try {
                Map<String, Object> row = new HashMap<>();
                double tc = now();
                String n;
                while ((n = notes.poll()) != null) event("note: " + n);
                drainLoads();
                if (tc - lastFlush >= 2) {
                    lastFlush = tc;
                    flush();
                }
                if (tc - lastStatus >= 0.5) {
                    lastStatus = tc;
                    status();
                }
                for (int k = 0; k < 2; k++) {
                    boolean pidKind = k == 0;
                    if (hangs[k] >= 3 && (pidKind ? pidBatch : didBatch) > 1) {
                        // long requests stopped working on this adapter: one value per request from here on
                        if (pidKind) pidBatch = 1;
                        else didBatch = 1;
                        hangs[k] = 0;
                        expectMulti = false;
                        event("the adapter stopped answering requests for several " + (pidKind ? "OBD values" : "data IDs")
                                + "; switching to one value per request");
                        List<List<Batch>> p = makePlan();
                        fast = p.get(0);
                        key = p.get(1);
                        med = p.get(2);
                        slow = p.get(3);
                        mi = ki = 0;
                        slowPos = 0;
                    }
                }
                int got = fast.isEmpty() ? 0 : readBatch(fast.get(0), row);
                if (got == 0 && lastHang && fast.get(0).size() > 1) continue; // adapter choked, car is fine
                if (got == 0) {
                    silent++;
                    if (silent == 3) {
                        car = "silent";
                        event("car not answering (ignition off or engine stopped?); still trying every 2 s");
                        status();
                    }
                    if (silent >= 3) sleep(2000);
                    continue;
                }
                if (!"answering".equals(car)) {
                    event("car answering again");
                    car = "answering";
                }
                silent = 0;
                for (int i = 1; i < fast.size(); i++) readBatch(fast.get(i), row);
                for (int k = 0; k < 2; k++) {
                    if (!key.isEmpty()) readBatch(key.get(ki++ % key.size()), row);
                    if (!med.isEmpty()) readBatch(med.get(mi++ % med.size()), row);
                }
                if (!slow.isEmpty() && cycles % 3 == 0) {
                    readBatch(slow.get(slowPos), row);
                    if (++slowPos >= slow.size()) {
                        slowPos = 0;
                        passes++;
                        event("full pass " + passes + " of every data ID done");
                    }
                }
                if (tc - lastV >= 10) {
                    lastV = tc;
                    Double v = elm.voltage();
                    if (v != null) put("battery_V", v, "V", row);
                }
                if (tc - lastDtc >= 60 && !"power".equals(mode)) {
                    lastDtc = tc;
                    for (String r : new String[]{"0101", "03", "07"})
                        put("mode_" + r, Elm.hex(ask(hexBytes(r), "loop", null)), "hex", row);
                }
                Object sp = row.get("speed_kmh");
                if (sp instanceof Number && lastT != null) distKm += ((Number) sp).doubleValue() * (tc - lastT) / 3600;
                lastT = tc;
                row.put("t_s", r(tc, 2));
                StringBuilder line = new StringBuilder();
                for (int i = 0; i < wideCols.size(); i++) {
                    if (i > 0) line.append(',');
                    Object v = row.get(wideCols.get(i));
                    if (v instanceof Number) line.append(Json.num(((Number) v).doubleValue()));
                }
                wide.write(line.append('\n').toString());
                cycles++;
                if (elm.reconnects != reconnects) {
                    event("adapter link dropped and came back (" + (elm.reconnects - reconnects) + "x)");
                    reconnects = elm.reconnects;
                }
            } catch (IOException e) {
                if (stop.getAsBoolean()) break;
                car = "link lost";
                event("adapter link lost (" + e.getMessage() + "); retrying until it comes back or you press Stop");
                status();
                relink();
                reconnects = elm.reconnects;
                lastT = null;
            }
        }
    }

    private void relink() {
        while (!stop.getAsBoolean()) {
            sleep(5000);
            try {
                elm.reconnect();
                elm.connected = true;
                event("adapter link restored");
                car = "answering";
                return;
            } catch (IOException e) {
                event("reconnect failed: " + e.getMessage());
            }
        }
    }

    private synchronized void flush() throws IOException {
        for (Writer w : new Writer[]{raw, vals, wide, gps, acc}) if (w != null) w.flush();
    }

    private void status() {
        if (listener == null) return;
        Status s = new Status();
        s.elapsedS = now();
        s.requests = nReq;
        s.values = nVal;
        s.unanswered = nBad;
        s.rate = rate.size() / 10.0;
        s.distanceKm = distKm;
        s.car = car;
        s.cycles = cycles;
        s.reconnects = elm.reconnects;
        s.passes = passes;
        s.passPct = slowN > 0 ? 100.0 * slowPos / slowN : 0;
        s.totalKg = totalKg;
        s.latest = new HashMap<>(latest);
        Map<String, Double> g = gpsLast;
        if (g != null) s.latest.putAll(g);
        Double h = accH;
        if (h != null) s.latest.put("acc_h", h);
        s.folder = dir.getAbsolutePath();
        s.lastEvent = events.isEmpty() ? "" : String.valueOf(events.get(events.size() - 1).get("event"));
        listener.status(s);
    }

    // ------------------------------------------------------------------ files
    private File finish() throws IOException {
        String ended = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).format(new Date());
        event("stopped " + ended);
        Map<String, Object> names = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : didNote.entrySet()) names.put("7E0_" + e.getKey(), e.getValue());
        for (Map.Entry<String, String> e : KNOWN_DIDS.entrySet()) names.put("7E0_" + e.getKey(), e.getValue());
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("version", VERSION);
        meta.put("name", name);
        meta.put("started", started);
        meta.put("ended", ended);
        meta.put("duration_s", r(now(), 1));
        Map<String, Object> ad = new LinkedHashMap<>();
        ad.put("id", elm.adapterId);
        ad.put("early_return", expectOk);
        ad.put("early_return_multiframe", expectMulti);
        ad.put("obd_values_per_request", pidBatch);
        ad.put("data_ids_per_request", didBatch);
        ad.put("no_reply_at_all", nHang);
        ad.put("reconnects", elm.reconnects);
        ad.put("phone", "android");
        meta.put("adapter", ad);
        Map<String, Object> carInfo = new LinkedHashMap<>();
        carInfo.put("ecu", Arrays.asList("7E0", "7E8"));
        carInfo.put("ident", ident);
        carInfo.put("known_dids", didLen.size());
        meta.put("car", carInfo);
        meta.put("plan", planInfo);
        Map<String, Object> st = new LinkedHashMap<>();
        st.put("requests", nReq);
        st.put("values", nVal);
        st.put("unanswered_or_refused", nBad);
        st.put("cycles", cycles);
        st.put("full_passes", passes);
        st.put("distance_km", r(distKm, 2));
        st.put("gps_fixes", gpsFixes);
        st.put("accel_rows", accRows);
        meta.put("stats", st);
        meta.put("snapshots", snap);
        synchronized (this) {
            meta.put("load_history", new ArrayList<>(loadHistory));
        }
        synchronized (this) {
            meta.put("events", new ArrayList<>(events));
        }
        meta.put("names", names);
        Map<String, Object> notesMap = new LinkedHashMap<>();
        notesMap.put("raw", "raw.jsonl lines: t (s from start), req, ans (payload) or text (adapter output), ms");
        notesMap.put("dids", "7E0_XXXX values are raw unsigned big-endian counts (up to 4 bytes) or hex");
        notesMap.put("map_kpa", "this ECU scales PID 0B by 10 (PID 4F)");
        notesMap.put("gps", "gps.csv: phone GPS on the same clock as the other files (t_s)");
        notesMap.put("accel", "accel.csv: phone accelerometer (includes gravity), m/s2 in phone axes, 0.1 s means; "
                + "gx..gz = Android gravity estimate. Along the direction of travel the reading is a + g*sin(grade), "
                + "the force per kg the drivetrain supplies apart from drag. The phone must stay fixed in the car.");
        notesMap.put("load", "load_history: car + people + luggage + trailer mass from the time it was set (t)");
        meta.put("notes", notesMap);
        synchronized (this) {
            for (Writer w : new Writer[]{raw, vals, wide, gps, acc}) {
                if (w != null) {
                    try {
                        w.close();
                    } catch (IOException ignored) {
                    }
                }
            }
            raw = vals = wide = gps = acc = null;
        }
        try (Writer w = writer("meta.json")) {
            w.write(Json.of(meta));
        }
        File zip = zip(dir);
        log.log(String.format(Locale.ROOT, "Drive log saved: %s (%.1f MB, %d values, %d requests, %.1f km)",
                zip.getName(), zip.length() / 1e6, nVal, nReq, distKm));
        return zip;
    }

    /** Zips a drive folder next to itself (also used for drives cut short by a crash). */
    public static File zip(File d) throws IOException {
        File zip = new File(d.getParentFile(), d.getName() + ".zip");
        File[] files = d.listFiles();
        if (files == null) files = new File[0];
        Arrays.sort(files);
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(zip))) {
            byte[] buf = new byte[65536];
            for (File f : files) {
                z.putNextEntry(new ZipEntry(d.getName() + "/" + f.getName()));
                try (FileInputStream in = new FileInputStream(f)) {
                    int n;
                    while ((n = in.read(buf)) > 0) z.write(buf, 0, n);
                }
                z.closeEntry();
            }
        }
        return zip;
    }
}
