package com.forfan.bigbang.util;

import android.animation.Animator;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Vibrator;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.AnticipateOvershootInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.flask.colorpicker.CircleColorDrawable;
import com.forfan.bigbang.BigBangApp;
import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.BigBangActivity;
import com.forfan.bigbang.component.activity.SettingFloatViewActivity;
import com.forfan.bigbang.component.activity.screen.ScreenCaptureActivity;
import com.forfan.bigbang.component.activity.screen.SmartScreenshotEngine;
import com.forfan.bigbang.component.activity.vault.AppCacheSnifferActivity;
import com.forfan.bigbang.component.activity.vault.TextVaultActivity;
import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.copy.CopyActivity;
import com.forfan.bigbang.copy.CopyNode;
import com.forfan.bigbang.ocr.OfflineOcrEngine;
import com.forfan.bigbang.shizuku.ShizukuBridge;
import com.forfan.bigbang.vault.QuickVaultOverlayController;
import com.forfan.bigbang.vault.TextVaultManager;
import com.forfan.bigbang.view.ArcMenu;
import com.forfan.bigbang.view.PathMenu;
import com.shang.commonjar.contentProvider.SPHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unified Sleek Floating Ball & Arc Menu Controller (v3.4.0).
 *
 * Replaces the old bulky top floating bar completely:
 * - Native edge-docked BigBang floating ball auto-hides cleanly to the screen edge.
 * - Tapping fans out 5 clear circular buttons:
 *     0: 历史  (tap = open auto-saved History; long-press = quick floating paste overlay)
 *     1: 滚动  (tap = start Manual Scroll; long-press = mode picker: Manual / Auto / Manual+OCR / Visual Boxes)
 *     2: 截屏  (tap = manual crop screenshot; long-press = App Cache Sniffer & Save-As)
 *     3: OCR   (tap = silent PP-OCRv6_medium -> auto-save & BigBang; long-press = manual crop screenshot)
 *     4: 全局  (classic Universal Copy -> auto-save & BigBang)
 * - During active scroll collection, the tiny edge ball itself turns into a compact crimson
 *   "● 停 / N段" pill — tapping it stops, auto-saves to History, and immediately opens BigBang 分词!
 */
public class ArcTipViewController implements View.OnTouchListener {
    private static final String TAG = "TipViewController";

    private static final int MOVETOEDGE = 10010;
    private static final int HIDETOEDGE = 10011;

    private static final float DEFAULT_MAX_LENGTH = 220;
    private static final float DEFAULT_MIN_LENGTH = 50;
    public static final int DEFAULT_MIN_WIDTH_HIDE = 20;

    private static float MAX_LENGTH = DEFAULT_MAX_LENGTH;
    private static float MIN_LENGTH = DEFAULT_MIN_LENGTH;

    private ArcMenu archMenu;
    private boolean isShowIcon;
    private ImageView floatImageView;
    private TextView floatStopPill;
    private float mCurrentIconAlpha = 1f;
    int padding = ViewUtil.dp2px(3);
    int arcMenupadding = ViewUtil.dp2px(6);
    private boolean isChangedColor;

    private long floatViewLastModified = -1;
    private Drawable floatViewLastCache;

    private boolean isStick;
    private int mScreenWidth, mScreenHeight;

    // Remembered floating ball position & edge side (prevents drift & bezel gaps!)
    private int mSavedBallX = -1;
    private int mSavedBallY = -1;
    private boolean mDockedLeft = false;
    private boolean mIsHiddenToEdge = false;
    private boolean mLastIsLandscape = false;
    private int mLastScreenW = 0;
    private int mLastScreenH = 0;

    // Active collection state (transforms tiny edge ball into compact crimson stop pill)
    private volatile boolean mIsCollecting = false;
    private String mCollectingTag = "停";
    private String mCollectingSubText = "";
    private int mCollectingCount = 0;

    // Lightweight overlay mode chooser for long-pressing "滚动"
    private View mModePickerView;

    private final ExecutorService mBgExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BigBang-ArcFloat-BG");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });

    private static class InnerClass {
        private static final ArcTipViewController instance = new ArcTipViewController(BigBangApp.getInstance());
    }

    public static ArcTipViewController getInstance() {
        return InnerClass.instance;
    }

    private WindowManager mWindowManager;
    private WindowManager mAttachedIconWm;
    private WindowManager mAttachedArcWm;
    private WindowManager mAttachedPickerWm;
    private int mCurrentOverlayType = -1;
    private final Context mContext;
    private ViewGroup acrFloatView;
    private LinearLayout iconFloatView;

    private final Handler mainHandler;
    private WindowManager.LayoutParams layoutParams;
    private WindowManager.LayoutParams mArcLayoutParams;
    private final AtomicInteger mOverlaySeq = new AtomicInteger(0);
    private volatile boolean mTemporarilyHidden = false;
    private volatile boolean mHiddenByOverlayActivity = false;
    private final Runnable mTempUnhideFailsafe = () -> {
        mTemporarilyHidden = false;
        synchronized (ArcTipViewController.this) {
            if (mHiddenByOverlayActivity) {
                if (iconFloatView != null && iconFloatView.isAttachedToWindow()) {
                    iconFloatView.setVisibility(View.INVISIBLE);
                    iconFloatView.setAlpha(0f);
                }
                return;
            }
            if (!this.isRemoved && iconFloatView != null && iconFloatView.isAttachedToWindow()) {
                iconFloatView.setVisibility(View.VISIBLE);
                iconFloatView.setAlpha(mIsCollecting ? 0.95f : mCurrentIconAlpha);
                iconFloatView.setScaleX(1f);
                iconFloatView.setScaleY(1f);
            } else if (SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
                ensureAttachedAndVisible();
            }
        }
    };
    private float mTouchStartX, mTouchStartY;
    private int rotation;
    private boolean isMovingToEdge = false;
    private float density = 0;
    private boolean showBigBang = true;
    private boolean isMoving = false;
    private boolean isLongPressed = false;
    private int mScaledTouchSlop;

    private boolean isRemoved = false;
    private boolean isTempAdd = false;

    private final List<ActionListener> mActionListener;
    private int mStatusBarHeight = 0;

    private ArcTipViewController(Context application) {
        mContext = application;
        mWindowManager = (WindowManager) application.getSystemService(Context.WINDOW_SERVICE);

        float sizePercent = SPHelper.getFloat(ConstantUtil.FLOATVIEW_SIZE, 100) / 100f;
        MAX_LENGTH = DEFAULT_MAX_LENGTH * sizePercent;
        MIN_LENGTH = DEFAULT_MIN_LENGTH * sizePercent;

        int resourceId = application.getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (resourceId > 0) {
            mStatusBarHeight = application.getResources().getDimensionPixelSize(resourceId);
        }

        mainHandler = new Handler(Looper.getMainLooper()) {
            @Override
            public void handleMessage(Message msg) {
                synchronized (ArcTipViewController.this) {
                    try {
                        switch (msg.what) {
                            case MOVETOEDGE:
                                if (layoutParams == null) {
                                    isMovingToEdge = false;
                                    break;
                                }
                                int desX = (int) msg.obj;
                                int step = Math.max(12, (int) (density * 14));
                                if (layoutParams.x > desX) {
                                    layoutParams.x = Math.max(desX, layoutParams.x - step);
                                } else if (layoutParams.x < desX) {
                                    layoutParams.x = Math.min(desX, layoutParams.x + step);
                                }
                                updateViewPosition(layoutParams.x, layoutParams.y);
                                if (layoutParams.x != desX) {
                                    mainHandler.sendMessageDelayed(mainHandler.obtainMessage(MOVETOEDGE, desX), 10);
                                } else {
                                    isMovingToEdge = false;
                                    mDockedLeft = (desX == 0);
                                    int curH = (layoutParams.height > 0) ? layoutParams.height : ViewUtil.dp2px(MIN_LENGTH);
                                    applyEdgeDockedGravity(layoutParams, mDockedLeft, layoutParams.y, curH);
                                    updateIconLayoutSafe(layoutParams);
                                    saveCurrentPosition();
                                    if (!mIsCollecting) {
                                        mainHandler.removeMessages(HIDETOEDGE);
                                        mainHandler.sendEmptyMessageDelayed(HIDETOEDGE, 2200);
                                    }
                                }
                                break;
                            case HIDETOEDGE:
                                // Never collapse to thin strip while actively collecting (keep red stop pill easy to tap)
                                if (mIsCollecting || isMoving || isMovingToEdge || !isShowIcon) {
                                    break;
                                }
                                if (layoutParams == null || floatImageView == null || iconFloatView == null) {
                                    break;
                                }
                                applyHiddenEdgeStripLocked();
                                break;
                        }
                    } catch (Throwable ignored) {
                        isMovingToEdge = false;
                    }
                }
            }
        };

        mActionListener = new ArrayList<>();
        mScaledTouchSlop = (int) (ViewUtil.dp2px(DEFAULT_MIN_WIDTH_HIDE) * sizePercent);
        initView();
        applySizeChange();
        isRemoved = true;
        registerOrientationWatchers();
    }

