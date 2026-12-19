package com.forfan.bigbang.component.activity.vault;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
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
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.ocr.OfflineOcrEngine;
import com.forfan.bigbang.shizuku.ShizukuBridge;
import com.forfan.bigbang.util.ArcTipViewController;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.XposedEnableUtil;
import com.forfan.bigbang.vault.TextVaultManager;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import rikka.shizuku.Shizuku;

/**
 * Text Archive & Export Center.
 * Lets the user manage, edit, copy, and export all texts captured from apps
 * that block external copy/paste into Markdown (.md) or Plain Text (.txt) files.
 */
public class TextVaultActivity extends BaseActivity {

    public static final String EXTRA_LAUNCH_COLLECTOR_ONLY = "launch_collector_only";

    private TextView mTvStatus;
    private LinearLayout mListContainer;
    private TextView mTvSummary;
    private Button mBtnOcrMode;
    private File mLastExportedFile;

    private final Shizuku.OnRequestPermissionResultListener mShizukuPermListener =
            (requestCode, grantResult) -> {
                if (requestCode == ShizukuBridge.REQUEST_CODE_SHIZUKU) {
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        ToastUtil.show("Shizuku 授权成功，正在一键放行受限设置/悬浮窗/无障碍…");
                        new Thread(() -> {
                            ShizukuBridge.enableAccessibilityViaShizuku(this);
                            runOnUiThread(() -> {
                                ToastUtil.show("已通过 Shizuku 自动放行悬浮窗并开启无障碍服务！");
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
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_LAUNCH_COLLECTOR_ONLY, false)) {
            finish();
            return;
        }
        try {
            Shizuku.addRequestPermissionResultListener(mShizukuPermListener);
        } catch (Throwable ignored) {
        }
        buildLayout();
    }

    @Override
    protected void onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(mShizukuPermListener);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUi();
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
        toolbar.setTitle("万能分词 · 历史记录与导出");
        root.addView(toolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }

        // Top control panel card
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(dp(14));
        cardBg.setStroke(dp(1), Color.parseColor("#E2E8F0"));
        card.setBackground(cardBg);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(dp(12), dp(10), dp(12), dp(8));
        card.setLayoutParams(cardLp);

        mTvStatus = new TextView(this);
        mTvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mTvStatus.setLineSpacing(dp(2), 1.0f);
        mTvStatus.setTextColor(Color.parseColor("#37474F"));
        card.addView(mTvStatus);

        // Clean 3x3 spacious single-line button grid (zero text wrapping, zero clipping!)
        LinearLayout row1 = makeButtonRow();
        Button btnFloatBar = makeActionButton("开启悬浮球", "#00897B", false);
        btnFloatBar.setOnClickListener(v -> startFloatingBallAndMinimize());

        Button btnShizuku = makeActionButton("Shizuku 授权", "#F4511E", false);
        btnShizuku.setOnClickListener(v -> handleShizukuAction());

        Button btnAccess = makeActionButton("无障碍设置", "#1E88E5", true);
        btnAccess.setOnClickListener(v -> openAccessibilitySettings());

        row1.addView(btnFloatBar);
        row1.addView(btnShizuku);
        row1.addView(btnAccess);
        card.addView(row1);

        LinearLayout row2 = makeButtonRow();
        Button btnExportMd = makeActionButton("导出 .md", "#43A047", false);
        btnExportMd.setOnClickListener(v -> doExport(TextVaultManager.ExportFormat.MARKDOWN));

        Button btnExportTxt = makeActionButton("导出 .txt", "#2E7D32", false);
        btnExportTxt.setOnClickListener(v -> doExport(TextVaultManager.ExportFormat.TXT));

        Button btnExportJson = makeActionButton("备份 .json", "#00838F", true);
        btnExportJson.setOnClickListener(v -> doExport(TextVaultManager.ExportFormat.JSON));

        row2.addView(btnExportMd);
        row2.addView(btnExportTxt);
        row2.addView(btnExportJson);
        card.addView(row2);

        LinearLayout row3 = makeButtonRow();
        mBtnOcrMode = makeActionButton("OCR 高清", "#8E24AA", false);
        mBtnOcrMode.setOnClickListener(v -> toggleOcrMode());

        Button btnCopyAll = makeActionButton("复制全部", "#5E35B1", false);
        btnCopyAll.setOnClickListener(v -> copyAllText());

        Button btnClear = makeActionButton("清空全部", "#C62828", true);
        btnClear.setOnClickListener(v -> confirmClearAll());

        row3.addView(mBtnOcrMode);
        row3.addView(btnCopyAll);
        row3.addView(btnClear);
        card.addView(row3);

        root.addView(card);

        mTvSummary = new TextView(this);
        mTvSummary.setPadding(dp(16), dp(2), dp(16), dp(6));
        mTvSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mTvSummary.setTextColor(Color.parseColor("#607D8B"));
        root.addView(mTvSummary);

        ScrollView scrollView = new ScrollView(this);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        mListContainer = new LinearLayout(this);
        mListContainer.setOrientation(LinearLayout.VERTICAL);
        mListContainer.setPadding(dp(12), dp(4), dp(12), dp(16));
        scrollView.addView(mListContainer);
        root.addView(scrollView, scrollLp);

        setContentView(root);
    }

    private LinearLayout makeButtonRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    private Button makeActionButton(String text, String colorHex, boolean isLastInRow) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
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
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        lp.rightMargin = isLastInRow ? 0 : dp(8);
        btn.setLayoutParams(lp);
        return btn;
    }

    private void refreshUi() {
        boolean accessOn = BigBangMonitorService.isAccessibilitySettingsOn(this);
        boolean overlayOn = Settings.canDrawOverlays(this);
        String shizukuStatus = ShizukuBridge.getStatusText();
        boolean xposedOn = XposedEnableUtil.isEnable();

        int mode = OfflineOcrEngine.getSelectedMode();
        String engineName = OfflineOcrEngine.getModeDisplayName(mode);
        if (mBtnOcrMode != null) {
            mBtnOcrMode.setText(mode == OfflineOcrEngine.MODE_FAST_640 ? "OCR: 流畅" : "OCR: 超清");
        }
        String timingDetail = "";
        if (OfflineOcrEngine.STATS.lastElapsedMs > 0) {
            timingDetail = "（上次 " + OfflineOcrEngine.STATS.lastElapsedMs + "ms"
                    + (OfflineOcrEngine.STATS.lastDetMs > 0
                    ? " · det " + OfflineOcrEngine.STATS.lastDetMs + "ms / rec " + OfflineOcrEngine.STATS.lastRecMs + "ms"
                    : "")
                    + "）";
        }
        boolean accessSettingOn = BigBangMonitorService.isAccessibilitySettingsOn(this);
        boolean accessRunning = BigBangMonitorService.isServiceRunning();
        String accessDesc = accessRunning ? "已运行（0%空闲功耗）"
                : (accessSettingOn ? "已勾选但被系统断开（请点无障碍重开或点Shizuku）" : "未开启");
        String status = "无障碍服务：" + accessDesc
                + "  |  悬浮窗：" + (overlayOn ? "已授权" : "未授权")
                + "\nShizuku：" + shizukuStatus
                + "\n离线 OCR：" + engineName + timingDetail
                + "\n离线炸词：Jieba 35万词库 + HMM（100% 本地无联网）"
                + "\nLSPosed：" + (xposedOn ? "已激活（Root增强）" : "未激活（当前免Root模式）");
        mTvStatus.setText(status);

        List<TextVaultManager.VaultEntry> entries = TextVaultManager.getInstance(this).loadEntries();
        int totalChars = 0;
        for (TextVaultManager.VaultEntry e : entries) {
            if (e.text != null) totalChars += e.text.length();
        }
        mTvSummary.setText("已自动保存 " + entries.size() + " 条历史记录（共 " + totalChars
                + " 字 · 无需手动导出，点击卡片即可一键炸词/复制）");

        mListContainer.removeAllViews();
        if (entries.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无历史记录。\n\n使用步骤（所有操作均集成在悬浮球菜单中）：\n1. 开启【无障碍服务】与【悬浮窗】（可点上方 Shizuku 一键开启）\n2. 点击「开启悬浮球」并切到你的目标 App\n3. 轻点屏幕边缘 BigBang 悬浮球，展开 6 个快捷按钮：\n   • 「滚动」：无缝连续滚动采集（自然滑动无需停顿，微信/防抓页自动后台队列识图，点红球自动拼接并炸词！）\n     长按「滚动」可选：无缝连续滚动 / 自动翻页 / 连续滚动+PP-OCRv6 / 视觉框选\n   • 「截屏」：一键手动框选截屏，可保存/分享/离线识图/炸词\n   • 「OCR」：全屏 " + BuildConfig.OCR_MODEL_TIER + " 离线识图，自动保存并立即炸词\n   • 「全局」：增强版全局复制（定格原图 0px 精准对齐，微信/防抓页自动视觉框选）\n   • 「历史」：随时查看/炸词/导出全部记录（长按直达最新一条炸词！）");
            empty.setTextColor(Color.parseColor("#78909C"));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            empty.setPadding(dp(12), dp(24), dp(12), dp(24));
            mListContainer.addView(empty);
            return;
        }

        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault());
        for (TextVaultManager.VaultEntry entry : entries) {
            mListContainer.addView(buildEntryCard(entry, fmt));
        }
    }

