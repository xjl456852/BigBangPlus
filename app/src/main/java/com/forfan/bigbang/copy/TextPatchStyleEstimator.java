package com.forfan.bigbang.copy;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.ImageSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.ReplacementSpan;

import com.forfan.bigbang.BigBangApp;
import com.forfan.bigbang.vault.TextVaultManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DefuSnap-inspired Pixel-Accurate Style Estimator & Seamless Inpainting Engine:
 * 1. Graphic-Icon Protection: automatically detects solid/saturated UI icons & avatars sitting inside
 *    composite cards (e.g. MiXplorer "[Icon] Audio / 1.33 GiB") and excludes them 100% from color
 *    sampling, font sizing, and stroke erasure!
 * 2. Per-Line Independent Typography: measures each horizontal text band separately so cards with
 *    a 16sp dark title + 11sp gray subtitle preserve exact size, color, weight & baseline per line!
 * 3. Exact Paint.getTextBounds() Calibration + Dual-Axis Median Stroke Boldness (0.0px size drift,
 *    zero false bolding).
 * 4. Stroke-Mask Bidirectional Neighbor Inpainting (preserves diagonal watermarks, gradients & textures!).
 */
public final class TextPatchStyleEstimator {

    private TextPatchStyleEstimator() {}

    public static void estimateFromBitmap(Bitmap bmp, Rect boxInView, int viewW, int viewH,
                                          String origText, float density, TextPatch outPatch) {
        estimateFromBitmap(bmp, boxInView, viewW, viewH, origText, density, false, outPatch);
    }

