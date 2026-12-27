package com.forfan.bigbang.component.activity;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;

import androidx.appcompat.widget.AppCompatEditText;
import androidx.appcompat.widget.Toolbar;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.cropper.BitmapUtil;
import com.forfan.bigbang.cropper.CropHandler;
import com.forfan.bigbang.cropper.CropHelper;
import com.forfan.bigbang.cropper.CropParams;
import com.forfan.bigbang.cropper.handler.CropImage;
import com.forfan.bigbang.util.BootStartGate;
import com.forfan.bigbang.util.OcrAnalsyser;
import com.forfan.bigbang.util.SnackBarUtil;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.UrlCountUtil;
import com.forfan.bigbang.vault.TextVaultManager;
import com.shang.utils.StatusBarCompat;

public class OcrActivity extends BaseActivity implements View.OnClickListener, CropHandler {
    private static final String TAG = OcrActivity.class.getName();
    private CropParams mCropParams;
    private ImageView mImageView;
    private AppCompatEditText editText;
    private Button mPicReOcr;
    private Uri mCurrentUri;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        BootStartGate.authorizeCurrentBootAndWake(this);
        setContentView(R.layout.activity_orc);
        StatusBarCompat.setupStatusBarView(this, (ViewGroup) getWindow().getDecorView(), true, R.color.colorPrimary);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle("本地离线图片文字识别");
        }

        mCropParams = new CropParams(this);
        mImageView = findViewById(R.id.image);
        editText = findViewById(R.id.result);
        mPicReOcr = findViewById(R.id.re_ocr);
        findViewById(R.id.take_pic).setOnClickListener(this);
        findViewById(R.id.select_pic).setOnClickListener(this);
        findViewById(R.id.re_ocr).setOnClickListener(this);
        parseIntent(getIntent());

        findViewById(R.id.hint).setOnClickListener(v -> {
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_OCR_TO_BIGBANG_ACTIVITY);
            String text = editText.getText() == null ? "" : editText.getText().toString();
            Intent intent = new Intent(OcrActivity.this, BigBangActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra(BigBangActivity.TO_SPLIT_STR, text);
            startActivity(intent);
        });
    }

    private void parseIntent(Intent intent) {
        if (intent == null) return;
        if (intent.getClipData() != null && intent.getClipData().getItemCount() > 0
                && intent.getClipData().getItemAt(0).getUri() != null) {
            Uri uri = intent.getClipData().getItemAt(0).getUri();
            showBitmapandOcr(uri);
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_OCR_FROM_SHARE);
        } else if (intent.getData() != null) {
            Uri uri = intent.getData();
            showBitmapandOcr(uri);
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_OCR_FROM_SHARE);
        }
    }

    private void showBitmapandOcr(Uri uri) {
        mImageView.setVisibility(View.VISIBLE);
        mImageView.setImageBitmap(BitmapUtil.decodeUriAsBitmap(this, uri));
        mCurrentUri = uri;
        runOfflineOcr(uri);
        View searchBtn = findViewById(R.id.search);
        searchBtn.setVisibility(View.VISIBLE);
        searchBtn.setOnClickListener(v -> {
            String text = editText.getText() == null ? "" : editText.getText().toString().trim();
            if (!text.isEmpty()) {
                TextVaultManager.getInstance(this).addEntry("image_ocr", "图片离线识别", text, "离线OCR");
                ToastUtil.show("已保存到文字归档库");
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        parseIntent(intent);
    }

    @Override
    public void onClick(View v) {
        mCropParams.refreshUri();
        switch (v.getId()) {
            case R.id.take_pic:
                try {
                    UrlCountUtil.onEvent(UrlCountUtil.CLICK_OCR_TAKEPICTURE);
                    mCropParams.enable = true;
                    mCropParams.compress = false;
                    Intent intent = CropHelper.buildCameraIntent(mCropParams);
                    startActivityForResult(intent, CropHelper.REQUEST_CAMERA);
                    mPicReOcr.setVisibility(View.GONE);
                } catch (Throwable ignored) {
                }
                break;
            case R.id.select_pic:
                try {
                    UrlCountUtil.onEvent(UrlCountUtil.CLICK_OCR_PICK_FROM_GALLERY);
                    mCropParams.enable = false;
                    mCropParams.compress = false;
                    Intent intent1 = CropHelper.buildGalleryIntent(mCropParams);
                    startActivityForResult(intent1, CropHelper.REQUEST_CROP);
                    mPicReOcr.setVisibility(View.GONE);
                } catch (Throwable ignored) {
                }
                break;
            case R.id.re_ocr:
                UrlCountUtil.onEvent(UrlCountUtil.CLICK_OCR_REOCR);
                if (mCurrentUri != null) {
                    runOfflineOcr(mCurrentUri);
                }
                break;
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == CropImage.CROP_IMAGE_ACTIVITY_REQUEST_CODE && resultCode == RESULT_OK && data != null) {
            CropImage.ActivityResult result = data.getParcelableExtra(CropImage.CROP_IMAGE_EXTRA_RESULT);
            if (result != null) {
                mCurrentUri = result.getUri();
                showBitmapandOcr(mCurrentUri);
            }
        } else {
            CropHelper.handleResult(this, requestCode, resultCode, data);
        }
    }

    @Override
    protected void onDestroy() {
        CropHelper.clearCacheDir();
        super.onDestroy();
    }

    @Override
    public CropParams getCropParams() {
        return mCropParams;
    }

    @Override
    public void onPhotoCropped(Uri uri) {
        Log.d(TAG, "Crop Uri in path: " + uri.getPath());
        CropImage.activity(uri).start(OcrActivity.this);
    }

    private void runOfflineOcr(Uri uri) {
        findViewById(R.id.hint).setVisibility(View.VISIBLE);
        editText.setText("正在本地离线识别中…");
        OcrAnalsyser.getInstance().analyseUri(this, uri, new OcrAnalsyser.CallBack() {
            @Override
            public void onSucess(String recognizedText) {
                editText.setText(recognizedText);
                TextVaultManager.getInstance(OcrActivity.this)
                        .addEntry("image_ocr", "图片离线识别", recognizedText, "离线OCR");
                ToastUtil.show("离线识别完成，已存入归档库");
            }

            @Override
            public void onFail(Throwable throwable) {
                editText.setText(R.string.sorry_for_parse_fail);
                mPicReOcr.setVisibility(View.VISIBLE);
                ToastUtil.show("离线识别失败: " + throwable.getMessage());
            }
        });
    }

    @Override
    public void onCompressed(Uri uri) {
        mImageView.setImageBitmap(BitmapUtil.decodeUriAsBitmap(this, uri));
    }

    @Override
    public void onCancel() {
        SnackBarUtil.show(editText, "Crop canceled!");
    }

    @Override
    public void onFailed(String message) {
        SnackBarUtil.show(editText, "Crop failed: " + message);
    }

    @Override
    public void handleIntent(Intent intent, int requestCode) {
        try {
            startActivityForResult(intent, requestCode);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
