package com.forfan.bigbang.component.activity;

import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.Html;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.appcompat.widget.Toolbar;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.util.CountLinkMovementMethod;
import com.forfan.bigbang.util.ToastUtil;
import com.shang.utils.StatusBarCompat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * Author Support ("给作者加鸡腿") page for 万能分词 (BigBangPlus).
 * Displays author 解江磊's unified WeChat + Alipay QR code with modern Android 10-17 MediaStore save.
 */
public class DonateActivity extends BaseActivity {

    public static final String REPO_URL = "https://github.com/xjl456852/BigBangPlus";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        StatusBarCompat.setupStatusBarView(this, (ViewGroup) getWindow().getDecorView(), true, R.color.colorPrimary);
        setContentView(R.layout.activity_donate);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle(R.string.donate_title);
        }

        TextView donateMsg = findViewById(R.id.donate_msg);
        donateMsg.setText(Html.fromHtml(
                getString(R.string.thinks_for_donate)
                        + "<br/><br/>开源仓库：<a href='" + REPO_URL + "'>" + REPO_URL + "</a>"));
        donateMsg.setMovementMethod(CountLinkMovementMethod.getInstance());

        ImageView qrImage = findViewById(R.id.image_donate_qr);
        qrImage.setOnClickListener(v -> saveQrToGallery());

        Button btnSave = findViewById(R.id.btn_save_qr);
        btnSave.setOnClickListener(v -> saveQrToGallery());

        Button btnGithub = findViewById(R.id.btn_open_github);
        btnGithub.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL)));
            } catch (Throwable e) {
                ToastUtil.show("无法打开浏览器: " + e.getMessage());
            }
        });
    }

    private void saveQrToGallery() {
        try {
            Bitmap bmp = BitmapFactory.decodeResource(getResources(), R.drawable.donate_qr_jjl);
            if (bmp == null) {
                ToastUtil.show("收款码读取失败");
                return;
            }
            String fileName = "WanNengFenCi_Donate_JJL.png";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/WanNengFenCi");
                Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        if (os != null) {
                            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
                            os.flush();
                        }
                    }
                    bmp.recycle();
                    ToastUtil.show("收款码已保存到相册 Pictures/WanNengFenCi，感谢加鸡腿！");
                    return;
                }
            }
            File picDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "WanNengFenCi");
            if (!picDir.exists()) picDir.mkdirs();
            File outFile = new File(picDir, fileName);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                fos.flush();
            }
            bmp.recycle();
            Intent scan = new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(outFile));
            sendBroadcast(scan);
            ToastUtil.show("收款码已保存到相册，感谢给作者加鸡腿！");
        } catch (Throwable e) {
            ToastUtil.show("保存失败: " + e.getMessage());
        }
    }
}
