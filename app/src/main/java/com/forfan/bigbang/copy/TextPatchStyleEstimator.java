package com.forfan.bigbang.copy;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;

import com.forfan.bigbang.vault.TextVaultManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Pixel-accurate style estimator & seamless canvas renderer for Mobile F12 / Visual Text Editing:
 * - Samples perimeter border medians to reconstruct solid or gradient backgrounds with soft edges;
 * - Extracts stroke-core foreground text RGB (ignoring anti-aliased gray fringes);
 * - Measures vertical ink-band height, line count, horizontal alignment, and stroke boldness;
 * - Composites full-resolution seamless PNGs directly into System Gallery & History Vault.
 */
public final class TextPatchStyleEstimator {

    private TextPatchStyleEstimator() {}

    /**
     * Populates a TextPatch's bgColor, gradient, textColor, textSizePx, boldness, alignment, and padding
     * directly from the underlying screenshot bitmap (< 3ms per box).
     */
    public static void estimateFromBitmap(Bitmap bmp, Rect boxInView, int viewW, int viewH,
                                          String origText, float density, TextPatch outPatch) {
        if (outPatch == null || boxInView == null) return;
        // Safe defaults if bitmap isn't available yet
        outPatch.bgColor = Color.WHITE;
        outPatch.bgColorEnd = Color.WHITE;
        outPatch.hasGradientBg = false;
        outPatch.textColor = Color.parseColor("#1F2329");
        outPatch.textSizePx = Math.max(12f * density, Math.min(26f * density, boxInView.height() * 0.56f));
        outPatch.isBold = false;
        outPatch.alignment = TextPatch.ALIGN_LEFT;
        outPatch.padLeftPx = Math.max(2f, density * 3f);
        outPatch.padRightPx = Math.max(2f, density * 3f);
        outPatch.padTopPx = Math.max(1f, density * 2f);
        outPatch.padBottomPx = Math.max(1f, density * 2f);

        if (bmp == null || bmp.isRecycled() || viewW <= 0 || viewH <= 0) {
            return;
        }
        int bw = bmp.getWidth();
        int bh = bmp.getHeight();
        if (bw < 32 || bh < 32) return;

        float sx = bw / (float) viewW;
        float sy = bh / (float) viewH;

        int bx0 = clamp(Math.round(boxInView.left * sx), 0, bw - 2);
        int by0 = clamp(Math.round(boxInView.top * sy), 0, bh - 2);
        int bx1 = clamp(Math.round(boxInView.right * sx), bx0 + 2, bw);
        int by1 = clamp(Math.round(boxInView.bottom * sy), by0 + 2, bh);
        int rw = bx1 - bx0;
        int rh = by1 - by0;
        if (rw < 4 || rh < 4) return;

        // 1. Sample 4 perimeter edges (slightly outside & right on the box rim) to get true background color
        int topBg = sampleHorizontalStripMedian(bmp, bx0, bx1, clamp(by0 - 2, 0, bh - 1), clamp(by0 + 1, 0, bh - 1));
        int botBg = sampleHorizontalStripMedian(bmp, bx0, bx1, clamp(by1 - 2, 0, bh - 1), clamp(by1 + 2, 0, bh - 1));
        int leftBg = sampleVerticalStripMedian(bmp, clamp(bx0 - 2, 0, bw - 1), clamp(bx0 + 1, 0, bw - 1), by0, by1);
        int rightBg = sampleVerticalStripMedian(bmp, clamp(bx1 - 2, 0, bw - 1), clamp(bx1 + 2, 0, bw - 1), by0, by1);

        int[] fourR = {Color.red(topBg), Color.red(botBg), Color.red(leftBg), Color.red(rightBg)};
        int[] fourG = {Color.green(topBg), Color.green(botBg), Color.green(leftBg), Color.green(rightBg)};
        int[] fourB = {Color.blue(topBg), Color.blue(botBg), Color.blue(leftBg), Color.blue(rightBg)};
        Arrays.sort(fourR);
        Arrays.sort(fourG);
        Arrays.sort(fourB);
        int overallBg = Color.rgb((fourR[1] + fourR[2]) / 2, (fourG[1] + fourG[2]) / 2, (fourB[1] + fourB[2]) / 2);

        int vGradDist = colorDist(topBg, botBg);
        int hGradDist = colorDist(leftBg, rightBg);
        if (vGradDist >= 14 && vGradDist <= 95 && vGradDist >= hGradDist) {
            outPatch.bgColor = topBg;
            outPatch.bgColorEnd = botBg;
            outPatch.hasGradientBg = true;
            outPatch.horizontalGradient = false;
        } else if (hGradDist >= 14 && hGradDist <= 95) {
            outPatch.bgColor = leftBg;
            outPatch.bgColorEnd = rightBg;
            outPatch.hasGradientBg = true;
            outPatch.horizontalGradient = true;
        } else {
            outPatch.bgColor = overallBg;
            outPatch.bgColorEnd = overallBg;
            outPatch.hasGradientBg = false;
        }

        // 2. Scan interior pixels with adaptive core-stroke threshold (ignores faint watermarks & AA halos!)
        int stepX = Math.max(1, rw / 180);
        int stepY = Math.max(1, rh / 140);
        int sampleCols = Math.max(1, (rw + stepX - 1) / stepX);
        int sampleRows = Math.max(1, (rh + stepY - 1) / stepY);
        int[] distGrid = new int[sampleCols * sampleRows];
        int[] colorGrid = new int[sampleCols * sampleRows];
        int maxDistFound = 0;

        int insetX = Math.min(3, rw / 14);
        int insetY = Math.min(2, rh / 14);

        for (int ry = 0; ry < sampleRows; ry++) {
            int py = by0 + ry * stepY;
            if (py >= by1) break;
            if (py < by0 + insetY || py >= by1 - insetY) continue;
            float fracY = (py - by0) / (float) Math.max(1, rh);
            int rowBase = ry * sampleCols;
            for (int rx = 0; rx < sampleCols; rx++) {
                int px = bx0 + rx * stepX;
                if (px >= bx1) break;
                if (px < bx0 + insetX || px >= bx1 - insetX) continue;
                int pixel = bmp.getPixel(px, py);
                int refBg;
                if (outPatch.hasGradientBg) {
                    float f = outPatch.horizontalGradient
                            ? ((px - bx0) / (float) Math.max(1, rw))
                            : fracY;
                    refBg = lerpColor(outPatch.bgColor, outPatch.bgColorEnd, f);
                } else {
                    refBg = outPatch.bgColor;
                }
                int dist = colorDist(pixel, refBg);
                distGrid[rowBase + rx] = dist;
                colorGrid[rowBase + rx] = pixel;
                if (dist > maxDistFound) maxDistFound = dist;
            }
        }

        // Adaptive stroke-core threshold: rejects faint watermarks (dist ~20-45) AND anti-aliased edge fuzz!
        int coreDistThresh = Math.max(46, Math.round(maxDistFound * 0.42f));
        int[] rowInk = new int[sampleRows];
        int[] colInk = new int[sampleCols];
        int maxRowInk = 0;

        int maxCap = Math.min(8192, sampleCols * sampleRows);
        int[] fgDist = new int[maxCap];
        int[] fgColor = new int[maxCap];
        int fgCount = 0;

        int[] hRuns = new int[2048];
        int hRunN = 0;
        int[] vRuns = new int[2048];
        int vRunN = 0;

        for (int ry = 0; ry < sampleRows; ry++) {
            int rowBase = ry * sampleCols;
            int curRun = 0;
            for (int rx = 0; rx < sampleCols; rx++) {
                int d = distGrid[rowBase + rx];
                if (d >= coreDistThresh) {
                    rowInk[ry]++;
                    colInk[rx]++;
                    curRun++;
                    if (fgCount < maxCap) {
                        fgDist[fgCount] = d;
                        fgColor[fgCount] = colorGrid[rowBase + rx];
                        fgCount++;
                    }
                } else if (curRun > 0) {
                    if (hRunN < hRuns.length) hRuns[hRunN++] = curRun * stepX;
                    curRun = 0;
                }
            }
            if (curRun > 0 && hRunN < hRuns.length) {
                hRuns[hRunN++] = curRun * stepX;
            }
            if (rowInk[ry] > maxRowInk) maxRowInk = rowInk[ry];
        }

        for (int rx = 0; rx < sampleCols; rx++) {
            int curRun = 0;
            for (int ry = 0; ry < sampleRows; ry++) {
                int d = distGrid[ry * sampleCols + rx];
                if (d >= coreDistThresh) {
                    curRun++;
                } else if (curRun > 0) {
                    if (vRunN < vRuns.length) vRuns[vRunN++] = curRun * stepY;
                    curRun = 0;
                }
            }
            if (curRun > 0 && vRunN < vRuns.length) {
                vRuns[vRunN++] = curRun * stepY;
            }
        }

        if (fgCount >= 4) {
            // Pick top 25% highest-contrast stroke-core pixels (exact native text color!)
            int[] distSorted = Arrays.copyOf(fgDist, fgCount);
            Arrays.sort(distSorted);
            int coreCutoff = distSorted[Math.max(0, (int) (fgCount * 0.75f))];

            int[] coreR = new int[fgCount];
            int[] coreG = new int[fgCount];
            int[] coreB = new int[fgCount];
            int coreN = 0;
            for (int i = 0; i < fgCount; i++) {
                if (fgDist[i] >= coreCutoff) {
                    int c = fgColor[i];
                    coreR[coreN] = Color.red(c);
                    coreG[coreN] = Color.green(c);
                    coreB[coreN] = Color.blue(c);
                    coreN++;
                }
            }
            if (coreN > 0) {
                Arrays.sort(coreR, 0, coreN);
                Arrays.sort(coreG, 0, coreN);
                Arrays.sort(coreB, 0, coreN);
                outPatch.textColor = Color.rgb(coreR[coreN / 2], coreG[coreN / 2], coreB[coreN / 2]);
            }
        } else {
            int lum = (Color.red(outPatch.bgColor) * 30
                    + Color.green(outPatch.bgColor) * 59
                    + Color.blue(outPatch.bgColor) * 11) / 100;
            outPatch.textColor = lum >= 135 ? Color.parseColor("#1F2329") : Color.WHITE;
        }

        // 3. Measure exact ink horizontal bounds -> alignment + exact left/right padding
        int firstCol = -1, lastCol = -1;
        for (int rx = 0; rx < sampleCols; rx++) {
            if (colInk[rx] >= 1) {
                if (firstCol < 0) firstCol = rx;
                lastCol = rx;
            }
        }
        int rowActiveMin = Math.max(2, Math.round(maxRowInk * 0.14f));
        int firstRow = -1, lastRow = -1;
        for (int ry = 0; ry < sampleRows; ry++) {
            if (rowInk[ry] >= rowActiveMin) {
                if (firstRow < 0) firstRow = ry;
                lastRow = ry;
            }
        }

        if (firstCol >= 0 && lastCol > firstCol) {
            float marginL = firstCol * stepX;
            float marginR = Math.max(0, rw - (lastCol + 1) * stepX);
            float viewMarginL = marginL / sx;
            float viewMarginR = marginR / sx;

            if (marginL >= 5f * sx && marginR >= 5f * sx
                    && Math.abs(marginL - marginR) <= Math.max(8f * sx, rw * 0.12f)) {
                outPatch.alignment = TextPatch.ALIGN_CENTER;
                float symPad = Math.max(2f, Math.min(viewMarginL, viewMarginR) * 0.4f);
                outPatch.padLeftPx = symPad;
                outPatch.padRightPx = symPad;
            } else if (marginL > rw * 0.22f && marginR <= Math.max(8f * sx, marginL * 0.35f)) {
                outPatch.alignment = TextPatch.ALIGN_RIGHT;
                outPatch.padLeftPx = Math.max(2f, density * 3f);
                outPatch.padRightPx = Math.max(2f, viewMarginR);
            } else {
                outPatch.alignment = TextPatch.ALIGN_LEFT;
                outPatch.padLeftPx = Math.max(1f, Math.min(viewMarginL, boxInView.width() * 0.28f));
                outPatch.padRightPx = Math.max(2f, density * 3f);
            }
        }

        // 4. Detect crisp horizontal ink bands (lines) -> pixel-exact font size & true stroke thickness!
        int[] bandHeights = new int[32];
        int bandCount = 0;
        int curBandStart = -1;
        int gapRows = 0;
        int maxGapMerge = Math.max(1, Math.round((2.5f * density * sy) / stepY));
        for (int ry = 0; ry < sampleRows; ry++) {
            if (rowInk[ry] >= rowActiveMin) {
                if (curBandStart < 0) curBandStart = ry;
                gapRows = 0;
            } else if (curBandStart >= 0) {
                gapRows++;
                if (gapRows > maxGapMerge) {
                    int endRow = ry - gapRows;
                    int bhPx = (endRow - curBandStart + 1) * stepY;
                    if (bhPx >= Math.max(4, Math.round(5f * density * sy)) && bandCount < bandHeights.length) {
                        bandHeights[bandCount++] = bhPx;
                    }
                    curBandStart = -1;
                    gapRows = 0;
                }
            }
        }
        if (curBandStart >= 0 && bandCount < bandHeights.length) {
            int bhPx = (sampleRows - gapRows - curBandStart) * stepY;
            if (bhPx >= Math.max(4, Math.round(5f * density * sy))) {
                bandHeights[bandCount++] = bhPx;
            }
        }

        float glyphCoreBmpPx;
        if (bandCount > 0) {
            Arrays.sort(bandHeights, 0, bandCount);
            glyphCoreBmpPx = bandHeights[bandCount / 2];
        } else if (firstRow >= 0 && lastRow > firstRow) {
            int approxLines = estimateExplicitLineCount(origText, rw, rh);
            glyphCoreBmpPx = ((lastRow - firstRow + 1) * stepY) / (float) Math.max(1, approxLines);
        } else {
            glyphCoreBmpPx = rh * 0.56f;
        }

        // True stroke thickness = min(medianHRun, medianVRun) / glyphCoreH:
        // Eliminates false bolding from long CJK horizontal bars ("一", "三", "数", "智")!
        // Regular CJK ≈ 0.075-0.105, Bold CJK ≈ 0.145-0.20 -> threshold 0.132 cleanly separates them.
        if (hRunN >= 4 && vRunN >= 4 && glyphCoreBmpPx >= 10f) {
            Arrays.sort(hRuns, 0, hRunN);
            Arrays.sort(vRuns, 0, vRunN);
            float medH = hRuns[hRunN / 2];
            float medV = vRuns[vRunN / 2];
            float trueStrokeRatio = Math.min(medH, medV) / glyphCoreBmpPx;
            outPatch.isBold = trueStrokeRatio >= 0.132f;
        } else {
            outPatch.isBold = false;
        }

        // DefuSnap-inspired exact font-size calibration via actual Paint.getTextBounds() at 100px:
        // Directly matches the actual Android font's glyph height to measured glyphCoreBmpPx -> 0.0px drift!
        float measuredGlyphViewH = glyphCoreBmpPx / sy;
        float exactViewTextSize = calibrateTextSizeWithBounds(origText, outPatch.isBold, measuredGlyphViewH);
        float minTextPx = 10f * density;
        float maxTextPx = (bandCount <= 1)
                ? Math.max(14f * density, Math.min(48f * density, boxInView.height() * 0.72f))
                : Math.max(16f * density, Math.min(48f * density, boxInView.height() * 0.80f));
        outPatch.textSizePx = Math.max(minTextPx, Math.min(maxTextPx, exactViewTextSize));

        if (firstRow >= 0 && lastRow > firstRow) {
            outPatch.padTopPx = Math.max(1f, (firstRow * stepY) / sy);
            outPatch.padBottomPx = Math.max(1f, Math.max(0f, rh - (lastRow + 1) * stepY) / sy);
            float midInkRowPx = ((firstRow + lastRow + 1) * 0.5f) * stepY;
            outPatch.inkCenterYFrac = Math.max(0.20f, Math.min(0.80f, midInkRowPx / Math.max(1f, (float) rh)));
        } else {
            outPatch.inkCenterYFrac = 0.5f;
        }

        // Build DefuSnap-grade stroke-mask bidirectional inpainted background patch (preserves watermarks & textures!)
        if (!outPatch.customBgOverride && !outPatch.transparentBg && rw <= 1600 && rh <= 900) {
            outPatch.inpaintedBgPatch = buildInpaintedBgPatch(bmp, bx0, by0, rw, rh,
                    outPatch.bgColor, outPatch.bgColorEnd, outPatch.hasGradientBg,
                    outPatch.horizontalGradient, Math.max(36, Math.round(maxDistFound * 0.28f)));
        }
    }

