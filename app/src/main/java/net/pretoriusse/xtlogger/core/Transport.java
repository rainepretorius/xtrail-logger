package net.pretoriusse.xtlogger.core;

import java.io.IOException;

/** One link to an ELM327-style adapter: send a command, get its text answer up to the '>' prompt. */
public interface Transport {
    /** Sends cmd + CR and returns the cleaned answer ("" when nothing came back before the timeout). */
    String send(String cmd, long timeoutMs) throws IOException;

    void close();

    /** Removes CRs and the prompt, trims every line and drops empty ones (same as the desktop program). */
    static String clean(String raw) {
        String s = raw.replace('\r', '\n').replace(">", "");
        StringBuilder out = new StringBuilder();
        for (String ln : s.split("\n")) {
            String t = ln.trim();
            if (t.isEmpty()) continue;
            if (out.length() > 0) out.append('\n');
            out.append(t);
        }
        return out.toString();
    }
}
