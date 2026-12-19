package com.forfan.bigbang.component.activity.screen;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.service.MediaProjectionForegroundService;
import com.forfan.bigbang.util.LogUtil;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.ViewUtil;
import com.forfan.bigbang.view.MarkSizeView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

public class ScreenCapture {
    private static final String TAG = "ScreenCapture";
    public static final String MESSAGE = "message";
    public static final String FILE_NAME = "temp_file";

    private MediaProjection mMediaProjection = null;
    private VirtualDisplay mVirtualDisplay = null;
    public static int mResultCode = 0;
    public static Intent mResultData = null;
    public static MediaProjectionManager mMediaProjectionManager1 = null;

    private WindowManager mWindowManager1 = null;
    private int windowWidth = 0;
    private int windowHeight = 0;
    private ImageReader mImageReader = null;
    private int mScreenDensity = 0;
    private int mScreenWidth = 0;
    private int retryCount = 0;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Rect mRect;
    private final MarkSizeView.GraphicPath mGraphicPath;
    private final ScreenCaptureActivity activity;

    public ScreenCapture(ScreenCaptureActivity activity, Intent intent, int resultCode,
                         Rect mRect, MarkSizeView.GraphicPath mGraphicPath) {
        this.activity = activity;
        mResultData = intent;
        mResultCode = resultCode;
        this.mRect = mRect;
        this.mGraphicPath = mGraphicPath;
        this.mScreenWidth = ViewUtil.getScreenWidth(activity);
        try {
            createVirtualEnvironment();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void toCapture() {
        try {
            MediaProjectionForegroundService.start(activity);
            waitForForegroundServiceAndCapture(0);
        } catch (Throwable e) {
            e.printStackTrace();
            sendBroadcastCaptureFail();
        }
    }

    private void waitForForegroundServiceAndCapture(int attempt) {
        if (!MediaProjectionForegroundService.isRunning() && attempt < 15) {
            handler.postDelayed(() -> waitForForegroundServiceAndCapture(attempt + 1), 60);
            return;
        }
        handler.postDelayed(() -> {
            try {
                startVirtual();
            } catch (Throwable e) {
                e.printStackTrace();
                sendBroadcastCaptureFail();
                return;
            }
            handler.postDelayed(() -> {
                try {
                    startCapture();
                } catch (Throwable e) {
                    e.printStackTrace();
                    sendBroadcastCaptureFail();
                }
            }, 180);
        }, 50);
    }

    private void sendBroadcastCaptureFail() {
        onDestroy();
        ToastUtil.show(R.string.screen_capture_fail);
        activity.finish();
    }

    private void createVirtualEnvironment() {
        mMediaProjectionManager1 = (MediaProjectionManager) activity.getApplication().getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        mWindowManager1 = (WindowManager) activity.getApplication().getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics metrics = new DisplayMetrics();
        mWindowManager1.getDefaultDisplay().getRealMetrics(metrics);
        windowWidth = metrics.widthPixels;
        windowHeight = metrics.heightPixels;
        mScreenDensity = metrics.densityDpi;
        mImageReader = ImageReader.newInstance(windowWidth, windowHeight, PixelFormat.RGBA_8888, 2);
    }

    public void startVirtual() {
        if (mMediaProjection == null) {
            setUpMediaProjection();
        }
        if (mMediaProjection != null) {
            virtualDisplay();
        }
    }

    public void setUpMediaProjection() {
        try {
            mMediaProjection = mMediaProjectionManager1.getMediaProjection(mResultCode, mResultData);
            if (mMediaProjection != null) {
                mMediaProjection.registerCallback(new MediaProjection.Callback() {
                    @Override
                    public void onStop() {
                        stopVirtual();
                    }
                }, handler);
            }
        } catch (Throwable e) {
            e.printStackTrace();
            LogUtil.d(TAG, "setUpMediaProjection error: " + e.getMessage());
        }
    }

    private void virtualDisplay() {
        if (mMediaProjection == null || mImageReader == null) {
            return;
        }
        try {
            mVirtualDisplay = mMediaProjection.createVirtualDisplay(
                    "screen-mirror",
                    windowWidth, windowHeight, mScreenDensity,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    mImageReader.getSurface(), null, handler);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private void startCapture() {
        if (mImageReader == null) {
            sendBroadcastCaptureFail();
            return;
        }
        Image image = mImageReader.acquireLatestImage();
        if (image == null) {
            if (retryCount < 10) {
                retryCount++;
                handler.postDelayed(this::startCapture, 100);
            } else {
                sendBroadcastCaptureFail();
            }
            return;
        }
        int width = image.getWidth();
        int height = image.getHeight();
        final Image.Plane[] planes = image.getPlanes();
        final ByteBuffer buffer = planes[0].getBuffer();
        int pixelStride = planes[0].getPixelStride();
        int rowStride = planes[0].getRowStride();
        int rowPadding = rowStride - pixelStride * width;
        Bitmap bitmap = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888);
        bitmap.copyPixelsFromBuffer(buffer);
        image.close();

        if (rowPadding > 0) {
            Bitmap cropped = Bitmap.createBitmap(bitmap, 0, 0, width, height);
            bitmap.recycle();
            bitmap = cropped;
        }

        processCapturedBitmap(activity, bitmap, mRect, mGraphicPath);
        onDestroy();
    }

    public static void processCapturedBitmap(ScreenCaptureActivity activity, Bitmap bitmap,
                                             Rect rect, MarkSizeView.GraphicPath graphicPath) {
        if (bitmap == null) {
            ToastUtil.show(R.string.screen_capture_fail);
            activity.finish();
            return;
        }
        try {
            Rect targetRect = rect;
            if (graphicPath != null) {
                targetRect = new Rect(graphicPath.getLeft(), graphicPath.getTop(),
                        graphicPath.getRight(), graphicPath.getBottom());
            }
            Bitmap finalBitmap = bitmap;
            if (targetRect != null) {
                int left = Math.max(0, Math.min(targetRect.left, bitmap.getWidth() - 1));
                int top = Math.max(0, Math.min(targetRect.top, bitmap.getHeight() - 1));
                int right = Math.max(left + 1, Math.min(targetRect.right, bitmap.getWidth()));
                int bottom = Math.max(top + 1, Math.min(targetRect.bottom, bitmap.getHeight()));
                int cutWidth = right - left;
                int cutHeight = bottom - top;
                if (cutWidth > 0 && cutHeight > 0) {
                    Bitmap cutBitmap = Bitmap.createBitmap(bitmap, left, top, cutWidth, cutHeight);
                    if (graphicPath != null && graphicPath.size() > 1) {
                        Paint paint = new Paint();
                        paint.setAntiAlias(true);
                        paint.setStyle(Paint.Style.FILL_AND_STROKE);
                        paint.setColor(Color.WHITE);
                        Bitmap temp = Bitmap.createBitmap(cutWidth, cutHeight, Bitmap.Config.ARGB_8888);
                        Canvas canvas = new Canvas(temp);
                        Path path = new Path();
                        path.moveTo(graphicPath.pathX.get(0) - left, graphicPath.pathY.get(0) - top);
                        for (int i = 1; i < graphicPath.size(); i++) {
                            path.lineTo(graphicPath.pathX.get(i) - left, graphicPath.pathY.get(i) - top);
                        }
                        canvas.drawPath(path, paint);
                        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
                        canvas.drawBitmap(cutBitmap, 0, 0, paint);
                        cutBitmap.recycle();
                        finalBitmap = temp;
                    } else {
                        finalBitmap = cutBitmap;
                    }
                }
            }
            saveAndOpenResult(activity, finalBitmap);
            if (finalBitmap != bitmap) {
                finalBitmap.recycle();
            }
        } catch (Throwable e) {
            e.printStackTrace();
            ToastUtil.show(R.string.screen_capture_fail);
            activity.finish();
        } finally {
            if (!bitmap.isRecycled()) {
                bitmap.recycle();
            }
        }
    }

    private static void saveAndOpenResult(ScreenCaptureActivity activity, Bitmap cutBitmap) {
        File localFile = new File(activity.getFilesDir(), "temp.png");
        try (FileOutputStream fos = new FileOutputStream(localFile)) {
            cutBitmap.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.flush();
        } catch (IOException e) {
            ToastUtil.show(R.string.screen_capture_fail);
            activity.finish();
            return;
        }
        Intent newIntent = new Intent(activity, CaptureResultActivity.class);
        newIntent.putExtra(ScreenCapture.MESSAGE, "保存成功");
        newIntent.putExtra(ScreenCapture.FILE_NAME, localFile.getAbsolutePath());
        activity.startActivity(newIntent);
        activity.finish();
    }

    private void tearDownMediaProjection() {
        if (mMediaProjection != null) {
            try {
                mMediaProjection.stop();
            } catch (Throwable ignored) {
            }
            mMediaProjection = null;
        }
        MediaProjectionForegroundService.stop(activity);
    }

    private void stopVirtual() {
        if (mVirtualDisplay != null) {
            try {
                mVirtualDisplay.release();
            } catch (Throwable ignored) {
            }
            mVirtualDisplay = null;
        }
        if (mImageReader != null) {
            try {
                mImageReader.close();
            } catch (Throwable ignored) {
            }
            mImageReader = null;
        }
    }

    public void onDestroy() {
        stopVirtual();
        tearDownMediaProjection();
    }
}
