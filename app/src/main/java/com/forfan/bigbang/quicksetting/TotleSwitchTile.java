package com.forfan.bigbang.quicksetting;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.TotalSwitchActivity;
import com.forfan.bigbang.util.BootStartGate;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.NotificationHelper;
import com.shang.commonjar.contentProvider.SPHelper;

public class TotleSwitchTile extends TileService {
    private static final int STATE_OFF = 0;
    private static final int STATE_ON = 1;
    private int toggleState = STATE_ON;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            boolean enable = SPHelper.getBoolean(ConstantUtil.TOTAL_SWITCH, true);
            toggleState = enable ? STATE_ON : STATE_OFF;
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(ConstantUtil.BROADCAST_BIGBANG_MONITOR_SERVICE_MODIFIED);
        try {
            NotificationHelper.registerReceiverCompat(this, receiver, intentFilter, true);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    @Override
    public void onClick() {
        BootStartGate.authorizeCurrentBootAndWake(this);
        Tile tile = getQsTile();
        if (tile != null) {
            Icon icon;
            String title;
            if (toggleState == STATE_ON) {
                toggleState = STATE_OFF;
                title = getResources().getString(R.string.notify_total_switch_off);
                icon = Icon.createWithResource(getApplicationContext(), R.drawable.notify_off);
                tile.setState(Tile.STATE_INACTIVE);
            } else {
                toggleState = STATE_ON;
                title = getResources().getString(R.string.notify_total_switch_on);
                icon = Icon.createWithResource(getApplicationContext(), R.drawable.notify_on);
                tile.setState(Tile.STATE_ACTIVE);
            }
            tile.setIcon(icon);
            tile.setLabel(title);
            tile.updateTile();
        }

        Intent intent = new Intent(this, TotalSwitchActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 34) {
            PendingIntent pi = PendingIntent.getActivity(
                    this, 3003, intent,
                    NotificationHelper.immutablePendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT));
            startActivityAndCollapse(pi);
        } else {
            startActivityAndCollapse(intent);
        }
    }

    @Override
    public void onDestroy() {
        try {
            unregisterReceiver(receiver);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }
}
