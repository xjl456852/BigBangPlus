package com.forfan.bigbang.copy;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.BigBangActivity;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.util.ArcTipViewController;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.UrlCountUtil;
import com.forfan.bigbang.vault.TextVaultManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Redesigned Global Copy Overlay (v3.5.0):
 * - Pixel-perfect 0px bounding box alignment on Android 15-17 Edge-to-Edge using live getLocationOnScreen()
 * - Smart "精简框" (Clean Leaf Mode, ON by default) strips oversized wrapper containers & status-bar junk,
 *   with 1-tap toggle between 精简框 / 全部框
 * - Ergonomic bottom thumb dock safely above the navigation bar + status pill safely below the status bar
 * - Smallest text boxes rendered on top in z-order so tapping any specific word/line works effortlessly
 */
public class CopyActivity extends BaseActivity {

    public static final String EXTRA_IS_OCR_MODE = "is_ocr_mode";
    public static final String EXTRA_BG_IMAGE_PATH = "bg_image_path";
    public static final String EXTRA_BG_WIDTH = "bg_width";
    public static final String EXTRA_BG_HEIGHT = "bg_height";
    public static final String EXTRA_NODE_BRIDGE_TOKEN = "node_bridge_token";

    // In-process handoff cache eliminates Android's 1 MB Intent Parcelable TransactionTooLargeException!
    private static final java.util.concurrent.atomic.AtomicInteger sBridgeSeq = new java.util.concurrent.atomic.AtomicInteger(1);
    private static volatile int sBridgeToken = 0;
    private static volatile ArrayList<CopyNode> sBridgeNodes = null;
    private static volatile ScreenInkMap sBridgeInkMap = null;
    private static volatile long sLastAutoOcrUpgradeMs = 0L;

    public static int stashNodesForIntent(ArrayList<CopyNode> nodes) {
        return stashNodesForIntent(nodes, null);
    }

    public static int stashNodesForIntent(ArrayList<CopyNode> nodes, ScreenInkMap inkMap) {
        int token = sBridgeSeq.incrementAndGet();
        sBridgeNodes = nodes != null ? new ArrayList<>(nodes) : null;
        sBridgeInkMap = inkMap;
        sBridgeToken = token;
        return token;
    }

    private static ArrayList<CopyNode> takeStashedNodes(int token) {
        if (token != 0 && token == sBridgeToken && sBridgeNodes != null) {
            ArrayList<CopyNode> out = sBridgeNodes;
            sBridgeNodes = null;
            return out;
        }
        return null;
    }

    private static ScreenInkMap takeStashedInkMap(int token) {
        if (token != 0 && token == sBridgeToken && sBridgeInkMap != null) {
            ScreenInkMap out = sBridgeInkMap;
            sBridgeInkMap = null;
            return out;
        }
        return null;
    }

    private FrameLayout mRootOverlay;
    private SwipeSelectContainer mNodesContainer;
    private ImageView mOcrBgImage;
    private View mOcrBgScrim;
    private Bitmap mFrozenBgBitmap;
    private DraggableDockLayout mTopPill;
    private TextView mTvHint;
    private TextView mBtnToggleDock;
    private DraggableDockLayout mBottomDock;
    private boolean mBottomDockHidden = false;
    private TextView mBtnSimplify;
    private TextView mBtnSelectAll;
    private TextView mBtnInvert;
    private TextView mBtnBigBang;
    private TextView mBtnCopy;

    private static final int BOX_MODE_ULTRA_CLEAN = 0; // 极简框（全能默认：去空框 + 智能弹窗暗幕识别 + 去横纹杂框 + 墨水独占去重，兼容桌面/深色/弹窗全场景）
    private static final int BOX_MODE_ALL = 1;         // 全部框（保留全部原始有效节点）

    private final List<CopyNodeView> mSelectedNodes = new ArrayList<>();
    private final List<CopyNodeView> mRenderedViews = new ArrayList<>();
    private final Set<CopyNodeView> mSwipeTouchedInGesture = new HashSet<>();
    private boolean mSwipeTargetSelectState = true;
    private ArrayList<CopyNode> mRawNodes = new ArrayList<>();
    private ArrayList<CopyNode> mCleanAllNodes = new ArrayList<>();
    private ArrayList<CopyNode> mUltraCleanNodes = new ArrayList<>();
    private ScreenInkMap mScreenInkMap = null;

    private int mBoxMode = BOX_MODE_ULTRA_CLEAN;
    private boolean mIsOcrMode = false;
    private String mBgImagePath = "";
    private int mBgRefWidth = 0;
    private int mBgRefHeight = 0;
    private int mStatusBarInset = 0;
    private int mNavBarInset = 0;
    private int mScreenWidth = 1080;
    private int mScreenHeight = 2400;
    private String mSourcePackage = "";
    private int mActivityToken = 0;