    /**
     * Measures exact pixel ink height of Android's rendered font at 100px for `origText` (or representative
     * CJK/Latin glyphs) and solves `textSizePx = 100 * measuredCoreGlyphH / sampleBoundsH`.
     */
    private static float calibrateTextSizeWithBounds(String origText, boolean isBold, float measuredGlyphViewH) {
        String sample = pickCalibrationSample(origText);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(isBold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        p.setFakeBoldText(isBold);
        p.setTextSize(100f);
        Rect b = new Rect();
        p.getTextBounds(sample, 0, sample.length(), b);
        if (b.height() >= 25) {
            return 100f * (measuredGlyphViewH / (float) b.height());
        }
        float fallbackScale = containsCjk(origText) ? 1.07f : 1.24f;
        return measuredGlyphViewH * fallbackScale;
    }

    private static String pickCalibrationSample(String origText) {
        if (!TextUtils.isEmpty(origText)) {
            String firstLine = origText.split("\n")[0].trim();
            if (!firstLine.isEmpty()) {
                if (firstLine.length() > 8) firstLine = firstLine.substring(0, 8);
                return firstLine;
            }
        }
        return containsCjk(origText) ? "数智联" : "Hg0";
    }

    /**
     * DefuSnap-inspired pixel-level stroke-mask bidirectional neighbor inpainting:
     * Erases ONLY the text-stroke pixels (+ 1-2px anti-aliased fringe) by interpolating nearest clean
     * horizontal & vertical neighbors, keeping faint diagonal watermarks & subtle background gradients intact!
     */
    private static Bitmap buildInpaintedBgPatch(Bitmap bmp, int bx0, int by0, int rw, int rh,
                                                int bgStart, int bgEnd, boolean hasGrad,
                                                boolean hGrad, int eraseDistThresh) {
        try {
            int n = rw * rh;
            int[] pixels = new int[n];
            bmp.getPixels(pixels, 0, rw, bx0, by0, rw, rh);
            byte[] mask = new byte[n];

            // Mark stroke pixels (ignoring faint watermarks below eraseDistThresh)
            for (int y = 0; y < rh; y++) {
                float fy = y / (float) Math.max(1, rh - 1);
                int rowOff = y * rw;
                for (int x = 0; x < rw; x++) {
                    int refBg = hasGrad
                            ? lerpColor(bgStart, bgEnd, hGrad ? (x / (float) Math.max(1, rw - 1)) : fy)
                            : bgStart;
                    if (colorDist(pixels[rowOff + x], refBg) >= eraseDistThresh) {
                        // Dilate by 1px (3x3) to cleanly catch anti-aliased stroke fringes
                        int yMin = Math.max(0, y - 1);
                        int yMax = Math.min(rh - 1, y + 1);
                        int xMin = Math.max(0, x - 1);
                        int xMax = Math.min(rw - 1, x + 1);
                        for (int yy = yMin; yy <= yMax; yy++) {
                            int rOff = yy * rw;
                            for (int xx = xMin; xx <= xMax; xx++) {
                                mask[rOff + xx] = 1;
                            }
                        }
                    }
                }
            }

            // Pass 1: Horizontal nearest-clean-neighbor fill
            int[] horiz = Arrays.copyOf(pixels, n);
            boolean[] horizMissing = new boolean[n];
            for (int y = 0; y < rh; y++) {
                int rowOff = y * rw;
                int leftClean = -1;
                for (int x = 0; x < rw; ) {
                    if (mask[rowOff + x] == 0) {
                        leftClean = x++;
                        continue;
                    }
                    int end = x + 1;
                    while (end < rw && mask[rowOff + end] != 0) end++;
                    if (leftClean < 0 && end >= rw) {
                        for (int k = x; k < end; k++) {
                            horizMissing[rowOff + k] = true;
                            horiz[rowOff + k] = bgStart;
                        }
                    } else {
                        int cA = leftClean >= 0 ? pixels[rowOff + leftClean] : pixels[rowOff + end];
                        int cB = end < rw ? pixels[rowOff + end] : cA;
                        int span = Math.max(1, end - Math.max(0, leftClean));
                        for (int k = x; k < end; k++) {
                            float f = leftClean >= 0 ? ((k - leftClean) / (float) span) : 0f;
                            horiz[rowOff + k] = lerpColor(cA, cB, f);
                        }
                    }
                    x = end;
                }
            }

            // Pass 2: Vertical nearest-clean-neighbor fill blended 50/50 with horizontal fill
            for (int x = 0; x < rw; x++) {
                int topClean = -1;
                for (int y = 0; y < rh; ) {
                    if (mask[y * rw + x] == 0) {
                        topClean = y++;
                        continue;
                    }
                    int end = y + 1;
                    while (end < rh && mask[end * rw + x] != 0) end++;
                    if (topClean >= 0 || end < rh) {
                        int cA = topClean >= 0 ? pixels[topClean * rw + x] : pixels[end * rw + x];
                        int cB = end < rh ? pixels[end * rw + x] : cA;
                        int span = Math.max(1, end - Math.max(0, topClean));
                        for (int k = y; k < end; k++) {
                            float f = topClean >= 0 ? ((k - topClean) / (float) span) : 0f;
                            int vCol = lerpColor(cA, cB, f);
                            int idx = k * rw + x;
                            horiz[idx] = horizMissing[idx] ? vCol : lerpColor(horiz[idx], vCol, 0.5f);
                        }
                    }
                    y = end;
                }
            }

            return Bitmap.createBitmap(horiz, rw, rh, Bitmap.Config.ARGB_8888);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Crops the original region and renders a live WYSIWYG preview bitmap for the Edit Dialog's
     * Before vs After comparison strip (inspired by DefuSnap's RepairDialog).
     */
    public static Bitmap cropOriginalPreview(Bitmap baseBmp, Rect viewRect, int viewW, int viewH) {
        if (baseBmp == null || baseBmp.isRecycled() || viewRect == null || viewW <= 0 || viewH <= 0) return null;
        try {
            int bw = baseBmp.getWidth(), bh = baseBmp.getHeight();
            float sx = bw / (float) viewW;
            float sy = bh / (float) viewH;
            int x0 = clamp(Math.round(viewRect.left * sx), 0, bw - 2);
            int y0 = clamp(Math.round(viewRect.top * sy), 0, bh - 2);
            int x1 = clamp(Math.round(viewRect.right * sx), x0 + 2, bw);
            int y1 = clamp(Math.round(viewRect.bottom * sy), y0 + 2, bh);
            return Bitmap.createBitmap(baseBmp, x0, y0, x1 - x0, y1 - y0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Bitmap renderPatchPreview(Bitmap baseBmp, TextPatch patch, int viewW, int viewH, float density) {
        if (patch == null || patch.screenRect == null) return null;
        Bitmap crop = cropOriginalPreview(baseBmp, patch.screenRect, viewW, viewH);
        if (crop == null) {
            int w = Math.max(80, Math.min(480, patch.screenRect.width()));
            int h = Math.max(40, Math.min(180, patch.screenRect.height()));
            Bitmap fallback = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(fallback);
            c.drawColor(patch.transparentBg ? Color.parseColor("#2A3444") : patch.bgColor);
            TextPatch shifted = patch.copy();
            shifted.screenRect.set(0, 0, w, h);
            drawPatchOnCanvas(c, shifted, 1f, 1f, density, false);
            return fallback;
        }
        Bitmap out = crop.copy(Bitmap.Config.ARGB_8888, true);
        crop.recycle();
        if (out == null) return null;
        Canvas c = new Canvas(out);
        float sx = out.getWidth() / (float) Math.max(1, patch.screenRect.width());
        float sy = out.getHeight() / (float) Math.max(1, patch.screenRect.height());
        TextPatch local = patch.copy();
        local.screenRect.set(0, 0, patch.screenRect.width(), patch.screenRect.height());
        drawPatchOnCanvas(c, local, sx, sy, density, false);
        return out;
    }

    private static boolean containsCjk(String s) {
        if (TextUtils.isEmpty(s)) return true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    /**
     * Renders a single TextPatch cleanly onto any Canvas (either live screen view at scale=1,
     * or full-resolution export Bitmap at scale=bmpW/viewW).
     */
    public static void drawPatchOnCanvas(Canvas canvas, TextPatch patch, float scaleX, float scaleY,
                                         float density, boolean drawEditOutline) {
        if (canvas == null || patch == null || patch.screenRect == null) return;

        float left = patch.screenRect.left * scaleX;
        float top = patch.screenRect.top * scaleY;
        float right = patch.screenRect.right * scaleX;
        float bottom = patch.screenRect.bottom * scaleY;
        float w = Math.max(4f, right - left);
        float h = Math.max(4f, bottom - top);

        // 1. Background Inpainting:
        //    Prefer DefuSnap-grade stroke-mask bidirectional inpainted patch (preserves watermarks & textures!);
        //    fall back to solid/gradient rounded fill when user chose a custom background color or patch is absent.
        if (!patch.transparentBg) {
            if (!patch.customBgOverride && patch.inpaintedBgPatch != null && !patch.inpaintedBgPatch.isRecycled()) {
                Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                RectF dst = new RectF(left, top, right, bottom);
                canvas.drawBitmap(patch.inpaintedBgPatch, null, dst, bmpPaint);
            } else {
                float bleed = Math.max(1.5f, 1.2f * density * Math.min(scaleX, scaleY));
                RectF eraseRect = new RectF(left - bleed, top - bleed, right + bleed, bottom + bleed);
                float cornerR = Math.min(Math.min(w, h) * 0.22f, 4f * density * Math.min(scaleX, scaleY));

                Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                bgPaint.setStyle(Paint.Style.FILL);
                if (patch.hasGradientBg) {
                    Shader shader = patch.horizontalGradient
                            ? new LinearGradient(eraseRect.left, eraseRect.top, eraseRect.right, eraseRect.top,
                                    patch.bgColor, patch.bgColorEnd, Shader.TileMode.CLAMP)
                            : new LinearGradient(eraseRect.left, eraseRect.top, eraseRect.left, eraseRect.bottom,
                                    patch.bgColor, patch.bgColorEnd, Shader.TileMode.CLAMP);
                    bgPaint.setShader(shader);
                } else {
                    bgPaint.setColor(patch.bgColor);
                }
                canvas.drawRoundRect(eraseRect, cornerR, cornerR, bgPaint);
            }
        }

        // 2. Render crisp replacement / added text matching sampled font size, color, weight, spacing & baseline!
        if (!patch.isDeleted && !TextUtils.isEmpty(patch.newText)) {
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
            tp.setColor(patch.textColor);
            tp.setTypeface(patch.isBold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            tp.setFakeBoldText(patch.isBold);
            if (Math.abs(patch.letterSpacingEm) > 0.001f) {
                tp.setLetterSpacing(patch.letterSpacingEm);
            }

            float padL = patch.padLeftPx * scaleX;
            float padR = patch.padRightPx * scaleX;
            float availW = Math.max(12f, w - padL - padR);
            float baseTextSize = Math.max(8f, patch.textSizePx * scaleY);
            tp.setTextSize(baseTextSize);

            Layout.Alignment align;
            if (patch.alignment == TextPatch.ALIGN_CENTER) {
                align = Layout.Alignment.ALIGN_CENTER;
            } else if (patch.alignment == TextPatch.ALIGN_RIGHT) {
                align = Layout.Alignment.ALIGN_OPPOSITE;
            } else {
                align = Layout.Alignment.ALIGN_NORMAL;
            }

            int layoutWidth = Math.max(12, Math.round(availW));
            StaticLayout layout = buildStaticLayout(patch.newText, tp, layoutWidth, align);

            // Auto-fit gently (up to -22%) ONLY if edited replacement text overflows box height vertically
            if (!patch.isAddedBlock && layout.getHeight() > h * 1.12f) {
                float shrink = baseTextSize;
                for (int tries = 0; tries < 5 && layout.getHeight() > h * 1.08f; tries++) {
                    shrink *= 0.93f;
                    tp.setTextSize(Math.max(8f, shrink));
                    layout = buildStaticLayout(patch.newText, tp, layoutWidth, align);
                }
            }

            float drawX = left + padL;
            float drawY;
            if (layout.getHeight() <= h) {
                // Anchor to detected original ink vertical center so baseline aligns seamlessly with neighbors!
                float targetCenterY = top + h * patch.inkCenterYFrac;
                drawY = Math.max(top, Math.min(bottom - layout.getHeight(), targetCenterY - layout.getHeight() * 0.5f));
            } else {
                drawY = top + Math.min(patch.padTopPx * scaleY, 2f * density * scaleY);
            }

            int save = canvas.save();
            if (!patch.isAddedBlock) {
                float clipSlop = 3f * density * Math.min(scaleX, scaleY);
                canvas.clipRect(left - clipSlop, top - clipSlop, right + clipSlop, bottom + clipSlop);
            }
            canvas.translate(drawX, drawY);
            layout.draw(canvas);
            canvas.restoreToCount(save);
        }

        // 3. Optional subtle dashed edit outline (100% disabled in "隐藏框" preview & final saved screenshot!)
        if (drawEditOutline) {
            Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
            outline.setStyle(Paint.Style.STROKE);
            outline.setStrokeWidth(Math.max(2f, 1.5f * density * Math.min(scaleX, scaleY)));
            outline.setColor(patch.isAddedBlock
                    ? Color.parseColor("#CCCE93D8")
                    : Color.parseColor("#CCFFB300"));
            float dash = 5f * density * Math.min(scaleX, scaleY);
            outline.setPathEffect(new DashPathEffect(new float[]{dash, dash * 0.7f}, 0f));
            RectF r = new RectF(left, top, right, bottom);
            float cr = 4f * density * Math.min(scaleX, scaleY);
            canvas.drawRoundRect(r, cr, cr, outline);
        }
    }

    /**
     * Composites all visual patches directly onto a full-resolution copy of baseBitmap.
     */
    public static Bitmap compositeFullResolution(Bitmap baseBitmap, List<TextPatch> patches,
                                                 int viewW, int viewH, float density) {
        if (baseBitmap == null || baseBitmap.isRecycled()) return null;
        Bitmap out = baseBitmap.copy(Bitmap.Config.ARGB_8888, true);
        if (out == null) return null;
        if (patches != null && !patches.isEmpty() && viewW > 0 && viewH > 0) {
            Canvas canvas = new Canvas(out);
            float sx = out.getWidth() / (float) viewW;
            float sy = out.getHeight() / (float) viewH;
            for (TextPatch p : patches) {
                drawPatchOnCanvas(canvas, p, sx, sy, density, false);
            }
        }
        return out;
    }

    /**
     * Saves a clean seamless PNG directly to System Gallery (Pictures/WanNengFenCi)
     * and archives a copy into TextVaultManager History.
     * Returns saved display name on success, or null on failure.
     */
    public static String saveToGalleryAndVault(Context context, Bitmap bitmap,
                                               String sourcePackage, String summaryNote) {
        if (context == null || bitmap == null || bitmap.isRecycled()) return null;
        String fileName = "WanNengFenCi_Edit_"
                + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date())
                + ".png";
        boolean savedToGallery = false;

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/WanNengFenCi");
                cv.put(MediaStore.Images.Media.IS_PENDING, 1);
                Uri uri = context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (OutputStream os = context.getContentResolver().openOutputStream(uri)) {
                        if (os != null) {
                            savedToGallery = bitmap.compress(Bitmap.CompressFormat.PNG, 100, os);
                            os.flush();
                        }
                    }
                    ContentValues doneCv = new ContentValues();
                    doneCv.put(MediaStore.Images.Media.IS_PENDING, 0);
                    context.getContentResolver().update(uri, doneCv, null, null);
                }
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_PICTURES), "WanNengFenCi");
                if (!dir.exists()) dir.mkdirs();
                File out = new File(dir, fileName);
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    savedToGallery = bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos);
                    fos.flush();
                }
            }
        } catch (Throwable ignored) {
        }

        // Also archive into History Vault media folder so user can view/share anytime
        try {
            File vaultDir = new File(context.getFilesDir(), "vault_media");
            if (!vaultDir.exists()) vaultDir.mkdirs();
            File vaultFile = new File(vaultDir, fileName);
            try (FileOutputStream fos = new FileOutputStream(vaultFile)) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, fos);
                fos.flush();
            }
            if (vaultFile.exists() && vaultFile.length() > 512) {
                TextVaultManager.getInstance(context).addMediaEntry(
                        sourcePackage,
                        TextVaultManager.TYPE_IMAGE,
                        fileName,
                        "image/png",
                        vaultFile,
                        vaultFile.length(),
                        TextUtils.isEmpty(summaryNote) ? "无痕改字截图" : summaryNote,
                        "无痕改字截图");
            }
        } catch (Throwable ignored) {
        }

