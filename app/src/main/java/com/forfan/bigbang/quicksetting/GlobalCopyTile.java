package com.forfan.bigbang.quicksetting;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.TileService;

import com.forfan.bigbang.component.activity.UniversalCopyActivity;
import com.forfan.bigbang.util.BootStartGate;
import com.forfan.bigbang.util.NotificationHelper;

public class GlobalCopyTile extends TileService {

    @Override
    public void onClick() {
        BootStartGate.authorizeCurrentBootAndWake(this);
        Intent intent = new Intent(this, UniversalCopyActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 34) {
            PendingIntent pi = PendingIntent.getActivity(
                    this, 3001, intent,
                    NotificationHelper.immutablePendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT));
            startActivityAndCollapse(pi);
        } else {
            startActivityAndCollapse(intent);
        }
    }
}
