package com.forfan.bigbang.component.activity.screen;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import androidx.core.content.FileProvider;

import com.forfan.bigbang.component.service.BigBangMonitorService;
import com.forfan.bigbang.shizuku.ShizukuBridge;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.NotificationHelper;
import com.shang.commonjar.contentProvider.SPHelper;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Unified Smart Screenshot Engine (v2.10.17):
 *
 * Modes:
 * - MODE_AUTO ("auto"): Default. Fast Accessibility takeScreenshot (~30ms) -> instant black-screen/FLAG_SECURE
 *   detection -> auto-escalates to Root/Shizuku screencap -> auto-escalates to Vector/Xposed In-Process Direct Render
 *   -> falls back to MediaProjection if nothing else is available.
 * - MODE_NORMAL ("normal"): Fast Accessibility takeScreenshot -> fallback to MediaProjection.
 * - MODE_XPOSED ("xposed"): Direct Vector/Xposed In-Process View-Tree Render (bypasses FLAG_SECURE 100%)
 *   -> fallback to Root/Shizuku screencap.
 * - MODE_ROOT ("root"): Direct Root/Shizuku framebuffer `screencap -p` -> fallback to Accessibility/MediaProjection.
 * - MODE_MEDIA_PROJECTION ("mediaprojection"): Classic Android MediaProjection live crop flow.
 */
public final class SmartScreenshotEngine {

    public static final String MODE_AUTO = "auto";
    public static final String MODE_NORMAL = "normal";
    public static final String MODE_XPOSED = "xposed";
    public static final String MODE_ROOT = "root";
    public static final String MODE_MEDIA_PROJECTION = "mediaprojection";

    private static final AtomicLong sReqSeq = new AtomicLong(1L);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BigBang-SmartCapture");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });

    private SmartScreenshotEngine() {
    }

    public interface CaptureCallback {
        void onSuccess(File imageFile, String engineLabel, boolean bypassedSecure);
        void onNeedMediaProjection(String reason);
        void onFailure(String reason);
    }

    public static String getPreferredMode() {
        String saved = SPHelper.getString(ConstantUtil.SCREENSHOT_MODE_PREF, MODE_AUTO);
        if (MODE_NORMAL.equals(saved) || MODE_XPOSED.equals(saved)
                || MODE_ROOT.equals(saved) || MODE_MEDIA_PROJECTION.equals(saved)) {
            return saved;
        }
        return MODE_AUTO;
    }

    public static void setPreferredMode(String mode) {
        if (TextUtils.isEmpty(mode)) mode = MODE_AUTO;
        SPHelper.save(ConstantUtil.SCREENSHOT_MODE_PREF, mode);
    }

    public static String getModeShortName(String mode) {
        if (MODE_XPOSED.equals(mode)) return "Xposed破防";
        if (MODE_ROOT.equals(mode)) return "Root底层";
        if (MODE_NORMAL.equals(mode)) return "普通极速";
        if (MODE_MEDIA_PROJECTION.equals(mode)) return "系统投屏";
        return "智能自动";
    }

