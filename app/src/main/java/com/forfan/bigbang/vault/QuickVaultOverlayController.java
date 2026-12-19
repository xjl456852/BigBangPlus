package com.forfan.bigbang.vault;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import com.forfan.bigbang.BigBangApp;
import com.forfan.bigbang.component.activity.BigBangActivity;
import com.forfan.bigbang.component.activity.vault.TextVaultActivity;
import com.forfan.bigbang.ocr.OfflineOcrEngine;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.NotificationHelper;
import com.forfan.bigbang.util.ToastUtil;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Luxury Obsidian-Glass Quick History & Paste Overlay (v2.0.0).
 *
 * Triggered by rapid double-tap inside ANY input box (EditText, WeChat input, browser search, etc.):
 * - Overlays cleanly without pausing the underlying app (preserves exact cursor position!).
 * - Auto-syncs system clipboard on focus gain (works even without Shizuku!).
 * - Live multi-keyword search + category pills (全部 / 置顶 / 文字 / 图片 / 文件 / 链接).
 * - 1-tap "直接粘贴" into active input box OR "炸词粘贴" (BigBang -> pick exact words -> auto paste back!).
 * - Supports copied Images (live thumbnail + copy/paste + 1-tap Offline PP-OCRv6 -> paste back!) and Files.
 */
public class QuickVaultOverlayController {

    private static volatile QuickVaultOverlayController sInstance;

    private final Context mContext;
    private final WindowManager mWindowManager;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private View mOverlayRoot;
    private EditText mEtSearch;
    private TextView mTvCount;
    private LinearLayout mCatRow;
    private LinearLayout mListContainer;
    private String mCurrentCategory = TextVaultManager.CAT_ALL;
    private String mCurrentQuery = "";
    private String mSourcePackage = "";
    private boolean mShowing = false;

    private QuickVaultOverlayController(Context context) {
        mContext = context.getApplicationContext();
        mWindowManager = (WindowManager) mContext.getSystemService(Context.WINDOW_SERVICE);
    }

    public static QuickVaultOverlayController getInstance() {
        if (sInstance == null) {
            synchronized (QuickVaultOverlayController.class) {
                if (sInstance == null) {
                    sInstance = new QuickVaultOverlayController(BigBangApp.getInstance());
                }
            }
        }
        return sInstance;
    }

    public boolean isShowing() {
        return mShowing;
    }

    public void show(final String sourcePackage) {
        mMainHandler.post(() -> showInternal(sourcePackage));
    }

    public void dismiss() {
        mMainHandler.post(this::dismissInternal);
    }

    private void showInternal(String sourcePackage) {
        if (!Settings.canDrawOverlays(mContext)) {
            ToastUtil.show("请先授予万能分词悬浮窗权限以启用输入框双击历史");
            return;
        }
        dismissInternal();
        mSourcePackage = sourcePackage == null ? "" : sourcePackage;
        mCurrentCategory = TextVaultManager.CAT_ALL;
        mCurrentQuery = "";

        DisplayMetrics dm = new DisplayMetrics();
        mWindowManager.getDefaultDisplay().getRealMetrics(dm);
        int screenH = dm.heightPixels > 0 ? dm.heightPixels : 2200;

        // Dim backdrop + intercept Back key & outside taps cleanly
        FrameLayout backdrop = new FrameLayout(mContext) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent event) {
                if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                    dismissInternal();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }

