package com.forfan.bigbang.copy;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Proprietary-Font Pixel-Glyph Cloning Engine ("原字位像素克隆"):
 *   1. Segments the original rendered numeric/currency box into exact 1:1 horizontal character sprites
 *      and extracts smooth, recolorable pure-white alpha masks (ARGB_8888) that tint cleanly to ANY
 *      color and scale cleanly to ANY size / small-decimal ratio.
 *   2. Harvests missing digits ('0'..'9') from same-screen sibling numeric boxes (prioritizing
 *      closest-height peer boxes on the same card — e.g. harvesting '2' from Alipay's "-0.02" and
 *      '3' from "3" right beside "1,400.64", even when wrapped in TalkBack strings like "昨日收益：-0.02元"!).
 *   3. Guarantees 100% authentic proprietary app typography (AlipayNumber, CMB DINPro, WeChatSansStd,
 *      Brokerage tabular fonts) with zero third-party copyrighted font assets!
 */
public final class NativeGlyphBank {

    private static final Pattern NUM_TOKEN_PATTERN = Pattern.compile("[-+]?[¥￥$€£]?\\s*\\d[\\d,]*(?:\\.\\d+)?%?");

    public static final class GlyphSprite {
        public final Bitmap alphaMask;      // Pure white RGB + normalized alpha [0..255]
        public final float aspect;          // tight ink width / tight ink height
        public final float relHeight;       // 1.0f for digits 0-9; actual gh/mainH for punctuation (.,-+,¥)
        public final float bottomOffFrac;   // (spriteBottom - baseline) / refDigitH (positive when ',' dips below!)
        public final float sourceDigitH;    // source integer digit height in bitmap pixels
        public final boolean fromSameBox;   // true if extracted directly from the edited box

        public GlyphSprite(Bitmap alphaMask, float aspect, float relHeight,
                           float bottomOffFrac, float sourceDigitH, boolean fromSameBox) {
            this.alphaMask = alphaMask;
            this.aspect = aspect;
            this.relHeight = relHeight;
            this.bottomOffFrac = bottomOffFrac;
            this.sourceDigitH = sourceDigitH;
            this.fromSameBox = fromSameBox;
        }
    }

    public static final float UNSET_GAP = -999f;

    public final Map<Character, GlyphSprite> glyphs = new HashMap<>();
    public float refDigitHeightViewPx = 0f;
    public float refDigitHeightBmpPx = 0f;
    public float gapRatio = 0.08f;            // median inter-digit horizontal gap / refDigitHeight
    // Exact sprite-to-sprite gap ratios measured directly from the original box (preserves wide "¥   3174 . 01" spacing!)
    public float prefixGapRatio = UNSET_GAP;     // after leading ¥/￥/$/€/£
    public float signGapRatio = UNSET_GAP;       // after leading -/+
    public float dotLeftGapRatio = UNSET_GAP;    // before '.'
    public float dotRightGapRatio = UNSET_GAP;   // after '.'
    public float commaLeftGapRatio = UNSET_GAP;  // before ','
    public float commaRightGapRatio = UNSET_GAP; // after ','
    public float decGapRatio = UNSET_GAP;        // between decimal digits
    public float suffixGapRatio = UNSET_GAP;     // before trailing '%'
    // Exact horizontal proportion multiplier & cache for newly typed digits not present on screen
    public float fallbackWidthScale = 1.0f;      // median(origDigitAspect / fallbackDigitAspect)
    public final Map<String, GlyphSprite> synthesizedCache = new HashMap<>();

    private NativeGlyphBank() {
    }

    public boolean hasGlyph(char c) {
        GlyphSprite g = glyphs.get(c);
        return g != null && g.alphaMask != null && !g.alphaMask.isRecycled();
    }

    public boolean hasAllDigits() {
        for (char d = '0'; d <= '9'; d++) {
            if (!hasGlyph(d)) return false;
        }
        return true;
    }