    private void registerOrientationWatchers() {
        try {
            DisplayManager dm = (DisplayManager) mContext.getSystemService(Context.DISPLAY_SERVICE);
            if (dm != null) {
                dm.registerDisplayListener(new DisplayManager.DisplayListener() {
                    @Override
                    public void onDisplayAdded(int displayId) {
                    }

                    @Override
                    public void onDisplayRemoved(int displayId) {
                    }

                    @Override
                    public void onDisplayChanged(int displayId) {
                        if (displayId == android.view.Display.DEFAULT_DISPLAY) {
                            onScreenOrientationChanged();
                        }
                    }
                }, mainHandler);
            }
        } catch (Throwable ignored) {
        }
        try {
            mContext.registerComponentCallbacks(new ComponentCallbacks() {
                @Override
                public void onConfigurationChanged(Configuration newConfig) {
                    onScreenOrientationChanged();
                }

                @Override
                public void onLowMemory() {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private boolean isCurrentLandscape() {
        refreshScreenSize();
        return mScreenWidth > mScreenHeight;
    }

    private int getCurrentRotationSafe() {
        try {
            return mWindowManager.getDefaultDisplay().getRotation();
        } catch (Throwable ignored) {
            return Surface.ROTATION_0;
        }
    }

    /**
     * Locks overlay flush against the physical LEFT or RIGHT screen edge using Gravity.LEFT / Gravity.RIGHT
     * with x = 0 — guarantees 0px drift even during native video/photo rotation animation frames!
     */
    private void applyEdgeDockedGravity(WindowManager.LayoutParams lp, boolean dockLeft, int yPx, int viewHeightPx) {
        refreshScreenSize();
        int clampedY = Math.max(0, Math.min(yPx, Math.max(0, mScreenHeight - Math.max(viewHeightPx, 1))));
        lp.gravity = Gravity.TOP | (dockLeft ? Gravity.LEFT : Gravity.RIGHT);
        lp.x = 0;
        lp.y = clampedY;
        mDockedLeft = dockLeft;
        mSavedBallY = clampedY;
        mSavedBallX = dockLeft ? 0 : Math.max(0, mScreenWidth - Math.max(lp.width, ViewUtil.dp2px(MIN_LENGTH)));
    }

    /**
     * Loads the exact saved edge side & Y position for Portrait or Landscape independently.
     * If the target orientation has never been customized yet, smoothly maps the proportional Y ratio
     * from the previous orientation while keeping the same left/right edge side!
     */
    private void recallSavedPositionForOrientation(boolean isLandscape, int prevScreenH, int prevY) {
        refreshScreenSize();
        int ballPx = ViewUtil.dp2px(MIN_LENGTH);
        String leftKey = isLandscape ? ConstantUtil.FLOAT_VIEW_LAND_LEFT : ConstantUtil.FLOAT_VIEW_PORT_LEFT;
        String xKey = isLandscape ? ConstantUtil.FLOAT_VIEW_LAND_X : ConstantUtil.FLOAT_VIEW_PORT_X;
        String yKey = isLandscape ? ConstantUtil.FLOAT_VIEW_LAND_Y : ConstantUtil.FLOAT_VIEW_PORT_Y;

        int savedSide = SPHelper.getInt(leftKey, -1);
        if (savedSide == 0 || savedSide == 1) {
            mDockedLeft = (savedSide == 1);
        } else {
            int legacyX = SPHelper.getInt(xKey, -1);
            if (legacyX >= 0) {
                mDockedLeft = (legacyX < mScreenWidth / 2);
            }
        }

        int savedY = SPHelper.getInt(yKey, -1);
        int targetY;
        if (savedY >= 0) {
            targetY = savedY;
        } else if (prevScreenH > 0 && prevY >= 0) {
            float ratio = (float) prevY / Math.max(1, prevScreenH);
            targetY = Math.round(ratio * mScreenHeight);
        } else {
            targetY = Math.max(0, (mScreenHeight - ballPx) / 2);
        }
        mSavedBallY = Math.max(0, Math.min(targetY, Math.max(0, mScreenHeight - ballPx)));
        mSavedBallX = mDockedLeft ? 0 : Math.max(0, mScreenWidth - ballPx);
    }

    private void applyHiddenEdgeStripLocked() {
        refreshScreenSize();
        int hideW = Math.max(ViewUtil.dp2px(16),
                (int) (ViewUtil.dp2px(DEFAULT_MIN_WIDTH_HIDE) * SPHelper.getFloat(ConstantUtil.FLOATVIEW_SIZE, 100) / 100f));
        int ballPxHide = ViewUtil.dp2px(MIN_LENGTH);
        boolean dockLeft = mDockedLeft;
        floatImageView.setImageDrawable(mContext.getResources().getDrawable(
                dockLeft ? R.mipmap.floatview_hide_left : R.mipmap.floatview_hide_right));
        floatImageView.setScaleType(ImageView.ScaleType.FIT_XY);
        iconFloatView.setOnTouchListener(ArcTipViewController.this);
        if (acrFloatView != null) {
            acrFloatView.setOnTouchListener(ArcTipViewController.this);
        }
        floatImageView.setContentDescription(mContext.getString(R.string.float_view_hide));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) floatImageView.getLayoutParams();
        lp.width = hideW;
        lp.height = ballPxHide;
        lp.gravity = Gravity.NO_GRAVITY;
        floatImageView.setLayoutParams(lp);
        floatImageView.setPadding(0, 0, 0, 0);
        reuseSavedWindowMangerPosition(hideW, ballPxHide);
        applyEdgeDockedGravity(layoutParams, dockLeft, mSavedBallY >= 0 ? mSavedBallY : layoutParams.y, ballPxHide);
        mIsHiddenToEdge = true;
        updateIconLayoutSafe(layoutParams);
    }

    /**
     * Triggered instantly on Portrait <-> Landscape rotation (video players, photo viewers, games, etc.).
     * Keeps the floating ball / edge strip 100% glued to the screen edge and restores the user's
     * remembered position for that exact orientation!
     */
    public void onScreenOrientationChanged() {
        mainHandler.post(() -> {
            synchronized (ArcTipViewController.this) {
                int oldH = mLastScreenH > 0 ? mLastScreenH : mScreenHeight;
                int oldY = (layoutParams != null) ? layoutParams.y : mSavedBallY;
                int newRot = getCurrentRotationSafe();
                refreshScreenSize();
                boolean newIsLand = (mScreenWidth > mScreenHeight);

                boolean sizeOrRotChanged = (newIsLand != mLastIsLandscape)
                        || (newRot != rotation)
                        || (mScreenWidth != mLastScreenW)
                        || (mScreenHeight != mLastScreenH);
                if (!sizeOrRotChanged) {
                    return;
                }
                boolean orientationSwitched = (newIsLand != mLastIsLandscape);
                mLastIsLandscape = newIsLand;
                mLastScreenW = mScreenWidth;
                mLastScreenH = mScreenHeight;
                rotation = newRot;

                if (isRemoved || layoutParams == null || !isAnyOverlayAttached()) {
                    return;
                }

                // Cancel any in-flight drag animation from the old screen dimensions
                isMovingToEdge = false;
                isMoving = false;
                mainHandler.removeMessages(MOVETOEDGE);

                if (orientationSwitched) {
                    recallSavedPositionForOrientation(newIsLand, oldH, oldY);
                }

                // If ArcMenu was open during rotation, collapse cleanly back to the edge
                if (!isShowIcon) {
                    showFloatImageView();
                    return;
                }

                if (mIsHiddenToEdge && !mIsCollecting) {
                    applyHiddenEdgeStripLocked();
                } else {
                    int targetPx = mIsCollecting ? ViewUtil.dp2px(58) : ViewUtil.dp2px(MIN_LENGTH);
                    reuseSavedWindowMangerPosition(targetPx, targetPx);
                    applyEdgeDockedGravity(layoutParams, mDockedLeft, mSavedBallY, targetPx);
                    updateIconLayoutSafe(layoutParams);
                    if (!mIsCollecting) {
                        mainHandler.removeMessages(HIDETOEDGE);
                        mainHandler.sendEmptyMessageDelayed(HIDETOEDGE, 2200);
                    }
                }
            }
        });
    }

    private void saveCurrentPosition() {
        if (layoutParams == null) return;
        refreshScreenSize();
        boolean isLand = (mScreenWidth > mScreenHeight);
        rotation = getCurrentRotationSafe();
        mLastIsLandscape = isLand;
        mLastScreenW = mScreenWidth;
        mLastScreenH = mScreenHeight;
        int ballPx = ViewUtil.dp2px(MIN_LENGTH);
        int clampedY = Math.max(0, Math.min(layoutParams.y, Math.max(0, mScreenHeight - ballPx)));
        mSavedBallY = clampedY;
        mSavedBallX = mDockedLeft ? 0 : Math.max(0, mScreenWidth - ballPx);
        if (!isLand) {
            SPHelper.save(ConstantUtil.FLOAT_VIEW_PORT_LEFT, mDockedLeft ? 1 : 0);
            SPHelper.save(ConstantUtil.FLOAT_VIEW_PORT_X, mSavedBallX);
            SPHelper.save(ConstantUtil.FLOAT_VIEW_PORT_Y, clampedY);
        } else {
            SPHelper.save(ConstantUtil.FLOAT_VIEW_LAND_LEFT, mDockedLeft ? 1 : 0);
            SPHelper.save(ConstantUtil.FLOAT_VIEW_LAND_X, mSavedBallX);
            SPHelper.save(ConstantUtil.FLOAT_VIEW_LAND_Y, clampedY);
        }
    }

    private void initView() {
        showBigBang = SPHelper.getBoolean(ConstantUtil.TOTAL_SWITCH, true);
        isStick = SPHelper.getBoolean(ConstantUtil.FLOATVIEW_IS_STICK, false);

        refreshScreenSize();
        updateCurrentAlpha();

        iconFloatView = (LinearLayout) View.inflate(mContext, R.layout.arc_float_icon, null);
        floatImageView = iconFloatView.findViewById(R.id.float_image);
        floatStopPill = iconFloatView.findViewById(R.id.float_stop_pill);
        styleStopPill();

        acrFloatView = (RelativeLayout) View.inflate(mContext, R.layout.arc_view_float, null);
        archMenu = acrFloatView.findViewById(R.id.arc_menu);
        archMenu.setOnModeSeletedListener(new ArcMenu.OnModeSeletedListener() {
            @Override
            public void onModeSelected() {
                showFloatImageView();
            }

            @Override
            public void onNothing() {
            }
        });
        acrFloatView.setOnTouchListener(this);
        iconFloatView.setOnTouchListener(this);
    }

    private void styleStopPill() {
        if (floatStopPill == null) return;
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setShape(GradientDrawable.OVAL);
        pillBg.setColor(Color.parseColor("#E6D32F2F"));
        pillBg.setStroke(ViewUtil.dp2px(1.5f), Color.parseColor("#CCFFFFFF"));
        floatStopPill.setBackground(pillBg);
    }

    private void refreshScreenSize() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                android.graphics.Rect bounds = mWindowManager.getMaximumWindowMetrics().getBounds();
                if (bounds.width() > 0 && bounds.height() > 0) {
                    mScreenWidth = bounds.width();
                    mScreenHeight = bounds.height();
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        DisplayMetrics dm = new DisplayMetrics();
        mWindowManager.getDefaultDisplay().getRealMetrics(dm);
        if (dm.widthPixels > 0 && dm.heightPixels > 0) {
            mScreenWidth = dm.widthPixels;
            mScreenHeight = dm.heightPixels;
        } else {
            Point point = new Point();
            mWindowManager.getDefaultDisplay().getSize(point);
            mScreenWidth = point.x;
            mScreenHeight = point.y;
        }
    }

    private void updateCurrentAlpha() {
        int alphaSetting = SPHelper.getInt(ConstantUtil.FLOATVIEW_ALPHA, 85);
        if (alphaSetting < 50) alphaSetting = 70;
        mCurrentIconAlpha = alphaSetting / 100f;
    }

    /**
     * Enables the floating ball preference and immediately attaches/shows the floating ball.
     * Fixes the stale isRemoved flag bug when overlay permission was granted at runtime.
     */
    public void ensureVisibleAndEnabled() {
        if (BigBangMonitorService.isSecondaryUser()) return;
        if (!Settings.canDrawOverlays(mContext)) {
            ToastUtil.show("请先授予万能分词悬浮窗权限");
            return;
        }
        SPHelper.save(ConstantUtil.SHOW_FLOAT_VIEW, true);
        SPHelper.save(ConstantUtil.TOTAL_SWITCH, true);
        showBigBang = true;
        mainHandler.removeCallbacks(removeViewRunnanble);
        mainHandler.removeCallbacks(showViewRunnable);
        forceAttachAndShow();
        Intent notify = new Intent(ConstantUtil.BROADCAST_BIGBANG_MONITOR_SERVICE_MODIFIED);
        notify.setPackage(mContext.getPackageName());
        mContext.sendBroadcast(notify);
        ToastUtil.show("已开启万能分词悬浮球（轻点展开：历史 · 滚动 · 截屏 · OCR · 全局）");
    }

    private boolean isAnyOverlayAttached() {
        return (iconFloatView != null && iconFloatView.isAttachedToWindow())
                || (acrFloatView != null && acrFloatView.isAttachedToWindow());
    }

    public boolean isTemporarilyHidden() {
        return mTemporarilyHidden;
    }

    /**
     * Strict ground-truth check verifying the sidebar or arc menu is genuinely attached and visible on screen
     * (catches silent Android 17 window teardown, invisible stuck states, or zero-alpha glitches).
     */
    public boolean isReallyVisible() {
        if (isRemoved) return false;
        boolean iconOk = iconFloatView != null
                && iconFloatView.isAttachedToWindow()
                && iconFloatView.getVisibility() == View.VISIBLE
                && iconFloatView.getAlpha() > 0.05f
                && iconFloatView.getScaleX() > 0.5f;
        boolean arcOk = acrFloatView != null
                && acrFloatView.isAttachedToWindow()
                && acrFloatView.getVisibility() == View.VISIBLE;
        return iconOk || arcOk;
    }

    /**
     * Lightweight, zero-overhead self-healing entry point: re-attaches or restores visibility immediately
     * if the floating sidebar should be visible but was silently detached or hidden.
     */
    public void ensureAttachedAndVisible() {
        if (BigBangMonitorService.isSecondaryUser()) return;
        if (!SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
            return;
        }
        if (mTemporarilyHidden || mHiddenByOverlayActivity) {
            return;
        }
        if (!Settings.canDrawOverlays(mContext) && !BigBangMonitorService.isServiceRunning()) {
            return;
        }
        if (isReallyVisible()) {
            return;
        }
        mainHandler.post(() -> {
            synchronized (ArcTipViewController.this) {
                if (!SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)
                        || mTemporarilyHidden || mHiddenByOverlayActivity) {
                    return;
                }
                if (isReallyVisible()) {
                    return;
                }
                isMoving = false;
                isMovingToEdge = false;
                isLongPressed = false;
                isTempAdd = false;
                mainHandler.removeCallbacks(longPressRunnable);
                mainHandler.removeCallbacks(removeViewRunnanble);
                mainHandler.removeCallbacks(showViewRunnable);
                isRemoved = false;
                showFloatImageView();
            }
        });
    }

    /**
     * Synchronously migrates the sidebar from TYPE_ACCESSIBILITY_OVERLAY back to TYPE_APPLICATION_OVERLAY
     * during BigBangMonitorService.onDestroy() so the sidebar NEVER vanishes if Accessibility restarts.
     */
    public void downgradeToAppOverlayNow() {
        if (BigBangMonitorService.isSecondaryUser()) return;
        if (!SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
            remove();
            return;
        }
        Runnable task = () -> {
            synchronized (ArcTipViewController.this) {
                if (!SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
                    return;
                }
                if (!Settings.canDrawOverlays(mContext)) {
                    removeAllView();
                    isRemoved = true;
                    return;
                }
                mOverlaySeq.incrementAndGet();
                mainHandler.removeMessages(HIDETOEDGE);
                mainHandler.removeMessages(MOVETOEDGE);
                mainHandler.removeCallbacks(longPressRunnable);
                isMoving = false;
                isMovingToEdge = false;
                isLongPressed = false;
                removeAllView();
                try {
                    refreshScreenSize();
                    int targetPx = mIsCollecting ? ViewUtil.dp2px(58) : ViewUtil.dp2px(MIN_LENGTH);
                    reuseSavedWindowMangerPosition(targetPx, targetPx);
                    mIsHiddenToEdge = false;
                    applyEdgeDockedGravity(layoutParams, mDockedLeft,
                            mSavedBallY >= 0 ? mSavedBallY : layoutParams.y, targetPx);
                    if (!mIsCollecting) {
                        applyFullBallDrawableLocked();
                    }
                    boolean shouldHide = mTemporarilyHidden || mHiddenByOverlayActivity;
                    iconFloatView.setAlpha(shouldHide ? 0f : (mIsCollecting ? 0.95f : mCurrentIconAlpha));
                    iconFloatView.setScaleX(1f);
                    iconFloatView.setScaleY(1f);
                    iconFloatView.setOnTouchListener(ArcTipViewController.this);
                    iconFloatView.setVisibility(shouldHide ? View.INVISIBLE : View.VISIBLE);
                    applyIconOrStopPillUi();
                    if (addOverlayViewCompat(iconFloatView, layoutParams, true, false)) {
                        isRemoved = false;
                        isShowIcon = true;
                        if (!mIsCollecting) {
                            mainHandler.sendEmptyMessageDelayed(HIDETOEDGE, 2200);
                        }
                    } else {
                        isRemoved = true;
                        isShowIcon = false;
                    }
                } catch (Throwable e) {
                    isRemoved = true;
                    isShowIcon = false;
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            mainHandler.post(task);
        }
    }

    /**
     * Unconditionally re-attaches the floating ball to WindowManager if not currently attached.
     */
    public synchronized void forceAttachAndShow() {
        if (!Settings.canDrawOverlays(mContext) && !BigBangMonitorService.isServiceRunning()) {
            isRemoved = true;
            return;
        }
        mTemporarilyHidden = false;
        mainHandler.removeCallbacks(mTempUnhideFailsafe);
        isRemoved = false;
        showFloatImageView();
    }

    /**
     * Toggles the native floating ball visibility (for Quick Settings Tile).
     */
    public void toggleFloatBall() {
        if (isRemoved) {
            ensureVisibleAndEnabled();
        } else {
            if (mIsCollecting) {
                stopActiveCollection();
            }
            SPHelper.save(ConstantUtil.SHOW_FLOAT_VIEW, false);
            remove();
            ToastUtil.show("已隐藏万能分词悬浮球");
        }
    }

    /**
     * Temporarily hides or restores the floating overlay (used around silent OCR screenshots),
     * backed by a 3.5-second failsafe so the sidebar can NEVER get stuck invisible.
     */
    public void setTemporarilyHidden(final boolean hidden) {
        mTemporarilyHidden = hidden;
        mainHandler.removeCallbacks(mTempUnhideFailsafe);
        if (hidden) {
            mainHandler.postDelayed(mTempUnhideFailsafe, 3500L);
        }
        mainHandler.post(() -> {
            synchronized (ArcTipViewController.this) {
                if (hidden || mHiddenByOverlayActivity) {
                    dismissModePicker();
                    if (acrFloatView != null && acrFloatView.isAttachedToWindow()) {
                        acrFloatView.setVisibility(View.INVISIBLE);
                        acrFloatView.setAlpha(0f);
                    }
                    if (iconFloatView != null && !isRemoved && iconFloatView.isAttachedToWindow()) {
                        iconFloatView.setVisibility(View.INVISIBLE);
                        iconFloatView.setAlpha(0f);
                    }
                } else {
                    if (acrFloatView != null && acrFloatView.isAttachedToWindow() && !isShowIcon) {
                        acrFloatView.setVisibility(View.VISIBLE);
                        acrFloatView.setAlpha(1f);
                    }
                    if (iconFloatView != null && !isRemoved && iconFloatView.isAttachedToWindow()) {
                        iconFloatView.setVisibility(View.VISIBLE);
                        iconFloatView.setAlpha(mIsCollecting ? 0.95f : mCurrentIconAlpha);
                        iconFloatView.setScaleX(1f);
                        iconFloatView.setScaleY(1f);
                    } else if (SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
                        ensureAttachedAndVisible();
                    }
                }
            }
        });
    }

    /**
     * Hides the floating ball & edge sidebar cleanly while CopyActivity is on screen so neither
     * one-tap clean save nor manual system screenshots ever capture the sidebar!
     */
    public void setHiddenByOverlayActivity(final boolean hidden) {
        mHiddenByOverlayActivity = hidden;
        mainHandler.post(() -> {
            synchronized (ArcTipViewController.this) {
                if (hidden || mTemporarilyHidden) {
                    dismissModePicker();
                    if (acrFloatView != null && acrFloatView.isAttachedToWindow()) {
                        acrFloatView.setVisibility(View.INVISIBLE);
                        acrFloatView.setAlpha(0f);
                    }
                    if (iconFloatView != null && !isRemoved && iconFloatView.isAttachedToWindow()) {
                        iconFloatView.setVisibility(View.INVISIBLE);
                        iconFloatView.setAlpha(0f);
                    }
                } else {
                    if (iconFloatView != null && !isRemoved && iconFloatView.isAttachedToWindow()) {
                        iconFloatView.setVisibility(View.VISIBLE);
                        iconFloatView.setAlpha(mIsCollecting ? 0.95f : mCurrentIconAlpha);
                        iconFloatView.setScaleX(1f);
                        iconFloatView.setScaleY(1f);
                    } else if (SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
                        ensureAttachedAndVisible();
                    }
                }
            }
        });
    }

    /**
     * Updates the compact edge stop pill while Manual Scroll / Auto Scroll / Seamless Scroll OCR is running.
     */
    public void setCollectingState(final boolean collecting, final String shortTag, final int count) {
        setCollectingStateText(collecting, shortTag, count + "段", count);
    }

    public void setCollectingStateText(final boolean collecting, final String shortTag, final String subText, final int count) {
        mIsCollecting = collecting;
        if (!TextUtils.isEmpty(shortTag)) {
            mCollectingTag = shortTag;
        }
        mCollectingSubText = subText == null ? "" : subText;
        mCollectingCount = count;
        mainHandler.post(() -> {
            synchronized (ArcTipViewController.this) {
                dismissModePicker();
                if (collecting) {
                    mainHandler.removeMessages(HIDETOEDGE);
                    if (isRemoved) {
                        showFloatImageView();
                        isRemoved = false;
                    } else if (!isShowIcon) {
                        showFloatImageView();
                    }
                    applyIconOrStopPillUi();
                } else {
                    applyIconOrStopPillUi();
                    if (!isRemoved && isShowIcon) {
                        showFloatIcon();
                    }
                }
            }
        });
    }

    /**
     * Seamlessly upgrades floating ball to TYPE_ACCESSIBILITY_OVERLAY when AccessibilityService connects
     * (stays 100% visible over Alipay / Banking / Payment screens!) or safely falls back when disconnected.
     */
    public void refreshOverlayWindowType() {
        if (BigBangMonitorService.isSecondaryUser()) return;
        mainHandler.post(() -> {
            synchronized (ArcTipViewController.this) {
                if (!SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
                    return;
                }
                if (isMoving || isMovingToEdge) {
                    return;
                }
                int desiredType = BigBangMonitorService.getBestOverlayWindowType();
                if (desiredType == mCurrentOverlayType && isReallyVisible()) {
                    return;
                }
                if (isShowIcon || !isReallyVisible()) {
                    showFloatImageView();
                }
            }
        });
    }

    private void safeDetachView(View view, WindowManager preferredWm) {
        if (view == null) return;
        if (!view.isAttachedToWindow() && view.getParent() == null) {
            return;
        }
        WindowManager[] candidates = new WindowManager[]{
                preferredWm,
                mWindowManager,
                BigBangMonitorService.getAccessibilityWindowManager()
        };
        for (WindowManager wm : candidates) {
            if (wm == null) continue;
            if (!view.isAttachedToWindow() && view.getParent() == null) {
                return;
            }
            try {
                // Synchronous immediate teardown prevents Android 14-17 "View has already been added" races!
                wm.removeViewImmediate(view);
                if (!view.isAttachedToWindow() && view.getParent() == null) {
                    return;
                }
            } catch (Throwable ignored) {
                try {
                    wm.removeView(view);
                } catch (Throwable ignored2) {
                }
            }
        }
    }

    private void recreateOverlayView(boolean isIcon) {
        if (isIcon) {
            iconFloatView = (LinearLayout) View.inflate(mContext, R.layout.arc_float_icon, null);
            floatImageView = iconFloatView.findViewById(R.id.float_image);
            floatStopPill = iconFloatView.findViewById(R.id.float_stop_pill);
            styleStopPill();
            if (!mIsCollecting) {
                applyFullBallDrawableLocked();
            }
            iconFloatView.setAlpha(mIsCollecting ? 0.95f : mCurrentIconAlpha);
            iconFloatView.setOnTouchListener(this);
            iconFloatView.setVisibility(mTemporarilyHidden ? View.INVISIBLE : View.VISIBLE);
        } else {
            acrFloatView = (RelativeLayout) View.inflate(mContext, R.layout.arc_view_float, null);
            archMenu = acrFloatView.findViewById(R.id.arc_menu);
            archMenu.setOnModeSeletedListener(new ArcMenu.OnModeSeletedListener() {
                @Override
                public void onModeSelected() {
                    showFloatImageView();
                }

                @Override
                public void onNothing() {
                }
            });
            applySizeChange();
            acrFloatView.setOnTouchListener(this);
            acrFloatView.setVisibility(View.VISIBLE);
        }
    }

    private boolean addOverlayViewCompat(View view, WindowManager.LayoutParams lp, boolean isIcon, boolean isArc) {
        if (view == null || lp == null) return false;
        // Guarantee view is completely detached before attaching to potentially different WindowManager
        safeDetachView(view, isIcon ? mAttachedIconWm : (isArc ? mAttachedArcWm : null));
        View targetView = view;
        if (targetView.isAttachedToWindow() || targetView.getParent() != null) {
            recreateOverlayView(isIcon);
            targetView = isIcon ? iconFloatView : acrFloatView;
        }

        WindowManager a11yWm = BigBangMonitorService.getAccessibilityWindowManager();
        if (a11yWm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            try {
                lp.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
                a11yWm.addView(targetView, lp);
                mCurrentOverlayType = lp.type;
                if (isIcon) mAttachedIconWm = a11yWm;
                if (isArc) mAttachedArcWm = a11yWm;
                return true;
            } catch (IllegalStateException alreadyAdded) {
                // View still bound to dying ViewRootImpl -> re-inflate clean View and retry once!
                try {
                    recreateOverlayView(isIcon);
                    targetView = isIcon ? iconFloatView : acrFloatView;
                    a11yWm.addView(targetView, lp);
                    mCurrentOverlayType = lp.type;
                    if (isIcon) mAttachedIconWm = a11yWm;
                    if (isArc) mAttachedArcWm = a11yWm;
                    return true;
                } catch (Throwable ignored2) {
                }
            } catch (Throwable ignored) {
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(mContext)) {
            return false;
        }
        try {
            lp.type = NotificationHelper.getOverlayWindowType();
            mWindowManager.addView(targetView, lp);
            mCurrentOverlayType = lp.type;
            if (isIcon) mAttachedIconWm = mWindowManager;
            if (isArc) mAttachedArcWm = mWindowManager;
            return true;
        } catch (IllegalStateException alreadyAdded) {
            try {
                recreateOverlayView(isIcon);
                targetView = isIcon ? iconFloatView : acrFloatView;
                lp.type = NotificationHelper.getOverlayWindowType();
                mWindowManager.addView(targetView, lp);
                mCurrentOverlayType = lp.type;
                if (isIcon) mAttachedIconWm = mWindowManager;
                if (isArc) mAttachedArcWm = mWindowManager;
                return true;
            } catch (Throwable e2) {
                e2.printStackTrace();
                return false;
            }
        } catch (Throwable e) {
            e.printStackTrace();
            return false;
        }
    }

    private void updateIconLayoutSafe(WindowManager.LayoutParams lp) {
        WindowManager wm = mAttachedIconWm != null ? mAttachedIconWm : mWindowManager;
        if (wm != null && iconFloatView != null && iconFloatView.isAttachedToWindow()) {
            if (mTemporarilyHidden || mHiddenByOverlayActivity) {
                iconFloatView.setVisibility(View.INVISIBLE);
                iconFloatView.setAlpha(0f);
            }
            try {
                wm.updateViewLayout(iconFloatView, lp);
            } catch (Throwable ignored) {
            }
        }
    }

    private void applyIconOrStopPillUi() {
        if (floatImageView == null || floatStopPill == null || iconFloatView == null) return;
        boolean shouldHide = mTemporarilyHidden || mHiddenByOverlayActivity;
        if (mIsCollecting) {
            floatImageView.setVisibility(View.GONE);
            floatStopPill.setVisibility(View.VISIBLE);
            String tag = TextUtils.isEmpty(mCollectingTag) ? "停" : mCollectingTag;
            String sub = TextUtils.isEmpty(mCollectingSubText) ? (mCollectingCount + "段") : mCollectingSubText;
            floatStopPill.setText("● " + tag + "\n" + sub);
            iconFloatView.setAlpha(shouldHide ? 0f : 0.95f);
            if (shouldHide) iconFloatView.setVisibility(View.INVISIBLE);
            int pillPx = ViewUtil.dp2px(58);
            reuseSavedWindowMangerPosition(pillPx, pillPx);
            mIsHiddenToEdge = false;
            applyEdgeDockedGravity(layoutParams, mDockedLeft, mSavedBallY >= 0 ? mSavedBallY : layoutParams.y, pillPx);
            updateIconLayoutSafe(layoutParams);
        } else {
            floatStopPill.setVisibility(View.GONE);
            floatImageView.setVisibility(View.VISIBLE);
            iconFloatView.setAlpha(shouldHide ? 0f : mCurrentIconAlpha);
            if (shouldHide) iconFloatView.setVisibility(View.INVISIBLE);
        }
    }

    public boolean isCollecting() {
        return mIsCollecting;
    }

    private void initArcMenu(ArcMenu menu) {
        float persent = SPHelper.getFloat(ConstantUtil.FLOATVIEW_SIZE, 100.0f) / 100f;
        menu.removeAllItemViews();
        applySizeChange();

        int bgColor = SPHelper.getInt(ConstantUtil.FLOATVIEW_DIY_BG_COLOR, Color.parseColor("#283593"));
        float menuAlpha = Math.max(0.85f, SPHelper.getInt(ConstantUtil.FLOATVIEW_ALPHA, 90) / 100f);

        if (archMenu != null) {
            CircleColorDrawable hintDrawable = new CircleColorDrawable(bgColor);
            archMenu.getHintView().setBackgroundDrawable(hintDrawable);
            archMenu.getHintView().setAlpha(menuAlpha);
            archMenu.getHintView().setContentDescription(mContext.getString(R.string.float_view_to_hide));
        }
        updateCurrentAlpha();

        // 5 crystal-clear labeled circular menu items (evenly spaced across 180° arc!)
        String[] labels = new String[]{
                "历史",
                "滚动",
                "截屏",
                "OCR",
                "全局"
        };
        String[] colors = new String[]{
                "#43A047",
                "#1E88E5",
                "#FB8C00",
                "#8E24AA",
                "#00897B"
        };
        String[] descriptions = new String[]{
                "历史中心（长按弹出极速悬浮粘贴窗）",
                "手动滚动采集（长按选自动/OCR/缓存探测）",
                "智能框选截屏（长按切换截屏方式/破防防截屏黑屏）",
                "全屏 PP-OCRv6 离线识图（长按启动视觉框选）",
                "增强版全局复制（长按打开扩展工具箱：缓存探测/词典/翻译）"
        };

        for (int i = 0; i < labels.length; i++) {
            TextView item = makeArcCircleItem(labels[i], colors[i], descriptions[i], menuAlpha);
            final int pos = i;
            View.OnClickListener clickListener = v -> {
                handleMenuClick(pos);
                if (pos != 1) { // scroll mode already transitions into red stop pill
                    showFloatImageView();
                }
            };
            View.OnLongClickListener longClickListener = v -> {
                handleMenuLongClick(pos);
                return true;
            };
            menu.addItem(item, clickListener, longClickListener);
        }
    }

    private TextView makeArcCircleItem(String label, String hexColor, String contentDesc, float alpha) {
        TextView tv = new TextView(acrFloatView.getContext());
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, label.length() >= 3 ? 11.5f : 12.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setContentDescription(contentDesc);
        tv.setAlpha(alpha);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor(hexColor));
        bg.setStroke(ViewUtil.dp2px(1.2f), Color.parseColor("#88FFFFFF"));
        tv.setBackground(bg);
        return tv;
    }

    private void applySizeChange() {
        float persent = SPHelper.getFloat(ConstantUtil.FLOATVIEW_SIZE, 100.0f) / 100f;
        padding = (int) (ViewUtil.dp2px(3) * persent);
        arcMenupadding = (int) (ViewUtil.dp2px(6) * persent);
        RelativeLayout.LayoutParams lp = (RelativeLayout.LayoutParams) archMenu.getLayoutParams();
        if (lp != null) {
            lp.width = ViewUtil.dp2px(MAX_LENGTH);
            lp.height = ViewUtil.dp2px(MAX_LENGTH);
            archMenu.setLayoutParams(lp);
        }
        archMenu.applySizeChange(persent);
    }

    private void handleMenuClick(int position) {
        switch (position) {
            case 0: // 历史记录与导出
                openHistoryCenter();
                break;
            case 1: // 手动滚动采集（一键开启，浮球变红点停）
                startManualScrollMode();
                break;
            case 2: // 1-tap 手动框选截屏（支持保存 / 分享 / 离线 OCR / 分词）
                launchManualScreenshot();
                break;
            case 3: // 静默离线 PP-OCRv6_medium -> 自动保存历史 + 立即打开分词
                triggerSilentOfflineOcr();
                break;
            case 4: // 增强版全局复制（延迟 110ms 等悬浮菜单收起并交还焦点，极速精准抓取文字节点！）
                UrlCountUtil.onEvent(UrlCountUtil.CLICK_TIPVIEW_COPY);
                mainHandler.postDelayed(this::triggerUniversalCopySmart, 110);
                break;
        }
    }

    private void launchManualScreenshot() {
        launchManualScreenshotWithMode(SmartScreenshotEngine.getPreferredMode());
    }

    private void launchManualScreenshotWithMode(final String mode) {
        UrlCountUtil.onEvent(UrlCountUtil.CLICK_TIPVIEW_SCREEN);
        if (SmartScreenshotEngine.MODE_MEDIA_PROJECTION.equals(mode)) {
            openLiveMediaProjectionCrop();
            return;
        }
        ToastUtil.enterCaptureQuietWindow();
        setTemporarilyHidden(true);
        mainHandler.postDelayed(() -> SmartScreenshotEngine.captureAsync(mContext, mode,
                new SmartScreenshotEngine.CaptureCallback() {
                    @Override
                    public void onSuccess(File imageFile, String engineLabel, boolean bypassedSecure) {
                        setTemporarilyHidden(false);
                        ToastUtil.exitCaptureQuietWindow();
                        if (bypassedSecure) {
                            ToastUtil.show("🛡️ 已自动破防防截屏：" + engineLabel);
                        }
                        try {
                            Intent intent = new Intent(mContext, ScreenCaptureActivity.class);
                            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            intent.putExtra(ScreenCaptureActivity.EXTRA_PRECAPTURED_FILE, imageFile.getAbsolutePath());
                            intent.putExtra(ScreenCaptureActivity.EXTRA_CAPTURE_ENGINE_LABEL, engineLabel);
                            mContext.startActivity(intent);
                        } catch (Throwable e) {
                            ToastUtil.show("打开截屏裁剪界面失败: " + e.getMessage());
                        }
                    }

                    @Override
                    public void onNeedMediaProjection(String reason) {
                        setTemporarilyHidden(false);
                        ToastUtil.exitCaptureQuietWindow();
                        openLiveMediaProjectionCrop();
                    }

                    @Override
                    public void onFailure(String reason) {
                        setTemporarilyHidden(false);
                        ToastUtil.exitCaptureQuietWindow();
                        ToastUtil.show(TextUtils.isEmpty(reason) ? "截屏失败" : reason);
                    }
                }), 220);
    }

    private void openLiveMediaProjectionCrop() {
        setTemporarilyHidden(true);
        mainHandler.postDelayed(() -> {
            setTemporarilyHidden(false);
            try {
                Intent intent = new Intent(mContext, ScreenCaptureActivity.class);
                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                mContext.startActivity(intent);
            } catch (Throwable e) {
                ToastUtil.show("启动系统截屏失败: " + e.getMessage());
            }
        }, 120);
    }

    private void handleMenuLongClick(int position) {
        vibrateShort();
        switch (position) {
            case 0: // 长按「历史」-> 弹出极速悬浮历史窗口（支持即时搜索 / 直接粘贴 / 分词粘贴 / 图片OCR）
                showFloatImageView();
                QuickVaultOverlayController.getInstance().show(BigBangMonitorService.getLastForegroundPackage());
                break;
            case 1: // 长按「滚动」-> 弹出采集模式选择器（含缓存探测入口）
                showFloatImageView();
                showScrollModePicker();
                break;
            case 2: // 长按「截屏」-> 弹出截屏引擎选择器（智能自动 / Xposed破防 / Root底层 / 无障碍极速 / 系统投屏）
                showFloatImageView();
                showScreenshotModePicker();
                break;
            case 3: // 长按「OCR」-> PP-OCRv6 视觉框选（全局识图）
                showFloatImageView();
                triggerOcrBoxesCopy();
                break;
            case 4: // 长按「全局」-> 弹出扩展工具箱（缓存文件探测与另存为 / 视觉识图 / 截屏引擎 / 离线词典 / 翻译）
                showFloatImageView();
                showExtraToolsPicker();
                break;
        }
    }

    private void vibrateShort() {
        try {
            Vibrator vibrator = (Vibrator) mContext.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator != null) {
                vibrator.vibrate(15);
            }
        } catch (Throwable ignored) {
        }
    }

    private void openHistoryCenter() {
        try {
            Intent intent = new Intent(mContext, TextVaultActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            String fgPkg = BigBangMonitorService.getLastForegroundPackage();
            if (!TextUtils.isEmpty(fgPkg) && !mContext.getPackageName().equals(fgPkg)) {
                intent.putExtra(TextVaultActivity.EXTRA_RETURN_TARGET_PKG, fgPkg);
            }
            intent.putExtra(TextVaultActivity.EXTRA_FROM_FLOAT_BALL, true);
            mContext.startActivity(intent);
        } catch (Throwable e) {
            ToastUtil.show("打开历史记录失败: " + e.getMessage());
        }
    }

    private void openAppCacheSniffer() {
        try {
            Intent intent = new Intent(mContext, AppCacheSnifferActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            String fgPkg = BigBangMonitorService.getLastForegroundPackage();
            if (!TextUtils.isEmpty(fgPkg)) {
                intent.putExtra(AppCacheSnifferActivity.EXTRA_TARGET_PACKAGE, fgPkg);
            }
            mContext.startActivity(intent);
        } catch (Throwable e) {
            ToastUtil.show("打开缓存探测失败: " + e.getMessage());
        }
    }

    private void openBigBangWithText(String text, boolean fromVault) {
        if (TextUtils.isEmpty(text)) return;
        mainHandler.post(() -> {
            try {
                Intent intent = new Intent(mContext, BigBangActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                intent.putExtra(BigBangActivity.TO_SPLIT_STR, text);
                intent.putExtra(BigBangActivity.EXTRA_FROM_VAULT, fromVault);
                mContext.startActivity(intent);
            } catch (Throwable e) {
                ToastUtil.show("打开分词失败: " + e.getMessage());
            }
        });
    }

    private boolean ensureMonitorServiceAlive(String featureName) {
        if (BigBangMonitorService.isServiceRunning()) {
            return true;
        }
        if (ShizukuBridge.isPermissionGranted()) {
            ToastUtil.show("无障碍服务正在唤醒，请 1 秒后再试「" + featureName + "」…");
            mBgExecutor.execute(() -> ShizukuBridge.enableAccessibilityViaShizuku(mContext));
        } else {
            ToastUtil.show("「" + featureName + "」需要开启无障碍服务（可在「历史」中心用 Shizuku 一键开启）");
        }
        return false;
    }

    private void triggerUniversalCopySmart() {
        if (BigBangMonitorService.isServiceRunning()) {
            Intent copyIntent = new Intent(ConstantUtil.UNIVERSAL_COPY_BROADCAST);
            copyIntent.setPackage(mContext.getPackageName());
            mContext.sendBroadcast(copyIntent);
        } else if (ShizukuBridge.isPermissionGranted()) {
            // AccessibilityService is not bound yet:
            // 1) Try to wake/rebind AccessibilityService via Shizuku and wait briefly (up to 700ms)
            // 2) If still unbound, extract REAL XML text nodes via Shizuku uiautomator (zero conflict when A11y isn't bound!)
            // 3) Only fall back to PP-OCRv6 visual boxes when the target app truly exposes no text nodes!
            mBgExecutor.execute(() -> {
                ShizukuBridge.enableAccessibilityViaShizuku(mContext);
                // Wait up to 2.0s for Android 15-17 AccessibilityManagerService to finish re-binding!
                for (int i = 0; i < 20; i++) {
                    if (BigBangMonitorService.isServiceRunning()) {
                        try {
                            Thread.sleep(180); // let configureServiceInfo settle
                        } catch (InterruptedException ignored) {
                        }
                        Intent copyIntent = new Intent(ConstantUtil.UNIVERSAL_COPY_BROADCAST);
                        copyIntent.setPackage(mContext.getPackageName());
                        mContext.sendBroadcast(copyIntent);
                        return;
                    }
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException ignored) {
                    }
                }
                // Only run Shizuku uiautomator if AccessibilityService is genuinely still NOT running!
                if (!BigBangMonitorService.isServiceRunning()) {
                    try {
                        ArrayList<CopyNode> xmlNodes = ShizukuBridge.dumpUiNodes();
                        if (xmlNodes != null && xmlNodes.size() >= 3) {
                            mainHandler.post(() -> {
                                Intent intent = new Intent(mContext, CopyActivity.class);
                                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                intent.putExtra(CopyActivity.EXTRA_NODE_BRIDGE_TOKEN, CopyActivity.stashNodesForIntent(xmlNodes));
                                intent.putExtra("source_package", "shizuku_ui");
                                intent.putExtra(CopyActivity.EXTRA_IS_OCR_MODE, false);
                                mContext.startActivity(intent);
                            });
                            return;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                runShizukuOcrBoxesCopy();
            });
        } else {
            ToastUtil.show("无障碍服务未运行，请在「历史」中心开启无障碍或授权 Shizuku");
        }
    }

    private void triggerOcrBoxesCopy() {
        if (BigBangMonitorService.isServiceRunning()) {
            Intent ocrBoxIntent = new Intent(ConstantUtil.UNIVERSAL_COPY_OCR_BOXES_BROADCAST);
            ocrBoxIntent.setPackage(mContext.getPackageName());
            mContext.sendBroadcast(ocrBoxIntent);
        } else if (ShizukuBridge.isPermissionGranted()) {
            runShizukuOcrBoxesCopy();
        } else {
            ToastUtil.show("请先开启无障碍服务或授权 Shizuku");
        }
    }

    private void runShizukuOcrBoxesCopy() {
        ToastUtil.enterCaptureQuietWindow();
        setTemporarilyHidden(true);
        // Capture cleanly FIRST with Toast suppressed so our Toast never obstructs or gets OCR'd!
        mainHandler.postDelayed(() -> mBgExecutor.execute(() -> {
            File outFile = new File(mContext.getCacheDir(), "shizuku_uc_ocr.png");
            boolean ok = ShizukuBridge.captureScreenToFile(outFile);
            setTemporarilyHidden(false);
            ToastUtil.exitCaptureQuietWindow();
            if (!ok) {
                ToastUtil.show("截屏失败，请检查 Shizuku 状态");
                return;
            }
            ToastUtil.show("已定格画面，PP-OCRv6 正在离线识别文字块…");
            Bitmap bmp = BitmapFactory.decodeFile(outFile.getAbsolutePath());
            if (bmp == null) {
                ToastUtil.show("截屏解码失败");
                return;
            }
            int sw = bmp.getWidth();
            int sh = bmp.getHeight();
            OfflineOcrEngine.recognizeBitmapWithBoxes(bmp, sw, sh, new OfflineOcrEngine.BoxCallback() {
                @Override
                public void onSuccess(ArrayList<CopyNode> nodes, String fullText) {
                    bmp.recycle();
                    Intent intent = new Intent(mContext, CopyActivity.class);
                    intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    intent.putExtra(CopyActivity.EXTRA_NODE_BRIDGE_TOKEN, CopyActivity.stashNodesForIntent(nodes));
                    intent.putExtra("source_package", "ocr_visual");
                    intent.putExtra(CopyActivity.EXTRA_IS_OCR_MODE, true);
                    intent.putExtra(CopyActivity.EXTRA_BG_IMAGE_PATH, outFile.getAbsolutePath());
                    intent.putExtra(CopyActivity.EXTRA_BG_WIDTH, sw);
                    intent.putExtra(CopyActivity.EXTRA_BG_HEIGHT, sh);
                    mContext.startActivity(intent);
                }

                @Override
                public void onError(Throwable throwable) {
                    bmp.recycle();
                    ToastUtil.show("未识别到屏幕文字: " + throwable.getMessage());
                }
            });
        }), 280);
    }

    private void startManualScrollMode() {
        if (!ensureMonitorServiceAlive("滚动采集")) {
            showFloatImageView();
            return;
        }
        setCollectingState(true, "停", 0);
        Intent intent = new Intent(ConstantUtil.VAULT_CONTINUOUS_START_BROADCAST);
        intent.setPackage(mContext.getPackageName());
        mContext.sendBroadcast(intent);
    }

    private void startAutoScrollMode() {
        if (!ensureMonitorServiceAlive("自动翻页采集")) {
            return;
        }
        setCollectingState(true, "自动", 0);
        Intent intent = new Intent(ConstantUtil.VAULT_AUTO_SCROLL_START_BROADCAST);
        intent.setPackage(mContext.getPackageName());
        mContext.sendBroadcast(intent);
    }

    private void startManualOcrScrollMode() {
        if (!ensureMonitorServiceAlive("手动滚+PP-OCRv6")) {
            return;
        }
        setCollectingState(true, "识图", 0);
        Intent intent = new Intent(ConstantUtil.VAULT_MANUAL_OCR_START_BROADCAST);
        intent.setPackage(mContext.getPackageName());
        mContext.sendBroadcast(intent);
    }

    private void stopActiveCollection() {
        if (!BigBangMonitorService.isServiceRunning()) {
            setCollectingState(false, null, 0);
            ToastUtil.show("无障碍服务未连接，请前往「历史」中心重新开启");
            return;
        }
        Intent intent = new Intent(ConstantUtil.VAULT_STOP_ANY_COLLECTION_BROADCAST);
        intent.setPackage(mContext.getPackageName());
        mContext.sendBroadcast(intent);
    }

    private void triggerSilentOfflineOcr() {
        ToastUtil.enterCaptureQuietWindow();
        setTemporarilyHidden(true);
        mainHandler.postDelayed(() -> {
            if (BigBangMonitorService.isServiceRunning()) {
                Intent intent = new Intent(ConstantUtil.VAULT_OFFLINE_OCR_BROADCAST);
                intent.setPackage(mContext.getPackageName());
                mContext.sendBroadcast(intent);
                mainHandler.postDelayed(() -> {
                    setTemporarilyHidden(false);
                    ToastUtil.exitCaptureQuietWindow();
                }, 600);
            } else if (ShizukuBridge.isPermissionGranted()) {
                runShizukuScreenOcr();
            } else {
                setTemporarilyHidden(false);
                ToastUtil.exitCaptureQuietWindow();
                Intent intent = new Intent(mContext, ScreenCaptureActivity.class);
                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                mContext.startActivity(intent);
            }
        }, 260);
    }

    private void runShizukuScreenOcr() {
        mBgExecutor.execute(() -> {
            File outFile = new File(mContext.getCacheDir(), "shizuku_ocr.png");
            boolean ok = ShizukuBridge.captureScreenToFile(outFile);
            setTemporarilyHidden(false);
            ToastUtil.exitCaptureQuietWindow();
            if (!ok) {
                ToastUtil.show("Shizuku 截屏失败，请检查 Shizuku 状态");
                return;
            }
            ToastUtil.show("已截屏，PP-OCRv6 正在离线识别…");
            OfflineOcrEngine.recognizeFile(outFile.getAbsolutePath(), new OfflineOcrEngine.Callback() {
                @Override
                public void onSuccess(String recognizedText) {
                    TextVaultManager.getInstance(mContext)
                            .addEntry("shizuku_screen", "Shizuku 离线 OCR", recognizedText, "Shizuku+离线OCR");
                    ToastUtil.show("PP-OCRv6 识别 " + recognizedText.length() + " 字（"
                            + OfflineOcrEngine.STATS.lastElapsedMs + "ms），已自动存入历史");
                    openBigBangWithText(recognizedText, true);
                }

                @Override
                public void onError(Throwable throwable) {
                    ToastUtil.show("离线 OCR 失败: " + throwable.getMessage());
                }
            });
        });
    }

    private void triggerShizukuDump() {
        if (!ShizukuBridge.isPermissionGranted()) {
            ToastUtil.show("请先在「历史」中心授予 Shizuku 权限");
            return;
        }
        ToastUtil.show("正在通过 Shizuku 深度抓取当前屏…");
        mBgExecutor.execute(() -> {
            try {
                List<String> texts = ShizukuBridge.dumpUiTexts();
                if (texts.isEmpty()) {
                    ToastUtil.show("Shizuku 未发现文本节点，建议改用「OCR」离线识图");
                    return;
                }
                String merged = TextUtils.join("\n", texts);
                TextVaultManager.getInstance(mContext)
                        .addEntry("shizuku_ui", "Shizuku 深度抓取", merged, "Shizuku UI树");
                ToastUtil.show("Shizuku 已抓取 " + merged.length() + " 字并存入历史");
                openBigBangWithText(merged, true);
            } catch (Throwable e) {
                ToastUtil.show("Shizuku 抓取失败: " + e.getMessage());
            }
        });
    }

    /**
     * Compact dark-glass overlay chooser when long-pressing "滚动" in the floating menu.
     */
    private void showScrollModePicker() {
        mainHandler.post(() -> {
            dismissModePicker();
            LinearLayout panel = new LinearLayout(mContext);
            panel.setOrientation(LinearLayout.VERTICAL);
            int p = ViewUtil.dp2px(12);
            panel.setPadding(p, p, p, p);

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#F01E2633"));
            bg.setCornerRadius(ViewUtil.dp2px(14));
            bg.setStroke(ViewUtil.dp2px(1), Color.parseColor("#44FFFFFF"));
            panel.setBackground(bg);

            TextView title = new TextView(mContext);
            title.setText("选择采集模式（自动保存并分词）");
            title.setTextColor(Color.parseColor("#90CAF9"));
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            title.setPadding(ViewUtil.dp2px(4), 0, ViewUtil.dp2px(4), ViewUtil.dp2px(8));
            panel.addView(title);

            panel.addView(makePickerOption("无缝连续滚动（微信自动切识图）", "#1E88E5", () -> {
                dismissModePicker();
                startManualScrollMode();
            }));
            panel.addView(makePickerOption("自动翻页采集（解放双手）", "#00ACC1", () -> {
                dismissModePicker();
                startAutoScrollMode();
            }));
            panel.addView(makePickerOption("连续滚动 + PP-OCRv6 识图（无需停顿）", "#8E24AA", () -> {
                dismissModePicker();
                startManualOcrScrollMode();
            }));
            panel.addView(makePickerOption("PP-OCRv6 视觉框选（全局识图）", "#F4511E", () -> {
                dismissModePicker();
                triggerOcrBoxesCopy();
            }));
            panel.addView(makePickerOption("📦 探测当前应用缓存文件并另存为", "#00897B", () -> {
                dismissModePicker();
                openAppCacheSniffer();
            }));
            panel.addView(makePickerOption("取消", "#455A64", this::dismissModePicker));

            int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
            WindowManager pickerWm = BigBangMonitorService.getBestOverlayWindowManager(mContext);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    BigBangMonitorService.getBestOverlayWindowType(),
                    flags,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.CENTER;

            panel.setOnTouchListener((v, event) -> {
                if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
                    dismissModePicker();
                    return true;
                }
                return false;
            });

            try {
                pickerWm.addView(panel, lp);
                mModePickerView = panel;
                mAttachedPickerWm = pickerWm;
            } catch (Throwable e) {
                try {
                    lp.type = NotificationHelper.getOverlayWindowType();
                    mWindowManager.addView(panel, lp);
                    mModePickerView = panel;
                    mAttachedPickerWm = mWindowManager;
                } catch (Throwable e2) {
                    ToastUtil.show("无法弹出采集模式选择器");
                }
            }
        });
    }

    /**
     * Dark-glass Screenshot Engine Chooser when long-pressing "截屏" in the floating menu.
     * Supports Auto (Normal -> Root -> Xposed FLAG_SECURE bypass) plus explicit manual mode selection.
     */
    private void showScreenshotModePicker() {
        mainHandler.post(() -> {
            dismissModePicker();
            String curMode = SmartScreenshotEngine.getPreferredMode();
            LinearLayout panel = new LinearLayout(mContext);
            panel.setOrientation(LinearLayout.VERTICAL);
            int p = ViewUtil.dp2px(12);
            panel.setPadding(p, p, p, p);

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#F21C2430"));
            bg.setCornerRadius(ViewUtil.dp2px(14));
            bg.setStroke(ViewUtil.dp2px(1), Color.parseColor("#44FFFFFF"));
            panel.setBackground(bg);

            TextView title = new TextView(mContext);
            title.setText("选择截屏方式（当前：" + SmartScreenshotEngine.getModeShortName(curMode) + " · 点选即刻截屏）");
            title.setTextColor(Color.parseColor("#FFE082"));
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            title.setPadding(ViewUtil.dp2px(4), 0, ViewUtil.dp2px(4), ViewUtil.dp2px(8));
            panel.addView(title);

            panel.addView(makePickerOption(
                    (SmartScreenshotEngine.MODE_AUTO.equals(curMode) ? "✓ " : "") + "🤖 智能自动（正常极速 / 黑屏自动破防）",
                    "#00897B", () -> {
                        dismissModePicker();
                        SmartScreenshotEngine.setPreferredMode(SmartScreenshotEngine.MODE_AUTO);
                        launchManualScreenshotWithMode(SmartScreenshotEngine.MODE_AUTO);
                    }));
            panel.addView(makePickerOption(
                    (SmartScreenshotEngine.MODE_XPOSED.equals(curMode) ? "✓ " : "") + "🛡️ Xposed/Vector 破防直绘（专治禁止截图/黑屏）",
                    "#8E24AA", () -> {
                        dismissModePicker();
                        SmartScreenshotEngine.setPreferredMode(SmartScreenshotEngine.MODE_XPOSED);
                        launchManualScreenshotWithMode(SmartScreenshotEngine.MODE_XPOSED);
                    }));
            panel.addView(makePickerOption(
                    (SmartScreenshotEngine.MODE_ROOT.equals(curMode) ? "✓ " : "") + "🔧 Root / Shizuku 底层截屏（screencap）",
                    "#1E88E5", () -> {
                        dismissModePicker();
                        SmartScreenshotEngine.setPreferredMode(SmartScreenshotEngine.MODE_ROOT);
                        launchManualScreenshotWithMode(SmartScreenshotEngine.MODE_ROOT);
                    }));
            panel.addView(makePickerOption(
                    (SmartScreenshotEngine.MODE_NORMAL.equals(curMode) ? "✓ " : "") + "⚡ 普通无障碍极速截屏（免弹窗）",
                    "#FB8C00", () -> {
                        dismissModePicker();
                        SmartScreenshotEngine.setPreferredMode(SmartScreenshotEngine.MODE_NORMAL);
                        launchManualScreenshotWithMode(SmartScreenshotEngine.MODE_NORMAL);
                    }));
            panel.addView(makePickerOption(
                    (SmartScreenshotEngine.MODE_MEDIA_PROJECTION.equals(curMode) ? "✓ " : "") + "✂️ 传统系统框选截屏（MediaProjection）",
                    "#546E7A", () -> {
                        dismissModePicker();
                        SmartScreenshotEngine.setPreferredMode(SmartScreenshotEngine.MODE_MEDIA_PROJECTION);
                        launchManualScreenshotWithMode(SmartScreenshotEngine.MODE_MEDIA_PROJECTION);
                    }));
            panel.addView(makePickerOption("取消", "#37474F", this::dismissModePicker));

            attachOverlayPickerPanel(panel, "无法弹出截屏模式选择器");
        });
    }

    /**
     * Dark-glass Extra Toolbox when long-pressing "全局" in the floating menu.
     * Hosts App Cache Sniffer ("缓存文件探测并另存为"), Visual OCR, Screenshot Engine, Offline Dict & Translate.
     */
    private void showExtraToolsPicker() {
        mainHandler.post(() -> {
            dismissModePicker();
            LinearLayout panel = new LinearLayout(mContext);
            panel.setOrientation(LinearLayout.VERTICAL);
            int p = ViewUtil.dp2px(12);
            panel.setPadding(p, p, p, p);

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#F21C2430"));
            bg.setCornerRadius(ViewUtil.dp2px(14));
            bg.setStroke(ViewUtil.dp2px(1), Color.parseColor("#44FFFFFF"));
            panel.setBackground(bg);

            TextView title = new TextView(mContext);
            title.setText("万能分词 · 扩展功能箱");
            title.setTextColor(Color.parseColor("#80CBC4"));
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            title.setPadding(ViewUtil.dp2px(4), 0, ViewUtil.dp2px(4), ViewUtil.dp2px(8));
            panel.addView(title);

            panel.addView(makePickerOption("📦 探测当前应用缓存文件并另存为", "#00897B", () -> {
                dismissModePicker();
                openAppCacheSniffer();
            }));
            panel.addView(makePickerOption("🛡️ 选择截屏方式（破防禁止截图 / 黑屏）", "#8E24AA", () -> {
                dismissModePicker();
                showScreenshotModePicker();
            }));
            panel.addView(makePickerOption("🔍 PP-OCRv6 视觉框选（全局识图）", "#F4511E", () -> {
                dismissModePicker();
                triggerOcrBoxesCopy();
            }));
            panel.addView(makePickerOption("📖 离线中英词典 / 字典 / 成语", "#1E88E5", () -> {
                dismissModePicker();
                openDirectDictOrTranslate(true);
            }));
            panel.addView(makePickerOption("🌐 智能多语种翻译（带英/美音标发音）", "#00ACC1", () -> {
                dismissModePicker();
                openDirectDictOrTranslate(false);
            }));
            panel.addView(makePickerOption("取消", "#455A64", this::dismissModePicker));

            attachOverlayPickerPanel(panel, "无法弹出扩展功能箱");
        });
    }

    private void openDirectDictOrTranslate(boolean dictMode) {
        try {
            Intent intent = new Intent(mContext, BigBangActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra(dictMode ? BigBangActivity.EXTRA_OPEN_DICT_DIRECT : BigBangActivity.EXTRA_OPEN_TRANS_DIRECT, true);
            mContext.startActivity(intent);
        } catch (Throwable e) {
            ToastUtil.show("打开工具失败: " + e.getMessage());
        }
    }

    private void attachOverlayPickerPanel(LinearLayout panel, String failToast) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        WindowManager pickerWm = BigBangMonitorService.getBestOverlayWindowManager(mContext);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                BigBangMonitorService.getBestOverlayWindowType(),
                flags,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.CENTER;

        panel.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
                dismissModePicker();
                return true;
            }
            return false;
        });

        try {
            pickerWm.addView(panel, lp);
            mModePickerView = panel;
            mAttachedPickerWm = pickerWm;
        } catch (Throwable e) {
            try {
                lp.type = NotificationHelper.getOverlayWindowType();
                mWindowManager.addView(panel, lp);
                mModePickerView = panel;
                mAttachedPickerWm = mWindowManager;
            } catch (Throwable e2) {
                ToastUtil.show(failToast);
            }
        }
    }

    private TextView makePickerOption(String label, String colorHex, Runnable action) {
        TextView tv = new TextView(mContext);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(ViewUtil.dp2px(16), ViewUtil.dp2px(10), ViewUtil.dp2px(16), ViewUtil.dp2px(10));
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(colorHex));
        d.setCornerRadius(ViewUtil.dp2px(8));
        tv.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ViewUtil.dp2px(6);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> action.run());
        return tv;
    }

    private void dismissModePicker() {
        if (mModePickerView != null) {
            try {
                WindowManager wm = mAttachedPickerWm != null ? mAttachedPickerWm : mWindowManager;
                wm.removeView(mModePickerView);
            } catch (Throwable ignored) {
            }
            mModePickerView = null;
            mAttachedPickerWm = null;
        }
    }

    public void showTipViewForStartActivity(Intent intent) {
        if (BigBangMonitorService.isSecondaryUser()) return;
        // NEVER hijack or delete the user's persistent edge floating ball!
        boolean persistentBallOn = SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false);
        boolean floatTrigger = SPHelper.getBoolean(ConstantUtil.USE_FLOAT_VIEW_TRIGGER, true);
        if (!floatTrigger || persistentBallOn || mIsCollecting) {
            if (!mIsCollecting) {
                BigBangMonitorService.launchActivitySafe(intent);
            }
            return;
        }
        if (floatTrigger || acrFloatView == null || isRemoved || isTempAdd) {
            isTempAdd = true;
            showFloatImageView();
            mainHandler.post(() -> {
                synchronized (ArcTipViewController.this) {
                    if (iconFloatView == null) return;
                    iconFloatView.clearAnimation();
                    iconFloatView.setOnTouchListener(null);
                    iconFloatView.setAlpha(0);
                    iconFloatView.setScaleX(0);
                    iconFloatView.setScaleY(0);
                    iconFloatView.animate().alpha(1).scaleX(1.0f).scaleY(1.0f).setDuration(600)
                            .setInterpolator(new AnticipateOvershootInterpolator())
                            .setListener(new Animator.AnimatorListener() {
                                @Override
                                public void onAnimationStart(Animator animation) {
                                }

                                @Override
                                public void onAnimationEnd(Animator animation) {
                                    isTempAdd = false;
                                }

                                @Override
                                public void onAnimationCancel(Animator animation) {
                                }

                                @Override
                                public void onAnimationRepeat(Animator animation) {
                                }
                            }).start();
                    iconFloatView.setOnClickListener(v -> {
                        try {
                            mContext.startActivity(intent);
                        } catch (Throwable e) {
                            e.printStackTrace();
                        }
                        removeViewRunnanble.run();
                        isTempAdd = false;
                    });
                }
            });
            mainHandler.removeCallbacks(showViewRunnable);
            mainHandler.removeCallbacks(removeViewRunnanble);
            mainHandler.postDelayed(removeViewRunnanble, 3000);
        } else {
            try {
                mContext.startActivity(intent);
            } catch (Throwable ignored) {
            }
        }
    }

    public void syncStates() {
        showBigBang = SPHelper.getBoolean(ConstantUtil.TOTAL_SWITCH, true);
        initArcMenu(archMenu);
        if (iconFloatView != null && !mIsCollecting) {
            iconFloatView.setAlpha(mCurrentIconAlpha);
        }
    }

    private void showArcMenuView() {
        dismissModePicker();
        final int seq = mOverlaySeq.incrementAndGet();
        // Always defer removeAllView + addView to next Looper frame so we NEVER remove iconFloatView
        // synchronously inside its own onTouch() callback (avoids Android 17 ViewRootImpl crash!)
        mainHandler.post(() -> {
            synchronized (ArcTipViewController.this) {
                if (seq != mOverlaySeq.get()) {
                    return;
                }
                try {
                    if (layoutParams == null) {
                        reuseSavedWindowMangerPosition();
                    }
                    mSavedBallY = layoutParams.y;
                    removeAllView();
                    if (acrFloatView == null || archMenu == null) {
                        recreateOverlayView(false);
                    }
                    int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
                    mArcLayoutParams = new WindowManager.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            BigBangMonitorService.getBestOverlayWindowType(),
                            flags,
                            PixelFormat.TRANSLUCENT);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        mArcLayoutParams.layoutInDisplayCutoutMode =
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                    }
                    int position = getArcPostion(mArcLayoutParams);
                    reMeasureHeight(position, mArcLayoutParams);
                    acrFloatView.setVisibility(View.VISIBLE);
                    acrFloatView.setOnTouchListener(ArcTipViewController.this);
                    initArcMenu(archMenu);
                    archMenu.refreshPathMenu(position);
                    if (addOverlayViewCompat(acrFloatView, mArcLayoutParams, false, true)) {
                        WindowManager wm = mAttachedArcWm != null ? mAttachedArcWm : mWindowManager;
                        try {
                            wm.updateViewLayout(acrFloatView, mArcLayoutParams);
                        } catch (Throwable ignored) {
                        }
                        archMenu.performClickShowMenu(position);
                        isRemoved = false;
                        isShowIcon = false;
                    } else {
                        // Never leave user without a sidebar if ArcMenu overlay attach failed!
                        showFloatImageView();
                    }
                } catch (Throwable e) {
                    e.printStackTrace();
                    showFloatImageView();
                }
            }
        });
    }

