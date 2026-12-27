package com.forfan.bigbang.component.service;

import android.app.Notification;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;

import com.forfan.bigbang.R;
import com.forfan.bigbang.clipboard.ClipboardManagerCompat;
import com.forfan.bigbang.component.activity.BigBangActivity;
import com.forfan.bigbang.component.activity.setting.SettingActivity;
import com.forfan.bigbang.util.ArcTipViewController;
import com.forfan.bigbang.util.BootStartGate;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.LogUtil;
import com.forfan.bigbang.util.NotificationHelper;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.UrlCountUtil;
import com.forfan.bigbang.vault.TextVaultManager;
import com.shang.commonjar.contentProvider.Global;
import com.shang.commonjar.contentProvider.SPHelper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ListenClipboardService extends Service {
    private static final String TAG = "ListenClipboardService";
    private static final int NOTIFYID = 10010;
    public static final String EXTRA_START_FOREGROUND = "extra_start_foreground";
    private static CharSequence sLastContent = null;
    private ClipboardManagerCompat mClipboardWatcher;
    private Handler handler;
    private Pattern wordPattern;
    private BigbangNotification bigbangNotification;
    private boolean isRun;
    private boolean monitorClipborad = true;
    private boolean showFloatView = true;
    private boolean isForegroundShow = false;
    private boolean mInitialized = false;
    private final ExecutorService mClipSyncExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BigBang-ListenClip-IO");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    private ClipboardManagerCompat.OnPrimaryClipChangedListener mOnPrimaryClipChangedListener =
            this::performClipboardCheck;

    private ArcTipViewController.ActionListener actionListener = new ArcTipViewController.ActionListener() {
        @Override
        public void isShow(boolean isShow) {
            isRun = isShow;
            isForegroundShow = false;
            adjustService();
        }

        @Override
        public boolean longPressed() {
            Intent intent = new Intent(ListenClipboardService.this, SettingActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            return true;
        }
    };

    public static void start(Context context) {
        if (BigBangMonitorService.isSecondaryUser()) {
            return;
        }
        try {
            Intent serviceIntent = new Intent(context, ListenClipboardService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && SPHelper.getBoolean(ConstantUtil.IS_SHOW_NOTIFY, false)) {
                serviceIntent.putExtra(EXTRA_START_FOREGROUND, true);
                context.startForegroundService(serviceIntent);
            } else {
                context.startService(serviceIntent);
            }
        } catch (Throwable e) {
            LogUtil.d(TAG, "start ListenClipboardService ignored: " + e.getMessage());
        }
    }

    /**
     * Safe Android 12-17 BOOT_COMPLETED entry point using foregroundServiceType="specialUse".
     * Guarantees startForeground() is called immediately in onStartCommand().
     */
    public static void startFromBoot(Context context) {
        if (context == null || BigBangMonitorService.isSecondaryUser()) {
            return;
        }
        try {
            Intent serviceIntent = new Intent(context, ListenClipboardService.class);
            serviceIntent.putExtra(EXTRA_START_FOREGROUND, true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent);
            } else {
                context.startService(serviceIntent);
            }
        } catch (Throwable e) {
            LogUtil.d(TAG, "startFromBoot ListenClipboardService ignored: " + e.getMessage());
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (BigBangMonitorService.isSecondaryUser() || !BootStartGate.isCurrentBootAuthorized(this)) {
            stopSelf();
            return;
        }
        mInitialized = true;
        NotificationHelper.ensureChannels(this);
        mClipboardWatcher = ClipboardManagerCompat.create(this);
        Global.init(this);
        handler = new Handler(Looper.getMainLooper());
        readSettingFromSp();

        ArcTipViewController.getInstance().addActionListener(actionListener);

        IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(ConstantUtil.BROADCAST_CLIPBOARD_LISTEN_SERVICE_MODIFIED);
        intentFilter.addAction(ConstantUtil.BROADCAST_SET_TO_CLIPBOARD);
        intentFilter.addAction(ConstantUtil.MONITOR_CLIPBOARD_BROADCAST);
        intentFilter.addAction(ConstantUtil.TOTAL_SWITCH_BROADCAST);
        NotificationHelper.registerReceiverCompat(this, clipboardBroadcastReceiver, intentFilter, true);

        wordPattern = Pattern.compile("\\w|[\\u4e00-\\u9fa5]");
    }

    @Override
    public void onDestroy() {
        if (mInitialized) {
            try {
                unregisterReceiver(clipboardBroadcastReceiver);
            } catch (Throwable ignored) {
            }
            if (mClipboardWatcher != null) {
                mClipboardWatcher.removePrimaryClipChangedListener(mOnPrimaryClipChangedListener);
            }
            ArcTipViewController.getInstance().removeActionListener(actionListener);
        }
        // NEVER remove the user's floating sidebar when Android stops an idle background service!
        // Sidebar lifecycle is owned by ArcTipViewController + BigBangMonitorService.
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
        try {
            mClipSyncExecutor.shutdownNow();
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (BigBangMonitorService.isSecondaryUser() || !BootStartGate.isCurrentBootAuthorized(this) || !mInitialized) {
            stopSelf();
            return START_NOT_STICKY;
        }
        boolean forceFg = intent != null && intent.getBooleanExtra(EXTRA_START_FOREGROUND, false);
        if (forceFg) {
            ensureForegroundNotificationNow();
        }
        adjustService();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void performClipboardCheck() {
        try {
            final Context appCtx = getApplicationContext();
            final TextVaultManager vault = TextVaultManager.getInstance(appCtx);
            if (TextVaultManager.isClipboardCaptureEnabled()) {
                mClipSyncExecutor.execute(() -> {
                    try {
                        vault.capturePrimaryClip(appCtx, "");
                    } catch (Throwable ignored) {
                    }
                });
            }
            // Do NOT pop BigBang or hijack floating ball during our own copy or anti-copy hijack window!
            if (vault.isClipboardGuardSuppressing()) {
                return;
            }
            CharSequence content = mClipboardWatcher != null ? mClipboardWatcher.getText() : null;
            if (TextUtils.isEmpty(content)) {
                return;
            }
            showContent(content);
        } catch (Throwable ignored) {
        }
    }

    private void showContent(CharSequence contentc) {
        if (!monitorClipborad || contentc == null || !isRun) {
            return;
        }
        // When persistent floating ball is active, copied text is silently archived into History
        // without hijacking the floating ball or interrupting the user with a popup!
        if (SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
            return;
        }
        boolean isValidString = true;
        String content = contentc.toString().trim();
        if (TextUtils.isEmpty(content) || (sLastContent != null && sLastContent.toString().trim().equals(content))) {
            sLastContent = null;
            isValidString = false;
        }
        Matcher matcher = wordPattern.matcher(content);
        if (!isValidString || !matcher.find()) {
            sLastContent = mClipboardWatcher.getText();
            handler.removeCallbacks(cleanLaseContent);
            handler.postDelayed(cleanLaseContent, 2000);
            return;
        }
        Intent intent = new Intent(this, BigBangActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtra(BigBangActivity.TO_SPLIT_STR, content);
        ArcTipViewController.getInstance().showTipViewForStartActivity(intent);
    }

    private final Runnable cleanLaseContent = () -> sLastContent = null;

    private void ensureForegroundNotificationNow() {
        if (isForegroundShow) return;
        try {
            if (bigbangNotification == null) {
                bigbangNotification = new BigbangNotification(this);
            }
            bigbangNotification.setContetView();
            Notification notification = bigbangNotification.getNotification();
            if (notification != null) {
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(NOTIFYID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                } else {
                    startForeground(NOTIFYID, notification);
                }
                isForegroundShow = true;
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private void adjustService() {
        boolean isForground = SPHelper.getBoolean(ConstantUtil.IS_SHOW_NOTIFY, false);
        if (isForground) {
            if (!isForegroundShow) {
                handler.removeCallbacksAndMessages(null);
                ensureForegroundNotificationNow();
            }
        } else {
            stopForegroundCompat();
        }
    }

    private void stopForegroundCompat() {
        if (isForegroundShow) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            isForegroundShow = false;
        }
    }

    private void readSettingFromSp() {
        isRun = SPHelper.getBoolean(ConstantUtil.TOTAL_SWITCH, true);
        showFloatView = SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false);
        if (showFloatView) {
            ArcTipViewController.getInstance().ensureAttachedAndVisible();
        } else {
            ArcTipViewController.getInstance().remove();
        }
        if (!isRun) {
            monitorClipborad = false;
            showFloatView = false;
            isForegroundShow = false;
            adjustService();
            return;
        }

        monitorClipborad = SPHelper.getBoolean(ConstantUtil.MONITOR_CLIP_BOARD, true);
        if (monitorClipborad) {
            mClipboardWatcher.addPrimaryClipChangedListener(mOnPrimaryClipChangedListener);
        } else {
            mClipboardWatcher.removePrimaryClipChangedListener(mOnPrimaryClipChangedListener);
        }
        isForegroundShow = false;
        adjustService();
    }

    private final BroadcastReceiver clipboardBroadcastReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (action == null) {
                return;
            }
            if (action.equals(ConstantUtil.BROADCAST_SET_TO_CLIPBOARD)) {
                sLastContent = intent.getStringExtra(ConstantUtil.BROADCAST_SET_TO_CLIPBOARD_MSG);
            } else if (action.equals(ConstantUtil.MONITOR_CLIPBOARD_BROADCAST)) {
                if (!isRun) {
                    ToastUtil.show(R.string.open_total_switch_first);
                    return;
                }
                UrlCountUtil.onEvent(UrlCountUtil.STATUS_NOFITY_CLIPBOARD, !monitorClipborad);
                SPHelper.save(ConstantUtil.MONITOR_CLIP_BOARD, !monitorClipborad);
                readSettingFromSp();
                ToastUtil.show(monitorClipborad ? R.string.monitor_clipboard_open : R.string.monitor_clipboard_close);
            } else if (action.equals(ConstantUtil.TOTAL_SWITCH_BROADCAST)) {
                UrlCountUtil.onEvent(UrlCountUtil.STATUS_NOFITY_SWITCH, !isRun);
                SPHelper.save(ConstantUtil.TOTAL_SWITCH, !isRun);
                ArcTipViewController.getInstance().syncStates();
                sendBroadcast(new Intent(ConstantUtil.BROADCAST_BIGBANG_MONITOR_SERVICE_MODIFIED));
                readSettingFromSp();
                ToastUtil.show(isRun ? R.string.bigbang_open : R.string.bigbang_close);
            } else {
                readSettingFromSp();
            }
        }
    };
}
