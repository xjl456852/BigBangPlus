package com.forfan.bigbang.ocr;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import com.forfan.bigbang.BigBangApp;
import com.forfan.bigbang.BuildConfig;
import com.forfan.bigbang.copy.CopyNode;
import com.forfan.bigbang.util.ConstantUtil;
import com.shang.commonjar.contentProvider.SPHelper;

import org.opencv.core.Point;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.hzkitty.RapidOCR;
import io.github.hzkitty.entity.OcrConfig;
import io.github.hzkitty.entity.OcrResult;
import io.github.hzkitty.entity.RecResult;

/**
 * Pure 16KB-Native Single-APK Offline OCR Engine powered by PaddleOCR PP-OCRv6_medium
 * on ONNX Runtime 1.24.3 (ARM64 KleidiAI) + OpenCV 4.12.0.
 *
 * - 100% 16 KB ELF page-size compliant for Android 15-17 (zero compatibility warnings).
 * - Two user-switchable speed/precision presets:
 *     0 (Default): 高清均衡模式 (det limitSideLen=960, 6 threads, recBatch=12)
 *     1 (Fast):    极速识图模式 (det limitSideLen=640, 6 threads, recBatch=12, ~2x faster)
 * - Supports both full-text extraction AND screen-mapped CopyNode bounding boxes for Global Copy fallback!
 */
public final class OfflineOcrEngine {
    private static final String TAG = "OfflineOcrEngine";
    private static final int MAX_DIMENSION_PX = 1600;

    private static final String ASSET_V6_DET = "ppocrv6/PP-OCRv6_det.onnx";
    private static final String ASSET_V6_REC = "ppocrv6/PP-OCRv6_rec.onnx";
    private static final String ASSET_V6_KEYS = "ppocrv6/ppocrv6_keys.txt";

    public static final int MODE_BALANCED_960 = 0;
    public static final int MODE_FAST_640 = 1;

    public interface Callback {
        void onSuccess(String recognizedText);
        void onError(Throwable throwable);
    }

    public interface BoxCallback {
        void onSuccess(ArrayList<CopyNode> nodes, String fullText);
        void onError(Throwable throwable);
    }

    public static final class OcrStats {
        public volatile long lastElapsedMs = 0L;
        public volatile long lastDetMs = 0L;
        public volatile long lastRecMs = 0L;
        public volatile int lastCharCount = 0;
        public volatile String engineName = "PP-OCRv6_medium（流畅 768px · 50语言离线）";
    }

    public static final OcrStats STATS = new OcrStats();

    private static volatile RapidOCR sPaddleOcr;
    private static volatile int sLoadedMode = -1;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService OCR_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BigBang-PPOCRv6-Engine");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });

    private OfflineOcrEngine() {
    }

    public static int getSelectedMode() {
        try {
            return SPHelper.getInt(ConstantUtil.OCR_ENGINE_PREF, MODE_FAST_640);
        } catch (Throwable ignored) {
            return MODE_FAST_640;
        }
    }

    public static void setSelectedMode(int mode) {
        try {
            SPHelper.save(ConstantUtil.OCR_ENGINE_PREF, mode);
        } catch (Throwable ignored) {
        }
        STATS.engineName = getModeDisplayName(mode);
        // Recreate RapidOCR session lazily on next OCR call with the new resolution preset
        synchronized (OfflineOcrEngine.class) {
            if (sLoadedMode != mode) {
                sPaddleOcr = null;
                sLoadedMode = -1;
            }
        }
    }

    public static String getModeDisplayName(int mode) {
        return (mode == MODE_FAST_640)
                ? "PP-OCRv6_medium（流畅 768px · 50语言离线）"
                : "PP-OCRv6_medium（超清 1088px · 50语言离线）";
    }

