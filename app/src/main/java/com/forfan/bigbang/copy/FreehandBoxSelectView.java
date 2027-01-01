package com.forfan.bigbang.copy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * DefuSnap-style Freehand Box-Select Overlay ("框选改字"):
 * Drag a tight rectangle around ANY single word, number, line, or image text anywhere on screen
 * (zero dependency on Accessibility node bounds or Vector injection!).
 */
public class FreehandBoxSelectView extends View {

    public interface OnBoxSelectedListener {
        void onBoxSelected(Rect viewRect);
        void onCancelled();
    }

    private final float mDensity;
    private OnBoxSelectedListener mListener;
    private float mStartX, mStartY, mCurX, mCurY;
    private boolean mDragging = false;

    private final Paint mScrimPaint = new Paint();
    private final Paint mBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mCornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mPillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public FreehandBoxSelectView(Context context) {
        super(context);
        mDensity = context.getResources().getDisplayMetrics().density;
        mScrimPaint.setColor(Color.parseColor("#55000000"));
        mBorderPaint.setStyle(Paint.Style.STROKE);
        mBorderPaint.setColor(Color.parseColor("#FFFFD54F"));
        mBorderPaint.setStrokeWidth(2.2f * mDensity);
        mCornerPaint.setStyle(Paint.Style.FILL);
        mCornerPaint.setColor(Color.parseColor("#FFFFD54F"));
        mPillPaint.setColor(Color.parseColor("#DD1C2430"));
        mTextPaint.setColor(Color.WHITE);
        mTextPaint.setTextSize(13f * mDensity);
        mTextPaint.setFakeBoldText(true);
        mTextPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void start(OnBoxSelectedListener listener) {
        mListener = listener;
        mDragging = false;
        setVisibility(VISIBLE);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int vw = getWidth(), vh = getHeight();
        if (vw <= 0 || vh <= 0) return;

        if (!mDragging) {
            canvas.drawRect(0, 0, vw, vh, mScrimPaint);
        } else {
            float l = Math.min(mStartX, mCurX);
            float t = Math.min(mStartY, mCurY);
            float r = Math.max(mStartX, mCurX);
            float b = Math.max(mStartY, mCurY);
            // Draw dim scrim ONLY outside the selected rectangle so the target text stays 100% clear!
            canvas.drawRect(0, 0, vw, t, mScrimPaint);
            canvas.drawRect(0, b, vw, vh, mScrimPaint);
            canvas.drawRect(0, t, l, b, mScrimPaint);
            canvas.drawRect(r, t, vw, b, mScrimPaint);

            canvas.drawRect(l, t, r, b, mBorderPaint);
            float cr = 4f * mDensity;
            canvas.drawCircle(l, t, cr, mCornerPaint);
            canvas.drawCircle(r, t, cr, mCornerPaint);
            canvas.drawCircle(l, b, cr, mCornerPaint);
            canvas.drawCircle(r, b, cr, mCornerPaint);
        }

        String hint = mDragging
                ? ("✂️ 松手即精确改字  " + Math.round(Math.abs(mCurX - mStartX)) + " × " + Math.round(Math.abs(mCurY - mStartY)))
                : "✂️ 拖动框选要修改的单个词或某一行文字（点击空白取消）";
        float pillW = Math.min(vw - 24f * mDensity, mTextPaint.measureText(hint) + 32f * mDensity);
        float pillTop = 52f * mDensity;
        RectF pillRect = new RectF((vw - pillW) / 2f, pillTop, (vw + pillW) / 2f, pillTop + 34f * mDensity);
        canvas.drawRoundRect(pillRect, 17f * mDensity, 17f * mDensity, mPillPaint);
        canvas.drawText(hint, vw / 2f, pillRect.centerY() + 4.5f * mDensity, mTextPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (getVisibility() != VISIBLE) return false;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mStartX = ev.getX();
                mStartY = ev.getY();
                mCurX = mStartX;
                mCurY = mStartY;
                mDragging = true;
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                mCurX = Math.max(0f, Math.min(getWidth(), ev.getX()));
                mCurY = Math.max(0f, Math.min(getHeight(), ev.getY()));
                invalidate();
                return true;
            case MotionEvent.ACTION_UP: {
                mDragging = false;
                setVisibility(GONE);
                int l = Math.round(Math.min(mStartX, mCurX));
                int t = Math.round(Math.min(mStartY, mCurY));
                int r = Math.round(Math.max(mStartX, mCurX));
                int b = Math.round(Math.max(mStartY, mCurY));
                int minPx = Math.round(18f * mDensity);
                if (mListener != null) {
                    if ((r - l) >= minPx && (b - t) >= minPx) {
                        mListener.onBoxSelected(new Rect(l, t, r, b));
                    } else {
                        mListener.onCancelled();
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                mDragging = false;
                setVisibility(GONE);
                if (mListener != null) mListener.onCancelled();
                return true;
        }
        return true;
    }
}
