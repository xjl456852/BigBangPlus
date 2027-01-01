package com.forfan.bigbang.copy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * DefuSnap-style Freehand Box-Select & Manual Range-Trim Overlay ("框选改字" & "调框"):
 *   - Mode 1 (referenceBox == null, from dock "框选改"): 1-drag instant rectangle selection.
 *   - Mode 2 (referenceBox != null, from Edit Dialog "调框"): starts right over the current box with
 *     easy-to-grab Left/Right/Top/Bottom edge handles (locks top/bottom while trimming '¥' or '>' off
 *     the sides!) + floating [取消] / [确认范围] pills, or drag outside to draw a fresh box.
 */
public class FreehandBoxSelectView extends View {

    public interface OnBoxSelectedListener {
        void onBoxSelected(Rect viewRect);
        void onCancelled();
    }

    private static final int DRAG_NONE = 0;
    private static final int DRAG_NEW_BOX = 1;
    private static final int DRAG_LEFT = 2;
    private static final int DRAG_RIGHT = 3;
    private static final int DRAG_TOP = 4;
    private static final int DRAG_BOTTOM = 5;
    private static final int DRAG_MOVE = 6;

    private final float mDensity;
    private OnBoxSelectedListener mListener;
    private boolean mAdjustMode = false;
    private final RectF mOrigRefRect = new RectF();
    private final RectF mSelRect = new RectF();
    private final RectF mCancelBtnRect = new RectF();
    private final RectF mConfirmBtnRect = new RectF();

    private int mDragMode = DRAG_NONE;
    private float mStartX, mStartY, mCurX, mCurY;
    private float mLastX, mLastY;

