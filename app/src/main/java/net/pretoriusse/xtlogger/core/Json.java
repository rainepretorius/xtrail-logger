package net.pretoriusse.xtlogger.core;

import java.util.Collection;
import java.util.Map;

/** Minimal JSON writer (the app only writes JSON; it never needs to read it). */
public final class Json {
    private Json() {
    }

    public static String str(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    public static String num(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) return "null";
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return Long.toString((long) d);
        String s = String.format(java.util.Locale.ROOT, "%.4f", d);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    @SuppressWarnings("unchecked")
    public static String of(Object o) {
        if (o == null) return "null";
        if (o instanceof String) return str((String) o);
        if (o instanceof Boolean) return o.toString();
        if (o instanceof Number) return num(((Number) o).doubleValue());
        if (o instanceof Map) {
            StringBuilder b = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, Object> e : ((Map<String, Object>) o).entrySet()) {
                if (!first) b.append(", ");
                first = false;
                b.append(str(e.getKey())).append(": ").append(of(e.getValue()));
            }
            return b.append('}').toString();
        }
        if (o instanceof Collection) {
            StringBuilder b = new StringBuilder("[");
            boolean first = true;
            for (Object x : (Collection<Object>) o) {
                if (!first) b.append(", ");
                first = false;
                b.append(of(x));
            }
            return b.append(']').toString();
        }
        return str(o.toString());
    }
}
