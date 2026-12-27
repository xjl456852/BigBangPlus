package com.forfan.bigbang.util;

import android.app.AppOpsManager;
import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.shizuku.ShizukuBridge;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Multi-Process Boot-Session Authorization Gate (v2.10.19).
 *
 * Uses an atomic file marker in Credential-Encrypted filesDir so the isolated `:boot` canary
 * process (WakeUpBroadcastReceiver) and the main process (BigBangMonitorService / ListenClipboardService)
 * share an instant, 100% coherent authorization token per physical OS reboot (Settings.Global.BOOT_COUNT).
 *
 * - System Auto-Start OFF:
 *   ColorOS / MIUI / OriginOS / AOSP blocks launching the cold `:boot` process on BOOT_COMPLETED.
 *   Even if AccessibilityManagerService binds BigBangMonitorService early on reboot, the boot count
 *   has incremented and is NOT authorized -> BigBangMonitorService enters zero-CPU dormant mode
 *   (no sidebar, no notification, no clipboard daemon, no Root prompts) until user manually launches.
 * - System Auto-Start ON:
 *   OS launches `:boot` for BOOT_COMPLETED -> WakeUpBroadcastReceiver writes current BOOT_COUNT to
 *   boot_auth_token.txt and forwards an internal broadcast to BootMainRelayReceiver in the main process
 *   -> wakes dormant BigBangMonitorService (or rebinds it via Root/Shizuku), attaches sidebar, and starts
 *   PrivilegedClipboardMonitor automatically.
 */
public final class BootStartGate {

    private static final String TAG = "BootStartGate";
    private static final String BOOT_AUTH_FILE = "boot_auth_token.txt";
    private static final String RESET_MARKER_FILE = "boot_appop_reset_319.flag";

    private static volatile long sAuthorizedBootInMem = -2L;
    private static volatile boolean sResetAttempted = false;

    private BootStartGate() {
    }