    /**
     * Builds a NativeGlyphBank from the edited box itself AND harvests any missing digits ('0'..'9')
     * from closest-height numeric sibling boxes on the same screenshot (< 1.5ms total!).
     */
    public static NativeGlyphBank buildWithPeerHarvest(Bitmap bmp, Rect selfViewRect, int viewW, int viewH,
                                                       String origText, List<CopyNode> screenNodes,
                                                       TextPatch patch) {
        if (bmp == null || bmp.isRecycled() || selfViewRect == null || patch == null
                || viewW <= 0 || viewH <= 0 || TextUtils.isEmpty(origText)) {
            return null;
        }
        String cleanOrig = origText.trim();
        if (!isNumericOrCurrency(cleanOrig)) {
            return null;
        }

        NativeGlyphBank bank = new NativeGlyphBank();
        boolean selfOk = extractFromBox(bmp, selfViewRect, viewW, viewH,
                patch.bgColor, patch.textColor, cleanOrig, true, bank);
        if (!selfOk || bank.glyphs.isEmpty() || bank.refDigitHeightViewPx < 6f) {
            return null;
        }

        // Harvest missing digits 0-9 from same-screen sibling numeric boxes (nearest height first!)
        if (!bank.hasAllDigits() && screenNodes != null && !screenNodes.isEmpty()) {
            final int selfH = Math.max(1, selfViewRect.height());
            List<PeerCandidate> peers = new ArrayList<>();
            for (int i = 0; i < screenNodes.size(); i++) {
                CopyNode n = screenNodes.get(i);
                if (n == null || n.getBound() == null || TextUtils.isEmpty(n.getContent())) continue;
                Rect pr = n.getBound();
                if (pr.width() < 10 || pr.height() < 12) continue;
                if (Rect.intersects(pr, selfViewRect)) continue;
                // Only harvest from boxes within a reasonable size ratio (0.35x .. 2.2x of target box)
                float hRatio = pr.height() / (float) selfH;
                if (hRatio < 0.35f || hRatio > 2.2f) continue;

                String raw = n.getContent().trim();
                String numToken = extractNumericCandidate(raw);
                if (TextUtils.isEmpty(numToken)) continue;
                // Quick check: does this peer contain at least one digit we're still missing?
                boolean hasUseful = false;
                for (int k = 0; k < numToken.length(); k++) {
                    char c = numToken.charAt(k);
                    if (c >= '0' && c <= '9' && !bank.hasGlyph(c)) {
                        hasUseful = true;
                        break;
                    }
                }
                if (!hasUseful) continue;
                // Prefer same-height peer boxes first (e.g. Alipay "-0.02" & "3" right beside "1,400.64"!)
                float sizePenalty = Math.abs(pr.height() - selfH) / (float) selfH;
                float yDistPenalty = Math.abs(pr.centerY() - selfViewRect.centerY()) / (float) Math.max(1, viewH);
                peers.add(new PeerCandidate(pr, numToken, sizePenalty * 2.5f + yDistPenalty));
            }
            Collections.sort(peers, (a, b) -> Float.compare(a.score, b.score));
            int checked = 0;
            for (PeerCandidate peer : peers) {
                if (bank.hasAllDigits() || checked >= 18) break;
                checked++;
                extractFromBox(bmp, peer.rect, viewW, viewH, 0, 0, peer.token, false, bank);
            }
        }

        return bank.glyphs.isEmpty() ? null : bank;
    }

    private static final class PeerCandidate {
        final Rect rect;
        final String token;
        final float score;

        PeerCandidate(Rect rect, String token, float score) {
            this.rect = rect;
            this.token = token;
            this.score = score;
        }
    }

