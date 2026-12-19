package com.forfan.bigbang.component.service;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.forfan.bigbang.util.NotificationHelper;

/**
 * Foreground service with mediaProjection type required by Android 10 - Android 17
 * before calling MediaProjectionManager.getMediaProjection().
 */
public class MediaProjectionForegroundService extends Service {
    private static final int NOTIFICATION_ID = 20021;
    private static volatile boolean sRunning = false;

    public static boolean isRunning() {
        return sRunning;
    }

    public static void start(Context context) {
        Intent intent = new Intent(context, MediaProjectionForegroundService.class);
        ContextCompat.startForegroundService(context, intent);
    }

    public static void stop(Context context) {
        Intent intent = new Intent(context, MediaProjectionForegroundService.class);
        context.stopService(intent);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification notification = NotificationHelper.buildSimpleForegroundNotification(
                this,
                NotificationHelper.CHANNEL_CAPTURE,
                "BigBang 屏幕文字截取",
                "正在准备屏幕截取以进行离线文字识别"
        );
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        sRunning = true;
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        sRunning = false;
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
