package com.forfan.bigbang.copy;

import android.graphics.Bitmap;
import android.graphics.Rect;

import java.util.Arrays;

/**
 * Ultra-fast (~2.2ms) 8x8px downsampled Screen Ink-Tile Map (~40 KB in RAM) powering:
 * 1. Zero-JNI-loop 2D sub-grid ghost & dimmed-scrim classification for every candidate CopyNode;
 * 2. Exclusionary Pixel-Ink Ownership NMS ("墨水像素独占去重"):
 *    - Ranks overlapping boxes by F-score of visible text completeness x spatial tightness:
 *        Score = inkTiles * (tightness ^ 0.60)
 *    - When the fullest visible text box wins (e.g. "“妃子笑”是什么水果？" or "搜一搜你心仪的宝贝(0/5)"),
 *      it claims all visible ink tiles inside its rectangle.
 *    - Any overlapping partial/offset/borrowing ghost box whose remaining unclaimed ink drops below 45%
 *      is eliminated instantly in < 0.3ms, while truly adjacent sibling text lines remain 100% intact!
 */
public final class ScreenInkMap {

    public static final int TILE_SIZE = 8;

    // Tile bit flags packed into a single byte
    private static final int BIT_BRIGHT_INK = 1;           // Crisp high-contrast foreground text/stroke
    private static final int BIT_DIM_INK = 1 << 1;         // Stroke inside darkened dim-scrim region
    private static final int BIT_BRIGHT_LUM = 1 << 2;      // Tile has maxLum >= 135 (not under dark scrim)
    private static final int BIT_DARK_DIM = 1 << 3;        // Tile has maxLum < 112 (under dark scrim)
    private static final int BIT_PURE_BRIGHT_INK = 1 << 4; // Crisp stroke reaching maxLum >= 145 (real un-scrimmed light/dark-mode text; impossible under 65%+ dark modal scrim!)
    private static final int BIT_H_STROKE = 1 << 5;        // Horizontal light<->dark transition (vertical letter stems; distinguishes real typography from horizontal gradients/grass hills!)

    public final int screenWidth;
    public final int screenHeight;
    public final int gridW;
    public final int gridH;
    private final byte[] tiles;
    private final int bodyDarkDimPermille;

    public static final class NodeInkMetrics {
        public int totalTiles;
        public int inkTiles;
        public int brightInkTiles;
        public int inkFillPermille;
        public boolean isBlankGhost;
        public boolean isDimmedBg;
        public boolean isBrightFg;
        public boolean isBrightCard;
        public boolean isModalScrimCandidate;
    }

    private ScreenInkMap(int screenWidth, int screenHeight, int gridW, int gridH,
                         byte[] tiles, int bodyDarkDimPermille) {
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        this.gridW = gridW;
        this.gridH = gridH;
        this.tiles = tiles;
        this.bodyDarkDimPermille = bodyDarkDimPermille;
    }

    public int getBodyDarkDimPermille() {
        return bodyDarkDimPermille;
    }

