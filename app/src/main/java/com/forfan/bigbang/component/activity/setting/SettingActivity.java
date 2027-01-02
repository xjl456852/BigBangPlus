package com.forfan.bigbang.component.activity.setting;

import android.Manifest;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewStub;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.widget.Toolbar;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentPagerAdapter;
import androidx.viewpager.widget.ViewPager;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.BigBangActivity;
import com.forfan.bigbang.component.activity.vault.TextVaultActivity;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.shizuku.ShizukuBridge;
import com.forfan.bigbang.update.AppUpdateManager;
import com.forfan.bigbang.util.ArcTipViewController;
import com.forfan.bigbang.util.BootStartGate;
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
    private TextView mUpdateBadgeBtn;
    private ViewPager viewPager;
    private TabLayout tabLayout;
    private List<BaseFragment> fragmentList;
    private List<String> fragmentTitles;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        BootStartGate.authorizeCurrentBootAndWake(this);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        setContentView(R.layout.activity_setting);
        StatusBarCompat.setupStatusBarView(this, (ViewGroup) getWindow().getDecorView(), true, R.color.colorPrimary);

        initToolBar();
        initFragments();
        initViewPager();
        initIndiator();

        mUiHandler.postDelayed(mShowIntroCardRunnable, 2000L);
        mUiHandler.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) {
                AppUpdateManager.autoCheckUpdate(SettingActivity.this, (latest, hasUpdate, err) -> {
                    updateToolbarUpdateBadge(hasUpdate ? latest : null);
                });
            }
        }, 1600L);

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
        BootStartGate.authorizeCurrentBootAndWake(this);
        AppUpdateManager.resumePendingInstallIfReady(this);
        updateToolbarUpdateBadge(AppUpdateManager.getCachedLatestUpdate());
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
            getSupportActionBar().setTitle("万能分词 · 设置中心");
        }
        if (toolbar != null) {
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            int padH = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 10, getResources().getDisplayMetrics());
            int padV = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 5, getResources().getDisplayMetrics());
            int rad = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 14, getResources().getDisplayMetrics());
            int gap = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 6, getResources().getDisplayMetrics());

            mUpdateBadgeBtn = new TextView(this);
            mUpdateBadgeBtn.setText("⬆ 新版");
            mUpdateBadgeBtn.setTextColor(Color.parseColor("#1C2430"));
            mUpdateBadgeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
            mUpdateBadgeBtn.getPaint().setFakeBoldText(true);
            mUpdateBadgeBtn.setPadding(padH, padV, padH, padV);
            GradientDrawable updBg = new GradientDrawable();
            updBg.setColor(Color.parseColor("#FFFFD54F"));
            updBg.setCornerRadius(rad);
            mUpdateBadgeBtn.setBackground(updBg);
            mUpdateBadgeBtn.setVisibility(View.GONE);
            mUpdateBadgeBtn.setOnClickListener(v -> {
                AppUpdateManager.ReleaseInfo cached = AppUpdateManager.getCachedLatestUpdate();
                if (cached != null) {
                    AppUpdateManager.showUpdateAvailableDialog(SettingActivity.this, cached, true);
                } else {
                    AppUpdateManager.userCheckUpdate(SettingActivity.this, (latest, hasUpdate, err) -> {
                        updateToolbarUpdateBadge(hasUpdate ? latest : null);
                    });
                }
            });
            LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            uLp.rightMargin = gap;
            actions.addView(mUpdateBadgeBtn, uLp);

            TextView dictBtn = new TextView(this);
            dictBtn.setText("📖 词典");
            dictBtn.setTextColor(Color.WHITE);
            dictBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            dictBtn.getPaint().setFakeBoldText(true);
            dictBtn.setPadding(padH, padV, padH, padV);
            GradientDrawable dictBg = new GradientDrawable();
            dictBg.setColor(Color.parseColor("#33FFFFFF"));
            dictBg.setCornerRadius(rad);
            dictBtn.setBackground(dictBg);
            dictBtn.setOnClickListener(v -> {
                Intent i = new Intent(this, BigBangActivity.class);
                i.putExtra(BigBangActivity.EXTRA_OPEN_DICT_DIRECT, true);
                i.putExtra(BigBangActivity.EXTRA_FROM_VAULT, true);
                startActivity(i);
            });
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dLp.rightMargin = gap;
            actions.addView(dictBtn, dLp);

            TextView histBtn = new TextView(this);
            histBtn.setText("📜 历史");
            histBtn.setTextColor(Color.WHITE);
            histBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            histBtn.getPaint().setFakeBoldText(true);
            histBtn.setPadding(padH, padV, padH, padV);
            GradientDrawable histBg = new GradientDrawable();
            histBg.setColor(Color.parseColor("#44FFFFFF"));
            histBg.setCornerRadius(rad);
            histBtn.setBackground(histBg);
            histBtn.setOnClickListener(v -> startActivity(new Intent(this, TextVaultActivity.class)));
            actions.addView(histBtn);

            Toolbar.LayoutParams lp = new Toolbar.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.END | Gravity.CENTER_VERTICAL);
            lp.rightMargin = padH;
            toolbar.addView(actions, lp);
        }
    }

    private void updateToolbarUpdateBadge(AppUpdateManager.ReleaseInfo latest) {
        if (mUpdateBadgeBtn == null) return;
        if (latest != null && latest.isNewerThanCurrent()) {
            mUpdateBadgeBtn.setText("⬆ v" + latest.versionName);
            mUpdateBadgeBtn.setVisibility(View.VISIBLE);
        } else {
            mUpdateBadgeBtn.setVisibility(View.GONE);
        }
    }

    private void initIndiator() {
        tabLayout = findViewById(R.id.tablayout);
        tabLayout.setupWithViewPager(viewPager);
    }
}