    private void reMeasureHeight(int position, WindowManager.LayoutParams lp) {
        refreshScreenSize();
        int maxPx = ViewUtil.dp2px(MAX_LENGTH);
        int baseY = (mSavedBallY >= 0) ? mSavedBallY : lp.y;
        int centeredY = baseY - ViewUtil.dp2px((MAX_LENGTH - MIN_LENGTH) / 2f);
        int maxAllowedY = Math.max(0, mScreenHeight - mStatusBarHeight - maxPx);
        lp.gravity = Gravity.TOP | (position == PathMenu.RIGHT_CENTER ? Gravity.RIGHT : Gravity.LEFT);
        lp.y = Math.max(0, Math.min(centeredY, maxAllowedY));
        lp.x = 0;
    }

    private void removeAllView() {
        if (acrFloatView == null || iconFloatView == null) {
            initView();
        }
        if (mWindowManager == null) {
            mWindowManager = (WindowManager) mContext.getSystemService(Context.WINDOW_SERVICE);
        }
        safeDetachView(acrFloatView, mAttachedArcWm);
        mAttachedArcWm = null;
        safeDetachView(iconFloatView, mAttachedIconWm);
        mAttachedIconWm = null;
        if (archMenu != null) {
            archMenu.reset();
        }
        if (acrFloatView != null) {
            acrFloatView.setVisibility(View.GONE);
            acrFloatView.setOnTouchListener(null);
        }
        if (iconFloatView != null) {
            iconFloatView.clearAnimation();
            iconFloatView.setVisibility(View.INVISIBLE);
            iconFloatView.setOnTouchListener(null);
        }
    }