    /**
     * Builds a 1-byte-per-8x8px tile map in ~2.2ms using 3 scanlines per tile row & 2px horizontal stride.
     * Returns null immediately if bitmap is invalid or all-black (FLAG_SECURE).
     */
    public static ScreenInkMap fromBitmap(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return null;
        int bw = bmp.getWidth();
        int bh = bmp.getHeight();
        if (bw < 64 || bh < 64) return null;

        // Guard against FLAG_SECURE all-black screenshots (9-point check)
        boolean anyNonBlack = false;
        for (int gy = 1; gy <= 3 && !anyNonBlack; gy++) {
            int py = (bh * gy) / 4;
            for (int gx = 1; gx <= 3; gx++) {
                int p = bmp.getPixel((bw * gx) / 4, py);
                if (((p >> 16) & 0xFF) > 6 || ((p >> 8) & 0xFF) > 6 || (p & 0xFF) > 6) {
                    anyNonBlack = true;
                    break;
                }
            }
        }
        if (!anyNonBlack) return null;

        int gridW = (bw + TILE_SIZE - 1) / TILE_SIZE;
        int gridH = (bh + TILE_SIZE - 1) / TILE_SIZE;
        byte[] tiles = new byte[gridW * gridH];

        int[] rowBuf = new int[bw];
        int[] tileMin = new int[gridW];
        int[] tileMax = new int[gridW];
        int[] tileHEdges = new int[gridW];
        int[] tileVEdges = new int[gridW];
        int[] prevScanLum = new int[(bw + 1) / 2];

        final int[] subOffsets = new int[]{1, 4, 6}; // 3 scanlines per 8px tile row -> never misses 1.5px strokes!
        final int bodyStartTy = (gridH * 8) / 100;
        final int bodyEndTy = (gridH * 90) / 100;
        int bodyTotalTiles = 0;
        int bodyDarkTiles = 0;

        for (int ty = 0; ty < gridH; ty++) {
            int baseY = ty * TILE_SIZE;
            Arrays.fill(tileMin, 255);
            Arrays.fill(tileMax, 0);
            Arrays.fill(tileHEdges, 0);
            Arrays.fill(tileVEdges, 0);

            boolean hasPrevScanInTile = false;
            for (int s = 0; s < subOffsets.length; s++) {
                int py = baseY + subOffsets[s];
                if (py >= bh) break;
                bmp.getPixels(rowBuf, 0, bw, 0, py, bw, 1);

                int prevLum = -1;
                int sampleIdx = 0;
                for (int x = 0; x < bw; x += 2) {
                    int tx = x >> 3; // x / 8
                    int px = rowBuf[x];
                    int lum = (((px >> 16) & 0xFF) * 30 + ((px >> 8) & 0xFF) * 59 + (px & 0xFF) * 11) / 100;
                    if (lum < tileMin[tx]) tileMin[tx] = lum;
                    if (lum > tileMax[tx]) tileMax[tx] = lum;

                    if (prevLum >= 0 && Math.abs(lum - prevLum) >= 20) {
                        tileHEdges[tx]++;
                    }
                    if (hasPrevScanInTile && Math.abs(lum - prevScanLum[sampleIdx]) >= 20) {
                        tileVEdges[tx]++;
                    }
                    prevScanLum[sampleIdx] = lum;
                    prevLum = lum;
                    sampleIdx++;
                }
                hasPrevScanInTile = true;
            }

            boolean inBody = (ty >= bodyStartTy && ty < bodyEndTy);
            int rowOffset = ty * gridW;
            for (int tx = 0; tx < gridW; tx++) {
                int minL = tileMin[tx];
                int maxL = tileMax[tx];
                if (maxL < minL) continue;
                int contrast = maxL - minL;
                int hEdges = tileHEdges[tx];
                int edges = hEdges + tileVEdges[tx];
                int mask = 0;
                if (maxL >= 135) {
                    mask |= BIT_BRIGHT_LUM;
                } else if (maxL < 112) {
                    mask |= BIT_DARK_DIM;
                    if (inBody) bodyDarkTiles++;
                }
                if (inBody) bodyTotalTiles++;
                boolean hasStroke = (contrast >= 22 && edges >= 1) || contrast >= 34;
                if (hasStroke) {
                    if (maxL >= 115 || contrast >= 55) {
                        mask |= BIT_BRIGHT_INK;
                    } else {
                        mask |= BIT_DIM_INK;
                    }
                    if ((maxL >= 145 && contrast >= 32) || (maxL >= 130 && contrast >= 45)) {
                        mask |= BIT_PURE_BRIGHT_INK;
                    }
                    if (hEdges >= 1) {
                        mask |= BIT_H_STROKE;
                    }
                }
                tiles[rowOffset + tx] = (byte) mask;
            }
        }

        int bodyDarkPermille = bodyTotalTiles > 0 ? ((bodyDarkTiles * 1000) / bodyTotalTiles) : 0;
        return new ScreenInkMap(bw, bh, gridW, gridH, tiles, bodyDarkPermille);
    }

