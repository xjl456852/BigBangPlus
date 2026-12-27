package com.forfan.bigbang.component.activity;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;

import com.forfan.bigbang.BigBangApp;
import com.forfan.bigbang.component.activity.setting.SettingActivity;
import com.forfan.bigbang.util.BootStartGate;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.UrlCountUtil;

/**
 * Zero-window instant launcher router (v2.3.0).
 *
 * Uses Theme.NoDisplay and completes routing synchronously inside onCreate() before any DecorView
 * is ever attached to WindowManager — completely eliminating the Android 17
 * `IllegalArgumentException: DecorView[SplashActivity] not attached to window manager` crash
 * previously caused by the legacy 800ms RxJava timer + singleInstance task-switch race.
 */
public class SplashActivity extends Activity {

    public static final String KEY = "key_intro_done";

    public static String getVersion(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return pi.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "1";
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        BootStartGate.authorizeCurrentBootAndWake(this);
        try {
            Intent intent = getIntent();
            String action = intent != null ? intent.getAction() : null;
            if (ConstantUtil.NOTIFY_SCREEN_CAPTURE_OVER_BROADCAST.equals(action)) {
                UrlCountUtil.onEvent(UrlCountUtil.CLICK_NOFITY_SCREEN);
                Intent b = new Intent(ConstantUtil.SCREEN_CAPTURE_OVER_BROADCAST);
                b.setPackage(getPackageName());
                sendBroadcast(b);
                finish();
                return;
            } else if (ConstantUtil.NOTIFY_UNIVERSAL_COPY_BROADCAST.equals(action)) {
                UrlCountUtil.onEvent(UrlCountUtil.CLICK_NOFITY_COPY);
                Intent b = new Intent(ConstantUtil.UNIVERSAL_COPY_BROADCAST);
                b.setPackage(getPackageName());
                sendBroadcast(b);
                finish();
                return;
            }

            Intent target = new Intent(this, SettingActivity.class);
            target.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(target);
        } catch (Throwable ignored) {
        }
        finish();
    }
}
