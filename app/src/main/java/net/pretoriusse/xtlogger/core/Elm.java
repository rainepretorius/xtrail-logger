package net.pretoriusse.xtlogger.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One ELM327 session: set-up, targeting the engine ECU, timeouts, reconnects, ISO-TP reassembly.
 * Same behaviour as xt_link.Elm in the desktop program. Only read services can be sent.
 */
public class Elm {
    public interface Opener {
        Transport open() throws IOException;
    }

    public interface Log {
        void log(String msg);
    }

    /** One complete diagnostic message from one CAN ID. */
    public static final class Msg {
        public final String cid;
        public final byte[] data;

        Msg(String cid, byte[] data) {
            this.cid = cid;
            this.data = data;
        }
    }

    public static final class Answer {
        public final String text;
        public final List<Msg> msgs;

        Answer(String text, List<Msg> msgs) {
            this.text = text;
            this.msgs = msgs;
        }
    }

    private static final String UNKNOWN = "?";
    private static final int[] READ_SERVICES = {0x01, 0x02, 0x03, 0x06, 0x07, 0x09, 0x0A, 0x22, 0x3E};

    private final Opener opener;
    private final Log log;
    private final BooleanSupplier stop;
    private Transport tx;
    private String target = null; // "7E0/7E8", null = functional (7DF), "?" = unknown, re-target on next use
    private String st = "32";
    public volatile boolean connected = false;
    public volatile boolean carAwake = false;
    public volatile String adapterId = "";
    public volatile int reconnects = 0;

    public Elm(Opener opener, Log log, BooleanSupplier stop) {
        this.opener = opener;
        this.log = log;
        this.stop = stop;
    }

    // ------------------------------------------------------------------ connection
    public void connect() throws IOException {
        tx = opener.open();
        try {
            init();
        } catch (IOException e) {
            log.log("  link error during setup: " + e);
            reconnect();
        }
        connected = true;
    }

    private void init() throws IOException {
        String[][] cmds = {{"ATZ", "8000"}, {"ATE0", "3000"}, {"ATL0", "3000"}, {"ATS1", "3000"}, {"ATH1", "3000"},
                {"ATSP6", "3000"}, {"ATCAF1", "3000"}};
        for (String[] c : cmds) tx.send(c[0], Long.parseLong(c[1]));
        String r = tx.send("ATI", 3000);
        String[] lines = r.split("\n");
        adapterId = r.isEmpty() ? "?" : lines[lines.length - 1];
        log.log("Adapter: " + adapterId);
        tx.send("ATAT0", 3000);
        tx.send("ATST " + st, 3000);
        tx.send("ATSH 7DF", 3000);
        r = tx.send("0100", 10000);
        carAwake = r.contains("41 00");
        if (!carAwake) log.log("The engine ECU is not answering. Is the ignition ON? (" + r.replace("\n", " | ") + ")");
        String t = target;
        target = UNKNOWN;
        if (!UNKNOWN.equals(t)) setTarget(t);
    }

    public void close() {
        connected = false;
        if (tx != null) tx.close();
    }

    public void reconnect() throws IOException {
        if (tx != null) tx.close();
        for (int i = 1; i <= 8; i++) {
            if (stop.getAsBoolean()) break;
            log.log("Link lost, reconnecting (" + i + "/8) ...");
            sleep(Math.min(2000L * i, 10000L));
            try {
                tx = opener.open();
                init();
                reconnects++;
                log.log("Reconnected.");
                return;
            } catch (IOException e) {
                log.log("  reconnect failed: " + e);
            }
        }
        connected = false;
        throw new IOException("adapter connection lost");
    }

    private void sleep(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end && !stop.getAsBoolean()) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** Adapter command, retried across a reconnect. */
    public synchronized String at(String cmd, long timeoutMs) throws IOException {
        for (int i = 0; i < 3; i++) {
            try {
                return tx.send(cmd, timeoutMs);
            } catch (IOException e) {
                log.log("  link error on " + cmd + ": " + e);
                reconnect();
            }
        }
        throw new IOException(cmd);
    }

