package com.forfan.bigbang.copy;

import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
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
import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.ocr.OfflineOcrEngine;
import com.forfan.bigbang.shizuku.ShizukuBridge;
import com.forfan.bigbang.util.ArcTipViewController;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.UrlCountUtil;
import com.forfan.bigbang.util.XposedEnableUtil;
import com.forfan.bigbang.vault.TextVaultManager;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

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
    private static final AtomicLong sEditReqSeq = new AtomicLong(1L);
    private static volatile int sBridgeToken = 0;
    private static volatile int sLastConsumedBridgeToken = 0;
    private static volatile ArrayList<CopyNode> sBridgeNodes = null;
    private static volatile ScreenInkMap sBridgeInkMap = null;
    private static volatile Bitmap sBridgeBgBitmap = null;
    private static volatile long sLastAutoOcrUpgradeMs = 0L;
    private static volatile WeakReference<CopyActivity> sActiveCopyActivity = new WeakReference<>(null);

    public static void deliverEditAckFromIpc(final long reqId, final boolean success, final String method) {
        CopyActivity act = sActiveCopyActivity.get();
        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
            act.mUiHandler.post(() -> act.handleF12EditAck(reqId, success, method));
        }
    }

    public static int stashNodesForIntent(ArrayList<CopyNode> nodes) {
        return stashNodesForIntent(nodes, null, null);
    }

    public static int stashNodesForIntent(ArrayList<CopyNode> nodes, ScreenInkMap inkMap) {
        return stashNodesForIntent(nodes, inkMap, null);
    }

    public static int stashNodesForIntent(ArrayList<CopyNode> nodes, ScreenInkMap inkMap, Bitmap bgBitmap) {
        int token = sBridgeSeq.incrementAndGet();
        Bitmap prev = sBridgeBgBitmap;
        sBridgeNodes = nodes != null ? new ArrayList<>(nodes) : null;
        sBridgeInkMap = inkMap;
        sBridgeBgBitmap = bgBitmap;
        sBridgeToken = token;
        if (prev != null && prev != bgBitmap && !prev.isRecycled()) {
            try {
                prev.recycle();
            } catch (Throwable ignored) {
            }
        }
        return token;
    }

    private static ArrayList<CopyNode> takeStashedNodes(int token) {
        if (token != 0 && token == sBridgeToken && sBridgeNodes != null) {
            sLastConsumedBridgeToken = token;
            ArrayList<CopyNode> out = sBridgeNodes;
            sBridgeNodes = null;
            return out;
        }
        return null;
    }

    public static boolean isBridgeTokenConsumed(int token) {
        return token != 0 && sLastConsumedBridgeToken == token;
    }

    private static ScreenInkMap takeStashedInkMap(int token) {
        if (token != 0 && token == sBridgeToken && sBridgeInkMap != null) {
            ScreenInkMap out = sBridgeInkMap;
            sBridgeInkMap = null;
            return out;
        }
        return null;
    }

    private static Bitmap takeStashedBgBitmap(int token) {
        if (token != 0 && token == sBridgeToken && sBridgeBgBitmap != null) {
            Bitmap out = sBridgeBgBitmap;
            sBridgeBgBitmap = null;
            return out;
        }
        return null;
    }

    private FrameLayout mRootOverlay;
    private SwipeSelectContainer mNodesContainer;
    private VisualPatchLayerView mPatchLayerView;
    private ScreenEyedropperOverlayView mEyedropperView;
    private FreehandBoxSelectView mFreehandSelectView;
    private ImageView mOcrBgImage;
    private View mOcrBgScrim;
    private Bitmap mFrozenBgBitmap;
    private Bitmap mSampleBgBitmap;
    private DraggableDockLayout mTopPill;
    private TextView mTvHint;
    private TextView mBtnEditMode;
    private TextView mBtnUndoEdit;
    private TextView mBtnRestoreAll;
    private TextView mBtnToggleDock;
    private TextView mBtnOcrSwitch;
    private TextView mBtnCloseTop;
    private DraggableDockLayout mBottomDock;
    private LinearLayout mNormalBtnRow;
    private LinearLayout mEditBtnRow;
    private boolean mBottomDockHidden = false;
    private TextView mBtnSimplify;
    private TextView mBtnSelectAll;
    private TextView mBtnInvert;
    private TextView mBtnBigBang;
    private TextView mBtnCopy;
    // Edit Mode bottom buttons (Zero-Vector Safe)
    private TextView mBtnFreehandEdit;
    private TextView mBtnAddText;
    private TextView mBtnHideBoxes;
    private TextView mBtnSaveClean;
    private TextView mBtnEditDone;

    private static final int BOX_MODE_ULTRA_CLEAN = 0; // 极简框（全能默认：去空框 + 智能弹窗暗幕识别 + 去横纹杂框 + 墨水独占去重，兼容桌面/深色/弹窗全场景）
    private static final int BOX_MODE_ALL = 1;         // 全部框（保留全部原始有效节点）

    private final Handler mUiHandler = new Handler(Looper.getMainLooper());
    private final List<CopyNodeView> mSelectedNodes = new ArrayList<>();
    private final List<CopyNodeView> mRenderedViews = new ArrayList<>();
    private final Map<String, CopyNodeView> mNodeViewByKey = new HashMap<>();
    private final Set<CopyNodeView> mSwipeTouchedInGesture = new HashSet<>();
    private boolean mSwipeTargetSelectState = true;
    private ArrayList<CopyNode> mRawNodes = new ArrayList<>();
    private ArrayList<CopyNode> mCleanAllNodes = new ArrayList<>();
    private ArrayList<CopyNode> mUltraCleanNodes = new ArrayList<>();
    private ScreenInkMap mScreenInkMap = null;

    // Mobile F12 & Visual Fusion Edit State
    private boolean mEditMode = false;
    private boolean mBoxesHidden = false;
    private boolean mSavingCleanShot = false;
    private boolean mF12ReceiverRegistered = false;
    private boolean mHybridGapFillStarted = false;
    private Runnable mPendingGapFillRunnable = null;
    private java.util.concurrent.atomic.AtomicBoolean mGapFillCancelFlag = new java.util.concurrent.atomic.AtomicBoolean(false);
    private final Map<String, String> mF12EditedTexts = new HashMap<>();
    private final Map<String, Boolean> mF12HiddenViews = new HashMap<>();
    private final Map<Long, PendingF12Request> mPendingF12Requests = new HashMap<>();
    private final List<EditUndoRecord> mUndoStack = new ArrayList<>();

    private static final class PendingF12Request {
        final long reqId;
        final CopyNodeView nodeView;
        final String action;
        final String origText;
        final String prevText;
        final boolean prevWasF12;
        final TextPatch prevVisualPatch;
        final String newText;
        final boolean hideView;
        final TextPatch fallbackPatchTemplate;
        final Runnable wave2ShellRunnable;
        final Runnable timeoutRunnable;

        PendingF12Request(long reqId, CopyNodeView nodeView, String action, String origText,
                          String prevText, boolean prevWasF12, TextPatch prevVisualPatch,
                          String newText, boolean hideView, TextPatch fallbackPatchTemplate,
                          Runnable wave2ShellRunnable, Runnable timeoutRunnable) {
            this.reqId = reqId;
            this.nodeView = nodeView;
            this.action = action;
            this.origText = origText;
            this.prevText = prevText;
            this.prevWasF12 = prevWasF12;
            this.prevVisualPatch = prevVisualPatch;
            this.newText = newText;
            this.hideView = hideView;
            this.fallbackPatchTemplate = fallbackPatchTemplate;
            this.wave2ShellRunnable = wave2ShellRunnable;
            this.timeoutRunnable = timeoutRunnable;
        }
    }

    private static final class EditUndoRecord {
        static final int TYPE_F12 = 1;
        static final int TYPE_VISUAL_PATCH = 2;
        static final int TYPE_ADDED_BLOCK = 3;

        final int type;
        final String nodeKey;
        final Rect screenRect;
        final String origText;
        final String prevText;
        final boolean prevWasF12;
        final TextPatch prevPatch; // null means previously no visual patch existed
        final String addedPatchId;

        EditUndoRecord(int type, String nodeKey, Rect screenRect, String origText,
                       String prevText, boolean prevWasF12, TextPatch prevPatch, String addedPatchId) {
            this.type = type;
            this.nodeKey = nodeKey;
            this.screenRect = screenRect == null ? null : new Rect(screenRect);
            this.origText = origText;
            this.prevText = prevText;
            this.prevWasF12 = prevWasF12;
            this.prevPatch = prevPatch == null ? null : prevPatch.copy();
            this.addedPatchId = addedPatchId;
        }
    }

    private final BroadcastReceiver mF12AckReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !ConstantUtil.XPOSED_EDIT_TEXT_ACK_BROADCAST.equals(intent.getAction())) {
                return;
            }
            long reqId = intent.getLongExtra(ConstantUtil.EXTRA_EDIT_REQ_ID, 0L);
            boolean success = intent.getBooleanExtra(ConstantUtil.EXTRA_EDIT_SUCCESS, false);
            String method = intent.getStringExtra(ConstantUtil.EXTRA_EDIT_METHOD);
            mUiHandler.post(() -> handleF12EditAck(reqId, success, method));
        }
    };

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
        sActiveCopyActivity = new WeakReference<>(this);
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

        ArcTipViewController.getInstance().setHiddenByOverlayActivity(true);
        setContentView(R.layout.activity_copy_overlay);

        mRootOverlay = findViewById(R.id.overlay_root);
        mNodesContainer = findViewById(R.id.nodes_container);
        mPatchLayerView = findViewById(R.id.visual_patch_layer);
        mOcrBgImage = findViewById(R.id.ocr_bg_image);
        mOcrBgScrim = findViewById(R.id.ocr_bg_scrim);
        setupSwipeMultiSelect();
        setupPatchLayerInteraction();
        registerF12AckReceiverIfNeeded();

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
        if (TextUtils.isEmpty(mSourcePackage)
                || getPackageName().equals(mSourcePackage)
                || "com.android.systemui".equals(mSourcePackage)
                || "android".equals(mSourcePackage)) {
            String fallbackPkg = com.forfan.bigbang.component.service.BigBangMonitorService.getLastForegroundPackage();
            if (!TextUtils.isEmpty(fallbackPkg) && !getPackageName().equals(fallbackPkg)) {
                mSourcePackage = fallbackPkg;
            }
        }
        AppFontResolver.prewarmForPackageAsync(this, mSourcePackage);
        mIsOcrMode = extras.getBoolean(EXTRA_IS_OCR_MODE, false);
        mBgImagePath = extras.getString(EXTRA_BG_IMAGE_PATH, "");
        mBgRefWidth = extras.getInt(EXTRA_BG_WIDTH, mScreenWidth);
        mBgRefHeight = extras.getInt(EXTRA_BG_HEIGHT, mScreenHeight);
        int bridgeToken = extras.getInt(EXTRA_NODE_BRIDGE_TOKEN, 0);
        mScreenInkMap = takeStashedInkMap(bridgeToken);
        mSampleBgBitmap = takeStashedBgBitmap(bridgeToken);
        ArrayList<CopyNode> incoming = takeStashedNodes(bridgeToken);
        if (incoming == null || incoming.isEmpty()) {
            try {
                incoming = extras.getParcelableArrayList("copy_nodes");
            } catch (Throwable ignored) {
            }
        }
        if (incoming == null || incoming.isEmpty()) {
            if (!mIsOcrMode && (System.currentTimeMillis() - sLastAutoOcrUpgradeMs) > 1500L) {
                sLastAutoOcrUpgradeMs = System.currentTimeMillis();
                final Context appCtx = getApplicationContext();
                com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityClosed(mActivityToken);
                finish();
                overridePendingTransition(0, 0);
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                    Intent i = new Intent(ConstantUtil.UNIVERSAL_COPY_OCR_BOXES_BROADCAST);
                    i.setPackage(appCtx.getPackageName());
                    appCtx.sendBroadcast(i);
                }, 160);
                return;
            }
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
                if (mEditMode) {
                    nodeView.setActiveState(false);
                    openEditDialogForNode(nodeView);
                    return;
                }
                if (status && !mSelectedNodes.contains(nodeView)) {
                    mSelectedNodes.add(nodeView);
                }
                updateStatusHint();
                sendSelectionToBigBang(null);
            }

            @Override
            public void onCopyNodeViewClick(CopyNodeView nodeView, boolean status) {
                if (mEditMode) {
                    // In Edit / F12 Mode, tapping any box opens the live editor immediately!
                    nodeView.setActiveState(false);
                    openEditDialogForNode(nodeView);
                    return;
                }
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
            if (mSampleBgBitmap != null && !mSampleBgBitmap.isRecycled()) {
                mSampleBgBitmap.recycle();
                mSampleBgBitmap = null;
            }
            mSelectedNodes.clear();
            mRenderedViews.clear();
            mNodeViewByKey.clear();
            mF12EditedTexts.clear();
            mF12HiddenViews.clear();
            mUndoStack.clear();
            cancelPendingGapFill();
        cancelAllPendingF12();
            mEditMode = false;
            mBoxesHidden = false;
            mBottomDockHidden = false;
            mHybridGapFillStarted = false;
            cancelPendingGapFill();
            mGapFillCancelFlag = new java.util.concurrent.atomic.AtomicBoolean(false);
            mBoxMode = BOX_MODE_ULTRA_CLEAN;
            mActivityToken = com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityOpened();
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
        gripIcon.setPadding(dp(2), 0, dp(6), 0);
        mTopPill.addView(gripIcon);

        mTvHint = new TextView(this);
        mTvHint.setTextColor(Color.WHITE);
        mTvHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mTvHint.setSingleLine(true);
        mTvHint.setEllipsize(TextUtils.TruncateAt.END);
        mTvHint.setText("上下拖动工具栏 · 点选文字");
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mTopPill.addView(mTvHint, hintLp);

        mBtnEditMode = new TextView(this);
        mBtnEditMode.setText("改字");
        mBtnEditMode.setTextColor(Color.parseColor("#FFD54F"));
        mBtnEditMode.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mBtnEditMode.getPaint().setFakeBoldText(true);
        mBtnEditMode.setPadding(dp(6), dp(4), dp(6), dp(4));
        mBtnEditMode.setOnClickListener(v -> enterEditMode());
        mTopPill.addView(mBtnEditMode);

        mBtnUndoEdit = new TextView(this);
        mBtnUndoEdit.setText("撤回");
        mBtnUndoEdit.setTextColor(Color.parseColor("#81D4FA"));
        mBtnUndoEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mBtnUndoEdit.getPaint().setFakeBoldText(true);
        mBtnUndoEdit.setPadding(dp(6), dp(4), dp(6), dp(4));
        mBtnUndoEdit.setVisibility(View.GONE);
        mBtnUndoEdit.setOnClickListener(v -> undoLastEdit());
        mTopPill.addView(mBtnUndoEdit);

        mBtnRestoreAll = new TextView(this);
        mBtnRestoreAll.setText("还原");
        mBtnRestoreAll.setTextColor(Color.parseColor("#FFAB91"));
        mBtnRestoreAll.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mBtnRestoreAll.getPaint().setFakeBoldText(true);
        mBtnRestoreAll.setPadding(dp(6), dp(4), dp(6), dp(4));
        mBtnRestoreAll.setVisibility(View.GONE);
        mBtnRestoreAll.setOnClickListener(v -> restoreAllEdits());
        mTopPill.addView(mBtnRestoreAll);

        mBtnToggleDock = new TextView(this);
        mBtnToggleDock.setText("隐栏");
        mBtnToggleDock.setTextColor(Color.parseColor("#80CBC4"));
        mBtnToggleDock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mBtnToggleDock.getPaint().setFakeBoldText(true);
        mBtnToggleDock.setPadding(dp(6), dp(4), dp(6), dp(4));
        mBtnToggleDock.setOnClickListener(v -> {
            mBottomDockHidden = !mBottomDockHidden;
            if (mBottomDock != null) {
                mBottomDock.setVisibility(mBottomDockHidden ? View.GONE : View.VISIBLE);
            }
            mBtnToggleDock.setText(mBottomDockHidden ? "显栏" : "隐栏");
        });
        mTopPill.addView(mBtnToggleDock);

        if (!mIsOcrMode) {
            mBtnOcrSwitch = new TextView(this);
            mBtnOcrSwitch.setText("识图");
            mBtnOcrSwitch.setTextColor(Color.parseColor("#CE93D8"));
            mBtnOcrSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            mBtnOcrSwitch.getPaint().setFakeBoldText(true);
            mBtnOcrSwitch.setPadding(dp(6), dp(4), dp(6), dp(4));
            mBtnOcrSwitch.setOnClickListener(v -> {
                final Context appCtx = getApplicationContext();
                com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityClosed(mActivityToken);
                finish();
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                    Intent i = new Intent(ConstantUtil.UNIVERSAL_COPY_OCR_BOXES_BROADCAST);
                    i.setPackage(appCtx.getPackageName());
                    appCtx.sendBroadcast(i);
                }, 180);
            });
            mTopPill.addView(mBtnOcrSwitch);
        }

        mBtnCloseTop = new TextView(this);
        mBtnCloseTop.setText("关闭 ✕");
        mBtnCloseTop.setTextColor(Color.parseColor("#FFAB91"));
        mBtnCloseTop.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mBtnCloseTop.getPaint().setFakeBoldText(true);
        mBtnCloseTop.setPadding(dp(6), dp(4), dp(4), dp(4));
        mBtnCloseTop.setOnClickListener(v -> {
            if (mEditMode) {
                exitEditModeToNormal();
            } else {
                finish();
            }
        });
        mTopPill.addView(mBtnCloseTop);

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

        // Row A: Standard Copy Mode buttons
        mNormalBtnRow = new LinearLayout(this);
        mNormalBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        mNormalBtnRow.setGravity(Gravity.CENTER_VERTICAL);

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

        mNormalBtnRow.addView(mBtnSimplify);
        mNormalBtnRow.addView(mBtnSelectAll);
        mNormalBtnRow.addView(mBtnInvert);
        mNormalBtnRow.addView(mBtnBigBang);
        mNormalBtnRow.addView(mBtnCopy);
        mBottomDock.addView(mNormalBtnRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Row B: Seamless Visual Text Edit Mode buttons (Zero-Vector Safe)
        mEditBtnRow = new LinearLayout(this);
        mEditBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        mEditBtnRow.setGravity(Gravity.CENTER_VERTICAL);
        mEditBtnRow.setVisibility(View.GONE);

        mBtnFreehandEdit = makeDockBtn("框选改", "#FF8F00");
        mBtnFreehandEdit.setOnClickListener(v -> startFreehandBoxEdit());

        mBtnAddText = makeDockBtn("+ 加字", "#7E57C2");
        mBtnAddText.setOnClickListener(v -> openAddOrEditAddedBlockDialog(null));

        mBtnHideBoxes = makeDockBtn("隐藏框", "#00897B");
        mBtnHideBoxes.setOnClickListener(v -> toggleHideBoxes());

        mBtnSaveClean = makeDockBtn("无痕保存", "#43A047");
        mBtnSaveClean.setOnClickListener(v -> saveCleanEditedScreenshot());

        mBtnEditDone = makeDockBtn("完成", "#1E88E5");
        mBtnEditDone.setOnClickListener(v -> finish());

        mEditBtnRow.addView(mBtnFreehandEdit);
        mEditBtnRow.addView(mBtnAddText);
        mEditBtnRow.addView(mBtnHideBoxes);
        mEditBtnRow.addView(mBtnSaveClean);
        mEditBtnRow.addView(mBtnEditDone);
        mBottomDock.addView(mEditBtnRow, new LinearLayout.LayoutParams(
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
            // Strictly require pixel-verified visible ink for nodes that reported isVisibleToUser()==false
            if (n.isReportedInvisible()) {
                if (!n.isPixelVerified() || n.isBlankGhost() || n.getInkFillPermille() < 90) {
                    continue;
                }
            }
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

        // Step 2: Build the universal all-in-one "极简框" using Pixel-Truth + Bimodal Modal-Scrim + Exclusionary Ink NMS!
        if (mIsOcrMode) {
            if (mCleanAllNodes.isEmpty()) {
                mCleanAllNodes = new ArrayList<>(mRawNodes);
            }
            mUltraCleanNodes = new ArrayList<>(mCleanAllNodes);
            return;
        }
        ArrayList<CopyNode> ultra = mCleanAllNodes.isEmpty()
                ? new ArrayList<>()
                : buildUltraCleanNodes(mCleanAllNodes, screenArea, refH);

        // Universal zero/sparse-box failsafe: count ONLY real visible non-ghost, non-decorative body text boxes!
        // If the page exposes no real selectable text (e.g. WeChat chat list, Alipay "我的", Mini-Programs,
        // image viewers, Canvas/Flutter screens), auto-upgrade seamlessly to PP-OCRv6 visual boxes!
        int realBodyBoxes = 0;
        int realBodyChars = 0;
        int bodyTop = Math.max(mStatusBarInset + dp(12), (int) (refH * 0.08f));
        int bodyBottom = Math.min(refH - mNavBarInset - dp(24), (int) (refH * 0.89f));
        for (CopyNode n : ultra) {
            if (n == null || n.getBound() == null || TextUtils.isEmpty(n.getContent())) continue;
            if (n.isPixelVerified() && (n.isBlankGhost() || n.isDimmedBackground())) continue;
            if (n.hasMetadata() && n.isImageNode() && !n.isFromText()) continue;
            Rect r = n.getBound();
            long area = (long) r.width() * (long) r.height();
            if (r.bottom <= bodyTop || r.top >= bodyBottom || area >= screenArea * 0.65f) continue;
            String t = n.getContent().trim();
            if (t.isEmpty() || isBoilerplateChromeNode(t)) continue;
            realBodyBoxes++;
            realBodyChars += t.length();
        }
        boolean isShieldedTarget = "com.eg.android.AlipayGphone".equals(mSourcePackage)
                || "com.tencent.mm".equals(mSourcePackage);
        boolean needOcrUpgrade = mCleanAllNodes.isEmpty()
                || realBodyBoxes == 0
                || (realBodyBoxes <= 2 && realBodyChars < 8)
                || (isShieldedTarget && (realBodyBoxes < 3 || realBodyChars < 18));
        if (needOcrUpgrade && (System.currentTimeMillis() - sLastAutoOcrUpgradeMs) > 1500L) {
            sLastAutoOcrUpgradeMs = System.currentTimeMillis();
            final Context appCtx = getApplicationContext();
            com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityClosed(mActivityToken);
            finish();
            overridePendingTransition(0, 0);
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                Intent i = new Intent(ConstantUtil.UNIVERSAL_COPY_OCR_BOXES_BROADCAST);
                i.setPackage(appCtx.getPackageName());
                appCtx.sendBroadcast(i);
            }, 180);
            return;
        }
        if (mCleanAllNodes.isEmpty()) {
            mCleanAllNodes = new ArrayList<>(mRawNodes);
        }
        mUltraCleanNodes = ultra.isEmpty() ? new ArrayList<>(mCleanAllNodes) : ultra;
    }

    private static boolean isBoilerplateChromeNode(String txt) {
        return "微信".equals(txt) || "通讯录".equals(txt) || "发现".equals(txt) || "我".equals(txt)
                || "返回".equals(txt) || "关闭".equals(txt) || "更多".equals(txt) || "搜索".equals(txt)
                || "更多功能按钮".equals(txt) || "更多功能按钮，已折叠".equals(txt)
                || "折叠置顶聊天".equals(txt) || "添加".equals(txt) || "菜单".equals(txt)
                || "分享".equals(txt) || "取消".equals(txt) || "确定".equals(txt)
                || "支付宝".equals(txt) || "首页".equals(txt) || "理财".equals(txt)
                || "生活".equals(txt) || "消息".equals(txt) || "我的".equals(txt)
                || "视频".equals(txt) || "设置".equals(txt);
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
        mNodeViewByKey.clear();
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
                mappedNode = new CopyNode(scaled, node.getContent(),
                        node.getFlags(), node.getTreeOrder(), node.getInkFillPermille());
                mappedNode.copyInlineSpritesFrom(node);
            }
            CopyNodeView view = new CopyNodeView(this, mappedNode, mOnCopyNodeViewClickCallback);
            String key = view.getNodeKey();
            if (mF12EditedTexts.containsKey(key)) {
                view.setEditedText(mF12EditedTexts.get(key));
                view.setEditState(CopyNodeView.EDIT_STATE_F12);
            } else if (mPatchLayerView != null && mPatchLayerView.findPatchById(key) != null) {
                TextPatch existingPatch = mPatchLayerView.findPatchById(key);
                view.setEditedText(existingPatch.isDeleted ? "" : existingPatch.newText);
                view.setEditState(CopyNodeView.EDIT_STATE_VISUAL);
            }
            view.addToFrameLayout(mNodesContainer,
                    useFrozenImageMapping ? 0 : offsetX,
                    useFrozenImageMapping ? 0 : offsetY);
            mRenderedViews.add(view);
            mNodeViewByKey.put(key, view);
        }

        String boxBtnLabel;
        String boxBtnColor;
        if (mIsOcrMode) {
            boxBtnLabel = "视觉框";
            boxBtnColor = "#00897B";
        } else if (mBoxMode == BOX_MODE_ULTRA_CLEAN) {
            boxBtnLabel = "极简框";
            boxBtnColor = "#00897B";
        } else {
            boxBtnLabel = "全部框";
            boxBtnColor = "#546E7A";
        }
        mBtnSimplify.setText(boxBtnLabel);
        setRoundedColor(mBtnSimplify, boxBtnColor);
        updateStatusHint();
        maybeRunHybridOcrGapFill(offsetX, offsetY);
    }

    private void cancelPendingGapFill() {
        if (mPendingGapFillRunnable != null) {
            mUiHandler.removeCallbacks(mPendingGapFillRunnable);
            mPendingGapFillRunnable = null;
        }
        mGapFillCancelFlag.set(true);
    }

    /**
     * Hybrid Accessibility + Silent Missing-Box OCR Gap-Fill:
     *   1. Waits 1200ms before kicking off (and cancels immediately if user taps 改字 / opens an edit box)
     *      so Alipay single-box TalkBack visual verification runs on a 100% IDLE OCR thread in ~25ms instead of 5s!
     *   2. Paints solid local background color over every already-covered Accessibility box BEFORE running
     *      PP-OCRv6 so pages with complete Accessibility trees (like Alipay) produce 0 det boxes (~0.18s)
     *      while banking pages with anti-scraping Canvas rows (CMB 活期存款/朝朝宝) run ONLY on the 6 missing boxes!
     */
    private void maybeRunHybridOcrGapFill(final int containerOffsetX, final int containerOffsetY) {
        if (mIsOcrMode || mHybridGapFillStarted || mSampleBgBitmap == null || mSampleBgBitmap.isRecycled()
                || mScreenInkMap == null) {
            return;
        }
        mHybridGapFillStarted = true;
        int bodyTop = mStatusBarInset + dp(12);
        int bodyBottom = Math.max(bodyTop + dp(40), mScreenHeight - mNavBarInset - dp(12));
        int[] counts = new int[2];
        mScreenInkMap.measureUncoveredBodyTextTiles(mUltraCleanNodes, bodyTop, bodyBottom, counts);
        int totalTiles = counts[0];
        int uncoveredTiles = counts[1];
        if (totalTiles <= 0 || uncoveredTiles < 45 || uncoveredTiles < totalTiles * 0.10f) {
            return;
        }
        mPendingGapFillRunnable = () -> {
            mPendingGapFillRunnable = null;
            if (isFinishing() || isDestroyed() || mIsOcrMode || mEditMode || mGapFillCancelFlag.get()
                    || mSampleBgBitmap == null || mSampleBgBitmap.isRecycled()) {
                return;
            }
            final Bitmap gapBmp;
            try {
                gapBmp = mSampleBgBitmap.copy(Bitmap.Config.ARGB_8888, true);
            } catch (Throwable ignored) {
                return;
            }
            if (gapBmp == null) return;
            // Mask out every already-covered Accessibility box with its local edge color so PP-OCRv6
            // skips all 35+ existing boxes (~10x faster on Alipay & CMB)!
            try {
                android.graphics.Canvas maskCanvas = new android.graphics.Canvas(gapBmp);
                android.graphics.Paint maskPaint = new android.graphics.Paint();
                maskPaint.setStyle(android.graphics.Paint.Style.FILL);
                int gw = gapBmp.getWidth();
                int gh = gapBmp.getHeight();
                float sx = gw / (float) Math.max(1, mScreenWidth);
                float sy = gh / (float) Math.max(1, mScreenHeight);
                for (int i = 0; i < mUltraCleanNodes.size(); i++) {
                    CopyNode ex = mUltraCleanNodes.get(i);
                    if (ex == null || ex.getBound() == null) continue;
                    Rect er = ex.getBound();
                    int l = Math.max(0, Math.min(gw - 1, Math.round(er.left * sx)));
                    int t = Math.max(0, Math.min(gh - 1, Math.round(er.top * sy)));
                    int r = Math.max(l + 1, Math.min(gw, Math.round(er.right * sx)));
                    int b = Math.max(t + 1, Math.min(gh, Math.round(er.bottom * sy)));
                    maskPaint.setColor(gapBmp.getPixel(l, t));
                    maskCanvas.drawRect(l, t, r, b, maskPaint);
                }
            } catch (Throwable ignored) {
            }

            final int targetW = mScreenWidth;
            final int targetH = mScreenHeight;
            final int minBoxSize = dp(8);
            final long screenArea = (long) targetW * (long) targetH;
            final java.util.concurrent.atomic.AtomicBoolean cancelFlag = mGapFillCancelFlag;

            OfflineOcrEngine.recognizeGapFillFast(gapBmp, targetW, targetH, cancelFlag, new OfflineOcrEngine.BoxCallback() {
                @Override
                public void onSuccess(ArrayList<CopyNode> ocrNodes, String fullText) {
                    if (!gapBmp.isRecycled()) gapBmp.recycle();
                    if (isFinishing() || isDestroyed() || mIsOcrMode || cancelFlag.get()
                            || ocrNodes == null || ocrNodes.isEmpty()) {
                        return;
                    }
                    int addedCount = 0;
                    for (CopyNode ocrNode : ocrNodes) {
                        if (ocrNode == null || ocrNode.getBound() == null || TextUtils.isEmpty(ocrNode.getContent())) {
                            continue;
                        }
                        String txt = ocrNode.getContent().trim();
                        if (txt.isEmpty()) continue;
                        Rect r = ocrNode.getBound();
                        if (r.width() < minBoxSize || r.height() < minBoxSize) continue;
                        if (r.bottom <= mStatusBarInset + dp(12)
                                || r.centerY() <= mStatusBarInset + dp(6)
                                || (r.top < mStatusBarInset && r.bottom < mStatusBarInset + dp(34))) continue;
                        if (r.top >= targetH - mNavBarInset || r.centerY() >= targetH - mNavBarInset) continue;
                        long area = (long) r.width() * (long) r.height();
                        if (area <= 0 || area > screenArea * 0.45f) continue;

                        boolean overlapsDisplayed = false;
                        for (int i = 0; i < mUltraCleanNodes.size(); i++) {
                            CopyNode ex = mUltraCleanNodes.get(i);
                            if (ex == null || ex.getBound() == null) continue;
                            long inter = intersectionArea(r, ex.getBound());
                            if (inter > 0L) {
                                long exArea = Math.max(1L, ex.caculateSize());
                                if ((inter / (float) area) >= 0.20f || (inter / (float) exArea) >= 0.40f) {
                                    overlapsDisplayed = true;
                                    break;
                                }
                            }
                        }
                        if (overlapsDisplayed) continue;

                        mCleanAllNodes.add(ocrNode);
                        mUltraCleanNodes.add(ocrNode);
                        CopyNodeView view = new CopyNodeView(CopyActivity.this, ocrNode, mOnCopyNodeViewClickCallback);
                        String key = view.getNodeKey();
                        if (!mNodeViewByKey.containsKey(key) && mNodesContainer != null) {
                            view.addToFrameLayout(mNodesContainer, containerOffsetX, containerOffsetY);
                            mRenderedViews.add(view);
                            mNodeViewByKey.put(key, view);
                            addedCount++;
                        }
                    }
                    if (addedCount > 0) {
                        updateStatusHint();
                    }
                }

                @Override
                public void onError(Throwable throwable) {
                    if (!gapBmp.isRecycled()) gapBmp.recycle();
                }
            });
        };
        mUiHandler.postDelayed(mPendingGapFillRunnable, 1200L);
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
        if (mEditMode) {
            int f12Count = mF12EditedTexts.size();
            int visualCount = mPatchLayerView != null ? mPatchLayerView.getPatchCount() : 0;
            int totalEdits = f12Count + visualCount;
            if (mBoxesHidden) {
                mTvHint.setText("✨ 纯净预览（已去框 · 点「无痕保存」或直接截屏）");
            } else if (totalEdits == 0) {
                mTvHint.setText("🎨 改字模式 · 点任意框修改，或点「框选改」精准圈选单字");
            } else {
                StringBuilder sb = new StringBuilder("已改 ").append(totalEdits).append(" 处");
                if (f12Count > 0 && visualCount > 0) {
                    sb.append("（原字修改").append(f12Count).append(" + 覆盖").append(visualCount).append("）");
                } else if (f12Count > 0) {
                    sb.append("（⚡已改原始文字）");
                } else {
                    sb.append("（🎨画面无痕覆盖）");
                }
                mTvHint.setText(sb.toString());
            }
            return;
        }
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

    // ==================== Mobile F12 Live Text Edit + Seamless Visual Fusion + Clean Save ====================

    private void setupPatchLayerInteraction() {
        if (mPatchLayerView == null) return;
        mPatchLayerView.setListener(new VisualPatchLayerView.OnAddedPatchInteractionListener() {
            @Override
            public void onAddedPatchTapped(TextPatch patch) {
                if (!mEditMode || patch == null) return;
                if (patch.isAddedBlock) {
                    openAddOrEditAddedBlockDialog(patch);
                } else if (patch.id != null && patch.id.startsWith("freehand_")) {
                    openFreehandEditDialog(patch, false, null);
                }
            }

            @Override
            public void onAddedPatchMoved(TextPatch patch) {
                // Position already updated smoothly in-place on screenRect
            }
        });
    }

    private void registerF12AckReceiverIfNeeded() {
        if (mF12ReceiverRegistered) return;
        try {
            IntentFilter filter = new IntentFilter(ConstantUtil.XPOSED_EDIT_TEXT_ACK_BROADCAST);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(mF12AckReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(mF12AckReceiver, filter);
            }
            mF12ReceiverRegistered = true;
        } catch (Throwable ignored) {
        }
    }

    private void unregisterF12AckReceiverSafe() {
        if (!mF12ReceiverRegistered) return;
        try {
            unregisterReceiver(mF12AckReceiver);
        } catch (Throwable ignored) {
        }
        mF12ReceiverRegistered = false;
    }

    private void cancelAllPendingF12() {
        for (PendingF12Request req : mPendingF12Requests.values()) {
            if (req != null) {
                if (req.wave2ShellRunnable != null) mUiHandler.removeCallbacks(req.wave2ShellRunnable);
                if (req.timeoutRunnable != null) mUiHandler.removeCallbacks(req.timeoutRunnable);
            }
        }
        mPendingF12Requests.clear();
    }

    private void enterEditMode() {
        CopyNodeView singleSelected = (mSelectedNodes.size() == 1) ? mSelectedNodes.get(0) : null;
        for (CopyNodeView v : mSelectedNodes) {
            if (v != null) v.setActiveState(false);
        }
        mSelectedNodes.clear();

        mEditMode = true;
        cancelPendingGapFill();
        mBoxesHidden = false;
        if (mNodesContainer != null) {
            mNodesContainer.setSwipeEnabled(false);
            mNodesContainer.setVisibility(View.VISIBLE);
        }
        if (mPatchLayerView != null) {
            mPatchLayerView.setInteractiveAddedBlocks(true);
            mPatchLayerView.setShowOutlines(true);
        }
        if (mNormalBtnRow != null) mNormalBtnRow.setVisibility(View.GONE);
        if (mEditBtnRow != null) mEditBtnRow.setVisibility(View.VISIBLE);
        if (mBtnEditMode != null) mBtnEditMode.setVisibility(View.GONE);
        if (mBtnOcrSwitch != null) mBtnOcrSwitch.setVisibility(View.GONE);
        if (mBtnUndoEdit != null) mBtnUndoEdit.setVisibility(View.VISIBLE);
        if (mBtnRestoreAll != null) mBtnRestoreAll.setVisibility(View.VISIBLE);
        if (mBtnCloseTop != null) mBtnCloseTop.setText("返回");
        if (mBtnHideBoxes != null) {
            mBtnHideBoxes.setText("隐藏框");
            setRoundedColor(mBtnHideBoxes, "#00897B");
        }
        updateStatusHint();

        if (singleSelected != null) {
            openEditDialogForNode(singleSelected);
        } else {
            ToastUtil.show("🎨 改字模式（免注入）：点文字框无痕改/删，或用「框选改」精准圈选任意单字");
        }
    }

    private void exitEditModeToNormal() {
        if (mBoxesHidden) {
            toggleHideBoxes();
        }
        mEditMode = false;
        if (mNodesContainer != null) {
            mNodesContainer.setSwipeEnabled(true);
            mNodesContainer.setVisibility(View.VISIBLE);
        }
        if (mPatchLayerView != null) {
            mPatchLayerView.setInteractiveAddedBlocks(false);
        }
        if (mNormalBtnRow != null) mNormalBtnRow.setVisibility(View.VISIBLE);
        if (mEditBtnRow != null) mEditBtnRow.setVisibility(View.GONE);
        if (mBtnEditMode != null) mBtnEditMode.setVisibility(View.VISIBLE);
        if (mBtnOcrSwitch != null) mBtnOcrSwitch.setVisibility(View.VISIBLE);
        if (mBtnUndoEdit != null) mBtnUndoEdit.setVisibility(View.GONE);
        if (mBtnRestoreAll != null) mBtnRestoreAll.setVisibility(View.GONE);
        if (mBtnCloseTop != null) mBtnCloseTop.setText("关闭 ✕");
        updateStatusHint();
    }

    private void toggleHideBoxes() {
        mBoxesHidden = !mBoxesHidden;
        if (mBoxesHidden) {
            ToastUtil.cancelCurrent();
            if (mNodesContainer != null) mNodesContainer.setVisibility(View.INVISIBLE);
            if (mOcrBgScrim != null) mOcrBgScrim.setVisibility(View.GONE);
            if (mRootOverlay != null) mRootOverlay.setBackgroundColor(Color.TRANSPARENT);
            if (mPatchLayerView != null) mPatchLayerView.setShowOutlines(false);
            if (mBtnHideBoxes != null) {
                mBtnHideBoxes.setText("显示框");
                setRoundedColor(mBtnHideBoxes, "#FF8F00");
            }
        } else {
            if (mNodesContainer != null) mNodesContainer.setVisibility(View.VISIBLE);
            if (mOcrBgScrim != null && mIsOcrMode && mFrozenBgBitmap != null) {
                mOcrBgScrim.setVisibility(View.VISIBLE);
            }
            if (mRootOverlay != null) mRootOverlay.setBackgroundColor(Color.parseColor("#18000000"));
            if (mPatchLayerView != null) mPatchLayerView.setShowOutlines(true);
            if (mBtnHideBoxes != null) {
                mBtnHideBoxes.setText("隐藏框");
                setRoundedColor(mBtnHideBoxes, "#00897B");
            }
        }
        updateStatusHint();
    }

    private Bitmap getBestSampleBitmap() {
        if (mFrozenBgBitmap != null && !mFrozenBgBitmap.isRecycled()) return mFrozenBgBitmap;
        if (mSampleBgBitmap != null && !mSampleBgBitmap.isRecycled()) return mSampleBgBitmap;
        return null;
    }

    private Rect getViewRelativeRect(CopyNodeView nodeView) {
        return new Rect(nodeView.getLeft(), nodeView.getTop(), nodeView.getRight(), nodeView.getBottom());
    }

    private Rect getScreenRectForNode(CopyNodeView nodeView) {
        int[] loc = new int[2];
        nodeView.getLocationOnScreen(loc);
        return new Rect(loc[0], loc[1], loc[0] + nodeView.getWidth(), loc[1] + nodeView.getHeight());
    }

    private void openEditDialogForNode(final CopyNodeView nodeView) {
        if (nodeView == null || isFinishing() || isDestroyed()) return;
        if (getBestSampleBitmap() == null) {
            ensureSampleBitmapThen(() -> openEditDialogForNodeInternal(nodeView));
        } else {
            openEditDialogForNodeInternal(nodeView);
        }
    }

    private void openEditDialogForNodeInternal(final CopyNodeView nodeView) {
        if (nodeView == null || isFinishing() || isDestroyed()) return;
        final String nodeKey = nodeView.getNodeKey();
        final Rect viewRect = getViewRelativeRect(nodeView);
        final Bitmap sampleBmp = getBestSampleBitmap();
        final float density = getResources().getDisplayMetrics().density;
        final int vw = mPatchLayerView != null && mPatchLayerView.getWidth() > 0 ? mPatchLayerView.getWidth() : mScreenWidth;
        final int vh = mPatchLayerView != null && mPatchLayerView.getHeight() > 0 ? mPatchLayerView.getHeight() : mScreenHeight;

        TextPatch existingPatch = mPatchLayerView != null ? mPatchLayerView.findPatchById(nodeKey) : null;
        final TextPatch workPatch = existingPatch != null
                ? existingPatch.copy()
                : new TextPatch(nodeKey, viewRect, nodeView.getOriginalRichText(), nodeView.getRichText());
        if (existingPatch == null) {
            TextPatchStyleEstimator.estimateFromBitmap(sampleBmp, viewRect, vw, vh,
                    nodeView.getOriginalText(), density, mIsOcrMode || nodeView.isVisualTextVerified(), workPatch);
            attachNativeGlyphBankIfEligible(sampleBmp, viewRect, vw, vh, nodeView.getOriginalText(), workPatch);
            Map<Character, Bitmap> nodeSprites = nodeView.getInlineSprites();
            if (nodeSprites != null && !nodeSprites.isEmpty()) {
                workPatch.inlineSprites = new HashMap<>(nodeSprites);
            }
        } else if ((workPatch.inlineSprites == null || workPatch.inlineSprites.isEmpty())
                && nodeView.getInlineSprites() != null && !nodeView.getInlineSprites().isEmpty()) {
            workPatch.inlineSprites = new HashMap<>(nodeView.getInlineSprites());
        }

        // Zero-Vector Safe Default: ALWAYS default to 画面无痕覆盖 (zero injection, 100% HMA-OSS safe for enterprise/bank apps!)
        final boolean canTryLiveEdit = !mIsOcrMode && XposedEnableUtil.isEnable();
        final boolean[] useLiveEdit = new boolean[]{false};
        final int sampledTextColor = workPatch.textColor;
        final int sampledBgColor = workPatch.bgColor;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable dlgBg = new GradientDrawable();
        dlgBg.setColor(Color.parseColor("#1C2430"));
        dlgBg.setCornerRadius(dp(16));
        dlgBg.setStroke(dp(1), Color.parseColor("#44FFFFFF"));
        root.setBackground(dlgBg);

        // Header
        TextView titleTv = new TextView(this);
        titleTv.setText("🎨 画面无痕改字（免注入 · 不改原应用）");
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        titleTv.getPaint().setFakeBoldText(true);
        root.addView(titleTv);

        // Mode Toggle Pills (画面无痕覆盖 default & primary; 改原控件 strictly opt-in if Vector enabled)
        final LinearLayout visualStyleRow = new LinearLayout(this);
        final CheckBox cbHideViewOnDelete = new CheckBox(this);
        if (canTryLiveEdit) {
            LinearLayout modeRow = new LinearLayout(this);
            modeRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mrLp.topMargin = dp(8);
            modeRow.setLayoutParams(mrLp);

            final TextView btnModeVisual = makeSmallPillBtn("🎨 画面无痕覆盖(推荐)", "#FF8F00");
            final TextView btnModeLive = makeSmallPillBtn("⚡ 改原控件(需Vector)", "#37474F");
            btnModeVisual.setOnClickListener(v -> {
                useLiveEdit[0] = false;
                setRoundedColor(btnModeVisual, "#FF8F00");
                setRoundedColor(btnModeLive, "#37474F");
                cbHideViewOnDelete.setVisibility(View.GONE);
            });
            btnModeLive.setOnClickListener(v -> {
                useLiveEdit[0] = true;
                setRoundedColor(btnModeVisual, "#37474F");
                setRoundedColor(btnModeLive, "#00897B");
                cbHideViewOnDelete.setVisibility(View.VISIBLE);
            });
            modeRow.addView(btnModeVisual);
            modeRow.addView(btnModeLive);
            root.addView(modeRow);
        }

        // DefuSnap-inspired Before vs After live WYSIWYG preview strip!
        final Bitmap[] origPreviewBmp = new Bitmap[]{
                sampleBmp != null ? TextPatchStyleEstimator.cropOriginalPreview(sampleBmp, viewRect, vw, vh) : null
        };
        final Bitmap[] livePreviewBmp = new Bitmap[]{null};
        final ImageView ivLivePreview = new ImageView(this);
        if (origPreviewBmp[0] != null) {
            LinearLayout cmpRow = new LinearLayout(this);
            cmpRow.setOrientation(LinearLayout.HORIZONTAL);
            cmpRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
            crLp.topMargin = dp(8);
            cmpRow.setLayoutParams(crLp);

            cmpRow.addView(buildPreviewTile("原图", origPreviewBmp[0], null));
            cmpRow.addView(buildPreviewTile("实时预览", null, ivLivePreview));
            root.addView(cmpRow);
        }

        // Quick helper bar above EditText
        LinearLayout quickBar = new LinearLayout(this);
        quickBar.setOrientation(LinearLayout.HORIZONTAL);
        quickBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams qbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qbLp.topMargin = dp(6);
        quickBar.setLayoutParams(qbLp);

        final boolean hasTalkBackCue = !workPatch.ellipsizeOverflow
                && workPatch.lineStyles.size() <= 1
                && hasTalkBackVerbalWrapper(nodeView.getOriginalText());
        final boolean needVisualTextCheck = !mIsOcrMode
                && !nodeView.isVisualTextVerified()
                && (nodeView.isContentDescriptionOnly() || workPatch.visualTextMismatch || hasTalkBackCue)
                && existingPatch == null && sampleBmp != null && !sampleBmp.isRecycled();
        final String[] verifiedOrigRich = new String[]{nodeView.getOriginalRichText()};

        TextView origLabel = new TextView(this);
        origLabel.setTextColor(Color.parseColor("#90A4AE"));
        origLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        origLabel.setSingleLine(true);
        origLabel.setText(needVisualTextCheck
                ? "正在核对原图真实文字…"
                : TextPatchStyleEstimator.buildRichSpannable(
                        "原文：" + ellipsizeStr(nodeView.getOriginalRichText(), 18),
                        workPatch.inlineSprites, origLabel.getTextSize()));
        quickBar.addView(origLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnClearTxt = new TextView(this);
        btnClearTxt.setText("清空");
        btnClearTxt.setTextColor(Color.parseColor("#FFAB91"));
        btnClearTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnClearTxt.setPadding(dp(5), dp(2), dp(5), dp(2));
        quickBar.addView(btnClearTxt);

        final TextView btnFontStyle = new TextView(this);
        btnFontStyle.setText(fontStyleLabel(workPatch));
        btnFontStyle.setTextColor(Color.parseColor("#A5D6A7"));
        btnFontStyle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnFontStyle.setPadding(dp(5), dp(2), dp(5), dp(2));
        quickBar.addView(btnFontStyle);

        TextView btnTrimBox = new TextView(this);
        btnTrimBox.setText("调框");
        btnTrimBox.setTextColor(Color.parseColor("#FFD54F"));
        btnTrimBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnTrimBox.setPadding(dp(5), dp(2), dp(5), dp(2));
        quickBar.addView(btnTrimBox);

        TextView btnResetOrig = new TextView(this);
        btnResetOrig.setText("恢复");
        btnResetOrig.setTextColor(Color.parseColor("#81D4FA"));
        btnResetOrig.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnResetOrig.setPadding(dp(5), dp(2), dp(3), dp(2));
        quickBar.addView(btnResetOrig);

        final boolean hasExistingEdit = existingPatch != null || mF12EditedTexts.containsKey(nodeKey);
        final TextView btnRevertNative = new TextView(this);
        btnRevertNative.setText("还原");
        btnRevertNative.setTextColor(Color.parseColor("#FFD54F"));
        btnRevertNative.getPaint().setFakeBoldText(true);
        btnRevertNative.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnRevertNative.setPadding(dp(5), dp(2), dp(2), dp(2));
        btnRevertNative.setVisibility(hasExistingEdit ? View.VISIBLE : View.GONE);
        quickBar.addView(btnRevertNative);
        root.addView(quickBar);

        // Multi-line EditText
        final EditText et = new EditText(this);
        et.setTextColor(Color.WHITE);
        et.setHint("输入修改后的文字（留空即删除）");
        et.setHintTextColor(Color.parseColor("#78909C"));
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        et.setText(TextPatchStyleEstimator.buildRichSpannable(
                workPatch.newText, workPatch.inlineSprites, et.getTextSize()));
        et.setSelection(et.getText().length());
        et.setMinLines(2);
        et.setMaxLines(5);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setPadding(dp(10), dp(7), dp(10), dp(7));
        GradientDrawable etBg = new GradientDrawable();
        etBg.setColor(Color.parseColor("#263244"));
        etBg.setCornerRadius(dp(10));
        etBg.setStroke(dp(1), Color.parseColor("#5590CAF9"));
        et.setBackground(etBg);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etLp.topMargin = dp(4);
        root.addView(et, etLp);

        // Delete hide-bubble checkbox (for 原始文字修改)
        cbHideViewOnDelete.setText("删除时同时隐藏控件/气泡（避免留空背景）");
        cbHideViewOnDelete.setTextColor(Color.parseColor("#CFD8DC"));
        cbHideViewOnDelete.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        cbHideViewOnDelete.setChecked(Boolean.TRUE.equals(mF12HiddenViews.get(nodeKey)));
        cbHideViewOnDelete.setVisibility(!mIsOcrMode && useLiveEdit[0] ? View.VISIBLE : View.GONE);
        root.addView(cbHideViewOnDelete);

        // Live preview refresh lambda
        final Runnable refreshLivePreview = () -> {
            if (origPreviewBmp[0] == null) return;
            String curTxt = et.getText() != null ? et.getText().toString() : "";
            workPatch.newText = curTxt;
            workPatch.isDeleted = curTxt.isEmpty();
            Bitmap next = TextPatchStyleEstimator.renderPatchPreview(
                    getBestSampleBitmap(), workPatch, vw, vh, density);
            if (next != null) {
                ivLivePreview.setImageBitmap(next);
                if (livePreviewBmp[0] != null && !livePreviewBmp[0].isRecycled()) {
                    livePreviewBmp[0].recycle();
                }
                livePreviewBmp[0] = next;
            }
        };

        final boolean[] userTouchedText = new boolean[]{false};
        final boolean[] isProgrammaticFill = new boolean[]{false};
        btnClearTxt.setOnClickListener(v -> {
            userTouchedText[0] = true;
            et.setText("");
        });
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (!isProgrammaticFill[0]) userTouchedText[0] = true;
                refreshLivePreview.run();
            }
        });

        // Visual Style Bar: A- / size / A+ / 粗 / 距 / 左中右 / PS字色 / PS底色
        visualStyleRow.setOrientation(LinearLayout.HORIZONTAL);
        visualStyleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams vsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vsLp.topMargin = dp(8);
        visualStyleRow.setLayoutParams(vsLp);

        final TextView btnSizeDown = makeMiniStyleBtn("A-", "#37474F");
        final TextView tvSizeInfo = makeMiniStyleBtn(Math.round(workPatch.textSizePx / density) + "", "#263238");
        final TextView btnSizeUp = makeMiniStyleBtn("A+", "#37474F");
        final TextView btnBold = makeMiniStyleBtn("粗", workPatch.isBold ? "#1E88E5" : "#37474F");
        final TextView btnSpacing = makeMiniStyleBtn(spacingLabel(workPatch.letterSpacingEm), "#37474F");
        final TextView btnAlign = makeMiniStyleBtn(alignLabel(workPatch.alignment), "#37474F");
        final TextView btnTextCol = makeMiniStyleBtn("字色", "#37474F");
        final TextView btnBgCol = makeMiniStyleBtn("底色", "#37474F");
        styleColorChip(btnTextCol, workPatch.textColor);
        styleColorChip(btnBgCol, workPatch.transparentBg ? Color.TRANSPARENT : workPatch.bgColor);

        final boolean[] userModifiedStyle = new boolean[]{false};
        final AlertDialog[] dlgRef = new AlertDialog[1];

        btnResetOrig.setOnClickListener(v -> {
            userModifiedStyle[0] = false;
            workPatch.customBgOverride = false;
            workPatch.transparentBg = false;
            workPatch.userEditedTextColor = false;
            workPatch.userEditedBold = false;
            workPatch.userEditedFontStyle = false;
            workPatch.preferNativeGlyphs = true;
            workPatch.letterSpacingEm = 0f;
            String origPlainForEst = CopyNode.stripSpriteMarkers(verifiedOrigRich[0]);
            TextPatchStyleEstimator.estimateFromBitmap(getBestSampleBitmap(), viewRect, vw, vh,
                    origPlainForEst, density, mIsOcrMode || nodeView.isVisualTextVerified(), workPatch);
            attachNativeGlyphBankIfEligible(getBestSampleBitmap(), viewRect, vw, vh, origPlainForEst, workPatch);
            tvSizeInfo.setText(String.valueOf(Math.round(workPatch.textSizePx / density)));
            setRoundedColor(btnBold, workPatch.isBold ? "#1E88E5" : "#37474F");
            btnFontStyle.setText(fontStyleLabel(workPatch));
            btnSpacing.setText(spacingLabel(workPatch.letterSpacingEm));
            btnAlign.setText(alignLabel(workPatch.alignment));
            styleColorChip(btnTextCol, workPatch.textColor);
            styleColorChip(btnBgCol, workPatch.transparentBg ? Color.TRANSPARENT : workPatch.bgColor);
            if (workPatch.inlineSprites == null || workPatch.inlineSprites.isEmpty()) {
                Map<Character, Bitmap> origSprites = nodeView.getInlineSprites();
                workPatch.inlineSprites = (origSprites != null && !origSprites.isEmpty()) ? new HashMap<>(origSprites) : null;
            }
            isProgrammaticFill[0] = true;
            et.setText(TextPatchStyleEstimator.buildRichSpannable(
                    verifiedOrigRich[0], workPatch.inlineSprites, et.getTextSize()));
            et.setSelection(et.getText().length());
            isProgrammaticFill[0] = false;
            refreshLivePreview.run();
        });

        btnFontStyle.setOnClickListener(v -> {
            userModifiedStyle[0] = true;
            cycleFontStyleForPatch(workPatch);
            btnFontStyle.setText(fontStyleLabel(workPatch));
            if (workPatch.fontStyle == TextPatch.FONT_APP_NATIVE && !TextUtils.isEmpty(workPatch.appMatchedFontName)) {
                ToastUtil.show("当前字库：" + workPatch.appMatchedFontName);
            }
            refreshLivePreview.run();
        });
        btnSizeDown.setOnClickListener(v -> {
            userModifiedStyle[0] = true;
            workPatch.textSizePx = Math.max(9f * density, workPatch.textSizePx - 1f * density);
            tvSizeInfo.setText(String.valueOf(Math.round(workPatch.textSizePx / density)));
            refreshLivePreview.run();
        });
        btnSizeUp.setOnClickListener(v -> {
            userModifiedStyle[0] = true;
            workPatch.textSizePx = Math.min(96f * density, workPatch.textSizePx + 1f * density);
            tvSizeInfo.setText(String.valueOf(Math.round(workPatch.textSizePx / density)));
            refreshLivePreview.run();
        });
        btnBold.setOnClickListener(v -> {
            userModifiedStyle[0] = true;
            workPatch.isBold = !workPatch.isBold;
            workPatch.fontWeight = workPatch.isBold ? 700 : 400;
            workPatch.userEditedBold = true;
            setRoundedColor(btnBold, workPatch.isBold ? "#1E88E5" : "#37474F");
            btnFontStyle.setText(fontStyleLabel(workPatch));
            refreshLivePreview.run();
        });
        btnSpacing.setOnClickListener(v -> {
            userModifiedStyle[0] = true;
            workPatch.letterSpacingEm = nextLetterSpacing(workPatch.letterSpacingEm);
            btnSpacing.setText(spacingLabel(workPatch.letterSpacingEm));
            refreshLivePreview.run();
        });
        btnAlign.setOnClickListener(v -> {
            userModifiedStyle[0] = true;
            workPatch.alignment = (workPatch.alignment + 1) % 3;
            btnAlign.setText(alignLabel(workPatch.alignment));
            refreshLivePreview.run();
        });
        btnTextCol.setOnClickListener(v -> ProColorPickerDialog.show(
                CopyActivity.this, "🎨 选择文字颜色（支持色板 / 16进制 / 点屏取色）",
                workPatch.textColor, false, sampledTextColor, false, true,
                new ProColorPickerDialog.Callback() {
                    @Override
                    public void onColorPicked(int color, boolean isTransparent) {
                        userModifiedStyle[0] = true;
                        workPatch.textColor = color;
                        workPatch.userEditedTextColor = true;
                        styleColorChip(btnTextCol, color);
                        refreshLivePreview.run();
                    }

                    @Override
                    public void onRequestScreenEyedropper() {
                        launchScreenEyedropperForDialog(dlgRef[0], pickedColor -> {
                            userModifiedStyle[0] = true;
                            workPatch.textColor = pickedColor;
                            workPatch.userEditedTextColor = true;
                            styleColorChip(btnTextCol, pickedColor);
                            refreshLivePreview.run();
                        });
                    }
                }));
        btnBgCol.setOnClickListener(v -> ProColorPickerDialog.show(
                CopyActivity.this, "🎨 选择背景颜色（支持色板 / 16进制 / 点屏取色）",
                workPatch.bgColor, workPatch.transparentBg, sampledBgColor, true, true,
                new ProColorPickerDialog.Callback() {
                    @Override
                    public void onColorPicked(int color, boolean isTransparent) {
                        userModifiedStyle[0] = true;
                        workPatch.transparentBg = isTransparent;
                        if (!isTransparent) {
                            workPatch.bgColor = color;
                            workPatch.bgColorEnd = color;
                            workPatch.hasGradientBg = false;
                            workPatch.customBgOverride = (color != sampledBgColor);
                        }
                        styleColorChip(btnBgCol, isTransparent ? Color.TRANSPARENT : color);
                        refreshLivePreview.run();
                    }

                    @Override
                    public void onRequestScreenEyedropper() {
                        launchScreenEyedropperForDialog(dlgRef[0], pickedColor -> {
                            userModifiedStyle[0] = true;
                            workPatch.transparentBg = false;
                            workPatch.bgColor = pickedColor;
                            workPatch.bgColorEnd = pickedColor;
                            workPatch.hasGradientBg = false;
                            workPatch.customBgOverride = true;
                            styleColorChip(btnBgCol, pickedColor);
                            refreshLivePreview.run();
                        });
                    }
                }));

        visualStyleRow.addView(btnSizeDown);
        visualStyleRow.addView(tvSizeInfo);
        visualStyleRow.addView(btnSizeUp);
        visualStyleRow.addView(btnBold);
        visualStyleRow.addView(btnSpacing);
        visualStyleRow.addView(btnAlign);
        visualStyleRow.addView(btnTextCol);
        visualStyleRow.addView(btnBgCol);
        root.addView(visualStyleRow);

        // Action Buttons Row: [删除文字] [取消] [应用修改]
        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arLp.topMargin = dp(12);
        actRow.setLayoutParams(arLp);

        TextView btnDelete = makeDockBtn("删除文字", "#E53935");
        TextView btnCancel = makeDockBtn("取消", "#546E7A");
        TextView btnApply = makeDockBtn("应用修改", "#00897B");
        actRow.addView(btnDelete);
        actRow.addView(btnCancel);
        actRow.addView(btnApply);
        root.addView(actRow);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(root)
                .setCancelable(true)
                .create();
        dlgRef[0] = dialog;
        dialog.setOnDismissListener(d -> {
            if (origPreviewBmp[0] != null && !origPreviewBmp[0].isRecycled()) {
                origPreviewBmp[0].recycle();
                origPreviewBmp[0] = null;
            }
            if (livePreviewBmp[0] != null && !livePreviewBmp[0].isRecycled()) {
                livePreviewBmp[0].recycle();
                livePreviewBmp[0] = null;
            }
        });
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }

        btnRevertNative.setOnClickListener(v -> {
            dialog.dismiss();
            revertSingleNodeToOriginal(nodeView);
        });
        btnTrimBox.setOnClickListener(v -> {
            dialog.dismiss();
            startFreehandBoxEdit(new Rect(viewRect));
        });
        btnCancel.setOnClickListener(v -> dialog.dismiss());
        btnDelete.setOnClickListener(v -> {
            dialog.dismiss();
            workPatch.newText = "";
            workPatch.isDeleted = true;
            if (useLiveEdit[0]) {
                dispatchF12Edit(nodeView, "delete", "", cbHideViewOnDelete.isChecked(), workPatch);
            } else {
                applyVisualPatchWithSampling(nodeView, workPatch, true);
            }
        });
        btnApply.setOnClickListener(v -> {
            String newText = et.getText() != null ? et.getText().toString() : "";
            dialog.dismiss();
            // If user restored exact original text without custom styling, remove overlay patch -> 100% untouched original pixels!
            if (!useLiveEdit[0] && !userModifiedStyle[0]
                    && (TextUtils.equals(newText, verifiedOrigRich[0])
                            || TextUtils.equals(newText, nodeView.getOriginalRichText()))) {
                revertSingleNodeToOriginal(nodeView);
                return;
            }
            boolean isDelete = newText.isEmpty();
            workPatch.newText = newText;
            workPatch.isDeleted = isDelete;
            if (useLiveEdit[0]) {
                String cleanForLive = CopyNode.stripSpriteMarkers(newText);
                dispatchF12Edit(nodeView, isDelete ? "delete" : "modify", cleanForLive,
                        isDelete && cbHideViewOnDelete.isChecked(), workPatch);
            } else {
                applyVisualPatchWithSampling(nodeView, workPatch, true);
            }
        });

        // For TalkBack / contentDescription / spoofed Accessibility widgets (e.g. Alipay "1,400.64" reporting
        // "总资产：1400.64元"), run direct REC_ONLY tight-crop recognition (~20ms on idle OCR thread!)
        if (needVisualTextCheck) {
            cancelPendingGapFill();
            final Bitmap verifyCrop = TextPatchStyleEstimator.cropOriginalPreview(sampleBmp, viewRect, vw, vh);
            final boolean isSingleLineCrop = workPatch.lineStyles.size() <= 1;
            if (verifyCrop != null && !verifyCrop.isRecycled()) {
                OfflineOcrEngine.recognizeTightCrop(verifyCrop, workPatch.bgColor, isSingleLineCrop,
                        new OfflineOcrEngine.BoxCallback() {
                            @Override
                            public void onSuccess(ArrayList<CopyNode> nodes, String fullText) {
                                if (!verifyCrop.isRecycled()) verifyCrop.recycle();
                                if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                                Map<Character, Bitmap> mergedSprites = new HashMap<>();
                                String richClean = mergeRichTextFromNodes(nodes, fullText, mergedSprites);
                                String plainClean = CopyNode.stripSpriteMarkers(richClean).trim();
                                boolean shouldAdopt = !TextUtils.isEmpty(plainClean)
                                        && shouldAdoptVisualOcrOverAccessibility(
                                                nodeView.getOriginalText(), plainClean,
                                                nodeView.isContentDescriptionOnly(), workPatch.visualTextMismatch);
                                if (shouldAdopt) {
                                    verifiedOrigRich[0] = richClean;
                                    workPatch.origText = richClean;
                                    nodeView.cacheVerifiedVisualText(richClean, mergedSprites);
                                    if (!mergedSprites.isEmpty()) {
                                        workPatch.inlineSprites = mergedSprites;
                                    }
                                    origLabel.setText(TextPatchStyleEstimator.buildRichSpannable(
                                            "原文：" + ellipsizeStr(richClean, 18),
                                            workPatch.inlineSprites, origLabel.getTextSize()));
                                    if (!userModifiedStyle[0]) {
                                        TextPatchStyleEstimator.estimateFromBitmap(getBestSampleBitmap(),
                                                viewRect, vw, vh, plainClean, density, true, workPatch);
                                        attachNativeGlyphBankIfEligible(getBestSampleBitmap(),
                                                viewRect, vw, vh, plainClean, workPatch);
                                        tvSizeInfo.setText(String.valueOf(Math.round(workPatch.textSizePx / density)));
                                        setRoundedColor(btnBold, workPatch.isBold ? "#1E88E5" : "#37474F");
                                        btnFontStyle.setText(fontStyleLabel(workPatch));
                                        btnAlign.setText(alignLabel(workPatch.alignment));
                                        styleColorChip(btnTextCol, workPatch.textColor);
                                        styleColorChip(btnBgCol, workPatch.transparentBg ? Color.TRANSPARENT : workPatch.bgColor);
                                    }
                                    if (!userTouchedText[0]) {
                                        isProgrammaticFill[0] = true;
                                        et.setText(TextPatchStyleEstimator.buildRichSpannable(
                                                richClean, workPatch.inlineSprites, et.getTextSize()));
                                        et.setSelection(et.getText().length());
                                        isProgrammaticFill[0] = false;
                                    }
                                    refreshLivePreview.run();
                                } else {
                                    origLabel.setText("原文：" + ellipsizeStr(nodeView.getOriginalRichText(), 18));
                                    refreshLivePreview.run();
                                }
                            }

                            @Override
                            public void onError(Throwable throwable) {
                                if (!verifyCrop.isRecycled()) verifyCrop.recycle();
                                if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                                origLabel.setText("原文：" + ellipsizeStr(nodeView.getOriginalRichText(), 18));
                                refreshLivePreview.run();
                            }
                        });
            } else {
                origLabel.setText("原文：" + ellipsizeStr(nodeView.getOriginalRichText(), 18));
                refreshLivePreview.run();
            }
        } else {
            refreshLivePreview.run();
        }
        dialog.show();
    }

    private void revertSingleNodeToOriginal(CopyNodeView nodeView) {
        if (nodeView == null) return;
        String nodeKey = nodeView.getNodeKey();
        boolean hadVisual = mPatchLayerView != null && mPatchLayerView.findPatchById(nodeKey) != null;
        boolean hadF12 = mF12EditedTexts.containsKey(nodeKey);
        if (!hadVisual && !hadF12) return;
        if (hadVisual) {
            TextPatch prev = mPatchLayerView.findPatchById(nodeKey);
            mUndoStack.add(new EditUndoRecord(EditUndoRecord.TYPE_VISUAL_PATCH, nodeKey,
                    getScreenRectForNode(nodeView), nodeView.getOriginalText(), nodeView.getText(),
                    hadF12, prev, null));
            mPatchLayerView.removePatchById(nodeKey);
        }
        if (hadF12) {
            long reqId = sEditReqSeq.incrementAndGet();
            Rect sr = getScreenRectForNode(nodeView);
            sendEditBroadcastDirect(reqId, mSourcePackage, "restore", nodeView.getOriginalText(), nodeView.getOriginalText(), false, sr);
            sendEditViaShellAsync(reqId, mSourcePackage, "restore", nodeView.getOriginalText(), nodeView.getOriginalText(), false, sr);
            mF12EditedTexts.remove(nodeKey);
            mF12HiddenViews.remove(nodeKey);
        }
        nodeView.setEditedText(nodeView.getOriginalRichText());
        nodeView.setEditState(CopyNodeView.EDIT_STATE_NONE);
        updateStatusHint();
        ToastUtil.show("已还原为原图原始效果");
    }

    /**
     * DefuSnap-style Freehand Box-Select Edit ("✂️ 框选改"):
     * Drag ANY rectangle around ANY single word, number, subtitle, or image region — works 100% offline
     * with ZERO Accessibility/Vector dependency and auto-recognizes the cropped region via PP-OCRv6!
     */
    private void startFreehandBoxEdit() {
        startFreehandBoxEdit(null);
    }

    private void startFreehandBoxEdit(final Rect referenceBox) {
        if (isFinishing() || isDestroyed() || mRootOverlay == null) return;
        final int prevTopVis = mTopPill != null ? mTopPill.getVisibility() : View.VISIBLE;
        final int prevBotVis = mBottomDock != null ? mBottomDock.getVisibility() : View.VISIBLE;
        final int prevNodesVis = mNodesContainer != null ? mNodesContainer.getVisibility() : View.VISIBLE;

        if (mTopPill != null) mTopPill.setVisibility(View.INVISIBLE);
        if (mBottomDock != null) mBottomDock.setVisibility(View.INVISIBLE);
        if (mNodesContainer != null) mNodesContainer.setVisibility(View.INVISIBLE);
        if (mOcrBgScrim != null) mOcrBgScrim.setVisibility(View.GONE);
        if (mRootOverlay != null) mRootOverlay.setBackgroundColor(Color.TRANSPARENT);
        if (mPatchLayerView != null) mPatchLayerView.setShowOutlines(false);

        ensureSampleBitmapThen(() -> {
            Bitmap bmp = getBestSampleBitmap();
            if (bmp == null || bmp.isRecycled() || mRootOverlay == null) {
                restoreOverlayChromeAfterGrab(prevTopVis, prevBotVis, prevNodesVis);
                ToastUtil.show("无法获取当前画面，请重试");
                return;
            }
            if (mFreehandSelectView == null) {
                mFreehandSelectView = new FreehandBoxSelectView(CopyActivity.this);
                mRootOverlay.addView(mFreehandSelectView, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            mFreehandSelectView.bringToFront();
            mFreehandSelectView.start(referenceBox, new FreehandBoxSelectView.OnBoxSelectedListener() {
                @Override
                public void onBoxSelected(Rect viewRect) {
                    restoreOverlayChromeAfterGrab(prevTopVis, prevBotVis, prevNodesVis);
                    if (viewRect == null || viewRect.width() < dp(8) || viewRect.height() < dp(8)) {
                        return;
                    }
                    final int vw = mPatchLayerView != null && mPatchLayerView.getWidth() > 0
                            ? mPatchLayerView.getWidth() : mScreenWidth;
                    final int vh = mPatchLayerView != null && mPatchLayerView.getHeight() > 0
                            ? mPatchLayerView.getHeight() : mScreenHeight;
                    final float density = getResources().getDisplayMetrics().density;
                    String id = "freehand_" + System.currentTimeMillis() + "_" + sEditReqSeq.incrementAndGet();
                    TextPatch patch = new TextPatch(id, viewRect, "", "");
                    patch.isAddedBlock = false;
                    TextPatchStyleEstimator.estimateFromBitmap(getBestSampleBitmap(), viewRect, vw, vh,
                            "", density, true, patch);

                    // Crop STRICTLY within viewRect (recognizeTightCrop adds clean bgColor padding internally!)
                    // so trimming off '¥' or '>' NEVER steals neighboring symbols back into OCR!
                    Bitmap ocrCrop = TextPatchStyleEstimator.cropOriginalPreview(
                            getBestSampleBitmap(), viewRect, vw, vh);
                    openFreehandEditDialog(patch, true, ocrCrop);
                }

                @Override
                public void onCancelled() {
                    restoreOverlayChromeAfterGrab(prevTopVis, prevBotVis, prevNodesVis);
                }
            });
        });
    }

    private void openFreehandEditDialog(final TextPatch existingOrNew, final boolean isNew, final Bitmap ocrCropForAutoFill) {
        if (existingOrNew == null || isFinishing() || isDestroyed()) {
            if (ocrCropForAutoFill != null && !ocrCropForAutoFill.isRecycled()) ocrCropForAutoFill.recycle();
            return;
        }
        final float density = getResources().getDisplayMetrics().density;
        final int vw = mPatchLayerView != null && mPatchLayerView.getWidth() > 0 ? mPatchLayerView.getWidth() : mScreenWidth;
        final int vh = mPatchLayerView != null && mPatchLayerView.getHeight() > 0 ? mPatchLayerView.getHeight() : mScreenHeight;
        final Bitmap sampleBmp = getBestSampleBitmap();
        final TextPatch workPatch = existingOrNew.copy();
        final int sampledTextColor = workPatch.textColor;
        final int sampledBgColor = workPatch.bgColor;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable dlgBg = new GradientDrawable();
        dlgBg.setColor(Color.parseColor("#1C2430"));
        dlgBg.setCornerRadius(dp(16));
        dlgBg.setStroke(dp(1), Color.parseColor("#44FFFFFF"));
        root.setBackground(dlgBg);

        TextView titleTv = new TextView(this);
        titleTv.setText(isNew ? "✂️ 精准框选改字（免注入 · 原生排版匹配）" : "✏️ 编辑框选区域");
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        titleTv.getPaint().setFakeBoldText(true);
        root.addView(titleTv);

        final Bitmap[] origPreviewBmp = new Bitmap[]{
                sampleBmp != null ? TextPatchStyleEstimator.cropOriginalPreview(sampleBmp, workPatch.screenRect, vw, vh) : null
        };
        final Bitmap[] livePreviewBmp = new Bitmap[]{null};
        final ImageView ivLivePreview = new ImageView(this);
        if (origPreviewBmp[0] != null) {
            LinearLayout cmpRow = new LinearLayout(this);
            cmpRow.setOrientation(LinearLayout.HORIZONTAL);
            cmpRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
            crLp.topMargin = dp(8);
            cmpRow.setLayoutParams(crLp);
            cmpRow.addView(buildPreviewTile("原图", origPreviewBmp[0], null));
            cmpRow.addView(buildPreviewTile("实时预览", null, ivLivePreview));
            root.addView(cmpRow);
        }

        LinearLayout quickBar = new LinearLayout(this);
        quickBar.setOrientation(LinearLayout.HORIZONTAL);
        quickBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams qbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qbLp.topMargin = dp(6);
        quickBar.setLayoutParams(qbLp);

        final TextView statusLabel = new TextView(this);
        statusLabel.setTextColor(Color.parseColor("#90A4AE"));
        statusLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        statusLabel.setSingleLine(true);
        statusLabel.setText(ocrCropForAutoFill != null
                ? "正在离线识别框内文字…"
                : TextPatchStyleEstimator.buildRichSpannable(
                        "原文：" + ellipsizeStr(workPatch.origText, 18),
                        workPatch.inlineSprites, statusLabel.getTextSize()));
        quickBar.addView(statusLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnClearTxt = new TextView(this);
        btnClearTxt.setText("清空");
        btnClearTxt.setTextColor(Color.parseColor("#FFAB91"));
        btnClearTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnClearTxt.setPadding(dp(8), dp(2), dp(6), dp(2));
        quickBar.addView(btnClearTxt);

        final TextView btnFontStyle = new TextView(this);
        btnFontStyle.setText(fontStyleLabel(workPatch));
        btnFontStyle.setTextColor(Color.parseColor("#A5D6A7"));
        btnFontStyle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnFontStyle.setPadding(dp(6), dp(2), dp(6), dp(2));
        quickBar.addView(btnFontStyle);

        TextView btnTrimBoxFh = new TextView(this);
        btnTrimBoxFh.setText("调框");
        btnTrimBoxFh.setTextColor(Color.parseColor("#FFD54F"));
        btnTrimBoxFh.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnTrimBoxFh.setPadding(dp(6), dp(2), dp(4), dp(2));
        quickBar.addView(btnTrimBoxFh);
        root.addView(quickBar);

        final EditText et = new EditText(this);
        et.setTextColor(Color.WHITE);
        et.setHint(ocrCropForAutoFill != null ? "正在识别原文字，也可直接输入（留空即擦除）" : "输入修改后的文字（留空即擦除）");
        et.setHintTextColor(Color.parseColor("#78909C"));
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        et.setText(TextPatchStyleEstimator.buildRichSpannable(
                workPatch.newText, workPatch.inlineSprites, et.getTextSize()));
        et.setSelection(et.getText().length());
        et.setMinLines(2);
        et.setMaxLines(4);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setPadding(dp(10), dp(7), dp(10), dp(7));
        GradientDrawable etBg = new GradientDrawable();
        etBg.setColor(Color.parseColor("#263244"));
        etBg.setCornerRadius(dp(10));
        etBg.setStroke(dp(1), Color.parseColor("#55FFB300"));
        et.setBackground(etBg);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etLp.topMargin = dp(4);
        root.addView(et, etLp);

        final boolean[] userTouchedText = new boolean[]{false};
        final boolean[] isProgrammaticFill = new boolean[]{false};
        final Runnable refreshLivePreview = () -> {
            if (origPreviewBmp[0] == null) return;
            String curTxt = et.getText() != null ? et.getText().toString() : "";
            workPatch.newText = curTxt;
            workPatch.isDeleted = curTxt.isEmpty();
            Bitmap next = TextPatchStyleEstimator.renderPatchPreview(
                    getBestSampleBitmap(), workPatch, vw, vh, density);
            if (next != null) {
                ivLivePreview.setImageBitmap(next);
                if (livePreviewBmp[0] != null && !livePreviewBmp[0].isRecycled()) {
                    livePreviewBmp[0].recycle();
                }
                livePreviewBmp[0] = next;
            }
        };

        btnClearTxt.setOnClickListener(v -> {
            userTouchedText[0] = true;
            et.setText("");
        });
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (!isProgrammaticFill[0]) userTouchedText[0] = true;
                refreshLivePreview.run();
            }
        });

        LinearLayout styleRow = new LinearLayout(this);
        styleRow.setOrientation(LinearLayout.HORIZONTAL);
        styleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams vsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vsLp.topMargin = dp(8);
        styleRow.setLayoutParams(vsLp);

        final TextView btnSizeDown = makeMiniStyleBtn("A-", "#37474F");
        final TextView tvSizeInfo = makeMiniStyleBtn(Math.round(workPatch.textSizePx / density) + "", "#263238");
        final TextView btnSizeUp = makeMiniStyleBtn("A+", "#37474F");
        final TextView btnBold = makeMiniStyleBtn("粗", workPatch.isBold ? "#1E88E5" : "#37474F");
        final TextView btnSpacing = makeMiniStyleBtn(spacingLabel(workPatch.letterSpacingEm), "#37474F");
        final TextView btnAlign = makeMiniStyleBtn(alignLabel(workPatch.alignment), "#37474F");
        final TextView btnTextCol = makeMiniStyleBtn("字色", "#37474F");
        final TextView btnBgCol = makeMiniStyleBtn("底色", "#37474F");
        styleColorChip(btnTextCol, workPatch.textColor);
        styleColorChip(btnBgCol, workPatch.transparentBg ? Color.TRANSPARENT : workPatch.bgColor);

        final boolean[] userModifiedStyle = new boolean[]{false};
        final AlertDialog[] dlgRef = new AlertDialog[1];

        btnFontStyle.setOnClickListener(v -> {
            userModifiedStyle[0] = true;
            cycleFontStyleForPatch(workPatch);
            btnFontStyle.setText(fontStyleLabel(workPatch));
            if (workPatch.fontStyle == TextPatch.FONT_APP_NATIVE && !TextUtils.isEmpty(workPatch.appMatchedFontName)) {
                ToastUtil.show("当前字库：" + workPatch.appMatchedFontName);
            }
            refreshLivePreview.run();
        });
        btnSizeDown.setOnClickListener(v -> {
            userModifiedStyle[0] = true;
            workPatch.textSizePx = Math.max(9f * density, workPatch.textSizePx - 1f * density);
            tvSizeInfo.setText(String.valueOf(Math.round(workPatch.textSizePx / density)));
            refreshLivePreview.run();
        });
        btnSizeUp.setOnClickListener(v -> {
            userModifiedStyle[0] = true;
            workPatch.textSizePx = Math.min(96f * density, workPatch.textSizePx + 1f * density);
            tvSizeInfo.setText(String.valueOf(Math.round(workPatch.textSizePx / density)));
            refreshLivePreview.run();
        });
        btnBold.setOnClickListener(v -> {
            userModifiedStyle[0] = true;
            workPatch.isBold = !workPatch.isBold;
            workPatch.fontWeight = workPatch.isBold ? 700 : 400;
            workPatch.userEditedBold = true;
            setRoundedColor(btnBold, workPatch.isBold ? "#1E88E5" : "#37474F");
            btnFontStyle.setText(fontStyleLabel(workPatch));
            refreshLivePreview.run();
        });
        btnSpacing.setOnClickListener(v -> {
            userModifiedStyle[0] = true;
            workPatch.letterSpacingEm = nextLetterSpacing(workPatch.letterSpacingEm);
            btnSpacing.setText(spacingLabel(workPatch.letterSpacingEm));
            refreshLivePreview.run();
        });
        btnAlign.setOnClickListener(v -> {
            userModifiedStyle[0] = true;
            workPatch.alignment = (workPatch.alignment + 1) % 3;
            btnAlign.setText(alignLabel(workPatch.alignment));
            refreshLivePreview.run();
        });
        btnTextCol.setOnClickListener(v -> ProColorPickerDialog.show(
                CopyActivity.this, "🎨 选择文字颜色（支持色板 / 16进制 / 点屏取色）",
                workPatch.textColor, false, sampledTextColor, false, true,
                new ProColorPickerDialog.Callback() {
                    @Override
                    public void onColorPicked(int color, boolean isTransparent) {
                        userModifiedStyle[0] = true;
                        workPatch.textColor = color;
                        workPatch.userEditedTextColor = true;
                        styleColorChip(btnTextCol, color);
                        refreshLivePreview.run();
                    }

                    @Override
                    public void onRequestScreenEyedropper() {
                        launchScreenEyedropperForDialog(dlgRef[0], pickedColor -> {
                            userModifiedStyle[0] = true;
                            workPatch.textColor = pickedColor;
                            workPatch.userEditedTextColor = true;
                            styleColorChip(btnTextCol, pickedColor);
                            refreshLivePreview.run();
                        });
                    }
                }));
        btnBgCol.setOnClickListener(v -> ProColorPickerDialog.show(
                CopyActivity.this, "🎨 选择背景颜色（支持色板 / 16进制 / 点屏取色）",
                workPatch.bgColor, workPatch.transparentBg, sampledBgColor, true, true,
                new ProColorPickerDialog.Callback() {
                    @Override
                    public void onColorPicked(int color, boolean isTransparent) {
                        userModifiedStyle[0] = true;
                        workPatch.transparentBg = isTransparent;
                        if (!isTransparent) {
                            workPatch.bgColor = color;
                            workPatch.bgColorEnd = color;
                            workPatch.hasGradientBg = false;
                            workPatch.customBgOverride = (color != sampledBgColor);
                        }
                        styleColorChip(btnBgCol, isTransparent ? Color.TRANSPARENT : color);
                        refreshLivePreview.run();
                    }

                    @Override
                    public void onRequestScreenEyedropper() {
                        launchScreenEyedropperForDialog(dlgRef[0], pickedColor -> {
                            userModifiedStyle[0] = true;
                            workPatch.transparentBg = false;
                            workPatch.bgColor = pickedColor;
                            workPatch.bgColorEnd = pickedColor;
                            workPatch.hasGradientBg = false;
                            workPatch.customBgOverride = true;
                            styleColorChip(btnBgCol, pickedColor);
                            refreshLivePreview.run();
                        });
                    }
                }));

        styleRow.addView(btnSizeDown);
        styleRow.addView(tvSizeInfo);
        styleRow.addView(btnSizeUp);
        styleRow.addView(btnBold);
        styleRow.addView(btnSpacing);
        styleRow.addView(btnAlign);
        styleRow.addView(btnTextCol);
        styleRow.addView(btnBgCol);
        root.addView(styleRow);

        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arLp.topMargin = dp(12);
        actRow.setLayoutParams(arLp);

        TextView btnDelete = makeDockBtn("删除文字", "#E53935");
        TextView btnMid = makeDockBtn(isNew ? "取消" : "还原此块", "#546E7A");
        TextView btnApply = makeDockBtn("应用修改", "#00897B");
        actRow.addView(btnDelete);
        actRow.addView(btnMid);
        actRow.addView(btnApply);
        root.addView(actRow);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(root)
                .setCancelable(true)
                .create();
        dlgRef[0] = dialog;
        dialog.setOnDismissListener(d -> {
            if (origPreviewBmp[0] != null && !origPreviewBmp[0].isRecycled()) {
                origPreviewBmp[0].recycle();
                origPreviewBmp[0] = null;
            }
            if (livePreviewBmp[0] != null && !livePreviewBmp[0].isRecycled()) {
                livePreviewBmp[0].recycle();
                livePreviewBmp[0] = null;
            }
        });
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }

        btnTrimBoxFh.setOnClickListener(v -> {
            dialog.dismiss();
            startFreehandBoxEdit(new Rect(workPatch.screenRect));
        });
        btnMid.setOnClickListener(v -> {
            dialog.dismiss();
            if (!isNew && mPatchLayerView != null) {
                mUndoStack.add(new EditUndoRecord(EditUndoRecord.TYPE_ADDED_BLOCK, null, null,
                        "", "", false, existingOrNew, existingOrNew.id));
                mPatchLayerView.removePatchById(existingOrNew.id);
                updateStatusHint();
            }
        });
        btnDelete.setOnClickListener(v -> {
            dialog.dismiss();
            workPatch.newText = "";
            workPatch.isDeleted = true;
            if (mPatchLayerView != null) {
                mUndoStack.add(new EditUndoRecord(EditUndoRecord.TYPE_ADDED_BLOCK, null, null,
                        "", "", false, isNew ? null : existingOrNew, workPatch.id));
                mPatchLayerView.putOrReplacePatch(workPatch);
                updateStatusHint();
            }
        });
        btnApply.setOnClickListener(v -> {
            String txt = et.getText() != null ? et.getText().toString() : "";
            dialog.dismiss();
            workPatch.newText = txt;
            workPatch.isDeleted = txt.isEmpty();
            if (mPatchLayerView != null) {
                mUndoStack.add(new EditUndoRecord(EditUndoRecord.TYPE_ADDED_BLOCK, null, null,
                        "", "", false, isNew ? null : existingOrNew, workPatch.id));
                mPatchLayerView.putOrReplacePatch(workPatch);
                updateStatusHint();
            }
        });

        // Fast non-blocking PP-OCRv6 tight-crop pre-fill (padded + REC_ONLY fallback + inline sprites!)
        if (ocrCropForAutoFill != null && !ocrCropForAutoFill.isRecycled()) {
            OfflineOcrEngine.recognizeTightCrop(ocrCropForAutoFill, workPatch.bgColor,
                    workPatch.lineStyles.size() <= 1,
                    new OfflineOcrEngine.BoxCallback() {
                        @Override
                        public void onSuccess(ArrayList<CopyNode> nodes, String fullText) {
                            if (!ocrCropForAutoFill.isRecycled()) ocrCropForAutoFill.recycle();
                            if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                            Map<Character, Bitmap> mergedSprites = new HashMap<>();
                            String richClean = mergeRichTextFromNodes(nodes, fullText, mergedSprites);
                            String plainClean = CopyNode.stripSpriteMarkers(richClean).trim();
                            workPatch.origText = richClean;
                            if (!mergedSprites.isEmpty()) {
                                workPatch.inlineSprites = mergedSprites;
                            }
                            statusLabel.setText(TextUtils.isEmpty(richClean)
                                    ? "未检测到框内文字，可直接输入"
                                    : TextPatchStyleEstimator.buildRichSpannable(
                                            "已识别：" + ellipsizeStr(richClean, 18),
                                            workPatch.inlineSprites, statusLabel.getTextSize()));
                            if (!TextUtils.isEmpty(richClean)) {
                                // Re-calibrate font size with exact CJK/Latin character hint!
                                if (!workPatch.userEditedTextColor && !workPatch.userEditedBold) {
                                    TextPatchStyleEstimator.estimateFromBitmap(getBestSampleBitmap(),
                                            workPatch.screenRect, vw, vh, plainClean, density, true, workPatch);
                                    attachNativeGlyphBankIfEligible(getBestSampleBitmap(),
                                            workPatch.screenRect, vw, vh, plainClean, workPatch);
                                    tvSizeInfo.setText(String.valueOf(Math.round(workPatch.textSizePx / density)));
                                    setRoundedColor(btnBold, workPatch.isBold ? "#1E88E5" : "#37474F");
                                    btnFontStyle.setText(fontStyleLabel(workPatch));
                                    btnAlign.setText(alignLabel(workPatch.alignment));
                                    styleColorChip(btnTextCol, workPatch.textColor);
                                    styleColorChip(btnBgCol, workPatch.transparentBg ? Color.TRANSPARENT : workPatch.bgColor);
                                }
                                if (!userTouchedText[0]) {
                                    isProgrammaticFill[0] = true;
                                    et.setText(TextPatchStyleEstimator.buildRichSpannable(
                                            richClean, workPatch.inlineSprites, et.getTextSize()));
                                    et.setSelection(et.getText().length());
                                    isProgrammaticFill[0] = false;
                                }
                            }
                            refreshLivePreview.run();
                        }

                        @Override
                        public void onError(Throwable throwable) {
                            if (!ocrCropForAutoFill.isRecycled()) ocrCropForAutoFill.recycle();
                            if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                            statusLabel.setText("可直接输入新文字，或留空擦除框内区域");
                        }
                    });
        }

        refreshLivePreview.run();
        dialog.show();
    }

    private void openAddOrEditAddedBlockDialog(final TextPatch existing) {
        if (isFinishing() || isDestroyed()) return;
        final float density = getResources().getDisplayMetrics().density;
        final boolean isNew = (existing == null);
        final TextPatch workPatch;
        if (isNew) {
            int cw = mPatchLayerView != null && mPatchLayerView.getWidth() > 0 ? mPatchLayerView.getWidth() : mScreenWidth;
            int ch = mPatchLayerView != null && mPatchLayerView.getHeight() > 0 ? mPatchLayerView.getHeight() : mScreenHeight;
            int bw = Math.min(dp(220), Math.round(cw * 0.58f));
            int bh = dp(44);
            int l = Math.max(dp(16), (cw - bw) / 2);
            int t = Math.max(mStatusBarInset + dp(80), Math.round(ch * 0.42f));
            workPatch = new TextPatch("added_" + System.currentTimeMillis() + "_" + sEditReqSeq.incrementAndGet(),
                    new Rect(l, t, l + bw, t + bh), "", "");
            workPatch.isAddedBlock = true;
            workPatch.transparentBg = true;
            workPatch.bgColor = Color.WHITE;
            workPatch.textColor = Color.parseColor("#1F2329");
            workPatch.textSizePx = 16f * density;
            workPatch.alignment = TextPatch.ALIGN_LEFT;
            workPatch.padLeftPx = dp(6);
            workPatch.padRightPx = dp(6);
            Bitmap bmp = getBestSampleBitmap();
            if (bmp != null && !bmp.isRecycled()) {
                try {
                    int px = Math.max(0, Math.min(bmp.getWidth() - 1, Math.round((l + bw / 2f) * bmp.getWidth() / (float) cw)));
                    int py = Math.max(0, Math.min(bmp.getHeight() - 1, Math.round((t + bh / 2f) * bmp.getHeight() / (float) ch)));
                    int bgPix = bmp.getPixel(px, py);
                    int lum = (Color.red(bgPix) * 30 + Color.green(bgPix) * 59 + Color.blue(bgPix) * 11) / 100;
                    workPatch.textColor = lum >= 135 ? Color.parseColor("#1F2329") : Color.WHITE;
                    workPatch.bgColor = bgPix;
                } catch (Throwable ignored) {
                }
            }
        } else {
            workPatch = existing.copy();
        }
        final int initTextCol = workPatch.textColor;
        final int initBgCol = workPatch.bgColor;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable dlgBg = new GradientDrawable();
        dlgBg.setColor(Color.parseColor("#1C2430"));
        dlgBg.setCornerRadius(dp(16));
        dlgBg.setStroke(dp(1), Color.parseColor("#44FFFFFF"));
        root.setBackground(dlgBg);

        TextView titleTv = new TextView(this);
        titleTv.setText(isNew ? "✨ 新增文字块（添加后可单指拖动位置）" : "✏️ 编辑新增文字块");
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        titleTv.getPaint().setFakeBoldText(true);
        root.addView(titleTv);

        final EditText et = new EditText(this);
        et.setText(workPatch.newText);
        et.setSelection(et.getText().length());
        et.setTextColor(Color.WHITE);
        et.setHint("输入要新增显示的文字…");
        et.setHintTextColor(Color.parseColor("#78909C"));
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        et.setMinLines(2);
        et.setMaxLines(5);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable etBg = new GradientDrawable();
        etBg.setColor(Color.parseColor("#263244"));
        etBg.setCornerRadius(dp(10));
        etBg.setStroke(dp(1), Color.parseColor("#55CE93D8"));
        et.setBackground(etBg);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etLp.topMargin = dp(8);
        root.addView(et, etLp);

        LinearLayout styleRow = new LinearLayout(this);
        styleRow.setOrientation(LinearLayout.HORIZONTAL);
        styleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srLp.topMargin = dp(8);
        styleRow.setLayoutParams(srLp);

        final TextView btnSizeDown = makeMiniStyleBtn("A-", "#37474F");
        final TextView tvSizeInfo = makeMiniStyleBtn(Math.round(workPatch.textSizePx / density) + "", "#263238");
        final TextView btnSizeUp = makeMiniStyleBtn("A+", "#37474F");
        final TextView btnBold = makeMiniStyleBtn("粗", workPatch.isBold ? "#1E88E5" : "#37474F");
        final TextView btnSpacing = makeMiniStyleBtn(spacingLabel(workPatch.letterSpacingEm), "#37474F");
        final TextView btnAlign = makeMiniStyleBtn(alignLabel(workPatch.alignment), "#37474F");
        final TextView btnTextCol = makeMiniStyleBtn("字色", "#37474F");
        final TextView btnBgCol = makeMiniStyleBtn("底色", "#37474F");
        styleColorChip(btnTextCol, workPatch.textColor);
        styleColorChip(btnBgCol, workPatch.transparentBg ? Color.TRANSPARENT : workPatch.bgColor);

        final AlertDialog[] dlgRef = new AlertDialog[1];

        btnSizeDown.setOnClickListener(v -> {
            workPatch.textSizePx = Math.max(10f * density, workPatch.textSizePx - 1f * density);
            tvSizeInfo.setText(String.valueOf(Math.round(workPatch.textSizePx / density)));
        });
        btnSizeUp.setOnClickListener(v -> {
            workPatch.textSizePx = Math.min(96f * density, workPatch.textSizePx + 1f * density);
            tvSizeInfo.setText(String.valueOf(Math.round(workPatch.textSizePx / density)));
        });
        btnBold.setOnClickListener(v -> {
            workPatch.isBold = !workPatch.isBold;
            workPatch.fontWeight = workPatch.isBold ? 700 : 400;
            setRoundedColor(btnBold, workPatch.isBold ? "#1E88E5" : "#37474F");
        });
        btnSpacing.setOnClickListener(v -> {
            workPatch.letterSpacingEm = nextLetterSpacing(workPatch.letterSpacingEm);
            btnSpacing.setText(spacingLabel(workPatch.letterSpacingEm));
        });
        btnAlign.setOnClickListener(v -> {
            workPatch.alignment = (workPatch.alignment + 1) % 3;
            btnAlign.setText(alignLabel(workPatch.alignment));
        });
        btnTextCol.setOnClickListener(v -> ProColorPickerDialog.show(
                CopyActivity.this, "🎨 选择新增文字颜色",
                workPatch.textColor, false, initTextCol, false, true,
                new ProColorPickerDialog.Callback() {
                    @Override
                    public void onColorPicked(int color, boolean isTransparent) {
                        workPatch.textColor = color;
                        styleColorChip(btnTextCol, color);
                    }

                    @Override
                    public void onRequestScreenEyedropper() {
                        launchScreenEyedropperForDialog(dlgRef[0], pickedColor -> {
                            workPatch.textColor = pickedColor;
                            styleColorChip(btnTextCol, pickedColor);
                        });
                    }
                }));
        btnBgCol.setOnClickListener(v -> ProColorPickerDialog.show(
                CopyActivity.this, "🎨 选择背景颜色",
                workPatch.bgColor, workPatch.transparentBg, initBgCol, true, true,
                new ProColorPickerDialog.Callback() {
                    @Override
                    public void onColorPicked(int color, boolean isTransparent) {
                        workPatch.transparentBg = isTransparent;
                        if (!isTransparent) {
                            workPatch.bgColor = color;
                            workPatch.bgColorEnd = color;
                            workPatch.hasGradientBg = false;
                            workPatch.customBgOverride = true;
                        }
                        styleColorChip(btnBgCol, isTransparent ? Color.TRANSPARENT : color);
                    }

                    @Override
                    public void onRequestScreenEyedropper() {
                        launchScreenEyedropperForDialog(dlgRef[0], pickedColor -> {
                            workPatch.transparentBg = false;
                            workPatch.bgColor = pickedColor;
                            workPatch.bgColorEnd = pickedColor;
                            workPatch.hasGradientBg = false;
                            workPatch.customBgOverride = true;
                            styleColorChip(btnBgCol, pickedColor);
                        });
                    }
                }));
        styleRow.addView(btnSizeDown);
        styleRow.addView(tvSizeInfo);
        styleRow.addView(btnSizeUp);
        styleRow.addView(btnBold);
        styleRow.addView(btnSpacing);
        styleRow.addView(btnAlign);
        styleRow.addView(btnTextCol);
        styleRow.addView(btnBgCol);
        root.addView(styleRow);

        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arLp.topMargin = dp(12);
        actRow.setLayoutParams(arLp);

        TextView btnDelete = makeDockBtn(isNew ? "取消" : "删除该项", isNew ? "#546E7A" : "#E53935");
        TextView btnConfirm = makeDockBtn(isNew ? "添加到画面" : "保存修改", "#7E57C2");
        actRow.addView(btnDelete);
        actRow.addView(btnConfirm);
        root.addView(actRow);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(root)
                .setCancelable(true)
                .create();
        dlgRef[0] = dialog;
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }

        btnDelete.setOnClickListener(v -> {
            dialog.dismiss();
            if (!isNew && mPatchLayerView != null) {
                mUndoStack.add(new EditUndoRecord(EditUndoRecord.TYPE_ADDED_BLOCK, null, null,
                        "", "", false, existing, existing.id));
                mPatchLayerView.removePatchById(existing.id);
                updateStatusHint();
            }
        });
        btnConfirm.setOnClickListener(v -> {
            String txt = et.getText() != null ? et.getText().toString() : "";
            if (TextUtils.isEmpty(txt.trim())) {
                ToastUtil.show("请输入要新增的文字");
                return;
            }
            dialog.dismiss();
            workPatch.newText = txt;
            workPatch.isDeleted = false;
            android.text.TextPaint measurePaint = new android.text.TextPaint();
            measurePaint.setTextSize(workPatch.textSizePx);
            measurePaint.setFakeBoldText(workPatch.isBold);
            if (Math.abs(workPatch.letterSpacingEm) > 0.001f) {
                measurePaint.setLetterSpacing(workPatch.letterSpacingEm);
            }
            String[] lines = txt.split("\n");
            float maxLineW = 0f;
            for (String line : lines) {
                maxLineW = Math.max(maxLineW, measurePaint.measureText(line));
            }
            int maxAllowedW = Math.max(dp(120), Math.round(mScreenWidth * 0.86f));
            int desiredW = Math.max(dp(56), Math.min(maxAllowedW, Math.round(maxLineW + workPatch.padLeftPx + workPatch.padRightPx + dp(12))));
            int lineCountEst = Math.max(lines.length, (int) Math.ceil((maxLineW + 4f) / Math.max(40f, desiredW - dp(12))));
            int desiredH = Math.max(dp(34), Math.round(lineCountEst * workPatch.textSizePx * 1.32f + dp(10)));
            int left = Math.min(workPatch.screenRect.left, Math.max(0, mScreenWidth - desiredW));
            int top = Math.min(workPatch.screenRect.top, Math.max(0, mScreenHeight - desiredH));
            workPatch.screenRect.set(left, top, left + desiredW, top + desiredH);

            if (mPatchLayerView != null) {
                mUndoStack.add(new EditUndoRecord(EditUndoRecord.TYPE_ADDED_BLOCK, null, null,
                        "", "", false, isNew ? null : existing, workPatch.id));
                mPatchLayerView.putOrReplacePatch(workPatch);
                updateStatusHint();
                if (isNew) {
                    ToastUtil.show("已添加文字：单指可自由拖动位置，点击可再次编辑");
                }
            }
        });
        dialog.show();
    }

    private LinearLayout buildPreviewTile(String label, Bitmap staticBmp, ImageView externalIv) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(4), dp(3), dp(4), dp(3));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#263244"));
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), Color.parseColor("#33FFFFFF"));
        box.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        lp.leftMargin = dp(3);
        lp.rightMargin = dp(3);
        box.setLayoutParams(lp);

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.parseColor("#90A4AE"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        box.addView(tv);

        ImageView iv = externalIv != null ? externalIv : new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (staticBmp != null) iv.setImageBitmap(staticBmp);
        box.addView(iv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return box;
    }

    private interface OnEyedropperColor {
        void onPicked(int color);
    }

    private void launchScreenEyedropperForDialog(final AlertDialog parentDialog, final OnEyedropperColor onPicked) {
        if (parentDialog != null) parentDialog.hide();
        final int prevTopVis = mTopPill != null ? mTopPill.getVisibility() : View.VISIBLE;
        final int prevBotVis = mBottomDock != null ? mBottomDock.getVisibility() : View.VISIBLE;
        final int prevNodesVis = mNodesContainer != null ? mNodesContainer.getVisibility() : View.VISIBLE;
        if (mTopPill != null) mTopPill.setVisibility(View.INVISIBLE);
        if (mBottomDock != null) mBottomDock.setVisibility(View.INVISIBLE);
        if (mNodesContainer != null) mNodesContainer.setVisibility(View.INVISIBLE);
        if (mOcrBgScrim != null) mOcrBgScrim.setVisibility(View.GONE);
        if (mRootOverlay != null) mRootOverlay.setBackgroundColor(Color.TRANSPARENT);
        if (mPatchLayerView != null) mPatchLayerView.setShowOutlines(false);

        ensureSampleBitmapThen(() -> {
            Bitmap bmp = getBestSampleBitmap();
            if (bmp == null || bmp.isRecycled() || mRootOverlay == null) {
                restoreOverlayChromeAfterGrab(prevTopVis, prevBotVis, prevNodesVis);
                if (parentDialog != null && !isFinishing()) parentDialog.show();
                ToastUtil.show("无法获取屏幕画面进行取色");
                return;
            }
            if (mEyedropperView == null) {
                mEyedropperView = new ScreenEyedropperOverlayView(CopyActivity.this);
                mRootOverlay.addView(mEyedropperView, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            mEyedropperView.bringToFront();
            mEyedropperView.start(bmp, new ScreenEyedropperOverlayView.OnPickListener() {
                @Override
                public void onColorPicked(int color) {
                    restoreOverlayChromeAfterGrab(prevTopVis, prevBotVis, prevNodesVis);
                    if (onPicked != null) onPicked.onPicked(color);
                    if (parentDialog != null && !isFinishing()) parentDialog.show();
                }

                @Override
                public void onCancelled() {
                    restoreOverlayChromeAfterGrab(prevTopVis, prevBotVis, prevNodesVis);
                    if (parentDialog != null && !isFinishing()) parentDialog.show();
                }
            });
        });
    }

    private void dispatchF12Edit(final CopyNodeView nodeView, final String action, final String newText,
                                 final boolean hideView, final TextPatch fallbackPatchTemplate) {
        final long reqId = sEditReqSeq.incrementAndGet();
        final String nodeKey = nodeView.getNodeKey();
        final Rect screenRect = getScreenRectForNode(nodeView);
        final String prevText = nodeView.getText();
        final boolean prevWasF12 = mF12EditedTexts.containsKey(nodeKey);
        final TextPatch prevVisualPatch = mPatchLayerView != null ? mPatchLayerView.findPatchById(nodeKey) : null;
        final String origText = nodeView.getOriginalText();
        final String safeNew = newText == null ? "" : newText;

        // Wave 2 backup (160ms): if direct broadcast was throttled by ColorOS/HMA-OSS, fire UID 0/2000 `am broadcast`!
        final Runnable wave2Shell = () -> {
            if (!mPendingF12Requests.containsKey(reqId)) return;
            sendEditViaShellAsync(reqId, mSourcePackage, action, origText, safeNew, hideView, screenRect);
        };
        final Runnable timeout = () -> handleF12EditAck(reqId, false, "响应超时，已切换画面无痕覆盖");
        PendingF12Request pending = new PendingF12Request(
                reqId, nodeView, action, origText, prevText,
                prevWasF12, prevVisualPatch == null ? null : prevVisualPatch.copy(),
                safeNew, hideView, fallbackPatchTemplate.copy(), wave2Shell, timeout);
        mPendingF12Requests.put(reqId, pending);
        mUiHandler.postDelayed(wave2Shell, 160L);
        mUiHandler.postDelayed(timeout, 900L);

        // Wave 1 (0ms): Explicit-package foreground broadcast (delivers in < 3ms on Android 14-17!)
        sendEditBroadcastDirect(reqId, mSourcePackage, action, origText, safeNew, hideView, screenRect);
    }

    private void sendEditBroadcastDirect(long reqId, String targetPkg, String action,
                                         String origText, String newText, boolean hideView, Rect screenRect) {
        try {
            Intent intent = new Intent(ConstantUtil.XPOSED_EDIT_TEXT_BROADCAST);
            intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND | Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            if (!TextUtils.isEmpty(targetPkg)) {
                intent.setPackage(targetPkg);
                intent.putExtra(ConstantUtil.EXTRA_EDIT_TARGET_PKG, targetPkg);
            }
            intent.putExtra(ConstantUtil.EXTRA_EDIT_REQ_ID, reqId);
            intent.putExtra(ConstantUtil.EXTRA_EDIT_ACTION, action);
            intent.putExtra(ConstantUtil.EXTRA_EDIT_ORIG_TEXT, origText == null ? "" : origText);
            intent.putExtra(ConstantUtil.EXTRA_EDIT_ORIG_TEXT_B64, b64Utf8(origText));
            intent.putExtra(ConstantUtil.EXTRA_EDIT_NEW_TEXT, newText == null ? "" : newText);
            intent.putExtra(ConstantUtil.EXTRA_EDIT_NEW_TEXT_B64, b64Utf8(newText));
            intent.putExtra(ConstantUtil.EXTRA_EDIT_HIDE_VIEW, hideView);
            if (screenRect != null) {
                intent.putExtra(ConstantUtil.EXTRA_EDIT_LEFT, screenRect.left);
                intent.putExtra(ConstantUtil.EXTRA_EDIT_TOP, screenRect.top);
                intent.putExtra(ConstantUtil.EXTRA_EDIT_RIGHT, screenRect.right);
                intent.putExtra(ConstantUtil.EXTRA_EDIT_BOTTOM, screenRect.bottom);
            }
            sendBroadcast(intent);
        } catch (Throwable ignored) {
        }
    }

    private void sendEditViaShellAsync(final long reqId, final String targetPkg, final String action,
                                       final String origText, final String newText, final boolean hideView,
                                       final Rect screenRect) {
        if (!ShizukuBridge.isPermissionGranted()) return;
        new Thread(() -> {
            try {
                StringBuilder cmd = new StringBuilder();
                cmd.append("am broadcast -a ").append(ConstantUtil.XPOSED_EDIT_TEXT_BROADCAST)
                        .append(" -f 0x10000000");
                if (!TextUtils.isEmpty(targetPkg)) {
                    String safePkg = targetPkg.replace("'", "");
                    cmd.append(" -p '").append(safePkg).append("'")
                            .append(" --es ").append(ConstantUtil.EXTRA_EDIT_TARGET_PKG)
                            .append(" '").append(safePkg).append("'");
                }
                cmd.append(" --el ").append(ConstantUtil.EXTRA_EDIT_REQ_ID).append(" ").append(reqId)
                        .append(" --es ").append(ConstantUtil.EXTRA_EDIT_ACTION).append(" '").append(action).append("'")
                        .append(" --es ").append(ConstantUtil.EXTRA_EDIT_ORIG_TEXT_B64).append(" '").append(b64Utf8(origText)).append("'")
                        .append(" --es ").append(ConstantUtil.EXTRA_EDIT_NEW_TEXT_B64).append(" '").append(b64Utf8(newText)).append("'")
                        .append(" --ez ").append(ConstantUtil.EXTRA_EDIT_HIDE_VIEW).append(" ").append(hideView ? "true" : "false");
                if (screenRect != null) {
                    cmd.append(" --ei ").append(ConstantUtil.EXTRA_EDIT_LEFT).append(" ").append(screenRect.left)
                            .append(" --ei ").append(ConstantUtil.EXTRA_EDIT_TOP).append(" ").append(screenRect.top)
                            .append(" --ei ").append(ConstantUtil.EXTRA_EDIT_RIGHT).append(" ").append(screenRect.right)
                            .append(" --ei ").append(ConstantUtil.EXTRA_EDIT_BOTTOM).append(" ").append(screenRect.bottom);
                }
                ShizukuBridge.runShellForText(cmd.toString());
            } catch (Throwable ignored) {
            }
        }, "BigBang-LiveEditShell").start();
    }

    private static String b64Utf8(String s) {
        return Base64.encodeToString((s == null ? "" : s).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private void handleF12EditAck(long reqId, boolean success, String method) {
        PendingF12Request req = mPendingF12Requests.remove(reqId);
        if (req == null) return;
        if (req.wave2ShellRunnable != null) {
            mUiHandler.removeCallbacks(req.wave2ShellRunnable);
        }
        if (req.timeoutRunnable != null) {
            mUiHandler.removeCallbacks(req.timeoutRunnable);
        }
        if (isFinishing() || isDestroyed()) return;

        CopyNodeView nv = req.nodeView;
        String nodeKey = nv.getNodeKey();
        if (success) {
            if (mPatchLayerView != null) {
                mPatchLayerView.removePatchById(nodeKey);
            }
            mF12EditedTexts.put(nodeKey, req.newText == null ? "" : req.newText);
            if ("delete".equals(req.action) && req.hideView) {
                mF12HiddenViews.put(nodeKey, Boolean.TRUE);
            } else {
                mF12HiddenViews.remove(nodeKey);
            }
            nv.setEditedText(req.newText == null ? "" : req.newText);
            nv.setEditState(CopyNodeView.EDIT_STATE_F12);
            mUndoStack.add(new EditUndoRecord(EditUndoRecord.TYPE_F12, nodeKey, getScreenRectForNode(nv),
                    req.origText, req.prevText, req.prevWasF12, req.prevVisualPatch, null));
            updateStatusHint();
            ToastUtil.show("⚡ " + (TextUtils.isEmpty(method) ? "原始文字修改成功" : method) + "（关闭后仍保留显示）");
        } else {
            applyVisualPatchWithSampling(nv, req.fallbackPatchTemplate, true);
            ToastUtil.show("当前控件不支持直接改原字，已自动切换画面无痕覆盖");
        }
    }

    private void applyVisualPatchWithSampling(final CopyNodeView nodeView, final TextPatch patch,
                                              final boolean pushUndo) {
        if (nodeView == null || patch == null || mPatchLayerView == null) return;
        final String nodeKey = nodeView.getNodeKey();
        final Bitmap bmp = getBestSampleBitmap();
        if (bmp == null) {
            // Grab a clean live frame once so color/font/gradient estimation is pixel-accurate!
            ensureSampleBitmapThen(() -> {
                Bitmap fresh = getBestSampleBitmap();
                if (fresh != null) {
                    int vw = mPatchLayerView.getWidth() > 0 ? mPatchLayerView.getWidth() : mScreenWidth;
                    int vh = mPatchLayerView.getHeight() > 0 ? mPatchLayerView.getHeight() : mScreenHeight;
                    TextPatchStyleEstimator.estimateFromBitmap(fresh, patch.screenRect, vw, vh,
                            nodeView.getOriginalText(), getResources().getDisplayMetrics().density,
                            mIsOcrMode || nodeView.isVisualTextVerified(), patch);
                }
                commitVisualPatch(nodeView, nodeKey, patch, pushUndo);
            });
            return;
        }
        commitVisualPatch(nodeView, nodeKey, patch, pushUndo);
    }

    private void commitVisualPatch(CopyNodeView nodeView, String nodeKey, TextPatch patch, boolean pushUndo) {
        if (mPatchLayerView == null || isFinishing() || isDestroyed()) return;
        TextPatch prevPatch = mPatchLayerView.findPatchById(nodeKey);
        if (pushUndo) {
            mUndoStack.add(new EditUndoRecord(EditUndoRecord.TYPE_VISUAL_PATCH, nodeKey,
                    getScreenRectForNode(nodeView), nodeView.getOriginalRichText(), nodeView.getRichText(),
                    mF12EditedTexts.containsKey(nodeKey), prevPatch, null));
        }
        mF12EditedTexts.remove(nodeKey);
        mPatchLayerView.putOrReplacePatch(patch);
        nodeView.setEditedText(patch.isDeleted ? "" : patch.newText);
        nodeView.setEditState(CopyNodeView.EDIT_STATE_VISUAL);
        updateStatusHint();
    }

    private void ensureSampleBitmapThen(final Runnable onReady) {
        if (getBestSampleBitmap() != null) {
            onReady.run();
            return;
        }
        final int prevTopVis = mTopPill != null ? mTopPill.getVisibility() : View.GONE;
        final int prevBotVis = mBottomDock != null ? mBottomDock.getVisibility() : View.GONE;
        final int prevNodesVis = mNodesContainer != null ? mNodesContainer.getVisibility() : View.VISIBLE;
        if (mTopPill != null) mTopPill.setVisibility(View.INVISIBLE);
        if (mBottomDock != null) mBottomDock.setVisibility(View.INVISIBLE);
        if (mNodesContainer != null) mNodesContainer.setVisibility(View.INVISIBLE);
        if (mRootOverlay != null) mRootOverlay.setBackgroundColor(Color.TRANSPARENT);

        mUiHandler.postDelayed(() -> BigBangMonitorService.captureCleanScreenAsync(
                new BigBangMonitorService.BitmapCaptureCallback() {
                    @Override
                    public void onCaptured(Bitmap bitmap) {
                        mUiHandler.post(() -> {
                            restoreOverlayChromeAfterGrab(prevTopVis, prevBotVis, prevNodesVis);
                            if (mSampleBgBitmap != null && !mSampleBgBitmap.isRecycled()) {
                                mSampleBgBitmap.recycle();
                            }
                            mSampleBgBitmap = bitmap;
                            if (!isFinishing() && !isDestroyed()) {
                                onReady.run();
                            }
                        });
                    }

                    @Override
                    public void onFailed(String reason) {
                        mUiHandler.post(() -> {
                            restoreOverlayChromeAfterGrab(prevTopVis, prevBotVis, prevNodesVis);
                            if (!isFinishing() && !isDestroyed()) {
                                onReady.run();
                            }
                        });
                    }
                }), 110);
    }

    private void restoreOverlayChromeAfterGrab(int prevTopVis, int prevBotVis, int prevNodesVis) {
        if (mTopPill != null) mTopPill.setVisibility(prevTopVis);
        if (mBottomDock != null) mBottomDock.setVisibility(prevBotVis);
        if (mNodesContainer != null) mNodesContainer.setVisibility(mBoxesHidden ? View.INVISIBLE : prevNodesVis);
        if (mRootOverlay != null) {
            mRootOverlay.setBackgroundColor(mBoxesHidden ? Color.TRANSPARENT : Color.parseColor("#18000000"));
        }
        if (mOcrBgScrim != null && mIsOcrMode && mFrozenBgBitmap != null && !mBoxesHidden) {
            mOcrBgScrim.setVisibility(View.VISIBLE);
        }
        if (mPatchLayerView != null) {
            mPatchLayerView.setShowOutlines(!mBoxesHidden);
        }
    }

    private void undoLastEdit() {
        if (mUndoStack.isEmpty()) {
            ToastUtil.show("没有可撤回的修改");
            return;
        }
        EditUndoRecord rec = mUndoStack.remove(mUndoStack.size() - 1);
        if (rec.type == EditUndoRecord.TYPE_ADDED_BLOCK) {
            if (mPatchLayerView != null) {
                if (rec.prevPatch != null) {
                    mPatchLayerView.putOrReplacePatch(rec.prevPatch);
                } else {
                    mPatchLayerView.removePatchById(rec.addedPatchId);
                }
            }
        } else if (rec.type == EditUndoRecord.TYPE_VISUAL_PATCH) {
            if (mPatchLayerView != null) {
                if (rec.prevPatch != null) {
                    mPatchLayerView.putOrReplacePatch(rec.prevPatch);
                } else {
                    mPatchLayerView.removePatchById(rec.nodeKey);
                }
            }
            CopyNodeView nv = mNodeViewByKey.get(rec.nodeKey);
            if (nv != null) {
                nv.setEditedText(rec.prevText);
                nv.setEditState(rec.prevPatch != null ? CopyNodeView.EDIT_STATE_VISUAL
                        : (rec.prevWasF12 ? CopyNodeView.EDIT_STATE_F12 : CopyNodeView.EDIT_STATE_NONE));
            }
        } else if (rec.type == EditUndoRecord.TYPE_F12) {
            long undoReqId = sEditReqSeq.incrementAndGet();
            String undoAct = rec.prevWasF12 ? "modify" : "restore";
            sendEditBroadcastDirect(undoReqId, mSourcePackage, undoAct, rec.origText, rec.prevText, false, rec.screenRect);
            sendEditViaShellAsync(undoReqId, mSourcePackage, undoAct, rec.origText, rec.prevText, false, rec.screenRect);
            if (!rec.prevWasF12) {
                mF12EditedTexts.remove(rec.nodeKey);
                mF12HiddenViews.remove(rec.nodeKey);
            } else {
                mF12EditedTexts.put(rec.nodeKey, rec.prevText);
            }
            CopyNodeView nv = mNodeViewByKey.get(rec.nodeKey);
            if (nv != null) {
                nv.setEditedText(rec.prevText);
                nv.setEditState(rec.prevWasF12 ? CopyNodeView.EDIT_STATE_F12 : CopyNodeView.EDIT_STATE_NONE);
            }
        }
        updateStatusHint();
        ToastUtil.show("已撤回上一步修改");
    }

    private void restoreAllEdits() {
        boolean hadF12 = !mF12EditedTexts.isEmpty();
        boolean hadVisual = mPatchLayerView != null && mPatchLayerView.hasAnyPatches();
        if (!hadF12 && !hadVisual) {
            ToastUtil.show("当前无任何修改");
            return;
        }
        if (hadF12) {
            long restoreReqId = sEditReqSeq.incrementAndGet();
            sendEditBroadcastDirect(restoreReqId, mSourcePackage, "restore_all", "", "", false, null);
            sendEditViaShellAsync(restoreReqId, mSourcePackage, "restore_all", "", "", false, null);
        }
        mF12EditedTexts.clear();
        mF12HiddenViews.clear();
        mUndoStack.clear();
        if (mPatchLayerView != null) {
            mPatchLayerView.clearAllPatches();
        }
        for (CopyNodeView nv : mRenderedViews) {
            if (nv != null) {
                nv.setEditedText(nv.getOriginalRichText());
                nv.setEditState(CopyNodeView.EDIT_STATE_NONE);
            }
        }
        updateStatusHint();
        ToastUtil.show("已全部还原为原始文字");
    }

    private void saveCleanEditedScreenshot() {
        if (mSavingCleanShot) return;
        mSavingCleanShot = true;

        final int f12Count = mF12EditedTexts.size();
        final List<TextPatch> patches = mPatchLayerView != null
                ? mPatchLayerView.getPatchesSnapshot() : new ArrayList<>();
        final String summary = "无痕改字截图（共改 " + (f12Count + patches.size()) + " 处）";
        final int viewW = mPatchLayerView != null && mPatchLayerView.getWidth() > 0
                ? mPatchLayerView.getWidth() : mScreenWidth;
        final int viewH = mPatchLayerView != null && mPatchLayerView.getHeight() > 0
                ? mPatchLayerView.getHeight() : mScreenHeight;
        final float density = getResources().getDisplayMetrics().density;

        // ONLY composite from mFrozenBgBitmap in OCR mode (which was captured AFTER hiding floating ball for 280ms!).
        // In Node mode, ALWAYS take a live clean capture with floating ball, edge sidebar, boxes & toolbars hidden!
        if (mIsOcrMode && f12Count == 0 && mFrozenBgBitmap != null && !mFrozenBgBitmap.isRecycled()) {
            final Bitmap ocrBase = mFrozenBgBitmap;
            ToastUtil.show("正在合成无痕高清图…");
            new Thread(() -> {
                Bitmap merged = null;
                String savedName = null;
                try {
                    merged = TextPatchStyleEstimator.compositeFullResolution(ocrBase, patches, viewW, viewH, density);
                    if (merged != null) {
                        savedName = TextPatchStyleEstimator.saveToGalleryAndVault(
                                getApplicationContext(), merged, mSourcePackage, summary);
                    }
                } finally {
                    if (merged != null && !merged.isRecycled()) merged.recycle();
                }
                final String finalName = savedName;
                mUiHandler.post(() -> {
                    mSavingCleanShot = false;
                    if (finalName != null) {
                        ToastUtil.show("✅ 已无痕保存至相册 Pictures/WanNengFenCi（" + finalName + "）");
                    } else {
                        ToastUtil.show("保存失败，请检查相册存储权限");
                    }
                });
            }, "BigBang-SaveCleanEdit").start();
            return;
        }

        // Clean Live Capture Path: hides CopyActivity chrome + floating ball/sidebar completely before grabbing!
        final int prevTopVis = mTopPill != null ? mTopPill.getVisibility() : View.VISIBLE;
        final int prevBotVis = mBottomDock != null ? mBottomDock.getVisibility() : View.VISIBLE;
        final int prevNodesVis = mNodesContainer != null ? mNodesContainer.getVisibility() : View.VISIBLE;

        ToastUtil.enterCaptureQuietWindow();
        ArcTipViewController.getInstance().setTemporarilyHidden(true);
        if (mTopPill != null) mTopPill.setVisibility(View.INVISIBLE);
        if (mBottomDock != null) mBottomDock.setVisibility(View.INVISIBLE);
        if (mNodesContainer != null) mNodesContainer.setVisibility(View.INVISIBLE);
        if (mOcrBgScrim != null) mOcrBgScrim.setVisibility(View.GONE);
        if (mRootOverlay != null) mRootOverlay.setBackgroundColor(Color.TRANSPARENT);
        if (mPatchLayerView != null) mPatchLayerView.setShowOutlines(false);

        mUiHandler.postDelayed(() -> BigBangMonitorService.captureCleanScreenAsync(
                new BigBangMonitorService.BitmapCaptureCallback() {
                    @Override
                    public void onCaptured(final Bitmap captured) {
                        mUiHandler.post(() -> restoreOverlayChromeAfterGrab(prevTopVis, prevBotVis, prevNodesVis));
                        new Thread(() -> {
                            String savedName = null;
                            try {
                                if (captured != null && !captured.isRecycled()) {
                                    savedName = TextPatchStyleEstimator.saveToGalleryAndVault(
                                            getApplicationContext(), captured, mSourcePackage, summary);
                                }
                            } finally {
                                if (captured != null && !captured.isRecycled()) captured.recycle();
                            }
                            final String finalName = savedName;
                            mUiHandler.post(() -> {
                                mSavingCleanShot = false;
                                if (finalName != null) {
                                    ToastUtil.show("✅ 已无痕保存至相册 Pictures/WanNengFenCi（" + finalName + "）");
                                } else {
                                    ToastUtil.show("无痕截图保存失败");
                                }
                            });
                        }, "BigBang-SaveLiveF12").start();
                    }

                    @Override
                    public void onFailed(final String reason) {
                        mUiHandler.post(() -> {
                            restoreOverlayChromeAfterGrab(prevTopVis, prevBotVis, prevNodesVis);
                            mSavingCleanShot = false;
                            ToastUtil.show("截屏失败（" + reason + "），可先点「隐藏框」再用系统截屏");
                        });
                    }
                }), 180);
    }

    private TextView makeSmallPillBtn(String text, String colorHex) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(6), dp(8), dp(6));
        setRoundedColor(tv, colorHex);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(3);
        lp.rightMargin = dp(3);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView makeMiniStyleBtn(String text, String colorHex) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(4), dp(6), dp(4), dp(6));
        setRoundedColor(tv, colorHex);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(2);
        lp.rightMargin = dp(2);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void styleColorChip(TextView tv, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(8));
        if (color == Color.TRANSPARENT) {
            d.setColor(Color.parseColor("#37474F"));
            d.setStroke(dp(1), Color.parseColor("#AAFFFFFF"));
            tv.setText("透明");
            tv.setTextColor(Color.WHITE);
        } else {
            d.setColor(color);
            d.setStroke(dp(1), Color.parseColor("#88FFFFFF"));
            int lum = (Color.red(color) * 30 + Color.green(color) * 59 + Color.blue(color) * 11) / 100;
            tv.setTextColor(lum >= 145 ? Color.parseColor("#111111") : Color.WHITE);
            if ("透明".equals(tv.getText().toString())) {
                tv.setText("底色");
            }
        }
        tv.setBackground(d);
    }

    private static String alignLabel(int alignment) {
        if (alignment == TextPatch.ALIGN_CENTER) return "中";
        if (alignment == TextPatch.ALIGN_RIGHT) return "右";
        return "左";
    }

    private static float nextLetterSpacing(float cur) {
        if (cur < -0.02f) return 0f;
        if (cur < 0.02f) return 0.05f;
        if (cur < 0.08f) return 0.12f;
        return -0.04f;
    }

    private void attachNativeGlyphBankIfEligible(Bitmap sampleBmp, Rect viewRect, int vw, int vh,
                                                 String plainText, TextPatch patch) {
        if (sampleBmp == null || sampleBmp.isRecycled() || viewRect == null || patch == null) return;
        if (patch.ellipsizeOverflow || patch.visualTextMismatch) return;
        List<CopyNode> peerNodes = new ArrayList<>(mRenderedViews.size());
        for (int i = 0; i < mRenderedViews.size(); i++) {
            CopyNodeView nv = mRenderedViews.get(i);
            if (nv == null) continue;
            peerNodes.add(new CopyNode(getViewRelativeRect(nv), nv.getOriginalText()));
        }
        NativeGlyphBank bank = NativeGlyphBank.buildWithPeerHarvest(
                sampleBmp, viewRect, vw, vh, plainText, peerNodes, patch);
        patch.nativeGlyphBank = bank;
        if (bank != null) {
            patch.preferNativeGlyphs = true;
            List<AppFontResolver.LoadedAppFont> appFonts = AppFontResolver.getFontsForPackage(this, mSourcePackage);
            TextPatchStyleEstimator.refineFallbackFontFromGlyphBank(patch, appFonts);
        }
    }

    private static void cycleFontStyleForPatch(TextPatch patch) {
        if (patch == null) return;
        boolean hasBank = patch.nativeGlyphBank != null && !patch.nativeGlyphBank.glyphs.isEmpty();
        boolean hasAppFont = patch.appMatchedTypeface != null;
        if (hasBank && patch.isUsingNativeGlyphs()) {
            patch.preferNativeGlyphs = false;
            patch.userEditedFontStyle = true;
            patch.fontStyle = hasAppFont ? TextPatch.FONT_APP_NATIVE : TextPatch.FONT_DIN;
        } else if (!hasBank) {
            patch.userEditedFontStyle = true;
            patch.fontStyle = (patch.fontStyle + 1) % 3;
        } else {
            if (patch.fontStyle == TextPatch.FONT_APP_NATIVE) {
                patch.fontStyle = TextPatch.FONT_DIN;
            } else if (patch.fontStyle == TextPatch.FONT_DIN) {
                patch.fontStyle = TextPatch.FONT_DIN_NARROW;
            } else if (patch.fontStyle == TextPatch.FONT_DIN_NARROW) {
                patch.fontStyle = TextPatch.FONT_SYSTEM;
            } else {
                // Cycle back to 100% Native Cloned Pixels (backed by app's own Typeface for new digits!)
                patch.preferNativeGlyphs = true;
                patch.userEditedFontStyle = false;
                patch.userEditedBold = false;
                if (hasAppFont) {
                    patch.fontStyle = TextPatch.FONT_APP_NATIVE;
                }
            }
        }
    }

    private static String fontStyleLabel(TextPatch patch) {
        if (patch == null) return "体:默认";
        if (patch.isUsingNativeGlyphs()) {
            return patch.appMatchedTypeface != null ? "体:原字★" : "体:原字";
        }
        if (patch.fontStyle == TextPatch.FONT_APP_NATIVE && patch.appMatchedTypeface != null) return "体:应用";
        if (patch.fontStyle == TextPatch.FONT_DIN) return "体:几何";
        if (patch.fontStyle == TextPatch.FONT_DIN_NARROW) return "体:DIN";
        return "体:默认";
    }

    private static String spacingLabel(float em) {
        if (em < -0.02f) return "紧";
        if (em > 0.08f) return "宽";
        if (em > 0.02f) return "松";
        return "距";
    }

    private static boolean hasTalkBackVerbalWrapper(String txt) {
        if (TextUtils.isEmpty(txt)) return false;
        return txt.contains("：") || txt.contains(":") || txt.endsWith("元") || txt.endsWith("份")
                || txt.endsWith("笔") || txt.endsWith("按钮") || txt.contains("总资产")
                || txt.contains("可用") || txt.contains("收益") || txt.contains("余额");
    }

    private static boolean shouldAdoptVisualOcrOverAccessibility(
            String accText, String ocrText, boolean contentDescOnly, boolean visualMismatch) {
        if (TextUtils.isEmpty(ocrText)) return false;
        String a = accText == null ? "" : accText.trim();
        String o = ocrText.trim();
        if (o.isEmpty() || o.equals(a)) return false;
        if (contentDescOnly) return true;
        // Compare core alphanumeric/digit skeleton so "总资产：1400.64元" -> "1,400.64" ALWAYS adopts visual OCR,
        // while exact normal CJK TextViews ("沈英浩") are never overwritten by a 1-char OCR typo!
        String aDigits = extractDigitsOnly(a);
        String oDigits = extractDigitsOnly(o);
        if (oDigits.length() >= 2 && aDigits.contains(oDigits) && o.length() <= a.length() - 2) {
            return true;
        }
        return visualMismatch && o.length() <= Math.max(1, (int) (a.length() * 0.85f));
    }

    private static String extractDigitsOnly(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') sb.append(c);
        }
        return sb.toString();
    }

    private static String mergeRichTextFromNodes(ArrayList<CopyNode> nodes, String fallbackPlain,
                                                 Map<Character, Bitmap> outSprites) {
        if (nodes == null || nodes.isEmpty()) {
            return fallbackPlain == null ? "" : fallbackPlain.trim();
        }
        StringBuilder sb = new StringBuilder();
        char nextMarker = CopyNode.SPRITE_MARKER_START;
        for (int idx = 0; idx < nodes.size(); idx++) {
            CopyNode n = nodes.get(idx);
            if (n == null) continue;
            String rich = n.getRichContent();
            if (TextUtils.isEmpty(rich)) continue;
            if (sb.length() > 0) sb.append('\n');
            Map<Character, Bitmap> localSprites = n.getInlineSprites();
            if (localSprites == null || localSprites.isEmpty()) {
                sb.append(rich.trim());
            } else {
                String trimmed = rich.trim();
                for (int i = 0; i < trimmed.length(); i++) {
                    char c = trimmed.charAt(i);
                    if (CopyNode.isSpriteMarker(c) && localSprites.containsKey(c)) {
                        if (nextMarker <= CopyNode.SPRITE_MARKER_END) {
                            char remapped = nextMarker++;
                            outSprites.put(remapped, localSprites.get(c));
                            sb.append(remapped);
                        }
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        String res = sb.toString().trim();
        return res.isEmpty() ? (fallbackPlain == null ? "" : fallbackPlain.trim()) : res;
    }

    private static String ellipsizeStr(String s, int maxLen) {
        if (TextUtils.isEmpty(s)) return "";
        String clean = s.replace("\n", " ").trim();
        if (clean.length() <= maxLen) return clean;
        int cut = maxLen;
        // Never slice through the middle of a UTF-16 surrogate-pair emoji (avoids trailing ''!)
        if (cut > 0 && Character.isHighSurrogate(clean.charAt(cut - 1))) {
            cut--;
        }
        return clean.substring(0, cut) + "…";
    }

    @Override
    protected void onResume() {
        super.onResume();
        sActiveCopyActivity = new WeakReference<>(this);
        mActivityToken = com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityOpened();
        ArcTipViewController.getInstance().setHiddenByOverlayActivity(true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (!mSavingCleanShot) {
            com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityClosed(mActivityToken);
            ArcTipViewController.getInstance().setHiddenByOverlayActivity(false);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (!mSavingCleanShot) {
            com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityClosed(mActivityToken);
        }
    }

    @Override
    protected void onDestroy() {
        ArcTipViewController.getInstance().setHiddenByOverlayActivity(false);
        if (sActiveCopyActivity.get() == this) {
            sActiveCopyActivity = new WeakReference<>(null);
        }
        cancelPendingGapFill();
        cancelAllPendingF12();
        unregisterF12AckReceiverSafe();
        com.forfan.bigbang.component.service.BigBangMonitorService.markCopyActivityClosed(mActivityToken);
        mScreenInkMap = null;
        if (mFrozenBgBitmap != null && !mFrozenBgBitmap.isRecycled()) {
            mFrozenBgBitmap.recycle();
            mFrozenBgBitmap = null;
        }
        if (mSampleBgBitmap != null && !mSampleBgBitmap.isRecycled()) {
            mSampleBgBitmap.recycle();
            mSampleBgBitmap = null;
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