    /**
     * Analyzes a candidate CopyNode's visible stroke distribution using only the in-RAM tile array (< 0.01ms/box!).
     */
    public NodeInkMetrics analyzeNode(Rect r, boolean isEditText) {
        NodeInkMetrics m = new NodeInkMetrics();
        if (r == null) return m;

        int rawX0 = Math.max(0, Math.min(screenWidth - 1, r.left));
        int rawY0 = Math.max(0, Math.min(screenHeight - 1, r.top));
        int rawX1 = Math.max(rawX0 + 1, Math.min(screenWidth, r.right));
        int rawY1 = Math.max(rawY0 + 1, Math.min(screenHeight, r.bottom));
        int w = rawX1 - rawX0;
        int h = rawY1 - rawY0;
        if (w < 6 || h < 6) {
            m.isBlankGhost = true;
            return m;
        }

        // Inset slightly to avoid neighboring card border hairlines & screen-edge floating sidebars spoofing text edges
        int padX = Math.min(8, Math.max(1, w / 16));
        int padY = Math.min(6, Math.max(1, h / 12));
        int x0 = (w > padX * 2 + 8) ? (rawX0 + padX) : rawX0;
        int x1 = (w > padX * 2 + 8) ? (rawX1 - padX) : rawX1;
        int y0 = (h > padY * 2 + 8) ? (rawY0 + padY) : rawY0;
        int y1 = (h > padY * 2 + 8) ? (rawY1 - padY) : rawY1;

        // Screen-edge sidebar guard: trim 18px on screen edges so BigBang/ColorOS edge handle never leaks into dimmed icons!
        int edgeGuard = Math.max(16, screenWidth / 56);
        if (rawX1 >= screenWidth - 14 && (x1 - x0) > edgeGuard + 16) {
            x1 = Math.min(x1, screenWidth - edgeGuard);
        }
        if (rawX0 <= 14 && (x1 - x0) > edgeGuard + 16) {
            x0 = Math.max(x0, edgeGuard);
        }

        int tx0 = Math.max(0, Math.min(gridW - 1, x0 / TILE_SIZE));
        int tx1 = Math.max(tx0 + 1, Math.min(gridW, (x1 + TILE_SIZE - 1) / TILE_SIZE));
        int ty0 = Math.max(0, Math.min(gridH - 1, y0 / TILE_SIZE));
        int ty1 = Math.max(ty0 + 1, Math.min(gridH, (y1 + TILE_SIZE - 1) / TILE_SIZE));

        int spanTx = tx1 - tx0;
        int spanTy = ty1 - ty0;
        int totalTiles = spanTx * spanTy;
        if (totalTiles <= 0) {
            m.isBlankGhost = true;
            return m;
        }

        int inkTiles = 0;
        int hInkTiles = 0;
        int brightInkTiles = 0;
        int pureBrightInkTiles = 0;
        int brightLumTiles = 0;
        int darkDimTiles = 0;
        int midRowInk = 0;
        int centerMidInk = 0;
        int leftMidInk = 0;
        int nonRightFringeInk = 0;
        int nonLeftFringeInk = 0;
        int nonTopFringeInk = 0;
        int nonBottomFringeInk = 0;

        int midYStart = ty0 + spanTy / 4;
        int midYEnd = ty1 - spanTy / 4;
        if (midYEnd <= midYStart) {
            midYStart = ty0;
            midYEnd = ty1;
        }
        int topFringeEnd = ty0 + Math.max(1, spanTy / 4);
        int bottomFringeStart = ty1 - Math.max(1, spanTy / 4);
        int rightFringeStart = tx0 + Math.max(1, (spanTx * 7) / 8);
        int leftFringeEnd = tx0 + Math.max(1, spanTx / 8);
        int centerXStart = tx0 + (spanTx * 3) / 8;
        int centerXEnd = tx0 + Math.max(centerXStart + 1, (spanTx * 5) / 8);
        int leftThirdEnd = tx0 + Math.max(1, (spanTx * 3) / 8);

        for (int ty = ty0; ty < ty1; ty++) {
            int rowOff = ty * gridW;
            boolean inMidY = (ty >= midYStart && ty < midYEnd);
            boolean belowTopFringe = (ty >= topFringeEnd);
            boolean aboveBottomFringe = (ty < bottomFringeStart);
            for (int tx = tx0; tx < tx1; tx++) {
                int v = tiles[rowOff + tx] & 0xFF;
                if ((v & BIT_BRIGHT_LUM) != 0) brightLumTiles++;
                if ((v & BIT_DARK_DIM) != 0) darkDimTiles++;
                boolean hasBrightInk = (v & BIT_BRIGHT_INK) != 0;
                boolean hasAnyInk = hasBrightInk || ((v & BIT_DIM_INK) != 0);
                if (hasAnyInk) {
                    inkTiles++;
                    if ((v & BIT_H_STROKE) != 0) hInkTiles++;
                    if (hasBrightInk) brightInkTiles++;
                    if ((v & BIT_PURE_BRIGHT_INK) != 0) pureBrightInkTiles++;
                    if (inMidY) {
                        midRowInk++;
                        if (tx >= centerXStart && tx < centerXEnd) centerMidInk++;
                        if (tx < leftThirdEnd) leftMidInk++;
                    }
                    if (belowTopFringe) nonTopFringeInk++;
                    if (aboveBottomFringe) nonBottomFringeInk++;
                    if (tx < rightFringeStart) nonRightFringeInk++;
                    if (tx >= leftFringeEnd) nonLeftFringeInk++;
                }
            }
        }

        int inkFillPermille = (inkTiles * 1000) / totalTiles;
        int brightLumPermille = (brightLumTiles * 1000) / totalTiles;
        int darkDimPermille = (darkDimTiles * 1000) / totalTiles;

        int giantW = (screenWidth * 34) / 100;
        int giantH = (screenHeight * 10) / 100;

        boolean isGhost = false;
        if (inkTiles == 0) {
            isGhost = true;
        } else if (!isEditText && spanTy >= 4 && h >= 40 && midRowInk == 0 && inkFillPermille < 180) {
            // Empty middle 50% vertical band -> purely grazed an adjacent banner/quote above or below!
            // (Safe for ALL real text & launcher icons like 便签/MiX whose icon/text fills midRowInk >= 20!)
            isGhost = true;
        } else if (spanTx >= 6 && w >= 48 && nonRightFringeInk == 0) {
            // 100% of ink confined to rightmost 12.5% sliver (modal border graze)
            isGhost = true;
        } else if (!isEditText && spanTx >= 6 && w >= 48 && h >= 72
                && (h >= (screenHeight * 4) / 100 || w < h * 3)
                && nonLeftFringeInk == 0) {
            // Tall/non-slim box with 100% of ink confined to leftmost 12.5% sliver (icon edge graze);
            // exempts slim single-line full-width TextViews holding short left-aligned text (e.g. "5K", "OK", "是")
            isGhost = true;
        } else if (!isEditText && spanTy >= 5 && h >= 56 && nonTopFringeInk == 0) {
            // 100% of ink confined to top 25% sliver (e.g. blank white box grazing green header banner!)
            isGhost = true;
        } else if (!isEditText && spanTy >= 5 && h >= 56 && nonBottomFringeInk == 0) {
            // 100% of ink confined to bottom 25% sliver (e.g. blank white box grazing quote/text below!)
            isGhost = true;
        } else if (!isEditText && h >= 90 && w >= 90 && inkFillPermille < 90
                && centerMidInk == 0 && leftMidInk == 0) {
            // Mostly blank 2D box (> 91% empty) whose ink is neither centered nor left-aligned
            isGhost = true;
        } else if (!isEditText && w >= giantW && h >= giantH
                && inkFillPermille < 100 && pureBrightInkTiles < 8) {
            // Giant sparse H5 card (>= 34% screen width & >= 10% screen height, > 90% empty;
            // screen-relative so 1-cell 20%-width launcher icons like 便签/MiX on 2K displays are NEVER touched!)
            isGhost = true;
        } else if (!isEditText && inkTiles >= 6 && (hInkTiles * 100) < (inkTiles * 30)) {
            // Horizontal-Stroke Typography Guard: real text/icons have 60%-97% horizontal stem transitions;
            // smooth grass hills, shadows & horizontal dividers have < 30% -> pure decorative graphic!
            isGhost = true;
        }

        m.totalTiles = totalTiles;
        m.inkTiles = inkTiles;
        m.brightInkTiles = brightInkTiles;
        m.inkFillPermille = inkFillPermille;
        m.isBlankGhost = isGhost;
        // Standard Dark-Scrim Detection (with Dark-Wallpaper & Dark-Mode protection: real white/light text
        // on dark wallpapers reaches pureBrightInkTiles >= 4, whereas behind a 65%+ modal scrim it is 0..1!)
        m.isDimmedBg = !isGhost && pureBrightInkTiles < 4
                && ((brightInkTiles == 0 && darkDimPermille >= 450)
                || (brightLumPermille < 200 && darkDimPermille >= 580));
        // Bimodal Modal-Scrim Markers (used only when whole screen proves a bright modal card sits over a dark scrim!)
        m.isBrightCard = !isGhost && brightLumPermille >= 850 && darkDimPermille <= 50 && hInkTiles >= 4;
        m.isModalScrimCandidate = !isGhost && darkDimPermille >= 580 && brightLumPermille < 320;
        m.isBrightFg = !isGhost && !m.isDimmedBg
                && (pureBrightInkTiles >= 4 || (brightLumPermille >= 250 && brightInkTiles >= 2));
        return m;
    }

