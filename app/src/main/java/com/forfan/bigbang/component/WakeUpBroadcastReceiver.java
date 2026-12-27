package com.forfan.bigbang.component;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.UserManager;
import android.util.Log;

import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.util.BootStartGate;

/**
 * Isolated `:boot` Process Canary Receiver (v2.10.19).
 *
 * Declared with `android:process=":boot"` in AndroidManifest.xml so it NEVER shares a process with
 * BigBangMonitorService (AccessibilityService). Because `:boot` is strictly cold/dead on reboot:
 * - When System Settings "Auto-Start (自启动)" is OFF:
 *   ColorOS (OplusAppStartupManager#validStartProcessFromBroadcast), MIUI/HyperOS, OriginOS, and
 *   AOSP block cold-starting `:boot` -> this receiver NEVER executes -> BigBangMonitorService in
 *   the main process stays 100% dormant (zero sidebar, zero daemon, zero Root toasts, 0% CPU).
 * - When System Settings "Auto-Start (自启动)" is ON:
 *   OS launches `:boot` and delivers BOOT_COMPLETED -> this receiver verifies AOSP AppOps,
 *   writes the current BOOT_COUNT atomically via BootStartGate, and relays to BootMainRelayReceiver
 *   in the main process to wake BigBangMonitorService & attach the sidebar.
 */
public class WakeUpBroadcastReceiver extends BroadcastReceiver {
    private static final String TAG = "WakeUpBootCanary";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        if (BigBangMonitorService.isSecondaryUser()) {
            return;
        }
        final String action = intent != null ? intent.getAction() : "";
        Log.i(TAG, "Canary(:boot) received: " + action);

        // Guard against reading Credential-Encrypted filesDir while device is still locked
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                UserManager um = (UserManager) context.getSystemService(Context.USER_SERVICE);
                if (um != null && !um.isUserUnlocked()) {
                    Log.i(TAG, "User still locked; deferring");
                    return;
                }
            } catch (Throwable ignored) {
            }
        }

        final Context appCtx = context.getApplicationContext();
        final boolean isPackageReplacedOrManualWake = Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || "com.xjl.bigbangplus.wake".equals(action);

        // Standard AOSP zero-root check: abort cleanly if android:boot_completed AppOp is explicitly denied
        if (!isPackageReplacedOrManualWake && BootStartGate.isBootCompletedAppOpDenied(appCtx)) {
            Log.i(TAG, "BOOT_COMPLETED AppOp denied; staying dormant");
            return;
        }

        // Persist cross-process boot authorization token before waking main process
        BootStartGate.markCurrentBootAuthorizedOnly(appCtx);

        // Hand off startup work to internal main-process BootMainRelayReceiver
        try {
            Intent relay = new Intent(appCtx, BootMainRelayReceiver.class);
            relay.putExtra(BootMainRelayReceiver.EXTRA_ORIGIN_ACTION, action);
            relay.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            appCtx.sendBroadcast(relay);
        } catch (Throwable t) {
            Log.e(TAG, "Failed to relay boot authorization to main process", t);
        }
    }
}