    /**
     * Returns a stable monotonic token that increments strictly once per physical OS reboot.
     */
    public static long getCurrentBootToken(Context context) {
        if (context != null) {
            try {
                int bootCount = Settings.Global.getInt(
                        context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
                if (bootCount >= 0) {
                    return bootCount;
                }
            } catch (Throwable ignored) {
            }
        }
        long bootEpochMs = System.currentTimeMillis() - SystemClock.elapsedRealtime();
        return Math.max(1L, bootEpochMs / 300_000L);
    }

    /**
     * Returns true ONLY if this boot session has been authorized either by an OS-permitted
     * BOOT_COMPLETED (delivered to `:boot`) or by an explicit manual user launch / APK update.
     */
    public static boolean isCurrentBootAuthorized(Context context) {
        if (context == null) return false;
        Context appCtx = context.getApplicationContext();
        long cur = getCurrentBootToken(appCtx);
        if (sAuthorizedBootInMem == cur) {
            return true;
        }
        long saved = readSavedBootToken(appCtx);
        if (saved == cur) {
            sAuthorizedBootInMem = cur;
            return true;
        }
        // First-upgrade grace ONLY when upgrading into v2.10.19 on an already-running phone (uptime > 3 min)
        if (saved == -1L && SystemClock.elapsedRealtime() > 180_000L) {
            markCurrentBootAuthorizedOnly(appCtx);
            return true;
        }
        return false;
    }

    /**
     * Persists the current boot token atomically across processes (safe to call from `:boot` or main).
     */
    public static void markCurrentBootAuthorizedOnly(Context context) {
        if (context == null) return;
        Context appCtx = context.getApplicationContext();
        long cur = getCurrentBootToken(appCtx);
        sAuthorizedBootInMem = cur;
        writeSavedBootToken(appCtx, cur);
    }

    /**
     * Authorizes the current boot session in the main process, wakes any dormant AccessibilityService,
     * and schedules the one-time cleanup of legacy v2.10.16 BOOT_COMPLETED appop overrides.
     */
    public static void authorizeCurrentBootAndWake(Context context) {
        if (context == null) return;
        final Context appCtx = context.getApplicationContext();
        markCurrentBootAuthorizedOnly(appCtx);
        try {
            BigBangMonitorService.wakeFromDormantIfNeeded();
        } catch (Throwable ignored) {
        }
        scheduleLegacyBootAppOpResetOnce(appCtx);
    }

    /**
     * Zero-root standard Android AppOps check for BOOT_COMPLETED denial.
     * Never guesses proprietary OEM built-in whitelist files (preventing false denials when Auto-Start is ON).
     */
    public static boolean isBootCompletedAppOpDenied(Context context) {
        if (context == null) return false;
        try {
            Context appCtx = context.getApplicationContext();
            AppOpsManager aom = (AppOpsManager) appCtx.getSystemService(Context.APP_OPS_SERVICE);
            if (aom != null) {
                int mode = checkOpCompat(aom, "android:boot_completed", Process.myUid(), appCtx.getPackageName());
                if (mode == AppOpsManager.MODE_IGNORED || mode == AppOpsManager.MODE_ERRORED) {
                    Log.i(TAG, "AppOps android:boot_completed explicitly denied (mode=" + mode + ")");
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void scheduleLegacyBootAppOpResetOnce(final Context appCtx) {
        if (sResetAttempted) return;
        File marker = new File(appCtx.getFilesDir(), RESET_MARKER_FILE);
        if (marker.exists()) {
            sResetAttempted = true;
            return;
        }
        sResetAttempted = true;
        new Thread(() -> {
            try {
                boolean hasPriv = ShizukuBridge.checkRootSync() || ShizukuBridge.isShizukuOnlyGranted();
                if (hasPriv) {
                    ShizukuBridge.resetLegacyBootAppOpToDefault(appCtx);
                }
                // Only write marker after privileged cleanup ran (or if device is non-root/no-shizuku,
                // keep it clean so if user later grants Root, it won't leave stale overrides).
                if (hasPriv || !marker.exists()) {
                    try (FileOutputStream fos = new FileOutputStream(marker)) {
                        fos.write((hasPriv ? "reset_ok" : "no_priv").getBytes(StandardCharsets.UTF_8));
                    }
                }
            } catch (Throwable ignored) {
            }
        }, "BigBang-BootOpReset").start();
    }

    private static long readSavedBootToken(Context appCtx) {
        try {
            File f = new File(appCtx.getFilesDir(), BOOT_AUTH_FILE);
            if (!f.exists() || f.length() <= 0 || f.length() > 64) {
                return -1L;
            }
            byte[] buf = new byte[(int) f.length()];
            int n;
            try (FileInputStream fis = new FileInputStream(f)) {
                n = fis.read(buf);
            }
            if (n <= 0) return -1L;
            String text = new String(buf, 0, n, StandardCharsets.UTF_8).trim();
            if (TextUtils.isEmpty(text)) return -1L;
            return Long.parseLong(text);
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    private static void writeSavedBootToken(Context appCtx, long token) {
        try {
            File dir = appCtx.getFilesDir();
            if (dir == null) return;
            File tmp = new File(dir, BOOT_AUTH_FILE + ".tmp." + Process.myPid());
            File target = new File(dir, BOOT_AUTH_FILE);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(Long.toString(token).getBytes(StandardCharsets.UTF_8));
                fos.flush();
                try {
                    fos.getFD().sync();
                } catch (Throwable ignored) {
                }
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    fos.write(Long.toString(token).getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static int checkOpCompat(AppOpsManager aom, String op, int uid, String pkg) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return aom.unsafeCheckOpNoThrow(op, uid, pkg);
            }
            return aom.checkOpNoThrow(op, uid, pkg);
        } catch (Throwable ignored) {
            return AppOpsManager.MODE_DEFAULT;
        }
    }
}
