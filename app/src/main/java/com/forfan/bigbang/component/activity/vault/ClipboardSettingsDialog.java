package com.forfan.bigbang.component.activity.vault;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.SwitchCompat;

import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.shizuku.PrivilegedClipboardMonitor;
import com.forfan.bigbang.shizuku.ShizukuBridge;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.vault.TextVaultManager;
import com.shang.commonjar.contentProvider.SPHelper;
import com.shang.xposed.XposedConstant;

/**
 * Luxury Pro Settings Sheet for Clipboard Auto-Archive, Multimedia Backup,
 * Input-Box Double-Tap Quick History Interval, and Max History Retention Limit.
 */
public final class ClipboardSettingsDialog {

    private ClipboardSettingsDialog() {
    }

    public static void show(final Context context, final Runnable onSettingsChanged) {
        ScrollView scroll = new ScrollView(context);
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(context, 18), dp(context, 14), dp(context, 18), dp(context, 14));
        scroll.addView(root);

        // 1. Auto-capture clipboard toggle
        SwitchCompat swClip = addToggleRow(context, root,
                "全系统剪贴板自动收录到历史",
                "在任意软件复制文字、分词复制、或复制图片/文件，自动归档到本地历史（支持 Root/Shizuku 特权实时直连）",
                TextVaultManager.isClipboardCaptureEnabled(),
                checked -> {
                    SPHelper.save(ConstantUtil.VAULT_CLIPBOARD_CAPTURE, checked);
                    if (checked) {
                        PrivilegedClipboardMonitor.getInstance().ensureStarted(context);
                    } else {
                        PrivilegedClipboardMonitor.getInstance().stop();
                    }
                });

        // 2. Persist copied images & files toggle
        SwitchCompat swMedia = addToggleRow(context, root,
                "持久备份复制的图片与文件",
                "将复制的图片、PDF、文档等（≤24MB）拷贝至私有安全库，随时预览/OCR/再复制",
                TextVaultManager.isMediaFileCaptureEnabled(),
                checked -> SPHelper.save(ConstantUtil.VAULT_CAPTURE_MEDIA_FILES, checked));

        // 3. Input-box rapid double-tap popup toggle
        SwitchCompat swDoubleTap = addToggleRow(context, root,
                "任意输入框快速双击弹出历史窗口",
                "在微信/企业微信/浏览器等输入框连点两下，秒弹历史搜索与直接粘贴/原位分词粘贴（在 Vector 中勾选微信可实现空白输入框 100% 必弹）",
                TextVaultManager.isInputDoubleTapEnabled(),
                checked -> {
                    SPHelper.save(ConstantUtil.VAULT_INPUT_DOUBLE_TAP_ENABLED, checked);
                    syncDoubleTapPrefsToXposed(context, checked, TextVaultManager.getInputDoubleTapIntervalMs());
                });

        // 4. Double-tap speed interval slider (150ms ~ 800ms)
        int curInterval = TextVaultManager.getInputDoubleTapIntervalMs();
        TextView tvInterval = new TextView(context);
        tvInterval.setText("输入框双击判定间隔：" + curInterval + " 毫秒（推荐 350~450ms）");
        tvInterval.setTextColor(Color.parseColor("#0F172A"));
        tvInterval.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvInterval.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams intLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        intLp.topMargin = dp(context, 12);
        root.addView(tvInterval, intLp);