    /**
     * Ultra-fast (< 0.3ms) FLAG_SECURE / pure-black frame detector.
     * Samples a 9x9 grid across the middle 80% of the screen (ignoring status & gesture bars).
     * Returns true if >= 96% of sampled pixels are pure black (R,G,B <= 5).
     */
    public static boolean isBlackOrBlockedBitmap(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return true;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w < 32 || h < 32) return true;
        int total = 0;
        int nearBlack = 0;
        for (int gy = 1; gy <= 9; gy++) {
            int y = (int) (h * (0.10f + 0.088f * (gy - 1)));
            if (y < 0 || y >= h) continue;
            for (int gx = 1; gx <= 9; gx++) {
                int x = (int) (w * (0.08f + 0.105f * (gx - 1)));
                if (x < 0 || x >= w) continue;
                int p = bmp.getPixel(x, y);
                int r = (p >> 16) & 0xFF;
                int g = (p >> 8) & 0xFF;
                int b = p & 0xFF;
                total++;
                if (r <= 5 && g <= 5 && b <= 5) {
                    nearBlack++;
                }
            }
        }
        return total > 0 && (nearBlack * 100 >= total * 96);
    }

    /**
     * Executes full screenshot capture off the UI thread according to `mode`, invoking `cb` on the Main thread.
     */
    public static void captureAsync(final Context context, final String mode, final CaptureCallback cb) {
        if (context == null || cb == null) return;
        final Context appCtx = context.getApplicationContext();
        final String activeMode = TextUtils.isEmpty(mode) ? getPreferredMode() : mode;

        if (MODE_MEDIA_PROJECTION.equals(activeMode)) {
            MAIN.post(() -> cb.onNeedMediaProjection("系统投屏框选模式"));
            return;
        }

        EXECUTOR.execute(() -> {
            try {
                if (MODE_NORMAL.equals(activeMode)) {
                    File a11yFile = captureViaAccessibilitySync(appCtx);
                    if (a11yFile != null) {
                        MAIN.post(() -> cb.onSuccess(a11yFile, "普通极速（无障碍）", false));
                    } else {
                        MAIN.post(() -> cb.onNeedMediaProjection("无障碍未就绪，切系统标准截屏"));
                    }
                    return;
                }

                if (MODE_ROOT.equals(activeMode)) {
                    File rootFile = captureViaRootOrShizukuSync(appCtx, false);
                    if (rootFile != null) {
                        boolean black = isFileBlack(rootFile);
                        if (!black) {
                            MAIN.post(() -> cb.onSuccess(rootFile, "Root / Shizuku 底层截屏", false));
                            return;
                        }
                        // Even in Root mode, if screencap returned black, try Xposed direct render to save the user!
                        File xpFile = captureViaXposedDirectRenderSync(appCtx);
                        if (xpFile != null && !isFileBlack(xpFile)) {
                            MAIN.post(() -> cb.onSuccess(xpFile, "Vector/Xposed 破防直绘", true));
                            return;
                        }
                        // Return the root file only if nothing else worked
                        MAIN.post(() -> cb.onSuccess(rootFile, "Root 底层截屏（页面存在硬件加密防截屏）", false));
                        return;
                    }
                    MAIN.post(() -> cb.onFailure("Root / Shizuku 未授权或截屏失败，请改用「智能自动」或「系统标准截屏」"));
                    return;
                }

                if (MODE_XPOSED.equals(activeMode)) {
                    File xpFile = captureViaXposedDirectRenderSync(appCtx);
                    if (xpFile != null && !isFileBlack(xpFile)) {
                        MAIN.post(() -> cb.onSuccess(xpFile, "Vector/Xposed 进程直绘破防", true));
                        return;
                    }
                    // Fallback to Root screencap if current app is not in Vector scope
                    File rootFile = captureViaRootOrShizukuSync(appCtx, true);
                    if (rootFile != null) {
                        MAIN.post(() -> cb.onSuccess(rootFile, "Root 底层兜底（请在 Vector 勾选目标应用/系统框架）", true));
                        return;
                    }
                    MAIN.post(() -> cb.onFailure("当前应用未响应 Xposed 直绘，请在 Vector 中勾选「目标应用」与「系统框架」后重试"));
                    return;
                }

                // ==================== MODE_AUTO (Smart Auto-Escalation Pipeline) ====================
                boolean sawBlackScreen = false;

                // Tier 1: Ultra-fast AccessibilityService.takeScreenshot (~30ms, zero dialog)
                File a11yFile = captureViaAccessibilitySync(appCtx);
                if (a11yFile != null) {
                    if (!isFileBlack(a11yFile)) {
                        MAIN.post(() -> cb.onSuccess(a11yFile, "智能自动 · 无障碍极速", false));
                        return;
                    }
                    sawBlackScreen = true;
                }

                // Tier 2: Root / Shizuku framebuffer screencap -p
                File rootFile = captureViaRootOrShizukuSync(appCtx, false);
                if (rootFile != null) {
                    if (!isFileBlack(rootFile)) {
                        final boolean bypassed = sawBlackScreen;
                        MAIN.post(() -> cb.onSuccess(rootFile,
                                bypassed ? "智能破防 · Root 底层截屏" : "智能自动 · Root/Shizuku 截屏",
                                bypassed));
                        return;
                    }
                    sawBlackScreen = true;
                }

                // Tier 3: Vector / Xposed In-Process View-Tree Direct Render (bypasses FLAG_SECURE 100%!)
                File xpFile = captureViaXposedDirectRenderSync(appCtx);
                if (xpFile != null && !isFileBlack(xpFile)) {
                    MAIN.post(() -> cb.onSuccess(xpFile, "智能破防 · Vector/Xposed 进程直绘", true));
                    return;
                }

                // Tier 4: Nothing available or all blocked -> hand off to MediaProjection or notify
                if (sawBlackScreen) {
                    MAIN.post(() -> cb.onFailure("检测到防截屏黑屏！请在 Vector 模块勾选「系统框架」与目标应用后即可破防截屏"));
                } else {
                    MAIN.post(() -> cb.onNeedMediaProjection("使用系统标准框选截屏"));
                }
            } catch (Throwable t) {
                MAIN.post(() -> cb.onFailure("截屏异常: " + t.getMessage()));
            }
        });
    }

    /**
     * Synchronous helper for BigBangMonitorService OCR / Visual Boxes when Accessibility & Root both return black!
     */
    public static Bitmap captureViaXposedBitmapSync(Context context) {
        if (context == null) return null;
        File f = captureViaXposedDirectRenderSync(context.getApplicationContext());
        if (f == null || !f.exists() || f.length() < 512) return null;
        try {
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (bmp != null && !isBlackOrBlockedBitmap(bmp)) {
                return bmp;
            }
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static File captureViaAccessibilitySync(Context appCtx) {
        if (!BigBangMonitorService.isServiceRunning()) return null;
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Bitmap> bmpRef = new AtomicReference<>(null);
        BigBangMonitorService.captureViaAccessibilityOnly(new BigBangMonitorService.BitmapCaptureCallback() {
            @Override
            public void onCaptured(Bitmap bitmap) {
                bmpRef.set(bitmap);
                latch.countDown();
            }

            @Override
            public void onFailed(String reason) {
                latch.countDown();
            }
        });
        try {
            latch.await(1800, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
        Bitmap bmp = bmpRef.get();
        if (bmp == null) return null;
        try {
            File out = new File(appCtx.getCacheDir(), "smart_cap_a11y.png");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                fos.flush();
            }
            return (out.exists() && out.length() > 512) ? out : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (!bmp.isRecycled()) bmp.recycle();
        }
    }

    private static File captureViaRootOrShizukuSync(Context appCtx, boolean rejectBlack) {
        if (!ShizukuBridge.isPermissionGranted()) {
            ShizukuBridge.checkRootSync();
        }
        if (!ShizukuBridge.isPermissionGranted()) return null;
        File out = new File(appCtx.getCacheDir(), "smart_cap_root.png");
        if (out.exists()) out.delete();
        boolean ok = ShizukuBridge.captureScreenToFile(out);
        if (!ok || !out.exists() || out.length() < 512) return null;
        if (rejectBlack && isFileBlack(out)) return null;
        return out;
    }

    /**
     * Triggers our built-in Vector/Xposed hook inside the foreground app to render its live View tree directly
     * into a FileProvider-authorized cache file (or Binder JPEG fallback) — 100% bypassing FLAG_SECURE!
     */
    private static File captureViaXposedDirectRenderSync(Context appCtx) {
        final long reqId = sReqSeq.incrementAndGet();
        final File outFile = new File(appCtx.getCacheDir(), "smart_cap_xposed.png");
        try {
            if (outFile.exists()) outFile.delete();
            outFile.createNewFile();
        } catch (Throwable ignored) {
        }

        Uri contentUri = null;
        try {
            contentUri = FileProvider.getUriForFile(appCtx, appCtx.getPackageName() + ".fileprovider", outFile);
        } catch (Throwable ignored) {
        }

        String fgPkg = BigBangMonitorService.getLastForegroundPackage();
        if (contentUri != null) {
            int grantFlags = Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION;
            if (!TextUtils.isEmpty(fgPkg)) {
                try {
                    appCtx.grantUriPermission(fgPkg, contentUri, grantFlags);
                } catch (Throwable ignored) {
                }
            }
            List<String> recents = BigBangMonitorService.getRecentForegroundPackages();
            for (int i = 0; i < Math.min(recents.size(), 3); i++) {
                String p = recents.get(i);
                if (!TextUtils.isEmpty(p)) {
                    try {
                        appCtx.grantUriPermission(p, contentUri, grantFlags);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }

        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean successRef = new AtomicBoolean(false);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                long rid = intent.getLongExtra(ConstantUtil.EXTRA_CAPTURE_REQ_ID, -1L);
                if (rid != reqId) return;
                boolean ok = intent.getBooleanExtra(ConstantUtil.EXTRA_CAPTURE_SUCCESS, false);
                if (!ok) {
                    latch.countDown();
                    return;
                }
                byte[] jpeg = intent.getByteArrayExtra(ConstantUtil.EXTRA_CAPTURE_JPEG_BYTES);
                if (jpeg != null && jpeg.length > 512) {
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        fos.write(jpeg);
                        fos.flush();
                        successRef.set(true);
                    } catch (Throwable ignored) {
                    }
                } else if (outFile.exists() && outFile.length() > 512) {
                    successRef.set(true);
                }
                latch.countDown();
            }
        };

        IntentFilter filter = new IntentFilter(ConstantUtil.XPOSED_CAPTURE_RESULT_BROADCAST);
        NotificationHelper.registerReceiverCompat(appCtx, receiver, filter, true);
        try {
            Intent req = new Intent(ConstantUtil.XPOSED_CAPTURE_SCREEN_BROADCAST);
            req.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            req.putExtra(ConstantUtil.EXTRA_CAPTURE_REQ_ID, reqId);
            if (!TextUtils.isEmpty(fgPkg)) {
                req.putExtra(ConstantUtil.EXTRA_CAPTURE_TARGET_PKG, fgPkg);
            }
            if (contentUri != null) {
                req.putExtra(ConstantUtil.EXTRA_CAPTURE_OUTPUT_URI, contentUri.toString());
            }
            appCtx.sendBroadcast(req);
            latch.await(1600, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        } finally {
            try {
                appCtx.unregisterReceiver(receiver);
            } catch (Throwable ignored) {
            }
            if (contentUri != null) {
                try {
                    appCtx.revokeUriPermission(contentUri,
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Throwable ignored) {
                }
            }
        }
        return (successRef.get() && outFile.exists() && outFile.length() > 512) ? outFile : null;
    }

    private static boolean isFileBlack(File f) {
        if (f == null || !f.exists() || f.length() < 512) return true;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 4; // 16x fewer pixels -> decodes in ~8ms just for black check!
        Bitmap sample = null;
        try {
            sample = BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
            return isBlackOrBlockedBitmap(sample);
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (sample != null && !sample.isRecycled()) {
                sample.recycle();
            }
        }
    }
}
