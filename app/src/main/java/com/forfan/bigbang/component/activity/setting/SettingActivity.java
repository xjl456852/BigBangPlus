package com.forfan.bigbang.component.activity.setting;

import android.Manifest;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewStub;

import androidx.appcompat.widget.Toolbar;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentPagerAdapter;
import androidx.viewpager.widget.ViewPager;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.shizuku.ShizukuBridge;
import com.forfan.bigbang.util.ArcTipViewController;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.UrlCountUtil;
import com.google.android.material.tabs.TabLayout;
import com.shang.commonjar.contentProvider.SPHelper;
import com.shang.utils.StatusBarCompat;

import java.util.ArrayList;
import java.util.List;

public class SettingActivity extends BaseActivity {

    private static final String TAG = "SettingActivity";
    private static final int REQ_POST_NOTIFICATIONS = 1001;

    private final Handler mUiHandler = new Handler(Looper.getMainLooper());
    private final Runnable mShowIntroCardRunnable = () -> {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        try {
            boolean hadEnterIntro = SPHelper.getBoolean(ConstantUtil.HAD_ENTER_INTRO, false);
            if (!hadEnterIntro) {
                ViewStub viewStub = findViewById(R.id.intro_card);
                if (viewStub != null) {
                    viewStub.inflate();
                }
            }
        } catch (Throwable ignored) {
        }
    };

    private Toolbar toolbar;
    private ViewPager viewPager;
    private TabLayout tabLayout;
    private List<BaseFragment> fragmentList;
    private List<String> fragmentTitles;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        setContentView(R.layout.activity_setting);
        StatusBarCompat.setupStatusBarView(this, (ViewGroup) getWindow().getDecorView(), true, R.color.colorPrimary);

        initToolBar();
        initFragments();
        initViewPager();
        initIndiator();

        mUiHandler.postDelayed(mShowIntroCardRunnable, 2000L);

        requestModernPermissions();

        int openTimes = SPHelper.getInt(ConstantUtil.SETTING_OPEN_TIMES, 0);
        SPHelper.save(ConstantUtil.SETTING_OPEN_TIMES, openTimes + 1);
    }

    @Override
    protected void onDestroy() {
        mUiHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private static long sLastAutoHealMs = 0L;

    @Override
    protected void onResume() {
        super.onResume();
        if (SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)
                && (Settings.canDrawOverlays(this) || BigBangMonitorService.isServiceRunning())) {
            ArcTipViewController.getInstance().ensureAttachedAndVisible();
        }
        // Auto-heal AccessibilityService via Root/Shizuku if Android disconnected it after update/crash
        if (!BigBangMonitorService.isServiceRunning()
                && ShizukuBridge.isPermissionGranted()
                && (System.currentTimeMillis() - sLastAutoHealMs) > 10_000L) {
            sLastAutoHealMs = System.currentTimeMillis();
            new Thread(() -> {
                boolean ok = ShizukuBridge.enableAccessibilityViaShizuku(getApplicationContext());
                if (ok) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            ToastUtil.show("已通过 Root/Shizuku 自动恢复无障碍服务");
                        }
                    });
                }
            }, "BigBang-AutoHeal").start();
        }
    }

    private void requestModernPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        REQ_POST_NOTIFICATIONS);
            }
        }
    }

    private void initViewPager() {
        viewPager = findViewById(R.id.container);
        viewPager.setAdapter(new FragmentPagerAdapter(getSupportFragmentManager(),
                FragmentPagerAdapter.BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {
            @Override
            public int getCount() {
                return fragmentList.size();
            }

            @Override
            public Fragment getItem(int position) {
                return fragmentList.get(position);
            }

            @Override
            public CharSequence getPageTitle(int position) {
                return fragmentTitles.get(position);
            }
        });
        viewPager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override
            public void onPageSelected(int position) {
                UrlCountUtil.onEvent(UrlCountUtil.CLICK_FRAGMENT_SWITCHES);
                super.onPageSelected(position);
            }
        });
    }

    private void initFragments() {
        fragmentList = new ArrayList<>();
        fragmentTitles = new ArrayList<>();
        fragmentList.add(new PickWordFragment());
        fragmentList.add(new DisplayFragment());
        fragmentList.add(new OthersFragment());

        fragmentTitles.add(getString(R.string.fragment_segment));
        fragmentTitles.add(getString(R.string.fragment_display));
        fragmentTitles.add(getString(R.string.fragment_other));
    }

    private void initToolBar() {
        toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(R.string.app_name);
        }
    }

    private void initIndiator() {
        tabLayout = findViewById(R.id.tablayout);
        tabLayout.setupWithViewPager(viewPager);
    }
}
