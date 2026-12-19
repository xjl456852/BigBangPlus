package com.forfan.bigbang.vault;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.TextView;

import com.forfan.bigbang.BigBangApp;
import com.forfan.bigbang.R;
import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.util.NotificationHelper;
import com.forfan.bigbang.util.ToastUtil;

/**
 * Crash-proof IME-Companion Floating Quick History Pill ("📋 历史") (v2.2.2).
 *
 * Stability guarantees on Android 17:
 * - Tracks mIsDragging so TYPE_WINDOWS_CHANGED fired by updateViewLayout() during dragging
 *   can NEVER tear down mPillView mid-touch!
 * - Always defers removeView() via Handler.post() — never removes the view synchronously inside onTouch()!
 * - Uses ContextThemeWrapper(AppTheme) and full defensive try/catch around all WindowManager ops.
 */
public final class ImeQuickPillController {

    private static volatile ImeQuickPillController sInstance;

    private final Context mAppContext;
    private final Context mUiContext;
    private final WindowManager mWindowManager;
    private WindowManager mAttachedWm;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private TextView mPillView;
    private WindowManager.LayoutParams mLp;
    private volatile boolean mAttached = false;
    private volatile boolean mIsDragging = false;
    private boolean mSuppressedThisImeSession = false;
    private String mTargetPkg = "";
    private int mUserYOffsetPx = 0;

    private ImeQuickPillController(Context context) {
        mAppContext = context.getApplicationContext();
        mUiContext = new ContextThemeWrapper(mAppContext, R.style.AppTheme);
        mWindowManager = (WindowManager) mAppContext.getSystemService(Context.WINDOW_SERVICE);
    }

    public static ImeQuickPillController getInstance() {
        if (sInstance == null) {
            synchronized (ImeQuickPillController.class) {
                if (sInstance == null) {
                    sInstance = new ImeQuickPillController(BigBangApp.getInstance());
                }
            }
        }
        return sInstance;
    }

    public boolean isDragging() {
        return mIsDragging;
    }

    public void onImeStateChanged(final boolean imeVisible, final int imeTopPx, final String activePkg) {
        // Never mutate or remove the pill while the user's finger is actively dragging it!
        if (mIsDragging) {
            return;
        }
        mMainHandler.post(() -> {
            try {
                if (mIsDragging) {
                    return;
                }
                if (!imeVisible) {
                    mSuppressedThisImeSession = false;
                    hideInternal();
                    return;
                }
                if (!TextVaultManager.isImeQuickPillEnabled()
                        || mSuppressedThisImeSession
                        || QuickVaultOverlayController.getInstance().isShowing()
                        || (!Settings.canDrawOverlays(mAppContext) && !BigBangMonitorService.isServiceRunning())) {
                    hideInternal();
                    return;
                }
                if (activePkg != null && (mAppContext.getPackageName().equals(activePkg)
                        || "com.android.systemui".equals(activePkg))) {
                    hideInternal();
                    return;
                }
                mTargetPkg = activePkg == null ? "" : activePkg;
                showOrUpdateInternal(imeTopPx);
            } catch (Throwable ignored) {
            }
        });
    }

    public void hideTemporarily() {
        mIsDragging = false;
        mMainHandler.post(this::hideInternal);
    }

    private void hideDeferred() {
        mMainHandler.post(this::hideInternal);
    }

    private void showOrUpdateInternal(int imeTopPx) {
        try {
            DisplayMetrics dm = new DisplayMetrics();
            try {
                mWindowManager.getDefaultDisplay().getRealMetrics(dm);
            } catch (Throwable ignored) {
            }
            int screenH = dm.heightPixels > 0 ? dm.heightPixels : 2400;
            int defaultY = (imeTopPx > dp(120) && imeTopPx < screenH - dp(80))
                    ? (imeTopPx - dp(96))
                    : (int) (screenH * 0.45f);
            int targetY = Math.max(dp(90), Math.min(screenH - dp(120), defaultY + mUserYOffsetPx));

            if (mAttached && mPillView != null && mLp != null && mPillView.isAttachedToWindow()) {
                if (Math.abs(mLp.y - targetY) > dp(10)) {
                    mLp.y = targetY;
                    try {
                        WindowManager wm = mAttachedWm != null ? mAttachedWm : mWindowManager;
                        wm.updateViewLayout(mPillView, mLp);
                    } catch (Throwable ignored) {
                    }
                }
                return;
            }

            // Clean any stale reference before re-adding
            hideInternal();

            TextView pill = new TextView(mUiContext);
            pill.setText("📋 历史");
            pill.setTextColor(Color.WHITE);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            pill.getPaint().setFakeBoldText(true);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(11), dp(7), dp(12), dp(7));
            GradientDrawable bg = new GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{Color.parseColor("#E61E293B"), Color.parseColor("#E6283593")});
            float r = dp(18);
            bg.setCornerRadii(new float[]{r, r, 0, 0, 0, 0, r, r});
            bg.setStroke(dp(1), Color.parseColor("#8800BFA5"));
            pill.setBackground(bg);
            pill.setElevation(dp(6));