    private View buildEntryCard(TextVaultManager.VaultEntry entry, SimpleDateFormat fmt) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), Color.parseColor("#E2E8F0"));
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        card.setLayoutParams(lp);

        TextView header = new TextView(this);
        String meta = fmt.format(new Date(entry.timestamp)) + "  •  " + entry.method
                + "  •  " + (entry.text == null ? 0 : entry.text.length()) + " 字";
        header.setText(meta);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        header.setTextColor(Color.parseColor("#00897B"));
        card.addView(header);

        TextView preview = new TextView(this);
        preview.setText(entry.text);
        preview.setMaxLines(6);
        preview.setEllipsize(TextUtils.TruncateAt.END);
        preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        preview.setTextColor(Color.parseColor("#263238"));
        LinearLayout.LayoutParams preLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        preLp.topMargin = dp(4);
        card.addView(preview, preLp);

        // Quick 1-tap action bar right on each history card
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.topMargin = dp(8);
        actionRow.setLayoutParams(actLp);

        Button btnBang = makeCardChip("炸词", "#1E88E5");
        btnBang.setOnClickListener(v -> openInBigBang(entry.text));

        Button btnCopy = makeCardChip("复制", "#00897B");
        btnCopy.setOnClickListener(v -> copyToClipboard(entry.text));

        Button btnEdit = makeCardChip("编辑", "#546E7A");
        btnEdit.setOnClickListener(v -> showEntryDetailDialog(entry));

        Button btnDel = makeCardChip("删除", "#E53935");
        btnDel.setOnClickListener(v -> {
            TextVaultManager.getInstance(this).deleteEntry(entry.id);
            ToastUtil.show("已删除");
            refreshUi();
        });

        actionRow.addView(btnBang);
        actionRow.addView(btnCopy);
        actionRow.addView(btnEdit);
        actionRow.addView(btnDel);
        card.addView(actionRow);

        card.setOnClickListener(v -> openInBigBang(entry.text));
        return card;
    }

    private Button makeCardChip(String text, String colorHex) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btn.setAllCaps(false);
        btn.setPadding(dp(4), dp(2), dp(4), dp(2));
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(colorHex));
        d.setCornerRadius(dp(6));
        btn.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(32), 1f);
        lp.rightMargin = dp(6);
        btn.setLayoutParams(lp);
        return btn;
    }

    private void openInBigBang(String text) {
        if (TextUtils.isEmpty(text)) return;
        Intent intent = new Intent(this, BigBangActivity.class);
        intent.putExtra(BigBangActivity.TO_SPLIT_STR, text);
        intent.putExtra(BigBangActivity.EXTRA_FROM_VAULT, true);
        startActivity(intent);
    }

    private void showEntryDetailDialog(TextVaultManager.VaultEntry entry) {
        EditText edit = new EditText(this);
        edit.setText(entry.text);
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        edit.setPadding(dp(14), dp(12), dp(14), dp(12));
        edit.setGravity(Gravity.TOP | Gravity.START);
        edit.setMinLines(8);

        new AlertDialog.Builder(this)
                .setTitle(TextUtils.isEmpty(entry.title) ? "编辑采集记录" : entry.title)
                .setView(edit)
                .setPositiveButton("保存修改", (d, w) -> {
                    TextVaultManager.getInstance(this).updateEntryText(entry.id, edit.getText().toString());
                    ToastUtil.show("已保存");
                    refreshUi();
                })
                .setNeutralButton("复制/分词", (d, w) -> {
                    String currentText = edit.getText().toString();
                    new AlertDialog.Builder(this)
                            .setItems(new String[]{"复制到剪贴板", "发送到 BigBang 分词"}, (d2, which) -> {
                                if (which == 0) {
                                    copyToClipboard(currentText);
                                } else {
                                    openInBigBang(currentText);
                                }
                            }).show();
                })
                .setNegativeButton("删除", (d, w) -> {
                    TextVaultManager.getInstance(this).deleteEntry(entry.id);
                    ToastUtil.show("已删除");
                    refreshUi();
                })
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
        if (!ShizukuBridge.isShizukuRunning()) {
            ToastUtil.show("未检测到运行中的 Shizuku，请先打开 Shizuku App 并启动服务");
            return;
        }
        if (!ShizukuBridge.isPermissionGranted()) {
            ShizukuBridge.requestPermission();
            return;
        }
        new Thread(() -> {
            boolean ok = ShizukuBridge.enableAccessibilityViaShizuku(this);
            runOnUiThread(() -> {
                ToastUtil.show(ok ? "已通过 Shizuku 一键放行受限设置/悬浮窗并开启无障碍！" : "Shizuku 已授权就绪");
                refreshUi();
            });
        }).start();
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
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(format.mime);
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, "分享导出文件"));
        } catch (Throwable e) {
            ToastUtil.show("分享失败: " + e.getMessage());
        }
    }

    private void copyAllText() {
        String all = TextVaultManager.getInstance(this).buildAllContent(false);
        if (TextUtils.isEmpty(all)) {
            ToastUtil.show("归档库为空");
            return;
        }
        copyToClipboard(all);
    }

    private void copyToClipboard(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("BigBangExport", text));
            ToastUtil.show("已复制到剪贴板（" + text.length() + " 字）");
        }
    }

    private void confirmClearAll() {
        new AlertDialog.Builder(this)
                .setTitle("清空归档库")
                .setMessage("确定要清空所有已采集的记录吗？建议先导出备份。")
                .setPositiveButton("确认清空", (d, w) -> {
                    TextVaultManager.getInstance(this).clearAll();
                    refreshUi();
                    ToastUtil.show("已清空归档库");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
