package com.forfan.bigbang.util;

import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.forfan.bigbang.BigBangApp;

public class ToastUtil {
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    public static void show(String msg) {
        if (msg == null) return;
        Runnable r = () -> {
            try {
                Toast.makeText(BigBangApp.getInstance(), msg, Toast.LENGTH_SHORT).show();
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
        Runnable r = () -> {
            try {
                Toast.makeText(BigBangApp.getInstance(), rid, Toast.LENGTH_SHORT).show();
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
        Runnable r = () -> {
            try {
                Toast.makeText(BigBangApp.getInstance(), rid, Toast.LENGTH_LONG).show();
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
