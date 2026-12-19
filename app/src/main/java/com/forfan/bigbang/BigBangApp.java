package com.forfan.bigbang;

import android.app.Application;
import android.os.Looper;
import android.os.MessageQueue;

import com.forfan.bigbang.onestep.AppManager;
import com.forfan.bigbang.util.NotificationHelper;
import com.shang.commonjar.contentProvider.Global;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class BigBangApp extends Application {
    private static BigBangApp instance;

    public static BigBangApp getInstance() {
        return instance;
    }

    public static File getLastCrashFile() {
        if (instance == null) return null;
        return new File(instance.getFilesDir(), "last_crash.txt");
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        installCrashRecorder();
        Global.init(this);
        NotificationHelper.ensureChannels(this);
        new Thread(com.forfan.bigbang.shizuku.ShizukuBridge::checkRootSync, "BigBang-RootInit").start();
        Looper.myQueue().addIdleHandler(new MessageQueue.IdleHandler() {
            @Override
            public boolean queueIdle() {
                AppManager.getInstance(BigBangApp.this);
                return false;
            }
        });
    }

    private void installCrashRecorder() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                File f = new File(getFilesDir(), "last_crash.txt");
                StringWriter sw = new StringWriter();
                sw.append("Time: ")
                        .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new Date()))
                        .append("\nThread: ").append(thread != null ? thread.getName() : "unknown")
                        .append("\n");
                if (throwable != null) {
                    throwable.printStackTrace(new PrintWriter(sw));
                }
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(sw.toString().getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                }
            } catch (Throwable ignored) {
            }
            if (prev != null) {
                prev.uncaughtException(thread, throwable);
            }
        });
    }
}
