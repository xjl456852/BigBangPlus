package com.forfan.bigbang.copy;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.FrameLayout.LayoutParams;

import java.util.Map;

public class CopyNodeView extends View {

    public static final int EDIT_STATE_NONE = 0;
    public static final int EDIT_STATE_F12 = 1;
    public static final int EDIT_STATE_VISUAL = 2;

    private final Rect bound;
    private final String stableNodeKey;
    private String originalContent;
    private String originalRichContent;
    private Map<Character, Bitmap> inlineSprites;
    private boolean contentDescriptionOnly;
    private boolean visualTextVerified = false;
    private String content;
    private String richContent;
    private boolean selected = false;
    private int editState = EDIT_STATE_NONE;
    private final GradientDrawable mNormalBg;
    private final GradientDrawable mSelectedBg;
    private final GradientDrawable mF12EditedBg;

    public CopyNodeView(Context context, CopyNode copyNode, CopyActivity.OnCopyNodeViewClickCallback clickCallback) {
        super(context);
        bound = new Rect(copyNode.getBound());
        originalContent = copyNode.getContent();
        stableNodeKey = bound.left + "," + bound.top + "," + bound.right + "," + bound.bottom + "|" + originalContent;
        originalRichContent = copyNode.getRichContent();
        inlineSprites = copyNode.getInlineSprites();
        contentDescriptionOnly = copyNode.hasMetadata() && !copyNode.isFromText();
        content = originalContent;
        richContent = originalRichContent;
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

        mF12EditedBg = new GradientDrawable();
        mF12EditedBg.setColor(Color.parseColor("#1A00E676"));
        mF12EditedBg.setCornerRadius(radius);
        mF12EditedBg.setStroke(strokeSelected, Color.parseColor("#DD00E676"), dashW, dashGap);

        setOnClickListener(v -> {
            boolean state = !selected;
            setActiveState(state);
            clickCallback.onCopyNodeViewClick((CopyNodeView) v, state);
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

    public String getOriginalText() {
        return originalContent;
    }

    public String getOriginalRichText() {
        return originalRichContent;
    }

    public Map<Character, Bitmap> getInlineSprites() {
        return inlineSprites;
    }

    public boolean isContentDescriptionOnly() {
        return contentDescriptionOnly;
    }

    public boolean isVisualTextVerified() {
        return visualTextVerified;
    }

    public void cacheVerifiedVisualText(String richText, Map<Character, Bitmap> sprites) {
        if (richText == null || richText.isEmpty()) return;
        this.originalRichContent = richText;
        this.originalContent = CopyNode.stripSpriteMarkers(richText);
        if (sprites != null && !sprites.isEmpty()) {
            this.inlineSprites = sprites;
        }
        if (editState == EDIT_STATE_NONE) {
            this.richContent = this.originalRichContent;
            this.content = this.originalContent;
            setContentDescription(this.content);
        }
        this.visualTextVerified = true;
    }

    public String getText() {
        return content;
    }

    public String getRichText() {
        return richContent;
    }

    public void setEditedText(String newText) {
        String safe = newText == null ? "" : newText;
        this.richContent = safe;
        this.content = CopyNode.stripSpriteMarkers(safe);
        setContentDescription(this.content);
    }

    public String getNodeKey() {
        return stableNodeKey;
    }

    public void setEditState(int state) {
        this.editState = state;
        applyBackgroundForState();
    }

    public int getEditState() {
        return editState;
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

    public boolean isSelectedState() {
        return selected;
    }

    public void setActiveState(boolean state) {
        selected = state;
        applyBackgroundForState();
    }

    private void applyBackgroundForState() {
        if (selected) {
            setBackground(mSelectedBg);
        } else if (editState == EDIT_STATE_F12) {
            setBackground(mF12EditedBg);
        } else if (editState == EDIT_STATE_VISUAL) {
            // VisualPatchLayerView already draws the crisp amber dashed outline on top; keep CopyNodeView transparent!
            setBackground(null);
        } else {
            setBackground(mNormalBg);
        }
        invalidate();
    }
}
