package com.forfan.bigbang.util;

import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.forfan.bigbang.BigBangApp;

/**
 * Capture-aware Toast helper (v2.5.0).
 *
 * Tracks the active Toast so screen-capture / OCR pipelines can immediately dismiss any visible
 * Toast and enter a brief quiet window before calling takeScreenshot()/screencap — guaranteeing
 * our own Toast prompts NEVER block or get frozen into OCR screenshots!
 */
public class ToastUtil {
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static Toast sActiveToast;
    private static volatile boolean sQuietForCapture = false;
    private static final Runnable QUIET_FAILSAFE = () -> sQuietForCapture = false;

    /**
     * Immediately dismisses any visible Toast from our app and suppresses new Toasts
     * until exitCaptureQuietWindow() is called (with a 2.5s failsafe auto-release).
     */
    public static void enterCaptureQuietWindow() {
        sQuietForCapture = true;
        MAIN_HANDLER.removeCallbacks(QUIET_FAILSAFE);
        MAIN_HANDLER.postDelayed(QUIET_FAILSAFE, 2500L);
        cancelCurrent();
    }

    public static void exitCaptureQuietWindow() {
        sQuietForCapture = false;
        MAIN_HANDLER.removeCallbacks(QUIET_FAILSAFE);
    }

    public static void cancelCurrent() {
        Runnable r = () -> {
            try {
                if (sActiveToast != null) {
                    sActiveToast.cancel();
                    sActiveToast = null;
                }
            } catch (Throwable ignored) {
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            MAIN_HANDLER.post(r);
        }
    }

    public static void show(String msg) {
        if (msg == null || sQuietForCapture) return;
        Runnable r = () -> {
            if (sQuietForCapture) return;
            try {
                if (sActiveToast != null) {
                    sActiveToast.cancel();
                }
                sActiveToast = Toast.makeText(BigBangApp.getInstance(), msg, Toast.LENGTH_SHORT);
                sActiveToast.show();
            } catch (Throwable ignored) {
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            MAIN_HANDLER.post(r);
        }
    }

    public static void show(int rid) {
        if (sQuietForCapture) return;
        Runnable r = () -> {
            if (sQuietForCapture) return;
            try {
                if (sActiveToast != null) {
                    sActiveToast.cancel();
                }
                sActiveToast = Toast.makeText(BigBangApp.getInstance(), rid, Toast.LENGTH_SHORT);
                sActiveToast.show();
            } catch (Throwable ignored) {
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            MAIN_HANDLER.post(r);
        }
    }

    public static void showLong(int rid) {
        if (sQuietForCapture) return;
        Runnable r = () -> {
            if (sQuietForCapture) return;
            try {
                if (sActiveToast != null) {
                    sActiveToast.cancel();
                }
                sActiveToast = Toast.makeText(BigBangApp.getInstance(), rid, Toast.LENGTH_LONG);
                sActiveToast.show();
            } catch (Throwable ignored) {
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            MAIN_HANDLER.post(r);
        }
    }
}
