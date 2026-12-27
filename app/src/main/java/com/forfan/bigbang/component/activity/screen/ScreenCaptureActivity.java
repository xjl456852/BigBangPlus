package com.forfan.bigbang.component.activity.screen;

import android.annotation.TargetApi;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.core.view.WindowCompat;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.util.ArcTipViewController;
import com.forfan.bigbang.util.BootStartGate;
import com.forfan.bigbang.util.LogUtil;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.view.MarkSizeView;

import java.io.File;

public class ScreenCaptureActivity extends BaseActivity {
    public static final String EXTRA_PRECAPTURED_FILE = "extra_precaptured_file";
    public static final String EXTRA_CAPTURE_ENGINE_LABEL = "extra_capture_engine_label";

    private static final String TAG = "ScreenCaptureActivity";
    private static final int REQUEST_MEDIA_PROJECTION = 1;

    private MediaProjectionManager mMediaProjectionManager;
    private ImageView frozenBgImage;
    private TextView captureEngineBadge;
    private MarkSizeView markSizeView;
    private Rect markedArea;
    private MarkSizeView.GraphicPath mGraphicPath;
    private TextView captureTips;
    private Button captureAll;
    private Button markType;
    private boolean isMarkRect = true;
    private ScreenCapture screenCaptureService;
    private Bitmap mFrozenBitmap;
    private boolean mFrozenConsumed = false;

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(null);
        BootStartGate.authorizeCurrentBootAndWake(this);
        initCaptureUi(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        recycleFrozenBitmapIfUnused();
        initCaptureUi(intent);
    }

    private void initCaptureUi(Intent launchIntent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            ToastUtil.show(R.string.can_not_capture_under_5_0);
            finish();
            return;
        }

        ArcTipViewController.getInstance().showHideFloatImageView();
        initWindow();
        mMediaProjectionManager = (MediaProjectionManager) getApplication().getSystemService(Context.MEDIA_PROJECTION_SERVICE);

        setContentView(R.layout.activity_screen_capture);

        frozenBgImage = findViewById(R.id.frozen_bg_image);
        captureEngineBadge = findViewById(R.id.capture_engine_badge);
        markSizeView = findViewById(R.id.mark_size);
        captureTips = findViewById(R.id.capture_tips);
        captureAll = findViewById(R.id.capture_all);
        markType = findViewById(R.id.mark_type);
        markedArea = null;
        mGraphicPath = null;
        mFrozenConsumed = false;

        // If SmartScreenshotEngine already captured a frozen screenshot (Accessibility / Root / Xposed),
        // freeze it behind MarkSizeView for instant 0-popup, FLAG_SECURE-bypassed visual cropping!
        String prePath = launchIntent != null ? launchIntent.getStringExtra(EXTRA_PRECAPTURED_FILE) : null;
        String engineLabel = launchIntent != null ? launchIntent.getStringExtra(EXTRA_CAPTURE_ENGINE_LABEL) : null;
        if (!TextUtils.isEmpty(prePath)) {
            File f = new File(prePath);
            if (f.exists() && f.length() > 512) {
                try {
                    mFrozenBitmap = BitmapFactory.decodeFile(prePath);
                } catch (Throwable ignored) {
                }
            }
        }
        if (mFrozenBitmap != null && !mFrozenBitmap.isRecycled()) {
            frozenBgImage.setImageBitmap(mFrozenBitmap);
            frozenBgImage.setVisibility(View.VISIBLE);
            if (!TextUtils.isEmpty(engineLabel) && captureEngineBadge != null) {
                captureEngineBadge.setText("已定格 · " + engineLabel);
                captureEngineBadge.setVisibility(View.VISIBLE);
            }
        } else {
            frozenBgImage.setVisibility(View.GONE);
            if (captureEngineBadge != null) {
                captureEngineBadge.setVisibility(View.GONE);
            }
        }

        markType.setOnClickListener(v -> {
            isMarkRect = !isMarkRect;
            markSizeView.setIsMarkRect(isMarkRect);
            markType.setText(isMarkRect ? R.string.capture_type_rect : R.string.capture_type_free);
        });