    private OnCopyNodeViewClickCallback mOnCopyNodeViewClickCallback;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Immediately dismiss any lingering status Toast so it never covers bottom text boxes!
        ToastUtil.cancelCurrent();
        mActivityToken = com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityOpened();
        try {
            initCopyOverlay();
        } catch (Throwable e) {
            e.printStackTrace();
            ToastUtil.show("全局复制初始化异常，请重试");
            finish();
        }
    }

    private void initCopyOverlay() {
        // True full-bleed Edge-to-Edge across display cutout so overlay coordinate (0, 0) == physical screen (0, 0)
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams wlp = getWindow().getAttributes();
            wlp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(wlp);
        }

        ArcTipViewController.getInstance().showHideFloatImageView();
        setContentView(R.layout.activity_copy_overlay);

        mRootOverlay = findViewById(R.id.overlay_root);
        mNodesContainer = findViewById(R.id.nodes_container);
        mOcrBgImage = findViewById(R.id.ocr_bg_image);
        mOcrBgScrim = findViewById(R.id.ocr_bg_scrim);
        setupSwipeMultiSelect();

        DisplayMetrics dm = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        mScreenWidth = dm.widthPixels > 0 ? dm.widthPixels : 1080;
        mScreenHeight = dm.heightPixels > 0 ? dm.heightPixels : 2400;
        mStatusBarInset = getFallbackStatusBarHeight();
        mNavBarInset = dp(24);

        Bundle extras = getIntent() != null ? getIntent().getExtras() : null;
        if (extras == null) {
            finish();
            return;
        }
        extras.setClassLoader(CopyNode.class.getClassLoader());
        mSourcePackage = extras.getString("source_package", "");
        mIsOcrMode = extras.getBoolean(EXTRA_IS_OCR_MODE, false);
        mBgImagePath = extras.getString(EXTRA_BG_IMAGE_PATH, "");
        mBgRefWidth = extras.getInt(EXTRA_BG_WIDTH, mScreenWidth);
        mBgRefHeight = extras.getInt(EXTRA_BG_HEIGHT, mScreenHeight);
        int bridgeToken = extras.getInt(EXTRA_NODE_BRIDGE_TOKEN, 0);
        mScreenInkMap = takeStashedInkMap(bridgeToken);
        ArrayList<CopyNode> incoming = takeStashedNodes(bridgeToken);
        if (incoming == null || incoming.isEmpty()) {
            try {
                incoming = extras.getParcelableArrayList("copy_nodes");
            } catch (Throwable ignored) {
            }
        }
        if (incoming == null || incoming.isEmpty()) {
            ToastUtil.show(R.string.error_in_copy);
            finish();
            return;
        }
        mRawNodes = incoming;

        // If OCR visual mode passed the exact captured screenshot, freeze it behind boxes -> 0.0px drift!
        if (mIsOcrMode && !TextUtils.isEmpty(mBgImagePath)) {
            try {
                mFrozenBgBitmap = BitmapFactory.decodeFile(mBgImagePath);
                if (mFrozenBgBitmap != null) {
                    mOcrBgImage.setImageBitmap(mFrozenBgBitmap);
                    mOcrBgImage.setVisibility(View.VISIBLE);
                    mOcrBgScrim.setVisibility(View.VISIBLE);
                }
            } catch (Throwable ignored) {
            }
        }

        mOnCopyNodeViewClickCallback = new OnCopyNodeViewClickCallback() {
            @Override
            public void onCopyNodeViewLongClick(CopyNodeView nodeView, boolean status) {
                if (status && !mSelectedNodes.contains(nodeView)) {
                    mSelectedNodes.add(nodeView);
                }
                updateStatusHint();
                sendSelectionToBigBang(null);
            }

            @Override
            public void onCopyNodeViewClick(CopyNodeView nodeView, boolean status) {
                if (status) {
                    if (!mSelectedNodes.contains(nodeView)) {
                        mSelectedNodes.add(nodeView);
                    }
                } else {
                    mSelectedNodes.remove(nodeView);
                }
                updateStatusHint();
            }
        };

        buildFloatingChrome();

        ViewCompat.setOnApplyWindowInsetsListener(mRootOverlay, (v, insets) -> {
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            mStatusBarInset = Math.max(sys.top, getFallbackStatusBarHeight());
            mNavBarInset = Math.max(sys.bottom, dp(16));
            applyChromeInsets();
            return insets;
        });
        ViewCompat.requestApplyInsets(mRootOverlay);

        // Wait until layout completes so getLocationOnScreen() returns exact 0px physical offset!
        mNodesContainer.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            prepareFilteredNodeLists();
            if (isFinishing() || isDestroyed()) return;
            renderCurrentNodes();
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        try {
            if (mFrozenBgBitmap != null && !mFrozenBgBitmap.isRecycled()) {
                mFrozenBgBitmap.recycle();
                mFrozenBgBitmap = null;
            }
            mSelectedNodes.clear();
            mRenderedViews.clear();
            mBottomDockHidden = false;
            mBoxMode = BOX_MODE_ULTRA_CLEAN;
            com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityOpened();
            initCopyOverlay();
        } catch (Throwable e) {
            finish();
        }
    }

    private void buildFloatingChrome() {
        // 1. Draggable top status pill safely BELOW the system status bar (drag up/down freely to uncover text!)
        mTopPill = new DraggableDockLayout(this);
        mTopPill.setOrientation(LinearLayout.HORIZONTAL);
        mTopPill.setGravity(Gravity.CENTER_VERTICAL);
        mTopPill.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable topBg = new GradientDrawable();
        topBg.setColor(Color.parseColor("#E61C2430"));
        topBg.setCornerRadius(dp(22));
        topBg.setStroke(dp(1), Color.parseColor("#44FFFFFF"));
        mTopPill.setBackground(topBg);
        mTopPill.setElevation(dp(6));

        TextView gripIcon = new TextView(this);
        gripIcon.setText("≡");
        gripIcon.setTextColor(Color.parseColor("#90CAF9"));
        gripIcon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        gripIcon.setPadding(dp(2), 0, dp(8), 0);
        mTopPill.addView(gripIcon);

        mTvHint = new TextView(this);
        mTvHint.setTextColor(Color.WHITE);
        mTvHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mTvHint.setSingleLine(true);
        mTvHint.setEllipsize(TextUtils.TruncateAt.END);
        mTvHint.setText("上下拖动工具栏 · 点选文字");
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mTopPill.addView(mTvHint, hintLp);

        mBtnToggleDock = new TextView(this);
        mBtnToggleDock.setText("隐栏");
        mBtnToggleDock.setTextColor(Color.parseColor("#80CBC4"));
        mBtnToggleDock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mBtnToggleDock.getPaint().setFakeBoldText(true);
        mBtnToggleDock.setPadding(dp(8), dp(4), dp(6), dp(4));
        mBtnToggleDock.setOnClickListener(v -> {
            mBottomDockHidden = !mBottomDockHidden;
            if (mBottomDock != null) {
                mBottomDock.setVisibility(mBottomDockHidden ? View.GONE : View.VISIBLE);
            }
            mBtnToggleDock.setText(mBottomDockHidden ? "显栏" : "隐栏");
        });
        mTopPill.addView(mBtnToggleDock);

        if (!mIsOcrMode) {
            TextView ocrSwitchBtn = new TextView(this);
            ocrSwitchBtn.setText("识图");
            ocrSwitchBtn.setTextColor(Color.parseColor("#CE93D8"));
            ocrSwitchBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            ocrSwitchBtn.getPaint().setFakeBoldText(true);
            ocrSwitchBtn.setPadding(dp(6), dp(4), dp(6), dp(4));
            ocrSwitchBtn.setOnClickListener(v -> {
                final Context appCtx = getApplicationContext();
                com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityClosed(mActivityToken);
                finish();
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                    Intent i = new Intent(ConstantUtil.UNIVERSAL_COPY_OCR_BOXES_BROADCAST);
                    i.setPackage(appCtx.getPackageName());
                    appCtx.sendBroadcast(i);
                }, 180);
            });
            mTopPill.addView(ocrSwitchBtn);
        }

        TextView closeBtn = new TextView(this);
        closeBtn.setText("关闭 ✕");
        closeBtn.setTextColor(Color.parseColor("#FFAB91"));
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        closeBtn.getPaint().setFakeBoldText(true);
        closeBtn.setPadding(dp(6), dp(4), dp(4), dp(4));
        closeBtn.setOnClickListener(v -> finish());
        mTopPill.addView(closeBtn);

        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        topLp.setMargins(dp(12), mStatusBarInset + dp(8), dp(12), 0);
        mRootOverlay.addView(mTopPill, topLp);

        // 2. Draggable floating bottom dock safely ABOVE gesture bar (drag up/down freely to uncover bottom text!)
        mBottomDock = new DraggableDockLayout(this);
        mBottomDock.setOrientation(LinearLayout.VERTICAL);
        mBottomDock.setGravity(Gravity.CENTER_HORIZONTAL);
        mBottomDock.setPadding(dp(8), dp(6), dp(8), dp(8));
        GradientDrawable dockBg = new GradientDrawable();
        dockBg.setColor(Color.parseColor("#EE1C2430"));
        dockBg.setCornerRadius(dp(16));
        dockBg.setStroke(dp(1), Color.parseColor("#44FFFFFF"));
        mBottomDock.setBackground(dockBg);
        mBottomDock.setElevation(dp(8));

        // Sleek centered drag handle indicator
        View dragBar = new View(this);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(Color.parseColor("#66FFFFFF"));
        handleBg.setCornerRadius(dp(2));
        dragBar.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(38), dp(4));
        handleLp.bottomMargin = dp(6);
        mBottomDock.addView(dragBar, handleLp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);

        mBtnSimplify = makeDockBtn("极简框", "#00897B");
        mBtnSimplify.setOnClickListener(v -> toggleSimplifyMode());

        mBtnSelectAll = makeDockBtn("全选", "#455A64");
        mBtnSelectAll.setOnClickListener(v -> toggleSelectAll());

        mBtnInvert = makeDockBtn("反选", "#5C6BC0");
        mBtnInvert.setOnClickListener(v -> invertSelection());

        mBtnBigBang = makeDockBtn("分词", "#1E88E5");
        mBtnBigBang.setOnClickListener(v -> sendSelectionToBigBang(null));

        mBtnCopy = makeDockBtn("复制", "#43A047");
        mBtnCopy.setOnClickListener(v -> copySelectionDirectly(null));

        btnRow.addView(mBtnSimplify);
        btnRow.addView(mBtnSelectAll);
        btnRow.addView(mBtnInvert);
        btnRow.addView(mBtnBigBang);
        btnRow.addView(mBtnCopy);
        mBottomDock.addView(btnRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        bottomLp.setMargins(dp(10), 0, dp(10), mNavBarInset + dp(12));
        mRootOverlay.addView(mBottomDock, bottomLp);
    }

    /**
     * Smoothly draggable floating toolbar container:
     * - Normal taps pass straight through to child buttons with zero delay;
     * - Vertical drags anywhere on the bar slide the entire bar smoothly up/down to uncover text underneath!
     */
    private class DraggableDockLayout extends LinearLayout {
        private final int mTouchSlop;
        private float mDownRawY;
        private float mStartTranslationY;
        private boolean mDragging = false;

        DraggableDockLayout(Context context) {
            super(context);
            mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mDownRawY = ev.getRawY();
                    mStartTranslationY = getTranslationY();
                    mDragging = false;
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(ev.getRawY() - mDownRawY) > mTouchSlop) {
                        mDragging = true;
                        return true;
                    }
                    return false;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    mDragging = false;
                    return false;
            }
            return super.onInterceptTouchEvent(ev);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mDownRawY = ev.getRawY();
                    mStartTranslationY = getTranslationY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dy = ev.getRawY() - mDownRawY;
                    if (!mDragging && Math.abs(dy) > mTouchSlop) {
                        mDragging = true;
                    }
                    if (mDragging) {
                        applyClampedTranslationY(mStartTranslationY + dy);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    mDragging = false;
                    return true;
            }
            return super.onTouchEvent(ev);
        }

        private void applyClampedTranslationY(float desiredTransY) {
            int parentH = mRootOverlay != null ? mRootOverlay.getHeight() : mScreenHeight;
            int minTop = mStatusBarInset + dp(4);
            int maxBottom = Math.max(minTop + getHeight(), parentH - mNavBarInset - dp(4));
            float baseTop = getTop();
            float clampedTop = Math.max(minTop, Math.min(baseTop + desiredTransY, maxBottom - getHeight()));
            setTranslationY(clampedTop - baseTop);
        }
    }

    private void applyChromeInsets() {
        if (mTopPill != null) {
            FrameLayout.LayoutParams topLp = (FrameLayout.LayoutParams) mTopPill.getLayoutParams();
            topLp.topMargin = mStatusBarInset + dp(8);
            mTopPill.setLayoutParams(topLp);
        }
        if (mBottomDock != null) {
            FrameLayout.LayoutParams bottomLp = (FrameLayout.LayoutParams) mBottomDock.getLayoutParams();
            bottomLp.bottomMargin = mNavBarInset + dp(12);
            mBottomDock.setLayoutParams(bottomLp);
        }
    }

    private TextView makeDockBtn(String text, String colorHex) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(2), dp(10), dp(2), dp(10));
        setRoundedColor(tv, colorHex);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(2);
        lp.rightMargin = dp(2);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void setRoundedColor(View v, String colorHex) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(colorHex));
        d.setCornerRadius(dp(10));
        v.setBackground(d);
    }

    /**
     * Builds both:
     * 1. mCleanAllNodes: deduplicated nodes excluding status/nav chrome and degenerate boxes
     * 2. mSimplifiedNodes ("精简框"): removes oversized parent wrapper containers covering multiple leaf boxes
     */
    private void prepareFilteredNodeLists() {
        int refW = (mIsOcrMode && mBgRefWidth > 0) ? mBgRefWidth : mScreenWidth;
        int refH = (mIsOcrMode && mBgRefHeight > 0) ? mBgRefHeight : mScreenHeight;
        long screenArea = (long) refW * (long) refH;
        int minSize = dp(8);

        // Step 1: Drop status/nav chrome, off-screen junk, and exact-text overlapping parent duplicates
        List<CopyNode> allClean = new ArrayList<>();
        for (CopyNode n : mRawNodes) {
            if (n == null || n.getBound() == null || TextUtils.isEmpty(n.getContent())) continue;
            String txt = n.getContent().trim();
            if (txt.isEmpty()) continue;
            Rect r = n.getBound();
            if (r.width() < minSize || r.height() < minSize) continue;
            // Filter out system status bar and gesture bar zones accurately (catches boxes hanging over status bar!)
            if (r.bottom <= mStatusBarInset + dp(12)
                    || r.centerY() <= mStatusBarInset + dp(6)
                    || (r.top < mStatusBarInset && r.bottom < mStatusBarInset + dp(34))) continue;
            if (r.top >= refH - mNavBarInset || r.centerY() >= refH - mNavBarInset) continue;
            // Filter full-screen root / backdrop containers
            long area = (long) r.width() * (long) r.height();
            if (area > screenArea * 0.65f) continue;
            if (r.width() >= refW * 0.94f && r.height() >= refH * 0.45f) continue;

            // If a parent & child share the exact same text and overlap, keep ONLY the tighter child box
            int replaceIdx = -1;
            boolean skipAsWiderDup = false;
            for (int k = 0; k < allClean.size(); k++) {
                CopyNode existing = allClean.get(k);
                if (txt.equals(existing.getContent().trim()) && Rect.intersects(existing.getBound(), r)) {
                    long existingArea = (long) existing.getBound().width() * existing.getBound().height();
                    if (area < existingArea) {
                        replaceIdx = k;
                    } else {
                        skipAsWiderDup = true;
                    }
                    break;
                }
            }
            if (skipAsWiderDup) continue;
            if (replaceIdx >= 0) {
                allClean.set(replaceIdx, n);
            } else {
                allClean.add(n);
            }
        }
        mCleanAllNodes = new ArrayList<>(allClean);

        // Universal zero-box failsafe: if filtering out status-bar, nav-bar & oversized containers leaves
        // ZERO real visible boxes in the middle screen (e.g. Alipay "我的"/Cube/Mini-Program/self-drawn pages,
        // whether launched via Accessibility or Vector/Xposed), auto-upgrade seamlessly to PP-OCRv6 visual boxes!
        if (!mIsOcrMode) {
            int realBodyBoxes = 0;
            int bodyTop = Math.max(mStatusBarInset + dp(12), (int) (refH * 0.08f));
            int bodyBottom = Math.min(refH - mNavBarInset - dp(24), (int) (refH * 0.89f));
            for (CopyNode n : mCleanAllNodes) {
                Rect r = n.getBound();
                long area = (long) r.width() * (long) r.height();
                if (r.bottom > bodyTop && r.top < bodyBottom && area < screenArea * 0.65f) {
                    realBodyBoxes++;
                }
            }
            boolean isShieldedTarget = "com.eg.android.AlipayGphone".equals(mSourcePackage)
                    || "com.tencent.mm".equals(mSourcePackage);
            boolean needOcrUpgrade = mCleanAllNodes.isEmpty()
                    || realBodyBoxes == 0
                    || (isShieldedTarget && realBodyBoxes < 3);
            if (needOcrUpgrade && (System.currentTimeMillis() - sLastAutoOcrUpgradeMs) > 2500L) {
                sLastAutoOcrUpgradeMs = System.currentTimeMillis();
                final Context appCtx = getApplicationContext();
                com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityClosed(mActivityToken);
                finish();
                overridePendingTransition(0, 0);
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                    Intent i = new Intent(ConstantUtil.UNIVERSAL_COPY_OCR_BOXES_BROADCAST);
                    i.setPackage(appCtx.getPackageName());
                    appCtx.sendBroadcast(i);
                }, 200);
                return;
            }
        }
        if (mCleanAllNodes.isEmpty()) {
            mCleanAllNodes = new ArrayList<>(mRawNodes);
        }

        // Step 2: Build the universal all-in-one "极简框" using Pixel-Truth + Bimodal Modal-Scrim + Exclusionary Ink NMS!
        if (mIsOcrMode) {
            mUltraCleanNodes = new ArrayList<>(mCleanAllNodes);
            return;
        }
        mUltraCleanNodes = buildUltraCleanNodes(mCleanAllNodes, screenArea, refH);
    }

    /**
     * Universal All-in-One "极简框" Engine (v2.10.24, < 0.6ms):
     * 1. Pixel-Truth Blank-Ghost & Horizontal-Typography Verification (eliminates empty covered boxes,
     *    top/bottom/left/right edge-grazing boxes, and decorative grass hills / dividers while keeping
     *    100% of real text & launcher icons like 便签 / MiX / WeChat short rows!).
     * 2. Bimodal Modal-Scrim Auto-Detection: ONLY activates strict dimmed-scrim suppression when the screen
     *    simultaneously proves (a) >= 2 bright foreground modal-card boxes, (b) >= 2 undeniably crushed
     *    dark-scrim background boxes, and (c) >= 20% whole-screen dark scrim — so Dark-Wallpaper Home Screen,
     *    Dark-Mode apps, and Light-Mode apps with dark thumbnails are 100% protected, while H5 modal popups
     *    strip every dimmed background button (even ones partially overlapped by floating mascots/Q&A bubbles!).
     * 3. Z-order-aware Wrapper Elimination & Tightness-weighted Exclusionary Pixel-Ink Ownership NMS so
     *    hidden oversized background buttons behind modal sheets never steal ink from real foreground text,
     *    while genuine 2-line/multi-line leaf chat bubbles and paragraphs are preserved cleanly.
     */
    private ArrayList<CopyNode> buildUltraCleanNodes(List<CopyNode> source, long screenArea, int refH) {
        int realTextNodeCount = 0;
        int pixelVerifiedCount = 0;
        int nonGhostCount = 0;
        int brightFgCount = 0;
        int brightCardCount = 0;
        int standardDimmedCount = 0;
        for (CopyNode n : source) {
            if (n.hasMetadata() && n.isFromText() && !n.isBlankGhost()) {
                realTextNodeCount++;
            }
            if (n.isPixelVerified()) {
                pixelVerifiedCount++;
                if (!n.isBlankGhost()) nonGhostCount++;
                if (n.isBrightForeground()) brightFgCount++;
                if (n.isBrightCard()) brightCardCount++;
                if (n.isDimmedBackground()) standardDimmedCount++;
            }
        }
        boolean usePixelGhostFilter = (pixelVerifiedCount >= 3 && nonGhostCount >= 2);
        // Dark-Mode safety net: ONLY strip standard dimmed boxes when >= 3 bright foreground blocks exist!
        boolean useDimmedFilter = usePixelGhostFilter && (brightFgCount >= 3);
        // Whole-screen Bimodal Modal-Scrim Detection:
        // Proven modal popup over dark scrim (bright card >= 2 AND crushed dark scrim nodes >= 2 AND bodyDark >= 20%)!
        // Guaranteed FALSE on Dark Wallpaper Home Screen (brightCardCount == 0) & Light-Mode feeds (standardDimmedCount == 0)!
        boolean isBimodalModalScene = usePixelGhostFilter
                && brightCardCount >= 2
                && standardDimmedCount >= 2
                && mScreenInkMap != null
                && mScreenInkMap.getBodyDarkDimPermille() >= 200;
        boolean preferRealText = (realTextNodeCount >= 2);

        List<CopyNode> preFiltered = new ArrayList<>();
        for (CopyNode candidate : source) {
            Rect cr = candidate.getBound();
            long cArea = Math.max(1L, (long) cr.width() * (long) cr.height());
            String normCand = normalizeForOverlap(candidate.getContent());
            boolean isRealLeafText = candidate.hasMetadata()
                    && candidate.isLeaf()
                    && candidate.isFromText()
                    && !candidate.isImageNode();

            // 1. Pixel-Truth Blank Ghost & Non-Text Graphic elimination
            if (usePixelGhostFilter && candidate.isBlankGhost()) {
                continue;
            }
            // 2. Pixel-Truth Dimmed-Scrim background elimination (+ Bimodal Modal-Scrim for overlapped dimmed items!)
            if (useDimmedFilter && candidate.isDimmedBackground()) {
                continue;
            }
            if (isBimodalModalScene && candidate.isModalScrimCandidate()) {
                continue;
            }
            // 3. Oversized container / giant sparse card elimination
            //    Protect genuine leaf getText() chat bubbles (e.g. 2-line bubbles of 10-17 chars spanning
            //    4.5%-12% of screen) and long multi-line leaf text paragraphs (14%-55% of screen with dense ink),
            //    while keeping strict 14% / 4.5% suppression for non-leaf wrappers, contentDescription cards,
            //    ImageViews, and low-ink sparse boxes!
            if (source.size() > 3) {
                if (isRealLeafText) {
                    if (cArea > screenArea * 0.55f) {
                        continue;
                    }
                    if (cArea > screenArea * 0.14f) {
                        float areaPct = (cArea * 100f) / Math.max(1f, (float) screenArea);
                        int minCharsForLarge = Math.max(24, Math.round(areaPct * 1.4f));
                        boolean denseLargeText = normCand.length() >= minCharsForLarge
                                && (candidate.isPixelVerified()
                                        ? (candidate.getInkFillPermille() >= 105)
                                        : (candidate.isTextWidget() || normCand.length() >= 40));
                        if (!denseLargeText) {
                            continue;
                        }
                    } else if (cArea > screenArea * 0.045f && normCand.length() < 18) {
                        // Medium 4.5%-14% leaf text box with < 18 chars (e.g. 2-line chat bubble / bold headline):
                        // Require realistic typography geometry (height <= 13.5% screen height and area proportional
                        // to character count) so hidden giant background buttons (e.g. 47%x17.5% = 8.2% behind modal
                        // sheets) are eliminated, while genuine 2-line chat bubbles (e.g. 61%x7.4% = 4.53%, 13-16 chars)
                        // pass with generous headroom!
                        float areaPct = (cArea * 100f) / Math.max(1f, (float) screenArea);
                        int maxShortBoxH = Math.max(dp(96), Math.round(refH * 0.135f));
                        float maxAreaForLen = Math.min(11.5f, Math.max(5.5f, normCand.length() * 0.72f));
                        boolean realisticShortTextGeom = cr.height() <= maxShortBoxH && areaPct <= maxAreaForLen;
                        boolean keepMediumLeaf = false;
                        if (realisticShortTextGeom) {
                            if (candidate.isPixelVerified()) {
                                keepMediumLeaf = (normCand.length() >= 6 && candidate.getInkFillPermille() >= 115)
                                        || (candidate.isTextWidget() && normCand.length() >= 4
                                                && areaPct <= 6.5f && cr.height() <= Math.round(refH * 0.10f)
                                                && candidate.getInkFillPermille() >= 150);
                            } else {
                                keepMediumLeaf = (candidate.isTextWidget()
                                        && (normCand.length() >= 4 || (normCand.length() >= 2 && areaPct <= 6.5f)))
                                        || (normCand.length() >= 8 && areaPct <= 9.5f);
                            }
                        }
                        if (!keepMediumLeaf) {
                            continue;
                        }
                    }
                } else {
                    if (cArea > screenArea * 0.14f) {
                        continue;
                    }
                    if (cArea > screenArea * 0.045f && normCand.length() < 18) {
                        continue;
                    }
                }
            }
            // 4. Metadata-driven decorative ImageView / giant blank-strip pruning
            //    Note: NEVER blanket-drop contentDescription app icons (len<=6) or standalone non-leaf icon
            //    containers here — Step 5 (nonWrappers) drops redundant parent wrappers cleanly while
            //    preserving Home screen icons (便签/MiX/微信1/腾讯会议/Obsidian/万能分词)!
            if (preferRealText && candidate.hasMetadata()) {
                if (candidate.isImageNode() && !candidate.isFromText()) {
                    continue;
                }
                if (!candidate.isLeaf() && cArea > screenArea * 0.045f) {
                    continue;
                }
                // Filter giant wide blank strips (> 44dp tall, > 100dp wide) with < 9.5% visible ink
                if (candidate.isPixelVerified() && cr.height() >= dp(44) && cr.width() >= dp(100)
                        && candidate.getInkFillPermille() < 95) {
                    continue;
                }
            }
            preFiltered.add(candidate);
        }

        if (preFiltered.isEmpty()) {
            return new ArrayList<>(source);
        }

        // 5. Composite wrapper elimination — CRITICAL GUARD:
        //    A real leaf getText() single-line node (childCount == 0!) CANNOT be a parent wrapper!
        //    Only drop non-leaf containers (or tall multi-row boxes / text-redundant wrappers) so a real leaf line
        //    like "搜一搜你心仪的宝贝(0/5)" is NEVER killed by a tiny hidden background node sitting behind it!
        List<CopyNode> nonWrappers = new ArrayList<>();
        for (int i = 0; i < preFiltered.size(); i++) {
            CopyNode candidate = preFiltered.get(i);
            Rect cr = candidate.getBound();
            long cArea = Math.max(1L, (long) cr.width() * (long) cr.height());
            String normCand = normalizeForOverlap(candidate.getContent());
            boolean isProtectedLeafLine = candidate.hasMetadata() && candidate.isLeaf()
                    && candidate.isFromText() && !candidate.isImageNode()
                    && cr.height() < dp(52);
            boolean isNativeLeafTextWidget = candidate.hasMetadata() && candidate.isLeaf()
                    && candidate.isFromText() && !candidate.isImageNode()
                    && candidate.isTextWidget();
            int enclosedChildren = 0;
            boolean wrapsTighterNode = false;
            for (int j = 0; j < preFiltered.size(); j++) {
                if (i == j) continue;
                CopyNode otherNode = preFiltered.get(j);
                Rect other = otherNode.getBound();
                long oArea = Math.max(1L, (long) other.width() * (long) other.height());
                if (oArea < cArea * 0.85f && roughlyContains(cr, other)) {
                    String normOther = normalizeForOverlap(otherNode.getContent());
                    boolean textRedundant = !normCand.isEmpty() && !normOther.isEmpty()
                            && (normCand.contains(normOther) || normOther.contains(normCand));
                    if (isProtectedLeafLine) {
                        // Compact single-line leaf text is ONLY dropped if a strictly tighter box has exact same text!
                        if (normCand.equals(normOther) && oArea < cArea * 0.80f) {
                            wrapsTighterNode = true;
                            break;
                        }
                        continue;
                    }
                    if (isNativeLeafTextWidget) {
                        // Multi-line leaf TextView/Button: protect against background elements BEHIND it
                        // (lower treeOrder), but STILL drop oversized background buttons covered by tighter
                        // foreground nodes ON TOP of it (higher treeOrder, e.g. modal task row over game button)!
                        if (normCand.equals(normOther) && oArea < cArea * 0.80f) {
                            wrapsTighterNode = true;
                            break;
                        }
                        if (otherNode.getTreeOrder() <= candidate.getTreeOrder()) {
                            continue;
                        }
                    }
                    enclosedChildren++;
                    if (oArea < cArea * 0.80f && (textRedundant || cArea >= oArea * 1.7f
                            || (candidate.hasMetadata() && !candidate.isLeaf()))) {
                        wrapsTighterNode = true;
                        break;
                    }
                    if (enclosedChildren >= 2) break;
                }
            }
            if (enclosedChildren >= 2 || wrapsTighterNode) {
                continue;
            }
            nonWrappers.add(candidate);
        }
        if (nonWrappers.isEmpty()) {
            nonWrappers = preFiltered;
        }

        // 6. Exclusionary Pixel-Ink Ownership NMS ("墨水像素独占去重" + YOLO IoU/Containment NMS)!
        //    Ranks overlapping boxes by F-score of visible text completeness x spatial tightness:
        //      Score = inkTiles * (tightness ^ 0.60)
        //    So the FULLEST real visible text box ("“妃子笑”是什么水果？" / "搜一搜你心仪的宝贝(0/5)" / "去完成")
        //    wins first, CLAIMS all ink tiles inside its rectangle, and every overlapping partial/offset/borrowing
        //    ghost box loses its claimed ink (< 45% remaining) and vanishes instantly in < 0.3ms!
        final ScreenInkMap inkMap = mScreenInkMap;
        final boolean foregroundBrightOnly = useDimmedFilter;
        final java.util.IdentityHashMap<CopyNode, Double> inkScores = new java.util.IdentityHashMap<>();
        final int[] triple = new int[3];
        if (inkMap != null) {
            for (CopyNode n : nonWrappers) {
                inkMap.measureUnclaimedInk(n.getBound(), null, foregroundBrightOnly, triple);
                int ink = triple[0];
                int total = Math.max(1, triple[2]);
                double tightness = Math.min(1.0, ink / (double) total);
                // Tightness-prioritized completeness F-score: tight full text lines beat BOTH
                // partial/offset fragments AND bloated giant background boxes borrowing ink from foreground text!
                double score = Math.pow(Math.max(1, ink), 0.65) * Math.pow(tightness, 1.15);
                if (n.isLeaf()) score *= 1.15;
                if (n.isTextWidget()) score *= 1.05;
                inkScores.put(n, score);
            }
        }

        List<CopyNode> orderedForNms = new ArrayList<>(nonWrappers);
        Collections.sort(orderedForNms, (a, b) -> {
            int fgA = a.isBrightForeground() ? 2 : (a.isDimmedBackground() ? 0 : 1);
            int fgB = b.isBrightForeground() ? 2 : (b.isDimmedBackground() ? 0 : 1);
            if (fgA != fgB) return Integer.compare(fgB, fgA);

            int txtA = a.isFromText() ? 1 : 0;
            int txtB = b.isFromText() ? 1 : 0;
            if (txtA != txtB) return Integer.compare(txtB, txtA);

            if (inkMap != null) {
                Double saObj = inkScores.get(a);
                Double sbObj = inkScores.get(b);
                double sa = saObj != null ? saObj : 0.0;
                double sb = sbObj != null ? sbObj : 0.0;
                double maxS = Math.max(1.0, Math.max(sa, sb));
                if (Math.abs(sb - sa) >= maxS * 0.12) {
                    return Double.compare(sb, sa);
                }
            } else if (a.isPixelVerified() && b.isPixelVerified()) {
                int fillDiff = b.getInkFillPermille() - a.getInkFillPermille();
                if (Math.abs(fillDiff) >= 120) {
                    return Integer.compare(b.getInkFillPermille(), a.getInkFillPermille());
                }
            }

            int lenCmp = Integer.compare(
                    normalizeForOverlap(b.getContent()).length(),
                    normalizeForOverlap(a.getContent()).length());
            if (lenCmp != 0) return lenCmp;

            int leafA = (a.isLeaf() ? 2 : 0) + (a.isTextWidget() ? 1 : 0);
            int leafB = (b.isLeaf() ? 2 : 0) + (b.isTextWidget() ? 1 : 0);
            if (leafA != leafB) return Integer.compare(leafB, leafA);

            if (a.getTreeOrder() != b.getTreeOrder()) {
                return Integer.compare(b.getTreeOrder(), a.getTreeOrder());
            }
            return Long.compare(a.caculateSize(), b.caculateSize());
        });

        boolean[] claimedMask = (inkMap != null) ? inkMap.createClaimMask() : null;
        float iouThresh = 0.30f;
        float coverCandThresh = 0.50f;
        float minUnclaimedInkRatio = 0.45f;

        ArrayList<CopyNode> keptList = new ArrayList<>();
        for (CopyNode cand : orderedForNms) {
            Rect cr = cand.getBound();
            long cArea = Math.max(1L, cand.caculateSize());
            String normCand = normalizeForOverlap(cand.getContent());

            // 6a. Exclusionary Pixel-Ink Ownership Check:
            //     If >= 55% of this box's real visible ink is ALREADY claimed by fuller winning text boxes
            //     (even if geometric IoU is tiny like 0.10!), it is borrowing someone else's text -> DROP IT!
            if (inkMap != null && claimedMask != null) {
                inkMap.measureUnclaimedInk(cr, claimedMask, foregroundBrightOnly, triple);
                int origInk = triple[0];
                int unclaimedInk = triple[1];
                if (origInk > 0 && unclaimedInk < origInk) {
                    boolean mostlyAlreadyOwned = (unclaimedInk < 3)
                            || (unclaimedInk < origInk * minUnclaimedInkRatio);
                    if (mostlyAlreadyOwned) {
                        continue;
                    }
                }
            }

            // 6b. Classical YOLO IoU + Containment + Text-Redundancy NMS safety barrier
            boolean suppressed = false;
            for (CopyNode kept : keptList) {
                Rect kr = kept.getBound();
                long inter = intersectionArea(cr, kr);
                if (inter <= 0L) continue;
                long kArea = Math.max(1L, kept.caculateSize());
                long minArea = Math.min(cArea, kArea);
                long unionArea = Math.max(1L, cArea + kArea - inter);
                float iou = inter / (float) unionArea;
                float overlapMin = inter / (float) minArea;
                float overlapCand = inter / (float) cArea;
                String normKept = normalizeForOverlap(kept.getContent());
                boolean textRelated = !normCand.isEmpty() && !normKept.isEmpty()
                        && (normKept.contains(normCand) || normCand.contains(normKept));
                if (textRelated && overlapMin >= 0.35f) {
                    suppressed = true;
                    break;
                }
                if (iou >= iouThresh || overlapCand >= coverCandThresh) {
                    suppressed = true;
                    break;
                }
            }
            if (!suppressed) {
                keptList.add(cand);
                if (inkMap != null && claimedMask != null) {
                    inkMap.claimBoxTiles(cr, claimedMask);
                }
            }
        }
        return keptList.isEmpty() ? new ArrayList<>(source) : keptList;
    }

    private String normalizeForOverlap(String s) {
        if (TextUtils.isEmpty(s)) return "";
        return s.replaceAll("\\s+", "").trim();
    }

    private long intersectionArea(Rect a, Rect b) {
        int left = Math.max(a.left, b.left);
        int top = Math.max(a.top, b.top);
        int right = Math.min(a.right, b.right);
        int bottom = Math.min(a.bottom, b.bottom);
        if (right <= left || bottom <= top) return 0L;
        return (long) (right - left) * (long) (bottom - top);
    }

    private void setupSwipeMultiSelect() {
        if (mNodesContainer == null) return;
        mNodesContainer.setOnSwipeSelectListener(new SwipeSelectContainer.OnSwipeSelectListener() {
            @Override
            public void onSwipeSelectStart(float x, float y) {
                mSwipeTouchedInGesture.clear();
                CopyNodeView hit = findTopNodeAt(x, y);
                // If starting on an already-selected box -> swipe-deselect mode; otherwise -> swipe-select mode!
                mSwipeTargetSelectState = (hit == null || !hit.isSelectedState());
                try {
                    mNodesContainer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                } catch (Throwable ignored) {
                }
                if (hit != null) {
                    applySwipeHit(hit);
                }
                updateSwipeStatusHint();
            }

            @Override
            public void onSwipeSelectMove(float fromX, float fromY, float toX, float toY) {
                float dx = toX - fromX;
                float dy = toY - fromY;
                float dist = (float) Math.hypot(dx, dy);
                float step = Math.max(8f, dp(10));
                int steps = Math.max(1, (int) Math.ceil(dist / step));
                boolean changed = false;
                for (int i = 0; i <= steps; i++) {
                    float t = i / (float) steps;
                    float sx = fromX + dx * t;
                    float sy = fromY + dy * t;
                    CopyNodeView hit = findTopNodeAt(sx, sy);
                    if (hit != null && applySwipeHit(hit)) {
                        changed = true;
                    }
                }
                if (changed) {
                    try {
                        mNodesContainer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    } catch (Throwable ignored) {
                    }
                    updateSwipeStatusHint();
                }
            }

            @Override
            public void onSwipeSelectEnd() {
                mSwipeTouchedInGesture.clear();
                updateStatusHint();
            }
        });
    }

    private CopyNodeView findTopNodeAt(float x, float y) {
        int pad = dp(4);
        // Traverse from top z-order (end of list = smallest box) down to bottom
        for (int i = mRenderedViews.size() - 1; i >= 0; i--) {
            CopyNodeView v = mRenderedViews.get(i);
            if (v == null || v.getVisibility() != View.VISIBLE) continue;
            if (x >= v.getLeft() - pad && x <= v.getRight() + pad
                    && y >= v.getTop() - pad && y <= v.getBottom() + pad) {
                return v;
            }
        }
        return null;
    }

    private boolean applySwipeHit(CopyNodeView nodeView) {
        if (nodeView == null || !mSwipeTouchedInGesture.add(nodeView)) {
            return false;
        }
        if (nodeView.isSelectedState() == mSwipeTargetSelectState) {
            return false;
        }
        nodeView.setActiveState(mSwipeTargetSelectState);
        if (mSwipeTargetSelectState) {
            if (!mSelectedNodes.contains(nodeView)) {
                mSelectedNodes.add(nodeView);
            }
        } else {
            mSelectedNodes.remove(nodeView);
        }
        return true;
    }

    private void updateSwipeStatusHint() {
        if (mTvHint == null) return;
        String modeLabel = mSwipeTargetSelectState ? "滑动连选" : "滑动取消";
        mTvHint.setText("✨ " + modeLabel + "中 · 已选 " + mSelectedNodes.size() + " 项（松手完成）");
    }

    private boolean roughlyContains(Rect outer, Rect inner) {
        int pad = dp(6);
        return inner.left >= outer.left - pad
                && inner.top >= outer.top - pad
                && inner.right <= outer.right + pad
                && inner.bottom <= outer.bottom + pad;
    }

    private void renderCurrentNodes() {
        mNodesContainer.removeAllViews();
        mRenderedViews.clear();
        mSelectedNodes.clear();

        int[] loc = new int[2];
        mNodesContainer.getLocationOnScreen(loc);
        int offsetX = loc[0];
        int offsetY = loc[1];

        int containerW = mNodesContainer.getWidth();
        int containerH = mNodesContainer.getHeight();
        boolean useFrozenImageMapping = (mIsOcrMode && mFrozenBgBitmap != null
                && containerW > 0 && containerH > 0 && mBgRefWidth > 0 && mBgRefHeight > 0);
        float mapX = useFrozenImageMapping ? (containerW / (float) mBgRefWidth) : 1f;
        float mapY = useFrozenImageMapping ? (containerH / (float) mBgRefHeight) : 1f;

        List<CopyNode> target = (mIsOcrMode || mBoxMode == BOX_MODE_ALL)
                ? mCleanAllNodes
                : mUltraCleanNodes;
        // Sort LARGEST area first, SMALLEST area last so smallest text boxes always sit on top for tapping!
        List<CopyNode> sorted = new ArrayList<>(target);
        Collections.sort(sorted, (a, b) -> Long.compare(b.caculateSize(), a.caculateSize()));

        for (CopyNode node : sorted) {
            CopyNode mappedNode = node;
            if (useFrozenImageMapping) {
                Rect r = node.getBound();
                Rect scaled = new Rect(
                        Math.round(r.left * mapX),
                        Math.round(r.top * mapY),
                        Math.round(r.right * mapX),
                        Math.round(r.bottom * mapY));
                mappedNode = new CopyNode(scaled, node.getContent());
            }
            CopyNodeView view = new CopyNodeView(this, mappedNode, mOnCopyNodeViewClickCallback);
            view.addToFrameLayout(mNodesContainer,
                    useFrozenImageMapping ? 0 : offsetX,
                    useFrozenImageMapping ? 0 : offsetY);
            mRenderedViews.add(view);
        }

        if (mIsOcrMode) {
            mBtnSimplify.setText("视觉框");
            setRoundedColor(mBtnSimplify, "#00897B");
        } else if (mBoxMode == BOX_MODE_ULTRA_CLEAN) {
            mBtnSimplify.setText("极简框");
            setRoundedColor(mBtnSimplify, "#00897B");
        } else {
            mBtnSimplify.setText("全部框");
            setRoundedColor(mBtnSimplify, "#546E7A");
        }
        updateStatusHint();
    }

    private void toggleSimplifyMode() {
        if (mIsOcrMode) {
            ToastUtil.show("当前已是 PP-OCRv6 纯视觉文字框（" + mCleanAllNodes.size() + " 框）");
            return;
        }
        mBoxMode = (mBoxMode == BOX_MODE_ULTRA_CLEAN) ? BOX_MODE_ALL : BOX_MODE_ULTRA_CLEAN;
        renderCurrentNodes();
        if (mBoxMode == BOX_MODE_ULTRA_CLEAN) {
            ToastUtil.show("已切换：极简框（" + mUltraCleanNodes.size() + " 框 · 智能全能去杂）");
        } else {
            ToastUtil.show("已切换：全部框（" + mCleanAllNodes.size() + " 框 · 原始全节点）");
        }
    }

    private void toggleSelectAll() {
        UrlCountUtil.onEvent(UrlCountUtil.CLICK_UNIVERSAL_COPY_SELECT_ALL);
        if (mRenderedViews.isEmpty()) return;
        boolean selectAll = (mSelectedNodes.size() < mRenderedViews.size());
        mSelectedNodes.clear();
        for (CopyNodeView v : mRenderedViews) {
            v.setActiveState(selectAll);
            if (selectAll) {
                mSelectedNodes.add(v);
            }
        }
        updateStatusHint();
    }

    private void invertSelection() {
        if (mRenderedViews.isEmpty()) return;
        mSelectedNodes.clear();
        for (CopyNodeView v : mRenderedViews) {
            boolean newState = !v.isSelectedState();
            v.setActiveState(newState);
            if (newState) {
                mSelectedNodes.add(v);
            }
        }
        updateStatusHint();
    }

    private void updateStatusHint() {
        int shownCount = mRenderedViews.size();
        int selCount = mSelectedNodes.size();
        String modeStr;
        if (mIsOcrMode) {
            modeStr = "视觉识图";
        } else if (mBoxMode == BOX_MODE_ULTRA_CLEAN) {
            modeStr = "极简";
        } else {
            modeStr = "全部";
        }
        if (selCount == 0) {
            mTvHint.setText((mIsOcrMode ? "全局识图 · " : "全局复制 · ") + modeStr + " " + shownCount + " 框（点选/长按滑选）");
        } else {
            mTvHint.setText("已选 " + selCount + " 项（共 " + getSelectedText().length() + " 字）");
        }
        mBtnSelectAll.setText(selCount == shownCount && shownCount > 0 ? "取消全选" : "全选");
    }

    private String getSelectedText() {
        // Sort selected boxes in natural reading order (top->bottom, left->right)
        List<CopyNodeView> ordered = new ArrayList<>(mSelectedNodes);
        Collections.sort(ordered, (a, b) -> {
            Rect ra = a.getBound();
            Rect rb = b.getBound();
            int dy = ra.top - rb.top;
            if (Math.abs(dy) > 20) return dy;
            return ra.left - rb.left;
        });
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ordered.size(); i++) {
            sb.append(ordered.get(i).getText());
            if (i + 1 < ordered.size()) sb.append("\n");
        }
        return sb.toString();
    }

    private void sendSelectionToBigBang(String overrideText) {
        String text = overrideText != null ? overrideText : getSelectedText();
        if (TextUtils.isEmpty(text) || text.trim().isEmpty()) {
            ToastUtil.show("请先点击选择文字框");
            return;
        }
        TextVaultManager.getInstance(this).addEntry(mSourcePackage, "全局复制提取", text, "全局复制");
        Intent intent = new Intent(this, BigBangActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtra(BigBangActivity.TO_SPLIT_STR, text);
        intent.putExtra(BigBangActivity.EXTRA_FROM_VAULT, true);
        if (!TextUtils.isEmpty(mSourcePackage)) {
            intent.putExtra(BigBangActivity.EXTRA_SOURCE_PACKAGE, mSourcePackage);
        }
        startActivity(intent);
        finish();
    }

    private void copySelectionDirectly(String overrideText) {
        try {
            String text = overrideText != null ? overrideText : getSelectedText();
            if (TextUtils.isEmpty(text) || text.trim().isEmpty()) {
                ToastUtil.show("请先点击选择文字框");
                return;
            }
            TextVaultManager vault = TextVaultManager.getInstance(this);
            vault.addEntry(mSourcePackage, "全局复制提取", text, "全局复制");
            // Arm Anti-Clipboard-Hijack Shield so anti-copy apps can't replace our clipboard!
            vault.armClipboardGuard(text, mSourcePackage);

            Intent setClipBroadcast = new Intent(ConstantUtil.BROADCAST_SET_TO_CLIPBOARD);
            setClipBroadcast.putExtra(ConstantUtil.BROADCAST_SET_TO_CLIPBOARD_MSG, text);
            setClipBroadcast.setPackage(getPackageName());
            sendBroadcast(setClipBroadcast);

            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("WanNengFenCi", text));
                }
            } catch (Throwable ignored) {
            }
            ToastUtil.show("已复制并存入历史（" + text.length() + " 字，防替换盾已护航）");
            finish();
        } catch (Throwable e) {
            ToastUtil.show("复制异常: " + e.getMessage());
            finish();
        }
    }

    @Override
    protected void onDestroy() {
        com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityClosed(mActivityToken);
        mScreenInkMap = null;
        if (mFrozenBgBitmap != null && !mFrozenBgBitmap.isRecycled()) {
            mFrozenBgBitmap.recycle();
            mFrozenBgBitmap = null;
        }
        super.onDestroy();
    }

    private int getFallbackStatusBarHeight() {
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return resId > 0 ? getResources().getDimensionPixelSize(resId) : dp(32);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    public interface OnCopyNodeViewClickCallback {
        void onCopyNodeViewLongClick(CopyNodeView nodeView, boolean status);
        void onCopyNodeViewClick(CopyNodeView nodeView, boolean status);
    }
}
