package com.forfan.bigbang.component.activity;

import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.core.widget.ContentLoadingProgressBar;
import androidx.cardview.widget.CardView;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewStub;
import android.widget.EditText;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.network.RetrofitHelper;
import com.forfan.bigbang.onestep.AppsAdapter;
import com.forfan.bigbang.onestep.ResolveInfoWrap;
import com.forfan.bigbang.translate.SmartTranslator;
import com.forfan.bigbang.util.ClipboardUtils;
import com.forfan.bigbang.util.ColorUtil;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.LocalWordSegmenter;
import com.forfan.bigbang.util.LogUtil;
import com.forfan.bigbang.util.RegexUtil;
import com.forfan.bigbang.util.SearchEngineUtil;
import com.forfan.bigbang.util.SharedIntentHelper;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.UrlCountUtil;
import com.forfan.bigbang.util.ViewUtil;
import com.forfan.bigbang.vault.TextVaultManager;
import com.forfan.bigbang.view.BigBangLayout;
import com.forfan.bigbang.view.BigBangLayoutWrapper;
import com.shang.commonjar.contentProvider.SPHelper;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import rx.android.schedulers.AndroidSchedulers;
import rx.schedulers.Schedulers;

/**
 * Created by penglu on 2016/10/27.
 */

public class BigBangActivity extends BaseActivity {
    public static final String TO_SPLIT_STR = "to_split_str";
    public static final String EXTRA_FROM_VAULT = "extra_from_vault";
    public static final String EXTRA_SOURCE_METHOD = "extra_source_method";
    public static final String EXTRA_PASTE_BACK_MODE = "extra_paste_back_mode";
    private BigBangLayout bigBangLayout;
    private BigBangLayoutWrapper bigBangLayoutWrapper;
    private ContentLoadingProgressBar loading;
    private boolean remainSymbol = true;
    private boolean mPasteBackMode = false;
    private EditText toTrans;
    private EditText transResult;
    private View transRl;
    private TextView transEngineBadge;
    private TextView transLangToggle;
    private String mTransTargetMode = SmartTranslator.TARGET_AUTO;
    private int mTransSeq = 0;
    private String originString;

    private List<String> netWordSegments;
    private boolean hasInitializedMode = false;
    private boolean hasInitializedSpace = false;