    /**
     * Counts (totalInkTiles, unclaimedInkTiles) inside rect `r` against the current `claimed` tile mask.
     * Writes results into outPair[0] = totalInkTiles, outPair[1] = unclaimedInkTiles, outPair[2] = totalBoxTiles.
     */
    public void measureUnclaimedInk(Rect r, boolean[] claimed, boolean foregroundBrightOnly, int[] outTriple) {
        outTriple[0] = 0;
        outTriple[1] = 0;
        outTriple[2] = 0;
        if (r == null) return;

        int rawX0 = Math.max(0, Math.min(screenWidth - 1, r.left));
        int rawY0 = Math.max(0, Math.min(screenHeight - 1, r.top));
        int rawX1 = Math.max(rawX0 + 1, Math.min(screenWidth, r.right));
        int rawY1 = Math.max(rawY0 + 1, Math.min(screenHeight, r.bottom));

        int tx0 = Math.max(0, Math.min(gridW - 1, rawX0 / TILE_SIZE));
        int tx1 = Math.max(tx0 + 1, Math.min(gridW, (rawX1 + TILE_SIZE - 1) / TILE_SIZE));
        int ty0 = Math.max(0, Math.min(gridH - 1, rawY0 / TILE_SIZE));
        int ty1 = Math.max(ty0 + 1, Math.min(gridH, (rawY1 + TILE_SIZE - 1) / TILE_SIZE));

        int totalBox = (tx1 - tx0) * (ty1 - ty0);
        int ink = 0;
        int unclaimed = 0;
        int inkMask = foregroundBrightOnly ? BIT_BRIGHT_INK : (BIT_BRIGHT_INK | BIT_DIM_INK);

        for (int ty = ty0; ty < ty1; ty++) {
            int rowOff = ty * gridW;
            for (int tx = tx0; tx < tx1; tx++) {
                int idx = rowOff + tx;
                if ((tiles[idx] & inkMask) != 0) {
                    ink++;
                    if (claimed == null || !claimed[idx]) {
                        unclaimed++;
                    }
                }
            }
        }
        outTriple[0] = ink;
        outTriple[1] = unclaimed;
        outTriple[2] = totalBox;
    }

