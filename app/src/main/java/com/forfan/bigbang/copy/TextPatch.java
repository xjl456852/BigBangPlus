package com.forfan.bigbang.copy;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;

/**
 * Represents a seamless pixel-fusion text edit, erasure, or newly added floating text block
 * rendered cleanly over the screen / exported full-resolution screenshot.
 */
public class TextPatch {

    public static final int ALIGN_LEFT = 0;
    public static final int ALIGN_CENTER = 1;
    public static final int ALIGN_RIGHT = 2;

    public final String id;
    public final Rect screenRect;
    public String origText;
    public String newText;
    public boolean isDeleted;
    public boolean isAddedBlock;
    public boolean transparentBg;
    public boolean customBgOverride = false; // true when user manually picks a solid custom background color

    public int bgColor = Color.WHITE;
    public int bgColorEnd = Color.WHITE;
    public boolean hasGradientBg = false;
    public boolean horizontalGradient = false;
    // Cached stroke-mask bidirectional inpainted background patch (preserves watermarks & textures!)
    public Bitmap inpaintedBgPatch = null;

    public int textColor = Color.parseColor("#1F2329");
    public float textSizePx = 42f;
    public boolean isBold = false;
    public int alignment = ALIGN_LEFT;
    public float letterSpacingEm = 0f;

    // Detected inner text ink bounds inside screenRect so replacement aligns to exact original baseline!
    public float padLeftPx = 4f;
    public float padTopPx = 2f;
    public float padRightPx = 4f;
    public float padBottomPx = 2f;
    public float inkCenterYFrac = 0.5f;

    public TextPatch(String id, Rect screenRect, String origText, String newText) {
        this.id = id;
        this.screenRect = new Rect(screenRect);
        this.origText = origText == null ? "" : origText;
        this.newText = newText == null ? "" : newText;
    }

    public TextPatch copy() {
        TextPatch p = new TextPatch(id, new Rect(screenRect), origText, newText);
        p.isDeleted = isDeleted;
        p.isAddedBlock = isAddedBlock;
        p.transparentBg = transparentBg;
        p.customBgOverride = customBgOverride;
        p.bgColor = bgColor;
        p.bgColorEnd = bgColorEnd;
        p.hasGradientBg = hasGradientBg;
        p.horizontalGradient = horizontalGradient;
        p.inpaintedBgPatch = inpaintedBgPatch; // shared immutable clean background patch
        p.textColor = textColor;
        p.textSizePx = textSizePx;
        p.isBold = isBold;
        p.alignment = alignment;
        p.letterSpacingEm = letterSpacingEm;
        p.padLeftPx = padLeftPx;
        p.padTopPx = padTopPx;
        p.padRightPx = padRightPx;
        p.padBottomPx = padBottomPx;
        p.inkCenterYFrac = inkCenterYFrac;
        return p;
    }
}