    int alpha;
    int lastPickedColor;
    private RecyclerView mAppsRecyclerView;
    private View mAppsRecyclerViewLL;


    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            init();
        } catch (Throwable e) {
            e.printStackTrace();
            ToastUtil.show("打开分词失败: " + e.getMessage());
            finish();
        }
    }

    private void init() {
        boolean fullScreen = SPHelper.getBoolean(ConstantUtil.IS_FULL_SCREEN, false);
        boolean stickHeader = SPHelper.getBoolean(ConstantUtil.IS_STICK_HEADER, false);
        alpha = SPHelper.getInt(ConstantUtil.BIGBANG_ALPHA, 100);
        lastPickedColor = SPHelper.getInt(ConstantUtil.BIGBANG_DIY_BG_COLOR, Color.parseColor("#1E293B"));
        int value = (int) ((alpha / 100.0f) * 255);

        RegexUtil.refreshSymbolSelection();
        if (fullScreen) {
            setTheme(R.style.PreSettingTheme);
            setContentView(R.layout.activity_big_bang);
            getWindow().setBackgroundDrawable(getResources().getDrawable(R.drawable.bigbang_activity_window_full));
            getWindow().getDecorView().setBackgroundColor(Color.argb(value, Color.red(lastPickedColor), Color.green(lastPickedColor), Color.blue(lastPickedColor)));
            showAppList4OneStep();
        } else {
            CardView cardView = new CardView(this);
            View view = LayoutInflater.from(this).inflate(R.layout.activity_big_bang, null, false);
            cardView.setRadius(ViewUtil.dp2px(10));


            cardView.setCardBackgroundColor(Color.argb(value, Color.red(lastPickedColor), Color.green(lastPickedColor), Color.blue(lastPickedColor)));
            cardView.addView(view);

            getWindow().getDecorView().setBackgroundColor(getResources().getColor(R.color.trans));
            setContentView(cardView);

        }


//        CardView cardView = new CardView(this);
//        View view = LayoutInflater.from(this).inflate(R.layout.activity_big_bang, null, false);
//        cardView.setRadius(ViewUtil.dp2px(10));
//
//        int value = (int) ((alpha / 100.0f) * 255);
//        cardView.setCardBackgroundColor(Color.argb(value, Color.red(lastPickedColor), Color.green(lastPickedColor), Color.blue(lastPickedColor)));
//        cardView.addView(view);
//
//        getWindow().getDecorView().setBackgroundColor(getResources().getColor(R.color.trans));
//        setContentView(cardView);

        Intent intent = getIntent();
        String str =null;
        try {
            str = intent.getStringExtra(TO_SPLIT_STR);
        } catch (Throwable e) {
            e.printStackTrace();
        }

        if (TextUtils.isEmpty(str)) {
            String action = intent.getAction();
            String type = intent.getType();
            if (Intent.ACTION_SEND.equals(action) && type != null) {
                if ("text/plain".equals(type)) {
                    String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
                    str = sharedText;
                }
            }
        }

        if (TextUtils.isEmpty(str)) {
            finish();
            return;
        }

        // Auto-save every captured text into local History by default (skip if opened from History itself)
        mPasteBackMode = intent.getBooleanExtra(EXTRA_PASTE_BACK_MODE, false);
        boolean fromVault = intent.getBooleanExtra(EXTRA_FROM_VAULT, false);
        if (!fromVault) {
            String sourceMethod = intent.getStringExtra(EXTRA_SOURCE_METHOD);
            if (TextUtils.isEmpty(sourceMethod)) {
                sourceMethod = "分词捕获";
            }
            TextVaultManager.getInstance(this).addEntry("", "自动保存记录", str, sourceMethod);
        }
        if (mPasteBackMode) {
            ToastUtil.show("✨ 选词后点击复制，将自动回填粘贴到输入框");
        }

        mSelectText = str;

        remainSymbol = SPHelper.getBoolean(ConstantUtil.REMAIN_SYMBOL, true);


        int text = SPHelper.getInt(ConstantUtil.TEXT_SIZE, ConstantUtil.DEFAULT_TEXT_SIZE);
        int line = SPHelper.getInt(ConstantUtil.LINE_MARGIN, ConstantUtil.DEFAULT_LINE_MARGIN);
        int item = SPHelper.getInt(ConstantUtil.ITEM_MARGIN, ConstantUtil.DEFAULT_ITEM_MARGIN);
        int padding = SPHelper.getInt(ConstantUtil.ITEM_PADDING, (int) ViewUtil.dp2px(ConstantUtil.DEFAULT_ITEM_PADDING));


        bigBangLayout = (BigBangLayout) findViewById(R.id.bigbang);
        loading = (ContentLoadingProgressBar) findViewById(R.id.loading);
        bigBangLayoutWrapper = (BigBangLayoutWrapper) findViewById(R.id.bigbang_wrap);


        loading.show();
        bigBangLayout.reset();
        bigBangLayoutWrapper.setVisibility(View.GONE);
        if (fullScreen) {
            bigBangLayoutWrapper.setFullScreenMode(true);
        }
        bigBangLayoutWrapper.setStickHeader(stickHeader);

        bigBangLayout.setTextSize(text);
        bigBangLayout.setLineSpace(line);
        bigBangLayout.setItemSpace(item);
        bigBangLayout.setTextPadding(padding);
//        bigBangLayoutWrapper.setBackgroundColorWithAlpha(lastPickedColor, alpha);


//        if (!remainSymbol){
//            str = str.replaceAll("[,\\./:\"\\\\\\[\\]\\|`~!@#\\$%\\^&\\*\\(\\)_\\+=<->\\?;'，。、；：‘’“”【】《》？\\{\\}！￥…（）—=]","");
//        }
        bigBangLayoutWrapper.setShowSymbol(remainSymbol);
        bigBangLayoutWrapper.setShowSection(SPHelper.getBoolean(ConstantUtil.REMAIN_SECTION, false));
        bigBangLayoutWrapper.setShowSpace(SPHelper.getBoolean(ConstantUtil.REMAIN_SPACE, true));
        hasInitializedSpace = true;
        originString = str;
        String finalStr = str;
        bigBangLayoutWrapper.setActionListener(bigBangActionListener);
        bigBangLayoutWrapper.onSwitchType(SPHelper.getBoolean(ConstantUtil.DEFAULT_LOCAL, false));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        netWordSegments = null;
        originString=null;
        hasInitializedMode = false;
        hasInitializedSpace = false;
        init();
    }

    private void showAppList4OneStep() {
        mAppsRecyclerView = findViewById(R.id.app_list);
        mAppsRecyclerViewLL = findViewById(R.id.app_list_ll);
        if (SPHelper.getBoolean(ConstantUtil.IS_STICK_SHAREBAR, true)) {
            mAppsRecyclerViewLL.setVisibility(View.VISIBLE);
            mAppsRecyclerView.setLayoutManager(new LinearLayoutManager(this));
            List<ResolveInfoWrap> addedItems = SharedIntentHelper.listFilterIntents(this);
            mAppsRecyclerView.setHasFixedSize(true);
            mAppsRecyclerView.setItemAnimator(new DefaultItemAnimator());
            AppsAdapter appsAdapter = new AppsAdapter(this);
            appsAdapter.setItems(addedItems);
            appsAdapter.setOnItemClickListener(item -> {
                if (!TextUtils.isEmpty(mSelectText)) {
                    try {
                        SharedIntentHelper.share(BigBangActivity.this, item, mSelectText);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                } else {
                    ToastUtil.show("请选择文字");
                }
            });
            ItemTouchHelper helper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
                    ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
                @Override
                public boolean onMove(RecyclerView recyclerView, RecyclerView.ViewHolder viewHolder, RecyclerView.ViewHolder target) {
                    int fromPosition = viewHolder.getBindingAdapterPosition();
                    int toPosition = target.getBindingAdapterPosition();
                    if (fromPosition >= 0 && toPosition >= 0) {
                        Collections.swap(addedItems, fromPosition, toPosition);
                        appsAdapter.notifyItemMoved(fromPosition, toPosition);
                        SharedIntentHelper.saveShareAppIndexs2Sp(addedItems, BigBangActivity.this);
                        return true;
                    }
                    return false;
                }

                @Override
                public void onSwiped(RecyclerView.ViewHolder viewHolder, int direction) {
                }
            });
            helper.attachToRecyclerView(mAppsRecyclerView);
            mAppsRecyclerView.setAdapter(appsAdapter);

        } else {
            mAppsRecyclerViewLL.setVisibility(View.GONE);
        }

    }

    private void getSegment(final String str) {
        // 100% local offline Jieba (349k dict + HMM Viterbi) async off UI thread
        loading.show();
        bigBangLayoutWrapper.setVisibility(View.GONE);
        LocalWordSegmenter.segmentSmartAsync(str, txts -> {
            if (isFinishing() || isDestroyed() || !TextUtils.equals(str, originString)) {
                return;
            }
            netWordSegments = txts;
            bigBangLayout.reset();
            for (String t : txts) {
                bigBangLayout.addTextItem(t);
            }
            loading.hide();
            bigBangLayoutWrapper.setVisibility(View.VISIBLE);
        });
    }

    private String mSelectText;
    BigBangLayoutWrapper.ActionListener bigBangActionListener = new BigBangLayoutWrapper.ActionListener() {


        @Override
        public void onSelected(String text) {
            mSelectText = text;
        }

        @Override
        public void onSearch(String text) {
            if (TextUtils.isEmpty(text)) {
                text = originString;
            }
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_BIGBANG_SEARCH);
            boolean isUrl = false;
            Uri uri = null;
            try {
//                    Pattern p = Pattern.compile("^(http|www|ftp|)?(://)?(\\w+(-\\w+)*)(\\.(\\w+(-\\w+)*))*((:\\d+)?)(/(\\w+(-\\w+)*))*(\\.?(\\w)*)(\\?)?(((\\w*%)*(\\w*\\?)*(\\w*:)*(\\w*\\+)*(\\w*\\.)*(\\w*&)*(\\w*-)*(\\w*=)*(\\w*%)*(\\w*\\?)*(\\w*:)*(\\w*\\+)*(\\w*\\.)*(\\w*&)*(\\w*-)*(\\w*=)*)*(\\w*)*)$", Pattern.CASE_INSENSITIVE );
                Pattern p = Pattern.compile("^((https?|ftp|news):\\/\\/)?([a-z]([a-z0-9\\-]*[\\.。])+([a-z]{2}|aero|arpa|biz|com|coop|edu|gov|info|int|jobs|mil|museum|name|nato|net|org|pro|travel)|(([0-9]|[1-9][0-9]|1[0-9]{2}|2[0-4][0-9]|25[0-5])\\.){3}([0-9]|[1-9][0-9]|1[0-9]{2}|2[0-4][0-9]|25[0-5]))(\\/[a-z0-9_\\-\\.~]+)*(\\/([a-z0-9_\\-\\.]*)(\\?[a-z0-9+_\\-\\.%=&]*)?)?(#[a-z][a-z0-9_]*)?$", Pattern.CASE_INSENSITIVE);
                Matcher matcher = p.matcher(text);
                if (!matcher.matches()) {
                    uri = Uri.parse(SearchEngineUtil.getInstance().getSearchEngines().get(SPHelper.getInt(ConstantUtil.BROWSER_SELECTION,0)).url + URLEncoder.encode(text, "utf-8"));
                    isUrl = false;
                } else {
                    uri = Uri.parse(text);
                    if (!text.startsWith("http"))
                        text = "http://" + text;
                    isUrl = true;
                }

                boolean t = SPHelper.getBoolean(ConstantUtil.USE_LOCAL_WEBVIEW, true);
                Intent intent;
                if (t) {
                    intent = new Intent();
                    if (isUrl) {
                        intent.putExtra("url", text);
                    } else {
                        intent.putExtra("query", text);
                    }
                    intent.setClass(BigBangActivity.this, WebActivity.class);
                    startActivity(intent);
                } else {
                    intent = new Intent(Intent.ACTION_VIEW, uri);
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(intent);
                    finish();
                }
            } catch (Exception e) {
                e.printStackTrace();
                Intent intent = new Intent();
                if (isUrl) {
                    intent.putExtra("url", text);
                } else {
                    intent.putExtra("query", text);
                }
                intent.setClass(BigBangActivity.this, WebActivity.class);
                startActivity(intent);
            }

        }

        @Override
        public void onShare(String text) {
            if (TextUtils.isEmpty(text)) {
                text = originString;
            }
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_BIGBANG_SHARAE);

