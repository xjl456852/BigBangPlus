package com.forfan.bigbang.copy;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Represents a seamless pixel-fusion text edit, erasure, or newly added floating text block
 * rendered cleanly over the screen / exported full-resolution screenshot.
 * Supports per-line independent typography (e.g. Title 16sp dark + Subtitle 11sp gray in one card)
 * and automatic graphic-icon preservation.
 */
public class TextPatch {

    public static final int ALIGN_LEFT = 0;
    public static final int ALIGN_CENTER = 1;
    public static final int ALIGN_RIGHT = 2;

    public static final int FONT_SYSTEM = 0;      // 系统默认 (OPPO Sans / Noto Sans)
    public static final int FONT_DIN = 1;         // 几何体 (Plus Jakarta Sans)
    public static final int FONT_DIN_NARROW = 2;  // 金融DIN (DINish)
    public static final int FONT_APP_NATIVE = 3;  // 应用原字库 (从本机目标应用自身APK实时匹配)

    public static final class LineStyle {
        public float textSizePx;
        public int textColor;
        public boolean isBold;
        public int fontWeight; // Native variable weight: 400=Regular, 500=Medium, 600=SemiBold, 700=Bold
        public float centerYFrac;
        public float padLeftPx;
        public float padRightPx;

        public LineStyle(float textSizePx, int textColor, boolean isBold, int fontWeight,
                         float centerYFrac, float padLeftPx, float padRightPx) {
            this.textSizePx = textSizePx;
            this.textColor = textColor;
            this.isBold = isBold;
            this.fontWeight = fontWeight;
            this.centerYFrac = centerYFrac;
            this.padLeftPx = padLeftPx;
            this.padRightPx = padRightPx;
        }

        public LineStyle copy() {
            return new LineStyle(textSizePx, textColor, isBold, fontWeight, centerYFrac, padLeftPx, padRightPx);
        }
    }

    public final String id;
    public final Rect screenRect;
    public String origText;
    public String newText;
    public boolean isDeleted;
    public boolean isAddedBlock;
    public boolean transparentBg;
    public boolean customBgOverride = false;
    public boolean userEditedTextColor = false;
    public boolean userEditedBold = false;

    public int bgColor = Color.WHITE;
    public int bgColorEnd = Color.WHITE;
    public boolean hasGradientBg = false;
    public boolean horizontalGradient = false;
    // Cached stroke-mask bidirectional inpainted background patch (preserves watermarks, textures & icons!)
    public Bitmap inpaintedBgPatch = null;

    public int textColor = Color.parseColor("#1F2329");
    public float textSizePx = 42f;
    public float initialPrimaryTextSizePx = 42f;
    public boolean isBold = false;
    public int fontWeight = 400; // Native variable weight (400..700), eliminates Typeface.BOLD + fakeBold double-bloat!
    public int fontStyle = FONT_SYSTEM;
    public Typeface appMatchedTypeface = null;
    public String appMatchedFontName = null;
    public boolean userEditedFontStyle = false;
    public boolean preferNativeGlyphs = true;
    // Proprietary-font pixel-glyph bank harvested from this box + same-screen sibling numeric boxes!
    public NativeGlyphBank nativeGlyphBank = null;
    public int alignment = ALIGN_LEFT;
    public float letterSpacingEm = 0f;
    // Matches condensed numeric/display fonts (e.g. DIN-Medium on CMB) & mixed-size currency (19,112.62 / ¥3174.01)
    public float baseTextScaleX = 1.0f;
    public float decimalScale = 1.0f;
    public float currencyPrefixScale = 1.0f;
    // Preserves Android singleLine / maxLines + END ellipsis:
    //   - ellipsizeOverflow: true ONLY when original text genuinely overflowed the box (e.g. iHN+ subtitle) -> add "…"
    //   - compactSingleLine: true for tight 1-line boxes (e.g. ¥3174.01 / 335274.02) -> stay 1 line WITHOUT "…"
    public boolean ellipsizeOverflow = false;
    public boolean compactSingleLine = false;
    public boolean visualTextMismatch = false;
    public boolean origHadNewline = false;
    public int maxVisualLines = 0;

    // Detected inner text ink bounds inside screenRect so replacement aligns to exact original baseline!
    public float padLeftPx = 4f;
    public float padTopPx = 2f;
    public float padRightPx = 4f;
    public float padBottomPx = 2f;
    public float inkCenterYFrac = 0.5f;

    // Pixel-verified safe uniform-background runway (in view px) around compact single-line boxes so adding
    // extra digits (e.g. ¥3174.01 -> ¥319724.01 / ¥3799974.01) expands cleanly into empty space at 1.0x
    // authentic proportions instead of squashing every digit horizontally via textScaleX!
    public float safeExpandLeftPx = 0f;
    public float safeExpandRightPx = 0f;
    public boolean isHorizontallyCentered = false;

    // Per-line independent style profiles (for composite cards with title + subtitle in different sizes/colors!)
    public final List<LineStyle> lineStyles = new ArrayList<>();
    // Optional inline original cropped transparent sprites mapped to \uE001..\uE01F markers (WeChat [庆祝]/[烟花]/etc.)
    public Map<Character, Bitmap> inlineSprites = null;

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
        p.userEditedTextColor = userEditedTextColor;
        p.userEditedBold = userEditedBold;
        p.bgColor = bgColor;
        p.bgColorEnd = bgColorEnd;
        p.hasGradientBg = hasGradientBg;
        p.horizontalGradient = horizontalGradient;
        p.inpaintedBgPatch = inpaintedBgPatch;
        p.textColor = textColor;
        p.textSizePx = textSizePx;
        p.initialPrimaryTextSizePx = initialPrimaryTextSizePx;
        p.isBold = isBold;
        p.fontWeight = fontWeight;
        p.fontStyle = fontStyle;
        p.appMatchedTypeface = appMatchedTypeface;
        p.appMatchedFontName = appMatchedFontName;
        p.userEditedFontStyle = userEditedFontStyle;
        p.preferNativeGlyphs = preferNativeGlyphs;
        p.nativeGlyphBank = nativeGlyphBank;
        p.alignment = alignment;
        p.letterSpacingEm = letterSpacingEm;
        p.baseTextScaleX = baseTextScaleX;
        p.decimalScale = decimalScale;
        p.currencyPrefixScale = currencyPrefixScale;
        p.ellipsizeOverflow = ellipsizeOverflow;
        p.compactSingleLine = compactSingleLine;
        p.visualTextMismatch = visualTextMismatch;
        p.origHadNewline = origHadNewline;
        p.maxVisualLines = maxVisualLines;
        p.padLeftPx = padLeftPx;
        p.padTopPx = padTopPx;
        p.padRightPx = padRightPx;
        p.padBottomPx = padBottomPx;
        p.inkCenterYFrac = inkCenterYFrac;
        p.safeExpandLeftPx = safeExpandLeftPx;
        p.safeExpandRightPx = safeExpandRightPx;
        p.isHorizontallyCentered = isHorizontallyCentered;
        for (LineStyle ls : lineStyles) {
            p.lineStyles.add(ls.copy());
        }
        if (inlineSprites != null && !inlineSprites.isEmpty()) {
            p.inlineSprites = new HashMap<>(inlineSprites);
        }
        return p;
    }

    public boolean isUsingNativeGlyphs() {
        return preferNativeGlyphs
                && !userEditedFontStyle
                && !userEditedBold
                && nativeGlyphBank != null
                && !nativeGlyphBank.glyphs.isEmpty();
    }
}
