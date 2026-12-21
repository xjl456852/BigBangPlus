package com.forfan.bigbang.component.activity;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.widget.PopupMenu;
import androidx.core.widget.ContentLoadingProgressBar;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.screen.CaptureResultActivity;
import com.forfan.bigbang.component.activity.searchengine.SearchEngineActivity;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.entity.SearchEngine;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.SearchEngineUtil;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.UrlCountUtil;
import com.forfan.bigbang.util.ViewUtil;
import com.shang.commonjar.contentProvider.SPHelper;

import java.io.UnsupportedEncodingException;
import java.lang.reflect.Field;
import java.net.URLEncoder;
import java.util.ArrayList;

public class WebActivity extends BaseActivity {
    private static final String TAG = "webActivity";
    private LinearLayout mContentLayout;
    private ObjectAnimator mEnterAnim;
    private FrameLayout mFrameLayout;
    private ContentLoadingProgressBar mProgressBar;
    private TextView mEnginePickerBtn;
    private String mUrl;
    private WebView mWebView;
    private int browserSelection;
    private String mQuery;
    private boolean mReturnedFromEngineManager = false;

    private void initAnim() {
        this.mEnterAnim = ObjectAnimator.ofFloat(this.mFrameLayout, "_enter", new float[]{0.0F, 1.0F}).setDuration(220L);
        this.mEnterAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator anim) {
                float f = ((Float) anim.getAnimatedValue()).floatValue();
                WebActivity.this.mFrameLayout.setScaleX(f);
                WebActivity.this.mFrameLayout.setScaleY(f);
                if (f == 0.0F) {
                    WebActivity.this.mFrameLayout.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    private void initViews() {
        browserSelection = SearchEngineUtil.getInstance().getSelectedIndex();

        this.mEnginePickerBtn = findViewById(R.id.engine_picker_btn);
        if (mEnginePickerBtn != null) {
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(Color.WHITE);
            pill.setCornerRadius(ViewUtil.dp2px(17));
            pill.setStroke(ViewUtil.dp2px(1), Color.parseColor("#CBD5E1"));
            mEnginePickerBtn.setBackground(pill);
            mEnginePickerBtn.setOnClickListener(this::showSearchEngineDropdown);
            updateEnginePickerLabel();
        }

        this.mFrameLayout = findViewById(android.R.id.content);
        this.mContentLayout = findViewById(R.id.content_view);
        mContentLayout.removeAllViews();
        this.mWebView = new WebView(this);
        this.mContentLayout.addView(this.mWebView, -1, -1);
        this.mProgressBar = findViewById(R.id.progress);
        mProgressBar.onAttachedToWindow();

        WebSettings settings = this.mWebView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        }
        this.mWebView.setBackgroundColor(-1);

        findViewById(R.id.finish).setOnClickListener(v -> {
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_BROWSER_EXIT);
            finish();
        });
        findViewById(R.id.open_chrome).setOnClickListener(v -> {
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_BROWSER_TO_SYS_BROWSER);
            Uri uri = getUri();
            if (uri != null) {
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                    intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(intent);
                    finish();
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        });

        LinearLayout.LayoutParams localLayoutParams = (LinearLayout.LayoutParams) this.mWebView.getLayoutParams();
        int i = (int) ViewUtil.dp2px(2.0F);
        localLayoutParams.setMargins(i, 0, i, i);
        this.mWebView.setLayoutParams(localLayoutParams);
        this.mWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void onFormResubmission(WebView view, Message dontResend, Message resend) {
                resend.sendToTarget();
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request != null ? request.getUrl() : null;
                return handleUrlIntercept(u != null ? u.toString() : null);
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrlIntercept(url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (!TextUtils.isEmpty(url)) {
                    mUrl = url;
                }
            }
        });
        this.mWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (newProgress == 100) {
                    WebActivity.this.mProgressBar.hide();
                    return;
                }
                WebActivity.this.mProgressBar.setProgress(newProgress);
                WebActivity.this.mProgressBar.show();
            }
        });
    }

    private boolean handleUrlIntercept(String url) {
        if (TextUtils.isEmpty(url)) return false;
        String lower = url.toLowerCase();
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            mUrl = url;
            return false;
        }
        // Block custom app-jump schemes (baiduboxapp://, zhihu://, intent://) from breaking in-app search
        return true;
    }

    private void updateEnginePickerLabel() {
        if (mEnginePickerBtn == null) return;
        SearchEngine engine = SearchEngineUtil.getInstance().getEngineAt(browserSelection);
        String name = (engine != null && !TextUtils.isEmpty(engine.title)) ? engine.title : "搜索";
        mEnginePickerBtn.setText("🔍 " + name + " ▾");
    }

    private void showSearchEngineDropdown(View anchor) {
        ArrayList<SearchEngine> engines = SearchEngineUtil.getInstance().getSearchEngines();
        PopupMenu popup = new PopupMenu(this, anchor);
        for (int i = 0; i < engines.size(); i++) {
            String prefix = (i == browserSelection) ? "✓ " : "   ";
            popup.getMenu().add(Menu.NONE, i, i, prefix + engines.get(i).title);
        }
        final int manageId = 9999;
        popup.getMenu().add(Menu.NONE, manageId, engines.size(), "⚙ 管理 / 新增搜索引擎…");

        popup.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == manageId) {
                UrlCountUtil.onEvent(UrlCountUtil.CLICK_SETTINGS_SEARCH_ENGINE_WEB);
                mReturnedFromEngineManager = true;
                startActivity(new Intent(WebActivity.this, SearchEngineActivity.class));
                return true;
            }
            if (id >= 0 && id < engines.size()) {
                UrlCountUtil.onEvent(UrlCountUtil.STATE_BROWSER_ENGINES, engines.get(id).title);
                browserSelection = id;
                SPHelper.save(ConstantUtil.BROWSER_SELECTION, id);
                updateEnginePickerLabel();
                mUrl = null;
                ToastUtil.show("已切换搜索引擎：" + engines.get(id).title);
                toLoadUrl("", mQuery);
                return true;
            }
            return false;
        });
        popup.show();
    }

    private Uri getUri() {
        if (!TextUtils.isEmpty(mUrl)) {
            return Uri.parse(mUrl);
        } else if (!TextUtils.isEmpty(mQuery)) {
            return Uri.parse(getUrlStrBySelect(mQuery));
        }
        return null;
    }

    private void toLoadUrl(String url, String query) {
        if (mWebView == null) return;
        if (!TextUtils.isEmpty(url)) {
            mWebView.loadUrl(url);
        } else if (!TextUtils.isEmpty(query)) {
            String url_ = getUrlStrBySelect(query);
            mWebView.loadUrl(url_);
        } else {
            ToastUtil.show(R.string.no_query);
            mWebView.loadUrl("https://m.baidu.com");
        }
    }

    private String getUrlStrBySelect(String query) {
        query = query == null ? "" : query.replaceAll("\n", " ").trim();
        SearchEngine engine = SearchEngineUtil.getInstance().getEngineAt(browserSelection);
        String url = (engine != null && !TextUtils.isEmpty(engine.url))
                ? engine.url : "https://m.baidu.com/s?word=";
        if (!url.startsWith("http")) {
            url = "https://" + url;
        }
        try {
            return url + URLEncoder.encode(query, "utf-8");
        } catch (UnsupportedEncodingException e) {
            e.printStackTrace();
        }
        return url + query;
    }

    private void initWindow() {
        WindowManager.LayoutParams localLayoutParams = getWindow().getAttributes();
        DisplayMetrics localDisplayMetrics = new DisplayMetrics();
        ((WindowManager) getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getMetrics(localDisplayMetrics);
        localLayoutParams.width = ((int) (localDisplayMetrics.widthPixels * 0.92D));
        localLayoutParams.gravity = 17;
        localLayoutParams.height = ((int) (localDisplayMetrics.heightPixels * 0.82D));
        getWindow().setAttributes(localLayoutParams);
        getWindow().setGravity(17);
        getWindow().getAttributes().windowAnimations = R.anim.anim_scale_in;
    }

    private void setConfigCallback(WindowManager paramWindowManager) {
        try {
            Field localField = WebView.class.getDeclaredField("mWebViewCore").getType().getDeclaredField("mBrowserFrame").getType().getDeclaredField("sConfigCallback");
            localField.setAccessible(true);
            Object localObject = localField.get(null);
            if (localObject == null) {
                return;
            }
            localField = localField.getType().getDeclaredField("mWindowManager");
            localField.setAccessible(true);
            localField.set(localObject, paramWindowManager);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onCreate(Bundle paramBundle) {
        super.onCreate(paramBundle);
        setFinishOnTouchOutside(true);
        setContentView(R.layout.activity_web);
        this.mUrl = getIntent().getStringExtra("url");
        this.mQuery = getIntent().getStringExtra("query");
        initWindow();
        initViews();
        initAnim();
        this.mEnterAnim.start();
        if (!TextUtils.isEmpty(mUrl) && mUrl.startsWith(CaptureResultActivity.HTTP_IMAGE_BAIDU_COM)) {
            if (mEnginePickerBtn != null) mEnginePickerBtn.setVisibility(View.GONE);
            findViewById(R.id.title_).setVisibility(View.VISIBLE);
        } else {
            if (mEnginePickerBtn != null) mEnginePickerBtn.setVisibility(View.VISIBLE);
            findViewById(R.id.title_).setVisibility(View.GONE);
        }
        toLoadUrl(mUrl, mQuery);
        setConfigCallback((WindowManager) getApplicationContext().getSystemService(Context.WINDOW_SERVICE));
    }

    @Override
    protected void onResume() {
        super.onResume();
        int latestSel = SearchEngineUtil.getInstance().getSelectedIndex();
        boolean changed = latestSel != browserSelection;
        browserSelection = latestSel;
        updateEnginePickerLabel();
        if (mReturnedFromEngineManager) {
            mReturnedFromEngineManager = false;
            if (changed && !TextUtils.isEmpty(mQuery)) {
                mUrl = null;
                toLoadUrl("", mQuery);
            }
        }
    }

    @Override
    protected void onDestroy() {
        setConfigCallback(null);
        super.onDestroy();
        if (this.mWebView != null) {
            ViewGroup parent = (ViewGroup) this.mWebView.getParent();
            if (parent != null) {
                parent.removeView(this.mWebView);
            }
            this.mWebView.removeAllViews();
            this.mWebView.destroy();
            this.mWebView = null;
        }
        if (mProgressBar != null) {
            mProgressBar.onDetachedFromWindow();
        }
    }

    @Override
    public void onBackPressed() {
        if (mWebView != null && mWebView.canGoBack()) {
            mWebView.goBack();
        } else {
            super.onBackPressed();
            finish();
        }
    }
}
