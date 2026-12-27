package com.forfan.bigbang.quicksetting;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.forfan.bigbang.component.activity.vault.TextVaultActivity;
import com.forfan.bigbang.util.ArcTipViewController;
import com.forfan.bigbang.util.BootStartGate;
import com.forfan.bigbang.util.NotificationHelper;

/**
 * Quick Settings Tile to immediately toggle the sleek BigBang Floating Ball
 * from the Android 17 pull-down shade while inside any target app.
 */
public class ScrollCollectorTile extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        Tile tile = getQsTile();
        if (tile != null) {
            boolean showing = !ArcTipViewController.getInstance().isRemoved();
            tile.setState(showing ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
            tile.setLabel(showing ? "隐藏悬浮球" : "BigBang 悬浮球");
            tile.updateTile();
        }
    }

    @Override
    public void onClick() {
        BootStartGate.authorizeCurrentBootAndWake(this);
        ArcTipViewController controller = ArcTipViewController.getInstance();
        controller.toggleFloatBall();
        Tile tile = getQsTile();
        if (tile != null) {
            boolean showing = !controller.isRemoved();
            tile.setState(showing ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
            tile.setLabel(showing ? "隐藏悬浮球" : "BigBang 悬浮球");
            tile.updateTile();
        }
        if (Build.VERSION.SDK_INT < 34) {
            Intent intent = new Intent(this, TextVaultActivity.class);
            intent.putExtra(TextVaultActivity.EXTRA_LAUNCH_COLLECTOR_ONLY, true);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivityAndCollapse(intent);
        } else {
            Intent intent = new Intent(this, TextVaultActivity.class);
            intent.putExtra(TextVaultActivity.EXTRA_LAUNCH_COLLECTOR_ONLY, true);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(
                    this, 3009, intent,
                    NotificationHelper.immutablePendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT));
            startActivityAndCollapse(pi);
        }
    }
}