    private static File ensureAssetExtracted(Context context, String assetPath, String outName, long minBytes) throws IOException {
        File dir = new File(context.getFilesDir(), "ppocrv6");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        File outFile = new File(dir, outName);
        if (outFile.exists() && outFile.length() >= minBytes) {
            return outFile;
        }
        File tmp = new File(dir, outName + ".tmp");
        try (InputStream is = context.getAssets().open(assetPath);
             FileOutputStream fos = new FileOutputStream(tmp)) {
            byte[] buf = new byte[65536];
            int len;
            while ((len = is.read(buf)) != -1) {
                fos.write(buf, 0, len);
            }
            fos.flush();
        }
        if (outFile.exists()) {
            outFile.delete();
        }
        if (!tmp.renameTo(outFile)) {
            throw new IOException("无法重命名模型文件: " + outName);
        }
        return outFile;
    }

    private static RapidOCR getPaddleOcr(Context context) throws Exception {
        int desiredMode = getSelectedMode();
        if (sPaddleOcr == null || sLoadedMode != desiredMode) {
            synchronized (OfflineOcrEngine.class) {
                if (sPaddleOcr == null || sLoadedMode != desiredMode) {
                    Context appCtx = context.getApplicationContext();
                    File detFile = ensureAssetExtracted(appCtx, ASSET_V6_DET,
                            BuildConfig.OCR_MODEL_TIER + "_det.onnx", BuildConfig.OCR_DET_MIN_BYTES);
                    File recFile = ensureAssetExtracted(appCtx, ASSET_V6_REC,
                            BuildConfig.OCR_MODEL_TIER + "_rec.onnx", BuildConfig.OCR_REC_MIN_BYTES);
                    File keysFile = ensureAssetExtracted(appCtx, ASSET_V6_KEYS,
                            "ppocrv6_keys.txt", 80_000L);

                    int limitSide = (desiredMode == MODE_FAST_640) ? 768 : 1088;
                    int threads = Math.max(4, Math.min(6, Runtime.getRuntime().availableProcessors() - 2));

                    OcrConfig config = new OcrConfig();
                    OcrConfig.GlobalConfig g = config.getGlobal();
                    g.setUseDet(true);
                    g.setUseCls(false); // Upright screenshots -> ~2x faster
                    g.setUseRec(true);
                    g.setPrintVerbose(false);
                    g.setTextScore(0.48f);
                    g.setMaxSideLen(MAX_DIMENSION_PX);
                    g.setIntraOpNumThreads(threads);
                    g.setInterOpNumThreads(1);

                    // PP-OCRv6_medium_det balanced for crisp phone UI lines while rejecting faint background watermarks
                    OcrConfig.DetConfig det = config.getDet();
                    det.setModelPath(detFile.getAbsolutePath());
                    det.setIntraOpNumThreads(threads);
                    det.setInterOpNumThreads(1);
                    det.setLimitType("max");
                    det.setLimitSideLen(limitSide);
                    det.setThresh(0.24f);
                    det.setBoxThresh(0.46f);
                    det.setUnclipRatio(1.55f);
                    det.setMaxCandidates(3000);

                    // Official PP-OCRv6_medium_rec inference.yml parameters
                    OcrConfig.RecConfig rec = config.getRec();
                    rec.setModelPath(recFile.getAbsolutePath());
                    rec.setRecKeysPath(keysFile.getAbsolutePath());
                    rec.setRecImgShape(new int[]{3, 48, 320});
                    rec.setIntraOpNumThreads(threads);
                    rec.setInterOpNumThreads(1);
                    rec.setRecBatchNum(12);

                    STATS.engineName = getModeDisplayName(desiredMode);
                    sPaddleOcr = RapidOCR.create(appCtx, config);
                    sLoadedMode = desiredMode;
                }
            }
        }
        return sPaddleOcr;
    }

    public static void release() {
        // Keep RapidOCR warm while app process is alive; OS reclaims cleanly on process exit
    }

    public static void recognizeBitmap(Bitmap bitmap, Callback callback) {
        recognizeBitmap(bitmap, false, callback);
    }