        SeekBar sbInterval = new SeekBar(context);
        sbInterval.setMax(13); // 150 + progress*50 -> 150..800ms
        sbInterval.setProgress(Math.max(0, Math.min(13, (curInterval - 150) / 50)));
        sbInterval.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int ms = 150 + progress * 50;
                tvInterval.setText("输入框双击判定间隔：" + ms + " 毫秒（推荐 350~450ms）");
                if (fromUser) {
                    SPHelper.save(ConstantUtil.VAULT_INPUT_DOUBLE_TAP_INTERVAL, ms);
                    syncDoubleTapPrefsToXposed(context, TextVaultManager.isInputDoubleTapEnabled(), ms);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        root.addView(sbInterval);

        // 5. Max history count presets + custom entry
        int curMax = TextVaultManager.getMaxHistoryCount();
        TextView tvMax = new TextView(context);
        tvMax.setText("最大历史保存条数：" + (curMax == 0 ? "无限制" : (curMax + " 条")) + "（⭐ 收藏与 📌 置顶永不清理）");
        tvMax.setTextColor(Color.parseColor("#0F172A"));
        tvMax.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvMax.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams maxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        maxLp.topMargin = dp(context, 14);
        root.addView(tvMax, maxLp);

        LinearLayout presetRow = new LinearLayout(context);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = dp(context, 8);

        int[] presets = new int[]{100, 300, 500, 1000, 0};
        String[] labels = new String[]{"100", "300", "500", "1000", "无限"};
        final TextView[] chipViews = new TextView[presets.length];
        for (int i = 0; i < presets.length; i++) {
            final int val = presets[i];
            TextView chip = new TextView(context);
            chip.setText(labels[i]);
            chip.setGravity(Gravity.CENTER);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            chip.setPadding(dp(context, 4), dp(context, 7), dp(context, 4), dp(context, 7));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i + 1 < presets.length) cLp.rightMargin = dp(context, 5);
            chipViews[i] = chip;
            presetRow.addView(chip, cLp);
        }
        Runnable refreshChips = () -> {
            int activeMax = TextVaultManager.getMaxHistoryCount();
            tvMax.setText("最大历史保存条数：" + (activeMax == 0 ? "无限制" : (activeMax + " 条")) + "（⭐ 收藏与 📌 置顶永不清理）");
            for (int i = 0; i < presets.length; i++) {
                boolean selected = (presets[i] == activeMax);
                chipViews[i].setTextColor(selected ? Color.WHITE : Color.parseColor("#334155"));
                chipViews[i].getPaint().setFakeBoldText(selected);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(selected ? Color.parseColor("#283593") : Color.parseColor("#E2E8F0"));
                bg.setCornerRadius(dp(context, 8));
                chipViews[i].setBackground(bg);
            }
        };
        for (int i = 0; i < presets.length; i++) {
            final int val = presets[i];
            chipViews[i].setOnClickListener(v -> {
                TextVaultManager.getInstance(context).setMaxHistoryCount(val);
                refreshChips.run();
                if (onSettingsChanged != null) onSettingsChanged.run();
            });
        }
        refreshChips.run();
        root.addView(presetRow, prLp);

        // Custom max count input row
        LinearLayout customRow = new LinearLayout(context);
        customRow.setOrientation(LinearLayout.HORIZONTAL);
        customRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crLp.topMargin = dp(context, 8);

        EditText etCustom = new EditText(context);
        etCustom.setHint("自定义条数（填 0 表示无限）");
        etCustom.setInputType(InputType.TYPE_CLASS_NUMBER);
        etCustom.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        customRow.addView(etCustom, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnApplyCustom = new Button(context);
        btnApplyCustom.setText("应用");
        btnApplyCustom.setTextColor(Color.WHITE);
        btnApplyCustom.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(Color.parseColor("#00BFA5"));
        btnBg.setCornerRadius(dp(context, 8));
        btnApplyCustom.setBackground(btnBg);
        btnApplyCustom.setOnClickListener(v -> {
            String raw = etCustom.getText().toString().trim();
            if (raw.isEmpty()) return;
            try {
                int n = Integer.parseInt(raw);
                TextVaultManager.getInstance(context).setMaxHistoryCount(Math.max(0, n));
                refreshChips.run();
                ToastUtil.show(n <= 0 ? "已设为无限制保存历史" : ("已设最大保存 " + n + " 条历史"));
                if (onSettingsChanged != null) onSettingsChanged.run();
            } catch (NumberFormatException ignored) {
            }
        });
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(context, 68), dp(context, 36));
        bLp.leftMargin = dp(context, 8);
        customRow.addView(btnApplyCustom, bLp);
        root.addView(customRow, crLp);

