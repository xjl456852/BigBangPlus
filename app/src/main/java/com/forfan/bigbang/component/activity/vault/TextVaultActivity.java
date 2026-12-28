package com.forfan.bigbang.component.activity.vault;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.FileProvider;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.forfan.bigbang.BuildConfig;
import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.BigBangActivity;
import com.forfan.bigbang.component.activity.searchengine.SearchEngineActivity;
import com.forfan.bigbang.component.activity.setting.SettingActivity;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.ocr.OfflineOcrEngine;
import com.forfan.bigbang.shizuku.PrivilegedClipboardMonitor;
import com.forfan.bigbang.shizuku.ShizukuBridge;
import com.forfan.bigbang.util.ArcTipViewController;
import com.forfan.bigbang.util.BootStartGate;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.XposedEnableUtil;
import com.forfan.bigbang.vault.TextVaultManager;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import rikka.shizuku.Shizuku;

/**
 * 万能分词 (BigBangPlus) v2.0 Pro History, Multimedia Clipboard & Instant Search Center.
 *
 * Capabilities:
 * - Instant multi-keyword live search + category filter pills (全部 / 📌 置顶 / 文字 / 🖼️ 图片 / 📎 文件 / 🔗 链接).
 * - Auto-syncs system clipboard on window focus (captures Text, Images & Files even without Shizuku!).
 * - Pin/Unpin favorites (never evicted by max count limit), 1-tap Image Offline OCR, Save to Gallery, Share.
 * - Pro power tools: Clipboard & Double-Tap Settings, Extract All Links, Clear Unpinned, MD/TXT/JSON Export.
 */
public class TextVaultActivity extends BaseActivity {

    public static final String EXTRA_LAUNCH_COLLECTOR_ONLY = "launch_collector_only";
    public static final String EXTRA_RETURN_TARGET_PKG = "return_target_pkg";
    public static final String EXTRA_FROM_FLOAT_BALL = "from_float_ball";

    private LinearLayout mCrashBanner;
    private EditText mEtSearch;
    private LinearLayout mCatRow;
    private LinearLayout mListContainer;
    private TextView mTvSummary;
    private BottomSheetDialog mToolsSheet;
    private File mLastExportedFile;

    private String mFilterContentType = TextVaultManager.CAT_ALL;
    private boolean mFilterFavorite = false;
    private boolean mFilterPinned = false;
    private boolean mFilterLink = false;
    private String mCurrentQuery = "";
    private String mReturnTargetPkg = "";

