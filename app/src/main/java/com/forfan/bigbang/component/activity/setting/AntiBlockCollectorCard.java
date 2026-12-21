package com.forfan.bigbang.component.activity.setting;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.forfan.bigbang.BuildConfig;
import com.forfan.bigbang.baseCard.AbsCard;
import com.forfan.bigbang.component.activity.BigBangActivity;
import com.forfan.bigbang.component.activity.DonateActivity;
import com.forfan.bigbang.component.activity.searchengine.SearchEngineActivity;
import com.forfan.bigbang.component.activity.vault.ClipboardSettingsDialog;
import com.forfan.bigbang.component.activity.vault.TextVaultActivity;
import com.forfan.bigbang.shizuku.ShizukuBridge;
import com.forfan.bigbang.util.ArcTipViewController;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.vault.TextVaultManager;

/**
 * Modern Indigo-Teal Hero Dashboard Card for 万能分词 (BigBangPlus).
 */
public class AntiBlockCollectorCard extends AbsCard {

    public AntiBlockCollectorCard(Context context) {
        super(context);
        buildView(context);
    }

    private void buildView(Context context) {
        setCardBackgroundColor(Color.TRANSPARENT);
        setCardElevation(dp(4));

        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(16), dp(16), dp(16), dp(14));

        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#1A237E"), Color.parseColor("#283593"), Color.parseColor("#00796B")});
        bg.setCornerRadius(dp(14));
        container.setBackground(bg);

        LayoutParams rootLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addView(container, rootLp);

        // Header row with title + pill badge
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(context);
        title.setText("万能分词 · BigBangPlus");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.getPaint().setFakeBoldText(true);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = new TextView(context);
        badge.setText("v" + BuildConfig.VERSION_NAME + " · 全离线");
        badge.setTextColor(Color.parseColor("#E0F2F1"));
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        badge.setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(Color.parseColor("#33FFFFFF"));
        badgeBg.setCornerRadius(dp(12));
        badge.setBackground(badgeBg);
        header.addView(badge);
        container.addView(header);

        int count = TextVaultManager.getInstance(context).loadEntries().size();
        String privStatus = ShizukuBridge.isRootGranted()
                ? "Root (UID=0) 满血"
                : (ShizukuBridge.isShizukuOnlyGranted() ? "Shizuku 已就绪" : "支持 Root / Shizuku");
        TextView desc = new TextView(context);
        desc.setText("内置 PaddleOCR " + BuildConfig.OCR_MODEL_TIER
                + " + Jieba 35万词 + 离线中文字典/词典/成语（31万词条带拼音）+ 多路免费智能翻译。\n"
                + "作者：解江磊  |  " + privStatus + "  |  历史 " + count + " 条");
        desc.setTextColor(Color.parseColor("#DDE8FF"));
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        desc.setLineSpacing(dp(2), 1.0f);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.topMargin = dp(8);
        container.addView(desc, descLp);

        LinearLayout btnRow1 = new LinearLayout(context);
        btnRow1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams row1Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row1Lp.topMargin = dp(12);
        btnRow1.setLayoutParams(row1Lp);

        Button btnLaunch = makeBtn(context, "开启悬浮球", "#00BFA5", false);
        btnLaunch.setOnClickListener(v -> {
            if (!Settings.canDrawOverlays(context)) {
                if (ShizukuBridge.isPermissionGranted()) {
                    ToastUtil.show("正在通过 Shizuku 自动授予悬浮窗权限…");
                    new Thread(() -> {
                        ShizukuBridge.grantOverlayViaShizuku(context);
                        postDelayed(() -> {
                            if (Settings.canDrawOverlays(context)) {
                                ArcTipViewController.getInstance().ensureVisibleAndEnabled();
                            } else {
                                openOverlaySettings(context);
                            }
                        }, 250);
                    }).start();
                    return;
                }
                openOverlaySettings(context);
                return;
            }
            ArcTipViewController.getInstance().ensureVisibleAndEnabled();
        });

        Button btnOpenVault = makeBtn(context, "超级历史 / 搜索", "#3949AB", true);
        btnOpenVault.setOnClickListener(v -> {
            Intent intent = new Intent(context, TextVaultActivity.class);
            context.startActivity(intent);
        });

        btnRow1.addView(btnLaunch);
        btnRow1.addView(btnOpenVault);
        container.addView(btnRow1);

        LinearLayout btnRow2 = new LinearLayout(context);
        btnRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row2Lp.topMargin = dp(8);
        btnRow2.setLayoutParams(row2Lp);

        Button btnClipSettings = makeBtn(context, "剪贴板与双击设置", "#5E35B1", false);
        btnClipSettings.setOnClickListener(v -> ClipboardSettingsDialog.show(context, null));

        Button btnDonate = makeBtn(context, "给作者加鸡腿", "#FF6D00", true);
        btnDonate.setOnClickListener(v -> {
            Intent intent = new Intent(context, DonateActivity.class);
            context.startActivity(intent);
        });

        btnRow2.addView(btnClipSettings);
        btnRow2.addView(btnDonate);
        container.addView(btnRow2);

        LinearLayout btnRow3 = new LinearLayout(context);
        btnRow3.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams row3Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row3Lp.topMargin = dp(8);
        btnRow3.setLayoutParams(row3Lp);

        Button btnOfflineDict = makeBtn(context, "📖 离线字典/成语/翻译", "#00897B", false);
        btnOfflineDict.setOnClickListener(v -> {
            Intent intent = new Intent(context, BigBangActivity.class);
            intent.putExtra(BigBangActivity.EXTRA_OPEN_DICT_DIRECT, true);
            intent.putExtra(BigBangActivity.EXTRA_FROM_VAULT, true);
            context.startActivity(intent);
        });

        Button btnSearchEngine = makeBtn(context, "🔍 搜索引擎管理", "#1565C0", true);
        btnSearchEngine.setOnClickListener(v -> {
            Intent intent = new Intent(context, SearchEngineActivity.class);
            context.startActivity(intent);
        });

        btnRow3.addView(btnOfflineDict);
        btnRow3.addView(btnSearchEngine);
        container.addView(btnRow3);
    }

    private void openOverlaySettings(Context context) {
        Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + context.getPackageName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(i);
        ToastUtil.show("请先开启万能分词悬浮窗权限");
    }

    private Button makeBtn(Context context, String label, String colorHex, boolean isLast) {
        Button btn = new Button(context);
        btn.setText(label);
        btn.setTextColor(Color.WHITE);
        btn.setAllCaps(false);
        btn.setSingleLine(true);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btn.getPaint().setFakeBoldText(true);
        btn.setPadding(dp(4), 0, dp(4), 0);
        btn.setMinHeight(0);
        btn.setMinimumHeight(0);
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(colorHex));
        d.setCornerRadius(dp(10));
        d.setStroke(dp(1), Color.parseColor("#44FFFFFF"));
        btn.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        lp.rightMargin = isLast ? 0 : dp(7);
        btn.setLayoutParams(lp);
        return btn;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