    public static void recognizeBitmap(Bitmap bitmap, boolean enhanceContrast, Callback callback) {
        if (bitmap == null || bitmap.isRecycled()) {
            postError(callback, new IllegalArgumentException("无法读取截图数据"));
            return;
        }
        final long startMs = SystemClock.elapsedRealtime();
        OCR_EXECUTOR.execute(() -> {
            Bitmap prepared = null;
            boolean ownsPrepared = false;
            try {
                prepared = prepareBitmap(bitmap, enhanceContrast);
                ownsPrepared = (prepared != bitmap);
                OcrResult result = runPaddle(BigBangApp.getInstance(), prepared, startMs);
                String text = formatPaddleResult(result, prepared);
                if (ownsPrepared && prepared != null && !prepared.isRecycled()) {
                    prepared.recycle();
                }
                if (TextUtils.isEmpty(text)) {
                    postError(callback, new IllegalStateException("未识别到文字内容"));
                } else {
                    postSuccess(callback, text);
                }
            } catch (Throwable e) {
                Log.e(TAG, "OCR bitmap failed", e);
                if (ownsPrepared && prepared != null && !prepared.isRecycled()) {
                    prepared.recycle();
                }
                postError(callback, e);
            }
        });
    }

    /**
     * Runs PP-OCRv6_medium and maps every detected text line's bounding box back to the original
     * screen pixel dimensions (used as Tier-3 Global Copy fallback for un-inspectable screens!).
     */
    public static void recognizeBitmapWithBoxes(Bitmap bitmap, int screenW, int screenH, BoxCallback callback) {
        if (bitmap == null || bitmap.isRecycled()) {
            if (callback != null) MAIN_HANDLER.post(() -> callback.onError(new IllegalArgumentException("无法读取截图数据")));
            return;
        }
        final int origW = bitmap.getWidth();
        final int origH = bitmap.getHeight();
        final long startMs = SystemClock.elapsedRealtime();
        OCR_EXECUTOR.execute(() -> {
            Bitmap prepared = null;
            boolean ownsPrepared = false;
            try {
                prepared = prepareBitmap(bitmap, false);
                ownsPrepared = (prepared != bitmap);
                int prepW = prepared.getWidth();
                int prepH = prepared.getHeight();
                float scaleX = (screenW > 0 ? screenW : origW) / (float) Math.max(1, prepW);
                float scaleY = (screenH > 0 ? screenH : origH) / (float) Math.max(1, prepH);

                OcrResult result = runPaddle(BigBangApp.getInstance(), prepared, startMs);
                String fullText = formatPaddleResult(result, prepared);
                ArrayList<CopyNode> nodes = extractScaledNodes(result, prepared, scaleX, scaleY);

                if (ownsPrepared && !prepared.isRecycled()) {
                    prepared.recycle();
                }
                if (nodes.isEmpty()) {
                    if (callback != null) MAIN_HANDLER.post(() -> callback.onError(new IllegalStateException("未识别到文字区域")));
                } else {
                    if (callback != null) MAIN_HANDLER.post(() -> callback.onSuccess(nodes, fullText));
                }
            } catch (Throwable e) {
                if (ownsPrepared && prepared != null && !prepared.isRecycled()) {
                    prepared.recycle();
                }
                if (callback != null) MAIN_HANDLER.post(() -> callback.onError(e));
            }
        });
    }

