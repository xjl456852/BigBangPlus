package com.forfan.bigbang.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.text.TextUtils;

import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.entity.ImageUpload;
import com.forfan.bigbang.network.UploadUtil;
import com.forfan.bigbang.ocr.OfflineOcrEngine;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.File;

import rx.Observable;
import rx.android.schedulers.AndroidSchedulers;
import rx.schedulers.Schedulers;

/**
 * Upgraded OCR Analyser using 100% On-Device Offline ML Kit Chinese Text Recognition.
 * Replaces legacy discontinued Microsoft Project Oxford Vision API.
 */
public class OcrAnalsyser {
    private static final OcrAnalsyser instance = new OcrAnalsyser();

    public static OcrAnalsyser getInstance() {
        return instance;
    }

    public interface ImageUploadCallBack {
        void onSucess(ImageUpload imageUpload);
        void onFail(Throwable throwable);
    }

    public interface CallBack {
        void onSucess(String recognizedText);
        void onFail(Throwable throwable);
    }

    public void uploadImage(BaseActivity activity, String fileName, ImageUploadCallBack callback) {
        if (callback == null) {
            return;
        }
        Observable.create((Observable.OnSubscribe<ImageUpload>) subscriber -> {
                    try {
                        String json = UploadUtil.uploadFile(new File(fileName));
                        if (!TextUtils.isEmpty(json)) {
                            ImageUpload imageUpload = new Gson().fromJson(json, new TypeToken<ImageUpload>() {
                            }.getType());
                            subscriber.onNext(imageUpload);
                            subscriber.onCompleted();
                        } else {
                            subscriber.onError(new Throwable("上传失败"));
                        }
                    } catch (Throwable e) {
                        subscriber.onError(e);
                    }
                })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(callback::onSucess, callback::onFail);
    }

    public void analyse(BaseActivity activity, String imgPath, boolean isVertical, CallBack callback) {
        if (callback == null) {
            return;
        }
        OfflineOcrEngine.recognizeFile(imgPath, new OfflineOcrEngine.Callback() {
            @Override
            public void onSuccess(String recognizedText) {
                callback.onSucess(recognizedText);
            }

            @Override
            public void onError(Throwable throwable) {
                callback.onFail(throwable);
            }
        });
    }

    public void analyseUri(Context context, Uri uri, CallBack callback) {
        if (callback == null) {
            return;
        }
        OfflineOcrEngine.recognizeUri(context, uri, new OfflineOcrEngine.Callback() {
            @Override
            public void onSuccess(String recognizedText) {
                callback.onSucess(recognizedText);
            }

            @Override
            public void onError(Throwable throwable) {
                callback.onFail(throwable);
            }
        });
    }

    public void analyseBitmap(Bitmap bitmap, CallBack callback) {
        if (callback == null) {
            return;
        }
        OfflineOcrEngine.recognizeBitmap(bitmap, new OfflineOcrEngine.Callback() {
            @Override
            public void onSuccess(String recognizedText) {
                callback.onSucess(recognizedText);
            }

            @Override
            public void onError(Throwable throwable) {
                callback.onFail(throwable);
            }
        });
    }
}
