package com.forfan.bigbang.component;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.text.TextUtils;

import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.util.ConstantUtil;

/**
 * Lightweight static fallback relay receiver for secondary Android users (e.g. ColorOS USER 999 MultiApp).
 * Uses goAsync() so Android never freezes the secondary-user process before `su -c am broadcast --user 0` finishes.
 * Only activates when running in a non-primary user AND BigBangMonitorService is not already active there.
 */
public class MultiUserRelayReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !BigBangMonitorService.isSecondaryUser()) {
            return;
        }
        // When BigBangMonitorService is running in this secondary user, its dynamic receiver already handles relaying
        if (BigBangMonitorService.isServiceRunning()) {
            return;
        }
        String action = intent.getAction();
        if (TextUtils.isEmpty(action)) {
            return;
        }
        int myUserId = BigBangMonitorService.getCurrentUserId();
        if (ConstantUtil.VAULT_OPEN_QUICK_OVERLAY_BROADCAST.equals(action)) {
            String srcPkg = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_PKG);
            final PendingResult pr = goAsync();
            BigBangMonitorService.relayOpenQuickOverlayToUser0(srcPkg, myUserId, pr::finish);
        } else if (ConstantUtil.VAULT_DIRECT_PASTE_ACK_BROADCAST.equals(action)) {
            long ackId = intent.getLongExtra(ConstantUtil.EXTRA_PASTE_REQ_ID, -1L);
            boolean ok = intent.getBooleanExtra(ConstantUtil.EXTRA_PASTE_SUCCESS, false);
            String method = intent.getStringExtra(ConstantUtil.EXTRA_PASTE_METHOD);
            if (ok && ackId > 0L) {
                final PendingResult pr = goAsync();
                BigBangMonitorService.relayDirectPasteAckToUser0(ackId, method, pr::finish);
            }
        } else if (ConstantUtil.LSPOSED_VAULT_TEXT_BROADCAST.equals(action)) {
            String text = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_TEXT);
            String pkg = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_PKG);
            String method = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_METHOD);
            if (!TextUtils.isEmpty(text)) {
                final PendingResult pr = goAsync();
                BigBangMonitorService.relayVaultTextToUser0(pkg, text, method, pr::finish);
            }
        }
    }
}
