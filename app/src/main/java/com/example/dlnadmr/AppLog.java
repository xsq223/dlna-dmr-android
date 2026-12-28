package com.example.dlnadmr;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/** 简单日志：输出到 logcat，并回调给 UI。 */
public final class AppLog {
    public interface Listener { void onLog(String line); }

    private static final String TAG = "DlnaDmr";
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("HH:mm:ss", Locale.getDefault());

    private AppLog() {}

    public static void addListener(Listener l) { LISTENERS.add(l); }
    public static void removeListener(Listener l) { LISTENERS.remove(l); }

    public static void i(String msg) {
        String line = FMT.format(new Date()) + "  " + msg;
        Log.i(TAG, msg);
        dispatch(line);
    }

    public static void e(String msg, Throwable t) {
        String line = FMT.format(new Date()) + "  " + msg + " : " + t;
        Log.e(TAG, msg, t);
        dispatch(line);
    }

    private static void dispatch(String line) {
        for (Listener l : LISTENERS) {
            try { l.onLog(line); } catch (Throwable ignored) {}
        }
    }
}