//                Intent sharingIntent = new Intent(android.content.Intent.ACTION_SEND);
//                sharingIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
//                sharingIntent.setType("text/plain");
//                sharingIntent.putExtra(Intent.EXTRA_TEXT, text);
            SharedIntentHelper.sendShareIntent(BigBangActivity.this, text);
//                finish();
        }

        @Override
        public void onCopy(String text) {
            if (TextUtils.isEmpty(text)) {
                text = originString;
            }
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_BIGBANG_COPY);

            final String finalText = text;
            final boolean pasteBack = mPasteBackMode;
            final android.content.Context appCtx = getApplicationContext();

            // Always record every copied BigBang selection into History & arm Anti-Hijack Shield
            TextVaultManager vault = TextVaultManager.getInstance(appCtx);
            vault.addEntry("", "分词复制", finalText, "分词复制");
            vault.armClipboardGuard(finalText, "");

            Intent intent = new Intent(ConstantUtil.BROADCAST_SET_TO_CLIPBOARD);
            intent.putExtra(ConstantUtil.BROADCAST_SET_TO_CLIPBOARD_MSG, finalText);
            intent.setPackage(appCtx.getPackageName());
            sendBroadcast(intent);

            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    vault.markSelfClipboardWrite(finalText);
                    ClipboardUtils.setText(appCtx, finalText);
                    if (!pasteBack) {
                        ToastUtil.show("已复制并存入历史");
                    }
                    if (!isFinishing() && !isDestroyed()) {
                        finish();
                    }
                    if (pasteBack) {
                        new Handler(Looper.getMainLooper()).postDelayed(() -> {
                            Intent pasteIntent = new Intent(ConstantUtil.VAULT_PASTE_TO_INPUT_BROADCAST);
                            pasteIntent.setPackage(appCtx.getPackageName());
                            pasteIntent.putExtra(ConstantUtil.EXTRA_PASTE_TEXT, finalText);
                            appCtx.sendBroadcast(pasteIntent);
                        }, 260);
                    }
                }
            }, 80);
        }

        @Override
        public void onTrans(String text) {
            if (mAppsRecyclerView != null)
                mAppsRecyclerViewLL.setVisibility(View.GONE);
            if (TextUtils.isEmpty(text)) {
                text = originString;
            }
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_BIGBANG_TRANSLATE);

