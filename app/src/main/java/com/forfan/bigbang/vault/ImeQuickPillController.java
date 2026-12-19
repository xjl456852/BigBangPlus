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
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.TextView;

import com.forfan.bigbang.BigBangApp;
import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.util.NotificationHelper;
import com.forfan.bigbang.util.ToastUtil;

/**
 * Sleek IME-Companion Floating Quick History Pill ("📋 历史") for v2.0.2.
 *
 * Why this exists:
 * - Apps like WeChat 8.0.52+ ("可按住 转文字" CustomTextView) intercept touch events on their chat input box
 *   and suppress Accessibility click/selection events on the 2nd tap.
 * - Whenever the soft keyboard opens in ANY app (WeChat, QQ, Browser, Enterprise Apps, Games),
 *   this feather-light non-focusable pill glides smoothly onto the screen edge right above the keyboard.
 * - 1 tap opens the Obsidian-Glass Quick History + Search + In-Place Jieba 炸词粘贴 overlay immediately!
 * - Auto-vanishes the instant the keyboard closes (zero clutter, zero focus steal, draggable vertically).
 */
public final class ImeQuickPillController {

    private static volatile ImeQuickPillController sInstance;

    private final Context mContext;
    private final WindowManager mWindowManager;
    private WindowManager mAttachedWm;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private TextView mPillView;
    private WindowManager.LayoutParams mLp;
    private boolean mAttached = false;
    private boolean mSuppressedThisImeSession = false;
    private String mTargetPkg = "";
    private int mUserYOffsetPx = 0;

    private ImeQuickPillController(Context context) {
        mContext = context.getApplicationContext();
        mWindowManager = (WindowManager) mContext.getSystemService(Context.WINDOW_SERVICE);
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

    public void onImeStateChanged(final boolean imeVisible, final int imeTopPx, final String activePkg) {
        mMainHandler.post(() -> {
            if (!imeVisible) {
                mSuppressedThisImeSession = false;
                hideInternal();
                return;
            }
            if (!TextVaultManager.isImeQuickPillEnabled()
                    || mSuppressedThisImeSession
                    || QuickVaultOverlayController.getInstance().isShowing()
                    || (!Settings.canDrawOverlays(mContext) && !BigBangMonitorService.isServiceRunning())) {
                hideInternal();
                return;
            }
            if (activePkg != null && (mContext.getPackageName().equals(activePkg)
                    || "com.android.systemui".equals(activePkg))) {
                hideInternal();
                return;
            }
            mTargetPkg = activePkg == null ? "" : activePkg;
            showOrUpdateInternal(imeTopPx);
        });
    }

    public void hideTemporarily() {
        mMainHandler.post(this::hideInternal);
    }

    private void showOrUpdateInternal(int imeTopPx) {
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

        if (mAttached && mPillView != null && mLp != null) {
            if (Math.abs(mLp.y - targetY) > dp(8)) {
                mLp.y = targetY;
                try {
                    WindowManager wm = mAttachedWm != null ? mAttachedWm : mWindowManager;
                    wm.updateViewLayout(mPillView, mLp);
                } catch (Throwable ignored) {
                }
            }
            return;
        }

        TextView pill = new TextView(mContext);
        pill.setText("📋 历史");
        pill.setTextColor(Color.WHITE);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        pill.getPaint().setFakeBoldText(true);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(11), dp(7), dp(12), dp(7));
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Color.parseColor("#E61E293B"), Color.parseColor("#E6283593")});
        // Rounded pill docked flush to right screen edge
        float r = dp(18);
        bg.setCornerRadii(new float[]{r, r, 0, 0, 0, 0, r, r});
        bg.setStroke(dp(1), Color.parseColor("#8800BFA5"));
        pill.setBackground(bg);
        pill.setElevation(dp(6));

        WindowManager targetWm = BigBangMonitorService.getBestOverlayWindowManager(mContext);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                BigBangMonitorService.getBestOverlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.x = 0;
        lp.y = targetY;

        final int slop = ViewConfiguration.get(mContext).getScaledTouchSlop();
        pill.setOnTouchListener(new View.OnTouchListener() {
            float downRawY;
            int startY;
            long downTime;
            boolean dragging;
            boolean longPressHandled;
            final Runnable longPressTask = () -> {
                if (!dragging && mAttached) {
                    longPressHandled = true;
                    mSuppressedThisImeSession = true;
                    hideInternal();
                    ToastUtil.show("本次输入已隐藏快捷按钮，下次弹出键盘自动恢复");
                }
            };

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawY = event.getRawY();
                        startY = mLp != null ? mLp.y : targetY;
                        downTime = System.currentTimeMillis();
                        dragging = false;
                        longPressHandled = false;
                        mMainHandler.postDelayed(longPressTask, 520);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dy = event.getRawY() - downRawY;
                        if (!dragging && Math.abs(dy) > slop) {
                            dragging = true;
                            mMainHandler.removeCallbacks(longPressTask);
                        }
                        if (dragging && mLp != null && mPillView != null) {
                            int ny = Math.max(dp(80), Math.min(screenH - dp(100), (int) (startY + dy)));
                            mLp.y = ny;
                            mUserYOffsetPx = ny - defaultY;
                            try {
                                WindowManager wm = mAttachedWm != null ? mAttachedWm : mWindowManager;
                                wm.updateViewLayout(mPillView, mLp);
                            } catch (Throwable ignored) {
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        mMainHandler.removeCallbacks(longPressTask);
                        if (!dragging && !longPressHandled) {
                            hideInternal();
                            QuickVaultOverlayController.getInstance().show(mTargetPkg);
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        mMainHandler.removeCallbacks(longPressTask);
                        return true;
                }
                return false;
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
    }

    private void hideInternal() {
        if (mAttached && mPillView != null) {
            try {
                WindowManager wm = mAttachedWm != null ? mAttachedWm : mWindowManager;
                wm.removeView(mPillView);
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
                TypedValue.COMPLEX_UNIT_DIP, v, mContext.getResources().getDisplayMetrics());
    }
}