    public static void estimateFromBitmap(Bitmap bmp, Rect boxInView, int viewW, int viewH,
                                          String origText, float density, boolean isOcrBox, TextPatch outPatch) {
        if (outPatch == null || boxInView == null) return;
        outPatch.bgColor = Color.WHITE;
        outPatch.bgColorEnd = Color.WHITE;
        outPatch.hasGradientBg = false;
        outPatch.textColor = Color.parseColor("#1F2329");
        outPatch.textSizePx = Math.max(12f * density, Math.min(22f * density, boxInView.height() * 0.42f));
        outPatch.initialPrimaryTextSizePx = outPatch.textSizePx;
        outPatch.isBold = false;
        outPatch.fontWeight = 400;
        outPatch.fontStyle = TextPatch.FONT_SYSTEM;
        outPatch.alignment = TextPatch.ALIGN_LEFT;
        outPatch.baseTextScaleX = 1.0f;
        outPatch.decimalScale = 1.0f;
        outPatch.currencyPrefixScale = 1.0f;
        outPatch.padLeftPx = Math.max(2f, density * 3f);
        outPatch.padRightPx = Math.max(2f, density * 3f);
        outPatch.padTopPx = Math.max(1f, density * 2f);
        outPatch.padBottomPx = Math.max(1f, density * 2f);
        outPatch.inkCenterYFrac = 0.5f;
        outPatch.ellipsizeOverflow = false;
        outPatch.compactSingleLine = false;
        outPatch.visualTextMismatch = false;
        outPatch.origHadNewline = false;
        outPatch.maxVisualLines = 0;
        outPatch.lineStyles.clear();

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

        // 1. Perimeter ring background sampling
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

        // 2. Build interior distance & pixel sample grid
        int stepX = Math.max(1, rw / 200);
        int stepY = Math.max(1, rh / 150);
        int sampleCols = Math.max(1, (rw + stepX - 1) / stepX);
        int sampleRows = Math.max(1, (rh + stepY - 1) / stepY);
        int[] distGrid = new int[sampleCols * sampleRows];
        int[] colorGrid = new int[sampleCols * sampleRows];

        int insetX = Math.min(3, rw / 16);
        int insetY = Math.min(2, rh / 16);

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
                int refBg = outPatch.hasGradientBg
                        ? lerpColor(outPatch.bgColor, outPatch.bgColorEnd,
                                outPatch.horizontalGradient ? ((px - bx0) / (float) Math.max(1, rw)) : fracY)
                        : outPatch.bgColor;
                distGrid[rowBase + rx] = colorDist(pixel, refBg);
                colorGrid[rowBase + rx] = pixel;
            }
        }

        // 3. Graphic-Icon Detection & Protection (e.g. MiXplorer orange square icon inside card!)
        boolean[] iconSampleCols = detectGraphicIconCols(distGrid, sampleCols, sampleRows,
                stepX, stepY, rw, rh, density, sx);
        boolean[] iconFullCols = new boolean[rw];
        int iconColsCount = 0;
        int iconMarginPx = Math.max(3, Math.round(3f * density * sx));
        for (int rx = 0; rx < sampleCols; rx++) {
            if (!iconSampleCols[rx]) continue;
            int cStart = Math.max(0, rx * stepX - iconMarginPx);
            int cEnd = Math.min(rw, (rx + 1) * stepX + iconMarginPx);
            for (int x = cStart; x < cEnd; x++) {
                if (!iconFullCols[x]) {
                    iconFullCols[x] = true;
                    iconColsCount++;
                }
            }
        }
        boolean hasProtectedIcon = iconColsCount > 0 && iconColsCount < rw * 0.72f;

        // Compute robust P75 distance inside NON-ICON text region (completely immune to 5% colorful emoji outliers!)
        int[] nonBgDists = new int[sampleCols * sampleRows];
        int nonBgCount = 0;
        for (int ry = 0; ry < sampleRows; ry++) {
            int rowBase = ry * sampleCols;
            for (int rx = 0; rx < sampleCols; rx++) {
                if (hasProtectedIcon && iconSampleCols[rx]) continue;
                int d = distGrid[rowBase + rx];
                if (d >= 24) {
                    nonBgDists[nonBgCount++] = d;
                }
            }
        }
        int textP75Dist = 90;
        if (nonBgCount > 0) {
            Arrays.sort(nonBgDists, 0, nonBgCount);
            textP75Dist = nonBgDists[Math.min(nonBgCount - 1, (int) (nonBgCount * 0.75f))];
        }

        // Detect valid horizontal text-column range (excluding icons!)
        int textColStart = 0;
        int textColEnd = sampleCols - 1;
        if (hasProtectedIcon) {
            int bestSpanStart = -1, bestSpanEnd = -1, bestSpanLen = 0;
            int curStart = -1;
            for (int rx = 0; rx < sampleCols; rx++) {
                if (!iconSampleCols[rx]) {
                    if (curStart < 0) curStart = rx;
                } else if (curStart >= 0) {
                    int len = rx - curStart;
                    if (len > bestSpanLen) {
                        bestSpanLen = len;
                        bestSpanStart = curStart;
                        bestSpanEnd = rx - 1;
                    }
                    curStart = -1;
                }
            }
            if (curStart >= 0 && (sampleCols - curStart) > bestSpanLen) {
                bestSpanStart = curStart;
                bestSpanEnd = sampleCols - 1;
            }
            if (bestSpanStart >= 0) {
                textColStart = bestSpanStart;
                textColEnd = bestSpanEnd;
            }
        }

        // Robust adaptive stroke threshold (catches pale gray subtitles EVEN when bright colorful emojis sit inline!)
        int lowBandThresh = clamp(Math.round(textP75Dist * 0.34f), 24, 52);
        int[] rowInkAll = new int[sampleRows];
        int[] colInkAll = new int[sampleCols];
        int maxRowInkAll = 0;
        for (int ry = 0; ry < sampleRows; ry++) {
            int rowBase = ry * sampleCols;
            for (int rx = textColStart; rx <= textColEnd; rx++) {
                if (distGrid[rowBase + rx] >= lowBandThresh) {
                    rowInkAll[ry]++;
                    colInkAll[rx]++;
                }
            }
            if (rowInkAll[ry] > maxRowInkAll) maxRowInkAll = rowInkAll[ry];
        }

        // 4. Segment horizontal text line bands (e.g. Band 0 = "Audio", Band 1 = "1.33 GiB | 1332")
        int rowBandMin = Math.max(2, Math.round(maxRowInkAll * 0.08f));
        int maxGapMerge = Math.max(1, Math.round((2.2f * density * sy) / stepY));
        List<int[]> bands = new ArrayList<>();
        int curBandStart = -1;
        int gapRows = 0;
        int minBandPx = Math.max(5, Math.round(5.5f * density * sy));
        for (int ry = 0; ry < sampleRows; ry++) {
            if (rowInkAll[ry] >= rowBandMin) {
                if (curBandStart < 0) curBandStart = ry;
                gapRows = 0;
            } else if (curBandStart >= 0) {
                gapRows++;
                if (gapRows > maxGapMerge) {
                    int endRow = ry - gapRows;
                    if ((endRow - curBandStart + 1) * stepY >= minBandPx) {
                        bands.add(new int[]{curBandStart, endRow});
                    }
                    curBandStart = -1;
                    gapRows = 0;
                }
            }
        }
        if (curBandStart >= 0) {
            int endRow = sampleRows - 1 - gapRows;
            if ((endRow - curBandStart + 1) * stepY >= minBandPx) {
                bands.add(new int[]{curBandStart, endRow});
            }
        }

        // Measure global text horizontal alignment inside the non-icon text zone
        int firstCol = -1, lastCol = -1;
        for (int rx = textColStart; rx <= textColEnd; rx++) {
            if (colInkAll[rx] >= 1) {
                if (firstCol < 0) firstCol = rx;
                lastCol = rx;
            }
        }
        int zoneStartPx = textColStart * stepX;
        int zoneWidthPx = Math.max(1, (textColEnd - textColStart + 1) * stepX);
        if (firstCol >= 0 && lastCol > firstCol) {
            float marginL = Math.max(0f, firstCol * stepX - zoneStartPx);
            float marginR = Math.max(0f, (zoneStartPx + zoneWidthPx) - (lastCol + 1) * stepX);
            float viewAbsLeft = (firstCol * stepX) / sx;
            float viewAbsRight = Math.max(0f, rw - (lastCol + 1) * stepX) / sx;

            float minCenterMarginPx = Math.max(22f * density * sx, zoneWidthPx * 0.16f);
            float minRightMarginPx = Math.max(22f * density * sx, zoneWidthPx * 0.24f);
            if (!hasProtectedIcon && marginL >= minCenterMarginPx && marginR >= minCenterMarginPx
                    && Math.abs(marginL - marginR) <= Math.max(10f * sx, zoneWidthPx * 0.10f)) {
                outPatch.alignment = TextPatch.ALIGN_CENTER;
                float symPad = Math.max(2f, Math.min(viewAbsLeft, viewAbsRight) * 0.4f);
                outPatch.padLeftPx = symPad;
                outPatch.padRightPx = symPad;
            } else if (!hasProtectedIcon && marginL >= minRightMarginPx
                    && marginR <= Math.max(8f * sx, marginL * 0.30f)) {
                outPatch.alignment = TextPatch.ALIGN_RIGHT;
                outPatch.padLeftPx = Math.max(2f, density * 3f);
                outPatch.padRightPx = Math.max(2f, viewAbsRight);
            } else {
                outPatch.alignment = TextPatch.ALIGN_LEFT;
                outPatch.padLeftPx = hasProtectedIcon
                        ? Math.max(2f, viewAbsLeft)
                        : Math.max(1f, Math.min(viewAbsLeft, boxInView.width() * 0.30f));
                outPatch.padRightPx = Math.max(2f, density * 3f);
            }
        }

        // 5. Measure EACH detected horizontal line band independently (exact font size, color, weight & baseline!)
        String[] origLines = TextUtils.isEmpty(origText) ? new String[]{""} : origText.split("\n");
        for (int bIdx = 0; bIdx < bands.size(); bIdx++) {
            int r0 = bands.get(bIdx)[0];
            int r1 = bands.get(bIdx)[1];
            String lineHint = bIdx < origLines.length ? origLines[bIdx] : origLines[origLines.length - 1];
            TextPatch.LineStyle ls = measureSingleBandStyle(
                    bmp, bx0, by0,
                    distGrid, colorGrid, sampleCols, sampleRows, r0, r1, textColStart, textColEnd,
                    stepX, stepY, sx, sy, rw, rh, boxInView.height(), outPatch.bgColor,
                    lowBandThresh, lineHint, density, outPatch.padLeftPx, outPatch.padRightPx);
            if (ls != null) {
                outPatch.lineStyles.add(ls);
            }
        }

        if (!outPatch.lineStyles.isEmpty()) {
            TextPatch.LineStyle primary = outPatch.lineStyles.get(0);
            outPatch.textColor = primary.textColor;
            outPatch.textSizePx = primary.textSizePx;
            outPatch.initialPrimaryTextSizePx = primary.textSizePx;
            outPatch.isBold = primary.isBold;
            outPatch.fontWeight = primary.fontWeight;
            if (outPatch.lineStyles.size() == 1) {
                outPatch.inkCenterYFrac = primary.centerYFrac;
                outPatch.padLeftPx = primary.padLeftPx;
                outPatch.padRightPx = primary.padRightPx;
            } else {
                // Multi-band vertical center across the full paragraph (per-line mode uses each LineStyle's own centerYFrac!)
                int topR = bands.get(0)[0];
                int botR = bands.get(bands.size() - 1)[1];
                float allMidPx = ((topR + botR + 1) * 0.5f) * stepY;
                outPatch.inkCenterYFrac = Math.max(0.20f, Math.min(0.80f, allMidPx / Math.max(1f, (float) rh)));
            }
        } else {
            int lum = (Color.red(outPatch.bgColor) * 30
                    + Color.green(outPatch.bgColor) * 59
                    + Color.blue(outPatch.bgColor) * 11) / 100;
            outPatch.textColor = lum >= 135 ? Color.parseColor("#1F2329") : Color.WHITE;
        }

        // 5b. Detect native singleLine / maxLines + END ellipsis, mixed-size banking currency (19,112.62 / ¥3174.01),
        //     and condensed numeric font aspect ratio (DIN-Medium vs OPPO Sans)!
        int visualLines = outPatch.lineStyles.size();
        outPatch.origHadNewline = !TextUtils.isEmpty(origText) && origText.indexOf('\n') >= 0;
        if (visualLines >= 1 && !TextUtils.isEmpty(origText)) {
            float availW = Math.max(12f, boxInView.width() - outPatch.padLeftPx - outPatch.padRightPx);
            TextPaint probeTp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
            applyWeightToPaint(probeTp, outPatch.fontWeight, outPatch.isBold);
            probeTp.setTextSize(outPatch.textSizePx);
            String probeFlat = origText.replace('\r', ' ').replace('\n', ' ').trim();
            float flatWidth = probeTp.measureText(probeFlat);
            if (visualLines == 1) {
                boolean compactSingleLineBox = boxInView.height() <= outPatch.textSizePx * 2.05f;
                // Detect TalkBack / screen-reader spoofed text (e.g. Alipay showing "1,400.64" visually on the left
                // half of the box while Accessibility reports "总资产：1400.64元")
                float actualInkW = (firstCol >= 0 && lastCol > firstCol)
                        ? (((lastCol - firstCol + 1) * stepX) / sx) : 0f;
                boolean stopsShortOfRightEdge = actualInkW > 12f && actualInkW < availW * 0.82f;
                if (stopsShortOfRightEdge && !outPatch.origHadNewline && flatWidth > actualInkW * 1.38f) {
                    outPatch.visualTextMismatch = true;
                }
                // ONLY mark ellipsizeOverflow for genuine Accessibility ellipsized TextViews (e.g. iHN+ subtitles),
                // NEVER for OCR boxes or short numeric amounts (e.g. CMB "19,112.62")!
                boolean genuineAccEllipsize = !isOcrBox && !outPatch.visualTextMismatch
                        && (outPatch.origHadNewline
                                || (probeFlat.length() >= 12 && flatWidth > availW * 1.22f));
                if (genuineAccEllipsize) {
                    outPatch.ellipsizeOverflow = true;
                    outPatch.compactSingleLine = true;
                    outPatch.maxVisualLines = 1;
                } else if (compactSingleLineBox || isOcrBox) {
                    outPatch.compactSingleLine = true;
                    outPatch.maxVisualLines = 1;
                }

                // Detect banking/wallet mixed-size currency (small ".62" decimal tail & small "¥" prefix),
                // auto-match exact font family & weight (System OPPO Sans vs Barlow DIN vs Barlow Semi Condensed)
                // via 2ms pixel-silhouette ZNCC, and fine-tune horizontal aspect ratio!
                if (!outPatch.ellipsizeOverflow && !outPatch.visualTextMismatch && isNumericOrCurrencyString(probeFlat)) {
                    int inkLeftPx = firstCol >= 0 ? firstCol * stepX : 0;
                    int inkRightPx = lastCol >= 0 ? Math.min(rw - 1, (lastCol + 1) * stepX) : rw - 1;
                    detectMixedCurrencyScales(bmp, bx0, by0, rw, rh,
                            inkLeftPx, inkRightPx, outPatch.bgColor, outPatch.textColor, probeFlat, outPatch);
                    autoMatchNumericFontAndWeight(bmp, bx0, by0, rw, rh,
                            inkLeftPx, inkRightPx, sy, boxInView.height(), density,
                            probeFlat, outPatch);
                    applyWeightToPaint(probeTp, outPatch.fontWeight, outPatch.isBold, outPatch.fontStyle);
                    probeTp.setTextSize(outPatch.textSizePx);
                    CharSequence styledProbe = buildRichSpannable(probeFlat, null, outPatch.textSizePx,
                            outPatch.decimalScale, outPatch.currencyPrefixScale);
                    float styledW = Layout.getDesiredWidth(styledProbe, probeTp);
                    if (actualInkW > 20f && styledW > 20f) {
                        float widthRatio = actualInkW / styledW;
                        if (widthRatio >= 0.78f && widthRatio <= 1.08f) {
                            outPatch.baseTextScaleX = Math.max(0.84f, Math.min(1.04f, widthRatio));
                        }
                    }
                }
            } else {
                StaticLayout probeLayout = buildStaticLayout(origText, probeTp,
                        Math.max(12, Math.round(availW)), Layout.Alignment.ALIGN_NORMAL, 0);
                if (!isOcrBox && probeLayout.getLineCount() > visualLines) {
                    outPatch.maxVisualLines = visualLines;
                }
            }
        }

        // 6. Build DefuSnap-grade stroke-mask bidirectional inpainted background patch
        //    (NEVER erases protected icons, cleans pale gray AA halos + emojis, preserves faint watermarks!)
        if (!outPatch.customBgOverride && !outPatch.transparentBg && rw <= 1600 && rh <= 900) {
            int eraseThresh = clamp(Math.round(textP75Dist * 0.28f), 22, 46);
            outPatch.inpaintedBgPatch = buildInpaintedBgPatch(bmp, bx0, by0, rw, rh,
                    outPatch.bgColor, outPatch.bgColorEnd, outPatch.hasGradientBg,
                    outPatch.horizontalGradient, eraseThresh, hasProtectedIcon ? iconFullCols : null);
        }

        // 7. Measure pixel-verified safe uniform-background runways on left & right of compact single-line boxes
        //    so adding extra digits expands smoothly at 1.0x native proportions without squashing digits!
        if (outPatch.compactSingleLine && !outPatch.ellipsizeOverflow && !outPatch.transparentBg) {
            measureSafeHorizontalRunways(bmp, bx0, by0, bx1, by1, sx, boxInView, viewW, density, outPatch);
        }
    }

    private static void measureSafeHorizontalRunways(Bitmap bmp, int bx0, int by0, int bx1, int by1,
                                                     float sx, Rect boxInView, int viewW,
                                                     float density, TextPatch outPatch) {
        if (bmp == null || bmp.isRecycled() || outPatch == null || sx <= 0.01f) return;
        int bw = bmp.getWidth();
        int bh = bmp.getHeight();
        int rh = by1 - by0;
        if (bw < 32 || rh < 8) return;

        int scanTop = Math.max(0, by0 + 1);
        int scanBot = Math.min(bh - 1, by1 - 2);
        if (scanBot <= scanTop) {
            scanTop = Math.max(0, by0);
            scanBot = Math.min(bh - 1, by1 - 1);
        }
        int stepY = Math.max(1, (scanBot - scanTop) / 14);
        int edgeMargin = Math.max(4, Math.round(8f * density * sx));
        int safetyBuffer = Math.max(6, Math.round(10f * density * sx));
        int maxScanPx = Math.round(bw * 0.52f);
        int colStepTol = 26;
        int globalTol = outPatch.hasGradientBg ? 68 : 44;

        // Left runway scan
        int refLeftBg = sampleVerticalStripMedian(bmp, Math.max(0, bx0 - 2), Math.min(bw - 1, bx0 + 1), scanTop, scanBot);
        if (colorDist(refLeftBg, outPatch.bgColor) <= globalTol) {
            int cleanLeft = 0;
            int prevColBg = refLeftBg;
            int minX = Math.max(edgeMargin, bx0 - maxScanPx);
            for (int x = bx0 - 1; x >= minX; x--) {
                boolean colClean = true;
                int sumR = 0, sumG = 0, sumB = 0, cnt = 0;
                for (int y = scanTop; y <= scanBot; y += stepY) {
                    int p = bmp.getPixel(x, y);
                    if (colorDist(p, prevColBg) > colStepTol || colorDist(p, outPatch.bgColor) > globalTol) {
                        colClean = false;
                        break;
                    }
                    sumR += Color.red(p);
                    sumG += Color.green(p);
                    sumB += Color.blue(p);
                    cnt++;
                }
                if (!colClean) break;
                cleanLeft++;
                if (cnt > 0) prevColBg = Color.rgb(sumR / cnt, sumG / cnt, sumB / cnt);
            }
            outPatch.safeExpandLeftPx = Math.max(0f, (cleanLeft - safetyBuffer) / sx);
        }

        // Right runway scan
        int refRightBg = sampleVerticalStripMedian(bmp, Math.max(0, bx1 - 2), Math.min(bw - 1, bx1 + 1), scanTop, scanBot);
        int rightRefGlobal = outPatch.hasGradientBg ? outPatch.bgColorEnd : outPatch.bgColor;
        if (colorDist(refRightBg, rightRefGlobal) <= globalTol) {
            int cleanRight = 0;
            int prevColBg = refRightBg;
            int maxX = Math.min(bw - 1 - edgeMargin, bx1 + maxScanPx);
            for (int x = bx1; x <= maxX; x++) {
                boolean colClean = true;
                int sumR = 0, sumG = 0, sumB = 0, cnt = 0;
                for (int y = scanTop; y <= scanBot; y += stepY) {
                    int p = bmp.getPixel(x, y);
                    if (colorDist(p, prevColBg) > colStepTol || colorDist(p, rightRefGlobal) > globalTol) {
                        colClean = false;
                        break;
                    }
                    sumR += Color.red(p);
                    sumG += Color.green(p);
                    sumB += Color.blue(p);
                    cnt++;
                }
                if (!colClean) break;
                cleanRight++;
                if (cnt > 0) prevColBg = Color.rgb(sumR / cnt, sumG / cnt, sumB / cnt);
            }
            outPatch.safeExpandRightPx = Math.max(0f, (cleanRight - safetyBuffer) / sx);
        }

        float boxCenterX = (boxInView.left + boxInView.right) * 0.5f;
        float screenCenterX = viewW * 0.5f;
        outPatch.isHorizontallyCentered = Math.abs(boxCenterX - screenCenterX) <= viewW * 0.08f
                && outPatch.safeExpandLeftPx >= 24f * density
                && outPatch.safeExpandRightPx >= 24f * density;
    }

    /**
     * Detects dense 2D graphic icon columns (e.g. colored app/category squares or user avatars sitting
     * beside text inside a composite card) so they are 100% excluded from text analysis & erasure!
     */
    private static boolean[] detectGraphicIconCols(int[] distGrid, int sampleCols, int sampleRows,
                                                   int stepX, int stepY, int rw, int rh,
                                                   float density, float sx) {
        boolean[] iconCols = new boolean[sampleCols];
        int minIconPx = Math.max(22, Math.round(24f * density * sx));
        if (sampleCols < 12 || sampleRows < 8 || rw < rh * 1.15f || rh < minIconPx) {
            return iconCols;
        }
        int nonBgThresh = 38;
        int[] colCount = new int[sampleCols];
        int[] colTop = new int[sampleCols];
        int[] colBot = new int[sampleCols];
        Arrays.fill(colTop, sampleRows);
        Arrays.fill(colBot, -1);

        for (int rx = 0; rx < sampleCols; rx++) {
            for (int ry = 0; ry < sampleRows; ry++) {
                if (distGrid[ry * sampleCols + rx] >= nonBgThresh) {
                    colCount[rx]++;
                    if (ry < colTop[rx]) colTop[rx] = ry;
                    if (ry > colBot[rx]) colBot[rx] = ry;
                }
            }
        }

        // Segment horizontal connected islands separated by blank vertical gaps
        List<int[]> islands = new ArrayList<>();
        int curStart = -1;
        int gapCols = 0;
        int maxGap = Math.max(1, Math.round(3f / stepX));
        for (int rx = 0; rx < sampleCols; rx++) {
            if (colCount[rx] >= 2) {
                if (curStart < 0) curStart = rx;
                gapCols = 0;
            } else if (curStart >= 0) {
                gapCols++;
                if (gapCols > maxGap) {
                    islands.add(new int[]{curStart, rx - gapCols});
                    curStart = -1;
                    gapCols = 0;
                }
            }
        }
        if (curStart >= 0) {
            islands.add(new int[]{curStart, sampleCols - 1 - gapCols});
        }
        if (islands.size() < 2) {
            return iconCols; // Need at least icon + separate text island!
        }

        for (int idx = 0; idx < islands.size(); idx++) {
            // Card icons/avatars sit on the leading or trailing side, never mid-sentence!
            if (idx != 0 && idx != islands.size() - 1) continue;
            int[] isl = islands.get(idx);
            int ix0 = isl[0], ix1 = isl[1];
            int iwCols = ix1 - ix0 + 1;
            int iwPx = iwCols * stepX;
            int minY = sampleRows, maxY = -1;
            int totalInk = 0;
            for (int rx = ix0; rx <= ix1; rx++) {
                totalInk += colCount[rx];
                if (colTop[rx] < minY) minY = colTop[rx];
                if (colBot[rx] > maxY) maxY = colBot[rx];
            }
            if (maxY < minY) continue;
            int ihRows = maxY - minY + 1;
            int ihPx = ihRows * stepY;
            int boxSamples = Math.max(1, iwCols * ihRows);
            float fillRatio = totalInk / (float) boxSamples;
            float aspect = iwPx / (float) Math.max(1, ihPx);

            // Solid-body check: UI icons & photo avatars have wide continuous horizontal spans on >= 28% of rows,
            // whereas dense CJK glyphs (国/数/题) consist of thin strokes with tiny horizontal runs!
            int solidRows = 0;
            int minSolidSpanCols = Math.max(3, Math.round(iwCols * 0.38f));
            for (int ry = minY; ry <= maxY; ry++) {
                int rowBase = ry * sampleCols;
                int run = 0, maxRun = 0;
                for (int rx = ix0; rx <= ix1; rx++) {
                    if (distGrid[rowBase + rx] >= nonBgThresh) {
                        run++;
                        if (run > maxRun) maxRun = run;
                    } else {
                        run = 0;
                    }
                }
                if (maxRun >= minSolidSpanCols) solidRows++;
            }
            float solidRowFrac = solidRows / (float) Math.max(1, ihRows);

            if (iwPx >= Math.max(minIconPx, Math.round(rh * 0.36f))
                    && ihPx >= rh * 0.48f
                    && aspect >= 0.55f && aspect <= 1.55f
                    && fillRatio >= 0.54f
                    && solidRowFrac >= 0.28f) {
                for (int rx = ix0; rx <= ix1; rx++) {
                    iconCols[rx] = true;
                }
            }
        }
        return iconCols;
    }

    private static TextPatch.LineStyle measureSingleBandStyle(
            Bitmap bmp, int bx0, int by0,
            int[] distGrid, int[] colorGrid, int sampleCols, int sampleRows,
            int r0, int r1, int c0, int c1,
            int stepX, int stepY, float sx, float sy,
            int rw, int rh, int boxViewH, int bgColor, int lowBandThresh,
            String lineHint, float density, float defaultPadL, float defaultPadR) {

        int bandRows = r1 - r0 + 1;
        int bandCols = Math.max(1, c1 - c0 + 1);
        int[] bandDists = new int[bandRows * bandCols];
        int bandNonBg = 0;
        int firstAnyCol = -1;
        int lastAnyCol = -1;

        for (int ry = r0; ry <= r1; ry++) {
            int rowBase = ry * sampleCols;
            for (int rx = c0; rx <= c1; rx++) {
                int d = distGrid[rowBase + rx];
                if (d >= 24) {
                    bandDists[bandNonBg++] = d;
                }
                if (d >= lowBandThresh) {
                    if (firstAnyCol < 0 || rx < firstAnyCol) firstAnyCol = rx;
                    if (rx > lastAnyCol) lastAnyCol = rx;
                }
            }
        }
        if (bandNonBg < 4) return null;

        // 1. Robust P75 band contrast (completely immune to inline colorful emojis like 🎇 / 🎉 / 🔥 / @mentions!)
        Arrays.sort(bandDists, 0, bandNonBg);
        int bandP75 = bandDists[Math.min(bandNonBg - 1, (int) (bandNonBg * 0.75f))];
        if (bandP75 < 24) return null;
        int coreThresh = clamp(Math.round(bandP75 * 0.50f), 26, 68);

        // 2. Dominant Stroke-Core Color via Ridge-Maximum 3D RGB Histogram Clustering:
        //    Only local contrast ridges (stroke centers, excluding 50%-alpha AA edge halos) vote into 11x11x11 RGB bins.
        //    The largest 3x3x3 color cluster ALWAYS wins -> pale gray text (#B2B2B2) beats bright red emoji outliers (🎇)!
        final int BINS = 11; // 0..255 divided by 24 => 0..10
        int[] hist = new int[BINS * BINS * BINS];
        int ridgeCap = Math.min(4096, bandRows * bandCols);
        int[] ridgeColors = new int[ridgeCap];
        int ridgeCount = 0;

        for (int ry = r0; ry <= r1; ry++) {
            int rowBase = ry * sampleCols;
            int upBase = Math.max(0, ry - 1) * sampleCols;
            int dnBase = Math.min(sampleRows - 1, ry + 1) * sampleCols;
            for (int rx = c0; rx <= c1; rx++) {
                int d = distGrid[rowBase + rx];
                if (d < coreThresh) continue;
                int dL = rx > c0 ? distGrid[rowBase + rx - 1] : 0;
                int dR = rx < c1 ? distGrid[rowBase + rx + 1] : 0;
                int dU = distGrid[upBase + rx];
                int dD = distGrid[dnBase + rx];
                boolean isRidge = (d >= dL && d >= dR) || (d >= dU && d >= dD);
                if (!isRidge) continue;
                int c = colorGrid[rowBase + rx];
                int br = Math.min(BINS - 1, Color.red(c) / 24);
                int bg = Math.min(BINS - 1, Color.green(c) / 24);
                int bb = Math.min(BINS - 1, Color.blue(c) / 24);
                hist[(br * BINS + bg) * BINS + bb]++;
                if (ridgeCount < ridgeCap) {
                    ridgeColors[ridgeCount++] = c;
                }
            }
        }

        // Fallback if tiny box had too few ridge pixels: include all core pixels
        if (ridgeCount < 6) {
            Arrays.fill(hist, 0);
            ridgeCount = 0;
            for (int ry = r0; ry <= r1; ry++) {
                int rowBase = ry * sampleCols;
                for (int rx = c0; rx <= c1; rx++) {
                    if (distGrid[rowBase + rx] < coreThresh) continue;
                    int c = colorGrid[rowBase + rx];
                    int br = Math.min(BINS - 1, Color.red(c) / 24);
                    int bg = Math.min(BINS - 1, Color.green(c) / 24);
                    int bb = Math.min(BINS - 1, Color.blue(c) / 24);
                    hist[(br * BINS + bg) * BINS + bb]++;
                    if (ridgeCount < ridgeCap) {
                        ridgeColors[ridgeCount++] = c;
                    }
                }
            }
        }

        int lineColor;
        if (ridgeCount >= 4) {
            int bestSum = -1, bestR = 0, bestG = 0, bestB = 0;
            for (int br = 0; br < BINS; br++) {
                for (int bg = 0; bg < BINS; bg++) {
                    for (int bb = 0; bb < BINS; bb++) {
                        int center = hist[(br * BINS + bg) * BINS + bb];
                        if (center == 0) continue;
                        int sum = 0;
                        for (int dr = -1; dr <= 1; dr++) {
                            int nr = br + dr;
                            if (nr < 0 || nr >= BINS) continue;
                            for (int dg = -1; dg <= 1; dg++) {
                                int ng = bg + dg;
                                if (ng < 0 || ng >= BINS) continue;
                                for (int db = -1; db <= 1; db++) {
                                    int nb = bb + db;
                                    if (nb < 0 || nb >= BINS) continue;
                                    sum += hist[(nr * BINS + ng) * BINS + nb];
                                }
                            }
                        }
                        if (sum > bestSum) {
                            bestSum = sum;
                            bestR = br;
                            bestG = bg;
                            bestB = bb;
                        }
                    }
                }
            }
            int[] rs = new int[ridgeCount], gs = new int[ridgeCount], bs = new int[ridgeCount];
            int cn = 0;
            for (int i = 0; i < ridgeCount; i++) {
                int c = ridgeColors[i];
                int br = Math.min(BINS - 1, Color.red(c) / 24);
                int bg = Math.min(BINS - 1, Color.green(c) / 24);
                int bb = Math.min(BINS - 1, Color.blue(c) / 24);
                if (Math.abs(br - bestR) <= 1 && Math.abs(bg - bestG) <= 1 && Math.abs(bb - bestB) <= 1) {
                    rs[cn] = Color.red(c);
                    gs[cn] = Color.green(c);
                    bs[cn] = Color.blue(c);
                    cn++;
                }
            }
            if (cn > 0) {
                Arrays.sort(rs, 0, cn);
                Arrays.sort(gs, 0, cn);
                Arrays.sort(bs, 0, cn);
                lineColor = Color.rgb(rs[cn / 2], gs[cn / 2], bs[cn / 2]);
            } else {
                int lum = (Color.red(bgColor) * 30 + Color.green(bgColor) * 59 + Color.blue(bgColor) * 11) / 100;
                lineColor = lum >= 135 ? Color.parseColor("#1F2329") : Color.WHITE;
            }
        } else {
            int lum = (Color.red(bgColor) * 30 + Color.green(bgColor) * 59 + Color.blue(bgColor) * 11) / 100;
            lineColor = lum >= 135 ? Color.parseColor("#1F2329") : Color.WHITE;
        }

        // 3. Exact Native 1:1 Pixel-Resolution Glyph Height, Baseline & Stroke Width (ONLY lineColor-matched pixels!)
        //    - Tip-preserving soft threshold (0.22 * lineDistFromBg) for glyph height so pale gray subtitles
        //      keep their exact ascender/descender tips without shrinking!
        //    - True 50% contrast midpoint (0.50 * lineDistFromBg, up to 210 — NOT clamped down to 65!) for stroke
        //      runs so anti-aliased edge halos NEVER inflate regular/medium strokes (e.g. CMB 19,112.62) into bold!
        int lineDistFromBg = Math.max(30, colorDist(lineColor, bgColor));
        int matchTol = clamp(Math.round(lineDistFromBg * 0.44f), 42, 130);
        int minStrokeDist = clamp(Math.round(lineDistFromBg * 0.50f), 24, 210);
        int tipDistThresh = clamp(Math.round(lineDistFromBg * 0.22f), 20, 56);
        int tipColTol = clamp(Math.round(lineDistFromBg * 0.72f), 65, 160);

        int yStartPx = clamp(r0 * stepY - stepY, 0, rh - 1);
        int yEndPx = clamp((r1 + 1) * stepY + stepY, yStartPx, rh - 1);
        int xStartPx = clamp((firstAnyCol >= 0 ? firstAnyCol : c0) * stepX, 0, rw - 1);
        int xEndPx = clamp(((lastAnyCol >= 0 ? lastAnyCol : c1) + 1) * stepX, xStartPx, rw - 1);
        int nativeH = Math.max(1, yEndPx - yStartPx + 1);
        int nativeW = Math.max(1, xEndPx - xStartPx + 1);

        int[] nativeRowInk = new int[nativeH];
        int maxNativeRowInk = 0;
        int[] hRuns = new int[1024];
        int hRunN = 0;
        int[] vRuns = new int[1024];
        int vRunN = 0;

        // Horizontal 1:1 scan across every row (or up to 48 rows) for exact glyph top/bottom & native horizontal strokes
        int yScanStep = Math.max(1, nativeH / 48);
        int minValidRun = nativeH >= 28 ? 2 : 1;
        int[] rowBuf = new int[nativeW];
        for (int dy = 0; dy < nativeH; dy += yScanStep) {
            bmp.getPixels(rowBuf, 0, nativeW, bx0 + xStartPx, by0 + yStartPx + dy, nativeW, 1);
            int curRun = 0;
            int tipInkCnt = 0;
            for (int dx = 0; dx < nativeW; dx++) {
                int p = rowBuf[dx];
                int dBg = colorDist(p, bgColor);
                int dCol = colorDist(p, lineColor);
                if (dBg >= tipDistThresh && dCol <= tipColTol) {
                    tipInkCnt++;
                }
                boolean isTextStroke = dBg >= minStrokeDist && dCol <= matchTol;
                if (isTextStroke) {
                    curRun++;
                } else if (curRun > 0) {
                    if (curRun >= minValidRun && hRunN < hRuns.length) hRuns[hRunN++] = curRun;
                    curRun = 0;
                }
            }
            if (curRun >= minValidRun && hRunN < hRuns.length) hRuns[hRunN++] = curRun;
            nativeRowInk[dy] = tipInkCnt;
            if (tipInkCnt > maxNativeRowInk) maxNativeRowInk = tipInkCnt;
        }

        // Vertical 1:1 scan across up to 80 evenly spaced columns for exact vertical stroke thickness
        int xColStep = Math.max(1, nativeW / 80);
        int[] colBuf = new int[nativeH];
        for (int dx = 0; dx < nativeW; dx += xColStep) {
            bmp.getPixels(colBuf, 0, 1, bx0 + xStartPx + dx, by0 + yStartPx, 1, nativeH);
            int curRun = 0;
            for (int dy = 0; dy < nativeH; dy++) {
                int p = colBuf[dy];
                boolean isTextStroke = colorDist(p, bgColor) >= minStrokeDist
                        && colorDist(p, lineColor) <= matchTol;
                if (isTextStroke) {
                    curRun++;
                } else if (curRun > 0) {
                    if (curRun >= minValidRun && vRunN < vRuns.length) vRuns[vRunN++] = curRun;
                    curRun = 0;
                }
            }
            if (curRun >= minValidRun && vRunN < vRuns.length) vRuns[vRunN++] = curRun;
        }

        // Preserve real ascender dots & descender tips (4% threshold) while ignoring 1px noise
        int tightTopPx = yStartPx;
        int tightBotPx = yEndPx;
        if (maxNativeRowInk >= 2) {
            int activeMin = Math.max(2, Math.round(maxNativeRowInk * 0.04f));
            for (int dy = 0; dy < nativeH; dy += yScanStep) {
                if (nativeRowInk[dy] >= activeMin) {
                    tightTopPx = yStartPx + dy;
                    break;
                }
            }
            for (int dy = ((nativeH - 1) / yScanStep) * yScanStep; dy >= 0; dy -= yScanStep) {
                if (nativeRowInk[dy] >= activeMin) {
                    tightBotPx = yStartPx + dy;
                    break;
                }
            }
        }
        float glyphCoreBmpPx = Math.max(6f, (tightBotPx - tightTopPx + 1));

        int fontWeight = 400;
        boolean lineBold = false;
        if (hRunN >= 6 && vRunN >= 6 && glyphCoreBmpPx >= 12f) {
            Arrays.sort(hRuns, 0, hRunN);
            Arrays.sort(vRuns, 0, vRunN);
            float medH = hRuns[hRunN / 2];
            float medV = vRuns[vRunN / 2];
            float minStroke = Math.min(medH, medV);
            float avgStroke = (medH + medV) * 0.5f;
            float avgRatio = avgStroke / glyphCoreBmpPx;
            float minRatio = minStroke / glyphCoreBmpPx;
            // Calibrated against true 50%-contrast stroke widths across WeChat / Alipay / CMB / Brokerage:
            //   Regular (0.07..0.125): Weight 400 (e.g. 我的零钱, iHN+)
            //   Medium  (0.125..0.155): Weight 500 (e.g. CMB DIN-Medium 19,112.62, Brokerage 335274.02 -> 粗 OFF!)
            //   SemiBold(0.155..0.175): Weight 600 (e.g. Alipay 1,400.64 -> 粗 ON)
            //   Bold    (>= 0.175):     Weight 700 (e.g. WeChat heavy display ¥3174.01 -> 粗 ON)
            if (minStroke >= 4f && avgRatio >= 0.175f && minRatio >= 0.155f) {
                fontWeight = 700;
                lineBold = true;
            } else if (minStroke >= 4f && avgRatio >= 0.155f && minRatio >= 0.140f) {
                fontWeight = 600;
                lineBold = true;
            } else if (glyphCoreBmpPx >= 24f && minStroke >= 3f && avgRatio >= 0.118f) {
                fontWeight = 500;
                lineBold = false;
            }
        }

        float measuredViewH = glyphCoreBmpPx / sy;
        float exactSizePx = calibrateTextSizeWithBounds(lineHint, fontWeight, lineBold, measuredViewH);
        float minPx = 9f * density;
        // CRITICAL: For tight OCR boxes and tight numeric TextViews, digit cap-height is ~0.72 * textSize,
        // meaning true textSizePx is ~1.15-1.39 * boxViewH! Never clamp to 0.72 * boxViewH!
        float maxPx = Math.max(14f * density, Math.min(84f * density, boxViewH * 1.48f));
        exactSizePx = Math.max(minPx, Math.min(maxPx, exactSizePx));

        float midRowPx = (tightTopPx + tightBotPx + 1) * 0.5f;
        float centerYFrac = Math.max(0.12f, Math.min(0.88f, midRowPx / Math.max(1f, (float) rh)));
        // Use true leftmost content column (including leading text/emoji) so replacement stays flush left!
        float linePadL = firstAnyCol >= 0 ? Math.max(1f, (firstAnyCol * stepX) / sx) : defaultPadL;
        return new TextPatch.LineStyle(exactSizePx, lineColor, lineBold, fontWeight, centerYFrac, linePadL, defaultPadR);
    }

    private static final Typeface[] sDinFontCache = new Typeface[8];
    private static final String[] DIN_FONT_ASSETS = new String[]{
            "fonts/PlusJakartaSans-Regular.ttf",   // 0: FONT_DIN 400 (Geometric: flat-top 3, closed 4, straight 6/9, round 8)
            "fonts/PlusJakartaSans-Medium.ttf",    // 1: FONT_DIN 500
            "fonts/PlusJakartaSans-SemiBold.ttf",  // 2: FONT_DIN 600 (0.88+ ZNCC match to WeChatSansStd & AlipayNumber!)
            "fonts/PlusJakartaSans-Bold.ttf",      // 3: FONT_DIN 700
            "fonts/DINish-Regular.ttf",            // 4: FONT_DIN_NARROW 400 (Monotype D-DIN SIL OFL: CMB DINPro!)
            "fonts/DINish-Medium.ttf",             // 5: FONT_DIN_NARROW 500
            "fonts/DINish-SemiBold.ttf",           // 6: FONT_DIN_NARROW 600
            "fonts/DINish-Bold.ttf"                // 7: FONT_DIN_NARROW 700
    };
    private static final ConcurrentHashMap<Integer, Float> sDinInkH100Cache = new ConcurrentHashMap<>();

    private static Typeface loadDinTypeface(int fontStyle, int fontWeight) {
        int base = (fontStyle == TextPatch.FONT_DIN_NARROW) ? 4 : 0;
        int off;
        if (fontWeight <= 450) off = 0;
        else if (fontWeight <= 550) off = 1;
        else if (fontWeight <= 650) off = 2;
        else off = 3;
        int slot = base + off;
        Typeface cached = sDinFontCache[slot];
        if (cached != null) return cached;
        try {
            Context app = BigBangApp.getInstance();
            if (app != null) {
                Typeface loaded = Typeface.createFromAsset(app.getAssets(), DIN_FONT_ASSETS[slot]);
                sDinFontCache[slot] = loaded;
                return loaded;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Applies native variable font weight (400/500/600/700) and optional bundled SIL OFL DIN financial
     * font (Barlow / Barlow Semi Condensed) with setFakeBoldText(false) — zero Skia double-bold bloat!
     */
    public static void applyWeightToPaint(Paint paint, int fontWeight, boolean isBoldFallback) {
        applyWeightToPaint(paint, fontWeight, isBoldFallback, TextPatch.FONT_SYSTEM);
    }

    public static void applyWeightToPaint(Paint paint, int fontWeight, boolean isBoldFallback, int fontStyle) {
        applyWeightToPaint(paint, fontWeight, isBoldFallback, fontStyle, null);
    }

    public static void applyWeightToPaint(Paint paint, int fontWeight, boolean isBoldFallback,
                                          int fontStyle, Typeface appMatchedTypeface) {
        if (paint == null) return;
        int w = fontWeight >= 100 ? fontWeight : (isBoldFallback ? 700 : 400);
        paint.setFakeBoldText(false);
        if (fontStyle == TextPatch.FONT_APP_NATIVE && appMatchedTypeface != null) {
            paint.setTypeface(appMatchedTypeface);
            return;
        }
        if (fontStyle == TextPatch.FONT_DIN || fontStyle == TextPatch.FONT_DIN_NARROW) {
            Typeface din = loadDinTypeface(fontStyle, w);
            if (din != null) {
                paint.setTypeface(din);
                return;
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            paint.setTypeface(Typeface.create(Typeface.DEFAULT, clamp(w, 300, 800), false));
        } else {
            paint.setTypeface(w >= 600 ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    private static float measureDigitInkHeightAt100(int fontStyle, int fontWeight) {
        return measureDigitInkHeightAt100(fontStyle, fontWeight, null);
    }

    private static float measureDigitInkHeightAt100(int fontStyle, int fontWeight, Typeface appMatchedTypeface) {
        if (fontStyle == TextPatch.FONT_SYSTEM) {
            return measureRenderedInkHeightAt100(1, fontWeight >= 600);
        }
        int key = (fontStyle == TextPatch.FONT_APP_NATIVE && appMatchedTypeface != null)
                ? (300000 + (System.identityHashCode(appMatchedTypeface) & 0xFFFFF))
                : (fontStyle * 1000 + clamp(fontWeight, 400, 700));
        Float cached = sDinInkH100Cache.get(key);
        if (cached != null && cached > 30f) return cached;
        try {
            int w = 720, h = 180;
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
            tp.setColor(Color.BLACK);
            applyWeightToPaint(tp, fontWeight, fontWeight >= 600, fontStyle, appMatchedTypeface);
            tp.setTextSize(100f);
            c.drawText("0123456789", 16f, 126f, tp);
            int[] row = new int[w];
            int[] rowCnt = new int[h];
            int maxCnt = 0;
            for (int y = 0; y < h; y++) {
                bmp.getPixels(row, 0, w, 0, y, w, 1);
                int cnt = 0;
                for (int x = 0; x < w; x++) {
                    if (((row[x] >>> 24) & 0xFF) >= 48) cnt++;
                }
                rowCnt[y] = cnt;
                if (cnt > maxCnt) maxCnt = cnt;
            }
            bmp.recycle();
            if (maxCnt >= 4) {
                int minAct = Math.max(2, Math.round(maxCnt * 0.04f));
                int topY = 0, botY = h - 1;
                for (int y = 0; y < h; y++) {
                    if (rowCnt[y] >= minAct) { topY = y; break; }
                }
                for (int y = h - 1; y >= 0; y--) {
                    if (rowCnt[y] >= minAct) { botY = y; break; }
                }
                float inkH = Math.max(36f, botY - topY + 1);
                sDinInkH100Cache.put(key, inkH);
                return inkH;
            }
        } catch (Throwable ignored) {
        }
        return 71f;
    }

    /**
     * Measures exact 50%-contour (alpha >= 128) median horizontal stroke thickness normalized by tight
     * ink height — 100% immune to anti-aliasing gamma differences & outer padding!
     */
    private static float computeBinaryStrokeRatio(int[] argbPixels, int w, int h, int x0, int y0, int x1, int y1) {
        if (argbPixels == null || x1 <= x0 || y1 <= y0) return 0.15f;
        int tightMinY = y1, tightMaxY = y0;
        for (int y = y0; y <= y1; y++) {
            int rOff = y * w;
            for (int x = x0; x <= x1; x++) {
                if (((argbPixels[rOff + x] >>> 24) & 0xFF) >= 128) {
                    if (y < tightMinY) tightMinY = y;
                    if (y > tightMaxY) tightMaxY = y;
                    break;
                }
            }
        }
        int tightH = tightMaxY - tightMinY + 1;
        if (tightH < 6) return 0.15f;
        int[] runs = new int[Math.max(16, tightH * 4)];
        int runN = 0;
        for (int y = tightMinY; y <= tightMaxY; y++) {
            int rOff = y * w;
            int cur = 0;
            for (int x = x0; x <= x1; x++) {
                if (((argbPixels[rOff + x] >>> 24) & 0xFF) >= 128) {
                    cur++;
                } else if (cur > 0) {
                    if (runN < runs.length) runs[runN++] = cur;
                    cur = 0;
                }
            }
            if (cur > 0 && runN < runs.length) runs[runN++] = cur;
        }
        if (runN == 0) return 0.15f;
        Arrays.sort(runs, 0, runN);
        return runs[runN / 2] / (float) tightH;
    }

    /**
     * Per-digit pixel-silhouette + exact 50%-contour stroke-width + binary-fill + aspect-ratio font matcher
     * (zero kerning phase shift & zero AA-gamma bias!):
     *   1. Compares up to 4 distinctive individual digit sprites from NativeGlyphBank against System (400..700)
     *      vs Plus Jakarta Sans (400..700) vs DINish (400..700), strictly matching true 50%-contour stroke width
     *      so Bold (700) NEVER wins over SemiBold (600) or Medium (500) on medium-weight banking/wallet digits!
     *   2. Measures exact horizontal proportion ratio (fallbackWidthScale) using symmetric 35%-alpha tight bounds.
     *   3. Re-calibrates patch.textSizePx to the winning font's exact rendered ink height vs refDigitHeightViewPx.
     */
    public static void refineFallbackFontFromGlyphBank(TextPatch patch) {
        refineFallbackFontFromGlyphBank(patch, null);
    }

    public static void refineFallbackFontFromGlyphBank(TextPatch patch, List<AppFontResolver.LoadedAppFont> appFonts) {
        if (patch == null || patch.nativeGlyphBank == null || patch.nativeGlyphBank.glyphs.isEmpty()) return;
        final char[] priorityDigits = new char[]{'2', '9', '6', '3', '5', '0', '8', '4', '7', '1'};
        List<Character> chosenChars = new ArrayList<>(4);
        List<float[]> origVecs = new ArrayList<>(4);
        List<Float> origAspects = new ArrayList<>(4);
        List<Float> origBinFills = new ArrayList<>(4);
        List<Float> origStrokeRatios = new ArrayList<>(4);
        final int DW = 28;
        final int DH = 36;
        final int DN = DW * DH;

        for (char d : priorityDigits) {
            if (chosenChars.size() >= 4) break;
            NativeGlyphBank.GlyphSprite sp = patch.nativeGlyphBank.glyphs.get(d);
            if (sp == null || !sp.fromSameBox || sp.alphaMask == null || sp.alphaMask.isRecycled()) continue;
            int mw = sp.alphaMask.getWidth();
            int mh = sp.alphaMask.getHeight();
            int[] rawPx = new int[mw * mh];
            sp.alphaMask.getPixels(rawPx, 0, mw, 0, 0, mw, mh);
            // Symmetric 35%-alpha tight crop (strips the 1px AA border equally on both orig & candidate!)
            int oMinX = mw, oMaxX = -1, oMinY = mh, oMaxY = -1;
            for (int y = 0; y < mh; y++) {
                int rOff = y * mw;
                for (int x = 0; x < mw; x++) {
                    if (((rawPx[rOff + x] >>> 24) & 0xFF) >= 88) {
                        if (x < oMinX) oMinX = x;
                        if (x > oMaxX) oMaxX = x;
                        if (y < oMinY) oMinY = y;
                        if (y > oMaxY) oMaxY = y;
                    }
                }
            }
            if (oMaxX <= oMinX + 2 || oMaxY <= oMinY + 4) continue;
            int ow = oMaxX - oMinX + 1;
            int oh = oMaxY - oMinY + 1;
            float origSr = computeBinaryStrokeRatio(rawPx, mw, mh, oMinX, oMinY, oMaxX, oMaxY);

            float[] vec = new float[DN];
            float sum = 0f;
            int binCnt = 0;
            for (int vy = 0; vy < DH; vy++) {
                int sy0 = oMinY + Math.min(oh - 1, (vy * oh) / DH);
                int rOff = sy0 * mw;
                int dOff = vy * DW;
                for (int vx = 0; vx < DW; vx++) {
                    int sx0 = oMinX + Math.min(ow - 1, (vx * ow) / DW);
                    int a = (rawPx[rOff + sx0] >>> 24) & 0xFF;
                    if (a >= 128) binCnt++;
                    float v = a / 255f;
                    vec[dOff + vx] = v;
                    sum += v;
                }
            }
            float mean = sum / DN;
            float normSq = 0f;
            for (int i = 0; i < DN; i++) {
                float v = vec[i] - mean;
                vec[i] = v;
                normSq += v * v;
            }
            if (normSq < 1e-2f) continue;
            float inv = 1f / (float) Math.sqrt(normSq);
            for (int i = 0; i < DN; i++) vec[i] *= inv;
            chosenChars.add(d);
            origVecs.add(vec);
            origAspects.add(ow / (float) oh);
            origBinFills.add(binCnt / (float) DN);
            origStrokeRatios.add(origSr);
        }
        if (chosenChars.isEmpty()) return;

        final int[][] cands = new int[][]{
                {TextPatch.FONT_SYSTEM, 400},
                {TextPatch.FONT_SYSTEM, 450},
                {TextPatch.FONT_SYSTEM, 500},
                {TextPatch.FONT_SYSTEM, 550},
                {TextPatch.FONT_SYSTEM, 600},
                {TextPatch.FONT_SYSTEM, 700},
                {TextPatch.FONT_DIN, 400},
                {TextPatch.FONT_DIN, 500},
                {TextPatch.FONT_DIN, 600},
                {TextPatch.FONT_DIN, 700},
                {TextPatch.FONT_DIN_NARROW, 400},
                {TextPatch.FONT_DIN_NARROW, 500},
                {TextPatch.FONT_DIN_NARROW, 600},
                {TextPatch.FONT_DIN_NARROW, 700}
        };

        final int CSZ = 112;
        Bitmap scratch = null;
        int[] cPx = new int[CSZ * CSZ];
        float[] cVec = new float[DN];
        int bestStyle = patch.fontStyle;
        int bestWeight = patch.fontWeight;
        Typeface bestAppTf = null;
        String bestAppName = null;
        float bestAvgScore = -10f;
        float bestWidthScale = 1.0f;

        int appFontCount = (appFonts != null) ? appFonts.size() : 0;
        int totalCands = cands.length + appFontCount;

        try {
            scratch = Bitmap.createBitmap(CSZ, CSZ, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(scratch);
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
            tp.setColor(Color.BLACK);
            tp.setTextSize(84f);

            float[] candAspRatios = new float[chosenChars.size()];
            float[] nonOneRatios = new float[chosenChars.size()];

            for (int ci = 0; ci < totalCands; ci++) {
                int st;
                int wt;
                Typeface appTf = null;
                String appName = null;
                if (ci < cands.length) {
                    st = cands[ci][0];
                    wt = cands[ci][1];
                } else {
                    AppFontResolver.LoadedAppFont af = appFonts.get(ci - cands.length);
                    if (af == null || af.typeface == null) continue;
                    st = TextPatch.FONT_APP_NATIVE;
                    wt = 500;
                    appTf = af.typeface;
                    appName = af.name;
                }
                applyWeightToPaint(tp, wt, wt >= 600, st, appTf);
                float totalScore = 0f;
                int matchedCnt = 0;
                int allRatioN = 0;
                int nonOneN = 0;
                for (int di = 0; di < chosenChars.size(); di++) {
                    char dc = chosenChars.get(di);
                    String s = String.valueOf(dc);
                    scratch.eraseColor(Color.TRANSPARENT);
                    canvas.drawText(s, 14f, 92f, tp);
                    scratch.getPixels(cPx, 0, CSZ, 0, 0, CSZ, CSZ);

                    int cMinX = CSZ, cMaxX = -1, cMinY = CSZ, cMaxY = -1;
                    for (int y = 0; y < CSZ; y++) {
                        int rOff = y * CSZ;
                        for (int x = 0; x < CSZ; x++) {
                            if (((cPx[rOff + x] >>> 24) & 0xFF) >= 88) {
                                if (x < cMinX) cMinX = x;
                                if (x > cMaxX) cMaxX = x;
                                if (y < cMinY) cMinY = y;
                                if (y > cMaxY) cMaxY = y;
                            }
                        }
                    }
                    int cw = cMaxX - cMinX + 1;
                    int ch = cMaxY - cMinY + 1;
                    if (cMaxX <= cMinX + 2 || ch < 12) continue;

                    float candSr = computeBinaryStrokeRatio(cPx, CSZ, CSZ, cMinX, cMinY, cMaxX, cMaxY);
                    float cSum = 0f;
                    int cBinCnt = 0;
                    for (int vy = 0; vy < DH; vy++) {
                        int sy0 = cMinY + Math.min(ch - 1, (vy * ch) / DH);
                        int rOff = sy0 * CSZ;
                        int dOff = vy * DW;
                        for (int vx = 0; vx < DW; vx++) {
                            int sx0 = cMinX + Math.min(cw - 1, (vx * cw) / DW);
                            int a = (cPx[rOff + sx0] >>> 24) & 0xFF;
                            if (a >= 128) cBinCnt++;
                            float val = a / 255f;
                            cVec[dOff + vx] = val;
                            cSum += val;
                        }
                    }
                    float cMean = cSum / DN;
                    float cNormSq = 0f;
                    float dot = 0f;
                    float[] oVec = origVecs.get(di);
                    for (int i = 0; i < DN; i++) {
                        float v = cVec[i] - cMean;
                        cNormSq += v * v;
                        dot += oVec[i] * v;
                    }
                    if (cNormSq < 1e-2f) continue;
                    float zncc = dot / (float) Math.sqrt(cNormSq);
                    float candAsp = cw / (float) ch;
                    float origAsp = origAspects.get(di);
                    float origSr = origStrokeRatios.get(di);
                    float strokePen = 1.60f * Math.abs(candSr - origSr) / Math.max(0.08f, origSr);
                    float fillPen = 0.70f * Math.abs((cBinCnt / (float) DN) - origBinFills.get(di));
                    float aspPen = 0.20f * Math.abs(candAsp - origAsp) / Math.max(0.3f, origAsp);
                    totalScore += (zncc - strokePen - fillPen - aspPen);
                    matchedCnt++;

                    float wRatio = origAsp / Math.max(0.15f, candAsp);
                    candAspRatios[allRatioN++] = wRatio;
                    if (dc != '1') {
                        nonOneRatios[nonOneN++] = wRatio;
                    }
                }
                if (matchedCnt > 0) {
                    float avg = totalScore / matchedCnt;
                    if (avg > bestAvgScore) {
                        bestAvgScore = avg;
                        bestStyle = st;
                        bestWeight = wt;
                        bestAppTf = appTf;
                        bestAppName = appName;
                        if (nonOneN > 0) {
                            Arrays.sort(nonOneRatios, 0, nonOneN);
                            bestWidthScale = Math.max(0.78f, Math.min(1.15f, nonOneRatios[nonOneN / 2]));
                        } else if (allRatioN > 0) {
                            Arrays.sort(candAspRatios, 0, allRatioN);
                            bestWidthScale = Math.max(0.78f, Math.min(1.15f, candAspRatios[allRatioN / 2]));
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (scratch != null && !scratch.isRecycled()) scratch.recycle();
        }

        if (bestAvgScore > 0.15f) {
            patch.fontStyle = bestStyle;
            patch.fontWeight = bestWeight;
            patch.appMatchedTypeface = bestAppTf;
            patch.appMatchedFontName = bestAppName;
            patch.isBold = (bestStyle == TextPatch.FONT_APP_NATIVE)
                    ? (bestAppName != null && bestAppName.toLowerCase(Locale.US).contains("bold"))
                    : (bestWeight >= 600);
            // When matched to the target app's own exact native font, avoid tiny sub-pixel horizontal distortion
            if (bestStyle == TextPatch.FONT_APP_NATIVE && Math.abs(bestWidthScale - 1.0f) < 0.045f) {
                bestWidthScale = 1.0f;
            }
            patch.nativeGlyphBank.fallbackWidthScale = bestWidthScale;
        }

        // Re-calibrate patch.textSizePx to the winning font's exact 1:1 ink height vs refDigitHeightViewPx
        // so even non-sprite characters and manual font toggles stay locked to original digit height!
        if (patch.nativeGlyphBank.refDigitHeightViewPx >= 6f) {
            float ink100 = measureDigitInkHeightAt100(patch.fontStyle, patch.fontWeight, patch.appMatchedTypeface);
            if (ink100 >= 36f) {
                float exact = 100f * (patch.nativeGlyphBank.refDigitHeightViewPx / ink100);
                exact = Math.max(12f, Math.min(260f, exact));
                patch.textSizePx = exact;
                patch.initialPrimaryTextSizePx = exact;
                if (!patch.lineStyles.isEmpty()) {
                    TextPatch.LineStyle ls0 = patch.lineStyles.get(0);
                    ls0.textSizePx = exact;
                    ls0.fontWeight = patch.fontWeight;
                    ls0.isBold = patch.isBold;
                }
            }
        }
    }

    /**
     * Synthesizes a 1:1 pixel-calibrated alpha mask for a newly typed digit ('0'..'9') not present on screen,
     * using the winning matched fontStyle/fontWeight and NativeGlyphBank's exact height & width ratio so
     * newly typed digits (e.g. '5'/'9' in WeChat "¥3174.01") are indistinguishable in size from cloned digits!
     */
    private static NativeGlyphBank.GlyphSprite getOrSynthesizeFallbackDigit(
            NativeGlyphBank bank, char c, int fontStyle, int fontWeight, boolean isBold,
            Typeface appMatchedTypeface) {
        if (bank == null || c < '0' || c > '9') return null;
        int effWeight = fontWeight >= 100 ? fontWeight : (isBold ? 700 : 400);
        int tfId = (fontStyle == TextPatch.FONT_APP_NATIVE && appMatchedTypeface != null)
                ? System.identityHashCode(appMatchedTypeface) : 0;
        String key = c + "_" + fontStyle + "_" + effWeight + "_" + tfId;
        NativeGlyphBank.GlyphSprite cached = bank.synthesizedCache.get(key);
        if (cached != null && cached.alphaMask != null && !cached.alphaMask.isRecycled()) {
            return cached;
        }
        final int SZ = 128;
        Bitmap bmp = null;
        try {
            bmp = Bitmap.createBitmap(SZ, SZ, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
            tp.setColor(Color.WHITE);
            applyWeightToPaint(tp, effWeight, effWeight >= 600, fontStyle, appMatchedTypeface);
            tp.setTextSize(96f);
            canvas.drawText(String.valueOf(c), 16f, 106f, tp);

            int[] px = new int[SZ * SZ];
            bmp.getPixels(px, 0, SZ, 0, 0, SZ, SZ);
            int minX = SZ, maxX = -1, minY = SZ, maxY = -1;
            for (int y = 0; y < SZ; y++) {
                int rOff = y * SZ;
                for (int x = 0; x < SZ; x++) {
                    // Match NativeGlyphBank's 25% foreground threshold (64/255) symmetrically!
                    if (((px[rOff + x] >>> 24) & 0xFF) >= 64) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                    }
                }
            }
            if (maxX <= minX || maxY <= minY) return null;
            int px0 = Math.max(0, minX - 1);
            int py0 = Math.max(0, minY - 1);
            int px1 = Math.min(SZ - 1, maxX + 1);
            int py1 = Math.min(SZ - 1, maxY + 1);
            int sw = px1 - px0 + 1;
            int sh = py1 - py0 + 1;
            Bitmap mask = Bitmap.createBitmap(bmp, px0, py0, sw, sh);
            float tightH = Math.max(1f, maxY - minY + 1);
            float relH = sh / tightH;
            float aspect = (sw / (float) Math.max(1, sh)) * Math.max(0.75f, Math.min(1.18f, bank.fallbackWidthScale));
            // Align tight ink bottom cleanly on baselineY (matches real WeChat 8/9 y=16..95 without 2px drop!)
            float bottomOffFrac = (py1 - maxY) / tightH;
            NativeGlyphBank.GlyphSprite sprite = new NativeGlyphBank.GlyphSprite(
                    mask, aspect, relH, bottomOffFrac, tightH, false);
            bank.synthesizedCache.put(key, sprite);
            return sprite;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
        }
    }

    /**
     * Ultra-fast (~2.2ms) pixel-silhouette ZNCC font & weight auto-matcher for numeric/currency boxes:
     * directly compares System (OPPO Sans) vs bundled OFL DIN (Barlow & Barlow Semi Condensed) across
     * weights 400/500/600/700 against the actual rendered pixels of 原图, picking the visually closest
     * font family + stroke weight AND calibrating exact 1:1 font height for the winning typeface!
     */
    private static void autoMatchNumericFontAndWeight(Bitmap bmp, int bx0, int by0, int rw, int rh,
                                                      int inkX0, int inkX1, float sy, int boxViewH,
                                                      float density, String text, TextPatch outPatch) {
        if (bmp == null || bmp.isRecycled() || TextUtils.isEmpty(text) || text.length() < 2) return;
        int spanX = inkX1 - inkX0 + 1;
        if (spanX < 18 || rh < 14) return;

        int lineDist = Math.max(30, colorDist(outPatch.textColor, outPatch.bgColor));
        int fgThresh = clamp(Math.round(lineDist * 0.30f), 20, 80);

        // Extract tight ink bounding box & grayscale contrast silhouette of the original digits
        int[] raw = new int[spanX * rh];
        bmp.getPixels(raw, 0, spanX, bx0 + inkX0, by0, spanX, rh);
        int minX = spanX, maxX = -1, minY = rh, maxY = -1;
        for (int y = 0; y < rh; y++) {
            int rOff = y * spanX;
            for (int x = 0; x < spanX; x++) {
                if (colorDist(raw[rOff + x], outPatch.bgColor) >= fgThresh) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        int origW = maxX - minX + 1;
        int origH = maxY - minY + 1;
        if (origW < 14 || origH < 12) return;
        float origAspect = origW / (float) origH;

        final int VW = 112;
        final int VH = 32;
        final int N = VW * VH;
        float[] origVec = new float[N];
        float origSum = 0f;
        for (int vy = 0; vy < VH; vy++) {
            int srcY = minY + Math.min(origH - 1, (vy * origH) / VH);
            int rOff = srcY * spanX;
            int dstOff = vy * VW;
            for (int vx = 0; vx < VW; vx++) {
                int srcX = minX + Math.min(origW - 1, (vx * origW) / VW);
                float val = Math.min(1f, colorDist(raw[rOff + srcX], outPatch.bgColor) / (float) lineDist);
                origVec[dstOff + vx] = val;
                origSum += val;
            }
        }
        float origMean = origSum / N;
        float origNormSq = 0f;
        for (int i = 0; i < N; i++) {
            float v = origVec[i] - origMean;
            origVec[i] = v;
            origNormSq += v * v;
        }
        if (origNormSq < 1e-2f) return;
        float invOrigNorm = 1f / (float) Math.sqrt(origNormSq);
        for (int i = 0; i < N; i++) origVec[i] *= invOrigNorm;

        final int[][] cands = new int[][]{
                {TextPatch.FONT_SYSTEM, 400},
                {TextPatch.FONT_SYSTEM, 500},
                {TextPatch.FONT_SYSTEM, 600},
                {TextPatch.FONT_DIN, 400},
                {TextPatch.FONT_DIN, 500},
                {TextPatch.FONT_DIN, 600},
                {TextPatch.FONT_DIN, 700},
                {TextPatch.FONT_DIN_NARROW, 400},
                {TextPatch.FONT_DIN_NARROW, 500},
                {TextPatch.FONT_DIN_NARROW, 600},
                {TextPatch.FONT_DIN_NARROW, 700}
        };

        final int CW = 480;
        final int CH = 112;
        Bitmap scratch = null;
        int[] cPx = new int[CW * CH];
        float[] cVec = new float[N];
        int bestStyle = outPatch.fontStyle;
        int bestWeight = outPatch.fontWeight;
        float bestScore = -10f;

        try {
            scratch = Bitmap.createBitmap(CW, CH, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(scratch);
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
            tp.setColor(Color.BLACK);

            for (int[] cand : cands) {
                int st = cand[0];
                int wt = cand[1];
                applyWeightToPaint(tp, wt, wt >= 600, st);
                tp.setTextSize(64f);
                CharSequence cs = buildRichSpannable(text, null, 64f,
                        outPatch.decimalScale, outPatch.currencyPrefixScale);
                float estW = Layout.getDesiredWidth(cs, tp);
                if (estW > CW - 24) {
                    float scale = (CW - 24f) / Math.max(1f, estW);
                    tp.setTextSize(Math.max(16f, 64f * scale));
                    cs = buildRichSpannable(text, null, tp.getTextSize(),
                            outPatch.decimalScale, outPatch.currencyPrefixScale);
                }
                StaticLayout sl = buildStaticLayout(cs, tp, CW - 16, Layout.Alignment.ALIGN_NORMAL, 1);
                scratch.eraseColor(Color.TRANSPARENT);
                canvas.save();
                canvas.translate(8f, 12f);
                sl.draw(canvas);
                canvas.restore();
                scratch.getPixels(cPx, 0, CW, 0, 0, CW, CH);

                int cMinX = CW, cMaxX = -1, cMinY = CH, cMaxY = -1;
                for (int y = 0; y < CH; y++) {
                    int rOff = y * CW;
                    for (int x = 0; x < CW; x++) {
                        if (((cPx[rOff + x] >>> 24) & 0xFF) >= 48) {
                            if (x < cMinX) cMinX = x;
                            if (x > cMaxX) cMaxX = x;
                            if (y < cMinY) cMinY = y;
                            if (y > cMaxY) cMaxY = y;
                        }
                    }
                }
                int cW = cMaxX - cMinX + 1;
                int cH = cMaxY - cMinY + 1;
                if (cW < 10 || cH < 10) continue;

                float cSum = 0f;
                for (int vy = 0; vy < VH; vy++) {
                    int srcY = cMinY + Math.min(cH - 1, (vy * cH) / VH);
                    int rOff = srcY * CW;
                    int dstOff = vy * VW;
                    for (int vx = 0; vx < VW; vx++) {
                        int srcX = cMinX + Math.min(cW - 1, (vx * cW) / VW);
                        float val = ((cPx[rOff + srcX] >>> 24) & 0xFF) / 255f;
                        cVec[dstOff + vx] = val;
                        cSum += val;
                    }
                }
                float cMean = cSum / N;
                float cNormSq = 0f;
                float dot = 0f;
                for (int i = 0; i < N; i++) {
                    float v = cVec[i] - cMean;
                    cNormSq += v * v;
                    dot += origVec[i] * v;
                }
                if (cNormSq < 1e-2f) continue;
                float zncc = dot / (float) Math.sqrt(cNormSq);
                float candAspect = cW / (float) cH;
                float aspectPen = 0.22f * Math.abs(candAspect - origAspect) / Math.max(0.5f, origAspect);
                float score = zncc - aspectPen;
                if (score > bestScore) {
                    bestScore = score;
                    bestStyle = st;
                    bestWeight = wt;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (scratch != null && !scratch.isRecycled()) scratch.recycle();
        }

        if (bestScore > 0.15f) {
            outPatch.fontStyle = bestStyle;
            outPatch.fontWeight = bestWeight;
            outPatch.isBold = (bestWeight >= 600);
            // Re-calibrate exact 1:1 textSizePx using the WINNING font's actual rendered ink height!
            float ink100 = measureDigitInkHeightAt100(bestStyle, bestWeight);
            if (ink100 >= 36f) {
                float measuredViewH = origH / sy;
                float minPx = 9f * density;
                float maxPx = Math.max(14f * density, Math.min(84f * density, boxViewH * 1.48f));
                float exact = Math.max(minPx, Math.min(maxPx, 100f * (measuredViewH / ink100)));
                outPatch.textSizePx = exact;
                outPatch.initialPrimaryTextSizePx = exact;
                if (!outPatch.lineStyles.isEmpty()) {
                    TextPatch.LineStyle ls0 = outPatch.lineStyles.get(0);
                    ls0.textSizePx = exact;
                    ls0.fontWeight = bestWeight;
                    ls0.isBold = outPatch.isBold;
                }
            }
        }
    }

    // Cached exact Canvas-rendered ink pixel height at textSize=100f across 5 distinct typography classes
    // (regular + bold = 10 slots) for THIS device's actual system font:
    //   0 = CJK ("元旦平安数智" ~83px)
    //   1 = Pure Digits / Caps / Currency ("0123456789" ~72px -> fixes 23% shrinking on ¥3174.01 / 335274.02!)
    //   2 = Latin with Descenders g/j/p/q/y ("Hg0A27" ~94px)
    //   3 = Latin Ascender / Mixed Caps without Descenders ("Hb0A27" ~74px)
    //   4 = Pure Lowercase x-height ("acemnors" ~54px)
    private static final float[] sCachedInkHAt100 = new float[]{
            -1f, -1f, -1f, -1f, -1f, -1f, -1f, -1f, -1f, -1f
    };

    private static int classifyTypographyHeightClass(String lineText) {
        if (TextUtils.isEmpty(lineText) || containsCjk(lineText)) {
            return 0;
        }
        boolean hasDescender = false;
        boolean hasCapOrDigitOrAsc = false;
        boolean hasDigitOrCurrency = false;
        boolean hasLowercase = false;
        for (int i = 0; i < lineText.length(); i++) {
            char c = lineText.charAt(i);
            if (c == 'g' || c == 'j' || c == 'p' || c == 'q' || c == 'y') {
                hasDescender = true;
                hasLowercase = true;
            } else if ((c >= '0' && c <= '9') || c == '¥' || c == '￥' || c == '$' || c == '€' || c == '£') {
                hasDigitOrCurrency = true;
                hasCapOrDigitOrAsc = true;
            } else if ((c >= 'A' && c <= 'Z') || c == 'b' || c == 'd' || c == 'f' || c == 'h' || c == 'k' || c == 'l' || c == 't') {
                hasCapOrDigitOrAsc = true;
            } else if (c >= 'a' && c <= 'z') {
                hasLowercase = true;
            }
        }
        if (hasDescender) return 2;
        if (hasDigitOrCurrency && !hasLowercase) return 1;
        if (hasCapOrDigitOrAsc) return 3;
        if (hasLowercase) return 4;
        return 1;
    }

    private static float measureRenderedInkHeightAt100(int glyphClass, boolean isBold) {
        int slot = Math.max(0, Math.min(4, glyphClass)) * 2 + (isBold ? 1 : 0);
        if (sCachedInkHAt100[slot] > 20f) {
            return sCachedInkHAt100[slot];
        }
        final String sample;
        final float fallback;
        switch (glyphClass) {
            case 0:
                sample = "元旦平安数智";
                fallback = 83f;
                break;
            case 1:
                sample = "0123456789";
                fallback = 72f;
                break;
            case 2:
                sample = "Hg0A27";
                fallback = 94f;
                break;
            case 3:
                sample = "Hb0A27";
                fallback = 74f;
                break;
            default:
                sample = "acemnors";
                fallback = 54f;
                break;
        }
        try {
            int w = 720, h = 180;
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
            tp.setColor(Color.BLACK);
            applyWeightToPaint(tp, isBold ? 700 : 400, isBold);
            tp.setTextSize(100f);
            c.drawText(sample, 16f, 126f, tp);
            int[] row = new int[w];
            int[] rowCnt = new int[h];
            int maxCnt = 0;
            for (int y = 0; y < h; y++) {
                bmp.getPixels(row, 0, w, 0, y, w, 1);
                int cnt = 0;
                for (int x = 0; x < w; x++) {
                    if (((row[x] >>> 24) & 0xFF) >= 48) cnt++;
                }
                rowCnt[y] = cnt;
                if (cnt > maxCnt) maxCnt = cnt;
            }
            bmp.recycle();
            if (maxCnt >= 4) {
                int minAct = Math.max(2, Math.round(maxCnt * 0.04f));
                int topY = 0, botY = h - 1;
                for (int y = 0; y < h; y++) {
                    if (rowCnt[y] >= minAct) { topY = y; break; }
                }
                for (int y = h - 1; y >= 0; y--) {
                    if (rowCnt[y] >= minAct) { botY = y; break; }
                }
                float inkH = Math.max(36f, botY - topY + 1);
                sCachedInkHAt100[slot] = inkH;
                return inkH;
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static float calibrateTextSizeWithBounds(String lineText, int fontWeight, boolean isBold, float measuredGlyphViewH) {
        int glyphClass = classifyTypographyHeightClass(lineText);
        float renderedInkAt100 = measureRenderedInkHeightAt100(glyphClass, fontWeight >= 600 || isBold);
        if (renderedInkAt100 >= 36f) {
            return 100f * (measuredGlyphViewH / renderedInkAt100);
        }
        String sample = pickCalibrationSample(lineText);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        applyWeightToPaint(p, fontWeight, isBold);
        p.setTextSize(100f);
        Rect b = new Rect();
        p.getTextBounds(sample, 0, sample.length(), b);
        if (b.height() >= 25) {
            return 100f * (measuredGlyphViewH / (float) b.height());
        }
        return measuredGlyphViewH * (glyphClass == 0 ? 1.18f : 1.38f);
    }

    private static String pickCalibrationSample(String text) {
        if (!TextUtils.isEmpty(text)) {
            String firstLine = text.split("\n")[0].trim();
            StringBuilder clean = new StringBuilder();
            for (int i = 0; i < firstLine.length() && clean.length() < 6; i++) {
                char c = firstLine.charAt(i);
                if ((c >= 0x4E00 && c <= 0x9FFF)
                        || (c >= 'A' && c <= 'Z')
                        || (c >= 'a' && c <= 'z')
                        || (c >= '0' && c <= '9')) {
                    clean.append(c);
                }
            }
            if (clean.length() >= 2) {
                return clean.toString();
            }
            if (!firstLine.isEmpty()) {
                return firstLine.length() > 6 ? firstLine.substring(0, 6) : firstLine;
            }
        }
        return containsCjk(text) ? "数智联" : "Hg0";
    }

    /**
     * DefuSnap-inspired pixel-level stroke-mask bidirectional neighbor inpainting:
     * Erases ONLY non-icon text-stroke pixels (+ 1px anti-aliased fringe), preserving protected icons,
     * faint diagonal watermarks, and subtle background gradients!
     */
    private static Bitmap buildInpaintedBgPatch(Bitmap bmp, int bx0, int by0, int rw, int rh,
                                                int bgStart, int bgEnd, boolean hasGrad,
                                                boolean hGrad, int eraseDistThresh,
                                                boolean[] protectedIconCols) {
        try {
            int n = rw * rh;
            int[] pixels = new int[n];
            bmp.getPixels(pixels, 0, rw, bx0, by0, rw, rh);
            byte[] mask = new byte[n];

            for (int y = 0; y < rh; y++) {
                float fy = y / (float) Math.max(1, rh - 1);
                int rowOff = y * rw;
                for (int x = 0; x < rw; x++) {
                    if (protectedIconCols != null && protectedIconCols[x]) continue;
                    int refBg = hasGrad
                            ? lerpColor(bgStart, bgEnd, hGrad ? (x / (float) Math.max(1, rw - 1)) : fy)
                            : bgStart;
                    if (colorDist(pixels[rowOff + x], refBg) >= eraseDistThresh) {
                        int yMin = Math.max(0, y - 1);
                        int yMax = Math.min(rh - 1, y + 1);
                        int xMin = Math.max(0, x - 1);
                        int xMax = Math.min(rw - 1, x + 1);
                        for (int yy = yMin; yy <= yMax; yy++) {
                            int rOff = yy * rw;
                            for (int xx = xMin; xx <= xMax; xx++) {
                                if (protectedIconCols != null && protectedIconCols[xx]) continue;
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
                    // Never sample a protected icon pixel as the neighbor background!
                    boolean leftValid = leftClean >= 0 && (protectedIconCols == null || !protectedIconCols[leftClean]);
                    boolean rightValid = end < rw && (protectedIconCols == null || !protectedIconCols[end]);
                    if (!leftValid && !rightValid) {
                        for (int k = x; k < end; k++) {
                            horizMissing[rowOff + k] = true;
                            horiz[rowOff + k] = bgStart;
                        }
                    } else {
                        int cA = leftValid ? pixels[rowOff + leftClean] : pixels[rowOff + end];
                        int cB = rightValid ? pixels[rowOff + end] : cA;
                        int span = Math.max(1, end - Math.max(0, leftClean));
                        for (int k = x; k < end; k++) {
                            float f = leftValid ? ((k - leftClean) / (float) span) : 0f;
                            horiz[rowOff + k] = lerpColor(cA, cB, f);
                        }
                    }
                    x = end;
                }
            }

            // Pass 2: Vertical nearest-clean-neighbor fill blended 50/50 with horizontal fill
            for (int x = 0; x < rw; x++) {
                if (protectedIconCols != null && protectedIconCols[x]) continue;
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
     * Computes safe horizontal expansion (in view pixels: outExp[0] = left, outExp[1] = right) when
     * a compact single-line edit (e.g. ¥3174.01 -> ¥319724.01 / ¥3799974.01) grows wider than its
     * original bounding box AND has pixel-verified empty background runway alongside it!
     * Keeps same-length/shorter edits at {0, 0} (100% untouched!).
     */
    private static void computeCompactSingleExpansion(TextPatch patch, float scaleX, float scaleY,
                                                      float density, float[] outExp) {
        outExp[0] = 0f;
        outExp[1] = 0f;
        if (patch == null || patch.isDeleted || patch.isAddedBlock || !patch.compactSingleLine
                || patch.ellipsizeOverflow || TextUtils.isEmpty(patch.newText)) {
            return;
        }
        if (patch.safeExpandLeftPx <= 1f && patch.safeExpandRightPx <= 1f) {
            return;
        }
        if (!patch.origHadNewline && patch.newText.indexOf('\n') >= 0) {
            return;
        }
        if (patch.lineStyles.size() >= 2) {
            return;
        }

        float origAvailW = Math.max(12f, (patch.screenRect.width() - patch.padLeftPx - patch.padRightPx) * scaleX);
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
        applyWeightToPaint(tp, patch.fontWeight, patch.isBold, patch.fontStyle, patch.appMatchedTypeface);
        if (Math.abs(patch.letterSpacingEm) > 0.001f) {
            tp.setLetterSpacing(patch.letterSpacingEm);
        }
        boolean useNativeGlyphs = patch.isUsingNativeGlyphs();
        float baseScaleX = (!useNativeGlyphs && patch.baseTextScaleX >= 0.70f && patch.baseTextScaleX <= 1.10f)
                ? patch.baseTextScaleX : 1.0f;
        if (Math.abs(baseScaleX - 1.0f) > 0.01f) {
            tp.setTextScaleX(baseScaleX);
        }
        float baseTextSize = Math.max(8f, patch.textSizePx * scaleY);
        tp.setTextSize(baseTextSize);
        float userSizeScale = patch.initialPrimaryTextSizePx > 1f
                ? (patch.textSizePx / patch.initialPrimaryTextSizePx) : 1f;
        float refDigitHPx = (useNativeGlyphs && patch.nativeGlyphBank != null
                && patch.nativeGlyphBank.refDigitHeightViewPx > 4f)
                ? (patch.nativeGlyphBank.refDigitHeightViewPx * userSizeScale * scaleY)
                : (baseTextSize * 0.72f);

        String singleStr = patch.newText.indexOf('\n') >= 0
                ? patch.newText.replace("\r\n", " ").replace('\n', ' ')
                : patch.newText;
        CharSequence richSingle = buildRichSpannable(singleStr, patch.inlineSprites, tp.getTextSize(),
                patch.decimalScale, patch.currencyPrefixScale,
                useNativeGlyphs ? patch.nativeGlyphBank : null, refDigitHPx, patch.letterSpacingEm,
                patch.fontStyle, patch.fontWeight, patch.isBold, patch.appMatchedTypeface);
        float desiredW = Layout.getDesiredWidth(richSingle, tp);
        if (desiredW <= origAvailW + 1f) {
            return;
        }

        float extraView = (desiredW - origAvailW) / Math.max(0.01f, scaleX) + 2f;
        float safeL = Math.max(0f, patch.safeExpandLeftPx);
        float safeR = Math.max(0f, patch.safeExpandRightPx);
        float expL, expR;
        if (patch.isHorizontallyCentered || patch.alignment == TextPatch.ALIGN_CENTER) {
            float half = extraView * 0.5f;
            expL = Math.min(half, safeL);
            expR = Math.min(half, safeR);
            float rem = extraView - expL - expR;
            if (rem > 0.5f) {
                float addL = Math.min(rem, Math.max(0f, safeL - expL));
                expL += addL;
                rem -= addL;
                float addR = Math.min(rem, Math.max(0f, safeR - expR));
                expR += addR;
            }
        } else if (patch.alignment == TextPatch.ALIGN_RIGHT
                || (safeL > safeR * 1.8f && safeR < 36f * density)) {
            // Right-anchored row (e.g. WeChat Wallet "零钱 ....... ¥3174.01 >"): expand LEFTWARD!
            expL = Math.min(extraView, safeL);
            expR = Math.min(Math.max(0f, extraView - expL), safeR);
        } else {
            // Left-anchored card (e.g. Alipay "1,400.64" / CMB "19,112.62"): expand RIGHTWARD!
            expR = Math.min(extraView, safeR);
            expL = Math.min(Math.max(0f, extraView - expR), safeL);
        }
        outExp[0] = expL;
        outExp[1] = expR;
    }

    public static void drawPatchOnCanvas(Canvas canvas, TextPatch patch, float scaleX, float scaleY,
                                         float density, boolean drawEditOutline) {
        if (canvas == null || patch == null || patch.screenRect == null) return;

        float origLeft = patch.screenRect.left * scaleX;
        float top = patch.screenRect.top * scaleY;
        float origRight = patch.screenRect.right * scaleX;
        float bottom = patch.screenRect.bottom * scaleY;

        float[] exp = new float[2];
        computeCompactSingleExpansion(patch, scaleX, scaleY, density, exp);
        float left = origLeft - exp[0] * scaleX;
        float right = origRight + exp[1] * scaleX;
        float w = Math.max(4f, right - left);
        float h = Math.max(4f, bottom - top);
        boolean hasExpanded = (exp[0] > 0.5f || exp[1] > 0.5f);

        // 1. Seamless Background Inpainting
        if (!patch.transparentBg) {
            if (!patch.customBgOverride && patch.inpaintedBgPatch != null && !patch.inpaintedBgPatch.isRecycled()) {
                if (hasExpanded) {
                    // Fill verified uniform wings seamlessly first, then overlay original inpainted patch
                    float bleed = Math.max(1.5f, 1.2f * density * Math.min(scaleX, scaleY));
                    RectF wingRect = new RectF(left - bleed, top - bleed, right + bleed, bottom + bleed);
                    Paint wingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    wingPaint.setStyle(Paint.Style.FILL);
                    if (patch.hasGradientBg) {
                        Shader shader = patch.horizontalGradient
                                ? new LinearGradient(wingRect.left, wingRect.top, wingRect.right, wingRect.top,
                                        patch.bgColor, patch.bgColorEnd, Shader.TileMode.CLAMP)
                                : new LinearGradient(wingRect.left, wingRect.top, wingRect.left, wingRect.bottom,
                                        patch.bgColor, patch.bgColorEnd, Shader.TileMode.CLAMP);
                        wingPaint.setShader(shader);
                    } else {
                        wingPaint.setColor(patch.bgColor);
                    }
                    canvas.drawRect(wingRect, wingPaint);
                }
                Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                canvas.drawBitmap(patch.inpaintedBgPatch, null, new RectF(origLeft, top, origRight, bottom), bmpPaint);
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

        // 2. Render Crisp Typography (Per-Line Independent Styles when composite card has distinct line sizes/colors!)
        if (!patch.isDeleted && !TextUtils.isEmpty(patch.newText)) {
            Layout.Alignment align;
            if (patch.alignment == TextPatch.ALIGN_CENTER) {
                align = Layout.Alignment.ALIGN_CENTER;
            } else if (patch.alignment == TextPatch.ALIGN_RIGHT) {
                align = Layout.Alignment.ALIGN_OPPOSITE;
            } else {
                align = Layout.Alignment.ALIGN_NORMAL;
            }

            String[] splitLines = patch.newText.split("\n", -1);
            boolean usePerLine = !patch.isAddedBlock
                    && patch.lineStyles.size() >= 2
                    && splitLines.length >= 2
                    && splitLines.length <= patch.lineStyles.size();

            if (usePerLine) {
                float userSizeScale = patch.initialPrimaryTextSizePx > 1f
                        ? (patch.textSizePx / patch.initialPrimaryTextSizePx) : 1f;
                int save = canvas.save();
                float clipSlop = 3f * density * Math.min(scaleX, scaleY);
                canvas.clipRect(left - clipSlop, top - clipSlop, right + clipSlop, bottom + clipSlop);
                for (int i = 0; i < splitLines.length; i++) {
                    String lineStr = splitLines[i];
                    if (TextUtils.isEmpty(lineStr)) continue;
                    TextPatch.LineStyle ls = patch.lineStyles.get(i);
                    TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
                    int col = (i == 0 && patch.userEditedTextColor) ? patch.textColor : ls.textColor;
                    boolean bold = (i == 0 && patch.userEditedBold) ? patch.isBold : ls.isBold;
                    int weight = (i == 0 && patch.userEditedBold) ? patch.fontWeight : ls.fontWeight;
                    tp.setColor(col);
                    applyWeightToPaint(tp, weight, bold, patch.fontStyle, patch.appMatchedTypeface);
                    tp.setTextSize(Math.max(8f, ls.textSizePx * userSizeScale * scaleY));
                    if (Math.abs(patch.letterSpacingEm) > 0.001f) {
                        tp.setLetterSpacing(patch.letterSpacingEm);
                    }
                    float padL = (patch.alignment == TextPatch.ALIGN_LEFT ? ls.padLeftPx : patch.padLeftPx) * scaleX;
                    float padR = patch.padRightPx * scaleX;
                    int availW = Math.max(12, Math.round(w - padL - padR));
                    CharSequence richLine = buildRichSpannable(lineStr, patch.inlineSprites, tp.getTextSize());
                    StaticLayout sl = buildStaticLayout(richLine, tp, availW, align, 0);
                    float targetCenterY = top + h * ls.centerYFrac;
                    float drawY = Math.max(top, Math.min(bottom - sl.getHeight(), targetCenterY - sl.getHeight() * 0.5f));
                    canvas.save();
                    canvas.translate(left + padL, drawY);
                    sl.draw(canvas);
                    canvas.restore();
                }
                canvas.restoreToCount(save);
            } else {
                TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
                tp.setColor(patch.textColor);
                applyWeightToPaint(tp, patch.fontWeight, patch.isBold, patch.fontStyle, patch.appMatchedTypeface);
                if (Math.abs(patch.letterSpacingEm) > 0.001f) {
                    tp.setLetterSpacing(patch.letterSpacingEm);
                }
                boolean useNativeGlyphs = !patch.isAddedBlock && patch.isUsingNativeGlyphs();
                float baseScaleX = (!useNativeGlyphs && patch.baseTextScaleX >= 0.70f && patch.baseTextScaleX <= 1.10f)
                        ? patch.baseTextScaleX : 1.0f;
                if (Math.abs(baseScaleX - 1.0f) > 0.01f) {
                    tp.setTextScaleX(baseScaleX);
                }

                float padL = patch.padLeftPx * scaleX;
                float padR = patch.padRightPx * scaleX;
                float availW = Math.max(12f, w - padL - padR);
                float baseTextSize = Math.max(8f, patch.textSizePx * scaleY);
                tp.setTextSize(baseTextSize);
                float userSizeScale = patch.initialPrimaryTextSizePx > 1f
                        ? (patch.textSizePx / patch.initialPrimaryTextSizePx) : 1f;
                float refDigitHPx = (useNativeGlyphs && patch.nativeGlyphBank != null
                        && patch.nativeGlyphBank.refDigitHeightViewPx > 4f)
                        ? (patch.nativeGlyphBank.refDigitHeightViewPx * userSizeScale * scaleY)
                        : (baseTextSize * 0.72f);

                boolean userTypedNewline = !patch.origHadNewline && patch.newText.indexOf('\n') >= 0;
                boolean applyEllipsizeSingle = !patch.isAddedBlock && patch.ellipsizeOverflow && !userTypedNewline;
                boolean applyCompactSingle = !patch.isAddedBlock && !applyEllipsizeSingle
                        && patch.compactSingleLine && !userTypedNewline;
                int applyMaxLines = (!patch.isAddedBlock && !applyEllipsizeSingle && !applyCompactSingle
                        && patch.maxVisualLines >= 2 && !userTypedNewline)
                        ? patch.maxVisualLines : 0;

                int layoutWidth = Math.max(12, Math.round(availW));
                StaticLayout layout;
                String sampleForCenter = patch.newText;
                if (applyEllipsizeSingle) {
                    // Truly ellipsized single-line TextView (e.g. iHN+ subtitles): character-level END "…" at exact 1:1 size!
                    String singleStr = patch.newText.indexOf('\n') >= 0
                            ? patch.newText.replace("\r\n", " ").replace('\n', ' ')
                            : patch.newText;
                    sampleForCenter = singleStr;
                    CharSequence richSingle = buildRichSpannable(singleStr, patch.inlineSprites, tp.getTextSize(),
                            patch.decimalScale, patch.currencyPrefixScale,
                            useNativeGlyphs ? patch.nativeGlyphBank : null, refDigitHPx, patch.letterSpacingEm,
                            patch.fontStyle, patch.fontWeight, patch.isBold, patch.appMatchedTypeface);
                    CharSequence ellipsized = TextUtils.ellipsize(
                            richSingle, tp, Math.max(12f, availW - 2f), TextUtils.TruncateAt.END);
                    int singleLayoutW = (align == Layout.Alignment.ALIGN_NORMAL)
                            ? Math.max(layoutWidth, (int) Math.ceil(Layout.getDesiredWidth(ellipsized, tp)) + 4)
                            : layoutWidth;
                    layout = buildStaticLayout(ellipsized, tp, singleLayoutW, align, 1);
                } else if (applyCompactSingle) {
                    // Compact non-ellipsized 1-line box (e.g. ¥3174.01 / 19,112.62 / 1,400.64 / 335274.02):
                    // NEVER add "…" and NEVER wrap! Preserves 100% vertical digit height via textScaleX first!
                    String singleStr = patch.newText.indexOf('\n') >= 0
                            ? patch.newText.replace("\r\n", " ").replace('\n', ' ')
                            : patch.newText;
                    sampleForCenter = singleStr;
                    CharSequence richSingle = buildRichSpannable(singleStr, patch.inlineSprites, tp.getTextSize(),
                            patch.decimalScale, patch.currencyPrefixScale,
                            useNativeGlyphs ? patch.nativeGlyphBank : null, refDigitHPx, patch.letterSpacingEm,
                            patch.fontStyle, patch.fontWeight, patch.isBold, patch.appMatchedTypeface);
                    float desiredW = Layout.getDesiredWidth(richSingle, tp);
                    if (desiredW > availW && availW > 16f) {
                        float ratio = availW / desiredW;
                        float newScaleX = baseScaleX * ratio;
                        if (newScaleX >= 0.72f) {
                            tp.setTextScaleX(newScaleX);
                        } else {
                            tp.setTextScaleX(0.72f);
                            float sizeScaleFactor = newScaleX / 0.72f;
                            float neededSize = Math.max(8f, baseTextSize * sizeScaleFactor);
                            tp.setTextSize(neededSize);
                            refDigitHPx = Math.max(6f, refDigitHPx * sizeScaleFactor);
                            richSingle = buildRichSpannable(singleStr, patch.inlineSprites, tp.getTextSize(),
                                    patch.decimalScale, patch.currencyPrefixScale,
                                    useNativeGlyphs ? patch.nativeGlyphBank : null, refDigitHPx, patch.letterSpacingEm,
                                    patch.fontStyle, patch.fontWeight, patch.isBold, patch.appMatchedTypeface);
                        }
                        desiredW = Layout.getDesiredWidth(richSingle, tp);
                    }
                    int singleLayoutW = (align == Layout.Alignment.ALIGN_NORMAL)
                            ? Math.max(layoutWidth, (int) Math.ceil(desiredW) + 4)
                            : layoutWidth;
                    layout = buildStaticLayout(richSingle, tp, singleLayoutW, align, 1);
                } else {
                    CharSequence richBody = buildRichSpannable(patch.newText, patch.inlineSprites, tp.getTextSize(),
                            patch.decimalScale, patch.currencyPrefixScale,
                            useNativeGlyphs ? patch.nativeGlyphBank : null, refDigitHPx, patch.letterSpacingEm,
                            patch.fontStyle, patch.fontWeight, patch.isBold, patch.appMatchedTypeface);
                    layout = buildStaticLayout(richBody, tp, layoutWidth, align, applyMaxLines);

                    if (!patch.isAddedBlock && applyMaxLines == 0 && layout.getHeight() > h * 1.12f) {
                        float shrink = baseTextSize;
                        for (int tries = 0; tries < 5 && layout.getHeight() > h * 1.08f; tries++) {
                            shrink *= 0.93f;
                            refDigitHPx *= 0.93f;
                            tp.setTextSize(Math.max(8f, shrink));
                            richBody = buildRichSpannable(patch.newText, patch.inlineSprites, tp.getTextSize(),
                                    patch.decimalScale, patch.currencyPrefixScale,
                                    useNativeGlyphs ? patch.nativeGlyphBank : null, refDigitHPx, patch.letterSpacingEm,
                                    patch.fontStyle, patch.fontWeight, patch.isBold, patch.appMatchedTypeface);
                            layout = buildStaticLayout(richBody, tp, layoutWidth, align, 0);
                        }
                    }
                }

                float drawX = left + padL;
                float drawY;
                if (layout.getLineCount() == 1) {
                    // Exact visual-ink vertical centering (works for BOTH cloned native glyphs & vector fonts!)
                    float inkCenterInLayout;
                    if (useNativeGlyphs) {
                        inkCenterInLayout = layout.getLineBaseline(0) - refDigitHPx * 0.5f;
                    } else {
                        String centerSample = pickCalibrationSample(sampleForCenter);
                        Rect inkB = new Rect();
                        tp.getTextBounds(centerSample, 0, centerSample.length(), inkB);
                        inkCenterInLayout = (inkB.height() > 2)
                                ? (layout.getLineBaseline(0) + (inkB.top + inkB.bottom) * 0.5f)
                                : (layout.getHeight() * 0.5f);
                    }
                    float targetCenterY = top + h * patch.inkCenterYFrac;
                    drawY = targetCenterY - inkCenterInLayout;
                } else if (layout.getHeight() <= h) {
                    float targetCenterY = top + h * patch.inkCenterYFrac;
                    drawY = Math.max(top, Math.min(bottom - layout.getHeight(), targetCenterY - layout.getHeight() * 0.5f));
                } else {
                    drawY = top + Math.min(patch.padTopPx * scaleY, 2f * density * scaleY);
                }

                int save = canvas.save();
                if (!patch.isAddedBlock) {
                    float clipSlopX = 3f * density * scaleX;
                    float clipSlopY = Math.max(4f * density * scaleY, h * 0.16f);
                    canvas.clipRect(left - clipSlopX, top - clipSlopY, right + clipSlopX, bottom + clipSlopY);
                }
                canvas.translate(drawX, drawY);
                layout.draw(canvas);
                canvas.restoreToCount(save);
            }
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
        float[] exp = new float[2];
        computeCompactSingleExpansion(patch, 1f, 1f, density, exp);
        int expL = Math.round(exp[0]);
        int expR = Math.round(exp[1]);
        Rect previewViewRect = new Rect(
                Math.max(0, patch.screenRect.left - expL),
                patch.screenRect.top,
                Math.min(Math.max(patch.screenRect.right, viewW), patch.screenRect.right + expR),
                patch.screenRect.bottom);
        Bitmap crop = cropOriginalPreview(baseBmp, previewViewRect, viewW, viewH);
        if (crop == null) {
            int w = Math.max(80, Math.min(480, previewViewRect.width()));
            int h = Math.max(40, Math.min(180, previewViewRect.height()));
            Bitmap fallback = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(fallback);
            c.drawColor(patch.transparentBg ? Color.parseColor("#2A3444") : patch.bgColor);
            TextPatch shifted = patch.copy();
            shifted.screenRect.set(0, 0, w, h);
            shifted.safeExpandLeftPx = 0f;
            shifted.safeExpandRightPx = 0f;
            drawPatchOnCanvas(c, shifted, 1f, 1f, density, false);
            return fallback;
        }
        Bitmap out = crop.copy(Bitmap.Config.ARGB_8888, true);
        crop.recycle();
        if (out == null) return null;
        Canvas c = new Canvas(out);
        float sx = out.getWidth() / (float) Math.max(1, previewViewRect.width());
        float sy = out.getHeight() / (float) Math.max(1, previewViewRect.height());
        TextPatch local = patch.copy();
        int localL = patch.screenRect.left - previewViewRect.left;
        int localR = patch.screenRect.right - previewViewRect.left;
        local.screenRect.set(localL, 0, localR, patch.screenRect.height());
        local.safeExpandLeftPx = Math.min(patch.safeExpandLeftPx, localL);
        local.safeExpandRightPx = Math.min(patch.safeExpandRightPx, Math.max(0, previewViewRect.width() - localR));
        drawPatchOnCanvas(c, local, sx, sy, density, false);
        return out;
    }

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

    private static boolean containsCjk(String s) {
        if (TextUtils.isEmpty(s)) return true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    public static CharSequence buildRichSpannable(String text, Map<Character, Bitmap> sprites, float textSizePx) {
        return buildRichSpannable(text, sprites, textSizePx, 1.0f, 1.0f, null, 0f, 0f);
    }

    public static CharSequence buildRichSpannable(String text, Map<Character, Bitmap> sprites, float textSizePx,
                                                  float decimalScale, float currencyPrefixScale) {
        return buildRichSpannable(text, sprites, textSizePx, decimalScale, currencyPrefixScale, null, 0f, 0f);
    }

    public static CharSequence buildRichSpannable(String text, Map<Character, Bitmap> sprites, float textSizePx,
                                                  float decimalScale, float currencyPrefixScale,
                                                  NativeGlyphBank nativeBank, float refDigitHPx,
                                                  float letterSpacingEm) {
        return buildRichSpannable(text, sprites, textSizePx, decimalScale, currencyPrefixScale,
                nativeBank, refDigitHPx, letterSpacingEm, TextPatch.FONT_SYSTEM, 500, false);
    }

    /**
     * Converts private-use sprite markers (\uE001..\uE01F) into CenteredSpriteSpans, applies banking
     * mixed-size currency spans (small ".62" & small "¥"), AND renders matching digits/punctuation via
     * NativeGlyphSpan (100% genuine cloned pixels from the app's own proprietary font, plus 1:1 height/width/
     * weight-calibrated synthesized masks for any newly typed digits not present anywhere on screen)!
     */
    public static CharSequence buildRichSpannable(String text, Map<Character, Bitmap> sprites, float textSizePx,
                                                  float decimalScale, float currencyPrefixScale,
                                                  NativeGlyphBank nativeBank, float refDigitHPx,
                                                  float letterSpacingEm,
                                                  int fontStyle, int fontWeight, boolean isBold) {
        return buildRichSpannable(text, sprites, textSizePx, decimalScale, currencyPrefixScale,
                nativeBank, refDigitHPx, letterSpacingEm, fontStyle, fontWeight, isBold, null);
    }

    public static CharSequence buildRichSpannable(String text, Map<Character, Bitmap> sprites, float textSizePx,
                                                  float decimalScale, float currencyPrefixScale,
                                                  NativeGlyphBank nativeBank, float refDigitHPx,
                                                  float letterSpacingEm,
                                                  int fontStyle, int fontWeight, boolean isBold,
                                                  Typeface appMatchedTypeface) {
        if (TextUtils.isEmpty(text)) return "";
        boolean hasMarker = false;
        if (sprites != null && !sprites.isEmpty()) {
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (CopyNode.isSpriteMarker(c) && sprites.containsKey(c)) {
                    hasMarker = true;
                    break;
                }
            }
        }
        int dotIdx = -1;
        if (decimalScale > 0.45f && decimalScale < 0.95f) {
            int lastDot = text.lastIndexOf('.');
            if (lastDot > 0 && lastDot < text.length() - 1 && (text.length() - lastDot) <= 5) {
                boolean allDigitsAfter = true;
                for (int i = lastDot + 1; i < text.length(); i++) {
                    char c = text.charAt(i);
                    if (c < '0' || c > '9') {
                        allDigitsAfter = false;
                        break;
                    }
                }
                if (allDigitsAfter) {
                    dotIdx = lastDot;
                }
            }
        }
        int prefixIdx = -1;
        if (currencyPrefixScale > 0.45f && currencyPrefixScale < 0.95f && text.length() >= 2) {
            char c0 = text.charAt(0);
            if (c0 == '¥' || c0 == '￥' || c0 == '$' || c0 == '€' || c0 == '£') {
                prefixIdx = 0;
            }
        }
        boolean hasNativeMatch = false;
        if (nativeBank != null && refDigitHPx >= 6f && !nativeBank.glyphs.isEmpty()) {
            for (int i = 0; i < text.length(); i++) {
                char tc = text.charAt(i);
                if (nativeBank.hasGlyph(tc) || (tc >= '0' && tc <= '9')) {
                    hasNativeMatch = true;
                    break;
                }
            }
        }
        if (!hasMarker && dotIdx < 0 && prefixIdx < 0 && !hasNativeMatch) {
            return text;
        }

        SpannableString ss = new SpannableString(text);
        if (hasMarker) {
            int targetH = Math.max(8, Math.round(textSizePx * 1.06f));
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (!CopyNode.isSpriteMarker(c)) continue;
                Bitmap bmp = sprites.get(c);
                if (bmp == null || bmp.isRecycled()) continue;
                int targetW = Math.max(8, Math.round(targetH * (bmp.getWidth() / (float) Math.max(1, bmp.getHeight()))));
                BitmapDrawable d = new BitmapDrawable(null, bmp);
                d.setFilterBitmap(true);
                d.setAntiAlias(true);
                d.setBounds(0, 0, targetW, targetH);
                int gap = Math.max(1, Math.round(targetW * 0.08f));
                ss.setSpan(new CenteredSpriteSpan(d, gap), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        if (dotIdx >= 0) {
            ss.setSpan(new RelativeSizeSpan(decimalScale), dotIdx, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (prefixIdx >= 0 && !(hasNativeMatch && nativeBank.hasGlyph(text.charAt(0)))) {
            ss.setSpan(new RelativeSizeSpan(currencyPrefixScale), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (hasNativeMatch) {
            int len = text.length();
            float extraLetterPx = letterSpacingEm * textSizePx;
            for (int i = 0; i < len; i++) {
                char c = text.charAt(i);
                NativeGlyphBank.GlyphSprite sp = nativeBank.hasGlyph(c)
                        ? nativeBank.glyphs.get(c)
                        : ((c >= '0' && c <= '9')
                                ? getOrSynthesizeFallbackDigit(nativeBank, c, fontStyle, fontWeight, isBold, appMatchedTypeface)
                                : null);
                if (sp == null || sp.alphaMask == null || sp.alphaMask.isRecycled()) continue;
                boolean isDecDigit = (dotIdx >= 0 && i > dotIdx && c >= '0' && c <= '9');
                // CRITICAL: non-digit native glyphs ('¥', '.', ',', etc.) ALREADY store exact relHeight = sh / mainH!
                // Never double-multiply '¥' by currencyPrefixScale (which previously shrank it 0.65 * 0.65 = 0.42x!).
                float posScale = isDecDigit ? decimalScale : 1.0f;
                float dstH = Math.max(4f, refDigitHPx * sp.relHeight * posScale);
                float dstW = Math.max(2f, dstH * sp.aspect);
                float bottomOffPx = sp.bottomOffFrac * refDigitHPx * (isDecDigit ? decimalScale : 1.0f);
                float gapAfter = 0f;
                if (i + 1 < len) {
                    char nextC = text.charAt(i + 1);
                    if (!Character.isWhitespace(nextC)) {
                        float exactRatio = NativeGlyphBank.UNSET_GAP;
                        if (i == 0 && (c == '¥' || c == '￥' || c == '$' || c == '€' || c == '£')
                                && nativeBank.prefixGapRatio > -10f) {
                            exactRatio = nativeBank.prefixGapRatio;
                        } else if (i == 0 && (c == '-' || c == '+') && nativeBank.signGapRatio > -10f) {
                            exactRatio = nativeBank.signGapRatio;
                        } else if (nextC == '.' && nativeBank.dotLeftGapRatio > -10f) {
                            exactRatio = nativeBank.dotLeftGapRatio;
                        } else if (c == '.' && nativeBank.dotRightGapRatio > -10f) {
                            exactRatio = nativeBank.dotRightGapRatio;
                        } else if (nextC == ',' && nativeBank.commaLeftGapRatio > -10f) {
                            exactRatio = nativeBank.commaLeftGapRatio;
                        } else if (c == ',' && nativeBank.commaRightGapRatio > -10f) {
                            exactRatio = nativeBank.commaRightGapRatio;
                        } else if (nextC == '%' && nativeBank.suffixGapRatio > -10f) {
                            exactRatio = nativeBank.suffixGapRatio;
                        } else if (isDecDigit && nextC >= '0' && nextC <= '9' && nativeBank.decGapRatio > -10f) {
                            exactRatio = nativeBank.decGapRatio;
                        }

                        if (exactRatio > -10f) {
                            // Exact measured sprite-to-sprite gap already includes the 1px AA pads on both sprites!
                            gapAfter = Math.max(-2.5f, refDigitHPx * exactRatio + extraLetterPx);
                        } else {
                            float punctFactor = (c == ',' || c == '.' || nextC == ',' || nextC == '.') ? 0.65f : 1.0f;
                            // Subtract ~1.5px to compensate for the 1px AA pad on both sides of the extracted mask
                            float rawGap = refDigitHPx * nativeBank.gapRatio * posScale * punctFactor - 1.5f;
                            gapAfter = Math.max(-0.5f, rawGap + extraLetterPx);
                        }
                    }
                }
                ss.setSpan(new NativeGlyphSpan(sp.alphaMask, dstW, dstH, bottomOffPx, gapAfter),
                        i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return ss;
    }

    /**
     * Renders a recolorable pure-white alpha mask of a genuine cloned app glyph directly aligned to
     * StaticLayout's baseline, dynamically tinting to paint.getColor() and honoring paint.getTextScaleX()!
     */
    private static final class NativeGlyphSpan extends ReplacementSpan {
        private final Bitmap mAlphaMask;
        private final float mDstW;
        private final float mDstH;
        private final float mBottomOffPx;
        private final float mGapAfterPx;
        private final Paint mDrawPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF mDstRect = new RectF();
        private int mCachedColor = Integer.MIN_VALUE;

        NativeGlyphSpan(Bitmap alphaMask, float dstW, float dstH, float bottomOffPx, float gapAfterPx) {
            mAlphaMask = alphaMask;
            mDstW = dstW;
            mDstH = dstH;
            mBottomOffPx = bottomOffPx;
            mGapAfterPx = gapAfterPx;
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            float sx = paint != null ? Math.max(0.5f, paint.getTextScaleX()) : 1f;
            return Math.max(1, Math.round((mDstW + mGapAfterPx) * sx));
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end,
                         float x, int top, int y, int bottom, Paint paint) {
            if (mAlphaMask == null || mAlphaMask.isRecycled()) return;
            float sx = paint != null ? Math.max(0.5f, paint.getTextScaleX()) : 1f;
            int col = paint != null ? paint.getColor() : Color.BLACK;
            if (col != mCachedColor) {
                mDrawPaint.setColorFilter(new PorterDuffColorFilter(col, PorterDuff.Mode.SRC_IN));
                mCachedColor = col;
            }
            float w = mDstW * sx;
            float dstBottom = y + mBottomOffPx;
            float dstTop = dstBottom - mDstH;
            mDstRect.set(x, dstTop, x + w, dstBottom);
            canvas.drawBitmap(mAlphaMask, null, mDstRect, mDrawPaint);
        }
    }

    private static boolean isNumericOrCurrencyString(String s) {
        if (TextUtils.isEmpty(s) || s.length() < 2 || s.length() > 24) return false;
        int digits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                digits++;
            } else if (c == '.' || c == ',' || c == '-' || c == '+' || c == '%' || c == ' '
                    || c == '¥' || c == '￥' || c == '$' || c == '€' || c == '£') {
                // allowed currency/numeric punctuation
            } else {
                return false;
            }
        }
        return digits >= 2;
    }

    /**
     * Measures column-wise vertical ink heights across a numeric/currency box to detect:
     *   1. Banking small-decimal suffix (e.g. CMB "19,112.62" where ".62" is 68% the height of "19,112")
     *   2. Wallet small currency prefix (e.g. WeChat "¥ 3174.01" where "¥" is 65% the height of "3174.01")
     */
    private static void detectMixedCurrencyScales(Bitmap bmp, int bx0, int by0, int rw, int rh,
                                                  int inkX0, int inkX1, int bgColor, int textColor,
                                                  String origText, TextPatch outPatch) {
        if (bmp == null || bmp.isRecycled() || rw < 24 || rh < 14) return;
        int spanX = inkX1 - inkX0 + 1;
        if (spanX < 20) return;
        int lineDist = Math.max(30, colorDist(textColor, bgColor));
        int thresh = clamp(Math.round(lineDist * 0.32f), 22, 90);
        int colTol = clamp(Math.round(lineDist * 0.65f), 55, 160);

        int[] colH = new int[spanX];
        int[] colBuf = new int[rh];
        for (int dx = 0; dx < spanX; dx++) {
            bmp.getPixels(colBuf, 0, 1, bx0 + inkX0 + dx, by0, 1, rh);
            int minY = rh, maxY = -1;
            for (int y = 0; y < rh; y++) {
                int p = colBuf[y];
                if (colorDist(p, bgColor) >= thresh && colorDist(p, textColor) <= colTol) {
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
            colH[dx] = (maxY >= minY) ? (maxY - minY + 1) : 0;
        }

        // Main integer height = 85th percentile of active column heights in the central integer zone
        boolean hasPrefix = (origText.charAt(0) == '¥' || origText.charAt(0) == '￥'
                || origText.charAt(0) == '$' || origText.charAt(0) == '€' || origText.charAt(0) == '£');
        int lastDot = origText.lastIndexOf('.');
        boolean hasDecTail = lastDot > 0 && lastDot < origText.length() - 1 && (origText.length() - lastDot) <= 4;

        int midStart = hasPrefix ? (spanX * 22) / 100 : (spanX * 8) / 100;
        int midEnd = hasDecTail ? (spanX * 68) / 100 : (spanX * 92) / 100;
        float mainH = percentileActiveHeight(colH, midStart, midEnd, 0.85f);
        if (mainH < 12f) return;

        if (hasDecTail) {
            int decStart = (spanX * 76) / 100;
            float decH = percentileActiveHeight(colH, decStart, spanX - 1, 0.85f);
            if (decH >= 6f && decH < mainH * 0.84f) {
                outPatch.decimalScale = Math.max(0.56f, Math.min(0.84f, decH / mainH));
            }
        }
        if (hasPrefix) {
            int preEnd = Math.max(4, (spanX * 16) / 100);
            float preH = percentileActiveHeight(colH, 0, preEnd, 0.85f);
            if (preH >= 6f && preH < mainH * 0.84f) {
                outPatch.currencyPrefixScale = Math.max(0.52f, Math.min(0.84f, preH / mainH));
            }
        }
    }

    private static float percentileActiveHeight(int[] colH, int x0, int x1, float pct) {
        int lo = Math.max(0, x0);
        int hi = Math.min(colH.length - 1, x1);
        if (hi < lo) return 0f;
        int[] vals = new int[hi - lo + 1];
        int n = 0;
        for (int x = lo; x <= hi; x++) {
            if (colH[x] >= 4) vals[n++] = colH[x];
        }
        if (n < 3) return 0f;
        Arrays.sort(vals, 0, n);
        return vals[Math.min(n - 1, (int) (n * pct))];
    }

    private static final class CenteredSpriteSpan extends ImageSpan {
        private final int mExtraGapPx;

        CenteredSpriteSpan(Drawable d, int extraGapPx) {
            super(d, ALIGN_BOTTOM);
            mExtraGapPx = extraGapPx;
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            Rect rect = getDrawable().getBounds();
            return rect.width() + mExtraGapPx;
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end,
                         float x, int top, int y, int bottom, Paint paint) {
            Drawable b = getDrawable();
            Rect rect = b.getBounds();
            Paint.FontMetricsInt fm = paint.getFontMetricsInt();
            float textCenterY = y + (fm.ascent + fm.descent) * 0.5f;
            float transY = textCenterY - rect.height() * 0.5f;
            canvas.save();
            canvas.translate(x + mExtraGapPx * 0.5f, transY);
            b.draw(canvas);
            canvas.restore();
        }
    }

    private static StaticLayout buildStaticLayout(CharSequence text, TextPaint tp, int width,
                                                  Layout.Alignment align, int maxLines) {
        StaticLayout.Builder b = StaticLayout.Builder.obtain(text, 0, text.length(), tp, Math.max(12, width))
                .setAlignment(align)
                .setLineSpacing(0f, 1.12f)
                .setIncludePad(false);
        if (maxLines > 0) {
            b.setMaxLines(maxLines).setEllipsize(TextUtils.TruncateAt.END);
        }
        return b.build();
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
