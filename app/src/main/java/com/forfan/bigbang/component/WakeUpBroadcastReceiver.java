package com.forfan.bigbang.component;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;

import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.component.service.ListenClipboardService;
import com.forfan.bigbang.shizuku.PrivilegedClipboardMonitor;
import com.forfan.bigbang.shizuku.ShizukuBridge;
import com.forfan.bigbang.util.ArcTipViewController;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.NotificationHelper;
import com.shang.commonjar.contentProvider.Global;
import com.shang.commonjar.contentProvider.SPHelper;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reliable Android 10-17 & ColorOS Boot / Unlock / App-Upgrade Auto-Start Receiver (v2.10.16).
 *
 * Solves all 4 modern Android boot-start failures:
 * 1. Manifest receiver enabled & exported for BOOT_COMPLETED, USER_UNLOCKED, MY_PACKAGE_REPLACED & OEM QuickBoot.
 * 2. Never calls legacy background startService() (which throws BackgroundServiceStartNotAllowedException on Android 8-17);
 *    uses startForegroundService(specialUse) only when persistent notification is enabled.
 * 3. Uses goAsync() to synchronously probe Root/Shizuku, grant boot/overlay/clipboard appops, auto-rebind
 *    BigBangMonitorService (which ColorOS routinely disconnects after reboot), and launch PrivilegedClipboardMonitor.
 * 4. Restores the floating sidebar immediately AND re-verifies after 2.2s once launcher/window manager settle.
 */
public class WakeUpBroadcastReceiver extends BroadcastReceiver {
    private static final String TAG = "WakeUpBootReceiver";
    private static final AtomicBoolean sBootWorkerRunning = new AtomicBoolean(false);
    private static volatile long sLastHealthyBootMs = 0L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        if (BigBangMonitorService.isSecondaryUser()) {
            return;
        }
        final String action = intent != null ? intent.getAction() : "";
        Log.i(TAG, "Auto-start broadcast received: " + action);

        // Guard against reading Credential-Encrypted SharedPreferences while device is still locked
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                UserManager um = (UserManager) context.getSystemService(Context.USER_SERVICE);
                if (um != null && !um.isUserUnlocked()) {
                    Log.i(TAG, "User still locked; deferring auto-start until USER_UNLOCKED/BOOT_COMPLETED");
                    return;
                }
            } catch (Throwable ignored) {
            }
        }

        final Context appCtx = context.getApplicationContext();
        try {
            Global.init(appCtx);
            NotificationHelper.ensureChannels(appCtx);
        } catch (Throwable t) {
            Log.e(TAG, "Boot Global.init failed", t);
            return;
        }

        final boolean totalSwitch = SPHelper.getBoolean(ConstantUtil.TOTAL_SWITCH, true);
        if (!totalSwitch) {
            Log.i(TAG, "TOTAL_SWITCH is OFF; skipping auto-start");
            return;
        }
        final boolean showFloat = SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false);
        final boolean showNotify = SPHelper.getBoolean(ConstantUtil.IS_SHOW_NOTIFY, false);

        // Deduplicate back-to-back USER_UNLOCKED + BOOT_COMPLETED if everything is already healthy
        long now = SystemClock.elapsedRealtime();
        boolean alreadyHealthy = BigBangMonitorService.isServiceRunning()
                && (!showFloat || ArcTipViewController.getInstance().isReallyVisible());
        if (alreadyHealthy && (now - sLastHealthyBootMs) < 8_000L) {
            return;
        }

        final Handler mainHandler = new Handler(Looper.getMainLooper());

        // 1. Attach floating sidebar immediately if overlay permission or accessibility is already available
        if (showFloat && (Settings.canDrawOverlays(appCtx) || BigBangMonitorService.isServiceRunning())) {
            mainHandler.post(() -> {
                try {
                    ArcTipViewController.getInstance().ensureAttachedAndVisible();
                } catch (Throwable ignored) {
                }
            });
        }

        // 2. Start foreground service cleanly via Android 12-17 BOOT_COMPLETED specialUse exemption when notify is ON
        if (showNotify) {
            ListenClipboardService.startFromBoot(appCtx);
        }

        // 3. Async privileged auto-heal (Root/Shizuku -> rebind AccessibilityService + IClipboard daemon + re-verify sidebar)
        if (!sBootWorkerRunning.compareAndSet(false, true)) {
            return;
        }
        final PendingResult pendingResult = goAsync();
        Thread worker = new Thread(() -> {
            try {
                ShizukuBridge.invalidateRootCache();
                boolean hasPriv = ShizukuBridge.checkRootSync() || ShizukuBridge.isShizukuOnlyGranted();

                if (hasPriv) {
                    if (!BigBangMonitorService.isServiceRunning()) {
                        ShizukuBridge.enableAccessibilityViaShizuku(appCtx);
                    } else {
                        ShizukuBridge.grantOverlayViaShizuku(appCtx);
                    }
                    PrivilegedClipboardMonitor.getInstance().ensureStarted(appCtx);
                }

                // Wait briefly for AccessibilityManagerService & ColorOS Launcher to finish post-boot settle
                try {
                    Thread.sleep(2200L);
                } catch (InterruptedException ignored) {
                }

                // Second-pass check: retry Root/Shizuku & Accessibility bind if first pass was too early after unlock
                if (!BigBangMonitorService.isServiceRunning()) {
                    if (!hasPriv) {
                        ShizukuBridge.invalidateRootCache();
                        hasPriv = ShizukuBridge.checkRootSync() || ShizukuBridge.isShizukuOnlyGranted();
                    }
                    if (hasPriv) {
                        ShizukuBridge.enableAccessibilityViaShizuku(appCtx);
                        try {
                            Thread.sleep(800L);
                        } catch (InterruptedException ignored) {
                        }
                    }
                }
                if (hasPriv) {
                    PrivilegedClipboardMonitor.getInstance().ensureStarted(appCtx);
                }

                // Re-verify floating sidebar visibility & upgrade overlay type if AccessibilityService just bound
                if (showFloat) {
                    mainHandler.post(() -> {
                        try {
                            if (BigBangMonitorService.isServiceRunning()) {
                                ArcTipViewController.getInstance().ensureAttachedAndVisible();
                                ArcTipViewController.getInstance().refreshOverlayWindowType();
                            } else if (Settings.canDrawOverlays(appCtx)) {
                                ArcTipViewController.getInstance().ensureAttachedAndVisible();
                            }
                        } catch (Throwable ignored) {
                        }
                    });
                }

                if (BigBangMonitorService.isServiceRunning()) {
                    sLastHealthyBootMs = SystemClock.elapsedRealtime();
                }
                Log.i(TAG, "Auto-start sequence completed: a11y=" + BigBangMonitorService.isServiceRunning()
                        + ", priv=" + hasPriv + ", float=" + showFloat);
            } catch (Throwable t) {
                Log.e(TAG, "Boot auto-start worker error", t);
            } finally {
                sBootWorkerRunning.set(false);
                if (pendingResult != null) {
                    try {
                        pendingResult.finish();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "BigBang-BootAutoStart");
        worker.setPriority(Thread.NORM_PRIORITY);
        worker.start();
    }
}