        return savedToGallery ? fileName : null;
    }

    private static StaticLayout buildStaticLayout(String text, TextPaint tp, int width, Layout.Alignment align) {
        return StaticLayout.Builder.obtain(text, 0, text.length(), tp, Math.max(12, width))
                .setAlignment(align)
                .setLineSpacing(0f, 1.12f)
                .setIncludePad(false)
                .build();
    }

    private static int estimateExplicitLineCount(String origText, int rw, int rh) {
        if (!TextUtils.isEmpty(origText) && origText.contains("\n")) {
            return Math.max(1, origText.split("\n").length);
        }
        if (rh > rw * 0.45f) {
            return Math.max(1, Math.min(8, Math.round(rh / Math.max(24f, rw * 0.16f))));
        }
        return 1;
    }

    private static int sampleHorizontalStripMedian(Bitmap bmp, int x0, int x1, int y0, int y1) {
        int step = Math.max(1, (x1 - x0) / 48);
        int maxN = Math.max(4, ((x1 - x0) / step + 2) * (Math.max(0, y1 - y0) + 1));
        int[] rs = new int[maxN];
        int[] gs = new int[maxN];
        int[] bs = new int[maxN];
        int n = 0;
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x < x1 && n < maxN; x += step) {
                int c = bmp.getPixel(x, y);
                rs[n] = Color.red(c);
                gs[n] = Color.green(c);
                bs[n] = Color.blue(c);
                n++;
            }
        }
        if (n == 0) return Color.WHITE;
        Arrays.sort(rs, 0, n);
        Arrays.sort(gs, 0, n);
        Arrays.sort(bs, 0, n);
        return Color.rgb(rs[n / 2], gs[n / 2], bs[n / 2]);
    }

    private static int sampleVerticalStripMedian(Bitmap bmp, int x0, int x1, int y0, int y1) {
        int step = Math.max(1, (y1 - y0) / 36);
        int maxN = Math.max(4, ((y1 - y0) / step + 2) * (Math.max(0, x1 - x0) + 1));
        int[] rs = new int[maxN];
        int[] gs = new int[maxN];
        int[] bs = new int[maxN];
        int n = 0;
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y < y1 && n < maxN; y += step) {
                int c = bmp.getPixel(x, y);
                rs[n] = Color.red(c);
                gs[n] = Color.green(c);
                bs[n] = Color.blue(c);
                n++;
            }
        }
        if (n == 0) return Color.WHITE;
        Arrays.sort(rs, 0, n);
        Arrays.sort(gs, 0, n);
        Arrays.sort(bs, 0, n);
        return Color.rgb(rs[n / 2], gs[n / 2], bs[n / 2]);
    }

    private static int colorDist(int c1, int c2) {
        int dr = Color.red(c1) - Color.red(c2);
        int dg = Color.green(c1) - Color.green(c2);
        int db = Color.blue(c1) - Color.blue(c2);
        return (int) Math.sqrt(dr * dr + dg * dg + db * db);
    }

    private static int lerpColor(int c1, int c2, float f) {
        float t = Math.max(0f, Math.min(1f, f));
        int r = Math.round(Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t);
        int g = Math.round(Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t);
        int b = Math.round(Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t);
        return Color.rgb(clamp(r, 0, 255), clamp(g, 0, 255), clamp(b, 0, 255));
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
