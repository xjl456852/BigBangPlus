package com.forfan.bigbang.copy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

/**
 * Fullscreen container for CopyNodeViews supporting both:
 * 1. Instant 1-tap selection toggle on individual boxes
 * 2. Smooth Long-Press (~250ms) + Drag multi-select across any boxes the finger sweeps over,
 *    complete with a live glowing sweep ribbon and dense path interpolation so fast swipes
 *    never skip narrow single-line text boxes.
 */
public class SwipeSelectContainer extends FrameLayout {

    public interface OnSwipeSelectListener {
        void onSwipeSelectStart(float x, float y);
        void onSwipeSelectMove(float fromX, float fromY, float toX, float toY);
        void onSwipeSelectEnd();
    }

    private static final long LONG_PRESS_DELAY_MS = 250L;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final int mTouchSlop;
    private final Path mTrailPath = new Path();
    private final Paint mOuterGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mInnerCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mFingerDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private OnSwipeSelectListener mListener;
    private boolean mSwipeEnabled = true;
    private boolean mLongPressPending = false;
    private boolean mSwipeActive = false;
    private float mDownX;
    private float mDownY;
    private float mLastX;
    private float mLastY;
    private float mFingerX;
    private float mFingerY;
    private long mDownTimeMs;

    private final Runnable mLongPressRunnable = () -> {
        if (!mLongPressPending) return;
        mLongPressPending = false;
        mSwipeActive = true;
        mLastX = mDownX;
        mLastY = mDownY;
        mFingerX = mDownX;
        mFingerY = mDownY;
        mTrailPath.reset();
        mTrailPath.moveTo(mDownX, mDownY);

        // Cancel any pressed child CopyNodeView so releasing the finger never fires a stray click
        try {
            MotionEvent cancelEv = MotionEvent.obtain(
                    mDownTimeMs, android.os.SystemClock.uptimeMillis(),
                    MotionEvent.ACTION_CANCEL, mDownX, mDownY, 0);
            super.dispatchTouchEvent(cancelEv);
            cancelEv.recycle();
        } catch (Throwable ignored) {
        }

        if (mListener != null) {
            mListener.onSwipeSelectStart(mDownX, mDownY);
        }
        invalidate();
    };

    public SwipeSelectContainer(Context context) {
        this(context, null);
    }

    public SwipeSelectContainer(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public SwipeSelectContainer(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        mOuterGlowPaint.setStyle(Paint.Style.STROKE);
        mOuterGlowPaint.setStrokeCap(Paint.Cap.ROUND);
        mOuterGlowPaint.setStrokeJoin(Paint.Join.ROUND);
        mOuterGlowPaint.setStrokeWidth(dp(18));
        mOuterGlowPaint.setColor(Color.parseColor("#4D29B6F6"));

        mInnerCorePaint.setStyle(Paint.Style.STROKE);
        mInnerCorePaint.setStrokeCap(Paint.Cap.ROUND);
        mInnerCorePaint.setStrokeJoin(Paint.Join.ROUND);
        mInnerCorePaint.setStrokeWidth(dp(5));
        mInnerCorePaint.setColor(Color.parseColor("#DD81D4FA"));

        mFingerDotPaint.setStyle(Paint.Style.FILL);
        mFingerDotPaint.setColor(Color.parseColor("#CC29B6F6"));
    }

    public void setOnSwipeSelectListener(OnSwipeSelectListener listener) {
        mListener = listener;
    }

    public void setSwipeEnabled(boolean enabled) {
        mSwipeEnabled = enabled;
        if (!enabled) {
            mLongPressPending = false;
            mSwipeActive = false;
            mHandler.removeCallbacks(mLongPressRunnable);
            mTrailPath.reset();
            invalidate();
        }
    }

    public boolean isSwipeActive() {
        return mSwipeActive;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev == null || !mSwipeEnabled) return super.dispatchTouchEvent(ev);
        int action = ev.getActionMasked();
        float x = ev.getX();
        float y = ev.getY();

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                mHandler.removeCallbacks(mLongPressRunnable);
                mDownX = x;
                mDownY = y;
                mLastX = x;
                mLastY = y;
                mDownTimeMs = ev.getDownTime();
                mSwipeActive = false;
                mLongPressPending = true;
                mHandler.postDelayed(mLongPressRunnable, LONG_PRESS_DELAY_MS);
                // Allow normal child click handling if user releases quickly
                super.dispatchTouchEvent(ev);
                return true;

            case MotionEvent.ACTION_MOVE:
                if (mSwipeActive) {
                    mFingerX = x;
                    mFingerY = y;
                    mTrailPath.lineTo(x, y);
                    if (mListener != null) {
                        mListener.onSwipeSelectMove(mLastX, mLastY, x, y);
                    }
                    mLastX = x;
                    mLastY = y;
                    invalidate();
                    return true;
                }
                if (mLongPressPending) {
                    float dx = x - mDownX;
                    float dy = y - mDownY;
                    if ((dx * dx + dy * dy) > (float) mTouchSlop * mTouchSlop) {
                        mLongPressPending = false;
                        mHandler.removeCallbacks(mLongPressRunnable);
                    }
                }
                return super.dispatchTouchEvent(ev);

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mLongPressPending = false;
                mHandler.removeCallbacks(mLongPressRunnable);
                if (mSwipeActive) {
                    mSwipeActive = false;
                    mTrailPath.reset();
                    invalidate();
                    if (mListener != null) {
                        mListener.onSwipeSelectEnd();
                    }
                    return true;
                }
                return super.dispatchTouchEvent(ev);

            default:
                if (mSwipeActive) {
                    return true;
                }
                return super.dispatchTouchEvent(ev);
        }
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (mSwipeActive && !mTrailPath.isEmpty()) {
            canvas.drawPath(mTrailPath, mOuterGlowPaint);
            canvas.drawPath(mTrailPath, mInnerCorePaint);
            canvas.drawCircle(mFingerX, mFingerY, dp(10), mFingerDotPaint);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        mLongPressPending = false;
        mSwipeActive = false;
        mHandler.removeCallbacks(mLongPressRunnable);
        super.onDetachedFromWindow();
    }

    private float dp(float v) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
