package com.forfan.bigbang.component.service;

import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import com.shang.xposed.LoopbackSignal;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * USER 0 receiver of the cross-user loopback signal channel. A single thread blocked in receive()
 * (0% CPU while idle). Only binds 127.0.0.1, only accepts the two tiny control signals and rate-limits
 * them, so it can never be used to inject history content or read anything.
 */
final class LoopbackSignalServer {

    interface Callback {
        void onDoubleTap(String pkg, int userId);

        void onPasteAck(long reqId, String method);

        void onEditAck(long reqId, boolean success, String method);
    }

    private static final String TAG = "LoopbackSignalServer";

    private final Callback mCallback;
    private volatile DatagramSocket mSocket;
    private volatile boolean mRunning;
    private long mLastDoubleTapMs;

    LoopbackSignalServer(Callback callback) {
        mCallback = callback;
    }

    synchronized void start() {
        if (mRunning) return;
        mRunning = true;
        Thread t = new Thread(this::loop, "BBP-LoopbackServer");
        t.setDaemon(true);
        t.start();
    }

    synchronized void stop() {
        mRunning = false;
        DatagramSocket s = mSocket;
        mSocket = null;
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void loop() {
        int failures = 0;
        while (mRunning) {
            DatagramSocket socket = null;
            try {
                socket = new DatagramSocket(null);
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), LoopbackSignal.PORT));
                mSocket = socket;
                failures = 0;
                byte[] buf = new byte[512];
                while (mRunning) {
                    DatagramPacket packet = new DatagramPacket(buf, buf.length);
                    socket.receive(packet);
                    InetAddress from = packet.getAddress();
                    if (from == null || !from.isLoopbackAddress()) continue;
                    handle(new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8));
                }
            } catch (Throwable e) {
                if (!mRunning) break;
                failures++;
                Log.w(TAG, "loopback bind/receive failed: " + e.getMessage());
            } finally {
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (failures > 5) break;
            SystemClock.sleep(Math.min(30_000L, 2_000L * failures));
        }
        mRunning = false;
    }

    private void handle(String msg) {
        if (TextUtils.isEmpty(msg)) return;
        String[] parts = msg.split("\\|", -1);
        if (parts.length < 4 || !LoopbackSignal.MAGIC.equals(parts[0])) return;
        try {
            if (LoopbackSignal.TYPE_DOUBLE_TAP.equals(parts[1])) {
                long now = SystemClock.elapsedRealtime();
                if (now - mLastDoubleTapMs < 300L) return; // rate-limit
                mLastDoubleTapMs = now;
                String pkg = parts[2];
                if (TextUtils.isEmpty(pkg)) return;
                int userId = Integer.parseInt(parts[3].trim());
                mCallback.onDoubleTap(pkg, userId);
            } else if (LoopbackSignal.TYPE_PASTE_ACK.equals(parts[1])) {
                long reqId = Long.parseLong(parts[2].trim());
                mCallback.onPasteAck(reqId, parts[3]);
            } else if (LoopbackSignal.TYPE_EDIT_ACK.equals(parts[1]) && parts.length >= 5) {
                long reqId = Long.parseLong(parts[2].trim());
                boolean ok = "1".equals(parts[3].trim());
                mCallback.onEditAck(reqId, ok, parts[4]);
            }
        } catch (Throwable ignored) {
        }
    }
}
