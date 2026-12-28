package com.forfan.bigbang.util;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.shizuku.ShizukuBridge;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-Process Boot-Session Authorization Gate (v2.10.20).
 *
 * Uses an atomic file marker in Credential-Encrypted filesDir so the isolated `:boot` canary
 * process (WakeUpBroadcastReceiver) and the main process (BigBangMonitorService / ListenClipboardService)
 * share an instant, 100% coherent authorization token per physical OS reboot (Settings.Global.BOOT_COUNT).
 *
 * On ColorOS / Realme UI / OxygenOS (Android 11-17):
 * Even when System Settings "允许自启动" is OFF, ColorOS still delivers BOOT_COMPLETED if the app has an
 * enabled AccessibilityService, Recents lock (recent_lock.xml), or battery exemption (allow_prohibit_app.xml).
 * Therefore, WakeUpBroadcastReceiver verifies ColorOS's authoritative user Auto-Start table directly:
 *   /data/oplus/os/startup/startup_dynamic_list.xml
 *   e.g. <dynamic pkgName="com.xjl.bigbangplus" type="1" source="1" switch="0" /> (OFF -> DENY)
 *   e.g. <dynamic pkgName="com.xjl.bigbangplus" type="1" source="1" switch="1" /> (ON  -> ALLOW)
 * (Strictly filtering type="1" for Auto-Start and ignoring type="0" Associate-Start!)
 */
public final class BootStartGate {

    private static final String TAG = "BootStartGate";
    private static final String BOOT_AUTH_FILE = "boot_auth_token.txt";
    private static final String RESET_MARKER_FILE = "boot_appop_reset_320.flag";
    private static final String BOOT_LOG_FILE = "boot_gate_last.log";

