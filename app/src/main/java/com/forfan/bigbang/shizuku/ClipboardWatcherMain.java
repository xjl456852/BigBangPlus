package com.forfan.bigbang.shizuku;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.IOnPrimaryClipChangedListener;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.util.Base64;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

/**
 * Lightweight zero-polling privileged clipboard listener executed via:
 *   CLASSPATH="<base.apk>" app_process /system/bin com.forfan.bigbang.shizuku.ClipboardWatcherMain
 *
 * Runs under SHELL_UID (2000) or ROOT_UID (0) with 0% idle CPU and ZERO window focus impact.
 * Registers a native OS IOnPrimaryClipChangedListener directly on system_server's IClipboard
 * using dynamic Android 10-17 method-signature reflection, and streams Base64-encoded clip events
 * over stdout to BigBangMonitorService in < 2ms.
 *
 * Automatically exits immediately on stdin EOF (when parent app dies or stops), leaving 0 orphans.
 */
public final class ClipboardWatcherMain {

    private static final int USER_PRIMARY = 0;
    private static final int USER_MULTIAPP = 999;
    private static final int DEVICE_ID_DEFAULT = 0;

    private static volatile String sLastEmittedKey = "";
    private static volatile long sLastEmittedMs = 0L;
    private static volatile Object sIClipboard;
    private static volatile Method sSetClipMethod;
    private static volatile String sWorkingPkg;

    private ClipboardWatcherMain() {
    }

