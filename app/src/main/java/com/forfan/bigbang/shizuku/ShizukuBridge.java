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

    private ShizukuBridge() {
    }

    public static boolean isShizukuRunning() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable e) {
            return false;
        }
    }

    public static boolean isPermissionGranted() {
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

    public static void requestPermission() {
        try {
            if (Shizuku.pingBinder() && !Shizuku.isPreV11()) {
                Shizuku.requestPermission(REQUEST_CODE_SHIZUKU);
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    public static String getStatusText() {
        if (!isShizukuRunning()) {
            return "未启动（请在 Shizuku 中启动服务）";
        }
        if (!isPermissionGranted()) {
            return "已运行，待授权";
        }
        return "已连接并授权（UID=" + safeGetUid() + "）";
    }

    private static int safeGetUid() {
        try {
            return Shizuku.getUid();
        } catch (Throwable e) {
            return -1;
        }
    }

    private static Process execShizukuCommand(String[] cmd) throws Exception {
        Method newProcess = Shizuku.class.getDeclaredMethod(
                "newProcess", String[].class, String[].class, String.class);
        newProcess.setAccessible(true);
        return (ShizukuRemoteProcess) newProcess.invoke(null, cmd, null, null);
    }

    public static String runShellForText(String shellCommand) throws Exception {
        if (!isPermissionGranted()) {
            throw new IllegalStateException("Shizuku 未授权");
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
            process = execShizukuCommand(new String[]{"sh", "-c", "screencap -p 2>/dev/null"});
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
            // 1. Unlock Android 13-17 "Restricted Settings", Overlay, and Background Clipboard Read (both package & uid ops)
            try {
                runShellForText(
                        "appops set " + pkg + " ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1 || true; "
                                + "appops set --uid " + pkg + " ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1 || true; "
                                + "appops set " + pkg + " SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || true; "
                                + "appops set --uid " + pkg + " SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || true; "
                                + "appops set " + pkg + " READ_CLIPBOARD_IN_BACKGROUND allow >/dev/null 2>&1 || true; "
                                + "appops set --uid " + pkg + " READ_CLIPBOARD_IN_BACKGROUND allow >/dev/null 2>&1 || true");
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
                            + "appops set " + pkg + " READ_CLIPBOARD_IN_BACKGROUND allow >/dev/null 2>&1 || true; "
                            + "appops set --uid " + pkg + " READ_CLIPBOARD_IN_BACKGROUND allow >/dev/null 2>&1 || true");
            return true;
        } catch (Throwable e) {
            return false;
        }
    }
}
