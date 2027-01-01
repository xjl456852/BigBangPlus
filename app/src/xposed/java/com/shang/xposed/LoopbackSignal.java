package com.shang.xposed;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Cross-user loopback signal channel (127.0.0.1 UDP).
 *
 * Why: inside ColorOS / MIUI system clones (USER 999 "微信1"), the hooked app process can NOT reach
 * USER 0 through broadcasts (user-isolated) and AccessibilityManager.isEnabled() is false whenever
 * USER 999 has no accessibility service enabled (e.g. right after the clone is deleted & recreated).
 * The loopback interface, however, is shared by all Android users, needs no root, no extra install
 * inside USER 999 and no shell command. Only tiny non-sensitive control signals are sent:
 *   BBP1|DTAP|<pkg>|<userId>       -> open quick history overlay in USER 0
 *   BBP1|PACK|<reqId>|<method>     -> direct-paste ACK (prevents fallback double paste)
 */
public final class LoopbackSignal {

    public static final int PORT = 47231;
    public static final String MAGIC = "BBP1";
    public static final String TYPE_DOUBLE_TAP = "DTAP";
    public static final String TYPE_PASTE_ACK = "PACK";
    public static final String TYPE_EDIT_ACK = "EACK";

    private static final ExecutorService SENDER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BBP-LoopbackSignal");
        t.setDaemon(true);
        return t;
    });

    private LoopbackSignal() {
    }

    public static void sendDoubleTap(String pkg, int userId) {
        send(MAGIC + "|" + TYPE_DOUBLE_TAP + "|" + safe(pkg) + "|" + userId);
    }

    public static void sendPasteAck(long reqId, String method) {
        if (reqId <= 0L) return;
        send(MAGIC + "|" + TYPE_PASTE_ACK + "|" + reqId + "|" + safe(method));
    }

    public static void sendEditAck(long reqId, boolean success, String method) {
        if (reqId <= 0L) return;
        send(MAGIC + "|" + TYPE_EDIT_ACK + "|" + reqId + "|" + (success ? "1" : "0") + "|" + safe(method));
    }

    private static String safe(String s) {
        if (s == null) return "";
        String v = s.replace("|", "").replace("\n", "").replace("\r", "");
        return v.length() > 120 ? v.substring(0, 120) : v;
    }

    private static void send(final String payload) {
        try {
            // Never touch network on the host app's main thread (StrictMode NetworkOnMainThreadException)
            SENDER.execute(() -> {
                DatagramSocket socket = null;
                try {
                    byte[] data = payload.getBytes(StandardCharsets.UTF_8);
                    socket = new DatagramSocket();
                    socket.send(new DatagramPacket(data, data.length,
                            InetAddress.getByName("127.0.0.1"), PORT));
                } catch (Throwable ignored) {
                } finally {
                    if (socket != null) {
                        try {
                            socket.close();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }
}
