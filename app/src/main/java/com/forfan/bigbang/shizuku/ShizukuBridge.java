package com.forfan.bigbang.shizuku;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.text.TextUtils;
import android.util.Xml;

import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.copy.CopyNode;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuRemoteProcess;

/**
 * Shizuku Shell Bridge for No-Root Android 17 devices.
 * Provides:
 * 1. uiautomator dump XML parsing (bypasses apps that block normal AccessibilityServices)
 * 2. Silent screencap -p capture for local Offline Chinese OCR
 * 3. Accessibility service keep-alive without Root (replaces legacy 'su' shell)
 */
public final class ShizukuBridge {
    public static final int REQUEST_CODE_SHIZUKU = 9001;
    private static final Pattern BOUNDS_PATTERN = Pattern.compile("\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]");

    // Cached Root (SukiSU / KernelSU / Magisk) detection state
    private static volatile int sRootState = -1; // -1=unchecked, 0=no root, 1=root granted
    private static volatile long sLastRootCheckMs = 0L;

    private ShizukuBridge() {
    }

    public static boolean isRootGranted() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (sRootState >= 0 && (now - sLastRootCheckMs) < 30_000L) {
            return sRootState == 1;
        }
        // Never block the Android Main UI thread running 'su -c id'
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            new Thread(ShizukuBridge::checkRootSync, "BigBang-RootProbe").start();
            return sRootState == 1;
        }
        return checkRootSync();
    }

    public static boolean checkRootSync() {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "id"});
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream is = p.getInputStream()) {
                byte[] buf = new byte[512];
                int n;
                while ((n = is.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
            }
            p.waitFor();
            String res = out.toString("UTF-8");
            boolean ok = res.contains("uid=0");
            sRootState = ok ? 1 : 0;
            sLastRootCheckMs = android.os.SystemClock.elapsedRealtime();
            return ok;
        } catch (Throwable ignored) {
            sRootState = 0;
            sLastRootCheckMs = android.os.SystemClock.elapsedRealtime();
            return false;
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static void invalidateRootCache() {
        sRootState = -1;
        sLastRootCheckMs = 0L;
    }

    public static boolean isShizukuRunning() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable e) {
            return false;
        }
    }

    public static boolean isShizukuOnlyGranted() {
        try {
            if (!Shizuku.pingBinder()) {
                return false;
            }
            if (Shizuku.isPreV11()) {
                return false;
            }
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable e) {
            return false;
        }
    }

    public static boolean isPermissionGranted() {
        if (sRootState == 1) {
            return true;
        }
        if (isShizukuOnlyGranted()) {
            return true;
        }
        return isRootGranted();
    }

    public static void requestPermission() {
        if (checkRootSync()) {
            return;
        }
        try {
            if (Shizuku.pingBinder() && !Shizuku.isPreV11()) {
                Shizuku.requestPermission(REQUEST_CODE_SHIZUKU);
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    public static String getStatusText() {
        boolean root = isRootGranted();
        boolean shizuku = isShizukuOnlyGranted();
        if (root && shizuku) {
            return "Root (UID=0) + Shizuku 双满血";
        }
        if (root) {
            return "Root 已授权（UID=0 · SukiSU/Magisk 满血）";
        }
        if (shizuku) {
            return "Shizuku 已授权（UID=" + safeGetUid() + "）";
        }
        if (isShizukuRunning()) {
            return "Shizuku 运行中，待授权（或授予 Root）";
        }
        return "待授权（支持 Root su 或 Shizuku）";
    }

    public static int getShizukuUid() {
        return safeGetUid();
    }

    private static int safeGetUid() {
        try {
            return Shizuku.getUid();
        } catch (Throwable e) {
            return -1;
        }
    }

    public static Process spawnShizukuProcess(String shellCommand) throws Exception {
        if (!isShizukuOnlyGranted()) {
            throw new IllegalStateException("Shizuku 未授权");
        }
        return execShizukuCommand(new String[]{"sh", "-c", shellCommand});
    }

    private static Process execShizukuCommand(String[] cmd) throws Exception {
        Method newProcess = Shizuku.class.getDeclaredMethod(
                "newProcess", String[].class, String[].class, String.class);
        newProcess.setAccessible(true);
        return (ShizukuRemoteProcess) newProcess.invoke(null, cmd, null, null);
    }

    public static String runShellForText(String shellCommand) throws Exception {
        if (isRootGranted()) {
            Process process = null;
            try {
                process = Runtime.getRuntime().exec(new String[]{"su", "-c", shellCommand});
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (InputStream is = process.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int len;
                    while ((len = is.read(buf)) != -1) {
                        out.write(buf, 0, len);
                    }
                }
                process.waitFor();
                return out.toString("UTF-8");
            } finally {
                if (process != null) {
                    try {
                        process.destroy();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (!isShizukuOnlyGranted()) {
            throw new IllegalStateException("Root 与 Shizuku 均未授权");
        }
        Process process = execShizukuCommand(new String[]{"sh", "-c", shellCommand});
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream is = process.getInputStream()) {
            byte[] buf = new byte[8192];
            int len;
            while ((len = is.read(buf)) != -1) {
                out.write(buf, 0, len);
            }
        }
        process.waitFor();
        return out.toString("UTF-8");
    }

    public static boolean captureScreenToFile(File outFile) {
        if (!isPermissionGranted() || outFile == null) {
            return false;
        }
        Process process = null;
        try {
            if (isRootGranted()) {
                // Root screencap bypasses FLAG_SECURE in banking/enterprise/DRM screens!
                process = Runtime.getRuntime().exec(new String[]{"su", "-c", "screencap -p 2>/dev/null"});
            } else {
                process = execShizukuCommand(new String[]{"sh", "-c", "screencap -p 2>/dev/null"});
            }
            try (InputStream is = process.getInputStream();
                 FileOutputStream fos = new FileOutputStream(outFile)) {
                byte[] buf = new byte[16384];
                int len;
                long total = 0;
                while ((len = is.read(buf)) != -1) {
                    fos.write(buf, 0, len);
                    total += len;
                }
                fos.flush();
                process.waitFor();
                return total > 1024;
            }
        } catch (Throwable e) {
            e.printStackTrace();
            return false;
        } finally {
            if (process != null) {
                try {
                    process.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Streams any Root/Shizuku-readable file directly into a Java-created destination file.
     * Unlike `su -c "cp src dst"`, the destination file is created natively by our own app UID
     * and SELinux MCS context — preventing FileProvider / WeChat "获取资源失败" permission denials!
     */
    public static boolean streamFileViaShell(String srcPath, File dstFile) {
        if (!isPermissionGranted() || TextUtils.isEmpty(srcPath) || dstFile == null) {
            return false;
        }
        String escaped = srcPath.replace("'", "'\\''");
        String cmd = "cat '" + escaped + "' 2>/dev/null";
        Process process = null;
        try {
            if (isRootGranted()) {
                process = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            } else if (isShizukuOnlyGranted()) {
                process = execShizukuCommand(new String[]{"sh", "-c", cmd});
            } else {
                return false;
            }
            File parent = dstFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            try (InputStream is = process.getInputStream();
                 FileOutputStream fos = new FileOutputStream(dstFile)) {
                byte[] buf = new byte[32768];
                int len;
                long total = 0;
                while ((len = is.read(buf)) != -1) {
                    fos.write(buf, 0, len);
                    total += len;
                }
                fos.flush();
                process.waitFor();
                return total > 0 && dstFile.exists() && dstFile.length() > 0;
            }
        } catch (Throwable e) {
            return false;
        } finally {
            if (process != null) {
                try {
                    process.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Dumps current screen UI hierarchy via Shizuku uiautomator and extracts visible text nodes.
     */
    public static ArrayList<CopyNode> dumpUiNodes() throws Exception {
        String xml = runShellForText(
                "rm -f /data/local/tmp/bigbang_ui.xml; " +
                "(uiautomator dump /data/local/tmp/bigbang_ui.xml >/dev/null 2>&1 || uiautomator dump --compressed /data/local/tmp/bigbang_ui.xml >/dev/null 2>&1) && " +
                "cat /data/local/tmp/bigbang_ui.xml");
        ArrayList<CopyNode> result = new ArrayList<>();
        if (TextUtils.isEmpty(xml) || !xml.contains("<hierarchy")) {
            return result;
        }
        int startIdx = xml.indexOf("<?xml");
        if (startIdx < 0) {
            startIdx = xml.indexOf("<hierarchy");
        }
        if (startIdx > 0) {
            xml = xml.substring(startIdx);
        }

        XmlPullParser parser = Xml.newPullParser();
        parser.setInput(new StringReader(xml));
        int eventType = parser.getEventType();
        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.START_TAG && "node".equals(parser.getName())) {
                String text = parser.getAttributeValue(null, "text");
                String desc = parser.getAttributeValue(null, "content-desc");
                String boundsStr = parser.getAttributeValue(null, "bounds");
                String pkg = parser.getAttributeValue(null, "package");
                // Skip WanNengFenCi's own overlay and SystemUI status/nav bars
                if (!"com.xjl.bigbangplus".equals(pkg) && !"com.android.systemui".equals(pkg)) {
                    String content = !TextUtils.isEmpty(text) ? text.trim()
                            : (!TextUtils.isEmpty(desc) ? desc.trim() : "");
                    if (!content.isEmpty()) {
                        Rect rect = parseBounds(boundsStr);
                        result.add(new CopyNode(rect, content));
                    }
                }
            }
            eventType = parser.next();
        }
        return result;
    }

    public static List<String> dumpUiTexts() throws Exception {
        ArrayList<CopyNode> nodes = dumpUiNodes();
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (CopyNode node : nodes) {
            if (node != null && !TextUtils.isEmpty(node.getContent())) {
                unique.add(node.getContent().trim());
            }
        }
        return new ArrayList<>(unique);
    }

    private static Rect parseBounds(String boundsStr) {
        if (!TextUtils.isEmpty(boundsStr)) {
            Matcher m = BOUNDS_PATTERN.matcher(boundsStr);
            if (m.find()) {
                try {
                    return new Rect(
                            Integer.parseInt(m.group(1)),
                            Integer.parseInt(m.group(2)),
                            Integer.parseInt(m.group(3)),
                            Integer.parseInt(m.group(4))
                    );
                } catch (Throwable ignored) {
                }
            }
        }
        return new Rect(0, 0, 100, 100);
    }

    /**
     * Grants Restricted Settings, Overlay (SYSTEM_ALERT_WINDOW), and enables BigBangPlus
     * AccessibilityService via Shizuku in one shot (works cleanly on Android 13-17 without Root!).
     */
    public static boolean enableAccessibilityViaShizuku(Context context) {
        if (!isPermissionGranted() || context == null) {
            return false;
        }
        try {
            String pkg = context.getPackageName();
            // 1. Unlock Android 13-17 "Restricted Settings", Overlay & Background Clipboard Read
            //    NOTE: NEVER override BOOT_COMPLETED, RUN_ANY_IN_BACKGROUND, or deviceidle whitelist so
            //    ColorOS / Android System Auto-Start & Battery settings are 100% respected!
            try {
                runShellForText(
                        "appops set " + pkg + " ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1 || true; "
                                + "appops set --uid " + pkg + " ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1 || true; "
                                + "appops set " + pkg + " SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || true; "
                                + "appops set --uid " + pkg + " SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || true; "
                                + "appops set " + pkg + " READ_CLIPBOARD allow >/dev/null 2>&1 || true; "
                                + "appops set --uid " + pkg + " READ_CLIPBOARD allow >/dev/null 2>&1 || true; "
                                + "appops set " + pkg + " WRITE_CLIPBOARD allow >/dev/null 2>&1 || true; "
                                + "appops set --uid " + pkg + " WRITE_CLIPBOARD allow >/dev/null 2>&1 || true; "
                                + "appops set " + pkg + " AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore >/dev/null 2>&1 || true");
            } catch (Throwable ignored) {
            }
            // 2. Enable (or force-rebind if already listed but unbound) AccessibilityService cleanly
            String service = pkg + "/" + BigBangMonitorService.class.getCanonicalName();
            String rawCurrent = runShellForText("settings get secure enabled_accessibility_services");
            String current = rawCurrent == null ? "" : rawCurrent.replaceAll("[\\r\\n\\s]+", "");
            if ("null".equalsIgnoreCase(current)) {
                current = "";
            }
            List<String> services = new ArrayList<>();
            if (!TextUtils.isEmpty(current)) {
                for (String part : current.split(":")) {
                    String trimmed = part.trim();
                    if (!trimmed.isEmpty() && !services.contains(trimmed)) {
                        services.add(trimmed);
                    }
                }
            }
            boolean alreadyListed = services.contains(service);
            if (alreadyListed && !BigBangMonitorService.isServiceRunning()) {
                // Force SettingsProvider change event so Android 13-17 AccessibilityManagerService re-binds immediately!
                List<String> without = new ArrayList<>(services);
                without.remove(service);
                String withoutStr = TextUtils.join(":", without);
                runShellForText("settings put secure enabled_accessibility_services \"" + withoutStr + "\"");
                try {
                    Thread.sleep(260);
                } catch (InterruptedException ignored) {
                }
            }
            if (!alreadyListed) {
                services.add(service);
            }
            String finalList = TextUtils.join(":", services);
            runShellForText("settings put secure enabled_accessibility_services \"" + finalList + "\" && settings put secure accessibility_enabled 1");
            return true;
        } catch (Throwable e) {
            e.printStackTrace();
            return false;
        }
    }

    /**
     * Grants SYSTEM_ALERT_WINDOW (floating overlay) + Restricted Settings directly via Shizuku.
     */
    public static boolean grantOverlayViaShizuku(Context context) {
        if (!isPermissionGranted() || context == null) {
            return false;
        }
        try {
            String pkg = context.getPackageName();
            runShellForText(
                    "appops set " + pkg + " ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1 || true; "
                            + "appops set --uid " + pkg + " ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1 || true; "
                            + "appops set " + pkg + " SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || true; "
                            + "appops set --uid " + pkg + " SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || true; "
                            + "appops set " + pkg + " READ_CLIPBOARD allow >/dev/null 2>&1 || true; "
                            + "appops set --uid " + pkg + " READ_CLIPBOARD allow >/dev/null 2>&1 || true; "
                            + "appops set " + pkg + " WRITE_CLIPBOARD allow >/dev/null 2>&1 || true; "
                            + "appops set --uid " + pkg + " WRITE_CLIPBOARD allow >/dev/null 2>&1 || true");
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * One-time cleanup on upgrade to v2.10.20: restores BOOT_COMPLETED, START_FOREGROUND,
     * RUN_IN_BACKGROUND & RUN_ANY_IN_BACKGROUND appops back to system default so ColorOS / Android
     * System Auto-Start OFF/ON works faithfully.
     */
    public static void resetLegacyBootAppOpToDefault(Context context) {
        if (!isPermissionGranted() || context == null) {
            return;
        }
        try {
            String pkg = context.getPackageName();
            runShellForText(
                    "appops set " + pkg + " BOOT_COMPLETED default >/dev/null 2>&1 || true; "
                            + "appops set --uid " + pkg + " BOOT_COMPLETED default >/dev/null 2>&1 || true; "
                            + "appops set " + pkg + " START_FOREGROUND default >/dev/null 2>&1 || true; "
                            + "appops set --uid " + pkg + " START_FOREGROUND default >/dev/null 2>&1 || true; "
                            + "appops set " + pkg + " RUN_IN_BACKGROUND default >/dev/null 2>&1 || true; "
                            + "appops set --uid " + pkg + " RUN_IN_BACKGROUND default >/dev/null 2>&1 || true; "
                            + "appops set " + pkg + " RUN_ANY_IN_BACKGROUND default >/dev/null 2>&1 || true; "
                            + "appops set --uid " + pkg + " RUN_ANY_IN_BACKGROUND default >/dev/null 2>&1 || true");
        } catch (Throwable ignored) {
        }
    }
}
