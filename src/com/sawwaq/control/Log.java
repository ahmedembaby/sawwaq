package com.sawwaq.control;

import android.content.Context;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** In-memory run log, mirrored to a file so a crash does not eat the evidence. */
public class Log {

    public enum Kind { INFO, STEP, MODEL, USER, WARN, ERR, STOP }

    public static class Entry {
        public final long at;
        public final Kind kind;
        public final String text;
        public final String reason;

        Entry(long at, Kind kind, String text, String reason) {
            this.at = at;
            this.kind = kind;
            this.text = text;
            this.reason = reason;
        }

        public String time() {
            return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(at));
        }
    }

    public interface Listener { void onLog(Entry e); }

    private static final int CAP = 400;
    private static final List<Entry> ITEMS = new ArrayList<>();
    private static final List<Listener> LISTENERS = new ArrayList<>();
    private static File file;

    public static synchronized void init(Context c) {
        if (file == null) file = new File(c.getFilesDir(), "run.log");
    }

    public static void add(Kind k, String text, String reason) {
        Entry e = new Entry(System.currentTimeMillis(), k, text, reason == null ? "" : reason);
        List<Listener> copy;
        synchronized (Log.class) {
            ITEMS.add(e);
            while (ITEMS.size() > CAP) ITEMS.remove(0);
            copy = new ArrayList<>(LISTENERS);
        }
        for (Listener l : copy) {
            try { l.onLog(e); } catch (Throwable ignored) { }
        }
        appendFile(e);
    }

    private static void appendFile(Entry e) {
        File f;
        synchronized (Log.class) { f = file; }
        if (f == null) return;
        try (FileWriter w = new FileWriter(f, true)) {
            w.write(e.time() + " [" + e.kind + "] " + e.text
                    + (e.reason.isEmpty() ? "" : "  —  " + e.reason) + "\n");
        } catch (Throwable ignored) { }
    }

    public static synchronized List<Entry> all() {
        return new ArrayList<>(ITEMS);
    }

    public static synchronized void clear() {
        ITEMS.clear();
    }

    public static synchronized void listen(Listener l) {
        if (l != null && !LISTENERS.contains(l)) LISTENERS.add(l);
    }

    public static synchronized void unlisten(Listener l) {
        LISTENERS.remove(l);
    }
}