//                loading.show();
            if (transRl == null) {
                ViewStub viewStub = (ViewStub) findViewById(R.id.trans_view_stub);
                viewStub.inflate();
                transRl = findViewById(R.id.trans_rl);
                toTrans = (EditText) findViewById(R.id.to_translate);
                transResult = (EditText) findViewById(R.id.translate_result);
                transEngineBadge = (TextView) findViewById(R.id.trans_engine_badge);
                transLangToggle = (TextView) findViewById(R.id.trans_lang_toggle);
                TextView title = (TextView) findViewById(R.id.title);

                int propColor = ColorUtil.getPropertyTextColor(lastPickedColor, alpha);
                title.setTextColor(propColor);
                toTrans.setTextColor(propColor);
                transResult.setTextColor(propColor);

                if (transLangToggle != null) {
                    transLangToggle.setOnClickListener(v -> cycleTranslateTargetMode());
                }
                findViewById(R.id.trans_again).setOnClickListener(v -> {
                    if (!TextUtils.isEmpty(toTrans.getText())) {
                        translate(toTrans.getText().toString());
                    }
                    ViewUtil.hideInputMethod(toTrans);
                });
                View copyBtn = findViewById(R.id.trans_copy_btn);
                if (copyBtn != null) {
                    copyBtn.setOnClickListener(v -> {
                        String res = transResult != null ? transResult.getText().toString().trim() : "";
                        if (TextUtils.isEmpty(res) || res.startsWith("正在翻译")) {
                            ToastUtil.show("暂无可复制译文");
                            return;
                        }
                        TextVaultManager vault = TextVaultManager.getInstance(getApplicationContext());
                        vault.addEntry("", "翻译结果", res, "智能翻译");
                        vault.markSelfClipboardWrite(res);
                        ClipboardUtils.setText(getApplicationContext(), res);
                        ToastUtil.show("已复制译文并存入历史");
                    });
                }
                View backBtn = findViewById(R.id.trans_back_btn);
                if (backBtn != null) {
                    backBtn.setOnClickListener(v -> onBackPressed());
                }
            }
            translate(text);
        }

        @Override
        public void onDrag() {
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_BIGBANG_DRAG);
        }

        @Override
        public void onSwitchType(boolean isLocal) {
            showSegment(isLocal);
            if (hasInitializedMode) {
                ToastUtil.show(isLocal ? "离线逐字拆分模式" : "Jieba 离线智能分词（35万词库）");
            }
            hasInitializedMode = true;
        }

        @Override
        public void onSwitchSymbol(boolean isShow) {
            SPHelper.save(ConstantUtil.REMAIN_SYMBOL, isShow);
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_BIGBANG_REMAIN_SYMBOL);
        }

        @Override
        public void onSwitchSection(boolean isShow) {
            SPHelper.save(ConstantUtil.REMAIN_SECTION, isShow);
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_BIGBANG_REMAIN_SECTION);
        }

        @Override
        public void onSwitchSpace(boolean isShow) {
            SPHelper.save(ConstantUtil.REMAIN_SPACE, isShow);
            if (hasInitializedSpace) {
                ToastUtil.show(isShow ? "保留空格：开（复制时保留原空格）" : "保留空格：关（复制时自动去除空格）");
            }
        }

        @Override
        public void onDragSelection() {
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_BIGBANG_DRAG_SELECTION);

        }
    };

    private void showSegment(boolean isLocal) {
        loading.show();
        UrlCountUtil.onEvent(UrlCountUtil.CLICK_BIGBANG_SWITCH_TYPE);
        bigBangLayout.reset();
        if (!isLocal) {
            if (netWordSegments == null) {
                getSegment(originString);
            } else {
                for (String t : netWordSegments) {
                    bigBangLayout.addTextItem(t);
                }
                loading.hide();
                bigBangLayoutWrapper.setVisibility(View.VISIBLE);
            }
        } else {
            List<String> txts = getLocalSegments(originString);
            for (String t : txts) {
                bigBangLayout.addTextItem(t);
            }
            loading.hide();
            bigBangLayoutWrapper.setVisibility(View.VISIBLE);
        }
    }

    @NonNull
    private List<String> getLocalSegments(String str) {
        return LocalWordSegmenter.segmentFine(str);
    }

    private void cycleTranslateTargetMode() {
        String label;
        if (SmartTranslator.TARGET_AUTO.equals(mTransTargetMode)) {
            mTransTargetMode = SmartTranslator.TARGET_ZH;
            label = "→ 译为中文 ▾";
        } else if (SmartTranslator.TARGET_ZH.equals(mTransTargetMode)) {
            mTransTargetMode = SmartTranslator.TARGET_EN;
            label = "→ 译为英文 ▾";
        } else if (SmartTranslator.TARGET_EN.equals(mTransTargetMode)) {
            mTransTargetMode = SmartTranslator.TARGET_JA;
            label = "→ 译为日语 ▾";
        } else if (SmartTranslator.TARGET_JA.equals(mTransTargetMode)) {
            mTransTargetMode = SmartTranslator.TARGET_KO;
            label = "→ 译为韩语 ▾";
        } else {
            mTransTargetMode = SmartTranslator.TARGET_AUTO;
            label = "自动中英 ▾";
        }
        if (transLangToggle != null) {
            transLangToggle.setText(label);
        }
        if (toTrans != null && !TextUtils.isEmpty(toTrans.getText())) {
            translate(toTrans.getText().toString());
        }
    }

    private void translate(String text) {
        if (TextUtils.isEmpty(text)) {
            transResult.setText("");
            return;
        }
        bigBangLayoutWrapper.setVisibility(View.GONE);
        transRl.setVisibility(View.VISIBLE);
        toTrans.setText(text);
        toTrans.setSelection(text.length());
        transResult.setText("正在翻译（离线词典 + 微软 Bing LLM 翻译）…");
        if (transEngineBadge != null) {
            transEngineBadge.setText("引擎：离线 ECDICT 全量词典 + 多路免费神经翻译");
        }
        final int seq = ++mTransSeq;
        SmartTranslator.translateAsync(this, text, mTransTargetMode, result -> {
            if (isFinishing() || isDestroyed() || seq != mTransSeq) return;
            if (transResult != null && result != null) {
                transResult.setText(result.translatedText);
            }
            if (transEngineBadge != null && result != null && !TextUtils.isEmpty(result.engineName)) {
                transEngineBadge.setText("引擎：" + result.engineName);
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (bigBangLayoutWrapper != null && bigBangLayoutWrapper.getVisibility() == View.GONE) {
            boolean stickSharebar = SPHelper.getBoolean(ConstantUtil.IS_STICK_SHAREBAR, false);
            if (mAppsRecyclerViewLL != null)
                mAppsRecyclerViewLL.setVisibility(stickSharebar ? View.VISIBLE : View.GONE);
            bigBangLayoutWrapper.setVisibility(View.VISIBLE);
            if (transRl != null) {
                transRl.setVisibility(View.GONE);
            }
        } else {
            super.onBackPressed();
        }
    }
}
