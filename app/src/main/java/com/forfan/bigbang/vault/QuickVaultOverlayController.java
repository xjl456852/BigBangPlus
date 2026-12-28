package com.forfan.bigbang.vault;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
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
import android.view.ContextThemeWrapper;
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
import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.setting.SettingActivity;
import com.forfan.bigbang.component.activity.vault.TextVaultActivity;
import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.ocr.OfflineOcrEngine;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.LocalWordSegmenter;
import com.forfan.bigbang.util.NotificationHelper;
import com.forfan.bigbang.util.ToastUtil;
import com.shang.commonjar.contentProvider.SPHelper;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Luxury Obsidian-Glass Quick History + In-Place Jieba BigBang Paste Overlay (v2.0.1).
 *
 * Key architecture upgrades:
 * - Zero Activity launch for "分词粘贴" & "OCR分词贴": runs 100% IN-PLACE inside the overlay!
 *   Eliminates Android 15-17 BAL blocks, crashes, and task switches while preserving exact cursor position!
 * - Built-in Jieba 350k offline word segmentation + contiguous multi-line drag selection right in the sheet!
 * - Always defers WindowManager.removeView() via Handler.post() to avoid Android 17 ViewRootImpl dispatch crashes.
 * - Uses ContextThemeWrapper(AppTheme) and async clipboard sync on focus gain.
 */
public class QuickVaultOverlayController {

    private static volatile QuickVaultOverlayController sInstance;
    private static final Pattern PURE_PUNCT = Pattern.compile("^[\\p{P}\\p{S}\\s]+$");

    private final Context mAppContext;
    private final Context mUiContext;
    private final WindowManager mWindowManager;
    private WindowManager mAttachedWm;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mBgExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BigBang-QuickOverlay-IO");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    private View mOverlayRoot;
    private LinearLayout mHistoryPane;
    private LinearLayout mBangPane;
    private EditText mEtSearch;
    private TextView mTvCount;
    private LinearLayout mCatRow;
    private LinearLayout mListContainer;

    // In-place BigBang state
    private TextView mTvBangPreview;
    private TextView mBtnBangMode;
    private TextView mBtnDragLock;
    private TextView mBtnPunctToggle;
    private TextView mBtnSpaceToggle;
    private ScrollView mBangScrollView;
    private InlineWordFlowLayout mWordFlow;
    private TextView mTvBangLoading;
    private String mBangSourceText = "";
    private boolean mBangFineCharMode = false;
    private boolean mBangHidePunct = false;
    private boolean mBangKeepSpace = true;
    private boolean mBangDragSelectMode = true;
    private final List<String> mBangTokens = new ArrayList<>();
    private final List<String> mBangLeadingSpaces = new ArrayList<>();
    private final List<Boolean> mBangSelected = new ArrayList<>();

    private String mFilterContentType = TextVaultManager.CAT_ALL;
    private boolean mFilterFavorite = false;
    private boolean mFilterPinned = false;
    private boolean mFilterLink = false;
    private String mCurrentQuery = "";
    private String mSourcePackage = "";
    private int mSourceUserId = 0;
    private volatile boolean mShowing = false;
    private volatile long mLastShowReqMs = 0L;
    private volatile long mLastPasteTriggerMs = 0L;

    private QuickVaultOverlayController(Context context) {
        mAppContext = context.getApplicationContext();
        mUiContext = new ContextThemeWrapper(mAppContext, R.style.AppTheme);
        mWindowManager = (WindowManager) mAppContext.getSystemService(Context.WINDOW_SERVICE);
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
        show(sourcePackage, 0);
    }

    public void show(final String sourcePackage, final int sourceUserId) {
        // Secondary Android user (e.g. ColorOS USER 999 MultiApp): NEVER add local overlay (causes OplusViewRootImpl error)!
        // Relay straight to USER 0 so USER 0 opens the unified shared History sheet!
        if (BigBangMonitorService.isSecondaryUser()) {
            BigBangMonitorService.relayOpenQuickOverlayToUser0(sourcePackage,
                    sourceUserId > 0 ? sourceUserId : BigBangMonitorService.getCurrentUserId());
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (mShowing || (now - mLastShowReqMs) < 350L) {
            return;
        }
        mLastShowReqMs = now;
        mMainHandler.post(() -> showInternal(sourcePackage, sourceUserId));
    }

    public void dismiss() {
        mMainHandler.post(this::dismissInternal);
    }

    /**
     * Upgrades the paste target user (e.g. 0 -> 999) when a more precise cross-user double-tap signal
     * for the SAME app arrives right after the sheet was opened by the accessibility path.
     */
    public void upgradeSourceUserId(final String sourcePackage, final int sourceUserId) {
        if (sourceUserId <= 0 || TextUtils.isEmpty(sourcePackage)) return;
        mMainHandler.post(() -> {
            if (mSourceUserId == 0 && sourcePackage.equals(mSourcePackage)) {
                mSourceUserId = sourceUserId;
            }
        });
    }

    private void dismissDeferred() {
        mMainHandler.post(this::dismissInternal);
    }

    private void showInternal(String sourcePackage, int sourceUserId) {
        if (BigBangMonitorService.isSecondaryUser()) {
            BigBangMonitorService.relayOpenQuickOverlayToUser0(sourcePackage,
                    sourceUserId > 0 ? sourceUserId : BigBangMonitorService.getCurrentUserId());
            return;
        }
        if (!Settings.canDrawOverlays(mAppContext) && !BigBangMonitorService.isServiceRunning()) {
            ToastUtil.show("请先授予万能分词悬浮窗权限以启用输入框双击历史");
            return;
        }
        dismissInternal();
        mSourcePackage = sourcePackage == null ? "" : sourcePackage;
        mSourceUserId = sourceUserId;
        mFilterContentType = TextVaultManager.CAT_ALL;
        mFilterFavorite = false;
        mFilterPinned = false;
        mFilterLink = false;
        mCurrentQuery = "";

        DisplayMetrics dm = new DisplayMetrics();
        try {
            mWindowManager.getDefaultDisplay().getRealMetrics(dm);
        } catch (Throwable ignored) {
        }
        int screenH = dm.heightPixels > 0 ? dm.heightPixels : 2200;

        FrameLayout backdrop = new FrameLayout(mUiContext) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent event) {
                if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                    if (mBangPane != null && mBangPane.getVisibility() == View.VISIBLE) {
                        showHistoryPane();
                    } else {
                        dismissDeferred();
                    }
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }

            @Override
            public void onWindowFocusChanged(boolean hasWindowFocus) {
                super.onWindowFocusChanged(hasWindowFocus);
                if (hasWindowFocus && TextVaultManager.isClipboardCaptureEnabled()) {
                    // Android 10-17 always permits reading clipboard when our overlay gains focus!
                    mBgExecutor.execute(() -> {
                        TextVaultManager.VaultEntry synced = TextVaultManager.getInstance(mAppContext)
                                .capturePrimaryClip(mAppContext, mSourcePackage);
                        if (synced != null) {
                            mMainHandler.post(() -> {
                                if (mShowing) refreshList();
                            });
                        }
                    });
                }
            }
        };
        backdrop.setBackgroundColor(Color.parseColor("#66020617"));
        backdrop.setOnClickListener(v -> dismissDeferred());

