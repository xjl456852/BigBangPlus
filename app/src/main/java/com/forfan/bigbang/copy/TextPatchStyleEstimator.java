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

        // 2. Scan interior pixels to find stroke-core foreground color, exact glyph bounds, line bands & boldness
        int stepX = Math.max(1, rw / 160);
        int stepY = Math.max(1, rh / 120);
        int sampleCols = Math.max(1, (rw + stepX - 1) / stepX);
        int sampleRows = Math.max(1, (rh + stepY - 1) / stepY);
        int[] rowInk = new int[sampleRows];
        int[] colInk = new int[sampleCols];

        int maxCap = Math.min(8192, sampleCols * sampleRows);
        int[] fgDist = new int[maxCap];
        int[] fgColor = new int[maxCap];
        int fgCount = 0;

        int insetX = Math.min(3, rw / 12);
        int insetY = Math.min(2, rh / 12);
        int totalRunLen = 0;
        int totalRuns = 0;

        for (int ry = 0; ry < sampleRows; ry++) {
            int py = by0 + ry * stepY;
            if (py >= by1) break;
            if (py < by0 + insetY || py >= by1 - insetY) continue;
            float fracY = (py - by0) / (float) Math.max(1, rh);
            int curRun = 0;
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
                if (dist >= 32) {
                    rowInk[ry]++;
                    colInk[rx]++;
                    curRun++;
                    if (fgCount < maxCap) {
                        fgDist[fgCount] = dist;
                        fgColor[fgCount] = pixel;
                        fgCount++;
                    }
                } else if (curRun > 0) {
                    totalRunLen += curRun * stepX;
                    totalRuns++;
                    curRun = 0;
                }
            }
            if (curRun > 0) {
                totalRunLen += curRun * stepX;
                totalRuns++;
            }
        }

        if (fgCount >= 4) {
            // Pick top 22% highest-contrast stroke-core pixels (rejects anti-aliased edge gray!)
            int[] distSorted = Arrays.copyOf(fgDist, fgCount);
            Arrays.sort(distSorted);
            int coreCutoff = distSorted[Math.max(0, (int) (fgCount * 0.78f))];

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
            // Fallback contrast color based on background luminance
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
        int firstRow = -1, lastRow = -1;
        for (int ry = 0; ry < sampleRows; ry++) {
            if (rowInk[ry] >= 1) {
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

        // 4. Detect horizontal ink bands (lines) -> precise glyph font size & boldness!
        int[] bandHeights = new int[32];
        int bandCount = 0;
        int curBandStart = -1;
        int gapRows = 0;
        int maxGapMerge = Math.max(1, Math.round((2.5f * density * sy) / stepY));
        for (int ry = 0; ry < sampleRows; ry++) {
            if (rowInk[ry] >= 2) {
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

        float glyphBandBmpPx;
        if (bandCount > 0) {
            Arrays.sort(bandHeights, 0, bandCount);
            glyphBandBmpPx = bandHeights[bandCount / 2];
        } else if (firstRow >= 0 && lastRow > firstRow) {
            int approxLines = estimateExplicitLineCount(origText, rw, rh);
            glyphBandBmpPx = ((lastRow - firstRow + 1) * stepY) / (float) Math.max(1, approxLines);
        } else {
            glyphBandBmpPx = rh * 0.56f;
        }

        // Convert measured glyph pixel height to TextPaint textSizePx in view coordinates
        float estTextSizeViewPx = (glyphBandBmpPx / sy) * 1.16f;
        float minTextPx = 10f * density;
        float maxTextPx = Math.max(18f * density, Math.min(54f * density, boxInView.height() * 0.85f));
        outPatch.textSizePx = Math.max(minTextPx, Math.min(maxTextPx, estTextSizeViewPx));

        if (firstRow >= 0 && lastRow > firstRow) {
            outPatch.padTopPx = Math.max(1f, (firstRow * stepY) / sy);
            outPatch.padBottomPx = Math.max(1f, Math.max(0f, rh - (lastRow + 1) * stepY) / sy);
        }

        // Estimate boldness from average horizontal stroke width relative to glyph height
        if (totalRuns >= 6 && glyphBandBmpPx >= 10f) {
            float avgRun = totalRunLen / (float) totalRuns;
            float strokeRatio = avgRun / glyphBandBmpPx;
            outPatch.isBold = strokeRatio >= 0.175f;
        }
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

        // 1. Background Inpainting (solid or gradient with 1.5px seamless anti-fringe bleed)
        if (!patch.transparentBg) {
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

        // 2. Render crisp replacement / added text matching sampled font size, color, weight & alignment
        if (!patch.isDeleted && !TextUtils.isEmpty(patch.newText)) {
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
            tp.setColor(patch.textColor);
            tp.setTypeface(patch.isBold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            tp.setFakeBoldText(patch.isBold);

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

            // If newly added text block, expand width smoothly if user didn't constrain tightly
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
                // Vertically center smoothly inside the box (respects original vertical balance)
                drawY = top + (h - layout.getHeight()) * 0.5f;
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
                        "F12无痕改字截图");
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
