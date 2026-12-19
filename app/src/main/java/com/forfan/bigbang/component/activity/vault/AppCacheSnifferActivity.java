package com.forfan.bigbang.component.activity.vault;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.FileProvider;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.BigBangActivity;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.ocr.OfflineOcrEngine;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.vault.AppCacheSniffer;
import com.forfan.bigbang.vault.TextVaultManager;
import com.shang.commonjar.contentProvider.SPHelper;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Universal App Cache Sniffer & Custom-Folder Save-As Activity (v2.4.0).
 *
 * Lets users inspect recently downloaded/cached files & images of the foreground app
 * (including Android/data and Root /data/user/0), automatically detects real file types
 * via magic-byte sniffing, shows exact cache paths, and saves directly into a chosen folder.
 */
public class AppCacheSnifferActivity extends BaseActivity {

    public static final String EXTRA_TARGET_PACKAGE = "extra_target_package";
    private static final int REQ_PICK_SAVE_FOLDER = 9401;

    private final ExecutorService mExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "BigBang-CacheSniffer");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });

    private String mTargetPackage = "";
    private String mTargetAppName = "";
    private int mMinutesWindow = 30;
    private String mCategoryFilter = AppCacheSniffer.CAT_ALL;
    private List<AppCacheSniffer.CacheFileItem> mAllItems = new ArrayList<>();

    private TextView mTvTargetApp;
    private TextView mTvSaveDir;
    private TextView mTvSummary;
    private ProgressBar mProgress;
    private LinearLayout mTimeRow;
    private LinearLayout mCatRow;
    private LinearLayout mListContainer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mTargetPackage = resolveInitialTargetPackage();
        mTargetAppName = resolveAppLabel(mTargetPackage);
        buildLayout();
        runScanAsync();
    }

    @Override
    protected void onDestroy() {
        try {
            mExecutor.shutdownNow();
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    private String resolveInitialTargetPackage() {
        String passed = getIntent() != null ? getIntent().getStringExtra(EXTRA_TARGET_PACKAGE) : null;
        if (!TextUtils.isEmpty(passed) && !getPackageName().equals(passed)) {
            return passed;
        }
        String lastFg = BigBangMonitorService.getLastForegroundPackage();
        if (!TextUtils.isEmpty(lastFg) && !getPackageName().equals(lastFg)) {
            return lastFg;
        }
        // Fallback to common enterprise/messaging apps if installed
        String[] defaults = new String[]{
                "com.tencent.wework",
                "com.tencent.mm",
                "com.alibaba.android.rimet",
                "com.tencent.mobileqq",
                "com.eg.android.AlipayGphone"
        };
        for (String pkg : defaults) {
            if (isAppInstalled(pkg)) {
                return pkg;
            }
        }
        return "com.tencent.wework";
    }

    private boolean isAppInstalled(String pkg) {
        try {
            getPackageManager().getApplicationInfo(pkg, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private String resolveAppLabel(String pkg) {
        if (TextUtils.isEmpty(pkg)) return "未选择应用";
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence label = pm.getApplicationLabel(ai);
            if (!TextUtils.isEmpty(label)) {
                return label.toString();
            }
        } catch (Throwable ignored) {
        }
        return pkg;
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
        toolbar.setTitle("缓存文件探测与另存为");
        root.addView(toolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }

        // Compact Top Control Card (Target App + Save Folder + Refresh)
        LinearLayout topCard = new LinearLayout(this);
        topCard.setOrientation(LinearLayout.VERTICAL);
        topCard.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(dp(14));
        cardBg.setStroke(dp(1), Color.parseColor("#E2E8F0"));
        topCard.setBackground(cardBg);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tcLp.setMargins(dp(12), dp(8), dp(12), dp(6));
        root.addView(topCard, tcLp);

        // Row 1: Target App + Switch App + Refresh
        LinearLayout appRow = new LinearLayout(this);
        appRow.setOrientation(LinearLayout.HORIZONTAL);
        appRow.setGravity(Gravity.CENTER_VERTICAL);

        mTvTargetApp = new TextView(this);
        mTvTargetApp.setTextColor(Color.parseColor("#0F172A"));
        mTvTargetApp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mTvTargetApp.getPaint().setFakeBoldText(true);
        mTvTargetApp.setSingleLine(true);
        mTvTargetApp.setEllipsize(TextUtils.TruncateAt.END);
        appRow.addView(mTvTargetApp, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnSwitchApp = makeMiniPill("切换应用", "#283593");
        btnSwitchApp.setOnClickListener(v -> showAppPickerDialog());
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.leftMargin = dp(6);
        appRow.addView(btnSwitchApp, swLp);

        TextView btnRefresh = makeMiniPill("刷新", "#00897B");
        btnRefresh.setOnClickListener(v -> runScanAsync());
        LinearLayout.LayoutParams rfLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rfLp.leftMargin = dp(6);
        appRow.addView(btnRefresh, rfLp);

        topCard.addView(appRow);

        // Row 2: Save Destination Folder + Choose Folder
        LinearLayout dirRow = new LinearLayout(this);
        dirRow.setOrientation(LinearLayout.HORIZONTAL);
        dirRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams drLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        drLp.topMargin = dp(8);

        mTvSaveDir = new TextView(this);
        mTvSaveDir.setTextColor(Color.parseColor("#475569"));
        mTvSaveDir.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        mTvSaveDir.setSingleLine(true);
        mTvSaveDir.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        dirRow.addView(mTvSaveDir, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnPickDir = makeMiniPill("选保存目录", "#EF6C00");
        btnPickDir.setOnClickListener(v -> openFolderPicker());
        LinearLayout.LayoutParams pdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pdLp.leftMargin = dp(6);
        dirRow.addView(btnPickDir, pdLp);

        topCard.addView(dirRow, drLp);

        // Time window chips
        HorizontalScrollView timeScroll = new HorizontalScrollView(this);
        timeScroll.setHorizontalScrollBarEnabled(false);
        timeScroll.setPadding(dp(12), dp(2), dp(12), dp(2));
        timeScroll.setClipToPadding(false);
        mTimeRow = new LinearLayout(this);
        mTimeRow.setOrientation(LinearLayout.HORIZONTAL);
        timeScroll.addView(mTimeRow);
        root.addView(timeScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Category chips
        HorizontalScrollView catScroll = new HorizontalScrollView(this);
        catScroll.setHorizontalScrollBarEnabled(false);
        catScroll.setPadding(dp(12), dp(4), dp(12), dp(4));
        catScroll.setClipToPadding(false);
        mCatRow = new LinearLayout(this);
        mCatRow.setOrientation(LinearLayout.HORIZONTAL);
        catScroll.addView(mCatRow);
        root.addView(catScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Status / progress line
        LinearLayout statusLine = new LinearLayout(this);
        statusLine.setOrientation(LinearLayout.HORIZONTAL);
        statusLine.setGravity(Gravity.CENTER_VERTICAL);
        statusLine.setPadding(dp(14), dp(2), dp(14), dp(4));

        mProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        mProgress.setVisibility(View.GONE);
        LinearLayout.LayoutParams pgLp = new LinearLayout.LayoutParams(dp(16), dp(16));
        pgLp.rightMargin = dp(6);
        statusLine.addView(mProgress, pgLp);

        mTvSummary = new TextView(this);
        mTvSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mTvSummary.setTextColor(Color.parseColor("#64748B"));
        statusLine.addView(mTvSummary, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(statusLine);

        ScrollView scrollView = new ScrollView(this);
        mListContainer = new LinearLayout(this);
        mListContainer.setOrientation(LinearLayout.VERTICAL);
        mListContainer.setPadding(dp(12), dp(2), dp(12), dp(24));
        scrollView.addView(mListContainer);
        root.addView(scrollView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        refreshHeaderLabels();
        rebuildTimeChips();
        rebuildCategoryChips();
    }

    private void refreshHeaderLabels() {
        mTvTargetApp.setText("🎯 " + mTargetAppName + " (" + mTargetPackage + ")");
        mTvSaveDir.setText("📁 保存到：" + AppCacheSniffer.getSavedDirLabel());
    }

    private TextView makeMiniPill(String label, String hex) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        tv.getPaint().setFakeBoldText(true);
        tv.setPadding(dp(10), dp(5), dp(10), dp(5));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(hex));
        bg.setCornerRadius(dp(9));
        tv.setBackground(bg);
        return tv;
    }

    private void rebuildTimeChips() {
        mTimeRow.removeAllViews();
        int[] mins = new int[]{30, 120, 1440, 0};
        String[] labels = new String[]{"30分钟内", "2小时内", "24小时内", "全部最新"};
        for (int i = 0; i < mins.length; i++) {
            final int w = mins[i];
            boolean active = (w == mMinutesWindow);
            TextView chip = makeFilterChip(labels[i], active, "#283593");
            chip.setOnClickListener(v -> {
                if (mMinutesWindow != w) {
                    mMinutesWindow = w;
                    rebuildTimeChips();
                    runScanAsync();
                }
            });
            mTimeRow.addView(chip);
        }
    }

    private void rebuildCategoryChips() {
        mCatRow.removeAllViews();
        String[][] cats = new String[][]{
                {AppCacheSniffer.CAT_ALL, "全部"},
                {AppCacheSniffer.CAT_IMAGE, "🖼️ 图片"},
                {AppCacheSniffer.CAT_DOC, "📄 文档/压缩包"},
                {AppCacheSniffer.CAT_MEDIA, "🎬 音视频"},
                {AppCacheSniffer.CAT_ENCRYPTED, "🔒 疑似加密"}
        };
        for (String[] pair : cats) {
            final String key = pair[0];
            boolean active = key.equals(mCategoryFilter);
            TextView chip = makeFilterChip(pair[1], active, "#00897B");
            chip.setOnClickListener(v -> {
                mCategoryFilter = key;
                rebuildCategoryChips();
                renderItems();
            });
            mCatRow.addView(chip);
        }
    }

    private TextView makeFilterChip(String text, boolean active, String activeHex) {
        TextView chip = new TextView(this);
        chip.setText(text);
        chip.setTextColor(active ? Color.WHITE : Color.parseColor("#334155"));
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        chip.getPaint().setFakeBoldText(active);
        chip.setPadding(dp(12), dp(5), dp(12), dp(5));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(active ? Color.parseColor(activeHex) : Color.WHITE);
        bg.setCornerRadius(dp(15));
        bg.setStroke(dp(1), active ? Color.parseColor(activeHex) : Color.parseColor("#CBD5E1"));
        chip.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        chip.setLayoutParams(lp);
        return chip;
    }

    private void runScanAsync() {
        mProgress.setVisibility(View.VISIBLE);
        mTvSummary.setText("正在通过 Root 扫描「" + mTargetAppName + "」外置与私有缓存目录…");
        mListContainer.removeAllViews();

        final String pkg = mTargetPackage;
        final int window = mMinutesWindow;
        mExecutor.execute(() -> {
            AppCacheSniffer.ScanResult result = AppCacheSniffer.scanAppCaches(getApplicationContext(), pkg, window);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                mProgress.setVisibility(View.GONE);
                if (!result.success) {
                    mAllItems = new ArrayList<>();
                    mTvSummary.setText(result.errorMessage);
                    renderEmptyHint(result.errorMessage);
                    return;
                }
                mAllItems = result.items != null ? result.items : new ArrayList<>();
                String engineTag = result.usedRoot ? "Root全盘(含/data/data)" : "Shizuku(Android/data)";
                mTvSummary.setText("探测到 " + mAllItems.size() + " 个文件 · " + engineTag);
                renderItems();
            });
        });
    }

    private void renderItems() {
        mListContainer.removeAllViews();
        List<AppCacheSniffer.CacheFileItem> filtered = new ArrayList<>();
        for (AppCacheSniffer.CacheFileItem item : mAllItems) {
            if (AppCacheSniffer.CAT_ALL.equals(mCategoryFilter) || mCategoryFilter.equals(item.category)) {
                filtered.add(item);
            }
        }
        if (filtered.isEmpty()) {
            String hint = mAllItems.isEmpty()
                    ? "该时间范围内未发现新下载的缓存文件（≥4KB）。\n\n小提示：\n• 请先在目标 App 中点开/下载文件，再回来点「刷新」；\n• 若文件是更早之前下载的，可点击上方「2小时内 / 24小时内 / 全部最新」扩大范围；\n• 若应用仅在线预览且落盘加密，可切换「🔒 疑似加密」查看缓存位置。"
                    : "当前分类下暂无匹配文件，请切换「全部」或尝试其他分类。";
            renderEmptyHint(hint);
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault());
        for (AppCacheSniffer.CacheFileItem item : filtered) {
            mListContainer.addView(buildFileCard(item, fmt));
        }
    }

    private void renderEmptyHint(String msg) {
        TextView tv = new TextView(this);
        tv.setText(msg);
        tv.setTextColor(Color.parseColor("#64748B"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setLineSpacing(dp(3), 1.0f);
        tv.setPadding(dp(12), dp(24), dp(12), dp(24));
        mListContainer.addView(tv);
    }

    private View buildFileCard(final AppCacheSniffer.CacheFileItem item, SimpleDateFormat fmt) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(item.encryptedOrUnknown ? Color.parseColor("#FFF7ED") : Color.WHITE);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), item.encryptedOrUnknown ? Color.parseColor("#FDBA74") : Color.parseColor("#E2E8F0"));
        card.setBackground(bg);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.bottomMargin = dp(8);
        card.setLayoutParams(cLp);

        // Top meta line
        TextView meta = new TextView(this);
        String timeStr = item.modifiedEpochSec > 0
                ? (fmt.format(new Date(item.modifiedEpochSec * 1000L)) + " (" + formatAge(item.modifiedEpochSec) + ")")
                : "";
        meta.setText(item.typeLabel + "  •  " + TextVaultManager.formatFileSize(item.sizeBytes)
                + "  •  " + item.storageZone + "  •  " + timeStr);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        meta.setTextColor(item.encryptedOrUnknown ? Color.parseColor("#C2410C") : Color.parseColor("#00897B"));
        meta.getPaint().setFakeBoldText(true);
        card.addView(meta);

        // Main body (thumbnail + suggested name + full cache path)
        LinearLayout bodyRow = new LinearLayout(this);
        bodyRow.setOrientation(LinearLayout.HORIZONTAL);
        bodyRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(6);

        if (item.isImage()) {
            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackgroundColor(Color.parseColor("#E2E8F0"));
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(dp(64), dp(64));
            tLp.rightMargin = dp(10);
            bodyRow.addView(thumb, tLp);
            mExecutor.execute(() -> {
                Bitmap bmp = AppCacheSniffer.loadThumbnail(getApplicationContext(), item, mTargetAppName, dp(64));
                if (bmp != null) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            thumb.setImageBitmap(bmp);
                        }
                    });
                }
            });
            thumb.setOnClickListener(v -> previewImageAsync(item));
        }

        LinearLayout infoCol = new LinearLayout(this);
        infoCol.setOrientation(LinearLayout.VERTICAL);

        TextView tvName = new TextView(this);
        String suggested = item.buildSuggestedFileName(mTargetAppName);
        tvName.setText(suggested);
        tvName.setTextColor(Color.parseColor("#0F172A"));
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvName.getPaint().setFakeBoldText(true);
        tvName.setMaxLines(2);
        tvName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        infoCol.addView(tvName);

        TextView tvPath = new TextView(this);
        tvPath.setText("缓存位置：" + item.path);
        tvPath.setTextColor(Color.parseColor("#64748B"));
        tvPath.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tvPath.setMaxLines(3);
        tvPath.setEllipsize(TextUtils.TruncateAt.START);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.topMargin = dp(3);
        infoCol.addView(tvPath, pLp);

        if (item.encryptedOrUnknown) {
            TextView tvEncHint = new TextView(this);
            tvEncHint.setText("提示：该文件头非标准明文格式（头字节 "
                    + (item.magicHex != null && item.magicHex.length() >= 8 ? item.magicHex.substring(0, 8) : "--")
                    + "），可能是企业加密缓存，另存后第三方软件可能无法直接打开。");
            tvEncHint.setTextColor(Color.parseColor("#9A3412"));
            tvEncHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
            LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            eLp.topMargin = dp(3);
            infoCol.addView(tvEncHint, eLp);
        }

        bodyRow.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(bodyRow, brLp);

        // Action row
        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.topMargin = dp(8);

        actRow.addView(makeActionChip("另存为", "#00897B", false, v -> saveItemAsync(item)));
        actRow.addView(makeActionChip("存历史", "#283593", false, v -> archiveItemToHistoryAsync(item)));
        actRow.addView(makeActionChip("分享", "#1E88E5", false, v -> shareItemAsync(item)));
        if (item.isImage()) {
            actRow.addView(makeActionChip("OCR", "#8E24AA", false, v -> ocrImageItemAsync(item)));
        }
        actRow.addView(makeActionChip("路径", "#546E7A", true, v -> copyText(item.path, "已复制缓存路径")));
        card.addView(actRow, actLp);

        return card;
    }

    private Button makeActionChip(String label, String hex, boolean isLast, View.OnClickListener l) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        btn.setAllCaps(false);
        btn.setSingleLine(true);
        btn.setPadding(dp(4), 0, dp(4), 0);
        btn.setMinHeight(0);
        btn.setMinimumHeight(0);
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(hex));
        d.setCornerRadius(dp(7));
        btn.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(33), 1f);
        lp.rightMargin = isLast ? 0 : dp(6);
        btn.setLayoutParams(lp);
        btn.setOnClickListener(l);
        return btn;
    }

    private void saveItemAsync(AppCacheSniffer.CacheFileItem item) {
        ToastUtil.show("正在另存为…");
        mExecutor.execute(() -> {
            AppCacheSniffer.SaveResult res = AppCacheSniffer.saveItemToDestination(
                    getApplicationContext(), item, mTargetAppName);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (res.success) {
                    new AlertDialog.Builder(this)
                            .setTitle("另存为成功")
                            .setMessage("文件已保存至：\n" + res.displayPath)
                            .setPositiveButton("分享/用其他应用打开", (d, w) -> shareItemAsync(item))
                            .setNegativeButton("知道了", null)
                            .show();
                } else {
                    ToastUtil.show(res.errorMessage);
                }
            });
        });
    }

    private void archiveItemToHistoryAsync(AppCacheSniffer.CacheFileItem item) {
        ToastUtil.show("正在存入历史库…");
        mExecutor.execute(() -> {
            File staged = AppCacheSniffer.stageToTempFile(getApplicationContext(), item, mTargetAppName);
            if (staged == null || !staged.exists()) {
                runOnUiThread(() -> ToastUtil.show("读取文件失败，请确认 Root 权限正常"));
                return;
            }
            String displayName = item.buildSuggestedFileName(mTargetAppName);
            TextVaultManager.VaultEntry entry = TextVaultManager.getInstance(getApplicationContext())
                    .archiveLocalFile(mTargetPackage, staged, displayName, item.mimeType, item.isImage(), "缓存探测归档");
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                ToastUtil.show(entry != null
                        ? ("已存入历史记录：" + displayName)
                        : "存入历史失败");
            });
        });
    }

    private void shareItemAsync(AppCacheSniffer.CacheFileItem item) {
        ToastUtil.show("正在准备分享文件…");
        mExecutor.execute(() -> {
            File staged = AppCacheSniffer.stageToTempFile(getApplicationContext(), item, mTargetAppName);
            Uri mediaUri = (staged != null && staged.exists())
                    ? AppCacheSniffer.publishToSystemMediaStore(getApplicationContext(), staged, item.mimeType)
                    : null;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (staged == null || !staged.exists()) {
                    ToastUtil.show("读取文件失败");
                    return;
                }
                try {
                    AppCacheSniffer.sharePreparedUriCompat(
                            this,
                            staged,
                            mediaUri,
                            TextUtils.isEmpty(item.mimeType) ? "*/*" : item.mimeType,
                            "分享或用其他应用打开");
                } catch (Throwable e) {
                    ToastUtil.show("打开分享失败：" + e.getMessage());
                }
            });
        });
    }

    private void previewImageAsync(AppCacheSniffer.CacheFileItem item) {
        mExecutor.execute(() -> {
            Bitmap bmp = AppCacheSniffer.loadThumbnail(getApplicationContext(), item, mTargetAppName, 1080);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || bmp == null) return;
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(bmp);
                iv.setAdjustViewBounds(true);
                iv.setPadding(dp(8), dp(8), dp(8), dp(8));
                new AlertDialog.Builder(this)
                        .setTitle(item.buildSuggestedFileName(mTargetAppName))
                        .setView(iv)
                        .setPositiveButton("另存为", (d, w) -> saveItemAsync(item))
                        .setNeutralButton("离线 OCR 分词", (d, w) -> ocrImageItemAsync(item))
                        .setNegativeButton("关闭", null)
                        .show();
            });
        });
    }

    private void ocrImageItemAsync(AppCacheSniffer.CacheFileItem item) {
        ToastUtil.show("PP-OCRv6 正在离线识别图片文字…");
        mExecutor.execute(() -> {
            File staged = AppCacheSniffer.stageToTempFile(getApplicationContext(), item, mTargetAppName);
            if (staged == null || !staged.exists()) {
                runOnUiThread(() -> ToastUtil.show("读取图片失败"));
                return;
            }
            OfflineOcrEngine.recognizeFile(staged.getAbsolutePath(), new OfflineOcrEngine.Callback() {
                @Override
                public void onSuccess(String recognizedText) {
                    TextVaultManager.getInstance(AppCacheSnifferActivity.this)
                            .addEntry(mTargetPackage, "缓存图片OCR", recognizedText, "离线OCR");
                    ToastUtil.show("识别完成（" + recognizedText.length() + " 字），已存入历史");
                    Intent intent = new Intent(AppCacheSnifferActivity.this, BigBangActivity.class);
                    intent.putExtra(BigBangActivity.TO_SPLIT_STR, recognizedText);
                    intent.putExtra(BigBangActivity.EXTRA_FROM_VAULT, true);
                    startActivity(intent);
                }

                @Override
                public void onError(Throwable throwable) {
                    ToastUtil.show("图片识图失败：" + throwable.getMessage());
                }
            });
        });
    }

    private void openFolderPicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(intent, REQ_PICK_SAVE_FOLDER);
        } catch (Throwable e) {
            ToastUtil.show("无法打开系统文件夹选择器：" + e.getMessage());
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_SAVE_FOLDER && resultCode == RESULT_OK && data != null) {
            Uri treeUri = data.getData();
            if (treeUri != null) {
                try {
                    int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                    getContentResolver().takePersistableUriPermission(treeUri, flags);
                } catch (Throwable ignored) {
                }
                String label = parseFriendlyTreeLabel(treeUri);
                SPHelper.save(ConstantUtil.SNIFFER_SAVE_TREE_URI, treeUri.toString());
                SPHelper.save(ConstantUtil.SNIFFER_SAVE_DIR_LABEL, label);
                refreshHeaderLabels();
                ToastUtil.show("已记住保存文件夹：" + label);
            }
        }
    }

    private String parseFriendlyTreeLabel(Uri treeUri) {
        try {
            String decoded = Uri.decode(treeUri.toString());
            int idx = decoded.lastIndexOf(':');
            if (idx >= 0 && idx + 1 < decoded.length()) {
                return decoded.substring(idx + 1);
            }
        } catch (Throwable ignored) {
        }
        return "已选自定义文件夹";
    }

    private void showAppPickerDialog() {
        LinkedHashSet<String> pkgs = new LinkedHashSet<>();
        // 1. Recent foreground apps first
        pkgs.addAll(BigBangMonitorService.getRecentForegroundPackages());
        // 2. Common messaging / enterprise apps if installed
        String[] presets = new String[]{
                "com.tencent.wework",
                "com.tencent.mm",
                "com.alibaba.android.rimet",
                "com.tencent.mobileqq",
                "com.eg.android.AlipayGphone",
                "com.ss.android.lark",
                "com.microsoft.teams",
                "com.android.chrome"
        };
        for (String p : presets) {
            if (isAppInstalled(p)) pkgs.add(p);
        }

        List<String> pkgList = new ArrayList<>(pkgs);
        List<String> labels = new ArrayList<>();
        for (String p : pkgList) {
            labels.add(resolveAppLabel(p) + "\n" + p);
        }
        labels.add("🔍 从全部已安装应用中选择…");

        new AlertDialog.Builder(this)
                .setTitle("选择要探测缓存的应用")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == pkgList.size()) {
                        showAllInstalledAppsPicker();
                        return;
                    }
                    mTargetPackage = pkgList.get(which);
                    mTargetAppName = resolveAppLabel(mTargetPackage);
                    refreshHeaderLabels();
                    runScanAsync();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showAllInstalledAppsPicker() {
        ToastUtil.show("正在加载已安装应用列表…");
        mExecutor.execute(() -> {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(0);
            List<String[]> userApps = new ArrayList<>();
            for (ApplicationInfo ai : installed) {
                if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0 && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) {
                    continue;
                }
                if (getPackageName().equals(ai.packageName)) continue;
                CharSequence lbl = pm.getApplicationLabel(ai);
                userApps.add(new String[]{lbl != null ? lbl.toString() : ai.packageName, ai.packageName});
            }
            Collections.sort(userApps, (a, b) -> a[0].compareToIgnoreCase(b[0]));
            String[] items = new String[userApps.size()];
            for (int i = 0; i < userApps.size(); i++) {
                items[i] = userApps.get(i)[0] + " (" + userApps.get(i)[1] + ")";
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(this)
                        .setTitle("选择已安装应用（共 " + userApps.size() + " 个）")
                        .setItems(items, (d, which) -> {
                            mTargetAppName = userApps.get(which)[0];
                            mTargetPackage = userApps.get(which)[1];
                            refreshHeaderLabels();
                            runScanAsync();
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    private String formatAge(long epochSec) {
        long diff = Math.max(0, (System.currentTimeMillis() / 1000L) - epochSec);
        if (diff < 60) return "刚刚";
        if (diff < 3600) return (diff / 60) + "分钟前";
        if (diff < 86400) return (diff / 3600) + "小时前";
        return (diff / 86400) + "天前";
    }

    private void copyText(String text, String toast) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("WanNengFenCiPath", text));
                ToastUtil.show(toast);
            }
        } catch (Throwable ignored) {
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