        // 6. Live Accessibility, Privileged IClipboard & Input-Event Diagnostics + Shizuku 1-tap Recovery
        boolean svcAlive = BigBangMonitorService.isServiceRunning();
        TextView tvDiag = new TextView(context);
        tvDiag.setText("后台剪贴板引擎：" + PrivilegedClipboardMonitor.getInstance().getStatusSummary()
                + "\n无障碍双击监听：" + (svcAlive ? "运行中 ✅" : "已断开 ❌（请点下方一键恢复）")
                + "\n最近捕获输入：" + BigBangMonitorService.sLastInputEventDebug);
        tvDiag.setTextColor(Color.parseColor(svcAlive ? "#0F766E" : "#B91C1C"));
        tvDiag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvDiag.setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8));
        GradientDrawable diagBg = new GradientDrawable();
        diagBg.setColor(Color.parseColor(svcAlive ? "#F0FDFA" : "#FEF2F2"));
        diagBg.setCornerRadius(dp(context, 8));
        tvDiag.setBackground(diagBg);
        LinearLayout.LayoutParams diagLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        diagLp.topMargin = dp(context, 12);
        root.addView(tvDiag, diagLp);

        Button btnShizukuClip = new Button(context);
        btnShizukuClip.setText("通过 Root / Shizuku 一键恢复无障碍与后台剪贴板监听");
        btnShizukuClip.setTextColor(Color.WHITE);
        btnShizukuClip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnShizukuClip.setAllCaps(false);
        GradientDrawable shBg = new GradientDrawable();
        shBg.setColor(Color.parseColor("#FF6D00"));
        shBg.setCornerRadius(dp(context, 10));
        btnShizukuClip.setBackground(shBg);
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 40));
        shLp.topMargin = dp(context, 14);
        btnShizukuClip.setOnClickListener(v -> {
            new Thread(() -> {
                ShizukuBridge.invalidateRootCache();
                if (!ShizukuBridge.checkRootSync() && !ShizukuBridge.isPermissionGranted()) {
                    ToastUtil.show("请先在 SukiSU 授予 Root 或在「功能」中授权 Shizuku");
                    return;
                }
                boolean ok = ShizukuBridge.enableAccessibilityViaShizuku(context);
                PrivilegedClipboardMonitor.getInstance().restart(context);
                ToastUtil.show(ok ? "已通过 Root/Shizuku 启动特权后台剪贴板直连 + 恢复无障碍！" : "执行失败，请检查 Root/Shizuku 状态");
            }).start();
        });
        root.addView(btnShizukuClip, shLp);

        // Keep references clean
        swClip.getId();
        swMedia.getId();
        swDoubleTap.getId();

        new AlertDialog.Builder(context)
                .setTitle("⚙️ 专业剪贴板与历史设置")
                .setView(scroll)
                .setPositiveButton("完成", (d, w) -> {
                    if (onSettingsChanged != null) onSettingsChanged.run();
                })
                .show();
    }

    private interface ToggleCallback {
        void onChanged(boolean checked);
    }

    private static SwitchCompat addToggleRow(Context context, LinearLayout parent,
                                             String title, String subtitle, boolean initial,
                                             ToggleCallback cb) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = dp(context, 10);

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView tvTitle = new TextView(context);
        tvTitle.setText(title);
        tvTitle.setTextColor(Color.parseColor("#0F172A"));
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvTitle.getPaint().setFakeBoldText(true);
        textCol.addView(tvTitle);

        TextView tvSub = new TextView(context);
        tvSub.setText(subtitle);
        tvSub.setTextColor(Color.parseColor("#64748B"));
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        textCol.addView(tvSub);

        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        SwitchCompat sw = new SwitchCompat(context);
        sw.setChecked(initial);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> cb.onChanged(isChecked));
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.leftMargin = dp(context, 8);
        row.addView(sw, swLp);

        parent.addView(row, rLp);
        return sw;
    }

    private static void syncDoubleTapPrefsToXposed(Context context, boolean enabled, int intervalMs) {
        try {
            XposedConstant.getSafePrefs(context).edit()
                    .putBoolean(XposedConstant.SP_INPUT_DOUBLE_TAP_ENABLED, enabled)
                    .putInt(XposedConstant.SP_INPUT_DOUBLE_TAP_INTERVAL, intervalMs)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private static int dp(Context ctx, int v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics());
    }
}