        // Obsidian frosted-glass main sheet
        LinearLayout sheet = new LinearLayout(mUiContext);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(12), dp(12), dp(12), dp(10));
        GradientDrawable sheetBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#F70F172A"), Color.parseColor("#FA1E293B")});
        sheetBg.setCornerRadius(dp(20));
        sheetBg.setStroke(dp(1.2f), Color.parseColor("#5538BDF8"));
        sheet.setBackground(sheetBg);
        sheet.setElevation(dp(12));
        sheet.setClickable(true);

        mHistoryPane = buildHistoryPane(screenH);
        mBangPane = buildInlineBigBangPane(screenH);
        mBangPane.setVisibility(View.GONE);

        sheet.addView(mHistoryPane, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(mBangPane, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        sheetLp.setMargins(dp(12), dp(36), dp(12), dp(36));
        backdrop.addView(sheet, sheetLp);

        int flags = WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        WindowManager targetWm = BigBangMonitorService.getBestOverlayWindowManager(mAppContext);
        WindowManager.LayoutParams wmLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                BigBangMonitorService.getBestOverlayWindowType(),
                flags,
                PixelFormat.TRANSLUCENT);
        wmLp.gravity = Gravity.CENTER;
        wmLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED;

        backdrop.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
                dismissDeferred();
                return true;
            }
            return false;
        });

        try {
            targetWm.addView(backdrop, wmLp);
            mAttachedWm = targetWm;
            mOverlayRoot = backdrop;
            mShowing = true;
            refreshList();
        } catch (Throwable e) {
            try {
                wmLp.type = NotificationHelper.getOverlayWindowType();
                mWindowManager.addView(backdrop, wmLp);
                mAttachedWm = mWindowManager;
                mOverlayRoot = backdrop;
                mShowing = true;
                refreshList();
            } catch (Throwable e2) {
                mShowing = false;
                ToastUtil.show("弹出快捷历史失败: " + e2.getMessage());
            }
        }
    }

    // ==================== Pane 1: Quick History & Live Search ====================

    private LinearLayout buildHistoryPane(int screenH) {
        LinearLayout pane = new LinearLayout(mUiContext);
        pane.setOrientation(LinearLayout.VERTICAL);

        // Header
        LinearLayout header = new LinearLayout(mUiContext);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(mUiContext);
        title.setText("✨ 万能分词 · 极速历史");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        title.getPaint().setFakeBoldText(true);
        header.addView(title);

        mTvCount = new TextView(mUiContext);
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

        header.addView(new View(mUiContext), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView btnOpenCenter = makeHeaderAction("历史", "#93C5FD");
        btnOpenCenter.setOnClickListener(v -> {
            Intent i = new Intent(mAppContext, TextVaultActivity.class);
            BigBangMonitorService.launchActivitySafe(i);
            mMainHandler.postDelayed(this::dismissInternal, 140);
        });
        header.addView(btnOpenCenter);

        TextView btnOpenSettings = makeHeaderAction("⚙设置", "#5EEAD4");
        btnOpenSettings.setOnClickListener(v -> {
            Intent i = new Intent(mAppContext, SettingActivity.class);
            BigBangMonitorService.launchActivitySafe(i);
            mMainHandler.postDelayed(this::dismissInternal, 140);
        });
        header.addView(btnOpenSettings);

        TextView btnClose = makeHeaderAction("✕", "#FCA5A5");
        btnClose.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        btnClose.setOnClickListener(v -> dismissDeferred());
        header.addView(btnClose);
        pane.addView(header);

        // Search box
        LinearLayout searchWrap = new LinearLayout(mUiContext);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        searchWrap.setPadding(dp(10), dp(4), dp(8), dp(4));
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setColor(Color.parseColor("#26FFFFFF"));
        searchBg.setCornerRadius(dp(12));
        searchBg.setStroke(dp(1), Color.parseColor("#33FFFFFF"));
        searchWrap.setBackground(searchBg);

        mEtSearch = new EditText(mUiContext);
        mEtSearch.setBackground(null);
        mEtSearch.setHint("🔍 搜索历史文字、图片、文件名（空格多词）…");
        mEtSearch.setHintTextColor(Color.parseColor("#94A3B8"));
        mEtSearch.setTextColor(Color.WHITE);
        mEtSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mEtSearch.setSingleLine(true);
        mEtSearch.setPadding(dp(2), dp(6), dp(6), dp(6));
        searchWrap.addView(mEtSearch, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnClearSearch = new TextView(mUiContext);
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
        pane.addView(searchWrap, searchLp);

        // Category pills
        HorizontalScrollView catScroll = new HorizontalScrollView(mUiContext);
        catScroll.setHorizontalScrollBarEnabled(false);
        mCatRow = new LinearLayout(mUiContext);
        mCatRow.setOrientation(LinearLayout.HORIZONTAL);
        catScroll.addView(mCatRow);
        LinearLayout.LayoutParams catLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        catLp.topMargin = dp(8);
        pane.addView(catScroll, catLp);
        rebuildCategoryPills();

        // Scrollable cards
        ScrollView scrollView = new ScrollView(mUiContext);
        mListContainer = new LinearLayout(mUiContext);
        mListContainer.setOrientation(LinearLayout.VERTICAL);
        mListContainer.setPadding(0, dp(4), 0, dp(6));
        scrollView.addView(mListContainer);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (screenH * 0.46f));
        listLp.topMargin = dp(8);
        pane.addView(scrollView, listLp);

        TextView tip = new TextView(mUiContext);
        tip.setText("轻点卡片直接粘贴进输入框 · 点「分词粘贴」原位秒选词语回填");
        tip.setTextColor(Color.parseColor("#94A3B8"));
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = dp(4);
        pane.addView(tip, tipLp);
        return pane;
    }

    // ==================== Pane 2: In-Place Jieba 350k BigBang Paste-Back ====================

    private LinearLayout buildInlineBigBangPane(int screenH) {
        LinearLayout pane = new LinearLayout(mUiContext);
        pane.setOrientation(LinearLayout.VERTICAL);

        // Header
        LinearLayout header = new LinearLayout(mUiContext);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView btnBack = makeHeaderAction("← 返回", "#5EEAD4");
        btnBack.setOnClickListener(v -> showHistoryPane());
        header.addView(btnBack);

        TextView title = new TextView(mUiContext);
        title.setText("✨ 极速分词回填");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        title.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(4);
        header.addView(title, tLp);

        mBtnBangMode = makePillToggle("智能分词", "#3949AB");
        mBtnBangMode.setOnClickListener(v -> {
            mBangFineCharMode = !mBangFineCharMode;
            mBtnBangMode.setText(mBangFineCharMode ? "单字拆分" : "智能分词");
            runInlineSegmentation(mBangSourceText);
        });
        header.addView(mBtnBangMode);

        TextView btnClose = makeHeaderAction("✕", "#FCA5A5");
        btnClose.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        btnClose.setOnClickListener(v -> dismissDeferred());
        header.addView(btnClose);
        pane.addView(header);

        // Live selected text preview bar
        mTvBangPreview = new TextView(mUiContext);
        mTvBangPreview.setTextColor(Color.parseColor("#E2E8F0"));
        mTvBangPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        mTvBangPreview.setMaxLines(2);
        mTvBangPreview.setEllipsize(TextUtils.TruncateAt.END);
        mTvBangPreview.setPadding(dp(10), dp(7), dp(10), dp(7));
        GradientDrawable preBg = new GradientDrawable();
        preBg.setColor(Color.parseColor("#2400BFA5"));
        preBg.setCornerRadius(dp(10));
        preBg.setStroke(dp(1), Color.parseColor("#5500BFA5"));
        mTvBangPreview.setBackground(preBg);
        LinearLayout.LayoutParams preLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        preLp.topMargin = dp(8);
        pane.addView(mTvBangPreview, preLp);

        // Utility toolbar row (Drag-select lock / Select All / Invert / Clear / Punct)
        LinearLayout utilRow = new LinearLayout(mUiContext);
        utilRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        uLp.topMargin = dp(7);

        mBtnDragLock = makeSmallBtn("连续滑选:开", "#0D9488", v -> {
            mBangDragSelectMode = !mBangDragSelectMode;
            updateDragLockStyle();
        });
        utilRow.addView(mBtnDragLock);
        utilRow.addView(makeSmallBtn("全选", "#334155", v -> setAllBangSelection(true)));
        utilRow.addView(makeSmallBtn("反选", "#334155", v -> invertBangSelection()));
        utilRow.addView(makeSmallBtn("清空", "#334155", v -> setAllBangSelection(false)));
        mBtnPunctToggle = makeSmallBtn("标点:显", "#334155", v -> {
            mBangHidePunct = !mBangHidePunct;
            mBtnPunctToggle.setText(mBangHidePunct ? "标点:隐" : "标点:显");
            rebuildWordChips();
        });
        utilRow.addView(mBtnPunctToggle);
        mBtnSpaceToggle = makeSmallBtn("空格:留", "#0D9488", v -> {
            mBangKeepSpace = !mBangKeepSpace;
            SPHelper.save(ConstantUtil.REMAIN_SPACE, mBangKeepSpace);
            updateSpaceToggleStyle();
            updateBangPreview();
        });
        utilRow.addView(mBtnSpaceToggle);
        pane.addView(utilRow, uLp);

        // Scrollable word chip flow area
        FrameLayout flowWrap = new FrameLayout(mUiContext);
        mBangScrollView = new ScrollView(mUiContext);
        mWordFlow = new InlineWordFlowLayout(mUiContext);
        mWordFlow.setPadding(dp(2), dp(6), dp(2), dp(10));
        mBangScrollView.addView(mWordFlow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        flowWrap.addView(mBangScrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mTvBangLoading = new TextView(mUiContext);
        mTvBangLoading.setTextColor(Color.parseColor("#93C5FD"));
        mTvBangLoading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mTvBangLoading.setGravity(Gravity.CENTER);
        mTvBangLoading.setVisibility(View.GONE);
        flowWrap.addView(mTvBangLoading, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams flowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (screenH * 0.39f));
        flowLp.topMargin = dp(8);
        pane.addView(flowWrap, flowLp);

        // Bottom commit bar: Copy Only vs Paste Into Input Box!
        LinearLayout bottomBar = new LinearLayout(mUiContext);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = dp(8);

        TextView btnCopyOnly = new TextView(mUiContext);
        btnCopyOnly.setText("仅复制");
        btnCopyOnly.setTextColor(Color.WHITE);
        btnCopyOnly.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        btnCopyOnly.getPaint().setFakeBoldText(true);
        btnCopyOnly.setGravity(Gravity.CENTER);
        btnCopyOnly.setPadding(dp(8), dp(10), dp(8), dp(10));
        GradientDrawable copyBg = new GradientDrawable();
        copyBg.setColor(Color.parseColor("#3949AB"));
        copyBg.setCornerRadius(dp(11));
        btnCopyOnly.setBackground(copyBg);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = dp(8);
        btnCopyOnly.setOnClickListener(v -> commitInlineBigBang(false));
        bottomBar.addView(btnCopyOnly, cLp);

        TextView btnPasteBack = new TextView(mUiContext);
        btnPasteBack.setText("✨ 粘贴到输入框");
        btnPasteBack.setTextColor(Color.WHITE);
        btnPasteBack.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btnPasteBack.getPaint().setFakeBoldText(true);
        btnPasteBack.setGravity(Gravity.CENTER);
        btnPasteBack.setPadding(dp(8), dp(10), dp(8), dp(10));
        GradientDrawable pasteBg = new GradientDrawable();
        pasteBg.setColor(Color.parseColor("#00BFA5"));
        pasteBg.setCornerRadius(dp(11));
        btnPasteBack.setBackground(pasteBg);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.8f);
        btnPasteBack.setOnClickListener(v -> commitInlineBigBang(true));
        bottomBar.addView(btnPasteBack, pLp);

        pane.addView(bottomBar, bLp);
        return pane;
    }

    private void showHistoryPane() {
        if (mBangPane != null) mBangPane.setVisibility(View.GONE);
        if (mHistoryPane != null) mHistoryPane.setVisibility(View.VISIBLE);
    }

    private void openInlineBigBang(String text) {
        if (TextUtils.isEmpty(text)) return;
        hideSearchKeyboard();
        mBangSourceText = text;
        mBangFineCharMode = false;
        mBangHidePunct = false;
        mBangKeepSpace = SPHelper.getBoolean(ConstantUtil.REMAIN_SPACE, true);
        mBangDragSelectMode = true;
        if (mBtnBangMode != null) mBtnBangMode.setText("智能分词");
        if (mBtnPunctToggle != null) mBtnPunctToggle.setText("标点:显");
        updateSpaceToggleStyle();
        updateDragLockStyle();

        if (mHistoryPane != null) mHistoryPane.setVisibility(View.GONE);
        if (mBangPane != null) mBangPane.setVisibility(View.VISIBLE);
        runInlineSegmentation(text);
    }

    private void runInlineSegmentation(final String text) {
        if (mWordFlow == null || mTvBangLoading == null) return;
        mWordFlow.removeAllViews();
        mBangTokens.clear();
        mBangLeadingSpaces.clear();
        mBangSelected.clear();
        mTvBangLoading.setText("正在离线 Jieba 分词…");
        mTvBangLoading.setVisibility(View.VISIBLE);
        updateBangPreview();

        if (mBangFineCharMode) {
            mBgExecutor.execute(() -> {
                List<String> tokens = LocalWordSegmenter.segmentFine(text);
                mMainHandler.post(() -> applyInlineTokens(text, tokens));
            });
        } else {
            LocalWordSegmenter.segmentSmartAsync(text, tokens -> applyInlineTokens(text, tokens));
        }
    }

    private void applyInlineTokens(String expectedSource, List<String> tokens) {
        if (!mShowing || !TextUtils.equals(expectedSource, mBangSourceText)) return;
        mTvBangLoading.setVisibility(View.GONE);
        mBangTokens.clear();
        mBangLeadingSpaces.clear();
        mBangSelected.clear();
        if (tokens != null) {
            StringBuilder pendingSpace = new StringBuilder();
            for (String t : tokens) {
                if (t == null || "\n".equals(t) || "\r".equals(t)) {
                    pendingSpace.setLength(0);
                    continue;
                }
                if (LocalWordSegmenter.isHorizontalWhitespace(t)) {
                    pendingSpace.append(t);
                    continue;
                }
                mBangTokens.add(t);
                mBangLeadingSpaces.add(pendingSpace.toString());
                mBangSelected.add(Boolean.FALSE);
                pendingSpace.setLength(0);
            }
        }
        rebuildWordChips();
    }

    private void rebuildWordChips() {
        if (mWordFlow == null) return;
        mWordFlow.removeAllViews();
        for (int i = 0; i < mBangTokens.size(); i++) {
            String tok = mBangTokens.get(i);
            if (mBangHidePunct && PURE_PUNCT.matcher(tok).matches()) {
                continue;
            }
            TextView chip = new TextView(mUiContext);
            chip.setText(tok);
            chip.setTag(i);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            chip.setPadding(dp(9), dp(6), dp(9), dp(6));
            applyChipVisual(chip, Boolean.TRUE.equals(mBangSelected.get(i)));
            mWordFlow.addView(chip);
        }
        updateBangPreview();
    }

    private void applyChipVisual(TextView chip, boolean selected) {
        chip.setTextColor(selected ? Color.WHITE : Color.parseColor("#E2E8F0"));
        chip.getPaint().setFakeBoldText(selected);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(selected ? Color.parseColor("#00BFA5") : Color.parseColor("#2E3B52"));
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), selected ? Color.parseColor("#99F6E4") : Color.parseColor("#475569"));
        chip.setBackground(bg);
    }

    private void setAllBangSelection(boolean select) {
        for (int i = 0; i < mBangSelected.size(); i++) {
            mBangSelected.set(i, select);
        }
        syncChipVisuals();
    }

    private void invertBangSelection() {
        for (int i = 0; i < mBangSelected.size(); i++) {
            mBangSelected.set(i, !Boolean.TRUE.equals(mBangSelected.get(i)));
        }
        syncChipVisuals();
    }

    private void syncChipVisuals() {
        if (mWordFlow == null) return;
        for (int i = 0; i < mWordFlow.getChildCount(); i++) {
            View child = mWordFlow.getChildAt(i);
            if (child instanceof TextView && child.getTag() instanceof Integer) {
                int idx = (Integer) child.getTag();
                if (idx >= 0 && idx < mBangSelected.size()) {
                    applyChipVisual((TextView) child, Boolean.TRUE.equals(mBangSelected.get(idx)));
                }
            }
        }
        updateBangPreview();
    }

    private String getBangSelectedText() {
        StringBuilder sb = new StringBuilder();
        int prevSelectedIdx = -1;
        for (int i = 0; i < mBangTokens.size() && i < mBangSelected.size(); i++) {
            if (Boolean.TRUE.equals(mBangSelected.get(i))) {
                String tok = mBangTokens.get(i);
                if (mBangHidePunct && PURE_PUNCT.matcher(tok).matches()) continue;
                if (prevSelectedIdx >= 0 && mBangKeepSpace) {
                    boolean hadSpace = false;
                    StringBuilder exactSpace = new StringBuilder();
                    boolean contiguous = (i == prevSelectedIdx + 1);
                    for (int k = prevSelectedIdx + 1; k <= i; k++) {
                        if (k < mBangLeadingSpaces.size() && !mBangLeadingSpaces.get(k).isEmpty()) {
                            hadSpace = true;
                            exactSpace.append(mBangLeadingSpaces.get(k));
                        }
                    }
                    if (hadSpace) {
                        sb.append(contiguous ? exactSpace.toString() : " ");
                    }
                }
                sb.append(tok);
                prevSelectedIdx = i;
            }
        }
        return sb.toString();
    }

    private void updateSpaceToggleStyle() {
        if (mBtnSpaceToggle == null) return;
        mBtnSpaceToggle.setText(mBangKeepSpace ? "空格:留" : "空格:去");
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(mBangKeepSpace ? "#0D9488" : "#475569"));
        d.setCornerRadius(dp(8));
        mBtnSpaceToggle.setBackground(d);
    }

    private void updateBangPreview() {
        if (mTvBangPreview == null) return;
        String sel = getBangSelectedText();
        if (TextUtils.isEmpty(sel)) {
            mTvBangPreview.setText("轻点或滑动手指连续选词（未选时点按钮将粘贴全文）");
        } else {
            mTvBangPreview.setText("已选 " + sel.length() + " 字：" + sel);
        }
    }

    private void updateDragLockStyle() {
        if (mBtnDragLock == null) return;
        mBtnDragLock.setText(mBangDragSelectMode ? "连续滑选:开" : "滚动模式");
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(mBangDragSelectMode ? "#0D9488" : "#475569"));
        d.setCornerRadius(dp(8));
        mBtnDragLock.setBackground(d);
    }

    private void commitInlineBigBang(boolean pasteIntoInput) {
        String chosen = getBangSelectedText();
        if (TextUtils.isEmpty(chosen)) {
            chosen = mBangSourceText;
        }
        if (TextUtils.isEmpty(chosen)) {
            dismissDeferred();
            return;
        }
        // Save the segmented selection to History & arm Anti-Hijack Shield
        TextVaultManager vault = TextVaultManager.getInstance(mAppContext);
        vault.addEntry(mSourcePackage, "分词复制", chosen, "分词复制");
        vault.armClipboardGuard(chosen, mSourcePackage);

        if (pasteIntoInput) {
            triggerPasteText(chosen);
        } else {
            try {
                ClipboardManager cm = (ClipboardManager) mAppContext.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("WanNengFenCi", chosen));
                }
            } catch (Throwable ignored) {
            }
            ToastUtil.show("已复制并存入历史（" + chosen.length() + " 字）");
            dismissDeferred();
        }
    }

    /**
     * Multi-line wrapping flow layout with smooth tap + contiguous cross-line drag range selection!
     */
    private class InlineWordFlowLayout extends ViewGroup {
        private final int hGap = dp(6);
        private final int vGap = dp(7);
        private int dragStartChild = -1;
        private int dragLastChild = -1;
        private boolean dragTargetVal = true;
        private boolean[] preDragState;
        private boolean movedDuringDrag = false;
        private float downX, downY;

        InlineWordFlowLayout(Context ctx) {
            super(ctx);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int maxW = MeasureSpec.getSize(widthMeasureSpec);
            int padL = getPaddingLeft(), padR = getPaddingRight();
            int padT = getPaddingTop(), padB = getPaddingBottom();
            int availW = Math.max(100, maxW - padL - padR);
            int curX = 0, curY = 0, rowH = 0;

            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                child.measure(
                        MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (curX > 0 && curX + cw > availW) {
                    curX = 0;
                    curY += rowH + vGap;
                    rowH = 0;
                }
                curX += cw + hGap;
                if (ch > rowH) rowH = ch;
            }
            int totalH = padT + padB + curY + rowH;
            setMeasuredDimension(maxW, Math.max(dp(48), totalH));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int padL = getPaddingLeft(), padR = getPaddingRight();
            int availW = Math.max(100, (r - l) - padL - padR);
            int curX = padL, curY = getPaddingTop(), rowH = 0;

            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (curX > padL && (curX - padL) + cw > availW) {
                    curX = padL;
                    curY += rowH + vGap;
                    rowH = 0;
                }
                child.layout(curX, curY, curX + cw, curY + ch);
                curX += cw + hGap;
                if (ch > rowH) rowH = ch;
            }
        }

        private int findChildIndexAt(float x, float y) {
            int pad = dp(4);
            Rect rect = new Rect();
            int closest = -1;
            int bestDist = Integer.MAX_VALUE;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                rect.set(c.getLeft() - pad, c.getTop() - pad, c.getRight() + pad, c.getBottom() + pad);
                if (rect.contains((int) x, (int) y)) {
                    return i;
                }
                // Snap to nearest word on same row while dragging across whitespace
                if (y >= c.getTop() - vGap && y <= c.getBottom() + vGap) {
                    int dx = (int) Math.abs(x - (c.getLeft() + c.getRight()) * 0.5f);
                    if (dx < bestDist) {
                        bestDist = dx;
                        closest = i;
                    }
                }
            }
            return movedDuringDrag ? closest : -1;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            float x = ev.getX();
            float y = ev.getY();
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = x;
                    downY = y;
                    movedDuringDrag = false;
                    dragStartChild = findChildIndexAt(x, y);
                    dragLastChild = dragStartChild;
                    if (dragStartChild >= 0) {
                        int tokIdx = getTokenIndexOfChild(dragStartChild);
                        dragTargetVal = tokIdx >= 0 && !Boolean.TRUE.equals(mBangSelected.get(tokIdx));
                        preDragState = new boolean[mBangSelected.size()];
                        for (int i = 0; i < mBangSelected.size(); i++) {
                            preDragState[i] = Boolean.TRUE.equals(mBangSelected.get(i));
                        }
                        if (mBangDragSelectMode && getParent() != null) {
                            getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        return true;
                    }
                    return false;

                case MotionEvent.ACTION_MOVE:
                    if (dragStartChild < 0 || !mBangDragSelectMode) return false;
                    if (!movedDuringDrag && (Math.abs(x - downX) > dp(6) || Math.abs(y - downY) > dp(6))) {
                        movedDuringDrag = true;
                    }
                    if (movedDuringDrag) {
                        int cur = findChildIndexAt(x, y);
                        if (cur >= 0 && cur != dragLastChild) {
                            dragLastChild = cur;
                            applyContiguousRange(dragStartChild, cur);
                        }
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                    if (dragStartChild >= 0) {
                        if (!movedDuringDrag) {
                            int tokIdx = getTokenIndexOfChild(dragStartChild);
                            if (tokIdx >= 0 && tokIdx < mBangSelected.size()) {
                                mBangSelected.set(tokIdx, dragTargetVal);
                                syncChipVisuals();
                            }
                        } else if (dragLastChild >= 0) {
                            applyContiguousRange(dragStartChild, dragLastChild);
                        }
                    }
                    resetDrag();
                    return true;

                case MotionEvent.ACTION_CANCEL:
                    resetDrag();
                    return true;
            }
            return super.onTouchEvent(ev);
        }

        private void applyContiguousRange(int a, int b) {
            if (preDragState == null) return;
            for (int i = 0; i < preDragState.length && i < mBangSelected.size(); i++) {
                mBangSelected.set(i, preDragState[i]);
            }
            int lo = Math.min(a, b);
            int hi = Math.max(a, b);
            for (int c = lo; c <= hi && c < getChildCount(); c++) {
                int tokIdx = getTokenIndexOfChild(c);
                if (tokIdx >= 0 && tokIdx < mBangSelected.size()) {
                    mBangSelected.set(tokIdx, dragTargetVal);
                }
            }
            syncChipVisuals();
        }

        private int getTokenIndexOfChild(int childIndex) {
            if (childIndex < 0 || childIndex >= getChildCount()) return -1;
            Object tag = getChildAt(childIndex).getTag();
            return (tag instanceof Integer) ? (Integer) tag : -1;
        }

        private void resetDrag() {
            dragStartChild = -1;
            dragLastChild = -1;
            preDragState = null;
            movedDuringDrag = false;
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(false);
            }
        }
    }

    // ==================== Dismiss & History Card Rendering ====================

    private void hideSearchKeyboard() {
        if (mEtSearch != null && mEtSearch.hasFocus()) {
            try {
                InputMethodManager imm = (InputMethodManager) mAppContext.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(mEtSearch.getWindowToken(), 0);
            } catch (Throwable ignored) {
            }
        }
    }

    private void dismissInternal() {
        hideSearchKeyboard();
        if (mOverlayRoot != null) {
            try {
                WindowManager wm = mAttachedWm != null ? mAttachedWm : mWindowManager;
                wm.removeViewImmediate(mOverlayRoot);
            } catch (Throwable ignored) {
                try {
                    WindowManager wm = mAttachedWm != null ? mAttachedWm : mWindowManager;
                    wm.removeView(mOverlayRoot);
                } catch (Throwable ignored2) {
                }
            }
            mOverlayRoot = null;
            mAttachedWm = null;
        }
        mHistoryPane = null;
        mBangPane = null;
        mShowing = false;
    }

    private boolean hasAnyActiveFilter() {
        return mFilterFavorite || mFilterPinned || mFilterLink
                || !TextVaultManager.CAT_ALL.equals(mFilterContentType);
    }

    private void rebuildCategoryPills() {
        if (mCatRow == null) return;
        mCatRow.removeAllViews();

        addOverlayFilterChip("全部", !hasAnyActiveFilter(), "#00BFA5", v -> {
            mFilterFavorite = false;
            mFilterPinned = false;
            mFilterLink = false;
            mFilterContentType = TextVaultManager.CAT_ALL;
            rebuildCategoryPills();
            refreshList();
        });
        addOverlayFilterChip("⭐ 收藏", mFilterFavorite, "#D81B60", v -> {
            mFilterFavorite = !mFilterFavorite;
            rebuildCategoryPills();
            refreshList();
        });
        addOverlayFilterChip("📌 置顶", mFilterPinned, "#D97706", v -> {
            mFilterPinned = !mFilterPinned;
            rebuildCategoryPills();
            refreshList();
        });
        String[][] types = new String[][]{
                {TextVaultManager.CAT_TEXT, "文字"},
                {TextVaultManager.CAT_IMAGE, "🖼️ 图片"},
                {TextVaultManager.CAT_FILE, "📎 文件"}
        };
        for (String[] pair : types) {
            final String key = pair[0];
            boolean active = key.equals(mFilterContentType);
            addOverlayFilterChip(pair[1], active, "#00BFA5", v -> {
                mFilterContentType = active ? TextVaultManager.CAT_ALL : key;
                rebuildCategoryPills();
                refreshList();
            });
        }
        addOverlayFilterChip("🔗 链接", mFilterLink, "#0284C7", v -> {
            mFilterLink = !mFilterLink;
            rebuildCategoryPills();
            refreshList();
        });
    }

    private void addOverlayFilterChip(String label, boolean active, String activeColorHex, View.OnClickListener listener) {
        TextView chip = new TextView(mUiContext);
        chip.setText(label);
        chip.setTextColor(active ? Color.WHITE : Color.parseColor("#CBD5E1"));
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        chip.getPaint().setFakeBoldText(active);
        chip.setPadding(dp(11), dp(5), dp(11), dp(5));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(active ? Color.parseColor(activeColorHex) : Color.parseColor("#22FFFFFF"));
        bg.setCornerRadius(dp(14));
        chip.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        chip.setOnClickListener(listener);
        mCatRow.addView(chip, lp);
    }

    private void refreshList() {
        if (mListContainer == null) return;
        List<TextVaultManager.VaultEntry> list = TextVaultManager.getInstance(mAppContext)
                .searchEntries(mCurrentQuery, mFilterContentType, mFilterFavorite, mFilterPinned, mFilterLink);
        if (mTvCount != null) {
            mTvCount.setText(list.size() + " 条");
        }
        mListContainer.removeAllViews();
        if (list.isEmpty()) {
            TextView empty = new TextView(mUiContext);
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
        int renderCap = Math.min(list.size(), 80);
        for (int i = 0; i < renderCap; i++) {
            mListContainer.addView(buildItemCard(list.get(i), fmt));
        }
        if (list.size() > renderCap) {
            TextView more = new TextView(mUiContext);
            more.setText("已展示前 " + renderCap + " 条，请输入关键词快速检索其余 " + (list.size() - renderCap) + " 条");
            more.setTextColor(Color.parseColor("#94A3B8"));
            more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            more.setGravity(Gravity.CENTER);
            more.setPadding(dp(8), dp(8), dp(8), dp(8));
            mListContainer.addView(more);
        }
    }

    private View buildItemCard(final TextVaultManager.VaultEntry entry, SimpleDateFormat fmt) {
        LinearLayout card = new LinearLayout(mUiContext);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(10), dp(9), dp(10), dp(9));
        GradientDrawable bg = new GradientDrawable();
        int cardFill = entry.pinned ? Color.parseColor("#2A3949AB")
                : (entry.favorite ? Color.parseColor("#2AD81B60") : Color.parseColor("#18FFFFFF"));
        int cardStroke = entry.pinned ? Color.parseColor("#88F59E0B")
                : (entry.favorite ? Color.parseColor("#88F472B6") : Color.parseColor("#24FFFFFF"));
        bg.setColor(cardFill);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), cardStroke);
        card.setBackground(bg);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(7);
        card.setLayoutParams(cardLp);

        TextView meta = new TextView(mUiContext);
        String prefix = (entry.pinned ? "📌 置顶 · " : "") + (entry.favorite ? "⭐ 已收藏 · " : "");
        String sizeInfo = entry.isText()
                ? ((entry.text == null ? 0 : entry.text.length()) + "字")
                : TextVaultManager.formatFileSize(entry.fileSize);
        meta.setText(prefix + fmt.format(new Date(entry.timestamp)) + " · " + entry.method + " · " + sizeInfo);
        meta.setTextColor(entry.pinned ? Color.parseColor("#FCD34D")
                : (entry.favorite ? Color.parseColor("#F9A8D4") : Color.parseColor("#5EEAD4")));
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        card.addView(meta);

        if (entry.isImage()) {
            LinearLayout mediaRow = new LinearLayout(mUiContext);
            mediaRow.setOrientation(LinearLayout.HORIZONTAL);
            mediaRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mrLp.topMargin = dp(6);

            ImageView thumb = new ImageView(mUiContext);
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

            TextView info = new TextView(mUiContext);
            info.setText("🖼️ " + (TextUtils.isEmpty(entry.fileName) ? "剪贴板图片" : entry.fileName)
                    + "\n" + TextVaultManager.formatFileSize(entry.fileSize));
            info.setTextColor(Color.WHITE);
            info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            mediaRow.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(mediaRow, mrLp);
            card.setOnClickListener(v -> triggerPasteEntry(entry));
        } else if (entry.isFile()) {
            TextView info = new TextView(mUiContext);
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
            TextView body = new TextView(mUiContext);
            body.setText(entry.text);
            body.setTextColor(Color.parseColor("#F1F5F9"));
            body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
            body.setMaxLines(3);
            body.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.topMargin = dp(4);
            card.addView(body, bLp);
            card.setOnClickListener(v -> triggerPasteText(entry.text));
        }

        LinearLayout actions = new LinearLayout(mUiContext);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = dp(7);

        if (entry.isText()) {
            actions.addView(makeSmallBtn("直接粘贴", "#00BFA5", v -> triggerPasteText(entry.text)));
            actions.addView(makeSmallBtn("分词粘贴", "#3949AB", v -> openInlineBigBang(entry.text)));
        } else if (entry.isImage()) {
            actions.addView(makeSmallBtn("粘贴图", "#00BFA5", v -> triggerPasteEntry(entry)));
            actions.addView(makeSmallBtn("OCR分词", "#8E24AA", v -> runImageOcrInline(entry)));
        } else {
            actions.addView(makeSmallBtn("复制文件", "#00BFA5", v -> triggerPasteEntry(entry)));
            actions.addView(makeSmallBtn("分享", "#3949AB", v -> shareMediaFile(entry)));
        }

        actions.addView(makeSmallBtn(entry.favorite ? "已收藏" : "收藏",
                entry.favorite ? "#D81B60" : "#7E57C2", v -> {
                    boolean fav = TextVaultManager.getInstance(mAppContext).toggleFavorite(entry.id);
                    ToastUtil.show(fav ? "⭐ 已收藏（永久存储）" : "已取消收藏");
                    refreshList();
                }));
        actions.addView(makeSmallBtn(entry.pinned ? "取顶" : "置顶", "#D97706", v -> {
            TextVaultManager.getInstance(mAppContext).togglePin(entry.id);
            refreshList();
        }));
        actions.addView(makeSmallBtn("删", "#DC2626", v -> {
            if (entry.favorite) {
                ToastUtil.show("已收藏内容受永久保护，请取消收藏或在历史中心确认删除");
                return;
            }
            TextVaultManager.getInstance(mAppContext).deleteEntry(entry.id);
            refreshList();
        }));

        card.addView(actions, aLp);
        return card;
    }

    private void triggerPasteText(String text) {
        if (TextUtils.isEmpty(text)) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if ((now - mLastPasteTriggerMs) < 500L) return;
        mLastPasteTriggerMs = now;
        // Write to clipboard BEFORE dismissing overlay while our window STILL holds focus (Android 10-17 whitelisted!)
        try {
            TextVaultManager.getInstance(mAppContext).markSelfClipboardWrite(text);
            ClipboardManager cm = (ClipboardManager) mAppContext.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("WanNengFenCi", text));
            }
        } catch (Throwable ignored) {
        }
        final String targetPkg = mSourcePackage;
        final int targetUserId = mSourceUserId;
        dismissDeferred();
        mMainHandler.postDelayed(() -> {
            Intent i = new Intent(ConstantUtil.VAULT_PASTE_TO_INPUT_BROADCAST);
            i.setPackage(mAppContext.getPackageName());
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            i.putExtra(ConstantUtil.EXTRA_PASTE_TEXT, text);
            if (!TextUtils.isEmpty(targetPkg)) {
                i.putExtra(ConstantUtil.EXTRA_VAULT_PKG, targetPkg);
            }
            i.putExtra(ConstantUtil.EXTRA_VAULT_USER_ID, targetUserId);
            mAppContext.sendBroadcast(i);
        }, 40);
    }

    private void triggerPasteEntry(TextVaultManager.VaultEntry entry) {
        if (entry == null) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if ((now - mLastPasteTriggerMs) < 500L) return;
        mLastPasteTriggerMs = now;
        // Sync clipboard while overlay still holds window focus
        try {
            TextVaultManager.getInstance(mAppContext).copyEntryToClipboard(mAppContext, entry);
        } catch (Throwable ignored) {
        }
        final String targetPkg = mSourcePackage;
        final int targetUserId = mSourceUserId;
        dismissDeferred();
        mMainHandler.postDelayed(() -> {
            Intent i = new Intent(ConstantUtil.VAULT_PASTE_TO_INPUT_BROADCAST);
            i.setPackage(mAppContext.getPackageName());
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            i.putExtra(ConstantUtil.EXTRA_PASTE_ENTRY_ID, entry.id);
            if (!TextUtils.isEmpty(targetPkg)) {
                i.putExtra(ConstantUtil.EXTRA_VAULT_PKG, targetPkg);
            }
            i.putExtra(ConstantUtil.EXTRA_VAULT_USER_ID, targetUserId);
            mAppContext.sendBroadcast(i);
        }, 40);
    }

    private void runImageOcrInline(TextVaultManager.VaultEntry entry) {
        if (TextUtils.isEmpty(entry.mediaPath) || !new File(entry.mediaPath).exists()) {
            ToastUtil.show("本地图片文件不存在");
            return;
        }
        hideSearchKeyboard();
        if (mHistoryPane != null) mHistoryPane.setVisibility(View.GONE);
        if (mBangPane != null) mBangPane.setVisibility(View.VISIBLE);
        if (mWordFlow != null) mWordFlow.removeAllViews();
        if (mTvBangLoading != null) {
            mTvBangLoading.setText("🔍 PP-OCRv6_medium 正在离线识别图片文字…");
            mTvBangLoading.setVisibility(View.VISIBLE);
        }
        if (mTvBangPreview != null) {
            mTvBangPreview.setText("识别完成后可直接点选或滑选词语，一键粘贴进输入框");
        }
        OfflineOcrEngine.recognizeFile(entry.mediaPath, new OfflineOcrEngine.Callback() {
            @Override
            public void onSuccess(String recognizedText) {
                TextVaultManager.getInstance(mAppContext).addEntry(
                        mSourcePackage, "图片OCR提取", recognizedText, "离线OCR");
                mMainHandler.post(() -> {
                    if (mShowing) {
                        openInlineBigBang(recognizedText);
                    }
                });
            }

            @Override
            public void onError(Throwable throwable) {
                mMainHandler.post(() -> {
                    ToastUtil.show("图片识图失败: " + throwable.getMessage());
                    if (mShowing) showHistoryPane();
                });
            }
        });
    }

    private void shareMediaFile(TextVaultManager.VaultEntry entry) {
        if (TextUtils.isEmpty(entry.mediaPath) || !new File(entry.mediaPath).exists()) {
            ToastUtil.show("本地文件不存在");
            return;
        }
        final File srcFile = new File(entry.mediaPath);
        final String mime = entry.mimeType;
        mBgExecutor.execute(() -> {
            final Uri mediaUri = AppCacheSniffer.publishToSystemMediaStore(mAppContext, srcFile, mime);
            mMainHandler.post(() -> {
                try {
                    AppCacheSniffer.sharePreparedUriCompat(mAppContext, srcFile, mediaUri, mime, "分享文件");
                    mMainHandler.postDelayed(this::dismissInternal, 140);
                } catch (Throwable e) {
                    ToastUtil.show("分享失败: " + e.getMessage());
                }
            });
        });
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
        TextView tv = new TextView(mUiContext);
        tv.setText(label);
        tv.setTextColor(Color.parseColor(colorHex));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setPadding(dp(8), dp(4), dp(6), dp(4));
        return tv;
    }

    private TextView makePillToggle(String label, String colorHex) {
        TextView tv = new TextView(mUiContext);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setPadding(dp(9), dp(4), dp(9), dp(4));
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(colorHex));
        d.setCornerRadius(dp(12));
        tv.setBackground(d);
        return tv;
    }

    private TextView makeSmallBtn(String label, String colorHex, View.OnClickListener listener) {
        TextView tv = new TextView(mUiContext);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        tv.getPaint().setFakeBoldText(true);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(6), dp(6), dp(6), dp(6));
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(colorHex));
        d.setCornerRadius(dp(8));
        tv.setBackground(d);
        boolean compact = label.length() <= 3;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                compact ? ViewGroup.LayoutParams.WRAP_CONTENT : 0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                compact ? 0f : 1f);
        lp.rightMargin = dp(4);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(listener);
        return tv;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, mAppContext.getResources().getDisplayMetrics());
    }
}