    private final Paint mScrimPaint = new Paint();
    private final Paint mRefPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mCornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mHandleFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mHandleStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mPillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mCancelBtnPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mConfirmBtnPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBtnTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public FreehandBoxSelectView(Context context) {
        super(context);
        mDensity = context.getResources().getDisplayMetrics().density;
        mScrimPaint.setColor(Color.parseColor("#58000000"));

        mRefPaint.setStyle(Paint.Style.STROKE);
        mRefPaint.setColor(Color.parseColor("#AA4FC3F7"));
        mRefPaint.setStrokeWidth(1.5f * mDensity);
        mRefPaint.setPathEffect(new DashPathEffect(new float[]{6f * mDensity, 4f * mDensity}, 0f));

        mBorderPaint.setStyle(Paint.Style.STROKE);
        mBorderPaint.setColor(Color.parseColor("#FFFFD54F"));
        mBorderPaint.setStrokeWidth(2.2f * mDensity);

        mCornerPaint.setStyle(Paint.Style.FILL);
        mCornerPaint.setColor(Color.parseColor("#FFFFD54F"));

        mHandleFillPaint.setStyle(Paint.Style.FILL);
        mHandleFillPaint.setColor(Color.WHITE);

        mHandleStrokePaint.setStyle(Paint.Style.STROKE);
        mHandleStrokePaint.setColor(Color.parseColor("#FFFF8F00"));
        mHandleStrokePaint.setStrokeWidth(2f * mDensity);

        mPillPaint.setColor(Color.parseColor("#DD1C2430"));
        mCancelBtnPaint.setColor(Color.parseColor("#EE455A64"));
        mConfirmBtnPaint.setColor(Color.parseColor("#EE00897B"));

        mTextPaint.setColor(Color.WHITE);
        mTextPaint.setTextSize(12.5f * mDensity);
        mTextPaint.setFakeBoldText(true);
        mTextPaint.setTextAlign(Paint.Align.CENTER);

        mBtnTextPaint.setColor(Color.WHITE);
        mBtnTextPaint.setTextSize(13f * mDensity);
        mBtnTextPaint.setFakeBoldText(true);
        mBtnTextPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void start(OnBoxSelectedListener listener) {
        start(null, listener);
    }

    public void start(Rect referenceBox, OnBoxSelectedListener listener) {
        mListener = listener;
        mDragMode = DRAG_NONE;
        if (referenceBox != null && referenceBox.width() >= 8 && referenceBox.height() >= 8) {
            mAdjustMode = true;
            mOrigRefRect.set(referenceBox);
            mSelRect.set(referenceBox);
        } else {
            mAdjustMode = false;
            mOrigRefRect.setEmpty();
            mSelRect.setEmpty();
        }
        setVisibility(VISIBLE);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int vw = getWidth(), vh = getHeight();
        if (vw <= 0 || vh <= 0) return;

        boolean hasActiveBox = mAdjustMode || mDragMode == DRAG_NEW_BOX;
        if (!hasActiveBox) {
            canvas.drawRect(0, 0, vw, vh, mScrimPaint);
            mCancelBtnRect.setEmpty();
            mConfirmBtnRect.setEmpty();
        } else {
            float l, t, r, b;
            if (mDragMode == DRAG_NEW_BOX) {
                l = Math.min(mStartX, mCurX);
                t = Math.min(mStartY, mCurY);
                r = Math.max(mStartX, mCurX);
                b = Math.max(mStartY, mCurY);
            } else {
                l = mSelRect.left;
                t = mSelRect.top;
                r = mSelRect.right;
                b = mSelRect.bottom;
            }
            // Dim ONLY outside the selected rectangle so the target text stays 100% sharp!
            canvas.drawRect(0, 0, vw, t, mScrimPaint);
            canvas.drawRect(0, b, vw, vh, mScrimPaint);
            canvas.drawRect(0, t, l, b, mScrimPaint);
            canvas.drawRect(r, t, vw, b, mScrimPaint);

            if (mAdjustMode && !mOrigRefRect.isEmpty()) {
                canvas.drawRect(mOrigRefRect, mRefPaint);
            }

            canvas.drawRect(l, t, r, b, mBorderPaint);
            float cr = 3.8f * mDensity;
            canvas.drawCircle(l, t, cr, mCornerPaint);
            canvas.drawCircle(r, t, cr, mCornerPaint);
            canvas.drawCircle(l, b, cr, mCornerPaint);
            canvas.drawCircle(r, b, cr, mCornerPaint);

            if (mAdjustMode && mDragMode != DRAG_NEW_BOX) {
                // Left & Right prominent vertical pill handles for effortless horizontal trimming (e.g. trim '¥' / '>')
                float midY = (t + b) * 0.5f;
                float midX = (l + r) * 0.5f;
                float sideHalfH = Math.max(10f * mDensity, Math.min(20f * mDensity, (b - t) * 0.45f));
                float sideHalfW = 4.2f * mDensity;
                RectF leftHandle = new RectF(l - sideHalfW, midY - sideHalfH, l + sideHalfW, midY + sideHalfH);
                RectF rightHandle = new RectF(r - sideHalfW, midY - sideHalfH, r + sideHalfW, midY + sideHalfH);
                canvas.drawRoundRect(leftHandle, sideHalfW, sideHalfW, mHandleFillPaint);
                canvas.drawRoundRect(leftHandle, sideHalfW, sideHalfW, mHandleStrokePaint);
                canvas.drawRoundRect(rightHandle, sideHalfW, sideHalfW, mHandleFillPaint);
                canvas.drawRoundRect(rightHandle, sideHalfW, sideHalfW, mHandleStrokePaint);

                // Top & Bottom subtle horizontal handles
                float tbHalfW = Math.max(10f * mDensity, Math.min(22f * mDensity, (r - l) * 0.28f));
                float tbHalfH = 3.4f * mDensity;
                RectF topHandle = new RectF(midX - tbHalfW, t - tbHalfH, midX + tbHalfW, t + tbHalfH);
                RectF botHandle = new RectF(midX - tbHalfW, b - tbHalfH, midX + tbHalfW, b + tbHalfH);
                canvas.drawRoundRect(topHandle, tbHalfH, tbHalfH, mHandleFillPaint);
                canvas.drawRoundRect(topHandle, tbHalfH, tbHalfH, mHandleStrokePaint);
                canvas.drawRoundRect(botHandle, tbHalfH, tbHalfH, mHandleFillPaint);
                canvas.drawRoundRect(botHandle, tbHalfH, tbHalfH, mHandleStrokePaint);

                // Floating [取消] [✓ 确认范围] buttons right below (or above) the box
                float btnH = 36f * mDensity;
                float cancelW = 76f * mDensity;
                float confirmW = 112f * mDensity;
                float gap = 10f * mDensity;
                float totalW = cancelW + gap + confirmW;
                float barLeft = Math.max(16f * mDensity, Math.min(vw - 16f * mDensity - totalW, midX - totalW * 0.5f));
                float barTop = b + 20f * mDensity;
                if (barTop + btnH > vh - 44f * mDensity) {
                    barTop = Math.max(96f * mDensity, t - 20f * mDensity - btnH);
                }
                mCancelBtnRect.set(barLeft, barTop, barLeft + cancelW, barTop + btnH);
                mConfirmBtnRect.set(barLeft + cancelW + gap, barTop, barLeft + totalW, barTop + btnH);

                float btnR = 18f * mDensity;
                canvas.drawRoundRect(mCancelBtnRect, btnR, btnR, mCancelBtnPaint);
                canvas.drawRoundRect(mConfirmBtnRect, btnR, btnR, mConfirmBtnPaint);
                canvas.drawText("取消", mCancelBtnRect.centerX(), mCancelBtnRect.centerY() + 4.5f * mDensity, mBtnTextPaint);
                canvas.drawText("✓ 确认范围", mConfirmBtnRect.centerX(), mConfirmBtnRect.centerY() + 4.5f * mDensity, mBtnTextPaint);
            }
        }

        String hint;
        if (mAdjustMode) {
            if (mDragMode == DRAG_NEW_BOX) {
                hint = "✂️ 重框中  " + Math.round(Math.abs(mCurX - mStartX)) + " × " + Math.round(Math.abs(mCurY - mStartY));
            } else if (mDragMode != DRAG_NONE) {
                hint = "✂️ 调整范围  " + Math.round(mSelRect.width()) + " × " + Math.round(mSelRect.height());
            } else {
                hint = "✂️ 拖动左右白条缩小范围（去符号/箭头），点「确认范围」";
            }
        } else {
            hint = mDragMode == DRAG_NEW_BOX
                    ? ("✂️ 松手即精确改字  " + Math.round(Math.abs(mCurX - mStartX)) + " × " + Math.round(Math.abs(mCurY - mStartY)))
                    : "✂️ 拖动框选要修改的单个词或某一行文字（点击空白取消）";
        }
        float pillW = Math.min(vw - 20f * mDensity, mTextPaint.measureText(hint) + 28f * mDensity);
        float pillTop = 52f * mDensity;
        RectF pillRect = new RectF((vw - pillW) / 2f, pillTop, (vw + pillW) / 2f, pillTop + 34f * mDensity);
        canvas.drawRoundRect(pillRect, 17f * mDensity, 17f * mDensity, mPillPaint);
        canvas.drawText(hint, vw / 2f, pillRect.centerY() + 4.5f * mDensity, mTextPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (getVisibility() != VISIBLE) return false;
        float x = Math.max(0f, Math.min(getWidth(), ev.getX()));
        float y = Math.max(0f, Math.min(getHeight(), ev.getY()));
        float minW = 14f * mDensity;
        float minH = 12f * mDensity;

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mStartX = x;
                mStartY = y;
                mCurX = x;
                mCurY = y;
                mLastX = x;
                mLastY = y;
                if (!mAdjustMode) {
                    mDragMode = DRAG_NEW_BOX;
                    invalidate();
                    return true;
                }
                // Check floating action pills first
                float btnPad = 6f * mDensity;
                if (x >= mConfirmBtnRect.left - btnPad && x <= mConfirmBtnRect.right + btnPad
                        && y >= mConfirmBtnRect.top - btnPad && y <= mConfirmBtnRect.bottom + btnPad) {
                    mDragMode = DRAG_NONE;
                    setVisibility(GONE);
                    if (mListener != null) {
                        mListener.onBoxSelected(new Rect(
                                Math.round(mSelRect.left), Math.round(mSelRect.top),
                                Math.round(mSelRect.right), Math.round(mSelRect.bottom)));
                    }
                    return true;
                }
                if (x >= mCancelBtnRect.left - btnPad && x <= mCancelBtnRect.right + btnPad
                        && y >= mCancelBtnRect.top - btnPad && y <= mCancelBtnRect.bottom + btnPad) {
                    mDragMode = DRAG_NONE;
                    setVisibility(GONE);
                    if (mListener != null) mListener.onCancelled();
                    return true;
                }

                // Hit-test Left / Right handles FIRST (most common operation: trimming '¥' or '>' horizontally!)
                float hitR = 26f * mDensity;
                float l = mSelRect.left, t = mSelRect.top, r = mSelRect.right, b = mSelRect.bottom;
                boolean inYBand = (y >= t - hitR && y <= b + hitR);
                boolean inXBand = (x >= l - hitR && x <= r + hitR);
                float dL = Math.abs(x - l);
                float dR = Math.abs(x - r);
                float dT = Math.abs(y - t);
                float dB = Math.abs(y - b);
                boolean nearL = inYBand && dL <= hitR;
                boolean nearR = inYBand && dR <= hitR;
                boolean nearT = inXBand && dT <= hitR;
                boolean nearB = inXBand && dB <= hitR;

                if (nearL && nearR) {
                    mDragMode = (dL <= dR) ? DRAG_LEFT : DRAG_RIGHT;
                } else if (nearL) {
                    mDragMode = DRAG_LEFT;
                } else if (nearR) {
                    mDragMode = DRAG_RIGHT;
                } else if (nearT && nearB) {
                    mDragMode = (dT <= dB) ? DRAG_TOP : DRAG_BOTTOM;
                } else if (nearT) {
                    mDragMode = DRAG_TOP;
                } else if (nearB) {
                    mDragMode = DRAG_BOTTOM;
                } else if (x > l && x < r && y > t && y < b) {
                    mDragMode = DRAG_MOVE;
                } else {
                    mDragMode = DRAG_NEW_BOX;
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE: {
                float dx = x - mLastX;
                float dy = y - mLastY;
                mLastX = x;
                mLastY = y;
                mCurX = x;
                mCurY = y;
                if (mDragMode == DRAG_LEFT) {
                    mSelRect.left = Math.max(0f, Math.min(mSelRect.right - minW, x));
                } else if (mDragMode == DRAG_RIGHT) {
                    mSelRect.right = Math.min(getWidth(), Math.max(mSelRect.left + minW, x));
                } else if (mDragMode == DRAG_TOP) {
                    mSelRect.top = Math.max(0f, Math.min(mSelRect.bottom - minH, y));
                } else if (mDragMode == DRAG_BOTTOM) {
                    mSelRect.bottom = Math.min(getHeight(), Math.max(mSelRect.top + minH, y));
                } else if (mDragMode == DRAG_MOVE) {
                    float w = mSelRect.width();
                    float h = mSelRect.height();
                    float nl = Math.max(0f, Math.min(getWidth() - w, mSelRect.left + dx));
                    float nt = Math.max(0f, Math.min(getHeight() - h, mSelRect.top + dy));
                    mSelRect.set(nl, nt, nl + w, nt + h);
                }
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_UP: {
                int finishedMode = mDragMode;
                mDragMode = DRAG_NONE;
                if (!mAdjustMode) {
                    setVisibility(GONE);
                    int selL = Math.round(Math.min(mStartX, mCurX));
                    int selT = Math.round(Math.min(mStartY, mCurY));
                    int selR = Math.round(Math.max(mStartX, mCurX));
                    int selB = Math.round(Math.max(mStartY, mCurY));
                    int minPx = Math.round(18f * mDensity);
                    if (mListener != null) {
                        if ((selR - selL) >= minPx && (selB - selT) >= minPx) {
                            mListener.onBoxSelected(new Rect(selL, selT, selR, selB));
                        } else {
                            mListener.onCancelled();
                        }
                    }
                    return true;
                }
                if (finishedMode == DRAG_NEW_BOX) {
                    float nl = Math.min(mStartX, mCurX);
                    float nt = Math.min(mStartY, mCurY);
                    float nr = Math.max(mStartX, mCurX);
                    float nb = Math.max(mStartY, mCurY);
                    if ((nr - nl) >= minW && (nb - nt) >= minH) {
                        mSelRect.set(nl, nt, nr, nb);
                    }
                }
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_CANCEL:
                mDragMode = DRAG_NONE;
                setVisibility(GONE);
                if (mListener != null) mListener.onCancelled();
                return true;
        }
        return true;
    }
}
