package com.forfan.bigbang.copy;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Photoshop-style Fullscreen Magnifying Loupe Eyedropper ("点屏取色器"):
 * - Drag finger anywhere over the captured screen bitmap;
 * - Displays a crisp 7x pixel-grid circular loupe right above your finger with live color ring & #RRGGBB code;
 * - Lift finger to immediately pick that exact pixel color!
 */
public class ScreenEyedropperOverlayView extends View {

    public interface OnPickListener {
        void onColorPicked(int color);
        void onCancelled();
    }

    private final float mDensity;
    private Bitmap mSourceBitmap;
    private OnPickListener mListener;
    private float mTouchX = -1f, mTouchY = -1f;
    private int mPickedColor = Color.BLACK;
    private boolean mHasSample = false;

    private final Paint mBitmapPaint = new Paint();
    private final Paint mGridPaint = new Paint();
    private final Paint mCenterBoxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mPillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mClipPath = new Path();

    public ScreenEyedropperOverlayView(Context context) {
        super(context);
        mDensity = context.getResources().getDisplayMetrics().density;
        mBitmapPaint.setFilterBitmap(false); // Crisp nearest-neighbor pixels inside loupe!
        mGridPaint.setColor(Color.parseColor("#33FFFFFF"));
        mGridPaint.setStrokeWidth(1f);
        mCenterBoxPaint.setStyle(Paint.Style.STROKE);
        mCenterBoxPaint.setColor(Color.parseColor("#FFFFD54F"));
        mCenterBoxPaint.setStrokeWidth(2f * mDensity);
        mRingPaint.setStyle(Paint.Style.STROKE);
        mRingPaint.setStrokeWidth(7f * mDensity);
        mBorderPaint.setStyle(Paint.Style.STROKE);
        mBorderPaint.setColor(Color.WHITE);
        mBorderPaint.setStrokeWidth(2f * mDensity);
        mPillPaint.setColor(Color.parseColor("#DD1C2430"));
        mTextPaint.setColor(Color.WHITE);
        mTextPaint.setTextSize(13f * mDensity);
        mTextPaint.setFakeBoldText(true);
        mTextPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void start(Bitmap sourceBitmap, OnPickListener listener) {
        mSourceBitmap = sourceBitmap;
        mListener = listener;
        mHasSample = false;
        mTouchX = getWidth() > 0 ? getWidth() * 0.5f : 540f;
        mTouchY = getHeight() > 0 ? getHeight() * 0.45f : 900f;
        sampleAt(mTouchX, mTouchY);
        setVisibility(VISIBLE);
        invalidate();
    }

    private void sampleAt(float x, float y) {
        if (mSourceBitmap == null || mSourceBitmap.isRecycled() || getWidth() <= 0 || getHeight() <= 0) return;
        int bx = Math.max(0, Math.min(mSourceBitmap.getWidth() - 1,
                Math.round(x * mSourceBitmap.getWidth() / (float) getWidth())));
        int by = Math.max(0, Math.min(mSourceBitmap.getHeight() - 1,
                Math.round(y * mSourceBitmap.getHeight() / (float) getHeight())));
        mPickedColor = mSourceBitmap.getPixel(bx, by);
        mHasSample = true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int vw = getWidth(), vh = getHeight();
        if (vw <= 0 || vh <= 0) return;

        // Top floating hint pill
        String hint = mHasSample
                ? ("🎯 拖动吸管对准目标像素，松手确认  " + String.format("#%06X", 0xFFFFFF & mPickedColor))
                : "🎯 按住并拖动屏幕任意位置取色，松手确认";
        float pillW = Math.min(vw - 24f * mDensity, mTextPaint.measureText(hint) + 32f * mDensity);
        float pillTop = 52f * mDensity;
        RectF pillRect = new RectF((vw - pillW) / 2f, pillTop, (vw + pillW) / 2f, pillTop + 34f * mDensity);
        canvas.drawRoundRect(pillRect, 17f * mDensity, 17f * mDensity, mPillPaint);
        canvas.drawText(hint, vw / 2f, pillRect.centerY() + 4.5f * mDensity, mTextPaint);

        if (!mHasSample || mSourceBitmap == null || mSourceBitmap.isRecycled()) return;

        // Draw Photoshop 7x Magnifying Loupe comfortably above finger
        float radius = 56f * mDensity;
        float loupeX = Math.max(radius + 10f * mDensity, Math.min(vw - radius - 10f * mDensity, mTouchX));
        float loupeY = mTouchY - radius - 48f * mDensity;
        if (loupeY < pillRect.bottom + radius + 12f * mDensity) {
            loupeY = mTouchY + radius + 48f * mDensity;
        }

        int bx = Math.max(0, Math.min(mSourceBitmap.getWidth() - 1,
                Math.round(mTouchX * mSourceBitmap.getWidth() / (float) vw)));
        int by = Math.max(0, Math.min(mSourceBitmap.getHeight() - 1,
                Math.round(mTouchY * mSourceBitmap.getHeight() / (float) vh)));

        int halfCells = 7; // 15x15 zoomed pixels!
        int cells = halfCells * 2 + 1;
        Rect src = new Rect(
                Math.max(0, bx - halfCells),
                Math.max(0, by - halfCells),
                Math.min(mSourceBitmap.getWidth(), bx + halfCells + 1),
                Math.min(mSourceBitmap.getHeight(), by + halfCells + 1));
        RectF dst = new RectF(loupeX - radius, loupeY - radius, loupeX + radius, loupeY + radius);

        int save = canvas.save();
        mClipPath.reset();
        mClipPath.addCircle(loupeX, loupeY, radius, Path.Direction.CW);
        canvas.clipPath(mClipPath);
        canvas.drawColor(Color.BLACK);
        canvas.drawBitmap(mSourceBitmap, src, dst, mBitmapPaint);

        // Pixel grid & highlighted center pixel cell
        float cellPx = (radius * 2f) / cells;
        for (int i = 1; i < cells; i++) {
            float posX = dst.left + i * cellPx;
            float posY = dst.top + i * cellPx;
            canvas.drawLine(posX, dst.top, posX, dst.bottom, mGridPaint);
            canvas.drawLine(dst.left, posY, dst.right, posY, mGridPaint);
        }
        canvas.drawRect(loupeX - cellPx / 2f, loupeY - cellPx / 2f,
                loupeX + cellPx / 2f, loupeY + cellPx / 2f, mCenterBoxPaint);
        canvas.restoreToCount(save);

        // Live color outer ring + white rim
        mRingPaint.setColor(mPickedColor);
        canvas.drawCircle(loupeX, loupeY, radius + 3f * mDensity, mRingPaint);
        canvas.drawCircle(loupeX, loupeY, radius + 7f * mDensity, mBorderPaint);
        canvas.drawCircle(loupeX, loupeY, radius - 0.5f * mDensity, mBorderPaint);

        // Small crosshair at actual touch point
        canvas.drawCircle(mTouchX, mTouchY, 6f * mDensity, mCenterBoxPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (getVisibility() != VISIBLE) return false;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                mTouchX = ev.getX();
                mTouchY = ev.getY();
                sampleAt(mTouchX, mTouchY);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                mTouchX = ev.getX();
                mTouchY = ev.getY();
                sampleAt(mTouchX, mTouchY);
                setVisibility(GONE);
                if (mListener != null) {
                    mListener.onColorPicked(mPickedColor);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                setVisibility(GONE);
                if (mListener != null) {
                    mListener.onCancelled();
                }
                return true;
        }
        return true;
    }
}
