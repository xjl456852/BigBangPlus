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
import com.forfan.bigbang.util.BootStartGate;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.NotificationHelper;
import com.shang.commonjar.contentProvider.Global;
import com.shang.commonjar.contentProvider.SPHelper;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Internal Main-Process Boot Coordinator (v2.10.19, android:exported="false").
 *
 * Triggered strictly by WakeUpBroadcastReceiver (isolated `:boot` canary process) ONLY after
 * the OS / ColorOS / MIUI / OriginOS permitted cold-starting `:boot` on BOOT_COMPLETED (or APK update).
 * Performs the full startup sequence in the main process:
 *   1. Authorizes the current boot session & wakes dormant BigBangMonitorService.
 *   2. Attaches the floating sidebar & starts Foreground Service if notification switch is ON.
 *   3. Runs one-shot Root/Shizuku AccessibilityService rebind + PrivilegedClipboardMonitor launch.
 */
public class BootMainRelayReceiver extends BroadcastReceiver {
    private static final String TAG = "BootMainRelay";
    public static final String EXTRA_ORIGIN_ACTION = "extra_origin_action";

    private static final AtomicBoolean sBootWorkerRunning = new AtomicBoolean(false);
    private static volatile long sLastHealthyBootMs = 0L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        if (BigBangMonitorService.isSecondaryUser()) {
            return;
        }
        String originAction = intent != null ? intent.getStringExtra(EXTRA_ORIGIN_ACTION) : "";
        Log.i(TAG, "Main-process boot relay invoked (origin=" + originAction + ")");

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                UserManager um = (UserManager) context.getSystemService(Context.USER_SERVICE);
                if (um != null && !um.isUserUnlocked()) {
                    return;
                }
            } catch (Throwable ignored) {
            }
        }

        final Context appCtx = context.getApplicationContext();
        // Verify `:boot` canary actually authorized this boot session
        if (!BootStartGate.isCurrentBootAuthorized(appCtx)) {
            Log.i(TAG, "Boot session not authorized; ignoring relay");
            return;
        }

        try {
            Global.init(appCtx);
            NotificationHelper.ensureChannels(appCtx);
        } catch (Throwable t) {
            Log.e(TAG, "Global.init failed in BootMainRelay", t);
            return;
        }

        final boolean totalSwitch = SPHelper.getBoolean(ConstantUtil.TOTAL_SWITCH, true);
        if (!totalSwitch) {
            Log.i(TAG, "TOTAL_SWITCH is OFF; skipping auto-start");
            return;
        }

        final boolean showFloat = SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false);
        final boolean showNotify = SPHelper.getBoolean(ConstantUtil.IS_SHOW_NOTIFY, false);

        // Deduplicate back-to-back OEM + AOSP boot broadcasts if already healthy
        long now = SystemClock.elapsedRealtime();
        boolean alreadyHealthy = BigBangMonitorService.isServiceRunning()
                && (!showFloat || ArcTipViewController.getInstance().isReallyVisible());
        if (alreadyHealthy && (now - sLastHealthyBootMs) < 8_000L) {
            return;
        }

        if (!sBootWorkerRunning.compareAndSet(false, true)) {
            return;
        }

        final Handler mainHandler = new Handler(Looper.getMainLooper());
        final PendingResult pendingResult = goAsync();
        Thread worker = new Thread(() -> {
            try {
                // Step 1: Authorize & immediately wake any dormant BigBangMonitorService + one-time legacy appop cleanup
                BootStartGate.authorizeCurrentBootAndWake(appCtx);

                // Step 2: Attach floating sidebar immediately on main thread
                if (showFloat && (Settings.canDrawOverlays(appCtx) || BigBangMonitorService.isServiceRunning())) {
                    mainHandler.post(() -> {
                        try {
                            ArcTipViewController.getInstance().ensureAttachedAndVisible();
                        } catch (Throwable ignored) {
                        }
                    });
                }

                // Step 3: Start foreground service cleanly via Android 12-17 specialUse when notify is ON
                if (showNotify) {
                    ListenClipboardService.startFromBoot(appCtx);
                }

                // Step 4: Privileged auto-heal (Root/Shizuku -> rebind AccessibilityService + IClipboard daemon)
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

                // Step 5: Wait briefly for AccessibilityManagerService & ColorOS Launcher to finish post-boot settle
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
