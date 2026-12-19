package com.forfan.bigbang.copy;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.FrameLayout.LayoutParams;

public class CopyNodeView extends View {
    private final Rect bound;
    private final String content;
    private boolean selected = false;
    private final GradientDrawable mNormalBg;
    private final GradientDrawable mSelectedBg;

    public CopyNodeView(Context context, CopyNode copyNode, CopyActivity.OnCopyNodeViewClickCallback clickCallback) {
        super(context);
        bound = new Rect(copyNode.getBound());
        content = copyNode.getContent();
        setContentDescription(content);

        float radius = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 4, context.getResources().getDisplayMetrics());
        int strokeNormal = Math.max(2, Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 1.2f, context.getResources().getDisplayMetrics())));
        int strokeSelected = Math.max(3, Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 2f, context.getResources().getDisplayMetrics())));
        float dashW = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 4, context.getResources().getDisplayMetrics());
        float dashGap = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 3, context.getResources().getDisplayMetrics());

        mNormalBg = new GradientDrawable();
        mNormalBg.setColor(Color.parseColor("#141E88E5"));
        mNormalBg.setCornerRadius(radius);
        mNormalBg.setStroke(strokeNormal, Color.parseColor("#AA1E88E5"), dashW, dashGap);

        mSelectedBg = new GradientDrawable();
        mSelectedBg.setColor(Color.parseColor("#551E88E5"));
        mSelectedBg.setCornerRadius(radius);
        mSelectedBg.setStroke(strokeSelected, Color.parseColor("#FF1565C0"));

        setOnClickListener(v -> {
            boolean state = !selected;
            setActiveState(state);
            clickCallback.onCopyNodeViewClick((CopyNodeView) v, state);
        });
        setOnLongClickListener(v -> {
            if (!selected) {
                setActiveState(true);
            }
            clickCallback.onCopyNodeViewLongClick((CopyNodeView) v, true);
            return true;
        });
        setActiveState(false);
    }

    public void addToFrameLayout(FrameLayout frameLayout, int offsetX, int offsetY) {
        int left = bound.left - offsetX;
        int top = bound.top - offsetY;
        int w = Math.max(12, bound.width());
        int h = Math.max(12, bound.height());
        LayoutParams lp = new LayoutParams(w, h);
        lp.leftMargin = Math.max(0, left);
        lp.topMargin = Math.max(0, top);
        // Add in normal order: caller adds largest boxes first, smallest boxes last (on top for easy clicks!)
        frameLayout.addView(this, lp);
    }

    public Rect getBound() {
        return bound;
    }

    public String getText() {
        return content;
    }

    @Override
    public void onInitializeAccessibilityEvent(AccessibilityEvent event) {
        super.onInitializeAccessibilityEvent(event);
        event.setChecked(selected);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setCheckable(true);
        info.setChecked(selected);
    }

    public void setActiveState(boolean state) {
        selected = state;
        setBackground(selected ? mSelectedBg : mNormalBg);
        invalidate();
    }
}