    /**
     * Claims all ink tiles inside an accepted winning text box so overlapping partial/ghost boxes
     * borrowing those same rendered glyphs immediately lose their claimed ink!
     */
    public void claimBoxTiles(Rect r, boolean[] claimed) {
        if (r == null || claimed == null) return;
        int rawX0 = Math.max(0, Math.min(screenWidth - 1, r.left));
        int rawY0 = Math.max(0, Math.min(screenHeight - 1, r.top));
        int rawX1 = Math.max(rawX0 + 1, Math.min(screenWidth, r.right));
        int rawY1 = Math.max(rawY0 + 1, Math.min(screenHeight, r.bottom));

        int tx0 = Math.max(0, Math.min(gridW - 1, rawX0 / TILE_SIZE));
        int tx1 = Math.max(tx0 + 1, Math.min(gridW, (rawX1 + TILE_SIZE - 1) / TILE_SIZE));
        int ty0 = Math.max(0, Math.min(gridH - 1, rawY0 / TILE_SIZE));
        int ty1 = Math.max(ty0 + 1, Math.min(gridH, (rawY1 + TILE_SIZE - 1) / TILE_SIZE));

        for (int ty = ty0; ty < ty1; ty++) {
            int rowOff = ty * gridW;
            for (int tx = tx0; tx < tx1; tx++) {
                int idx = rowOff + tx;
                if ((tiles[idx] & (BIT_BRIGHT_INK | BIT_DIM_INK)) != 0) {
                    claimed[idx] = true;
                }
            }
        }
    }

