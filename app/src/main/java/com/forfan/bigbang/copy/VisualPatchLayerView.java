package com.forfan.bigbang.copy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.List;

/**
 * Fullscreen seamless visual text-patch layer rendered over the screen / frozen OCR image.
 * - Renders replaced/erased boxes and user-added floating text blocks with zero chrome when showOutlines=false.
 * - Supports 1-finger drag-to-move & tap-to-edit on user-added text blocks while passing all other touches through!
 */
public class VisualPatchLayerView extends View {

    public interface OnAddedPatchInteractionListener {
        void onAddedPatchTapped(TextPatch patch);
        void onAddedPatchMoved(TextPatch patch);
    }

    private final List<TextPatch> mPatches = new ArrayList<>();
    private boolean mShowOutlines = true;
    private boolean mInteractiveAddedBlocks = false;
    private OnAddedPatchInteractionListener mListener;

    private final int mTouchSlop;
    private final float mDensity;
    private TextPatch mDraggingPatch = null;
    private float mDownX, mDownY;
    private int mOrigLeft, mOrigTop;
    private boolean mMoved = false;

    public VisualPatchLayerView(Context context) {
        this(context, null);
    }

    public VisualPatchLayerView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public VisualPatchLayerView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        mDensity = context.getResources().getDisplayMetrics().density;
    }

    public void setListener(OnAddedPatchInteractionListener listener) {
        mListener = listener;
    }

    public void setShowOutlines(boolean showOutlines) {
        if (mShowOutlines != showOutlines) {
            mShowOutlines = showOutlines;
            invalidate();
        }
    }

    public void setInteractiveAddedBlocks(boolean interactive) {
        mInteractiveAddedBlocks = interactive;
    }

    public void putOrReplacePatch(TextPatch patch) {
        if (patch == null) return;
        for (int i = 0; i < mPatches.size(); i++) {
            if (patch.id.equals(mPatches.get(i).id)) {
                mPatches.set(i, patch);
                invalidate();
                return;
            }
        }
        mPatches.add(patch);
        invalidate();
    }

    public TextPatch findPatchById(String id) {
        if (id == null) return null;
        for (TextPatch p : mPatches) {
            if (id.equals(p.id)) return p;
        }
        return null;
    }

    public boolean removePatchById(String id) {
        if (id == null) return false;
        for (int i = 0; i < mPatches.size(); i++) {
            if (id.equals(mPatches.get(i).id)) {
                mPatches.remove(i);
                invalidate();
                return true;
            }
        }
        return false;
    }

    public void clearAllPatches() {
        mPatches.clear();
        invalidate();
    }

    public List<TextPatch> getPatchesSnapshot() {
        List<TextPatch> out = new ArrayList<>(mPatches.size());
        for (TextPatch p : mPatches) {
            out.add(p.copy());
        }
        return out;
    }

    public boolean hasAnyPatches() {
        return !mPatches.isEmpty();
    }

    public int getPatchCount() {
        return mPatches.size();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (mPatches.isEmpty()) return;
        for (TextPatch patch : mPatches) {
            TextPatchStyleEstimator.drawPatchOnCanvas(canvas, patch, 1f, 1f, mDensity, mShowOutlines);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!mInteractiveAddedBlocks || mPatches.isEmpty()) {
            return false;
        }
        float x = ev.getX();
        float y = ev.getY();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                TextPatch hit = findAddedPatchAt(x, y);
                if (hit == null) return false;
                mDraggingPatch = hit;
                mDownX = x;
                mDownY = y;
                mOrigLeft = hit.screenRect.left;
                mOrigTop = hit.screenRect.top;
                mMoved = false;
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (mDraggingPatch == null) return false;
                if (!mDraggingPatch.isAddedBlock) {
                    // Freehand box-edits stay anchored in place; only tap re-opens editor
                    return true;
                }
                float dx = x - mDownX;
                float dy = y - mDownY;
                if (!mMoved && Math.hypot(dx, dy) > mTouchSlop) {
                    mMoved = true;
                }
                if (mMoved) {
                    int w = mDraggingPatch.screenRect.width();
                    int h = mDraggingPatch.screenRect.height();
                    int newL = Math.max(0, Math.min(Math.max(0, getWidth() - w), Math.round(mOrigLeft + dx)));
                    int newT = Math.max(0, Math.min(Math.max(0, getHeight() - h), Math.round(mOrigTop + dy)));
                    mDraggingPatch.screenRect.set(newL, newT, newL + w, newT + h);
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (mDraggingPatch == null) return false;
                TextPatch target = mDraggingPatch;
                boolean wasMoved = mMoved;
                mDraggingPatch = null;
                mMoved = false;
                if (mListener != null) {
                    if (wasMoved) {
                        mListener.onAddedPatchMoved(target);
                    } else if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                        mListener.onAddedPatchTapped(target);
                    }
                }
                return true;
            }
        }
        return false;
    }

    private TextPatch findAddedPatchAt(float x, float y) {
        int slop = Math.round(8f * mDensity);
        for (int i = mPatches.size() - 1; i >= 0; i--) {
            TextPatch p = mPatches.get(i);
            boolean isTappableOverlay = p.isAddedBlock
                    || (p.id != null && p.id.startsWith("freehand_"));
            if (!isTappableOverlay) continue;
            Rect r = p.screenRect;
            if (x >= r.left - slop && x <= r.right + slop
                    && y >= r.top - slop && y <= r.bottom + slop) {
                return p;
            }
        }
        return null;
    }
}
