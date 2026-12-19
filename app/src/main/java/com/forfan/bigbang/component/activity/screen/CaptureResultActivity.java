package com.forfan.bigbang.component.activity.screen;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import androidx.cardview.widget.CardView;
import androidx.core.content.FileProvider;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.BigBangActivity;
import com.forfan.bigbang.component.activity.WebActivity;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.entity.ImageUpload;
import com.forfan.bigbang.util.ColorUtil;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.LogUtil;
import com.forfan.bigbang.util.OcrAnalsyser;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.UrlCountUtil;
import com.forfan.bigbang.util.ViewUtil;
import com.forfan.bigbang.vault.TextVaultManager;
import com.shang.commonjar.contentProvider.SPHelper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class CaptureResultActivity extends BaseActivity {
    public static final String HTTP_IMAGE_BAIDU_COM = "http://image.baidu.com/wiseshitu?rn=30&appid=0&tag=1&isMobile=1&";
    private ImageView capturedImage;
    private Bitmap bitmap;

    private TextView share, save, ocr, bigbang, search;
    private TextView ocrResult;
    private RelativeLayout ocrResultRL;
    int alpha = SPHelper.getInt(ConstantUtil.BIGBANG_ALPHA, 100);
    int lastPickedColor = SPHelper.getInt(ConstantUtil.BIGBANG_DIY_BG_COLOR, Color.parseColor("#1E293B"));

    private void initWindow() {
        WindowManager.LayoutParams localLayoutParams = getWindow().getAttributes();
        DisplayMetrics localDisplayMetrics = new DisplayMetrics();
        ((WindowManager) getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getMetrics(localDisplayMetrics);
        localLayoutParams.width = ((int) (localDisplayMetrics.widthPixels * 0.99D));
        localLayoutParams.gravity = Gravity.CENTER;
        localLayoutParams.height = FrameLayout.LayoutParams.WRAP_CONTENT;
        getWindow().setAttributes(localLayoutParams);
        getWindow().setGravity(Gravity.CENTER);
        getWindow().getAttributes().windowAnimations = R.anim.anim_scale_in;
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        init();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        init();
    }

    private void init() {
        alpha = SPHelper.getInt(ConstantUtil.BIGBANG_ALPHA, 100);
        lastPickedColor = SPHelper.getInt(ConstantUtil.BIGBANG_DIY_BG_COLOR, Color.parseColor("#1E293B"));

        CardView cardView = new CardView(this);
        View view = LayoutInflater.from(this).inflate(R.layout.activity_capture_result, null, false);
        cardView.setRadius(ViewUtil.dp2px(10));

        int value = (int) ((alpha / 100.0f) * 255);
        cardView.setCardBackgroundColor(Color.argb(value, Color.red(lastPickedColor), Color.green(lastPickedColor), Color.blue(lastPickedColor)));
        cardView.addView(view);

        getWindow().getDecorView().setBackgroundColor(getResources().getColor(R.color.trans));
        setContentView(cardView);
        initWindow();

        Intent intent = getIntent();
        String fileName = intent.getStringExtra(ScreenCapture.FILE_NAME);
        if (fileName == null) {
            ToastUtil.show(R.string.screen_capture_fail);
            finish();
            return;
        }
        LogUtil.d("CaptureResultActivity", fileName);
        File capturedFile = new File(fileName);
        if (capturedFile.exists()) {
            bitmap = BitmapFactory.decodeFile(fileName);
        }
        if (bitmap == null) {
            ToastUtil.show(R.string.screen_capture_fail);
            finish();
            return;
        }
        ocrResult = findViewById(R.id.ocr_result);
        ocrResultRL = findViewById(R.id.ocr_result_rl);
        capturedImage = findViewById(R.id.captured_pic);
        share = findViewById(R.id.share);
        save = findViewById(R.id.save);
        ocr = findViewById(R.id.recognize);
        bigbang = findViewById(R.id.bigbang);
        search = findViewById(R.id.search);

        ocrResultRL.setVisibility(View.GONE);

        DisplayMetrics localDisplayMetrics = new DisplayMetrics();
        ((WindowManager) getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getMetrics(localDisplayMetrics);
        if (bitmap.getHeight() > localDisplayMetrics.heightPixels * 2 / 3 || 1.0 * bitmap.getHeight() / bitmap.getWidth() >= 1.2) {
            LinearLayout container = findViewById(R.id.container);
            container.setOrientation(LinearLayout.HORIZONTAL);
            capturedImage.setMaxWidth(localDisplayMetrics.widthPixels / 2);
            LinearLayout.LayoutParams layoutParams = (LinearLayout.LayoutParams) capturedImage.getLayoutParams();
            if (bitmap.getWidth() > localDisplayMetrics.widthPixels / 2) {
                layoutParams.width = bitmap.getWidth() * 2 / 5;
                layoutParams.height = bitmap.getHeight() * 2 / 5;
            } else {
                layoutParams.width = LinearLayout.LayoutParams.WRAP_CONTENT;
                layoutParams.gravity = Gravity.CENTER_HORIZONTAL;
            }
            capturedImage.setLayoutParams(layoutParams);

            layoutParams = (LinearLayout.LayoutParams) ocrResultRL.getLayoutParams();
            layoutParams.width = LinearLayout.LayoutParams.WRAP_CONTENT;
            layoutParams.gravity = Gravity.CENTER_VERTICAL;
            ocrResultRL.setLayoutParams(layoutParams);
        }

        capturedImage.setImageBitmap(bitmap);

        save.setOnClickListener(v -> saveBitmapToGallery());

        share.setOnClickListener(v -> {
            try {
                UrlCountUtil.onEvent(UrlCountUtil.CLICK_CAPTURERESULT_SHARE);
                File shareFile = new File(getCacheDir(), "bigbang_share.jpg");
                try (FileOutputStream fos = new FileOutputStream(shareFile)) {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, fos);
                }
                shareMsg("分享给", "截图", "来自 BigBang 的截图", shareFile);
            } catch (Throwable e) {
                e.printStackTrace();
                ToastUtil.show("分享失败");
            }
        });

        // Change search button to also allow quick save to TextVault if OCR result exists, or image upload
        search.setOnClickListener(v -> {
            if (!TextUtils.isEmpty(ocrResult.getText())) {
                TextVaultManager.getInstance(this).addEntry("离线OCR截图", "截屏识别", ocrResult.getText().toString(), "离线OCR");
                ToastUtil.show("已存入归档库，随时可导出 TXT/MD");
                return;
            }
            ToastUtil.show(R.string.upload_img);
            OcrAnalsyser.getInstance().uploadImage(CaptureResultActivity.this, fileName, new OcrAnalsyser.ImageUploadCallBack() {
                @Override
                public void onSucess(ImageUpload imageUpload) {
                    if (imageUpload != null && imageUpload.getData() != null
                            && !TextUtils.isEmpty(imageUpload.getData().getUrl())) {
                        String url = HTTP_IMAGE_BAIDU_COM
                                + "queryImageUrl=" + imageUpload.getData().getUrl()
                                + "&querySign=4074500770,3618317556&fromProduct= ";
                        Intent webIntent = new Intent(CaptureResultActivity.this, WebActivity.class);
                        webIntent.putExtra("url", url);
                        startActivity(webIntent);
                    } else {
                        ToastUtil.show(R.string.upload_img_fail);
                    }
                }

                @Override
                public void onFail(Throwable throwable) {
                    ToastUtil.show(throwable.getMessage());
                }
            });
        });

        ocr.setOnClickListener(v -> {
            ToastUtil.show("正在本地离线识别文字…");
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_CAPTURERESULT_OCR);
            OcrAnalsyser.getInstance().analyseBitmap(bitmap, new OcrAnalsyser.CallBack() {
                @Override
                public void onSucess(String recognizedText) {
                    ocrResultRL.setVisibility(View.VISIBLE);
                    ocrResult.setText(recognizedText);
                    ocrResult.setTextColor(ColorUtil.getPropertyTextColor(lastPickedColor, alpha));
                    TextVaultManager.getInstance(CaptureResultActivity.this)
                            .addEntry("screen_ocr", "截图离线识别", recognizedText, "离线OCR");
                    ToastUtil.show("离线识别完成，已自动存入归档库");
                }

                @Override
                public void onFail(Throwable throwable) {
                    ToastUtil.show("离线识别失败: " + throwable.getMessage());
                }
            });
        });

        bigbang.setOnClickListener(v -> {
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_CAPTURERESULT_BIGBANG);
            if (TextUtils.isEmpty(ocrResult.getText())) {
                ToastUtil.show("正在本地离线识别文字…");
                OcrAnalsyser.getInstance().analyseBitmap(bitmap, new OcrAnalsyser.CallBack() {
                    @Override
                    public void onSucess(String recognizedText) {
                        TextVaultManager.getInstance(CaptureResultActivity.this)
                                .addEntry("screen_ocr", "截图离线识别", recognizedText, "离线OCR");
                        openBigBang(recognizedText);
                    }

                    @Override
                    public void onFail(Throwable throwable) {
                        ToastUtil.show("离线识别失败: " + throwable.getMessage());
                    }
                });
            } else {
                openBigBang(ocrResult.getText().toString());
            }
        });

        ocrResult.setOnLongClickListener(v -> {
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_CAPTURERESULT_OCRRESULT);
            if (!TextUtils.isEmpty(ocrResult.getText())) {
                openBigBang(ocrResult.getText().toString());
            }
            return true;
        });

        share.setTextColor(ColorUtil.getPropertyTextColor(lastPickedColor, alpha));
        save.setTextColor(ColorUtil.getPropertyTextColor(lastPickedColor, alpha));
        ocr.setTextColor(ColorUtil.getPropertyTextColor(lastPickedColor, alpha));
        bigbang.setTextColor(ColorUtil.getPropertyTextColor(lastPickedColor, alpha));
        search.setTextColor(ColorUtil.getPropertyTextColor(lastPickedColor, alpha));
    }

    private void openBigBang(String text) {
        Intent intent = new Intent(CaptureResultActivity.this, BigBangActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtra(BigBangActivity.TO_SPLIT_STR, text);
        startActivity(intent);
        finish();
    }

    private void saveBitmapToGallery() {
        try {
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_CAPTURERESULT_SAVE);
            String fileName = "BigBang_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date()) + ".jpg";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/BigBang");
                Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        if (os != null) {
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 98, os);
                        }
                    }
                    ToastUtil.show(getResources().getString(R.string.save_sd_card));
                    return;
                }
            }
            File dir = new File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "BigBang");
            dir.mkdirs();
            File file = new File(dir, fileName);
            try (FileOutputStream fos = new FileOutputStream(file)) {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 98, fos);
            }
            ToastUtil.show(getResources().getString(R.string.save_sd_card));
        } catch (Throwable e) {
            e.printStackTrace();
            ToastUtil.show(R.string.save_sd_card_fail);
        }
    }

    public void shareMsg(String activityTitle, String msgTitle, String msgText, File imageFile) {
        Intent intent = new Intent(Intent.ACTION_SEND);
        if (imageFile == null || !imageFile.exists()) {
            intent.setType("text/plain");
        } else {
            intent.setType("image/jpeg");
            Uri u = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", imageFile);
            intent.putExtra(Intent.EXTRA_STREAM, u);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        intent.putExtra(Intent.EXTRA_SUBJECT, msgTitle);
        intent.putExtra(Intent.EXTRA_TEXT, msgText);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(Intent.createChooser(intent, activityTitle));
    }
}