    /**
     * Always expands cleanly as a full 180-degree semicircle inward (LEFT_CENTER or RIGHT_CENTER)
     * so all 5 labeled circular buttons have plenty of room and never clip off screen corners.
     */
    private int getArcPostion(WindowManager.LayoutParams lp) {
        refreshScreenSize();
        return mDockedLeft ? PathMenu.LEFT_CENTER : PathMenu.RIGHT_CENTER;
    }

    private void applyFullBallDrawableLocked() {
        File floatViewImage = new File(SettingFloatViewActivity.FLOATVIEW_IMAGE_PATH);
        if (floatViewImage.exists()) {
            if (floatViewImage.lastModified() != floatViewLastModified) {
                floatViewLastCache = new BitmapDrawable(SettingFloatViewActivity.FLOATVIEW_IMAGE_PATH);
                floatViewLastModified = floatViewImage.lastModified();
            }
        } else {
            if (floatViewLastModified != 0 || floatViewLastCache == null) {
                floatViewLastCache = mContext.getResources().getDrawable(R.drawable.float_view_bg);
                floatViewLastModified = 0;
            }
        }
        int ballPx = ViewUtil.dp2px(MIN_LENGTH);
        floatImageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        floatImageView.setImageDrawable(floatViewLastCache);
        floatImageView.setContentDescription(mContext.getString(R.string.float_view));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) floatImageView.getLayoutParams();
        lp.width = ballPx;
        lp.height = ballPx;
        floatImageView.setLayoutParams(lp);
        floatImageView.setPadding(padding, padding, padding, padding);
    }

    private void showFloatImageView() {
        if (layoutParams == null) {
            reuseSavedWindowMangerPosition();
        }
        final int seq = mOverlaySeq.incrementAndGet();
        mainHandler.post(() -> {
            synchronized (ArcTipViewController.this) {
                if (seq != mOverlaySeq.get()) {
                    return;
                }
                mainHandler.removeMessages(HIDETOEDGE);
                mainHandler.removeMessages(MOVETOEDGE);
                mainHandler.removeCallbacks(longPressRunnable);
                isMovingToEdge = false;
                isMoving = false;
                isLongPressed = false;
                refreshScreenSize();
                boolean isLand = (mScreenWidth > mScreenHeight);
                mLastIsLandscape = isLand;
                mLastScreenW = mScreenWidth;
                mLastScreenH = mScreenHeight;
                rotation = getCurrentRotationSafe();
                int targetPx = mIsCollecting ? ViewUtil.dp2px(58) : ViewUtil.dp2px(MIN_LENGTH);
                reuseSavedWindowMangerPosition(targetPx, targetPx);
                mIsHiddenToEdge = false;
                applyEdgeDockedGravity(layoutParams, mDockedLeft,
                        mSavedBallY >= 0 ? mSavedBallY : layoutParams.y, targetPx);
                removeAllView();
                try {
                    if (!mIsCollecting) {
                        applyFullBallDrawableLocked();
                    }
                    boolean shouldHide = mTemporarilyHidden || mHiddenByOverlayActivity;
                    iconFloatView.setAlpha(shouldHide ? 0f : (mIsCollecting ? 0.95f : mCurrentIconAlpha));
                    iconFloatView.setScaleX(1f);
                    iconFloatView.setScaleY(1f);
                    iconFloatView.setOnTouchListener(ArcTipViewController.this);
                    iconFloatView.setVisibility(shouldHide ? View.INVISIBLE : View.VISIBLE);
                    applyIconOrStopPillUi();
                    if (addOverlayViewCompat(iconFloatView, layoutParams, true, false)) {
                        isRemoved = false;
                        isShowIcon = true;
                        if (!mIsCollecting) {
                            mainHandler.sendEmptyMessageDelayed(HIDETOEDGE, 2200);
                        }
                    } else {
                        isRemoved = true;
                        isShowIcon = false;
                    }
                } catch (Throwable e) {
                    // Keep isRemoved = true so subsequent show() / self-heal retries cleanly!
                    isRemoved = true;
                    isShowIcon = false;
                    e.printStackTrace();
                }
            }
        });
    }

    public void showHideFloatImageView() {
        if (BigBangMonitorService.isSecondaryUser()) return;
        if (mHiddenByOverlayActivity || mTemporarilyHidden) {
            return;
        }
        if (!SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
            return;
        }
        if (layoutParams == null) {
            reuseSavedWindowMangerPosition();
        }
        if (isRemoved) {
            isRemoved = false;
            showFloatImageView();
        }
        if (!mIsCollecting) {
            mainHandler.removeMessages(HIDETOEDGE);
            mainHandler.post(() -> mainHandler.sendEmptyMessage(HIDETOEDGE));
        }
    }

    private void showFloatIcon() {
        mainHandler.post(() -> {
            synchronized (ArcTipViewController.this) {
                mainHandler.removeMessages(HIDETOEDGE);
                if (mIsCollecting) {
                    applyIconOrStopPillUi();
                    return;
                }
                applyFullBallDrawableLocked();
                int ballPx = ViewUtil.dp2px(MIN_LENGTH);
                reuseSavedWindowMangerPosition(ballPx, ballPx);
                mIsHiddenToEdge = false;
                if (!isMoving) {
                    applyEdgeDockedGravity(layoutParams, mDockedLeft,
                            mSavedBallY >= 0 ? mSavedBallY : layoutParams.y, ballPx);
                }
                updateIconLayoutSafe(layoutParams);
                if (!isMoving) {
                    mainHandler.sendEmptyMessageDelayed(HIDETOEDGE, 2200);
                }
            }
        });
    }

    private void reuseSavedWindowMangerPosition() {
        reuseSavedWindowMangerPosition(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void reuseSavedWindowMangerPosition(int widthVal, int heightVal) {
        if (layoutParams == null) {
            DisplayMetrics displayMetrics = new DisplayMetrics();
            mWindowManager.getDefaultDisplay().getMetrics(displayMetrics);
            density = displayMetrics.density;

            int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
            int type = NotificationHelper.getOverlayWindowType();
            refreshScreenSize();
            rotation = getCurrentRotationSafe();
            boolean isLand = (mScreenWidth > mScreenHeight);
            mLastIsLandscape = isLand;
            mLastScreenW = mScreenWidth;
            mLastScreenH = mScreenHeight;
            recallSavedPositionForOrientation(isLand, -1, -1);

            layoutParams = new WindowManager.LayoutParams(widthVal, heightVal, type, flags, PixelFormat.TRANSLUCENT);
            applyEdgeDockedGravity(layoutParams, mDockedLeft, mSavedBallY,
                    heightVal > 0 ? heightVal : ViewUtil.dp2px(MIN_LENGTH));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutParams.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
        } else {
            layoutParams.width = widthVal;
            layoutParams.height = heightVal;
        }
    }

    public synchronized void showForSettings() {
        if (BigBangMonitorService.isSecondaryUser()) return;
        isChangedColor = true;
        updateCurrentAlpha();
        float sizePercent = SPHelper.getFloat(ConstantUtil.FLOATVIEW_SIZE, 100) / 100f;
        mScaledTouchSlop = (int) (ViewUtil.dp2px(DEFAULT_MIN_WIDTH_HIDE) * sizePercent);
        MAX_LENGTH = DEFAULT_MAX_LENGTH * sizePercent;
        MIN_LENGTH = DEFAULT_MIN_LENGTH * sizePercent;
        isStick = SPHelper.getBoolean(ConstantUtil.FLOATVIEW_IS_STICK, false);
        mainHandler.removeCallbacks(removeViewRunnanble);
        mainHandler.removeCallbacks(showViewRunnable);
        isRemoved = false;
        showFloatImageView();
        if (!SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
            mainHandler.postDelayed(removeViewRunnanble, 3000);
        }
    }

    public synchronized void show() {
        if (BigBangMonitorService.isSecondaryUser()) {
            isRemoved = true;
            return;
        }
        if (!Settings.canDrawOverlays(mContext) && !BigBangMonitorService.isServiceRunning()) {
            isRemoved = true;
            return;
        }
        mainHandler.removeCallbacks(removeViewRunnanble);
        if (isRemoved || !isReallyVisible()) {
            isRemoved = false;
            showFloatImageView();
        } else {
            mainHandler.post(() -> {
                synchronized (ArcTipViewController.this) {
                    if (iconFloatView != null && iconFloatView.isAttachedToWindow()) {
                        boolean shouldHide = mTemporarilyHidden || mHiddenByOverlayActivity;
                        iconFloatView.setVisibility(shouldHide ? View.INVISIBLE : View.VISIBLE);
                        iconFloatView.setAlpha(shouldHide ? 0f : (mIsCollecting ? 0.95f : mCurrentIconAlpha));
                        iconFloatView.setScaleX(1f);
                        iconFloatView.setScaleY(1f);
                        onScreenOrientationChanged();
                    }
                }
            });
        }
    }

    public synchronized void remove() {
        mOverlaySeq.incrementAndGet();
        mainHandler.removeCallbacks(showViewRunnable);
        mainHandler.removeCallbacks(removeViewRunnanble);
        mainHandler.removeCallbacks(longPressRunnable);
        mainHandler.removeMessages(HIDETOEDGE);
        mainHandler.removeMessages(MOVETOEDGE);
        isMoving = false;
        isMovingToEdge = false;
        isLongPressed = false;
        dismissModePicker();
        removeAllView();
        isRemoved = true;
    }

    public boolean isRemoved() {
        return isRemoved;
    }

    Runnable removeViewRunnanble = new Runnable() {
        @Override
        public void run() {
            synchronized (ArcTipViewController.this) {
                if (iconFloatView == null) return;
                iconFloatView.setOnClickListener(null);
                iconFloatView.animate().alpha(0).scaleX(0).scaleY(0).setDuration(600)
                        .setInterpolator(new AnticipateOvershootInterpolator())
                        .setListener(new Animator.AnimatorListener() {
                            @Override
                            public void onAnimationStart(Animator animation) {
                            }

                            @Override
                            public void onAnimationEnd(Animator animation) {
                                if (!isTempAdd) {
                                    remove();
                                    isTempAdd = false;
                                    mainHandler.removeCallbacks(showViewRunnable);
                                    mainHandler.removeCallbacks(removeViewRunnanble);
                                    mainHandler.postDelayed(showViewRunnable, 1000);
                                }
                            }

                            @Override
                            public void onAnimationCancel(Animator animation) {
                            }

                            @Override
                            public void onAnimationRepeat(Animator animation) {
                            }
                        }).start();
            }
        }
    };

    Runnable showViewRunnable = this::showHideFloatImageView;

    @Override
    public boolean onTouch(View v, MotionEvent event) {
        try {
            return onTouchSafe(v, event);
        } catch (Throwable ignored) {
            isMoving = false;
            return true;
        }
    }

    private boolean onTouchSafe(View v, MotionEvent event) {
        if (!isShowIcon) {
            showFloatImageView();
            return false;
        }
        if (isMovingToEdge) {
            return true;
        }
        float x = event.getRawX();
        float y = event.getRawY();
        switch (event.getAction()) {
            case MotionEvent.ACTION_DOWN:
                mTouchStartX = x;
                mTouchStartY = y;
                isMoving = false;
                isLongPressed = false;
                mainHandler.removeMessages(HIDETOEDGE);
                if (isShowIcon && !mIsCollecting) {
                    mainHandler.postDelayed(longPressRunnable, 500);
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (isMoving || Math.abs(x - mTouchStartX) > mScaledTouchSlop
                        || Math.abs(y - mTouchStartY) > mScaledTouchSlop) {
                    boolean wasMoving = isMoving;
                    isMoving = true;
                    if (!mIsCollecting && !wasMoving) {
                        showFloatIcon();
                    }
                    mainHandler.removeCallbacks(longPressRunnable);
                    if (!isStick) {
                        updateViewPosition(x - iconFloatView.getWidth() / 2f, y - iconFloatView.getHeight());
                    }
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                mainHandler.removeCallbacks(longPressRunnable);
                boolean wasDraggedCancel = isMoving;
                isMoving = false;
                isLongPressed = false;
                mTouchStartX = mTouchStartY = 0;
                if (wasDraggedCancel) {
                    moveToEdge();
                } else if (!mIsCollecting && isShowIcon) {
                    mainHandler.removeMessages(HIDETOEDGE);
                    mainHandler.sendEmptyMessageDelayed(HIDETOEDGE, 2200);
                }
                break;
            case MotionEvent.ACTION_UP:
                boolean dragged = isMoving || Math.abs(x - mTouchStartX) > mScaledTouchSlop
                        || Math.abs(y - mTouchStartY) > mScaledTouchSlop;
                if (dragged) {
                    mainHandler.removeCallbacks(longPressRunnable);
                } else {
                    if (!isLongPressed) {
                        mainHandler.removeCallbacks(longPressRunnable);
                        UrlCountUtil.onEvent(UrlCountUtil.CLICK_TIPVIEW_IMAAGEVIEW);
                        if (!isMoving) {
                            if (mIsCollecting) {
                                stopActiveCollection();
                            } else {
                                showArcMenuView();
                            }
                            mTouchStartX = mTouchStartY = 0;
                            return true;
                        }
                    }
                }
                isMoving = false;
                if (!isStick) {
                    updateViewPosition(x - iconFloatView.getWidth() / 2f, y - iconFloatView.getHeight());
                }
                mTouchStartX = mTouchStartY = 0;
                moveToEdge();
                break;
            case MotionEvent.ACTION_OUTSIDE:
                if (!isShowIcon) {
                    showFloatImageView();
                }
                break;
        }
        return true;
    }

    private synchronized void updateViewPosition(float x, float y) {
        layoutParams.x = Math.max(0, (int) x);
        layoutParams.y = Math.max(0, (int) y);
        layoutParams.gravity = Gravity.TOP | Gravity.LEFT;
        updateIconLayoutSafe(layoutParams);
    }

    private void moveToEdge() {
        mainHandler.post(() -> {
            if (layoutParams == null) return;
            isMovingToEdge = true;
            mainHandler.removeMessages(HIDETOEDGE);
            mainHandler.removeMessages(MOVETOEDGE);
            rotation = getCurrentRotationSafe();
            refreshScreenSize();
            int curW = (layoutParams.width > 0) ? layoutParams.width : ViewUtil.dp2px(MIN_LENGTH);
            int curH = (layoutParams.height > 0) ? layoutParams.height : ViewUtil.dp2px(MIN_LENGTH);
            layoutParams.y = Math.max(0, Math.min(layoutParams.y, Math.max(0, mScreenHeight - curH)));
            // Convert current Gravity.RIGHT coordinates cleanly if needed before animating in TOP|LEFT space
            if ((layoutParams.gravity & Gravity.RIGHT) == Gravity.RIGHT) {
                layoutParams.gravity = Gravity.TOP | Gravity.LEFT;
                layoutParams.x = Math.max(0, mScreenWidth - curW - layoutParams.x);
            }
            int centerX = layoutParams.x + curW / 2;
            mDockedLeft = (centerX < mScreenWidth / 2);
            int desX = mDockedLeft ? 0 : Math.max(0, mScreenWidth - curW);
            mainHandler.sendMessage(mainHandler.obtainMessage(MOVETOEDGE, desX));
        });
    }

    public synchronized void addActionListener(ActionListener actionListener) {
        if (!mActionListener.contains(actionListener)) {
            mActionListener.add(actionListener);
        }
    }

    public synchronized void removeActionListener(ActionListener actionListener) {
        mActionListener.remove(actionListener);
    }

    public interface ActionListener {
        void isShow(boolean isShow);

        boolean longPressed();
    }

    private final Runnable longPressRunnable = new Runnable() {
        @Override
        public void run() {
            isLongPressed = true;
            vibrateShort();
            for (ActionListener listener : mActionListener) {
                if (listener.longPressed()) {
                    UrlCountUtil.onEvent(UrlCountUtil.CLICK_TIPVIEW_SETTING_ACTICITY);
                    break;
                }
            }
        }
    };
}