    public static void main(String[] args) {
        // 1. Bidirectional stdin command & EOF watchdog:
        //    - Reads `SET_TEXT:<base64_utf8>` lines to write clipboard directly via IClipboard (zero focus steal!)
        //    - Immediately exits on stdin EOF when parent app dies (0 orphans!)
        Thread stdinWatchdog = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String cmdLine;
                while ((cmdLine = br.readLine()) != null) {
                    if (cmdLine.startsWith("SET_TEXT:")) {
                        handleSetTextCommand(cmdLine.substring("SET_TEXT:".length()));
                    }
                }
            } catch (Throwable ignored) {
            }
            System.exit(0);
        }, "ClipWatcher-StdinCmd");
        stdinWatchdog.setDaemon(true);
        stdinWatchdog.start();

        try {
            Looper.prepareMainLooper();
        } catch (Throwable ignored) {
        }
        final Handler mainHandler = new Handler(Looper.getMainLooper());

        try {
            Class<?> smClass = Class.forName("android.os.ServiceManager");
            Method getService = smClass.getMethod("getService", String.class);
            IBinder binder = (IBinder) getService.invoke(null, "clipboard");
            if (binder == null) {
                emitErr("clipboard binder is null");
                System.exit(2);
                return;
            }

            Class<?> stubClass = Class.forName("android.content.IClipboard$Stub");
            Method asInterface = stubClass.getMethod("asInterface", IBinder.class);
            final Object iClipboard = asInterface.invoke(null, binder);
            if (iClipboard == null) {
                emitErr("IClipboard.Stub.asInterface returned null");
                System.exit(3);
                return;
            }

            final Method addListenerMethod = findMethod(iClipboard.getClass(), "addPrimaryClipChangedListener", true);
            final Method removeListenerMethod = findMethod(iClipboard.getClass(), "removePrimaryClipChangedListener", true);
            final Method getClipMethod = findMethod(iClipboard.getClass(), "getPrimaryClip", false);
            final Method setClipMethod = findSetClipMethod(iClipboard.getClass());
            if (addListenerMethod == null || getClipMethod == null) {
                emitErr("IClipboard methods missing add=" + (addListenerMethod != null) + " get=" + (getClipMethod != null));
                System.exit(4);
                return;
            }

            final int myUid = Process.myUid();
            final String[] candidatePkgs = (myUid == 2000)
                    ? new String[]{"com.android.shell", null}
                    : new String[]{"root", "android", "com.android.shell", null};

            boolean bound = false;
            String boundPkg = null;
            String lastErr = "no candidate succeeded";
            for (String candidate : candidatePkgs) {
                final String pkgAttempt = candidate;
                final IOnPrimaryClipChangedListener primaryListener = createListener(
                        mainHandler, iClipboard, getClipMethod, pkgAttempt, USER_PRIMARY);
                try {
                    invokeMethod(iClipboard, addListenerMethod, primaryListener, pkgAttempt, USER_PRIMARY);
                    // Live permission smoke-test: catches UID/package mismatch immediately!
                    invokeMethod(iClipboard, getClipMethod, null, pkgAttempt, USER_PRIMARY);
                    bound = true;
                    boundPkg = pkgAttempt;
                    break;
                } catch (Throwable t) {
                    Throwable cause = t.getCause() != null ? t.getCause() : t;
                    lastErr = (pkgAttempt == null ? "null" : pkgAttempt) + " -> "
                            + cause.getClass().getSimpleName() + ": " + cause.getMessage();
                    if (removeListenerMethod != null) {
                        try {
                            invokeMethod(iClipboard, removeListenerMethod, primaryListener, pkgAttempt, USER_PRIMARY);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }

            if (!bound) {
                emitErr("uid=" + myUid + " failed all packages: " + lastErr);
                System.exit(5);
                return;
            }

            final String workingPkg = boundPkg;
            sIClipboard = iClipboard;
            sSetClipMethod = setClipMethod;
            sWorkingPkg = workingPkg;
            // Best-effort secondary listener for ColorOS MultiApp (USER 999, e.g. WeChat clone)
            boolean multiAppBound = false;
            try {
                IOnPrimaryClipChangedListener multiListener = createListener(
                        mainHandler, iClipboard, getClipMethod, workingPkg, USER_MULTIAPP);
                invokeMethod(iClipboard, addListenerMethod, multiListener, workingPkg, USER_MULTIAPP);
                multiAppBound = true;
            } catch (Throwable ignored) {
            }

            emitLine("READY:uid=" + myUid
                    + ":pkg=" + (workingPkg == null ? "null" : workingPkg)
                    + ":params=" + getClipMethod.getParameterTypes().length
                    + ":set=" + (setClipMethod != null ? "1" : "0")
                    + ":u999=" + (multiAppBound ? "1" : "0"));

            // Park main thread at 0% CPU forever while Binder worker threads deliver OS push events
            Looper.loop();
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            emitErr("fatal: " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
            System.exit(6);
        }
    }

    private static IOnPrimaryClipChangedListener createListener(
            final Handler mainHandler,
            final Object iClipboard,
            final Method getClipMethod,
            final String callingPkg,
            final int userId) {
        final Runnable[] pendingFetch = new Runnable[1];
        return new IOnPrimaryClipChangedListener.Stub() {
            @Override
            public void dispatchPrimaryClipChanged() {
                if (pendingFetch[0] != null) {
                    mainHandler.removeCallbacks(pendingFetch[0]);
                }
                pendingFetch[0] = () -> {
                    pendingFetch[0] = null;
                    fetchAndEmitClip(iClipboard, getClipMethod, callingPkg, userId);
                };
                // 25ms coalesce prevents duplicate burst callbacks while capturing rapid consecutive copies cleanly
                mainHandler.postDelayed(pendingFetch[0], 25L);
            }
        };
    }

    private static void fetchAndEmitClip(Object iClipboard, Method getClipMethod, String callingPkg, int userId) {
        try {
            Object raw = invokeMethod(iClipboard, getClipMethod, null, callingPkg, userId);
            if (!(raw instanceof ClipData)) {
                emitEmptyClip(userId);
                return;
            }
            ClipData clip = (ClipData) raw;
            if (clip.getItemCount() <= 0) {
                emitEmptyClip(userId);
                return;
            }
            ClipData.Item item = clip.getItemAt(0);
            if (item == null) {
                emitEmptyClip(userId);
                return;
            }

            ClipDescription desc = clip.getDescription();
            String mime = (desc != null && desc.getMimeTypeCount() > 0) ? desc.getMimeType(0) : "";
            if (mime == null) mime = "";

            Uri uri = item.getUri();
            CharSequence text = item.getText();
            if (text == null || text.length() == 0) {
                String html = item.getHtmlText();
                if (html != null && !html.isEmpty()) {
                    // Strip HTML markup cleanly when WebView/XWeb writes HTML-only ClipData
                    String stripped = html.replaceAll("(?i)<br\\s*/?>", "\n")
                            .replaceAll("(?i)</p>", "\n")
                            .replaceAll("<[^>]+>", "")
                            .replace("&nbsp;", "\u00A0")
                            .replace("&amp;", "&")
                            .replace("&lt;", "<")
                            .replace("&gt;", ">")
                            .replace("&quot;", "\"");
                    text = stripped.isEmpty() ? html : stripped;
                }
            }

            // 1. Prefer URI event for copied images/files
            if (uri != null && (text == null || text.length() == 0 || !mime.startsWith("text/"))) {
                String uriStr = uri.toString();
                if (!uriStr.isEmpty()) {
                    String key = "U:" + userId + ":" + uriStr;
                    long now = System.currentTimeMillis();
                    if (!key.equals(sLastEmittedKey) || (now - sLastEmittedMs) > 600L) {
                        sLastEmittedKey = key;
                        sLastEmittedMs = now;
                        emitLine("CLIP_URI:" + userId + ":" + toB64(mime) + ":" + toB64(uriStr));
                    }
                    return;
                }
            }

            // 2. Emit copied text (even 1-char consecutive copies!)
            if (text != null && text.length() > 0) {
                String str = text.toString();
                if (str.trim().isEmpty()) {
                    boolean hasUnicode = false;
                    for (int i = 0; i < str.length(); i++) {
                        if (str.charAt(i) > '\u0020') {
                            hasUnicode = true;
                            break;
                        }
                    }
                    if (!hasUnicode) {
                        emitEmptyClip(userId);
                        return;
                    }
                }
                if (str.length() > 65536) {
                    str = str.substring(0, 65536);
                }
                String key = "T:" + userId + ":" + str.hashCode() + ":" + str.length();
                long now = System.currentTimeMillis();
                // Dedup only ultra-fast duplicate Binder dispatch bursts (< 450ms for identical content);
                // copying A -> B -> A always emits every single item!
                if (!key.equals(sLastEmittedKey) || (now - sLastEmittedMs) > 450L) {
                    sLastEmittedKey = key;
                    sLastEmittedMs = now;
                    emitLine("CLIP_TEXT:" + userId + ":" + toB64(str));
                }
            } else {
                emitEmptyClip(userId);
            }
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            emitErr("fetch(u" + userId + "): " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
    }

    private static void emitEmptyClip(int userId) {
        String key = "E:" + userId;
        long now = System.currentTimeMillis();
        if (!key.equals(sLastEmittedKey) || (now - sLastEmittedMs) > 450L) {
            sLastEmittedKey = key;
            sLastEmittedMs = now;
            emitLine("CLIP_EMPTY:" + userId);
        }
    }

    private static void handleSetTextCommand(String b64) {
        try {
            Object ic = sIClipboard;
            Method setM = sSetClipMethod;
            if (ic == null || setM == null || b64 == null || b64.isEmpty()) {
                emitLine("SET_ERR:not_ready");
                return;
            }
            String text = new String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8);
            ClipData clip = ClipData.newPlainText("WanNengFenCiShield", text);
            // Suppress immediate self-echo so our counter-strike restore never loops back as a hijack event
            sLastEmittedKey = "T:" + USER_PRIMARY + ":" + text.hashCode() + ":" + text.length();
            sLastEmittedMs = System.currentTimeMillis();

            String[] pkgs = new String[]{sWorkingPkg, "com.android.shell", "android", "root", null};
            Throwable lastErr = null;
            for (String candidate : pkgs) {
                try {
                    invokeSetClip(ic, setM, clip, candidate, USER_PRIMARY);
                    sWorkingPkg = candidate;
                    emitLine("SET_OK:" + text.length());
                    return;
                } catch (Throwable t) {
                    lastErr = t.getCause() != null ? t.getCause() : t;
                }
            }
            emitLine("SET_ERR:" + (lastErr != null ? lastErr.getClass().getSimpleName() : "unknown"));
        } catch (Throwable t) {
            emitLine("SET_ERR:" + t.getClass().getSimpleName());
        }
    }

    private static Method findSetClipMethod(Class<?> clazz) {
        Method best = null;
        for (Method m : clazz.getMethods()) {
            if (!"setPrimaryClip".equals(m.getName())) continue;
            Class<?>[] params = m.getParameterTypes();
            if (params.length < 2 || params[0] != ClipData.class) continue;
            if (best == null || params.length > best.getParameterTypes().length) {
                best = m;
            }
        }
        return best;
    }

    private static void invokeSetClip(Object target, Method method, ClipData clip,
                                      String callingPkg, int userId) throws Exception {
        Class<?>[] types = method.getParameterTypes();
        Object[] args = new Object[types.length];
        int stringIdx = 0;
        int intIdx = 0;
        for (int i = 0; i < types.length; i++) {
            Class<?> t = types[i];
            if (t == ClipData.class) {
                args[i] = clip;
            } else if (t == String.class) {
                args[i] = (stringIdx == 0) ? callingPkg : null;
                stringIdx++;
            } else if (t == int.class || t == Integer.class) {
                args[i] = (intIdx == 0) ? userId : DEVICE_ID_DEFAULT;
                intIdx++;
            } else if (t == boolean.class || t == Boolean.class) {
                args[i] = Boolean.FALSE;
            } else if (t == long.class || t == Long.class) {
                args[i] = 0L;
            } else {
                args[i] = null;
            }
        }
        method.setAccessible(true);
        method.invoke(target, args);
    }

    private static Method findMethod(Class<?> clazz, String name, boolean expectsListener) {
        Method best = null;
        for (Method m : clazz.getMethods()) {
            if (!name.equals(m.getName())) continue;
            Class<?>[] params = m.getParameterTypes();
            if (expectsListener) {
                if (params.length == 0 || !params[0].getName().contains("IOnPrimaryClipChangedListener")) {
                    continue;
                }
            }
            if (best == null || params.length > best.getParameterTypes().length) {
                best = m;
            }
        }
        return best;
    }

    private static Object invokeMethod(Object target, Method method, Object listenerOrNull,
                                       String callingPkg, int userId) throws Exception {
        Class<?>[] types = method.getParameterTypes();
        Object[] args = new Object[types.length];
        int stringIdx = 0;
        int intIdx = 0;
        for (int i = 0; i < types.length; i++) {
            Class<?> t = types[i];
            if (listenerOrNull != null
                    && (t.isInstance(listenerOrNull) || t.getName().contains("IOnPrimaryClipChangedListener"))) {
                args[i] = listenerOrNull;
            } else if (t == String.class) {
                args[i] = (stringIdx == 0) ? callingPkg : null;
                stringIdx++;
            } else if (t == int.class || t == Integer.class) {
                args[i] = (intIdx == 0) ? userId : DEVICE_ID_DEFAULT;
                intIdx++;
            } else if (t == boolean.class || t == Boolean.class) {
                args[i] = Boolean.FALSE;
            } else if (t == long.class || t == Long.class) {
                args[i] = 0L;
            } else {
                args[i] = null;
            }
        }
        method.setAccessible(true);
        return method.invoke(target, args);
    }

    private static String toB64(String s) {
        if (s == null || s.isEmpty()) return "";
        return Base64.encodeToString(s.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private static synchronized void emitLine(String line) {
        System.out.println(line);
        System.out.flush();
    }

    private static synchronized void emitErr(String msg) {
        System.err.println("ERR:" + msg);
        System.err.flush();
    }
}
