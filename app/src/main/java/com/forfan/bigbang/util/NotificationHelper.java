package com.forfan.bigbang.util;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.os.Build;
import android.view.WindowManager;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.forfan.bigbang.R;

/**
 * Android 8 - Android 17 compatibility helpers for Notifications, BroadcastReceivers,
 * PendingIntents, and Overlay windows.
 */
public final class NotificationHelper {
    public static final String CHANNEL_SERVICE = "bigbang_service_channel";
    public static final String CHANNEL_CAPTURE = "bigbang_capture_channel";
    public static final String CHANNEL_EXPORT = "bigbang_export_channel";

    private NotificationHelper() {
    }

    public static void ensureChannels(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context == null) {
            return;
        }
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }

        NotificationChannel serviceChannel = new NotificationChannel(
                CHANNEL_SERVICE,
                "BigBang 常驻服务",
                NotificationManager.IMPORTANCE_LOW
        );
        serviceChannel.setDescription("BigBang 通知栏快捷开关与常驻保活");
        serviceChannel.setShowBadge(false);
        nm.createNotificationChannel(serviceChannel);

        NotificationChannel captureChannel = new NotificationChannel(
                CHANNEL_CAPTURE,
                "BigBang 截屏与文字采集",
                NotificationManager.IMPORTANCE_LOW
        );
        captureChannel.setDescription("用于屏幕截取与离线 OCR 文字识别");
        captureChannel.setShowBadge(false);
        nm.createNotificationChannel(captureChannel);

        NotificationChannel exportChannel = new NotificationChannel(
                CHANNEL_EXPORT,
                "BigBang 归档与导出",
                NotificationManager.IMPORTANCE_DEFAULT
        );
        exportChannel.setDescription("文本采集导出完成通知");
        nm.createNotificationChannel(exportChannel);
    }

    public static Notification buildSimpleForegroundNotification(
            Context context, String channelId, String title, String content) {
        ensureChannels(context);
        return new NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(content)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }

    public static int immutablePendingIntentFlags(int baseFlags) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return baseFlags | PendingIntent.FLAG_IMMUTABLE;
        }
        return baseFlags;
    }

    public static void registerReceiverCompat(
            Context context, BroadcastReceiver receiver, IntentFilter filter, boolean exported) {
        if (context == null || receiver == null || filter == null) {
            return;
        }
        int flags = exported ? ContextCompat.RECEIVER_EXPORTED : ContextCompat.RECEIVER_NOT_EXPORTED;
        ContextCompat.registerReceiver(context, receiver, filter, flags);
    }

    public static int getOverlayWindowType() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        }
        return WindowManager.LayoutParams.TYPE_PHONE;
    }
}