            @Override
            public void onWindowFocusChanged(boolean hasWindowFocus) {
                super.onWindowFocusChanged(hasWindowFocus);
                if (hasWindowFocus) {
                    // Android 10-17 always allows reading clipboard once our window has focus!
                    TextVaultManager.VaultEntry synced = TextVaultManager.getInstance(mContext)
                            .capturePrimaryClip(mContext, mSourcePackage);
                    if (synced != null) {
                        refreshList();
                    }
                }
            }
        };
        backdrop.setBackgroundColor(Color.parseColor("#66020617"));
        backdrop.setOnClickListener(v -> dismissInternal());

        // Obsidian frosted-glass main sheet
        LinearLayout sheet = new LinearLayout(mContext);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(12), dp(12), dp(12), dp(10));
        GradientDrawable sheetBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#F70F172A"), Color.parseColor("#FA1E293B")});
        sheetBg.setCornerRadius(dp(20));
        sheetBg.setStroke(dp(1.2f), Color.parseColor("#5538BDF8"));
        sheet.setBackground(sheetBg);
        sheet.setElevation(dp(12));
        sheet.setClickable(true); // prevent clicks inside sheet from dismissing backdrop

        // 1. Header bar
        LinearLayout header = new LinearLayout(mContext);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(mContext);
        title.setText("✨ 万能分词 · 极速历史");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        title.getPaint().setFakeBoldText(true);
        header.addView(title);

        mTvCount = new TextView(mContext);
        mTvCount.setTextColor(Color.parseColor("#5EEAD4"));
        mTvCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mTvCount.setPadding(dp(8), dp(2), dp(8), dp(2));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(Color.parseColor("#2600BFA5"));
        badgeBg.setCornerRadius(dp(10));
        mTvCount.setBackground(badgeBg);
        LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        countLp.leftMargin = dp(8);
        header.addView(mTvCount, countLp);

        View spacer = new View(mContext);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView btnOpenCenter = makeHeaderAction("管理/设置", "#93C5FD");
        btnOpenCenter.setOnClickListener(v -> {
            dismissInternal();
            try {
                Intent i = new Intent(mContext, TextVaultActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                mContext.startActivity(i);
            } catch (Throwable ignored) {
            }
        });
        header.addView(btnOpenCenter);

        TextView btnClose = makeHeaderAction("✕", "#FCA5A5");
        btnClose.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        btnClose.setOnClickListener(v -> dismissInternal());
        header.addView(btnClose);

        sheet.addView(header);

        // 2. Live search box
        LinearLayout searchWrap = new LinearLayout(mContext);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        searchWrap.setPadding(dp(10), dp(4), dp(8), dp(4));
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setColor(Color.parseColor("#26FFFFFF"));
        searchBg.setCornerRadius(dp(12));
        searchBg.setStroke(dp(1), Color.parseColor("#33FFFFFF"));
        searchWrap.setBackground(searchBg);

        mEtSearch = new EditText(mContext);
        mEtSearch.setBackground(null);
        mEtSearch.setHint("🔍 搜索历史文字、图片、文件名（空格多词）…");
        mEtSearch.setHintTextColor(Color.parseColor("#94A3B8"));
        mEtSearch.setTextColor(Color.WHITE);
        mEtSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mEtSearch.setSingleLine(true);
        mEtSearch.setPadding(dp(2), dp(6), dp(6), dp(6));
        searchWrap.addView(mEtSearch, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnClearSearch = new TextView(mContext);
        btnClearSearch.setText("清空");
        btnClearSearch.setTextColor(Color.parseColor("#CBD5E1"));
        btnClearSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btnClearSearch.setPadding(dp(8), dp(4), dp(4), dp(4));
        btnClearSearch.setVisibility(View.GONE);
        btnClearSearch.setOnClickListener(v -> mEtSearch.setText(""));
        searchWrap.addView(btnClearSearch);

        mEtSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                mCurrentQuery = s == null ? "" : s.toString();
                btnClearSearch.setVisibility(TextUtils.isEmpty(mCurrentQuery) ? View.GONE : View.VISIBLE);
                refreshList();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchLp.topMargin = dp(8);
        sheet.addView(searchWrap, searchLp);

        // 3. Category Filter Pills
        HorizontalScrollView catScroll = new HorizontalScrollView(mContext);
        catScroll.setHorizontalScrollBarEnabled(false);
        mCatRow = new LinearLayout(mContext);
        mCatRow.setOrientation(LinearLayout.HORIZONTAL);
        catScroll.addView(mCatRow);
        LinearLayout.LayoutParams catLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        catLp.topMargin = dp(8);
        sheet.addView(catScroll, catLp);
        rebuildCategoryPills();

        // 4. Scrollable History Cards
        ScrollView scrollView = new ScrollView(mContext);
        mListContainer = new LinearLayout(mContext);
        mListContainer.setOrientation(LinearLayout.VERTICAL);
        mListContainer.setPadding(0, dp(4), 0, dp(6));
        scrollView.addView(mListContainer);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (screenH * 0.46f));
        listLp.topMargin = dp(8);
        sheet.addView(scrollView, listLp);

        // Subtle footer tip
        TextView tip = new TextView(mContext);
        tip.setText("轻点卡片直接粘贴进输入框 · 点「炸词粘贴」精准选词后自动回填");
        tip.setTextColor(Color.parseColor("#94A3B8"));
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = dp(4);
        sheet.addView(tip, tipLp);

        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        sheetLp.setMargins(dp(12), dp(36), dp(12), dp(36));
        backdrop.addView(sheet, sheetLp);

        int flags = WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        WindowManager.LayoutParams wmLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                NotificationHelper.getOverlayWindowType(),
                flags,
                PixelFormat.TRANSLUCENT);
        wmLp.gravity = Gravity.CENTER;
        wmLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN;

        backdrop.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
                dismissInternal();
                return true;
            }
            return false;
        });

        try {
            mWindowManager.addView(backdrop, wmLp);
            mOverlayRoot = backdrop;
            mShowing = true;
            refreshList();
        } catch (Throwable e) {
            ToastUtil.show("弹出快捷历史失败: " + e.getMessage());
        }
    }

    private void dismissInternal() {
        if (mEtSearch != null) {
            try {
                InputMethodManager imm = (InputMethodManager) mContext.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(mEtSearch.getWindowToken(), 0);
            } catch (Throwable ignored) {
            }
        }
        if (mOverlayRoot != null) {
            try {
                mWindowManager.removeView(mOverlayRoot);
            } catch (Throwable ignored) {
            }
            mOverlayRoot = null;
        }
        mShowing = false;
    }

    private void rebuildCategoryPills() {
        if (mCatRow == null) return;
        mCatRow.removeAllViews();
        String[][] cats = new String[][]{
                {TextVaultManager.CAT_ALL, "全部"},
                {TextVaultManager.CAT_PINNED, "📌 置顶"},
                {TextVaultManager.CAT_TEXT, "文字"},
                {TextVaultManager.CAT_IMAGE, "🖼️ 图片"},
                {TextVaultManager.CAT_FILE, "📎 文件"},
                {TextVaultManager.CAT_LINK, "🔗 链接"}
        };
        for (String[] pair : cats) {
            final String key = pair[0];
            boolean active = key.equals(mCurrentCategory);
            TextView chip = new TextView(mContext);
            chip.setText(pair[1]);
            chip.setTextColor(active ? Color.WHITE : Color.parseColor("#CBD5E1"));
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            chip.getPaint().setFakeBoldText(active);
            chip.setPadding(dp(12), dp(5), dp(12), dp(5));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(active ? Color.parseColor("#00BFA5") : Color.parseColor("#22FFFFFF"));
            bg.setCornerRadius(dp(14));
            chip.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            chip.setOnClickListener(v -> {
                mCurrentCategory = key;
                rebuildCategoryPills();
                refreshList();
            });
            mCatRow.addView(chip, lp);
        }
    }

    private void refreshList() {
        if (mListContainer == null) return;
        List<TextVaultManager.VaultEntry> list = TextVaultManager.getInstance(mContext)
                .searchEntries(mCurrentQuery, mCurrentCategory);
        if (mTvCount != null) {
            mTvCount.setText(list.size() + " 条");
        }
        mListContainer.removeAllViews();
        if (list.isEmpty()) {
            TextView empty = new TextView(mContext);
            empty.setText(TextUtils.isEmpty(mCurrentQuery)
                    ? "当前分类暂无历史记录\n复制文字、图片或文件后会自动出现在这里"
                    : "未找到包含「" + mCurrentQuery + "」的历史记录");
            empty.setTextColor(Color.parseColor("#94A3B8"));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(12), dp(36), dp(12), dp(36));
            mListContainer.addView(empty);
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
        int renderCap = Math.min(list.size(), 80); // keep overlay silky-smooth even with 1000+ entries
        for (int i = 0; i < renderCap; i++) {
            mListContainer.addView(buildItemCard(list.get(i), fmt));
        }
        if (list.size() > renderCap) {
            TextView more = new TextView(mContext);
            more.setText("已展示前 " + renderCap + " 条，请输入关键词快速检索其余 " + (list.size() - renderCap) + " 条");
            more.setTextColor(Color.parseColor("#94A3B8"));
            more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            more.setGravity(Gravity.CENTER);
            more.setPadding(dp(8), dp(8), dp(8), dp(8));
            mListContainer.addView(more);
        }
    }

    private View buildItemCard(final TextVaultManager.VaultEntry entry, SimpleDateFormat fmt) {
        LinearLayout card = new LinearLayout(mContext);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(10), dp(9), dp(10), dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(entry.pinned ? Color.parseColor("#2A3949AB") : Color.parseColor("#18FFFFFF"));
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), entry.pinned ? Color.parseColor("#88F59E0B") : Color.parseColor("#24FFFFFF"));
        card.setBackground(bg);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(7);
        card.setLayoutParams(cardLp);

        // Meta row
        TextView meta = new TextView(mContext);
        String prefix = entry.pinned ? "📌 置顶 · " : "";
        String sizeInfo = entry.isText()
                ? ((entry.text == null ? 0 : entry.text.length()) + "字")
                : TextVaultManager.formatFileSize(entry.fileSize);
        meta.setText(prefix + fmt.format(new Date(entry.timestamp)) + " · " + entry.method + " · " + sizeInfo);
        meta.setTextColor(entry.pinned ? Color.parseColor("#FCD34D") : Color.parseColor("#5EEAD4"));
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        card.addView(meta);

        // Content body
        if (entry.isImage()) {
            LinearLayout mediaRow = new LinearLayout(mContext);
            mediaRow.setOrientation(LinearLayout.HORIZONTAL);
            mediaRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mrLp.topMargin = dp(6);

            ImageView thumb = new ImageView(mContext);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Bitmap bmp = decodeThumbnail(entry.mediaPath, dp(64));
            if (bmp != null) {
                thumb.setImageBitmap(bmp);
            } else {
                thumb.setBackgroundColor(Color.parseColor("#33FFFFFF"));
            }
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(dp(64), dp(64));
            tLp.rightMargin = dp(10);
            mediaRow.addView(thumb, tLp);

            TextView info = new TextView(mContext);
            info.setText("🖼️ " + (TextUtils.isEmpty(entry.fileName) ? "剪贴板图片" : entry.fileName)
                    + "\n" + TextVaultManager.formatFileSize(entry.fileSize));
            info.setTextColor(Color.WHITE);
            info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            mediaRow.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(mediaRow, mrLp);
            card.setOnClickListener(v -> triggerPasteEntry(entry));
        } else if (entry.isFile()) {
            TextView info = new TextView(mContext);
            info.setText("📎 " + (TextUtils.isEmpty(entry.fileName) ? entry.text : entry.fileName)
                    + "  (" + TextVaultManager.formatFileSize(entry.fileSize) + ")");
            info.setTextColor(Color.WHITE);
            info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            info.setMaxLines(2);
            info.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            iLp.topMargin = dp(5);
            card.addView(info, iLp);
            card.setOnClickListener(v -> triggerPasteEntry(entry));
        } else {
            TextView body = new TextView(mContext);
            body.setText(entry.text);
            body.setTextColor(Color.parseColor("#F1F5F9"));
            body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
            body.setMaxLines(3);
            body.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.topMargin = dp(4);
            card.addView(body, bLp);

            // Tapping the text card directly pastes it right into the active input box!
            card.setOnClickListener(v -> triggerPasteText(entry.text));
        }

        // Action row
        LinearLayout actions = new LinearLayout(mContext);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = dp(7);

        if (entry.isText()) {
            actions.addView(makeSmallBtn("直接粘贴", "#00BFA5", v -> triggerPasteText(entry.text)));
            actions.addView(makeSmallBtn("炸词粘贴", "#3949AB", v -> launchBigBangPasteBack(entry.text)));
        } else if (entry.isImage()) {
            actions.addView(makeSmallBtn("粘贴/复制图", "#00BFA5", v -> triggerPasteEntry(entry)));
            actions.addView(makeSmallBtn("OCR炸词贴", "#8E24AA", v -> runImageOcrAndPasteBack(entry)));
        } else {
            actions.addView(makeSmallBtn("复制文件", "#00BFA5", v -> triggerPasteEntry(entry)));
            actions.addView(makeSmallBtn("分享", "#3949AB", v -> shareMediaFile(entry)));
        }

        actions.addView(makeSmallBtn(entry.pinned ? "取消顶" : "置顶", "#D97706", v -> {
            TextVaultManager.getInstance(mContext).togglePin(entry.id);
            refreshList();
        }));
        actions.addView(makeSmallBtn("删", "#DC2626", v -> {
            TextVaultManager.getInstance(mContext).deleteEntry(entry.id);
            refreshList();
        }));

        card.addView(actions, aLp);
        return card;
    }

    private void triggerPasteText(String text) {
        if (TextUtils.isEmpty(text)) return;
        dismissInternal();
        Intent i = new Intent(ConstantUtil.VAULT_PASTE_TO_INPUT_BROADCAST);
        i.setPackage(mContext.getPackageName());
        i.putExtra(ConstantUtil.EXTRA_PASTE_TEXT, text);
        mContext.sendBroadcast(i);
    }

    private void triggerPasteEntry(TextVaultManager.VaultEntry entry) {
        dismissInternal();
        Intent i = new Intent(ConstantUtil.VAULT_PASTE_TO_INPUT_BROADCAST);
        i.setPackage(mContext.getPackageName());
        i.putExtra(ConstantUtil.EXTRA_PASTE_ENTRY_ID, entry.id);
        mContext.sendBroadcast(i);
    }

    private void launchBigBangPasteBack(String text) {
        if (TextUtils.isEmpty(text)) return;
        dismissInternal();
        try {
            Intent intent = new Intent(mContext, BigBangActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra(BigBangActivity.TO_SPLIT_STR, text);
            intent.putExtra(BigBangActivity.EXTRA_FROM_VAULT, true);
            intent.putExtra(BigBangActivity.EXTRA_PASTE_BACK_MODE, true);
            mContext.startActivity(intent);
        } catch (Throwable e) {
            ToastUtil.show("打开炸词失败: " + e.getMessage());
        }
    }

    private void runImageOcrAndPasteBack(TextVaultManager.VaultEntry entry) {
        if (TextUtils.isEmpty(entry.mediaPath) || !new File(entry.mediaPath).exists()) {
            ToastUtil.show("本地图片文件不存在");
            return;
        }
        dismissInternal();
        ToastUtil.show("PP-OCRv6 正在识别图片文字…");
        OfflineOcrEngine.recognizeFile(entry.mediaPath, new OfflineOcrEngine.Callback() {
            @Override
            public void onSuccess(String recognizedText) {
                TextVaultManager.getInstance(mContext).addEntry(
                        mSourcePackage, "图片OCR提取", recognizedText, "离线OCR");
                launchBigBangPasteBack(recognizedText);
            }

            @Override
            public void onError(Throwable throwable) {
                ToastUtil.show("图片识图失败: " + throwable.getMessage());
            }
        });
    }

    private void shareMediaFile(TextVaultManager.VaultEntry entry) {
        if (TextUtils.isEmpty(entry.mediaPath) || !new File(entry.mediaPath).exists()) {
            ToastUtil.show("本地文件不存在");
            return;
        }
        dismissInternal();
        try {
            Uri uri = FileProvider.getUriForFile(mContext, mContext.getPackageName() + ".fileprovider", new File(entry.mediaPath));
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType(TextUtils.isEmpty(entry.mimeType) ? "*/*" : entry.mimeType);
            share.putExtra(Intent.EXTRA_STREAM, uri);
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            Intent chooser = Intent.createChooser(share, "分享文件");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            mContext.startActivity(chooser);
        } catch (Throwable e) {
            ToastUtil.show("分享失败: " + e.getMessage());
        }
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

    private TextView makeHeaderAction(String label, String colorHex) {
        TextView tv = new TextView(mContext);
        tv.setText(label);
        tv.setTextColor(Color.parseColor(colorHex));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setPadding(dp(8), dp(4), dp(6), dp(4));
        return tv;
    }

    private TextView makeSmallBtn(String label, String colorHex, View.OnClickListener listener) {
        TextView tv = new TextView(mContext);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(8), dp(6), dp(8), dp(6));
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(colorHex));
        d.setCornerRadius(dp(8));
        tv.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                label.length() <= 2 ? ViewGroup.LayoutParams.WRAP_CONTENT : 0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                label.length() <= 2 ? 0f : 1f);
        lp.rightMargin = dp(5);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(listener);
        return tv;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, mContext.getResources().getDisplayMetrics());
    }
}
