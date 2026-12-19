package com.forfan.bigbang.component.service;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.view.View;
import android.widget.RemoteViews;

import androidx.core.app.NotificationCompat;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.SplashActivity;
import com.forfan.bigbang.component.activity.screen.ScreenCaptureActivity;
import com.forfan.bigbang.component.activity.setting.SettingActivity;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.NotificationHelper;
import com.shang.commonjar.contentProvider.SPHelper;

public class BigbangNotification {

    public static final String SEARCH_ACTION = "show_search_action";

    private Notification notification;
    private NotificationManager notificationManager;
    private Context mContext;
    private RemoteViews contentView;

    public BigbangNotification(Context context) {
        try {
            this.mContext = context;
            NotificationHelper.ensureChannels(context);
            initNotification();
        } catch (Throwable ex) {
            ex.printStackTrace();
        }
    }

    private void initNotification() {
        try {
            PendingIntent contentPendingIntent = createPendingIntent(mContext, SettingActivity.class);
            notificationManager = (NotificationManager) this.mContext.getSystemService(Context.NOTIFICATION_SERVICE);
            createNotification(contentPendingIntent);
            notification.flags |= Notification.FLAG_ONGOING_EVENT;
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private void createNotification(PendingIntent contentIntent) {
        setContetView();
        NotificationCompat.Builder mNotifyBuilder =
                new NotificationCompat.Builder(mContext, NotificationHelper.CHANNEL_SERVICE);
        notification = mNotifyBuilder
                .setContentTitle(mContext.getString(R.string.app_name))
                .setContentText("BigBang 正在运行，点击进入设置")
                .setWhen(0)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOngoing(true)
                .setContentIntent(contentIntent)
                .setCustomContentView(contentView)
                .build();
    }

    public void setContetView() {
        contentView = new RemoteViews(mContext.getPackageName(), R.layout.notification_trans);

        boolean isRun = SPHelper.getBoolean(ConstantUtil.TOTAL_SWITCH, true);
        boolean clipborad = SPHelper.getBoolean(ConstantUtil.MONITOR_CLIP_BOARD, true);
        boolean click = SPHelper.getBoolean(ConstantUtil.MONITOR_CLICK, true);

        String totalSwitch = !isRun ? mContext.getString(R.string.notify_total_switch_off) : mContext.getString(R.string.notify_total_switch_on);
        String monitorClick = !click ? mContext.getString(R.string.notify_monitor_click_off) : mContext.getString(R.string.notify_monitor_click_on);
        String monitorClipboard = !clipborad ? mContext.getString(R.string.notify_monitor_clipboard_off) : mContext.getString(R.string.notify_monitor_clipboard_on);

        int totalSwitccRes = !isRun ? R.drawable.notify_off : R.drawable.notify_on;
        int monitorClickRes = !click ? R.drawable.notify_click_off : R.drawable.notify_click_on;
        int monitorClipboardRes = !clipborad ? R.drawable.notify_clipboare_off : R.drawable.notify_clipboard_on;

        int totalSwitccColor = !isRun ? R.color.text_color_notify : R.color.colorPrimary;
        int monitorClickColor = !click ? R.color.text_color_notify : R.color.colorPrimary;
        int monitorClipboardColor = !clipborad ? R.color.text_color_notify : R.color.colorPrimary;

        try {
            contentView.setViewVisibility(R.id.total_switch, View.VISIBLE);
            contentView.setOnClickPendingIntent(R.id.total_switch, createPendingIntent(mContext.getPackageName(), 123456, ConstantUtil.TOTAL_SWITCH_BROADCAST));
            contentView.setTextViewText(R.id.total_switch, totalSwitch);
            contentView.setTextViewCompoundDrawables(R.id.total_switch, 0, totalSwitccRes, 0, 0);
            contentView.setTextColor(R.id.total_switch, mContext.getResources().getColor(totalSwitccColor));

            contentView.setViewVisibility(R.id.monitor_click, View.VISIBLE);
            contentView.setOnClickPendingIntent(R.id.monitor_click, createPendingIntent(mContext.getPackageName(), 123457, ConstantUtil.MONITOR_CLICK_BROADCAST));
            contentView.setTextViewText(R.id.monitor_click, monitorClick);
            contentView.setTextViewCompoundDrawables(R.id.monitor_click, 0, monitorClickRes, 0, 0);
            contentView.setTextColor(R.id.monitor_click, mContext.getResources().getColor(monitorClickColor));

            contentView.setViewVisibility(R.id.monitor_clipboard, View.VISIBLE);
            contentView.setOnClickPendingIntent(R.id.monitor_clipboard, createPendingIntent(mContext.getPackageName(), 123458, ConstantUtil.MONITOR_CLIPBOARD_BROADCAST));
            contentView.setTextViewText(R.id.monitor_clipboard, monitorClipboard);
            contentView.setTextViewCompoundDrawables(R.id.monitor_clipboard, 0, monitorClipboardRes, 0, 0);
            contentView.setTextColor(R.id.monitor_clipboard, mContext.getResources().getColor(monitorClipboardColor));

            contentView.setViewVisibility(R.id.universal_copy, View.VISIBLE);
            contentView.setOnClickPendingIntent(R.id.universal_copy, createPendingIntent(mContext, SplashActivity.class, ConstantUtil.NOTIFY_UNIVERSAL_COPY_BROADCAST));
            contentView.setTextViewCompoundDrawables(R.id.universal_copy, 0, R.drawable.notify_copy, 0, 0);

            contentView.setViewVisibility(R.id.screen_cap, View.VISIBLE);
            contentView.setOnClickPendingIntent(R.id.screen_cap, createPendingIntent(mContext, ScreenCaptureActivity.class, ConstantUtil.NOTIFY_SCREEN_CAPTURE_OVER_BROADCAST));
            contentView.setTextViewCompoundDrawables(R.id.screen_cap, 0, R.drawable.notify_screen, 0, 0);
        } catch (Throwable ignored) {
        }
        contentView.setOnClickPendingIntent(R.id.Layout_notify_msearch, createPendingIntent(mContext, SettingActivity.class));
        if (notification != null) {
            notification.contentView = contentView;
        }
    }

    private PendingIntent createPendingIntent(String packageName, int requestCode, String target) {
        Intent contentIntent = new Intent(target);
        contentIntent.setPackage(packageName);
        return PendingIntent.getBroadcast(
                mContext,
                requestCode,
                contentIntent,
                NotificationHelper.immutablePendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        );
    }

    private PendingIntent createPendingIntent(Context context, Class<? extends Activity> activity, String action) {
        Intent contentIntent = new Intent(context, activity);
        contentIntent.setAction(action);
        contentIntent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(
                mContext,
                action.hashCode(),
                contentIntent,
                NotificationHelper.immutablePendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        );
    }

    private PendingIntent createPendingIntent(Context context, Class<? extends Activity> action) {
        Intent contentIntent = new Intent(context, action);
        contentIntent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(
                mContext,
                R.string.app_name,
                contentIntent,
                NotificationHelper.immutablePendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        );
    }

    public Notification getNotification() {
        return notification;
    }
}