    // ------------------------------------------------------------------ targeting
    /** "7E0/7E8" for the engine ECU, null for the functional OBD broadcast. */
    public synchronized void setTarget(String t) throws IOException {
        if (t == null ? target == null : t.equals(target)) return;
        target = t; // first: a reconnect in the middle replays this target in full
        if (t == null) {
            at("ATSH 7DF", 3000);
            at("ATAR", 3000);
            at("ATFCSM0", 3000);
        } else {
            String[] p = t.split("/");
            at("ATSH " + p[0], 3000);
            at("ATCRA " + p[1], 3000);
            at("ATFCSH " + p[0], 3000);
            at("ATFCSD 30 00 00", 3000);
            at("ATFCSM1", 3000);
        }
    }

    public synchronized void setTimeout(String stHex) throws IOException {
        if (!stHex.equals(st)) {
            st = stHex;
            at("ATST " + stHex, 3000);
        }
    }

    public synchronized Double voltage() throws IOException {
        Matcher m = Pattern.compile("(\\d+\\.\\d+)").matcher(at("ATRV", 3000));
        return m.find() ? Double.valueOf(m.group(1)) : null;
    }

    // ------------------------------------------------------------------ requests
    static boolean isRead(byte[] req) {
        if (req.length == 0) return false;
        int s = req[0] & 0xFF;
        for (int r : READ_SERVICES) if (r == s) return true;
        return false;
    }

    /** Send a read request to the current target. expect=1 lets the adapter return as soon as one answer arrived. */
    public synchronized Answer request(String tgt, byte[] req, long timeoutMs, int expect) throws IOException {
        if (!isRead(req)) throw new IllegalArgumentException("only read requests are allowed: " + hex(req));
        setTarget(tgt);
        StringBuilder cmd = new StringBuilder();
        for (byte b : req) cmd.append(String.format("%02X", b & 0xFF));
        if (expect > 0) cmd.append(Integer.toHexString(expect).toUpperCase(Locale.ROOT));
        String text = at(cmd.toString(), timeoutMs);
        return new Answer(text, parse(text));
    }

    private static final Pattern ID = Pattern.compile("^([0-9A-F]{3}|[0-9A-F]{8})$");

    /** ELM output with headers on -> complete messages (single and multi-frame ISO-TP). */
    public static List<Msg> parse(String resp) {
        List<Object[]> msgs = new ArrayList<>(); // {cid, StringBuilder-like byte list, total}
        Map<String, Object[]> cur = new HashMap<>();
        for (String ln : resp.split("\n")) {
            String[] t = ln.trim().split("\\s+");
            if (t.length < 2 || !ID.matcher(t[0]).matches()) continue;
            int[] b = new int[t.length - 1];
            boolean ok = true;
            for (int i = 1; i < t.length; i++) {
                try {
                    b[i - 1] = Integer.parseInt(t[i], 16);
                } catch (NumberFormatException e) {
                    ok = false;
                    break;
                }
            }
            if (!ok) continue;
            String cid = t[0];
            int kind = b[0] >> 4;
            if (kind == 0) {
                int n = b[0] & 0x0F;
                List<Integer> data = new ArrayList<>();
                for (int i = 1; i < b.length && i <= n; i++) data.add(b[i]);
                msgs.add(new Object[]{cid, data, n});
            } else if (kind == 1 && b.length >= 2) {
                int total = ((b[0] & 0x0F) << 8) | b[1];
                List<Integer> data = new ArrayList<>();
                for (int i = 2; i < b.length; i++) data.add(b[i]);
                Object[] m = new Object[]{cid, data, total};
                msgs.add(m);
                cur.put(cid, m);
            } else if (kind == 2 && cur.containsKey(cid)) {
                @SuppressWarnings("unchecked")
                List<Integer> data = (List<Integer>) cur.get(cid)[1];
                for (int i = 1; i < b.length; i++) data.add(b[i]);
            }
        }
        List<Msg> out = new ArrayList<>();
        for (Object[] m : msgs) {
            @SuppressWarnings("unchecked")
            List<Integer> data = (List<Integer>) m[1];
            int n = Math.min((Integer) m[2], data.size());
            byte[] p = new byte[n];
            for (int i = 0; i < n; i++) p[i] = (byte) (int) data.get(i);
            out.add(new Msg((String) m[0], p));
        }
        return out;
    }

    public static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < b.length; i++) {
            if (i > 0) s.append(' ');
            s.append(String.format("%02X", b[i] & 0xFF));
        }
        return s.toString();
    }

    public static String hex(byte[] b, int from, int to) {
        byte[] c = new byte[Math.max(0, to - from)];
        System.arraycopy(b, from, c, 0, c.length);
        return hex(c);
    }
}
