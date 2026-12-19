package com.forfan.bigbang.network;

import com.forfan.bigbang.BigBangApp;
import com.forfan.bigbang.network.api.ImageUploadService;
import com.forfan.bigbang.network.api.OcrService;
import com.forfan.bigbang.network.api.PicUploadService;
import com.forfan.bigbang.network.api.TranslationService;
import com.forfan.bigbang.network.api.WordSegmentService;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.File;
import java.util.concurrent.TimeUnit;

import okhttp3.Cache;
import okhttp3.OkHttpClient;
import retrofit2.Retrofit;
import retrofit2.adapter.rxjava.RxJavaCallAdapterFactory;
import retrofit2.converter.gson.GsonConverterFactory;

/**
 * Optimized lazy-initialized RetrofitHelper.
 * - Zero eager startup overhead (only initializes if user explicitly triggers network translation/upload)
 * - Removed BODY logging interceptor that wasted CPU & disk/logcat I/O
 * - Reduced cache from 100MB to 4MB
 */
public class RetrofitHelper {
    private static volatile OkHttpClient mOkHttpClient;
    private static final String BASE_URL = "https://localhost/";
    private static final String YOUDAO_URL = "https://fanyi.youdao.com/";
    private static final String OCR_URL = "https://api.ocr.space/";
    private static final String IMAGE_UPLOAD_URL = "https://sm.ms/";
    private static final String PIC_UPLOAD_URL = "https://yotuku.cn/";

    private static OkHttpClient getClient() {
        if (mOkHttpClient == null) {
            synchronized (RetrofitHelper.class) {
                if (mOkHttpClient == null) {
                    Cache cache = new Cache(
                            new File(BigBangApp.getInstance().getCacheDir(), "HttpCache"),
                            4L * 1024L * 1024L
                    );
                    mOkHttpClient = new OkHttpClient.Builder()
                            .cache(cache)
                            .retryOnConnectionFailure(false)
                            .connectTimeout(8, TimeUnit.SECONDS)
                            .writeTimeout(10, TimeUnit.SECONDS)
                            .readTimeout(10, TimeUnit.SECONDS)
                            .build();
                }
            }
        }
        return mOkHttpClient;
    }

    public static TranslationService getTranslationService() {
        return new Retrofit.Builder()
                .baseUrl(YOUDAO_URL)
                .client(getClient())
                .addCallAdapterFactory(RxJavaCallAdapterFactory.create())
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(TranslationService.class);
    }

    public static WordSegmentService getWordSegmentService() {
        return new Retrofit.Builder()
                .baseUrl(BASE_URL)
                .client(getClient())
                .addCallAdapterFactory(RxJavaCallAdapterFactory.create())
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(WordSegmentService.class);
    }

    public static OcrService getOcrService() {
        return new Retrofit.Builder()
                .baseUrl(OCR_URL)
                .client(getClient())
                .addCallAdapterFactory(RxJavaCallAdapterFactory.create())
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(OcrService.class);
    }

    private static final Gson gson = new GsonBuilder().setLenient().create();

    public static ImageUploadService getImageUploadService() {
        return new Retrofit.Builder()
                .baseUrl(IMAGE_UPLOAD_URL)
                .client(getClient())
                .addCallAdapterFactory(RxJavaCallAdapterFactory.create())
                .addConverterFactory(GsonConverterFactory.create(gson))
                .build()
                .create(ImageUploadService.class);
    }

    public static PicUploadService getPicUploadService() {
        return new Retrofit.Builder()
                .baseUrl(PIC_UPLOAD_URL)
                .client(getClient())
                .addCallAdapterFactory(RxJavaCallAdapterFactory.create())
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(PicUploadService.class);
    }
}