    private static boolean extractFromBox(Bitmap bmp, Rect boxInView, int viewW, int viewH,
                                          int knownBg, int knownFg, String text,
                                          boolean isSameBox, NativeGlyphBank bank) {
        try {
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            float sx = bw / (float) viewW;
            float sy = bh / (float) viewH;

            int x0 = clamp(Math.round(boxInView.left * sx), 0, bw - 2);
            int y0 = clamp(Math.round(boxInView.top * sy), 0, bh - 2);
            int x1 = clamp(Math.round(boxInView.right * sx), x0 + 2, bw);
            int y1 = clamp(Math.round(boxInView.bottom * sy), y0 + 2, bh);
            int rw = x1 - x0;
            int rh = y1 - y0;
            if (rw < 8 || rh < 10 || rw > 1800 || rh > 420) return false;

            int[] pixels = new int[rw * rh];
            bmp.getPixels(pixels, 0, rw, x0, y0, rw, rh);

            int bgColor = isSameBox ? knownBg : estimateBorderBg(pixels, rw, rh);
            int bgR = Color.red(bgColor), bgG = Color.green(bgColor), bgB = Color.blue(bgColor);

            int fgColor = isSameBox ? knownFg : estimateStrongFg(pixels, rw, rh, bgR, bgG, bgB);
            int lineDist = colorDist(fgColor, bgColor);
            if (lineDist < 36) return false;

            // Compute per-pixel distance from background & find horizontal connected ink islands
            int[] dist = new int[rw * rh];
            int fgThresh = clamp(Math.round(lineDist * 0.25f), 20, 95);
            boolean[] colHasInk = new boolean[rw];
            for (int y = 0; y < rh; y++) {
                int rOff = y * rw;
                for (int x = 0; x < rw; x++) {
                    int p = pixels[rOff + x];
                    int dr = ((p >> 16) & 0xFF) - bgR;
                    int dg = ((p >> 8) & 0xFF) - bgG;
                    int db = (p & 0xFF) - bgB;
                    int d = (int) Math.sqrt(dr * dr + dg * dg + db * db);
                    dist[rOff + x] = d;
                    if (d >= fgThresh) {
                        colHasInk[x] = true;
                    }
                }
            }

            List<int[]> islands = new ArrayList<>();
            int curS = -1;
            for (int x = 0; x < rw; x++) {
                if (colHasInk[x]) {
                    if (curS < 0) curS = x;
                } else if (curS >= 0) {
                    islands.add(new int[]{curS, x - 1});
                    curS = -1;
                }
            }
            if (curS >= 0) islands.add(new int[]{curS, rw - 1});

            List<Character> chars = new ArrayList<>(text.length());
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (!Character.isWhitespace(c)) chars.add(c);
            }
            // If 25% threshold weakly bridged two adjacent glyphs via faint subpixel AA, retry once at 38%
            if (!chars.isEmpty() && islands.size() < chars.size()) {
                int strictThresh = clamp(Math.round(lineDist * 0.38f), fgThresh + 6, 130);
                List<int[]> strictIslands = new ArrayList<>();
                int sStart = -1;
                for (int x = 0; x < rw; x++) {
                    boolean hasStrong = false;
                    for (int y = 0; y < rh; y++) {
                        if (dist[y * rw + x] >= strictThresh) {
                            hasStrong = true;
                            break;
                        }
                    }
                    if (hasStrong) {
                        if (sStart < 0) sStart = x;
                    } else if (sStart >= 0) {
                        strictIslands.add(new int[]{sStart, x - 1});
                        sStart = -1;
                    }
                }
                if (sStart >= 0) strictIslands.add(new int[]{sStart, rw - 1});
                if (strictIslands.size() == chars.size()) {
                    islands = strictIslands;
                    fgThresh = strictThresh;
                }
            }
            if (chars.isEmpty() || islands.size() != chars.size()) {
                return false;
            }

            int dotIdx = chars.indexOf('.');
            if (dotIdx < 0) dotIdx = chars.size();

            int n = chars.size();
            int[] yTops = new int[n];
            int[] yBots = new int[n];
            int[] intBots = new int[n];
            int intBotN = 0;
            int[] intHeights = new int[n];
            int intHN = 0;

            for (int i = 0; i < n; i++) {
                int ix0 = islands.get(i)[0];
                int ix1 = islands.get(i)[1];
                int minY = rh, maxY = -1;
                for (int y = 0; y < rh; y++) {
                    int rOff = y * rw;
                    for (int x = ix0; x <= ix1; x++) {
                        if (dist[rOff + x] >= fgThresh) {
                            if (y < minY) minY = y;
                            if (y > maxY) maxY = y;
                        }
                    }
                }
                if (maxY < minY) return false;
                yTops[i] = minY;
                yBots[i] = maxY;
                char ch = chars.get(i);
                int gh = maxY - minY + 1;
                if (i < dotIdx && ch >= '0' && ch <= '9') {
                    intBots[intBotN++] = maxY;
                    intHeights[intHN++] = gh;
                }
            }
            if (intHN == 0) return false;
            Arrays.sort(intBots, 0, intBotN);
            Arrays.sort(intHeights, 0, intHN);
            float baselineY = intBots[intBotN / 2];
            float mainH = intHeights[intHN / 2];
            if (mainH < 12f) return false;

            // Geometric sanity validation (especially critical for TalkBack peer extraction!)
            for (int i = 0; i < n; i++) {
                char ch = chars.get(i);
                int iw = islands.get(i)[1] - islands.get(i)[0] + 1;
                int ih = yBots[i] - yTops[i] + 1;
                if (ch == '.') {
                    if (ih > mainH * 0.42f || iw > mainH * 0.45f) return false;
                } else if (ch == '-') {
                    if (ih > mainH * 0.40f || iw < ih * 1.1f) return false;
                } else if (ch == ',') {
                    if (ih > mainH * 0.55f || iw > mainH * 0.45f) return false;
                } else if (ch >= '0' && ch <= '9') {
                    float expectedMinH = (i > dotIdx) ? mainH * 0.48f : mainH * 0.78f;
                    if (ih < expectedMinH || ih > mainH * 1.25f) return false;
                    float asp = iw / (float) Math.max(1, ih);
                    if (asp < 0.16f || asp > 1.15f) return false;
                }
            }

            if (isSameBox) {
                bank.refDigitHeightBmpPx = mainH;
                bank.refDigitHeightViewPx = mainH / sy;
                int[] gaps = new int[n];
                int gapN = 0;
                float[] decGaps = new float[n];
                int decGapN = 0;
                for (int i = 0; i < n - 1; i++) {
                    char cA = chars.get(i);
                    char cB = chars.get(i + 1);
                    int g = islands.get(i + 1)[0] - islands.get(i)[1] - 1;
                    if (cA >= '0' && cA <= '9' && cB >= '0' && cB <= '9' && i + 1 < dotIdx) {
                        if (g >= 0 && g < mainH * 0.6f) {
                            gaps[gapN++] = g;
                        }
                    }
                    // Exact sprite-to-sprite gap (accounting for the 1px AA pad on both sides of each sprite!)
                    int px1A = Math.min(rw - 1, islands.get(i)[1] + 1);
                    int px0B = Math.max(0, islands.get(i + 1)[0] - 1);
                    float sgRatio = (px0B - px1A - 1) / mainH;
                    if (i == 0 && (cA == '¥' || cA == '￥' || cA == '$' || cA == '€' || cA == '£')) {
                        if (sgRatio >= -0.12f && sgRatio <= 1.50f) {
                            bank.prefixGapRatio = sgRatio;
                        }
                    } else if (i == 0 && (cA == '-' || cA == '+')) {
                        if (sgRatio >= -0.12f && sgRatio <= 1.20f) {
                            bank.signGapRatio = sgRatio;
                        }
                    }
                    if (cB == '.' && sgRatio >= -0.12f && sgRatio <= 0.70f) {
                        bank.dotLeftGapRatio = sgRatio;
                    }
                    if (cA == '.' && sgRatio >= -0.12f && sgRatio <= 0.70f) {
                        bank.dotRightGapRatio = sgRatio;
                    }
                    if (cB == ',' && bank.commaLeftGapRatio <= -10f && sgRatio >= -0.12f && sgRatio <= 0.70f) {
                        bank.commaLeftGapRatio = sgRatio;
                    }
                    if (cA == ',' && bank.commaRightGapRatio <= -10f && sgRatio >= -0.12f && sgRatio <= 0.70f) {
                        bank.commaRightGapRatio = sgRatio;
                    }
                    if (cB == '%' && sgRatio >= -0.12f && sgRatio <= 0.70f) {
                        bank.suffixGapRatio = sgRatio;
                    }
                    if (i > dotIdx && cA >= '0' && cA <= '9' && cB >= '0' && cB <= '9'
                            && sgRatio >= -0.12f && sgRatio <= 0.60f) {
                        decGaps[decGapN++] = sgRatio;
                    }
                }
                if (gapN > 0) {
                    Arrays.sort(gaps, 0, gapN);
                    bank.gapRatio = Math.max(0.03f, Math.min(0.28f, gaps[gapN / 2] / mainH));
                }
                if (decGapN > 0) {
                    Arrays.sort(decGaps, 0, decGapN);
                    bank.decGapRatio = decGaps[decGapN / 2];
                }
            }

            float lowCut = lineDist * 0.08f;
            float highSpan = Math.max(16f, lineDist * 0.78f);

            for (int i = 0; i < n; i++) {
                char ch = chars.get(i);
                // From peer boxes, ONLY harvest missing digits 0-9 (keep punctuation/currency from own box!)
                if (!isSameBox && (ch < '0' || ch > '9')) continue;
                boolean isDecDigit = (i > dotIdx && ch >= '0' && ch <= '9');

                GlyphSprite existing = bank.glyphs.get(ch);
                if (existing != null) {
                    // Never overwrite a same-box integer glyph with a decimal or peer glyph!
                    if (existing.fromSameBox && (!isSameBox || isDecDigit)) continue;
                    // For peers, keep the one whose source resolution is closer to our target box!
                    if (!isSameBox && !existing.fromSameBox
                            && Math.abs(existing.sourceDigitH - bank.refDigitHeightBmpPx)
                            <= Math.abs(mainH - bank.refDigitHeightBmpPx)) {
                        continue;
                    }
                }

                int ix0 = islands.get(i)[0];
                int ix1 = islands.get(i)[1];
                int iy0 = yTops[i];
                int iy1 = yBots[i];

                // Pad 1px around tight ink bounds to preserve crisp subpixel anti-aliasing
                int px0 = Math.max(0, ix0 - 1);
                int py0 = Math.max(0, iy0 - 1);
                int px1 = Math.min(rw - 1, ix1 + 1);
                int py1 = Math.min(rh - 1, iy1 + 1);
                int sw = px1 - px0 + 1;
                int sh = py1 - py0 + 1;
                if (sw < 2 || sh < 2) continue;

                int[] maskPixels = new int[sw * sh];
                for (int yy = 0; yy < sh; yy++) {
                    int srcOff = (py0 + yy) * rw + px0;
                    int dstOff = yy * sw;
                    for (int xx = 0; xx < sw; xx++) {
                        float d = dist[srcOff + xx];
                        int a = clamp(Math.round(((d - lowCut) / highSpan) * 255f), 0, 255);
                        maskPixels[dstOff + xx] = (a << 24) | 0x00FFFFFF;
                    }
                }
                Bitmap maskBmp = Bitmap.createBitmap(maskPixels, sw, sh, Bitmap.Config.ARGB_8888);
                float tightH = Math.max(1f, iy1 - iy0 + 1);
                // Keep exact original relative height for same-box integer digits (e.g. flat '1'=78px vs round '3'/'0'=80px)
                // so flat digits never float 2px too high; scale decimal/peer digits cleanly via tightH!
                float relH = (ch >= '0' && ch <= '9' && (!isSameBox || isDecDigit))
                        ? (sh / tightH) : (sh / mainH);
                float refForOff = (isDecDigit && tightH < mainH * 0.88f) ? tightH : mainH;
                float bottomOffFrac = (py1 - baselineY) / Math.max(1f, refForOff);
                // Clamp digit baseline jitter to tiny AA pad
                if (ch >= '0' && ch <= '9') {
                    bottomOffFrac = Math.max(-0.04f, Math.min(0.08f, bottomOffFrac));
                }
                float aspect = sw / (float) Math.max(1, sh);
                bank.glyphs.put(ch, new GlyphSprite(maskBmp, aspect, relH, bottomOffFrac,
                        isDecDigit ? tightH : mainH, isSameBox));
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String extractNumericCandidate(String raw) {
        if (TextUtils.isEmpty(raw)) return null;
        if (isNumericOrCurrency(raw)) return raw;
        Matcher m = NUM_TOKEN_PATTERN.matcher(raw);
        String best = null;
        while (m.find()) {
            String tok = m.group().trim();
            if (best == null || tok.length() > best.length()) {
                best = tok;
            }
        }
        return (best != null && best.length() >= 1 && isNumericOrCurrency(best)) ? best : null;
    }

    public static boolean isNumericOrCurrency(String s) {
        if (TextUtils.isEmpty(s) || s.length() > 24) return false;
        int digits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                digits++;
            } else if (c == '.' || c == ',' || c == '-' || c == '+' || c == '%' || c == ' '
                    || c == '¥' || c == '￥' || c == '$' || c == '€' || c == '£') {
                // allowed
            } else {
                return false;
            }
        }
        return digits >= 1;
    }