    /**
     * Synchronous file OCR executed on the dedicated single-threaded OCR_EXECUTOR
     * so ONNX Runtime / RapidOCR sessions remain strictly thread-safe during continuous scrolling.
     */
    public static String recognizeFileSync(String filePath) throws Exception {
        if (TextUtils.isEmpty(filePath) || !new File(filePath).exists()) {
            return "";
        }
        final long startMs = SystemClock.elapsedRealtime();
        return OCR_EXECUTOR.submit(() -> {
            Bitmap decoded = null;
            Bitmap prepared = null;
            try {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(filePath, bounds);

                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, MAX_DIMENSION_PX);
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                decoded = BitmapFactory.decodeFile(filePath, opts);
                if (decoded == null) {
                    return "";
                }
                prepared = prepareBitmap(decoded, false);
                if (prepared != decoded) {
                    decoded.recycle();
                    decoded = null;
                }
                OcrResult result = runPaddle(BigBangApp.getInstance(), prepared, startMs);
                return formatPaddleResult(result, prepared);
            } finally {
                if (prepared != null && !prepared.isRecycled()) prepared.recycle();
                if (decoded != null && !decoded.isRecycled()) decoded.recycle();
            }
        }).get();
    }

    public static void recognizeFile(String filePath, Callback callback) {
        recognizeFile(filePath, false, callback);
    }

    public static void recognizeFile(String filePath, boolean enhanceContrast, Callback callback) {
        if (TextUtils.isEmpty(filePath) || !new File(filePath).exists()) {
            postError(callback, new IllegalArgumentException("图片文件不存在"));
            return;
        }
        final long startMs = SystemClock.elapsedRealtime();
        OCR_EXECUTOR.execute(() -> {
            Bitmap decoded = null;
            Bitmap prepared = null;
            try {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(filePath, bounds);

                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, MAX_DIMENSION_PX);
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                decoded = BitmapFactory.decodeFile(filePath, opts);
                if (decoded == null) {
                    postError(callback, new IOException("无法解码图片文件"));
                    return;
                }
                prepared = prepareBitmap(decoded, enhanceContrast);
                if (prepared != decoded) {
                    decoded.recycle();
                    decoded = null;
                }
                OcrResult result = runPaddle(BigBangApp.getInstance(), prepared, startMs);
                String text = formatPaddleResult(result, prepared);
                if (prepared != null && !prepared.isRecycled()) prepared.recycle();
                if (TextUtils.isEmpty(text)) {
                    postError(callback, new IllegalStateException("未识别到文字内容"));
                } else {
                    postSuccess(callback, text);
                }
            } catch (Throwable e) {
                if (prepared != null && !prepared.isRecycled()) prepared.recycle();
                if (decoded != null && !decoded.isRecycled()) decoded.recycle();
                postError(callback, e);
            }
        });
    }

    public static void recognizeUri(Context context, Uri uri, Callback callback) {
        if (context == null || uri == null) {
            postError(callback, new IllegalArgumentException("无效的图片地址"));
            return;
        }
        final long startMs = SystemClock.elapsedRealtime();
        OCR_EXECUTOR.execute(() -> {
            Bitmap decoded = null;
            Bitmap prepared = null;
            try {
                try (InputStream is = context.getContentResolver().openInputStream(uri)) {
                    decoded = BitmapFactory.decodeStream(is);
                    if (decoded == null) {
                        postError(callback, new IOException("无法读取图片内容"));
                        return;
                    }
                    prepared = prepareBitmap(decoded, false);
                    if (prepared != decoded) {
                        decoded.recycle();
                        decoded = null;
                    }
                    OcrResult result = runPaddle(context, prepared, startMs);
                    String text = formatPaddleResult(result, prepared);
                    if (prepared != null && !prepared.isRecycled()) prepared.recycle();
                    if (TextUtils.isEmpty(text)) {
                        postError(callback, new IllegalStateException("未识别到文字内容"));
                    } else {
                        postSuccess(callback, text);
                    }
                }
            } catch (Throwable e) {
                if (prepared != null && !prepared.isRecycled()) prepared.recycle();
                if (decoded != null && !decoded.isRecycled()) decoded.recycle();
                postError(callback, e);
            }
        });
    }

    private static OcrResult runPaddle(Context context, Bitmap bitmap, long startMs) throws Exception {
        RapidOCR paddle = getPaddleOcr(context);
        OcrResult result = paddle.run(bitmap);
        STATS.lastElapsedMs = SystemClock.elapsedRealtime() - startMs;
        STATS.lastDetMs = Math.round(result.getDetTime() * 1000.0);
        STATS.lastRecMs = Math.round(result.getRecTime() * 1000.0);
        String text = formatPaddleResult(result, bitmap);
        STATS.lastCharCount = text.length();
        return result;
    }

    /**
     * Rejects diagonal enterprise background watermarks (e.g., 15°-45° tilted employee name/ID tiles)
     * and ultra-low-contrast faint watermarks while preserving normal UI text & pale grey subtitles.
     */
    private static boolean isWatermarkBox(Bitmap prepared, Point[] pts) {
        if (pts == null || pts.length < 4) return false;
        // 1. Check longest edge orientation — real UI text on phones is horizontal (<= 9°) or vertical (>= 81°)
        double bestLenSq = -1.0;
        double bestDx = 1.0;
        double bestDy = 0.0;
        for (int i = 0; i < 4; i++) {
            Point a = pts[i];
            Point b = pts[(i + 1) % 4];
            double dx = b.x - a.x;
            double dy = b.y - a.y;
            double lenSq = dx * dx + dy * dy;
            if (lenSq > bestLenSq) {
                bestLenSq = lenSq;
                bestDx = dx;
                bestDy = dy;
            }
        }
        if (bestLenSq > 225.0) { // Only check tilt on boxes > 15px long
            double angle = Math.abs(Math.toDegrees(Math.atan2(bestDy, bestDx)));
            if (angle > 90.0) angle = 180.0 - angle;
            if (angle > 9.5 && angle < 80.5) {
                return true;
            }
        }
        // 2. Check pixel luminance contrast inside box — faint watermarks have < 36 contrast,
        //    whereas real chat bubbles & WeChat grey subtitles have >= 55..240 contrast.
        if (prepared != null && !prepared.isRecycled()) {
            int bw = prepared.getWidth();
            int bh = prepared.getHeight();
            int x0 = Math.max(0, Math.min(bw - 1, (int) Math.round(leftX(pts))));
            int y0 = Math.max(0, Math.min(bh - 1, (int) Math.round(topY(pts))));
            int x1 = Math.max(x0 + 1, Math.min(bw, (int) Math.round(rightX(pts))));
            int y1 = Math.max(y0 + 1, Math.min(bh, (int) Math.round(bottomY(pts))));
            int spanX = x1 - x0;
            int spanY = y1 - y0;
            if (spanX >= 6 && spanY >= 6) {
                int cols = 10;
                int rows = 4;
                int[] lums = new int[cols * rows];
                int idx = 0;
                for (int r = 0; r < rows; r++) {
                    int py = Math.min(bh - 1, y0 + ((r * 2 + 1) * spanY) / (rows * 2));
                    for (int c = 0; c < cols; c++) {
                        int px = Math.min(bw - 1, x0 + ((c * 2 + 1) * spanX) / (cols * 2));
                        int pixel = prepared.getPixel(px, py);
                        lums[idx++] = (((pixel >> 16) & 0xFF) * 30 + ((pixel >> 8) & 0xFF) * 59 + (pixel & 0xFF) * 11) / 100;
                    }
                }
                Arrays.sort(lums);
                // Robust P90 - P10 contrast (immune to single-pixel border noise)
                int contrast = lums[lums.length - 4] - lums[3];
                if (contrast < 36) {
                    return true;
                }
            }
        }
        return false;
    }

    private static ArrayList<CopyNode> extractScaledNodes(OcrResult result, Bitmap prepared, float scaleX, float scaleY) {
        ArrayList<CopyNode> raw = new ArrayList<>();
        if (result == null || result.getRecRes() == null) return raw;
        for (RecResult item : result.getRecRes()) {
            if (item == null || TextUtils.isEmpty(item.getText())) continue;
            if (item.getConfidence() < 0.48f) continue;
            String text = item.getText().trim();
            if (text.isEmpty()) continue;
            Point[] pts = item.getDtBoxes();
            if (pts == null || pts.length == 0) continue;
            if (isWatermarkBox(prepared, pts)) continue;
            int left = Math.max(0, Math.round((float) leftX(pts) * scaleX) - 3);
            int top = Math.max(0, Math.round((float) topY(pts) * scaleY) - 2);
            int right = Math.round((float) rightX(pts) * scaleX) + 3;
            int bottom = Math.round((float) bottomY(pts) * scaleY) + 2;
            if (right > left + 8 && bottom > top + 8) {
                raw.add(new CopyNode(new Rect(left, top, right, bottom), text));
            }
        }
        return mergeAdjacentLineNodes(raw);
    }

    /**
     * Merges horizontally adjacent fragments on the same visual line (e.g., comma-split WeChat subtitles)
     * into complete full-line boxes while keeping far-apart columns (e.g., title on left + time on right) separate.
     */
    private static ArrayList<CopyNode> mergeAdjacentLineNodes(ArrayList<CopyNode> input) {
        if (input.size() <= 1) return input;
        Collections.sort(input, (a, b) -> {
            Rect ra = a.getBound();
            Rect rb = b.getBound();
            int ca = (ra.top + ra.bottom) / 2;
            int cb = (rb.top + rb.bottom) / 2;
            int tol = Math.max(14, Math.min(ra.height(), rb.height()) / 2);
            if (Math.abs(ca - cb) > tol) {
                return Integer.compare(ca, cb);
            }
            return Integer.compare(ra.left, rb.left);
        });

        ArrayList<CopyNode> merged = new ArrayList<>();
        for (CopyNode cur : input) {
            if (merged.isEmpty()) {
                merged.add(cur);
                continue;
            }
            CopyNode prev = merged.get(merged.size() - 1);
            Rect pr = prev.getBound();
            Rect cr = cur.getBound();
            int prevCenterY = (pr.top + pr.bottom) / 2;
            int curCenterY = (cr.top + cr.bottom) / 2;
            int minH = Math.max(14, Math.min(pr.height(), cr.height()));
            int maxH = Math.max(pr.height(), cr.height());
            boolean similarHeight = maxH <= minH * 1.45f;
            boolean sameLine = Math.abs(prevCenterY - curCenterY) <= minH * 0.48f;
            int gap = cr.left - pr.right;
            if (sameLine && similarHeight && gap >= -minH * 0.6f && gap <= minH * 1.15f) {
                Rect combinedRect = new Rect(
                        Math.min(pr.left, cr.left),
                        Math.min(pr.top, cr.top),
                        Math.max(pr.right, cr.right),
                        Math.max(pr.bottom, cr.bottom));
                String pText = prev.getContent();
                String cText = cur.getContent();
                String joiner = (!pText.isEmpty() && !cText.isEmpty()
                        && isAsciiLetterOrDigit(pText.charAt(pText.length() - 1))
                        && isAsciiLetterOrDigit(cText.charAt(0))) ? " " : "";
                merged.set(merged.size() - 1, new CopyNode(combinedRect, pText + joiner + cText));
            } else {
                merged.add(cur);
            }
        }
        return merged;
    }

    private static String formatPaddleResult(OcrResult result, Bitmap prepared) {
        if (result == null) return "";
        List<RecResult> items = result.getRecRes();
        if (items == null || items.isEmpty()) {
            return result.getStrRes() == null ? "" : result.getStrRes().trim();
        }
        List<RecResult> sorted = new ArrayList<>();
        for (RecResult item : items) {
            if (item == null || TextUtils.isEmpty(item.getText())) continue;
            if (item.getConfidence() < 0.48f) continue;
            if (isWatermarkBox(prepared, item.getDtBoxes())) continue;
            sorted.add(item);
        }
        Collections.sort(sorted, (a, b) -> {
            double ya = topY(a.getDtBoxes());
            double yb = topY(b.getDtBoxes());
            if (Math.abs(ya - yb) > 22.0) {
                return Double.compare(ya, yb);
            }
            return Double.compare(leftX(a.getDtBoxes()), leftX(b.getDtBoxes()));
        });

        StringBuilder out = new StringBuilder();
        String prevLine = "";
        double prevBottom = -1.0;
        for (RecResult item : sorted) {
            String line = item.getText().trim();
            if (line.isEmpty()) continue;

            double curTop = topY(item.getDtBoxes());
            double curBottom = bottomY(item.getDtBoxes());
            double lineH = Math.max(12.0, curBottom - curTop);

            if (out.length() > 0) {
                boolean bigGap = (prevBottom > 0) && ((curTop - prevBottom) > lineH * 0.9);
                if (bigGap || shouldInsertNewline(prevLine)) {
                    out.append("\n");
                } else if (isAsciiLetterOrDigit(prevLine.charAt(prevLine.length() - 1))
                        && isAsciiLetterOrDigit(line.charAt(0))) {
                    out.append(" ");
                }
            }
            out.append(line);
            prevLine = line;
            prevBottom = curBottom;
        }
        return out.toString().trim();
    }

    private static double topY(Point[] pts) {
        if (pts == null || pts.length == 0) return 0;
        double min = pts[0].y;
        for (int i = 1; i < pts.length; i++) min = Math.min(min, pts[i].y);
        return min;
    }

    private static double bottomY(Point[] pts) {
        if (pts == null || pts.length == 0) return 0;
        double max = pts[0].y;
        for (int i = 1; i < pts.length; i++) max = Math.max(max, pts[i].y);
        return max;
    }

    private static double leftX(Point[] pts) {
        if (pts == null || pts.length == 0) return 0;
        double min = pts[0].x;
        for (int i = 1; i < pts.length; i++) min = Math.min(min, pts[i].x);
        return min;
    }

    private static double rightX(Point[] pts) {
        if (pts == null || pts.length == 0) return 0;
        double max = pts[0].x;
        for (int i = 1; i < pts.length; i++) max = Math.max(max, pts[i].x);
        return max;
    }

    private static Bitmap prepareBitmap(Bitmap src, boolean enhanceContrast) {
        int w = src.getWidth();
        int h = src.getHeight();
        int maxSide = Math.max(w, h);
        Bitmap working = src;
        if (maxSide > MAX_DIMENSION_PX) {
            float scale = (float) MAX_DIMENSION_PX / (float) maxSide;
            int nw = Math.max(1, Math.round(w * scale));
            int nh = Math.max(1, Math.round(h * scale));
            working = Bitmap.createScaledBitmap(src, nw, nh, true);
        }
        if (enhanceContrast) {
            Bitmap boosted = Bitmap.createBitmap(working.getWidth(), working.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(boosted);
            Paint paint = new Paint();
            ColorMatrix cm = new ColorMatrix();
            float contrast = 1.25f;
            float translate = (-0.5f * contrast + 0.5f) * 255f;
            cm.set(new float[]{
                    contrast, 0, 0, 0, translate,
                    0, contrast, 0, 0, translate,
                    0, 0, contrast, 0, translate,
                    0, 0, 0, 1, 0
            });
            paint.setColorFilter(new ColorMatrixColorFilter(cm));
            canvas.drawBitmap(working, 0, 0, paint);
            if (working != src) working.recycle();
            return boosted;
        }
        return working;
    }

    private static int calculateInSampleSize(int width, int height, int maxDim) {
        int sample = 1;
        int maxSide = Math.max(width, height);
        while (maxSide / sample > maxDim * 1.4f) {
            sample *= 2;
        }
        return sample;
    }

    private static boolean shouldInsertNewline(String prev) {
        if (prev.isEmpty()) return false;
        char last = prev.charAt(prev.length() - 1);
        if (last == '。' || last == '！' || last == '？' || last == '；'
                || last == ':' || last == '：' || last == '.' || last == '!' || last == '?') {
            return true;
        }
        return prev.length() <= 14;
    }

    private static boolean isAsciiLetterOrDigit(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    private static void postSuccess(Callback callback, String text) {
        if (callback == null) return;
        MAIN_HANDLER.post(() -> callback.onSuccess(text));
    }

    private static void postError(Callback callback, Throwable error) {
        if (callback == null) return;
        MAIN_HANDLER.post(() -> callback.onError(error));
    }
}