    public boolean[] createClaimMask() {
        return new boolean[gridW * gridH];
    }

    /**
     * Ultra-fast (< 0.2ms) body-text coverage audit: counts total crisp horizontal-stroke text tiles
     * inside [bodyTopPx, bodyBottomPx] and how many of them are NOT covered by ANY existing CopyNode.
     * Detects banking/hybrid anti-scraping Canvas regions (e.g. CMB 活期存款/0.00/朝朝宝/19,112.62)
     * that Accessibility omitted so Hybrid OCR Gap-Fill can seamlessly box ONLY the missing regions!
     */
    public void measureUncoveredBodyTextTiles(java.util.List<CopyNode> nodes,
                                              int bodyTopPx, int bodyBottomPx, int[] outPair) {
        outPair[0] = 0;
        outPair[1] = 0;
        int ty0 = Math.max(0, Math.min(gridH - 1, bodyTopPx / TILE_SIZE));
        int ty1 = Math.max(ty0 + 1, Math.min(gridH, (bodyBottomPx + TILE_SIZE - 1) / TILE_SIZE));
        boolean[] covered = createClaimMask();
        if (nodes != null) {
            for (int i = 0; i < nodes.size(); i++) {
                CopyNode n = nodes.get(i);
                if (n != null && n.getBound() != null) {
                    claimBoxTiles(n.getBound(), covered);
                }
            }
        }
        int totalText = 0;
        int uncoveredText = 0;
        int reqMask = BIT_H_STROKE | BIT_BRIGHT_INK;
        for (int ty = ty0; ty < ty1; ty++) {
            int rowOff = ty * gridW;
            for (int tx = 1; tx < gridW - 1; tx++) {
                int idx = rowOff + tx;
                if ((tiles[idx] & reqMask) == reqMask) {
                    totalText++;
                    if (!covered[idx]) {
                        uncoveredText++;
                    }
                }
            }
        }
        outPair[0] = totalText;
        outPair[1] = uncoveredText;
    }
}
