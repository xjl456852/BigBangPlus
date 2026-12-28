package com.forfan.bigbang.component;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.UserManager;
import android.util.Log;

import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.util.BootStartGate;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Isolated `:boot` Process Canary Receiver (v2.10.20).
 *
 * Declared with `android:process=":boot"` in AndroidManifest.xml so it NEVER shares a process with
 * BigBangMonitorService (AccessibilityService):
 * - On non-exempt ROMs / non-root devices, `:boot` stays cold so OS Auto-Start blocks BOOT_COMPLETED natively.
 * - On ColorOS / Realme UI / OxygenOS (where enabled AccessibilityService, Recents lock, or battery whitelist
 *   causes OplusAppStartupManager to still deliver BOOT_COMPLETED even when "自启动" is OFF), runs an async
 *   read-only verification of `/data/oplus/os/startup/startup_dynamic_list.xml` (type="1", switch="0"|"1"):
 *   * switch="0" (Auto-Start OFF) -> DENY: aborts immediately, leaves BigBangMonitorService 100% dormant!
 *   * switch="1" (Auto-Start ON)  -> ALLOW: persists BOOT_COUNT token and relays to BootMainRelayReceiver!
 */
public class WakeUpBroadcastReceiver extends BroadcastReceiver {
    private static final String TAG = "WakeUpBootCanary";
    private static final AtomicBoolean sChecking = new AtomicBoolean(false);
    private static volatile long sDeniedBootToken = -2L;
    private static volatile long sAllowedBootToken = -2L;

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
        final long curBootToken = BootStartGate.getCurrentBootToken(appCtx);

        // Package update or explicit manual wake always authorizes the current already-running session
        if (isPackageReplacedOrManualWake) {
            BootStartGate.appendDiagnosticLog(appCtx,
                    "boot=" + curBootToken + " action=" + action + " decision=ALLOW(pkg_replaced_or_wake)");
            authorizeAndRelayToMain(appCtx, action);
            return;
        }

        // Fast per-boot dedup across back-to-back BOOT_COMPLETED / QUICKBOOT_POWERON / OPLUS broadcasts
        if (sDeniedBootToken == curBootToken) {
            Log.i(TAG, "Boot " + curBootToken + " already denied; ignoring duplicate " + action);
            return;
        }
        if (sAllowedBootToken == curBootToken) {
            Log.i(TAG, "Boot " + curBootToken + " already allowed; ignoring duplicate " + action);
            return;
        }
        if (!sChecking.compareAndSet(false, true)) {
            return;
        }

        final PendingResult pendingResult = goAsync();
        Thread worker = new Thread(() -> {
            try {
                BootStartGate.PolicyDecision decision = BootStartGate.checkSystemAutoStartPolicy(appCtx);
                Log.i(TAG, "Boot policy check: boot=" + curBootToken + " action=" + action
                        + " policy=" + decision.policy + " reason=" + decision.reason);
                BootStartGate.appendDiagnosticLog(appCtx,
                        "boot=" + curBootToken + " action=" + action
                                + " decision=" + decision.policy + "(" + decision.reason + ")");

                if (decision.policy == BootStartGate.Policy.DENY) {
                    sDeniedBootToken = curBootToken;
                    return;
                }

                sAllowedBootToken = curBootToken;
                authorizeAndRelayToMain(appCtx, action);
            } catch (Throwable t) {
                Log.e(TAG, "Canary boot check error", t);
            } finally {
                sChecking.set(false);
                if (pendingResult != null) {
                    try {
                        pendingResult.finish();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "BigBang-BootCanary");
        worker.setPriority(Thread.NORM_PRIORITY);
        worker.start();
    }

    private static void authorizeAndRelayToMain(Context appCtx, String action) {
        BootStartGate.markCurrentBootAuthorizedOnly(appCtx);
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
