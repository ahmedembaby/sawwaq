package com.sawwaq.control;

import android.app.Application;
import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Last line of defence: any uncaught exception is written to a file the app can show
 * on the next open, so a crash on his phone comes back as evidence instead of a guess.
 */
public class App extends Application {

    public static final String CRASH_FILE = "crash.txt";

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    write(App.this, t, e);
                } catch (Throwable ignored) { }
                if (previous != null) previous.uncaughtException(t, e);
            }
        });
    }

    private static void write(Context c, Thread t, Throwable e) {
        try {
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            pw.println(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
            pw.println("thread: " + t.getName());
            pw.println("android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
            pw.println("device: " + Build.MANUFACTURER + " " + Build.MODEL);
            pw.println("app: " + c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName);
            pw.println();
            e.printStackTrace(pw);
            pw.flush();
            File f = new File(c.getFilesDir(), CRASH_FILE);
            FileWriter w = new FileWriter(f, false);
            w.write(sw.toString());
            w.close();
        } catch (Throwable ignored) { }
    }

    public static String read(Context c) {
        try {
            File f = new File(c.getFilesDir(), CRASH_FILE);
            if (!f.exists()) return "";
            byte[] buf = new byte[(int) Math.min(f.length(), 8000)];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(buf);
            in.close();
            return new String(buf, 0, Math.max(0, n), "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    public static void clear(Context c) {
        try {
            File f = new File(c.getFilesDir(), CRASH_FILE);
            if (f.exists()) f.delete();
        } catch (Throwable ignored) { }
    }
}
