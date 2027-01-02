package com.forfan.bigbang.util;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.view.View;

import com.forfan.bigbang.update.AppUpdateManager;

public class UpdateUtil {

    public static void autoCheckUpdate() {
        // Use autoCheckUpdate(Activity, Callback) from SettingActivity for context-aware dialogs
    }

    public static void autoCheckUpdate(Activity activity, AppUpdateManager.CheckCallback callback) {
        AppUpdateManager.autoCheckUpdate(activity, callback);
    }

    public static void UserCheckUpdate(final View view) {
        UserCheckUpdate(view, null);
    }

    public static void UserCheckUpdate(final View view, AppUpdateManager.CheckCallback callback) {
        if (view == null) return;
        Activity act = findActivity(view.getContext());
        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
            AppUpdateManager.userCheckUpdate(act, callback);
        } else {
            AppUpdateManager.checkLatestReleaseAsync((latest, hasUpdate, errorMsg) -> {
                if (callback != null) callback.onResult(latest, hasUpdate, errorMsg);
                if (hasUpdate && latest != null) {
                    SnackBarUtil.show(view, "发现新版本 v" + latest.versionName + "，请前往更新");
                } else if (errorMsg != null) {
                    SnackBarUtil.show(view, errorMsg);
                } else {
                    SnackBarUtil.show(view, "当前已是最新版本");
                }
            });
        }
    }

    public static Activity findActivity(Context context) {
        Context cur = context;
        while (cur instanceof ContextWrapper) {
            if (cur instanceof Activity) {
                return (Activity) cur;
            }
            cur = ((ContextWrapper) cur).getBaseContext();
        }
        return null;
    }
}
