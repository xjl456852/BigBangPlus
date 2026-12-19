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
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.shang.utils.StatusBarCompat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    public static int stashNodesForIntent(ArrayList<CopyNode> nodes) {
        int token = sBridgeSeq.incrementAndGet();
        sBridgeNodes = nodes != null ? new ArrayList<>(nodes) : null;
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

    private FrameLayout mRootOverlay;
    private FrameLayout mNodesContainer;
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
    private TextView mBtnEdit;
    private TextView mBtnBigBang;
    private TextView mBtnCopy;

    private final List<CopyNodeView> mSelectedNodes = new ArrayList<>();
    private final List<CopyNodeView> mRenderedViews = new ArrayList<>();
    private ArrayList<CopyNode> mRawNodes = new ArrayList<>();
    private ArrayList<CopyNode> mCleanAllNodes = new ArrayList<>();
    private ArrayList<CopyNode> mSimplifiedNodes = new ArrayList<>();

    private boolean mSimplifiedMode = true;
    private boolean mIsOcrMode = false;
    private String mBgImagePath = "";
    private int mBgRefWidth = 0;
    private int mBgRefHeight = 0;
    private int mStatusBarInset = 0;
    private int mNavBarInset = 0;
    private int mScreenWidth = 1080;
    private int mScreenHeight = 2400;
    private String mSourcePackage = "";

    private BottomSheetDialog mBottomSheetDialog;
    private OnCopyNodeViewClickCallback mOnCopyNodeViewClickCallback;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityOpened();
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
                showSelectedTextEditor();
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
            prepareFilteredNodeLists();
            renderCurrentNodes();
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        try {
            if (mBottomSheetDialog != null && mBottomSheetDialog.isShowing()) {
                mBottomSheetDialog.dismiss();
            }
            mBottomSheetDialog = null;
            if (mFrozenBgBitmap != null && !mFrozenBgBitmap.isRecycled()) {
                mFrozenBgBitmap.recycle();
                mFrozenBgBitmap = null;
            }
            mSelectedNodes.clear();
            mRenderedViews.clear();
            mBottomDockHidden = false;
            mSimplifiedMode = true;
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

        mBtnSimplify = makeDockBtn("精简框", "#00897B");
        mBtnSimplify.setOnClickListener(v -> toggleSimplifyMode());

        mBtnSelectAll = makeDockBtn("全选", "#455A64");
        mBtnSelectAll.setOnClickListener(v -> toggleSelectAll());

        mBtnEdit = makeDockBtn("编辑", "#FB8C00");
        mBtnEdit.setOnClickListener(v -> {
            if (mSelectedNodes.isEmpty()) {
                ToastUtil.show("请先点选文字框");
                return;
            }
            showSelectedTextEditor();
        });

        mBtnBigBang = makeDockBtn("炸词", "#1E88E5");
        mBtnBigBang.setOnClickListener(v -> sendSelectionToBigBang(null));

        mBtnCopy = makeDockBtn("复制", "#43A047");
        mBtnCopy.setOnClickListener(v -> copySelectionDirectly(null));

        btnRow.addView(mBtnSimplify);
        btnRow.addView(mBtnSelectAll);
        btnRow.addView(mBtnEdit);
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
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.getPaint().setFakeBoldText(true);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(4), dp(10), dp(4), dp(10));
        setRoundedColor(tv, colorHex);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(3);
        lp.rightMargin = dp(3);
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
            // Filter out system status bar and gesture bar zones
            if (r.bottom <= mStatusBarInset + dp(2)) continue;
            if (r.top >= refH - mNavBarInset) continue;
            // Filter full-screen root background container
            long area = (long) r.width() * (long) r.height();
            if (area > screenArea * 0.85f) continue;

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
        if (mCleanAllNodes.isEmpty()) {
            mCleanAllNodes = new ArrayList<>(mRawNodes);
        }

        // Step 2: Build "精简框" list — in OCR visual mode, every box is already a clean leaf line!
        if (mIsOcrMode) {
            mSimplifiedNodes = new ArrayList<>(mCleanAllNodes);
            return;
        }
        ArrayList<CopyNode> simplified = new ArrayList<>();
        for (int i = 0; i < mCleanAllNodes.size(); i++) {
            CopyNode candidate = mCleanAllNodes.get(i);
            Rect cr = candidate.getBound();
            long cArea = (long) cr.width() * (long) cr.height();
            // Drop huge containers > 35% of screen area
            if (cArea > screenArea * 0.35f && mCleanAllNodes.size() > 3) {
                continue;
            }
            int enclosedChildren = 0;
            for (int j = 0; j < mCleanAllNodes.size(); j++) {
                if (i == j) continue;
                Rect other = mCleanAllNodes.get(j).getBound();
                long oArea = (long) other.width() * (long) other.height();
                if (oArea < cArea * 0.85f && roughlyContains(cr, other)) {
                    enclosedChildren++;
                    if (enclosedChildren >= 2) break;
                }
            }
            if (enclosedChildren >= 2) {
                continue; // Composite parent wrapper -> hide in 精简 mode!
            }
            simplified.add(candidate);
        }
        mSimplifiedNodes = simplified.isEmpty() ? new ArrayList<>(mCleanAllNodes) : simplified;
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

        List<CopyNode> target = mSimplifiedMode ? mSimplifiedNodes : mCleanAllNodes;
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

        mBtnSimplify.setText(mSimplifiedMode ? "精简框" : "全部框");
        setRoundedColor(mBtnSimplify, mSimplifiedMode ? "#00897B" : "#546E7A");
        updateStatusHint();
    }

    private void toggleSimplifyMode() {
        mSimplifiedMode = !mSimplifiedMode;
        renderCurrentNodes();
        ToastUtil.show(mSimplifiedMode
                ? "已切换：精简框模式（" + mSimplifiedNodes.size() + " 框，已滤除大容器）"
                : "已切换：全部节点模式（" + mCleanAllNodes.size() + " 框）");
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

    private void updateStatusHint() {
        int shownCount = mRenderedViews.size();
        int selCount = mSelectedNodes.size();
        String modeStr = mIsOcrMode ? "视觉识图" : (mSimplifiedMode ? "精简" : "全部");
        if (selCount == 0) {
            mTvHint.setText((mIsOcrMode ? "全局识图 · " : "全局复制 · ") + modeStr + " " + shownCount + " 框（点选）");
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

    private void showSelectedTextEditor() {
        mBottomSheetDialog = new BottomSheetDialog(this) {
            @Override
            protected void onCreate(Bundle savedInstanceState) {
                super.onCreate(savedInstanceState);
                StatusBarCompat.setTranslucentStatus(getWindow(), true);
            }
        };
        View view = getLayoutInflater().inflate(R.layout.dialog_copy_text_editor, null);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        view.setLayoutParams(lp);
        TextView textView = view.findViewById(R.id.text);
        textView.setText(getSelectedText());
        view.findViewById(R.id.fab_copy).setOnClickListener(v -> {
            String cur = getSelectedTextViewText(textView);
            mBottomSheetDialog.dismiss();
            sendSelectionToBigBang(cur);
        });
        mBottomSheetDialog.setContentView(view);
        if (view.getParent() instanceof View) {
            ((View) view.getParent()).setBackgroundColor(Color.TRANSPARENT);
            BottomSheetBehavior<View> behavior = BottomSheetBehavior.from((View) view.getParent());
            mBottomSheetDialog.setOnShowListener(d -> behavior.setState(BottomSheetBehavior.STATE_EXPANDED));
        }
        mBottomSheetDialog.show();
    }

    private String getSelectedTextViewText(TextView textView) {
        if (textView == null) return getSelectedText();
        CharSequence text = textView.getText();
        if (textView.getSelectionStart() != textView.getSelectionEnd()
                && textView.getSelectionStart() >= 0 && textView.getSelectionEnd() >= 0) {
            int s = Math.min(textView.getSelectionStart(), textView.getSelectionEnd());
            int e = Math.max(textView.getSelectionStart(), textView.getSelectionEnd());
            return text.subSequence(s, e).toString();
        }
        return text.toString();
    }

    @Override
    protected void onDestroy() {
        try {
            if (mBottomSheetDialog != null && mBottomSheetDialog.isShowing()) {
                mBottomSheetDialog.dismiss();
            }
        } catch (Throwable ignored) {
        }
        mBottomSheetDialog = null;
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