    private final Shizuku.OnRequestPermissionResultListener mShizukuPermListener =
            (requestCode, grantResult) -> {
                if (requestCode == ShizukuBridge.REQUEST_CODE_SHIZUKU) {
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        ToastUtil.show("Shizuku 授权成功，正在一键放行受限设置/悬浮窗/后台剪贴板/无障碍…");
                        new Thread(() -> {
                            ShizukuBridge.enableAccessibilityViaShizuku(this);
                            runOnUiThread(() -> {
                                ToastUtil.show("已通过 Shizuku 自动放行悬浮窗、后台剪贴板并开启无障碍！");
                                refreshUi();
                            });
                        }).start();
                    } else {
                        ToastUtil.show("Shizuku 授权被拒绝");
                        refreshUi();
                    }
                }
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        BootStartGate.authorizeCurrentBootAndWake(this);
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_LAUNCH_COLLECTOR_ONLY, false)) {
            finish();
            return;
        }
        captureReturnTargetFromIntent(getIntent());
        try {
            Shizuku.addRequestPermissionResultListener(mShizukuPermListener);
        } catch (Throwable ignored) {
        }
        buildLayout();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        captureReturnTargetFromIntent(intent);
    }

    private void captureReturnTargetFromIntent(Intent intent) {
        String pkg = intent != null ? intent.getStringExtra(EXTRA_RETURN_TARGET_PKG) : null;
        if (TextUtils.isEmpty(pkg) || getPackageName().equals(pkg)) {
            pkg = BigBangMonitorService.getLastForegroundPackage();
        }
        if (!TextUtils.isEmpty(pkg) && !getPackageName().equals(pkg)) {
            mReturnTargetPkg = pkg;
        }
    }

    @Override
    protected void onDestroy() {
        try {
            if (mToolsSheet != null && mToolsSheet.isShowing()) {
                mToolsSheet.dismiss();
            }
        } catch (Throwable ignored) {
        }
        mToolsSheet = null;
        try {
            Shizuku.removeRequestPermissionResultListener(mShizukuPermListener);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    private static long sLastAutoHealMs = 0L;

    @Override
    protected void onResume() {
        super.onResume();
        BootStartGate.authorizeCurrentBootAndWake(this);
        PrivilegedClipboardMonitor.getInstance().ensureStarted(this);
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
                            refreshUi();
                        }
                    });
                }
            }, "BigBang-VaultAutoHeal").start();
        }
        refreshUi();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && TextVaultManager.isClipboardCaptureEnabled()) {
            // Android 10-17 always permits reading clipboard when our Activity gains window focus!
            TextVaultManager.VaultEntry synced = TextVaultManager.getInstance(this).capturePrimaryClip(this, "");
            if (synced != null) {
                refreshUi();
            }
        }
    }

    private void buildLayout() {
        getWindow().setStatusBarColor(getResources().getColor(R.color.colorPrimary));
        WindowInsetsControllerCompat insetsCtrl = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (insetsCtrl != null) {
            insetsCtrl.setAppearanceLightStatusBars(false);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F3F6FB"));
        root.setFitsSystemWindows(true);

        Toolbar toolbar = new Toolbar(this);
        toolbar.setBackgroundColor(getResources().getColor(R.color.colorPrimary));
        toolbar.setTitleTextColor(Color.WHITE);
        toolbar.setTitle("万能分词 · 历史");

        // Prominent 1-tap Settings & Offline Dictionary shortcuts right in the Toolbar!
        LinearLayout toolbarActions = new LinearLayout(this);
        toolbarActions.setOrientation(LinearLayout.HORIZONTAL);
        toolbarActions.setGravity(Gravity.CENTER_VERTICAL);

        TextView tbDictBtn = new TextView(this);
        tbDictBtn.setText("📖 词典");
        tbDictBtn.setTextColor(Color.WHITE);
        tbDictBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        tbDictBtn.getPaint().setFakeBoldText(true);
        tbDictBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable tbDictBg = new GradientDrawable();
        tbDictBg.setColor(Color.parseColor("#33FFFFFF"));
        tbDictBg.setCornerRadius(dp(14));
        tbDictBtn.setBackground(tbDictBg);
        tbDictBtn.setOnClickListener(v -> openOfflineDictionaryTool());
        LinearLayout.LayoutParams tbDictLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbDictLp.rightMargin = dp(6);
        toolbarActions.addView(tbDictBtn, tbDictLp);

        TextView tbSettingsBtn = new TextView(this);
        tbSettingsBtn.setText("⚙ 设置");
        tbSettingsBtn.setTextColor(Color.WHITE);
        tbSettingsBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        tbSettingsBtn.getPaint().setFakeBoldText(true);
        tbSettingsBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable tbSetBg = new GradientDrawable();
        tbSetBg.setColor(Color.parseColor("#44FFFFFF"));
        tbSetBg.setCornerRadius(dp(14));
        tbSettingsBtn.setBackground(tbSetBg);
        tbSettingsBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, SettingActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        });
        toolbarActions.addView(tbSettingsBtn);

        Toolbar.LayoutParams tbActLp = new Toolbar.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        tbActLp.rightMargin = dp(10);
        toolbar.addView(toolbarActions, tbActLp);

        root.addView(toolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }

        // Sticky Search + Unified 「功能」 Button (clean, uncluttered header!)
        LinearLayout searchBarRow = new LinearLayout(this);
        searchBarRow.setOrientation(LinearLayout.HORIZONTAL);
        searchBarRow.setGravity(Gravity.CENTER_VERTICAL);
        searchBarRow.setPadding(dp(12), dp(8), dp(12), dp(4));

        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(dp(10), dp(2), dp(8), dp(2));
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setColor(Color.WHITE);
        searchBg.setCornerRadius(dp(12));
        searchBg.setStroke(dp(1), Color.parseColor("#CBD5E1"));
        searchBox.setBackground(searchBg);

        mEtSearch = new EditText(this);
        mEtSearch.setBackground(null);
        mEtSearch.setHint("🔍 搜索历史文字、图片、文件名…");
        mEtSearch.setHintTextColor(Color.parseColor("#94A3B8"));
        mEtSearch.setTextColor(Color.parseColor("#0F172A"));
        mEtSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mEtSearch.setSingleLine(true);
        mEtSearch.setPadding(dp(2), dp(8), dp(4), dp(8));
        searchBox.addView(mEtSearch, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnClearSearch = new TextView(this);
        btnClearSearch.setText("✕");
        btnClearSearch.setTextColor(Color.parseColor("#64748B"));
        btnClearSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        btnClearSearch.setPadding(dp(6), dp(4), dp(4), dp(4));
        btnClearSearch.setVisibility(View.GONE);
        btnClearSearch.setOnClickListener(v -> mEtSearch.setText(""));
        searchBox.addView(btnClearSearch);

        mEtSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                mCurrentQuery = s == null ? "" : s.toString();
                btnClearSearch.setVisibility(TextUtils.isEmpty(mCurrentQuery) ? View.GONE : View.VISIBLE);
                renderFilteredList();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sbLp.rightMargin = dp(6);
        searchBarRow.addView(searchBox, sbLp);

        TextView btnCache = new TextView(this);
        btnCache.setText("📂 缓存");
        btnCache.setTextColor(Color.WHITE);
        btnCache.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnCache.getPaint().setFakeBoldText(true);
        btnCache.setGravity(Gravity.CENTER);
        btnCache.setPadding(dp(11), dp(9), dp(11), dp(9));
        GradientDrawable cacheBg = new GradientDrawable();
        cacheBg.setColor(Color.parseColor("#00897B"));
        cacheBg.setCornerRadius(dp(12));
        btnCache.setBackground(cacheBg);
        btnCache.setOnClickListener(v -> startActivity(new Intent(this, AppCacheSnifferActivity.class)));
        LinearLayout.LayoutParams cacheLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cacheLp.rightMargin = dp(6);
        searchBarRow.addView(btnCache, cacheLp);

        TextView btnTools = new TextView(this);
        btnTools.setText("☰ 功能");
        btnTools.setTextColor(Color.WHITE);
        btnTools.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnTools.getPaint().setFakeBoldText(true);
        btnTools.setGravity(Gravity.CENTER);
        btnTools.setPadding(dp(11), dp(9), dp(11), dp(9));
        GradientDrawable toolsBg = new GradientDrawable();
        toolsBg.setColor(Color.parseColor("#283593"));
        toolsBg.setCornerRadius(dp(12));
        btnTools.setBackground(toolsBg);
        btnTools.setOnClickListener(v -> showToolsBottomSheet());
        searchBarRow.addView(btnTools);

        root.addView(searchBarRow);

        // Sticky Category Filter Pills
        HorizontalScrollView catScroll = new HorizontalScrollView(this);
        catScroll.setHorizontalScrollBarEnabled(false);
        catScroll.setPadding(dp(12), dp(4), dp(12), dp(6));
        catScroll.setClipToPadding(false);
        mCatRow = new LinearLayout(this);
        mCatRow.setOrientation(LinearLayout.HORIZONTAL);
        catScroll.addView(mCatRow);
        root.addView(catScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rebuildCategoryPills();

        // Main scroll area: dedicated almost 100% to history entries!
        ScrollView scrollView = new ScrollView(this);
        LinearLayout scrollBody = new LinearLayout(this);
        scrollBody.setOrientation(LinearLayout.VERTICAL);

        // Conditional crash-log banner (hidden unless a crash was recorded)
        mCrashBanner = new LinearLayout(this);
        mCrashBanner.setOrientation(LinearLayout.HORIZONTAL);
        mCrashBanner.setGravity(Gravity.CENTER_VERTICAL);
        mCrashBanner.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable crashBg = new GradientDrawable();
        crashBg.setColor(Color.parseColor("#FEF2F2"));
        crashBg.setCornerRadius(dp(12));
        crashBg.setStroke(dp(1), Color.parseColor("#EF4444"));
        mCrashBanner.setBackground(crashBg);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.setMargins(dp(12), dp(4), dp(12), dp(6));
        mCrashBanner.setLayoutParams(cbLp);

        TextView tvCrashHint = new TextView(this);
        tvCrashHint.setText("⚠️ 检测到上次异常闪退日志，点此一键查看/复制堆栈");
        tvCrashHint.setTextColor(Color.parseColor("#B91C1C"));
        tvCrashHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        tvCrashHint.getPaint().setFakeBoldText(true);
        mCrashBanner.addView(tvCrashHint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnCrashView = new TextView(this);
        btnCrashView.setText("查看");
        btnCrashView.setTextColor(Color.WHITE);
        btnCrashView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnCrashView.setPadding(dp(12), dp(5), dp(12), dp(5));
        GradientDrawable cvBg = new GradientDrawable();
        cvBg.setColor(Color.parseColor("#DC2626"));
        cvBg.setCornerRadius(dp(8));
        btnCrashView.setBackground(cvBg);
        mCrashBanner.addView(btnCrashView);
        mCrashBanner.setVisibility(View.GONE);
        scrollBody.addView(mCrashBanner);

        mTvSummary = new TextView(this);
        mTvSummary.setPadding(dp(16), dp(2), dp(16), dp(6));
        mTvSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mTvSummary.setTextColor(Color.parseColor("#607D8B"));
        scrollBody.addView(mTvSummary);

        mListContainer = new LinearLayout(this);
        mListContainer.setOrientation(LinearLayout.VERTICAL);
        mListContainer.setPadding(dp(12), dp(2), dp(12), dp(20));
        scrollBody.addView(mListContainer);

        scrollView.addView(scrollBody);
        root.addView(scrollView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private String buildLiveStatusText() {
        boolean overlayOn = Settings.canDrawOverlays(this);
        String shizukuStatus = ShizukuBridge.getStatusText();
        boolean xposedOn = XposedEnableUtil.isEnable();

        int mode = OfflineOcrEngine.getSelectedMode();
        String engineName = OfflineOcrEngine.getModeDisplayName(mode);
        String timingDetail = "";
        if (OfflineOcrEngine.STATS.lastElapsedMs > 0) {
            timingDetail = "（上次 " + OfflineOcrEngine.STATS.lastElapsedMs + "ms）";
        }
        boolean accessSettingOn = BigBangMonitorService.isAccessibilitySettingsOn(this);
        boolean accessRunning = BigBangMonitorService.isServiceRunning();
        String accessDesc = accessRunning ? "已运行（0%空闲功耗）"
                : (accessSettingOn ? "已勾选但被系统断开（点一键授权恢复）" : "未开启");

        int maxLimit = TextVaultManager.getMaxHistoryCount();
        String clipDesc = (TextVaultManager.isClipboardCaptureEnabled() ? "已开" : "已关")
                + " · 上限 " + (maxLimit == 0 ? "无限" : (maxLimit + "条"))
                + " · 双击输入框 " + (TextVaultManager.isInputDoubleTapEnabled()
                ? (TextVaultManager.getInputDoubleTapIntervalMs() + "ms") : "已关");

        String overlayTier = accessRunning ? "无障碍穿透级（支付宝/支付页常驻可见）"
                : (overlayOn ? "普通悬浮窗" : "未授权");
        return "无障碍：" + accessDesc
                + "\n侧边条层级：" + overlayTier
                + "\n特权引擎：" + shizukuStatus + "  |  Vector/LSPosed：" + (xposedOn ? "已激活" : "未勾选")
                + "\n剪贴板历史：" + clipDesc
                + "\n离线引擎：" + engineName + timingDetail + " + Jieba 35万词";
    }

    /**
     * Unified sleek BottomSheet holding all control, export, and batch tools — keeping the
     * main History screen 100% clean and focused on Search + History Entries.
     */
    private void showToolsBottomSheet() {
        try {
            if (mToolsSheet != null && mToolsSheet.isShowing()) {
                mToolsSheet.dismiss();
            }
        } catch (Throwable ignored) {
        }

        BottomSheetDialog sheet = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(14), dp(16), dp(22));
        panel.setBackgroundColor(Color.parseColor("#F8FAFC"));

        // Header row
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("万能分词 · 功能与系统状态");
        title.setTextColor(Color.parseColor("#0F172A"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.getPaint().setFakeBoldText(true);
        headerRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeTv = new TextView(this);
        closeTv.setText("关闭 ✕");
        closeTv.setTextColor(Color.parseColor("#64748B"));
        closeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        closeTv.setPadding(dp(8), dp(4), dp(4), dp(4));
        closeTv.setOnClickListener(v -> sheet.dismiss());
        headerRow.addView(closeTv);
        panel.addView(headerRow);

        // Live status summary box
        TextView tvStatus = new TextView(this);
        tvStatus.setText(buildLiveStatusText());
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        tvStatus.setLineSpacing(dp(2), 1.0f);
        tvStatus.setTextColor(Color.parseColor("#334155"));
        tvStatus.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable statusBg = new GradientDrawable();
        statusBg.setColor(Color.WHITE);
        statusBg.setCornerRadius(dp(12));
        statusBg.setStroke(dp(1), Color.parseColor("#E2E8F0"));
        tvStatus.setBackground(statusBg);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = dp(10);
        panel.addView(tvStatus, stLp);

        // Section 1: Core Control & Settings
        panel.addView(makeSectionLabel("设置中心与词典工具"));

        LinearLayout rowSettings = makeButtonRow();
        Button btnFullSettings = makeActionButton("⚙ 完整设置中心", "#1565C0", false);
        btnFullSettings.setOnClickListener(v -> {
            sheet.dismiss();
            Intent i = new Intent(this, SettingActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        });
        Button btnSearchEngines = makeActionButton("🔍 搜索引擎设置", "#00838F", true);
        btnSearchEngines.setOnClickListener(v -> {
            sheet.dismiss();
            startActivity(new Intent(this, SearchEngineActivity.class));
        });
        rowSettings.addView(btnFullSettings);
        rowSettings.addView(btnSearchEngines);
        panel.addView(rowSettings);

        LinearLayout rowDict = makeButtonRow();
        Button btnOfflineDict = makeActionButton("📖 离线中文字典 · 词典 · 成语 · 智能翻译", "#00695C", true);
        btnOfflineDict.setOnClickListener(v -> {
            sheet.dismiss();
            openOfflineDictionaryTool();
        });
        rowDict.addView(btnOfflineDict);
        panel.addView(rowDict);

        panel.addView(makeSectionLabel("核心控制与权限"));

        LinearLayout row1 = makeButtonRow();
        Button btnFloatBar = makeActionButton("开启悬浮球", "#00897B", false);
        btnFloatBar.setOnClickListener(v -> {
            sheet.dismiss();
            startFloatingBallAndMinimize();
        });
        Button btnShizuku = makeActionButton("Root / Shizuku 授权", "#F4511E", true);
        btnShizuku.setOnClickListener(v -> {
            sheet.dismiss();
            handleShizukuAction();
        });
        row1.addView(btnFloatBar);
        row1.addView(btnShizuku);
        panel.addView(row1);

        LinearLayout row2 = makeButtonRow();
        Button btnClipCfg = makeActionButton("剪贴板与双击设置", "#283593", false);
        btnClipCfg.setOnClickListener(v -> {
            sheet.dismiss();
            ClipboardSettingsDialog.show(this, this::refreshUi);
        });
        Button btnAccess = makeActionButton("无障碍服务设置", "#1E88E5", true);
        btnAccess.setOnClickListener(v -> {
            sheet.dismiss();
            openAccessibilitySettings();
        });
        row2.addView(btnClipCfg);
        row2.addView(btnAccess);
        panel.addView(row2);

        LinearLayout rowOcr = makeButtonRow();
        int mode = OfflineOcrEngine.getSelectedMode();
        Button btnOcrMode = makeActionButton(
                "离线 OCR 模式：" + (mode == OfflineOcrEngine.MODE_FAST_640 ? "流畅 768px（点此切超清）" : "超清 1088px（点此切流畅）"),
                "#8E24AA", true);
        btnOcrMode.setOnClickListener(v -> {
            toggleOcrMode();
            int updatedMode = OfflineOcrEngine.getSelectedMode();
            btnOcrMode.setText("离线 OCR 模式：" + (updatedMode == OfflineOcrEngine.MODE_FAST_640
                    ? "流畅 768px（点此切超清）" : "超清 1088px（点此切流畅）"));
            tvStatus.setText(buildLiveStatusText());
        });
        rowOcr.addView(btnOcrMode);
        panel.addView(rowOcr);

        LinearLayout rowSniffer = makeButtonRow();
        Button btnCacheSniffer = makeActionButton("📂 应用缓存探测 & 另存为（定位下载文件/图片）", "#00695C", true);
        btnCacheSniffer.setOnClickListener(v -> {
            sheet.dismiss();
            startActivity(new Intent(this, AppCacheSnifferActivity.class));
        });
        rowSniffer.addView(btnCacheSniffer);
        panel.addView(rowSniffer);

        // Section 2: Export & Backup
        panel.addView(makeSectionLabel("导出与数据备份"));

        LinearLayout row3 = makeButtonRow();
        Button btnExportMd = makeActionButton("导出 .md", "#43A047", false);
        btnExportMd.setOnClickListener(v -> {
            sheet.dismiss();
            doExport(TextVaultManager.ExportFormat.MARKDOWN);
        });
        Button btnExportTxt = makeActionButton("导出 .txt", "#2E7D32", false);
        btnExportTxt.setOnClickListener(v -> {
            sheet.dismiss();
            doExport(TextVaultManager.ExportFormat.TXT);
        });
        Button btnExportJson = makeActionButton("备份 .json", "#00838F", true);
        btnExportJson.setOnClickListener(v -> {
            sheet.dismiss();
            doExport(TextVaultManager.ExportFormat.JSON);
        });
        row3.addView(btnExportMd);
        row3.addView(btnExportTxt);
        row3.addView(btnExportJson);
        panel.addView(row3);

        // Section 3: Batch Tools
        panel.addView(makeSectionLabel("历史批量整理"));

        LinearLayout row4 = makeButtonRow();
        Button btnLinks = makeActionButton("提取全部链接", "#0277BD", false);
        btnLinks.setOnClickListener(v -> {
            sheet.dismiss();
            showExtractLinksDialog();
        });
        Button btnCopyAll = makeActionButton("复制全部文字", "#5E35B1", true);
        btnCopyAll.setOnClickListener(v -> {
            sheet.dismiss();
            copyAllText();
        });
        row4.addView(btnLinks);
        row4.addView(btnCopyAll);
        panel.addView(row4);

        LinearLayout row5 = makeButtonRow();
        Button btnClearUnpinned = makeActionButton("清理普通历史", "#EF6C00", false);
        btnClearUnpinned.setOnClickListener(v -> {
            sheet.dismiss();
            confirmClearUnpinned();
        });
        Button btnClear = makeActionButton("清空全部历史", "#C62828", true);
        btnClear.setOnClickListener(v -> {
            sheet.dismiss();
            confirmClearAll();
        });
        row5.addView(btnClearUnpinned);
        row5.addView(btnClear);
        panel.addView(row5);

        scroll.addView(panel);
        sheet.setContentView(scroll);
        mToolsSheet = sheet;
        sheet.show();
    }

    private void openOfflineDictionaryTool() {
        Intent i = new Intent(this, BigBangActivity.class);
        i.putExtra(BigBangActivity.EXTRA_OPEN_DICT_DIRECT, true);
        i.putExtra(BigBangActivity.EXTRA_FROM_VAULT, true);
        startActivity(i);
    }

    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#64748B"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        lp.bottomMargin = dp(2);
        tv.setLayoutParams(lp);
        return tv;
    }

    private boolean hasAnyActiveFilter() {
        return mFilterFavorite || mFilterPinned || mFilterLink
                || !TextVaultManager.CAT_ALL.equals(mFilterContentType);
    }

    private void rebuildCategoryPills() {
        rebuildCategoryPills(-1, -1);
    }

    private void rebuildCategoryPills(int favCount, int pinCount) {
        if (mCatRow == null) return;
        mCatRow.removeAllViews();

        // 1. Reset-all chip ("全部")
        boolean isAll = !hasAnyActiveFilter();
        addFilterChip("全部", isAll, "#00897B", v -> {
            mFilterFavorite = false;
            mFilterPinned = false;
            mFilterLink = false;
            mFilterContentType = TextVaultManager.CAT_ALL;
            renderFilteredList();
        });

        // 2. Combinable multi-state chips: ⭐ 收藏, 📌 置顶, 🔗 链接 (can be toggled together with search & types!)
        String favLabel = favCount > 0 ? ("⭐ 收藏 " + favCount) : "⭐ 收藏";
        addFilterChip(favLabel, mFilterFavorite, "#D81B60", v -> {
            mFilterFavorite = !mFilterFavorite;
            renderFilteredList();
        });

        String pinLabel = pinCount > 0 ? ("📌 置顶 " + pinCount) : "📌 置顶";
        addFilterChip(pinLabel, mFilterPinned, "#D97706", v -> {
            mFilterPinned = !mFilterPinned;
            renderFilteredList();
        });

        // 3. Content-type filters (can combine freely with ⭐ 收藏 / 📌 置顶 / 🔗 链接 / search keywords!)
        String[][] types = new String[][]{
                {TextVaultManager.CAT_TEXT, "文字"},
                {TextVaultManager.CAT_IMAGE, "🖼️ 图片"},
                {TextVaultManager.CAT_FILE, "📎 文件"}
        };
        for (String[] pair : types) {
            final String key = pair[0];
            boolean active = key.equals(mFilterContentType);
            addFilterChip(pair[1], active, "#00897B", v -> {
                mFilterContentType = active ? TextVaultManager.CAT_ALL : key;
                renderFilteredList();
            });
        }

        addFilterChip("🔗 链接", mFilterLink, "#0284C7", v -> {
            mFilterLink = !mFilterLink;
            renderFilteredList();
        });
    }

    private void addFilterChip(String label, boolean active, String activeColorHex, View.OnClickListener listener) {
        TextView chip = new TextView(this);
        chip.setText(label);
        chip.setTextColor(active ? Color.WHITE : Color.parseColor("#334155"));
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        chip.getPaint().setFakeBoldText(active);
        chip.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(active ? Color.parseColor(activeColorHex) : Color.WHITE);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), active ? Color.parseColor(activeColorHex) : Color.parseColor("#CBD5E1"));
        chip.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        chip.setOnClickListener(listener);
        mCatRow.addView(chip, lp);
    }

    private LinearLayout makeButtonRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(7);
        row.setLayoutParams(lp);
        return row;
    }

    private Button makeActionButton(String text, String colorHex, boolean isLastInRow) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setAllCaps(false);
        btn.setPadding(dp(4), 0, dp(4), 0);
        btn.setMinHeight(0);
        btn.setMinimumHeight(0);
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(colorHex));
        d.setCornerRadius(dp(8));
        btn.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        lp.rightMargin = isLastInRow ? 0 : dp(7);
        btn.setLayoutParams(lp);
        return btn;
    }

    private void refreshUi() {
        // Show prominent clickable banner only if a crash log exists
        File crashFile = com.forfan.bigbang.BigBangApp.getLastCrashFile();
        if (mCrashBanner != null) {
            if (crashFile != null && crashFile.exists() && crashFile.length() > 0) {
                mCrashBanner.setVisibility(View.VISIBLE);
                mCrashBanner.setOnClickListener(v -> showCrashLogDialog(crashFile));
            } else {
                mCrashBanner.setVisibility(View.GONE);
            }
        }
        renderFilteredList();
    }

    private void renderFilteredList() {
        List<TextVaultManager.VaultEntry> allEntries = TextVaultManager.getInstance(this).loadEntries();
        List<TextVaultManager.VaultEntry> filtered = TextVaultManager.getInstance(this)
                .searchEntries(mCurrentQuery, mFilterContentType, mFilterFavorite, mFilterPinned, mFilterLink);

        int favCount = 0;
        int pinCount = 0;
        int imgCount = 0;
        int fileCount = 0;
        int totalChars = 0;
        for (TextVaultManager.VaultEntry e : allEntries) {
            if (e.favorite) favCount++;
            if (e.pinned) pinCount++;
            if (e.isImage()) imgCount++;
            else if (e.isFile()) fileCount++;
            else if (e.text != null) totalChars += e.text.length();
        }
        rebuildCategoryPills(favCount, pinCount);

        String filterHint;
        if (!TextUtils.isEmpty(mCurrentQuery) || hasAnyActiveFilter()) {
            StringBuilder activeDesc = new StringBuilder();
            if (mFilterFavorite) activeDesc.append("⭐收藏");
            if (mFilterPinned) {
                if (activeDesc.length() > 0) activeDesc.append("+");
                activeDesc.append("📌置顶");
            }
            if (mFilterLink) {
                if (activeDesc.length() > 0) activeDesc.append("+");
                activeDesc.append("🔗链接");
            }
            if (!TextVaultManager.CAT_ALL.equals(mFilterContentType)) {
                if (activeDesc.length() > 0) activeDesc.append("+");
                activeDesc.append(TextVaultManager.CAT_IMAGE.equals(mFilterContentType) ? "图片"
                        : (TextVaultManager.CAT_FILE.equals(mFilterContentType) ? "文件" : "文字"));
            }
            String cond = activeDesc.length() > 0 ? (" [" + activeDesc + "]") : "";
            filterHint = "筛选命中 " + filtered.size() + " / 共 " + allEntries.size() + " 条" + cond + "（可多选标签叠加过滤）";
        } else {
            filterHint = "共 " + allEntries.size() + " 条（⭐ 收藏 " + favCount + " 永久存储 · 📌 置顶 " + pinCount
                    + " · 图 " + imgCount + " · 文件 " + fileCount + " · " + totalChars + " 字）";
        }
        mTvSummary.setText(filterHint);

        mListContainer.removeAllViews();
        if (filtered.isEmpty()) {
            TextView empty = new TextView(this);
            if (!allEntries.isEmpty()) {
                empty.setText("当前组合筛选条件或关键词下没有匹配记录。\n点「全部」或清空搜索框即可查看全部 " + allEntries.size() + " 条历史。");
            } else {
                empty.setText("暂无历史记录。\n\n万能分词超级历史与永久收藏指南：\n"
                        + "• 全系统自动收纳：在任意 App 复制文字/图片/文件，或在分词中点击复制，全部自动归档！\n"
                        + "• ⭐ 永久收藏：点击条目上的「收藏」即可永久保存，永不被数量上限或一键清理删除。\n"
                        + "• 多状态组合搜索：支持同时勾选「⭐ 收藏」「📌 置顶」「🔗 链接」与内容类型叠加筛选。\n"
                        + "• 任意输入框快速双击：连点两下秒弹悬浮历史，支持直接粘贴或原位「分词粘贴」。");
            }
            empty.setTextColor(Color.parseColor("#64748B"));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            empty.setLineSpacing(dp(3), 1.0f);
            empty.setPadding(dp(12), dp(24), dp(12), dp(24));
            mListContainer.addView(empty);
            return;
        }

        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault());
        int renderCap = Math.min(filtered.size(), 150);
        for (int i = 0; i < renderCap; i++) {
            mListContainer.addView(buildEntryCard(filtered.get(i), fmt));
        }
        if (filtered.size() > renderCap) {
            TextView more = new TextView(this);
            more.setText("已流畅渲染前 " + renderCap + " 条，使用顶部搜索栏可秒查其余 " + (filtered.size() - renderCap) + " 条");
            more.setTextColor(Color.parseColor("#64748B"));
            more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            more.setGravity(Gravity.CENTER);
            more.setPadding(dp(8), dp(12), dp(8), dp(12));
            mListContainer.addView(more);
        }
    }

    private View buildEntryCard(final TextVaultManager.VaultEntry entry, SimpleDateFormat fmt) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        int cardFill = entry.pinned ? Color.parseColor("#FFFBEB")
                : (entry.favorite ? Color.parseColor("#FFF5F8") : Color.WHITE);
        int cardStroke = entry.pinned ? Color.parseColor("#F59E0B")
                : (entry.favorite ? Color.parseColor("#F472B6") : Color.parseColor("#E2E8F0"));
        bg.setColor(cardFill);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), cardStroke);
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        card.setLayoutParams(lp);

        TextView header = new TextView(this);
        String pinTag = entry.pinned ? "📌 置顶 · " : "";
        String favTag = entry.favorite ? "⭐ 已收藏 · " : "";
        String linkTag = entry.containsLink() ? " · 🔗含链接" : "";
        String sizeStr = entry.isText()
                ? ((entry.text == null ? 0 : entry.text.length()) + " 字")
                : TextVaultManager.formatFileSize(entry.fileSize);
        header.setText(pinTag + favTag + fmt.format(new Date(entry.timestamp)) + "  •  " + entry.method + "  •  " + sizeStr + linkTag);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        int hdrColor = entry.pinned ? Color.parseColor("#B45309")
                : (entry.favorite ? Color.parseColor("#BE185D") : Color.parseColor("#00897B"));
        header.setTextColor(hdrColor);
        header.getPaint().setFakeBoldText(entry.pinned || entry.favorite);
        card.addView(header);

        if (entry.isImage()) {
            LinearLayout mediaRow = new LinearLayout(this);
            mediaRow.setOrientation(LinearLayout.HORIZONTAL);
            mediaRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mrLp.topMargin = dp(6);

            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Bitmap bmp = decodeThumbnail(entry.mediaPath, dp(76));
            if (bmp != null) {
                thumb.setImageBitmap(bmp);
            } else {
                thumb.setBackgroundColor(Color.parseColor("#E2E8F0"));
            }
            thumb.setOnClickListener(v -> showFullImageDialog(entry));
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(dp(76), dp(76));
            tLp.rightMargin = dp(10);
            mediaRow.addView(thumb, tLp);

            TextView info = new TextView(this);
            info.setText("🖼️ " + (TextUtils.isEmpty(entry.fileName) ? "剪贴板图片" : entry.fileName)
                    + "\n大小：" + TextVaultManager.formatFileSize(entry.fileSize)
                    + "\n轻点缩略图查看大图 · 一键离线 OCR 提字");
            info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            info.setTextColor(Color.parseColor("#1E293B"));
            info.setLineSpacing(dp(2), 1.0f);
            mediaRow.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(mediaRow, mrLp);
        } else if (entry.isFile()) {
            TextView fileInfo = new TextView(this);
            fileInfo.setText("📎 " + (TextUtils.isEmpty(entry.fileName) ? entry.text : entry.fileName)
                    + "\n类型：" + (TextUtils.isEmpty(entry.mimeType) ? "通用文件" : entry.mimeType)
                    + "  •  " + TextVaultManager.formatFileSize(entry.fileSize));
            fileInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            fileInfo.setTextColor(Color.parseColor("#1E293B"));
            fileInfo.setLineSpacing(dp(2), 1.0f);
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fLp.topMargin = dp(6);
            card.addView(fileInfo, fLp);
        } else {
            TextView preview = new TextView(this);
            preview.setText(entry.text);
            preview.setMaxLines(6);
            preview.setEllipsize(TextUtils.TruncateAt.END);
            preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            preview.setTextColor(Color.parseColor("#1E293B"));
            LinearLayout.LayoutParams preLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            preLp.topMargin = dp(4);
            card.addView(preview, preLp);
            card.setOnClickListener(v -> openInBigBang(entry.text));
        }

        // Quick 1-tap action bar right on each history card
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.topMargin = dp(8);
        actionRow.setLayoutParams(actLp);

        String favBtnText = entry.favorite ? "已收藏" : "收藏";
        String favBtnColor = entry.favorite ? "#D81B60" : "#7E57C2";

        if (entry.isImage()) {
            actionRow.addView(makeCardChip("粘贴", "#00ACC1", false, v -> pasteBackToPreviousApp(entry)));
            actionRow.addView(makeCardChip("OCR", "#8E24AA", false, v -> runImageOcr(entry)));
            actionRow.addView(makeCardChip(favBtnText, favBtnColor, false, v -> toggleFavoriteEntry(entry)));
            actionRow.addView(makeCardChip("复制", "#00897B", false, v -> copyMediaEntry(entry)));
            actionRow.addView(makeCardChip("相册", "#1E88E5", false, v -> saveImageToGallery(entry)));
            actionRow.addView(makeCardChip(entry.pinned ? "取顶" : "置顶", "#D97706", false, v -> togglePinEntry(entry)));
            actionRow.addView(makeCardChip("删", "#E53935", true, v -> deleteEntryAndRefresh(entry)));
        } else if (entry.isFile()) {
            actionRow.addView(makeCardChip("粘贴", "#00ACC1", false, v -> pasteBackToPreviousApp(entry)));
            actionRow.addView(makeCardChip(favBtnText, favBtnColor, false, v -> toggleFavoriteEntry(entry)));
            actionRow.addView(makeCardChip("复制", "#00897B", false, v -> copyMediaEntry(entry)));
            actionRow.addView(makeCardChip("分享", "#1E88E5", false, v -> shareMediaEntry(entry)));
            actionRow.addView(makeCardChip(entry.pinned ? "取顶" : "置顶", "#D97706", false, v -> togglePinEntry(entry)));
            actionRow.addView(makeCardChip("删", "#E53935", true, v -> deleteEntryAndRefresh(entry)));
        } else {
            actionRow.addView(makeCardChip("粘贴", "#00ACC1", false, v -> pasteBackToPreviousApp(entry)));
            actionRow.addView(makeCardChip("分词", "#1E88E5", false, v -> openInBigBang(entry.text)));
            actionRow.addView(makeCardChip(favBtnText, favBtnColor, false, v -> toggleFavoriteEntry(entry)));
            actionRow.addView(makeCardChip("复制", "#00897B", false, v -> copyToClipboard(entry.text)));
            actionRow.addView(makeCardChip("编辑", "#546E7A", false, v -> showEntryDetailDialog(entry)));
            actionRow.addView(makeCardChip(entry.pinned ? "取顶" : "置顶", "#D97706", false, v -> togglePinEntry(entry)));
            actionRow.addView(makeCardChip("删", "#E53935", true, v -> deleteEntryAndRefresh(entry)));
        }
        card.addView(actionRow);
        return card;
    }

    private Button makeCardChip(String text, String colorHex, boolean isLast, View.OnClickListener listener) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
        btn.setAllCaps(false);
        btn.setSingleLine(true);
        btn.setPadding(dp(2), 0, dp(2), 0);
        btn.setMinHeight(0);
        btn.setMinimumHeight(0);
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(colorHex));
        d.setCornerRadius(dp(7));
        btn.setBackground(d);
        boolean compact = text.length() <= 1;
        float weight = compact ? 0f : (text.length() >= 3 ? 1.28f : 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                compact ? dp(28) : 0, dp(32), weight);
        lp.rightMargin = isLast ? 0 : dp(3);
        btn.setLayoutParams(lp);
        btn.setOnClickListener(listener);
        return btn;
    }

    /**
     * Copies the selected entry to clipboard while TextVaultActivity holds focus, instantly yields back
     * to the previous foreground app (even non-EditText screens like Dialer!), and triggers the
     * foreground-settled universal paste cascade.
     */
    private void pasteBackToPreviousApp(final TextVaultManager.VaultEntry entry) {
        if (entry == null) return;
        final TextVaultManager vault = TextVaultManager.getInstance(this);
        if (entry.isImage() || entry.isFile()) {
            boolean ok = vault.copyEntryToClipboard(this, entry);
            if (!ok) {
                ToastUtil.show("本地文件已丢失，无法粘贴");
                return;
            }
        } else {
            String text = entry.text;
            if (TextUtils.isEmpty(text)) {
                ToastUtil.show("内容为空");
                return;
            }
            vault.markSelfClipboardWrite(text);
            vault.armClipboardGuard(text, "");
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("WanNengFenCi", text));
                }
            } catch (Throwable ignored) {
            }
        }

        String targetPkg = mReturnTargetPkg;
        if (TextUtils.isEmpty(targetPkg) || getPackageName().equals(targetPkg)) {
            targetPkg = BigBangMonitorService.getLastForegroundPackage();
        }
        if (getPackageName().equals(targetPkg)) {
            targetPkg = "";
        }

        // Immediately return to the underlying app (never exposes SettingActivity underneath!)
        moveTaskToBack(true);
        overridePendingTransition(0, 0);

        if (BigBangMonitorService.isServiceRunning()) {
            Intent pasteIntent = new Intent(ConstantUtil.VAULT_PASTE_TO_INPUT_BROADCAST);
            pasteIntent.setPackage(getPackageName());
            pasteIntent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            pasteIntent.putExtra(ConstantUtil.EXTRA_PASTE_WAIT_FOREGROUND, true);
            if (entry.isImage() || entry.isFile()) {
                pasteIntent.putExtra(ConstantUtil.EXTRA_PASTE_ENTRY_ID, entry.id);
            } else {
                pasteIntent.putExtra(ConstantUtil.EXTRA_PASTE_TEXT, entry.text);
            }
            if (!TextUtils.isEmpty(targetPkg)) {
                pasteIntent.putExtra(ConstantUtil.EXTRA_VAULT_PKG, targetPkg);
            }
            getApplicationContext().sendBroadcast(pasteIntent);
        } else if (ShizukuBridge.isPermissionGranted()) {
            new Thread(() -> {
                try {
                    Thread.sleep(380);
                    ShizukuBridge.runShellForText("input keyevent 279");
                } catch (Throwable ignored) {
                }
                runOnUiThread(() -> ToastUtil.show("已触发粘贴并写入剪贴板"));
            }, "BigBang-HistoryDirectPaste").start();
        } else {
            ToastUtil.show("已写入剪贴板并返回原界面，可直接粘贴");
        }
    }

    private void togglePinEntry(TextVaultManager.VaultEntry entry) {
        boolean pinned = TextVaultManager.getInstance(this).togglePin(entry.id);
        ToastUtil.show(pinned ? "📌 已置顶（永不被上限自动清理）" : "已取消置顶");
        renderFilteredList();
    }

    private void toggleFavoriteEntry(TextVaultManager.VaultEntry entry) {
        boolean fav = TextVaultManager.getInstance(this).toggleFavorite(entry.id);
        ToastUtil.show(fav ? "⭐ 已收藏（永久存储，永不自动清理）" : "已取消收藏");
        renderFilteredList();
    }

    private void deleteEntryAndRefresh(TextVaultManager.VaultEntry entry) {
        if (entry != null && entry.favorite) {
            new AlertDialog.Builder(this)
                    .setTitle("删除已收藏记录")
                    .setMessage("该内容已标记为 ⭐ 永久收藏，确定要彻底删除吗？")
                    .setPositiveButton("确认删除", (d, w) -> {
                        TextVaultManager.getInstance(this).deleteEntry(entry.id);
                        ToastUtil.show("已删除");
                        renderFilteredList();
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        TextVaultManager.getInstance(this).deleteEntry(entry.id);
        ToastUtil.show("已删除");
        renderFilteredList();
    }

    private void copyMediaEntry(TextVaultManager.VaultEntry entry) {
        boolean ok = TextVaultManager.getInstance(this).copyEntryToClipboard(this, entry);
        ToastUtil.show(ok ? "已复制到系统剪贴板，可前往目标应用粘贴" : "本地文件已丢失，无法复制");
    }

    private void shareMediaEntry(TextVaultManager.VaultEntry entry) {
        if (TextUtils.isEmpty(entry.mediaPath) || !new File(entry.mediaPath).exists()) {
            ToastUtil.show("本地文件不存在");
            return;
        }
        try {
            com.forfan.bigbang.vault.AppCacheSniffer.shareFileCompat(
                    this,
                    new File(entry.mediaPath),
                    TextUtils.isEmpty(entry.mimeType) ? "*/*" : entry.mimeType,
                    "分享历史文件");
        } catch (Throwable e) {
            ToastUtil.show("分享失败: " + e.getMessage());
        }
    }

    private void runImageOcr(TextVaultManager.VaultEntry entry) {
        if (TextUtils.isEmpty(entry.mediaPath) || !new File(entry.mediaPath).exists()) {
            ToastUtil.show("本地图片不存在");
            return;
        }
        ToastUtil.show("PP-OCRv6 正在离线识别图片文字…");
        OfflineOcrEngine.recognizeFile(entry.mediaPath, new OfflineOcrEngine.Callback() {
            @Override
            public void onSuccess(String recognizedText) {
                TextVaultManager.getInstance(TextVaultActivity.this)
                        .addEntry(entry.sourcePackage, "历史图片OCR", recognizedText, "离线OCR");
                ToastUtil.show("识别完成（" + recognizedText.length() + " 字），已存入历史");
                openInBigBang(recognizedText);
            }

            @Override
            public void onError(Throwable throwable) {
                ToastUtil.show("图片识图失败: " + throwable.getMessage());
            }
        });
    }

    private void saveImageToGallery(TextVaultManager.VaultEntry entry) {
        if (TextUtils.isEmpty(entry.mediaPath) || !new File(entry.mediaPath).exists()) {
            ToastUtil.show("本地图片不存在");
            return;
        }
        try {
            File src = new File(entry.mediaPath);
            String name = TextUtils.isEmpty(entry.fileName) ? ("WanNengFenCi_" + System.currentTimeMillis() + ".png") : entry.fileName;
            String mime = TextUtils.isEmpty(entry.mimeType) ? "image/png" : entry.mimeType;
            ContentResolver cr = getContentResolver();
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            cv.put(MediaStore.Images.Media.MIME_TYPE, mime);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/WanNengFenCi");
            }
            Uri outUri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (outUri != null) {
                try (FileInputStream fis = new FileInputStream(src);
                     OutputStream os = cr.openOutputStream(outUri)) {
                    if (os != null) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = fis.read(buf)) != -1) os.write(buf, 0, n);
                        os.flush();
                    }
                }
                ToastUtil.show("已保存到相册 Pictures/WanNengFenCi");
            } else {
                shareMediaEntry(entry);
            }
        } catch (Throwable e) {
            shareMediaEntry(entry);
        }
    }

    private void showFullImageDialog(TextVaultManager.VaultEntry entry) {
        if (TextUtils.isEmpty(entry.mediaPath) || !new File(entry.mediaPath).exists()) {
            ToastUtil.show("本地图片不存在");
            return;
        }
        Bitmap bmp = decodeThumbnail(entry.mediaPath, 1080);
        if (bmp == null) return;
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(bmp);
        iv.setAdjustViewBounds(true);
        iv.setPadding(dp(8), dp(8), dp(8), dp(8));
        new AlertDialog.Builder(this)
                .setTitle(TextUtils.isEmpty(entry.fileName) ? "历史图片预览" : entry.fileName)
                .setView(iv)
                .setPositiveButton("离线 OCR 提字", (d, w) -> runImageOcr(entry))
                .setNeutralButton("分享图片", (d, w) -> shareMediaEntry(entry))
                .setNegativeButton("关闭", null)
                .show();
    }

    private Bitmap decodeThumbnail(String path, int reqPx) {
        if (TextUtils.isEmpty(path)) return null;
        File f = new File(path);
        if (!f.exists()) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, opts);
            int sample = 1;
            int minSide = Math.min(opts.outWidth, opts.outHeight);
            while (minSide / sample > reqPx * 2) sample *= 2;
            BitmapFactory.Options dec = new BitmapFactory.Options();
            dec.inSampleSize = sample;
            return BitmapFactory.decodeFile(path, dec);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void showExtractLinksDialog() {
        String links = TextVaultManager.getInstance(this).extractAllLinks();
        if (TextUtils.isEmpty(links)) {
            ToastUtil.show("历史记录中暂未发现网址链接");
            return;
        }
        int count = links.split("\n").length;
        EditText edit = new EditText(this);
        edit.setText(links);
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        edit.setPadding(dp(14), dp(12), dp(14), dp(12));
        edit.setMinLines(6);
        edit.setMaxLines(14);
        new AlertDialog.Builder(this)
                .setTitle("🔗 已智能提取 " + count + " 条唯一链接")
                .setView(edit)
                .setPositiveButton("复制全部链接", (d, w) -> {
                    String out = edit.getText().toString();
                    if (!TextUtils.isEmpty(out.trim())) {
                        TextVaultManager.getInstance(this).addEntry("", "提取链接", out, "编辑复制");
                        renderFilteredList();
                    }
                    copyToClipboard(out, "已复制并存入历史（" + out.length() + " 字）");
                })
                .setNeutralButton("发送到分词", (d, w) -> openInBigBang(edit.getText().toString()))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void confirmClearUnpinned() {
        new AlertDialog.Builder(this)
                .setTitle("清理普通历史")
                .setMessage("将清空所有未收藏且未置顶的普通记录，您 ⭐ 收藏与 📌 置顶的重要文字、图片和文件将永久保留。")
                .setPositiveButton("确认清理", (d, w) -> {
                    int removed = TextVaultManager.getInstance(this).clearUnpinned();
                    ToastUtil.show("已清理 " + removed + " 条普通记录，收藏与置顶项已保留");
                    renderFilteredList();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void openInBigBang(String text) {
        if (TextUtils.isEmpty(text)) return;
        Intent intent = new Intent(this, BigBangActivity.class);
        intent.putExtra(BigBangActivity.TO_SPLIT_STR, text);
        intent.putExtra(BigBangActivity.EXTRA_FROM_VAULT, true);
        startActivity(intent);
    }

    private void showEntryDetailDialog(final TextVaultManager.VaultEntry entry) {
        EditText edit = new EditText(this) {
            @Override
            public boolean onTextContextMenuItem(int id) {
                CharSequence cs = getText();
                int s = Math.max(0, Math.min(getSelectionStart(), getSelectionEnd()));
                int e = Math.max(0, Math.max(getSelectionStart(), getSelectionEnd()));
                String slice = (cs != null && e > s && e <= cs.length())
                        ? cs.subSequence(s, e).toString()
                        : (cs != null ? cs.toString() : "");
                boolean handled = super.onTextContextMenuItem(id);
                if (handled && (id == android.R.id.copy || id == android.R.id.cut) && !TextUtils.isEmpty(slice.trim())) {
                    TextVaultManager vault = TextVaultManager.getInstance(TextVaultActivity.this);
                    vault.addEntry(entry.sourcePackage, "历史编辑复制", slice, "编辑复制");
                    vault.markSelfClipboardWrite(slice);
                    post(() -> {
                        ToastUtil.show("已复制并加入历史（" + slice.length() + " 字）");
                        renderFilteredList();
                    });
                }
                return handled;
            }
        };
        edit.setText(entry.text);
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        edit.setPadding(dp(14), dp(12), dp(14), dp(12));
        edit.setGravity(Gravity.TOP | Gravity.START);
        edit.setMinLines(8);

        new AlertDialog.Builder(this)
                .setTitle(TextUtils.isEmpty(entry.title) ? "编辑历史记录" : entry.title)
                .setView(edit)
                .setPositiveButton("保存修改", (d, w) -> {
                    TextVaultManager.getInstance(this).updateEntryText(entry.id, edit.getText().toString());
                    ToastUtil.show("已保存");
                    renderFilteredList();
                })
                .setNeutralButton("复制/分词", (d, w) -> {
                    String currentText = edit.getText().toString();
                    if (TextUtils.isEmpty(currentText.trim())) {
                        ToastUtil.show("内容为空");
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setItems(new String[]{"复制并加入历史（保留原条）", "覆盖原条并复制", "发送到万能分词"}, (d2, which) -> {
                                if (which == 0) {
                                    TextVaultManager.getInstance(this).addEntry(
                                            entry.sourcePackage, "历史编辑复制", currentText, "编辑复制");
                                    copyToClipboard(currentText, "已复制并加入历史（" + currentText.length() + " 字）");
                                    renderFilteredList();
                                } else if (which == 1) {
                                    TextVaultManager.getInstance(this).updateEntryText(entry.id, currentText);
                                    copyToClipboard(currentText, "已保存修改并复制（" + currentText.length() + " 字）");
                                    renderFilteredList();
                                } else {
                                    if (!TextUtils.equals(currentText, entry.text)) {
                                        TextVaultManager.getInstance(this).addEntry(
                                                entry.sourcePackage, "历史编辑", currentText, "编辑保存");
                                        renderFilteredList();
                                    }
                                    openInBigBang(currentText);
                                }
                            }).show();
                })
                .setNegativeButton("删除", (d, w) -> deleteEntryAndRefresh(entry))
                .show();
    }

    private void startFloatingBallAndMinimize() {
        if (!Settings.canDrawOverlays(this)) {
            if (ShizukuBridge.isPermissionGranted()) {
                ToastUtil.show("正在通过 Shizuku 自动授予悬浮窗权限…");
                new Thread(() -> {
                    ShizukuBridge.grantOverlayViaShizuku(this);
                    runOnUiThread(() -> {
                        if (Settings.canDrawOverlays(this)) {
                            ArcTipViewController.getInstance().ensureVisibleAndEnabled();
                            moveTaskToBack(true);
                        } else {
                            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:" + getPackageName()));
                            startActivity(intent);
                            ToastUtil.show("请先允许万能分词显示在其他应用上层");
                        }
                    });
                }).start();
                return;
            }
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
            ToastUtil.show("请先允许万能分词显示在其他应用上层");
            return;
        }
        ArcTipViewController.getInstance().ensureVisibleAndEnabled();
        moveTaskToBack(true);
    }

    private void handleShizukuAction() {
        ToastUtil.show("正在检测 Root / Shizuku 特权并一键放行权限…");
        new Thread(() -> {
            ShizukuBridge.invalidateRootCache();
            boolean rootOk = ShizukuBridge.checkRootSync();
            if (rootOk) {
                boolean ok = ShizukuBridge.enableAccessibilityViaShizuku(this);
                runOnUiThread(() -> {
                    ToastUtil.show(ok
                            ? "已通过 Root (UID=0) 一键放行悬浮窗/后台剪贴板/防杀白名单并开启无障碍！"
                            : "Root 已授权就绪（UID=0）");
                    refreshUi();
                });
                return;
            }
            if (!ShizukuBridge.isShizukuRunning()) {
                runOnUiThread(() -> ToastUtil.show("未检测到 Root 授权，且 Shizuku 未运行；请在 SukiSU 中为万能分词授予 Root，或启动 Shizuku"));
                return;
            }
            if (!ShizukuBridge.isShizukuOnlyGranted()) {
                runOnUiThread(ShizukuBridge::requestPermission);
                return;
            }
            boolean ok = ShizukuBridge.enableAccessibilityViaShizuku(this);
            runOnUiThread(() -> {
                ToastUtil.show(ok ? "已通过 Shizuku 一键放行受限设置/悬浮窗/后台剪贴板并开启无障碍！" : "Shizuku 已授权就绪");
                refreshUi();
            });
        }, "BigBang-PrivAction").start();
    }

    private void toggleOcrMode() {
        int curr = OfflineOcrEngine.getSelectedMode();
        int next = (curr == OfflineOcrEngine.MODE_BALANCED_960)
                ? OfflineOcrEngine.MODE_FAST_640
                : OfflineOcrEngine.MODE_BALANCED_960;
        OfflineOcrEngine.setSelectedMode(next);
        ToastUtil.show("已切换：" + OfflineOcrEngine.getModeDisplayName(next));
        refreshUi();
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Throwable e) {
            ToastUtil.show("无法打开无障碍设置");
        }
    }

    private void doExport(TextVaultManager.ExportFormat format) {
        TextVaultManager.ExportResult result = TextVaultManager.getInstance(this).exportAll(format);
        if (!result.success) {
            ToastUtil.show(result.errorMessage);
            return;
        }
        mLastExportedFile = result.shareableFile;
        new AlertDialog.Builder(this)
                .setTitle("导出成功")
                .setMessage("文件已保存至：\n" + result.displayPath + "\n\n你可以直接在手机文件管理器的 Documents/WanNengFenCi 目录查看，或立即通过系统分享发送到电脑/微信/备忘录。")
                .setPositiveButton("立即分享文件", (d, w) -> shareExportedFile(mLastExportedFile, format))
                .setNegativeButton("知道了", null)
                .show();
    }

    private void shareExportedFile(File file, TextVaultManager.ExportFormat format) {
        if (file == null || !file.exists()) {
            return;
        }
        try {
            com.forfan.bigbang.vault.AppCacheSniffer.shareFileCompat(
                    this, file, format.mime, "分享导出文件");
        } catch (Throwable e) {
            ToastUtil.show("分享失败: " + e.getMessage());
        }
    }

    private void copyAllText() {
        String all = TextVaultManager.getInstance(this).buildAllContent(false);
        if (TextUtils.isEmpty(all)) {
            ToastUtil.show("历史库为空");
            return;
        }
        copyToClipboard(all);
    }

    private void copyToClipboard(String text) {
        copyToClipboard(text, "已复制到剪贴板（" + (text == null ? 0 : text.length()) + " 字）");
    }

    private void copyToClipboard(String text, String toastMessage) {
        TextVaultManager.getInstance(this).markSelfClipboardWrite(text);
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("WanNengFenCiExport", text));
            ToastUtil.show(toastMessage);
        }
    }

    private void confirmClearAll() {
        new AlertDialog.Builder(this)
                .setTitle("清空历史记录")
                .setMessage("⭐ 收藏记录默认永久存储。您可以选择「仅保留收藏并清空其余」，或「彻底清空全部（含收藏）」。")
                .setPositiveButton("保留收藏并清空其余", (d, w) -> {
                    TextVaultManager.getInstance(this).clearAll(false);
                    renderFilteredList();
                    ToastUtil.show("已清空其余历史，⭐ 收藏内容已完整保留");
                })
                .setNeutralButton("连收藏一起清空", (d, w) -> {
                    TextVaultManager.getInstance(this).clearAll(true);
                    renderFilteredList();
                    ToastUtil.show("已清空全部历史（含收藏）");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showCrashLogDialog(File crashFile) {
        try {
            byte[] buf = new byte[(int) Math.min(crashFile.length(), 16384)];
            try (FileInputStream fis = new FileInputStream(crashFile)) {
                int n = fis.read(buf);
                String text = n > 0 ? new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8) : "";
                new AlertDialog.Builder(this)
                        .setTitle("上次异常诊断日志")
                        .setMessage(text)
                        .setPositiveButton("复制日志", (d, w) -> copyToClipboard(text))
                        .setNegativeButton("清除日志", (d, w) -> {
                            crashFile.delete();
                            refreshUi();
                        })
                        .show();
            }
        } catch (Throwable ignored) {
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