        markSizeView.setmOnClickListener(new MarkSizeView.onClickListener() {
            @Override
            public void onConfirm(Rect area) {
                ScreenCaptureActivity.this.markedArea = new Rect(area);
                markSizeView.reset();
                markSizeView.setUnmarkedColor(getResources().getColor(R.color.transparent));
                markSizeView.setEnabled(false);
                dispatchCaptureAction();
            }

            @Override
            public void onConfirm(MarkSizeView.GraphicPath path) {
                mGraphicPath = path;
                markSizeView.reset();
                markSizeView.setUnmarkedColor(getResources().getColor(R.color.transparent));
                markSizeView.setEnabled(false);
                dispatchCaptureAction();
            }

            @Override
            public void onCancel() {
                captureTips.setVisibility(View.VISIBLE);
                captureAll.setVisibility(View.VISIBLE);
                markType.setVisibility(View.VISIBLE);
                if (mFrozenBitmap != null && captureEngineBadge != null) {
                    captureEngineBadge.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onTouch() {
                captureTips.setVisibility(View.GONE);
                captureAll.setVisibility(View.GONE);
                markType.setVisibility(View.GONE);
                if (captureEngineBadge != null) {
                    captureEngineBadge.setVisibility(View.GONE);
                }
            }
        });

        captureAll.setOnClickListener(v -> {
            markSizeView.setUnmarkedColor(getResources().getColor(R.color.transparent));
            captureTips.setVisibility(View.GONE);
            captureAll.setVisibility(View.GONE);
            markType.setVisibility(View.GONE);
            if (captureEngineBadge != null) {
                captureEngineBadge.setVisibility(View.GONE);
            }
            markedArea = null;
            mGraphicPath = null;
            dispatchCaptureAction();
        });
    }

    private void initWindow() {
        // True Edge-to-Edge full bleed across display cutout so frozen screenshot aligns 1:1 with touch coordinates!
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams wlp = getWindow().getAttributes();
            wlp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(wlp);
        }
        getWindow().getDecorView().setBackgroundColor(getResources().getColor(R.color.trans));
    }

    private void dispatchCaptureAction() {
        if (mFrozenBitmap != null && !mFrozenBitmap.isRecycled()) {
            cropFrozenAndFinish();
        } else {
            startMediaProjectionIntent();
        }
    }

    private void cropFrozenAndFinish() {
        Bitmap bmp = mFrozenBitmap;
        mFrozenConsumed = true;
        mFrozenBitmap = null;
        int viewW = markSizeView != null && markSizeView.getWidth() > 0 ? markSizeView.getWidth() : bmp.getWidth();
        int viewH = markSizeView != null && markSizeView.getHeight() > 0 ? markSizeView.getHeight() : bmp.getHeight();
        float sx = bmp.getWidth() / (float) viewW;
        float sy = bmp.getHeight() / (float) viewH;

        Rect scaledRect = null;
        if (markedArea != null) {
            scaledRect = new Rect(
                    Math.round(markedArea.left * sx),
                    Math.round(markedArea.top * sy),
                    Math.round(markedArea.right * sx),
                    Math.round(markedArea.bottom * sy));
        }
        MarkSizeView.GraphicPath scaledPath = null;
        if (mGraphicPath != null && mGraphicPath.size() > 1) {
            scaledPath = new MarkSizeView.GraphicPath();
            for (int i = 0; i < mGraphicPath.size(); i++) {
                scaledPath.addPath(
                        Math.round(mGraphicPath.pathX.get(i) * sx),
                        Math.round(mGraphicPath.pathY.get(i) * sy));
            }
        }
        ScreenCapture.processCapturedBitmap(this, bmp, scaledRect, scaledPath);
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    private void startMediaProjectionIntent() {
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                startActivityForResult(mMediaProjectionManager.createScreenCaptureIntent(), REQUEST_MEDIA_PROJECTION);
            } catch (Exception e) {
                e.printStackTrace();
                ToastUtil.show(R.string.screen_capture_fail);
                finish();
            }
        });
    }

    private void recycleFrozenBitmapIfUnused() {
        if (!mFrozenConsumed && mFrozenBitmap != null && !mFrozenBitmap.isRecycled()) {
            mFrozenBitmap.recycle();
        }
        mFrozenBitmap = null;
    }

    @Override
    protected void onDestroy() {
        if (screenCaptureService != null) {
            screenCaptureService.onDestroy();
        }
        recycleFrozenBitmapIfUnused();
        super.onDestroy();
    }

    private void startScreenCapture(Intent intent, int resultCode) {
        screenCaptureService = new ScreenCapture(this, intent, resultCode, markedArea, mGraphicPath);
        try {
            screenCaptureService.toCapture();
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        LogUtil.d(TAG, "onActivityResult: " + resultCode);
        if (requestCode == REQUEST_MEDIA_PROJECTION) {
            if (resultCode != Activity.RESULT_OK) {
                finish();
                return;
            } else if (data != null && resultCode != 0) {
                startScreenCapture(data, resultCode);
            }
        }
    }
}