            WindowManager targetWm = BigBangMonitorService.getBestOverlayWindowManager(mAppContext);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    BigBangMonitorService.getBestOverlayWindowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.RIGHT;
            lp.x = 0;
            lp.y = targetY;

            final int slop = ViewConfiguration.get(mAppContext).getScaledTouchSlop();
            pill.setOnTouchListener(new View.OnTouchListener() {
                float downRawY;
                int startY;
                boolean dragging;
                boolean longPressHandled;
                final Runnable longPressTask = () -> {
                    if (!dragging && mAttached) {
                        longPressHandled = true;
                        mIsDragging = false;
                        mSuppressedThisImeSession = true;
                        hideDeferred();
                        ToastUtil.show("本次输入已隐藏快捷按钮，下次弹出键盘自动恢复");
                    }
                };

                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    try {
                        switch (event.getActionMasked()) {
                            case MotionEvent.ACTION_DOWN:
                                downRawY = event.getRawY();
                                startY = mLp != null ? mLp.y : targetY;
                                dragging = false;
                                mIsDragging = false;
                                longPressHandled = false;
                                mMainHandler.removeCallbacks(longPressTask);
                                mMainHandler.postDelayed(longPressTask, 520);
                                return true;
                            case MotionEvent.ACTION_MOVE:
                                float dy = event.getRawY() - downRawY;
                                if (!dragging && Math.abs(dy) > slop) {
                                    dragging = true;
                                    mIsDragging = true;
                                    mMainHandler.removeCallbacks(longPressTask);
                                }
                                if (dragging && mLp != null && mPillView != null && mPillView.isAttachedToWindow()) {
                                    int ny = Math.max(dp(80), Math.min(screenH - dp(100), (int) (startY + dy)));
                                    mLp.y = ny;
                                    mUserYOffsetPx = ny - defaultY;
                                    WindowManager wm = mAttachedWm != null ? mAttachedWm : mWindowManager;
                                    if (wm != null) {
                                        wm.updateViewLayout(mPillView, mLp);
                                    }
                                }
                                return true;
                            case MotionEvent.ACTION_UP:
                                mMainHandler.removeCallbacks(longPressTask);
                                boolean wasDrag = dragging;
                                dragging = false;
                                mIsDragging = false;
                                if (!wasDrag && !longPressHandled) {
                                    final String pkg = mTargetPkg;
                                    hideDeferred();
                                    mMainHandler.postDelayed(() -> QuickVaultOverlayController.getInstance().show(pkg), 30);
                                }
                                return true;
                            case MotionEvent.ACTION_CANCEL:
                                mMainHandler.removeCallbacks(longPressTask);
                                dragging = false;
                                mIsDragging = false;
                                return true;
                        }
                    } catch (Throwable ignored) {
                        dragging = false;
                        mIsDragging = false;
                    }
                    return true;
                }
            });

            try {
                targetWm.addView(pill, lp);
                mAttachedWm = targetWm;
                mPillView = pill;
                mLp = lp;
                mAttached = true;
            } catch (Throwable ignored) {
                try {
                    lp.type = NotificationHelper.getOverlayWindowType();
                    mWindowManager.addView(pill, lp);
                    mAttachedWm = mWindowManager;
                    mPillView = pill;
                    mLp = lp;
                    mAttached = true;
                } catch (Throwable ignored2) {
                    mAttached = false;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void hideInternal() {
        mIsDragging = false;
        if (mPillView != null) {
            try {
                if (mPillView.isAttachedToWindow()) {
                    WindowManager wm = mAttachedWm != null ? mAttachedWm : mWindowManager;
                    if (wm != null) {
                        wm.removeView(mPillView);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        mPillView = null;
        mLp = null;
        mAttachedWm = null;
        mAttached = false;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, mAppContext.getResources().getDisplayMetrics());
    }
}