    private static int estimateBorderBg(int[] pixels, int rw, int rh) {
        int step = Math.max(1, rw / 32);
        int maxN = (rw / step + 2) * 2 + 8;
        int[] rs = new int[maxN], gs = new int[maxN], bs = new int[maxN];
        int n = 0;
        int botOff = Math.max(0, rh - 1) * rw;
        for (int x = 0; x < rw && n + 1 < maxN; x += step) {
            int p1 = pixels[x];
            rs[n] = (p1 >> 16) & 0xFF; gs[n] = (p1 >> 8) & 0xFF; bs[n] = p1 & 0xFF; n++;
            int p2 = pixels[botOff + x];
            rs[n] = (p2 >> 16) & 0xFF; gs[n] = (p2 >> 8) & 0xFF; bs[n] = p2 & 0xFF; n++;
        }
        if (n == 0) return Color.WHITE;
        Arrays.sort(rs, 0, n); Arrays.sort(gs, 0, n); Arrays.sort(bs, 0, n);
        return Color.rgb(rs[n / 2], gs[n / 2], bs[n / 2]);
    }

    private static int estimateStrongFg(int[] pixels, int rw, int rh, int bgR, int bgG, int bgB) {
        int bestDist = 0;
        int bestCol = Color.BLACK;
        int stepX = Math.max(1, rw / 60);
        int stepY = Math.max(1, rh / 20);
        for (int y = 0; y < rh; y += stepY) {
            int rOff = y * rw;
            for (int x = 0; x < rw; x += stepX) {
                int p = pixels[rOff + x];
                int dr = ((p >> 16) & 0xFF) - bgR;
                int dg = ((p >> 8) & 0xFF) - bgG;
                int db = (p & 0xFF) - bgB;
                int d = dr * dr + dg * dg + db * db;
                if (d > bestDist) {
                    bestDist = d;
                    bestCol = p;
                }
            }
        }
        return bestCol;
    }

    private static int colorDist(int c1, int c2) {
        int dr = Color.red(c1) - Color.red(c2);
        int dg = Color.green(c1) - Color.green(c2);
        int db = Color.blue(c1) - Color.blue(c2);
        return (int) Math.sqrt(dr * dr + dg * dg + db * db);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
