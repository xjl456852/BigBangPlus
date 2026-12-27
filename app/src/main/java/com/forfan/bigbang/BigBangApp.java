package com.forfan.bigbang;

import android.app.Application;
import android.os.Looper;
import android.os.MessageQueue;

import com.forfan.bigbang.onestep.AppManager;
import com.forfan.bigbang.util.BootStartGate;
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
        // Isolated `:boot` canary process: stay ultra-lightweight (zero Root probe, zero UI/AppManager init)
        if (isBootCanaryProcess()) {
            return;
        }
        Global.init(this);
        NotificationHelper.ensureChannels(this);
        // Only probe Root & preload AppManager when this boot session is authorized!
        // Prevents SukiSU Root toasts & eager background work on reboot when System Auto-Start is OFF.
        if (BootStartGate.isCurrentBootAuthorized(this)) {
            new Thread(com.forfan.bigbang.shizuku.ShizukuBridge::checkRootSync, "BigBang-RootInit").start();
            Looper.myQueue().addIdleHandler(new MessageQueue.IdleHandler() {
                @Override
                public boolean queueIdle() {
                    AppManager.getInstance(BigBangApp.this);
                    return false;
                }
            });
        }
    }

    private static boolean isBootCanaryProcess() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                String proc = Application.getProcessName();
                return proc != null && proc.endsWith(":boot");
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void installCrashRecorder() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                File f = new File(getFilesDir(), "last_crash.txt");
                StringWriter sw = new StringWriter();
                sw.append("Time: ")
                        .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new Date()))
                        .append(" | Ver: ").append(BuildConfig.VERSION_NAME)
                        .append(" (").append(String.valueOf(BuildConfig.VERSION_CODE)).append(")")
                        .append(" | API: ").append(String.valueOf(android.os.Build.VERSION.SDK_INT))
                        .append("\nThread: ").append(thread != null ? thread.getName() : "unknown")
                        .append("\n");
                if (throwable != null) {
                    throwable.printStackTrace(new PrintWriter(sw));
                }
                String fresh = sw.toString();
                String prevLog = "";
                if (f.exists() && f.length() > 0 && f.length() < 8192) {
                    try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
                        byte[] buf = new byte[(int) f.length()];
                        int n = fis.read(buf);
                        if (n > 0) prevLog = new String(buf, 0, n, StandardCharsets.UTF_8);
                    } catch (Throwable ignored2) {
                    }
                }
                String combined = prevLog.isEmpty() ? fresh : (fresh + "\n---------- 上一条记录 ----------\n" + prevLog);
                if (combined.length() > 14000) {
                    combined = combined.substring(0, 14000);
                }
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(combined.getBytes(StandardCharsets.UTF_8));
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