    private static final Pattern DYNAMIC_TAG_PATTERN =
            Pattern.compile("<dynamic\\b([^>]*)/?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR_PKG_PATTERN =
            Pattern.compile("\\bpkgName\\s*=\\s*[\"']([^\"']*)[\"']");
    private static final Pattern ATTR_TYPE_PATTERN =
            Pattern.compile("\\btype\\s*=\\s*[\"']([^\"']*)[\"']");
    private static final Pattern ATTR_SWITCH_PATTERN =
            Pattern.compile("\\bswitch\\s*=\\s*[\"']([^\"']*)[\"']");
    private static final Pattern ATTR_SOURCE_PATTERN =
            Pattern.compile("\\bsource\\s*=\\s*[\"']([^\"']*)[\"']");

    private static volatile long sAuthorizedBootInMem = -2L;
    private static volatile boolean sResetAttempted = false;

    public enum Policy {
        ALLOW,
        DENY,
        UNKNOWN
    }

    public static final class PolicyDecision {
        public final Policy policy;
        public final String reason;

        public PolicyDecision(Policy policy, String reason) {
            this.policy = policy;
            this.reason = reason;
        }
    }

    private BootStartGate() {
    }

    /**
     * Returns a stable monotonic token that changes strictly once per physical OS reboot.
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
        long btime = readKernelBootTimeSeconds();
        if (btime > 0L) {
            return btime;
        }
        long bootEpochMs = System.currentTimeMillis() - SystemClock.elapsedRealtime();
        return Math.max(1L, bootEpochMs / 15_000L);
    }

    private static long readKernelBootTimeSeconds() {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/stat"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("btime ")) {
                    return Long.parseLong(line.substring(6).trim());
                }
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    /**
     * Returns true ONLY if this boot session has been authorized either by an OS-permitted & policy-verified
     * BOOT_COMPLETED or by an explicit manual user launch / APK update.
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
        // First-upgrade grace ONLY when no token file exists yet on an already-booted phone (uptime > 3 min)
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
     * and schedules the one-time cleanup of legacy v2.10.16-v2.10.19 AppOp overrides.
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
     * Authoritative System Auto-Start policy check executed in `:boot` worker thread on OS boot broadcasts:
     * 1. Zero-root AOSP AppOps check (`android:boot_completed`).
     * 2. On ColorOS / Realme UI / OxygenOS devices with Root: reads the exact ColorOS system file
     *    `/data/oplus/os/startup/startup_dynamic_list.xml` (and `autostart_white_list.txt`) in a single
     *    read-only `su -c` call, parsing `<dynamic pkgName="..." type="1" switch="0|1" />` properly even
     *    when the entire XML file is on a single line without a root wrapper tag!
     */
    public static PolicyDecision checkSystemAutoStartPolicy(Context context) {
        if (context == null) {
            return new PolicyDecision(Policy.UNKNOWN, "null_ctx");
        }
        Context appCtx = context.getApplicationContext();
        String pkg = appCtx.getPackageName();

        // 1. Standard AOSP zero-root AppOps check
        if (isBootCompletedAppOpDenied(appCtx)) {
            return new PolicyDecision(Policy.DENY, "aosp_appops_boot_denied");
        }

        // 2. ColorOS / Realme UI / OxygenOS authoritative startup_dynamic_list.xml verification
        if (isOplusDevice(appCtx)) {
            PolicyDecision oplusDecision = readColorOsStartupPolicyViaRoot(pkg);
            if (oplusDecision.policy != Policy.UNKNOWN) {
                return oplusDecision;
            }
        }

        return new PolicyDecision(Policy.UNKNOWN, "os_broadcast_permitted");
    }

    /**
     * Zero-root standard Android AppOps check for BOOT_COMPLETED denial.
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

    private static PolicyDecision readColorOsStartupPolicyViaRoot(String pkg) {
        // Single read-only `su -c` command (no separate `su -c id` double-fork!)
        final String cmd = "echo '===DYN==='; cat /data/oplus/os/startup/startup_dynamic_list.xml 2>/dev/null; "
                + "echo ''; echo '===WL==='; cat /data/oplus/os/startup/autostart_white_list.txt 2>/dev/null";

        for (int attempt = 0; attempt < 2; attempt++) {
            java.lang.Process p = null;
            try {
                p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (InputStream is = p.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        out.write(buf, 0, n);
                    }
                }
                int exitCode = p.waitFor();
                String raw = out.toString("UTF-8");
                int dynIdx = raw.indexOf("===DYN===");
                int wlIdx = raw.indexOf("===WL===");
                if (dynIdx >= 0 && wlIdx > dynIdx) {
                    String dynXml = raw.substring(dynIdx + 9, wlIdx);
                    String wlTxt = raw.substring(wlIdx + 8);
                    PolicyDecision parsed = parseColorOsStartupData(dynXml, wlTxt, pkg);
                    if (parsed.policy != Policy.UNKNOWN) {
                        return parsed;
                    }
                }
                // If su returned non-zero or empty right during early cold boot, retry once after 900ms
                if (attempt == 0 && (exitCode != 0 || raw.trim().isEmpty())) {
                    try {
                        Thread.sleep(900L);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                } else {
                    break;
                }
            } catch (java.io.IOException io) {
                // `su` binary absent (non-root device) -> return immediately with zero delay
                return new PolicyDecision(Policy.UNKNOWN, "no_su_binary");
            } catch (Throwable t) {
                return new PolicyDecision(Policy.UNKNOWN, "su_probe_error:" + t.getClass().getSimpleName());
            } finally {
                if (p != null) {
                    try {
                        p.destroy();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return new PolicyDecision(Policy.UNKNOWN, "coloros_xml_unavailable");
    }

    /**
     * Parses ColorOS `/data/oplus/os/startup/startup_dynamic_list.xml` (which is often a single line
     * with multiple top-level `<dynamic ... />` tags and no root wrapper) plus `autostart_white_list.txt`.
     *
     * Rules verified directly on Realme GT8 Pro (ColorOS / Android 17):
     * - `type="1"` = Auto-Start (自启动); `type="0"` = Associate-Start (关联启动, ignored here!)
     * - `switch="1"` = ON (ALLOW); `switch="0"` = OFF (DENY)
     * - If `pkg` has a `type="1"` entry in `startup_dynamic_list.xml`, its `switch` is authoritative.
     * - Otherwise (if `startup_dynamic_list.xml` is valid and non-empty), check `autostart_white_list.txt`:
     *   exact line match -> ALLOW; absent -> DENY (ColorOS default for 3rd-party apps is Auto-Start OFF).
     */
    static PolicyDecision parseColorOsStartupData(String dynXml, String wlTxt, String pkg) {
        if (TextUtils.isEmpty(dynXml) || TextUtils.isEmpty(pkg)) {
            return new PolicyDecision(Policy.UNKNOWN, "empty_dyn_xml");
        }
        int totalDynamicTags = 0;
        boolean foundType1 = false;
        boolean foundUserSource = false;
        boolean type1SwitchOn = false;
        String matchedDetail = "";

        Matcher m = DYNAMIC_TAG_PATTERN.matcher(dynXml);
        while (m.find()) {
            totalDynamicTags++;
            String attrs = m.group(1);
            if (attrs == null) continue;
            String tagPkg = extractAttr(ATTR_PKG_PATTERN, attrs);
            if (!pkg.equals(tagPkg)) continue;
            String tagType = extractAttr(ATTR_TYPE_PATTERN, attrs);
            if (!"1".equals(tagType)) continue; // Strictly type="1" (Auto-Start), NEVER type="0" (Associate-Start)
            String tagSwitch = extractAttr(ATTR_SWITCH_PATTERN, attrs);
            String tagSource = extractAttr(ATTR_SOURCE_PATTERN, attrs);
            boolean isOn = "1".equals(tagSwitch);
            boolean isUserSrc = "1".equals(tagSource);
            if (!foundType1 || isUserSrc || !foundUserSource) {
                foundType1 = true;
                if (isUserSrc) foundUserSource = true;
                type1SwitchOn = isOn;
                matchedDetail = "type=" + tagType + ",source=" + tagSource + ",switch=" + tagSwitch;
            }
        }

        if (totalDynamicTags == 0) {
            return new PolicyDecision(Policy.UNKNOWN, "no_dynamic_tags");
        }
        if (foundType1) {
            return new PolicyDecision(
                    type1SwitchOn ? Policy.ALLOW : Policy.DENY,
                    "coloros_dynamic(" + matchedDetail + ")");
        }

        // Package has no explicit type="1" dynamic record: check OEM static autostart_white_list.txt
        if (!TextUtils.isEmpty(wlTxt)) {
            String[] lines = wlTxt.split("[\\r\\n]+");
            for (String line : lines) {
                if (pkg.equals(line.trim())) {
                    return new PolicyDecision(Policy.ALLOW, "coloros_static_whitelist");
                }
            }
        }
        return new PolicyDecision(Policy.DENY, "coloros_default_off(tags=" + totalDynamicTags + ")");
    }

    private static String extractAttr(Pattern pattern, String attrs) {
        Matcher m = pattern.matcher(attrs);
        return m.find() ? m.group(1) : "";
    }

    public static void appendDiagnosticLog(Context context, String entry) {
        if (context == null || TextUtils.isEmpty(entry)) return;
        try {
            File f = new File(context.getApplicationContext().getFilesDir(), BOOT_LOG_FILE);
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            String newLine = ts + " [pid=" + Process.myPid() + "] " + entry + "\n";
            String existing = "";
            if (f.exists() && f.length() > 0 && f.length() < 4096) {
                byte[] buf = new byte[(int) f.length()];
                try (FileInputStream fis = new FileInputStream(f)) {
                    int n = fis.read(buf);
                    if (n > 0) existing = new String(buf, 0, n, StandardCharsets.UTF_8);
                }
            }
            String combined = existing + newLine;
            String[] lines = combined.split("\n");
            StringBuilder sb = new StringBuilder();
            int start = Math.max(0, lines.length - 12);
            for (int i = start; i < lines.length; i++) {
                if (!lines[i].isEmpty()) {
                    sb.append(lines[i]).append('\n');
                }
            }
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
        } catch (Throwable ignored) {
        }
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

    private static boolean isOplusDevice(Context ctx) {
        String m = (Build.MANUFACTURER + " " + Build.BRAND).toLowerCase(Locale.US);
        if (m.contains("realme") || m.contains("oppo") || m.contains("oneplus") || m.contains("oplus")) {
            return true;
        }
        try {
            ctx.getPackageManager().getPackageInfo("com.oplus.battery", 0);
            return true;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
