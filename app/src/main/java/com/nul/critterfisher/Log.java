package com.nul.critterfisher;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** Small in-memory debug log: the last few thousand lines, shown on the panel and saved on request. */
public final class Log {
    private static final int MAX = 3000;
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static String last = "";
    private static int repeats = 0;

    private Log() { }

    public static synchronized void d(String tag, String msg) {
        String body = tag + ": " + msg;
        if (body.equals(last)) { repeats++; return; }       // collapse identical lines
        if (repeats > 0) add("   (x" + (repeats + 1) + ")");
        repeats = 0;
        last = body;
        add(FMT.format(new Date()) + " " + body);
    }

    private static void add(String s) {
        lines.addLast(s);
        while (lines.size() > MAX) lines.removeFirst();
    }

    /** The newest n lines. */
    public static synchronized String tail(int n) {
        StringBuilder sb = new StringBuilder();
        int skip = Math.max(0, lines.size() - n), i = 0;
        for (String s : lines) if (i++ >= skip) sb.append(s).append('\n');
        if (repeats > 0) sb.append("   (x").append(repeats + 1).append(")\n");
        return sb.toString();
    }

    public static synchronized String all() { return tail(MAX); }

    public static synchronized void clear() { lines.clear(); last = ""; repeats = 0; }
}
