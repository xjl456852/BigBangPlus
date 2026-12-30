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
import android.view.Menu;
import android.view.View;
import android.view.ViewStub;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.RelativeLayout;
import android.widget.TextView;
import androidx.appcompat.widget.PopupMenu;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.searchengine.SearchEngineActivity;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.entity.SearchEngine;
import com.forfan.bigbang.network.RetrofitHelper;
import com.forfan.bigbang.onestep.AppsAdapter;
import com.forfan.bigbang.onestep.ResolveInfoWrap;
import com.forfan.bigbang.translate.OfflineChineseDictionary;
import com.forfan.bigbang.translate.PronunciationPlayer;
import com.forfan.bigbang.translate.SmartTranslator;
import com.forfan.bigbang.util.BootStartGate;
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
    public static final String EXTRA_SOURCE_PACKAGE = "extra_source_package";
    public static final String EXTRA_PASTE_BACK_MODE = "extra_paste_back_mode";
    public static final String EXTRA_OPEN_DICT_DIRECT = "extra_open_dict_direct";
    public static final String EXTRA_OPEN_TRANS_DIRECT = "extra_open_trans_direct";
    private static final String SP_KEY_TRANS_TARGET_MODE = "sp_trans_target_mode";

    private String mSourcePackage = "";

    private BigBangLayout bigBangLayout;
    private BigBangLayoutWrapper bigBangLayoutWrapper;
    private ContentLoadingProgressBar loading;
    private boolean remainSymbol = true;
    private boolean mPasteBackMode = false;
    private boolean mDirectToolMode = false;
    private boolean mIsCnDictMode = false;
    private EditText toTrans;
    private EditText transResult;
    private View transRl;
    private TextView transTitleTv;
    private TextView transEngineBadge;
    private TextView transLangToggle;
    private TextView tabTranslate;
    private TextView tabCnDict;
    private TextView transCopyBtn;
    private TextView transBackBtn;
    private View transAudioBar;
    private TextView transPhoneticTv;
    private TextView btnSpeakUk;
    private TextView btnSpeakUs;
    private TextView btnSpeakCn;
    private String mSpeakEnglishText = "";
    private String mSpeakChineseText = "";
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
        BootStartGate.authorizeCurrentBootAndWake(this);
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

        boolean openDictDirect = intent != null && intent.getBooleanExtra(EXTRA_OPEN_DICT_DIRECT, false);
        boolean openTransDirect = intent != null && intent.getBooleanExtra(EXTRA_OPEN_TRANS_DIRECT, false);
        mDirectToolMode = openDictDirect || openTransDirect;
        mTransTargetMode = SPHelper.getString(SP_KEY_TRANS_TARGET_MODE, SmartTranslator.TARGET_AUTO);

        if (TextUtils.isEmpty(str) && !mDirectToolMode) {
            finish();
            return;
        }
        if (str == null) {
            str = "";
        }

        mSourcePackage = intent != null ? intent.getStringExtra(EXTRA_SOURCE_PACKAGE) : "";
        if (TextUtils.isEmpty(mSourcePackage) || getPackageName().equals(mSourcePackage)) {
            String lastPkg = com.forfan.bigbang.component.service.BigBangMonitorService.getLastForegroundPackage();
            if (!TextUtils.isEmpty(lastPkg) && !getPackageName().equals(lastPkg)) {
                mSourcePackage = lastPkg;
            } else {
                mSourcePackage = "";
            }
        }

        // Auto-save every captured text into local History by default (skip if opened from History or standalone Dict)
        mPasteBackMode = intent != null && intent.getBooleanExtra(EXTRA_PASTE_BACK_MODE, false);
        boolean fromVault = intent != null && intent.getBooleanExtra(EXTRA_FROM_VAULT, false);
        if (!fromVault && !TextUtils.isEmpty(str)) {
            String sourceMethod = intent != null ? intent.getStringExtra(EXTRA_SOURCE_METHOD) : null;
            if (TextUtils.isEmpty(sourceMethod)) {
                sourceMethod = "分词捕获";
            }
            TextVaultManager.getInstance(this).addEntry(mSourcePackage, "自动保存记录", str, sourceMethod);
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

        bigBangLayoutWrapper.setShowSymbol(remainSymbol);
        bigBangLayoutWrapper.setShowSection(SPHelper.getBoolean(ConstantUtil.REMAIN_SECTION, false));
        bigBangLayoutWrapper.setShowSpace(SPHelper.getBoolean(ConstantUtil.REMAIN_SPACE, true));
        hasInitializedSpace = true;
        originString = str;
        bigBangLayoutWrapper.setActionListener(bigBangActionListener);

        if (mDirectToolMode) {
            loading.hide();
            bigBangLayoutWrapper.setVisibility(View.GONE);
            if (mAppsRecyclerViewLL != null) {
                mAppsRecyclerViewLL.setVisibility(View.GONE);
            }
            openUnifiedLookupPanel(openDictDirect, str);
        } else {
            bigBangLayoutWrapper.onSwitchType(SPHelper.getBoolean(ConstantUtil.DEFAULT_LOCAL, false));
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        netWordSegments = null;
        originString = null;
        transRl = null;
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
                    SearchEngine engine = SearchEngineUtil.getInstance().getSelectedEngine();
                    String baseUrl = engine != null && !TextUtils.isEmpty(engine.url)
                            ? engine.url : "https://m.baidu.com/s?word=";
                    uri = Uri.parse(baseUrl + URLEncoder.encode(text, "utf-8"));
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

            // Always record every copied BigBang selection into History & arm Active Anti-Hijack Shield with real source package!
            TextVaultManager vault = TextVaultManager.getInstance(appCtx);
            vault.addEntry(mSourcePackage, "分词复制", finalText, "分词复制");
            vault.armClipboardGuard(finalText, mSourcePackage);

            Intent intent = new Intent(ConstantUtil.BROADCAST_SET_TO_CLIPBOARD);
            intent.putExtra(ConstantUtil.BROADCAST_SET_TO_CLIPBOARD_MSG, finalText);
            intent.setPackage(appCtx.getPackageName());
            sendBroadcast(intent);

            // Write clipboard synchronously while BigBangActivity holds foreground window focus!
            vault.markSelfClipboardWrite(finalText);
            ClipboardUtils.setText(appCtx, finalText);
            com.forfan.bigbang.shizuku.PrivilegedClipboardMonitor.getInstance().setPrimaryClipText(finalText);

            if (!pasteBack) {
                ToastUtil.show("已复制并存入历史（" + finalText.length() + " 字，防替换盾已护航）");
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

        @Override
        public void onSearchLongClick(View anchor, String text) {
            final String queryText = TextUtils.isEmpty(text) ? originString : text;
            showSearchEnginePickerPopup(anchor, queryText);
        }

        @Override
        public void onTrans(String text) {
            if (mAppsRecyclerView != null && mAppsRecyclerViewLL != null) {
                mAppsRecyclerViewLL.setVisibility(View.GONE);
            }
            if (TextUtils.isEmpty(text)) {
                text = originString;
            }
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_BIGBANG_TRANSLATE);
            openUnifiedLookupPanel(false, text);
        }

        @Override
        public void onDict(String text) {
            if (mAppsRecyclerView != null && mAppsRecyclerViewLL != null) {
                mAppsRecyclerViewLL.setVisibility(View.GONE);
            }
            if (TextUtils.isEmpty(text)) {
                text = originString;
            }
            openUnifiedLookupPanel(true, text);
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

    private void showSearchEnginePickerPopup(View anchor, final String queryText) {
        ArrayList<SearchEngine> engines = SearchEngineUtil.getInstance().getSearchEngines();
        int curIdx = SearchEngineUtil.getInstance().getSelectedIndex();
        PopupMenu menu = new PopupMenu(this, anchor != null ? anchor : bigBangLayoutWrapper);
        for (int i = 0; i < engines.size(); i++) {
            String title = (i == curIdx ? "✓ " : "   ") + engines.get(i).title;
            menu.getMenu().add(Menu.NONE, i, i, title);
        }
        final int manageId = 9999;
        menu.getMenu().add(Menu.NONE, manageId, engines.size(), "⚙ 管理 / 新增搜索引擎…");
        menu.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == manageId) {
                startActivity(new Intent(BigBangActivity.this, SearchEngineActivity.class));
                return true;
            }
            if (id >= 0 && id < engines.size()) {
                SPHelper.save(ConstantUtil.BROWSER_SELECTION, id);
                ToastUtil.show("已切换搜索引擎：" + engines.get(id).title);
                bigBangActionListener.onSearch(queryText);
                return true;
            }
            return false;
        });
        menu.show();
    }

    private void ensureTransPanelInflated() {
        if (transRl != null) {
            return;
        }
        ViewStub viewStub = (ViewStub) findViewById(R.id.trans_view_stub);
        if (viewStub != null) {
            viewStub.inflate();
        }
        transRl = findViewById(R.id.trans_rl);
        toTrans = (EditText) findViewById(R.id.to_translate);
        transResult = (EditText) findViewById(R.id.translate_result);
        transEngineBadge = (TextView) findViewById(R.id.trans_engine_badge);
        transLangToggle = (TextView) findViewById(R.id.trans_lang_toggle);
        transTitleTv = (TextView) findViewById(R.id.title);
        tabTranslate = (TextView) findViewById(R.id.tab_translate);
        tabCnDict = (TextView) findViewById(R.id.tab_cn_dict);
        transCopyBtn = (TextView) findViewById(R.id.trans_copy_btn);
        transBackBtn = (TextView) findViewById(R.id.trans_back_btn);
        transAudioBar = findViewById(R.id.trans_audio_bar);
        transPhoneticTv = (TextView) findViewById(R.id.trans_phonetic_tv);
        btnSpeakUk = (TextView) findViewById(R.id.btn_speak_uk);
        btnSpeakUs = (TextView) findViewById(R.id.btn_speak_us);
        btnSpeakCn = (TextView) findViewById(R.id.btn_speak_cn);

        if (btnSpeakUk != null) {
            btnSpeakUk.setOnClickListener(v -> {
                if (!TextUtils.isEmpty(mSpeakEnglishText)) {
                    PronunciationPlayer.speakEnglishUk(this, mSpeakEnglishText);
                }
            });
        }
        if (btnSpeakUs != null) {
            btnSpeakUs.setOnClickListener(v -> {
                if (!TextUtils.isEmpty(mSpeakEnglishText)) {
                    PronunciationPlayer.speakEnglishUs(this, mSpeakEnglishText);
                }
            });
        }
        if (btnSpeakCn != null) {
            btnSpeakCn.setOnClickListener(v -> {
                if (!TextUtils.isEmpty(mSpeakChineseText)) {
                    PronunciationPlayer.speakChinese(this, mSpeakChineseText);
                }
            });
        }

        int propColor = ColorUtil.getPropertyTextColor(lastPickedColor, alpha);
        if (transTitleTv != null) transTitleTv.setTextColor(propColor);
        if (toTrans != null) toTrans.setTextColor(propColor);
        if (transResult != null) transResult.setTextColor(propColor);

        if (transLangToggle != null) {
            transLangToggle.setText(SmartTranslator.getTargetPillLabel(mTransTargetMode));
            transLangToggle.setOnClickListener(this::showTranslateTargetDropdown);
        }
        if (tabTranslate != null) {
            tabTranslate.setOnClickListener(v -> {
                String q = toTrans != null ? toTrans.getText().toString() : "";
                openUnifiedLookupPanel(false, q);
            });
        }
        if (tabCnDict != null) {
            tabCnDict.setOnClickListener(v -> {
                String q = toTrans != null ? toTrans.getText().toString() : "";
                openUnifiedLookupPanel(true, q);
            });
        }
        View againBtn = findViewById(R.id.trans_again);
        if (againBtn != null) {
            againBtn.setOnClickListener(v -> {
                String q = toTrans != null ? toTrans.getText().toString() : "";
                if (!TextUtils.isEmpty(q)) {
                    runActivePanelQuery(q);
                }
                if (toTrans != null) ViewUtil.hideInputMethod(toTrans);
            });
        }
        if (toTrans != null) {
            toTrans.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    String q = toTrans.getText().toString();
                    if (!TextUtils.isEmpty(q)) {
                        runActivePanelQuery(q);
                    }
                    ViewUtil.hideInputMethod(toTrans);
                    return true;
                }
                return false;
            });
        }
        if (transCopyBtn != null) {
            transCopyBtn.setOnClickListener(v -> {
                String res = transResult != null ? transResult.getText().toString().trim() : "";
                if (TextUtils.isEmpty(res) || res.startsWith("正在翻译") || res.startsWith("正在检索")) {
                    ToastUtil.show("暂无可复制内容");
                    return;
                }
                String label = mIsCnDictMode ? "词典释义" : "翻译结果";
                String method = mIsCnDictMode ? "离线词典" : "智能翻译";
                TextVaultManager vault = TextVaultManager.getInstance(getApplicationContext());
                vault.addEntry("", label, res, method);
                vault.markSelfClipboardWrite(res);
                ClipboardUtils.setText(getApplicationContext(), res);
                ToastUtil.show("已复制" + (mIsCnDictMode ? "释义" : "译文") + "并存入历史");
            });
        }
        if (transBackBtn != null) {
            transBackBtn.setOnClickListener(v -> onBackPressed());
        }
    }

    private void showTranslateTargetDropdown(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        String[] modes = SmartTranslator.ALL_TARGET_MODES;
        String[] labels = SmartTranslator.ALL_TARGET_MENU_LABELS;
        for (int i = 0; i < modes.length; i++) {
            boolean active = modes[i].equals(mTransTargetMode);
            menu.getMenu().add(Menu.NONE, i, i, (active ? "✓ " : "   ") + labels[i]);
        }
        menu.setOnMenuItemClickListener(item -> {
            int idx = item.getItemId();
            if (idx >= 0 && idx < modes.length) {
                mTransTargetMode = modes[idx];
                SPHelper.save(SP_KEY_TRANS_TARGET_MODE, mTransTargetMode);
                if (transLangToggle != null) {
                    transLangToggle.setText(SmartTranslator.getTargetPillLabel(mTransTargetMode));
                }
                if (toTrans != null && !TextUtils.isEmpty(toTrans.getText())) {
                    translate(toTrans.getText().toString());
                }
                return true;
            }
            return false;
        });
        menu.show();
    }

    private void openUnifiedLookupPanel(boolean cnDictMode, String text) {
        ensureTransPanelInflated();
        mIsCnDictMode = cnDictMode;
        if (bigBangLayoutWrapper != null) {
            bigBangLayoutWrapper.setVisibility(View.GONE);
        }
        if (transRl != null) {
            transRl.setVisibility(View.VISIBLE);
        }

        // Update tab visuals
        if (tabTranslate != null && tabCnDict != null) {
            tabTranslate.setBackgroundColor(cnDictMode ? Color.TRANSPARENT : Color.parseColor("#FF00897B"));
            tabTranslate.setTextColor(cnDictMode ? Color.parseColor("#CCFFFFFF") : Color.WHITE);
            tabCnDict.setBackgroundColor(cnDictMode ? Color.parseColor("#FF00897B") : Color.TRANSPARENT);
            tabCnDict.setTextColor(cnDictMode ? Color.WHITE : Color.parseColor("#CCFFFFFF"));
        }
        if (transLangToggle != null) {
            transLangToggle.setVisibility(cnDictMode ? View.GONE : View.VISIBLE);
            transLangToggle.setText(SmartTranslator.getTargetPillLabel(mTransTargetMode));
        }
        if (transTitleTv != null) {
            transTitleTv.setText(cnDictMode ? "离线中英词典 · 字典 · 成语（音标/拼音）" : "离线词典 + 智能翻译（带音标/发音）");
        }
        if (toTrans != null) {
            toTrans.setHint(cnDictMode
                    ? "输入英文单词、汉字、词语、成语、首字母(如 hldj) 或整句注音"
                    : "输入或修改待翻译文字（支持英/美真人与离线发音）");
        }
        if (transCopyBtn != null) {
            transCopyBtn.setText(cnDictMode ? "复制释义" : "复制译文");
        }
        if (transBackBtn != null) {
            boolean standaloneEmpty = mDirectToolMode && TextUtils.isEmpty(originString);
            transBackBtn.setText(standaloneEmpty ? "关闭" : "返回分词");
        }

        String safeText = text == null ? "" : text;
        if (toTrans != null) {
            toTrans.setText(safeText);
            toTrans.setSelection(safeText.length());
        }
        if (TextUtils.isEmpty(safeText.trim())) {
            updatePronunciationBar("", "", "");
            if (transEngineBadge != null) {
                transEngineBadge.setText(cnDictMode
                        ? "离线库：ECDICT 77万英文(带音标) · 新华字典 · 汉语词典 · 成语 3.1万条"
                        : "引擎：离线 ECDICT 全量词典 + 多路免费神经翻译（支持英/美音标与发音）");
            }
            if (transResult != null) {
                transResult.setText(cnDictMode
                        ? "请输入任意英文单词/词组、汉字、词语、成语、首字母（如 hldj）或整段中文，点右上角图标或回车立即离线查询。\n\n示例：\n• 英文：apple / algorithm（离线查国际音标、释义 + 英/美真人/离线发音）\n• 单字：龘 / 饕 / 行（查拼音、部首、笔画、繁体、释义、英文、组词）\n• 词语：韬光养晦 / 银行（查多音字拼音、现代汉语释义、对应英文）\n• 成语：画龙点睛 或 hldj（查拼音、释义、出处、例句）"
                        : "请输入待翻译文本，支持中英自动互译、10 种目标语言下拉直选、英/美双音标及真人/离线发音。");
            }
            return;
        }
        runActivePanelQuery(safeText);
    }

    private void updatePronunciationBar(String phoneticLine, String enText, String cnText) {
        mSpeakEnglishText = enText == null ? "" : enText.trim();
        mSpeakChineseText = cnText == null ? "" : cnText.trim();
        String ipa = phoneticLine == null ? "" : phoneticLine.trim();

        boolean hasEn = !TextUtils.isEmpty(mSpeakEnglishText);
        boolean hasCn = !TextUtils.isEmpty(mSpeakChineseText);
        boolean hasIpa = !TextUtils.isEmpty(ipa);

        if (transAudioBar == null) return;
        if (!hasEn && !hasCn && !hasIpa) {
            transAudioBar.setVisibility(View.GONE);
            return;
        }
        transAudioBar.setVisibility(View.VISIBLE);
        if (transPhoneticTv != null) {
            if (hasIpa) {
                transPhoneticTv.setText(ipa);
            } else if (hasEn) {
                transPhoneticTv.setText("英文发音（真人/离线）");
            } else {
                transPhoneticTv.setText("中文语音朗读");
            }
        }
        if (btnSpeakUk != null) {
            btnSpeakUk.setVisibility(hasEn ? View.VISIBLE : View.GONE);
        }
        if (btnSpeakUs != null) {
            btnSpeakUs.setVisibility(hasEn ? View.VISIBLE : View.GONE);
        }
        if (btnSpeakCn != null) {
            btnSpeakCn.setVisibility(hasCn ? View.VISIBLE : View.GONE);
        }
    }

    private void runActivePanelQuery(String text) {
        if (mIsCnDictMode) {
            lookupChineseDictionary(text);
        } else {
            translate(text);
        }
    }

    private void lookupChineseDictionary(String text) {
        if (TextUtils.isEmpty(text)) {
            if (transResult != null) transResult.setText("");
            updatePronunciationBar("", "", "");
            return;
        }
        updatePronunciationBar("", "", "");
        if (transResult != null) {
            transResult.setText("正在检索本地离线中英词典 / 新华字典 / 现代汉语词典 / 成语大词典…");
        }
        if (transEngineBadge != null) {
            transEngineBadge.setText("引擎：全离线中英词典（ECDICT 音标 + 标准声调拼音，0流量）");
        }
        final int seq = ++mTransSeq;
        OfflineChineseDictionary.lookupAsync(this, text, result -> {
            if (isFinishing() || isDestroyed() || seq != mTransSeq) return;
            if (transResult != null && result != null) {
                transResult.setText(result.formattedText);
            }
            if (transEngineBadge != null && result != null && !TextUtils.isEmpty(result.badge)) {
                transEngineBadge.setText("引擎：" + result.badge);
            }
            if (result != null) {
                updatePronunciationBar(result.phoneticLine, result.speakableEnglish, result.speakableChinese);
            }
        });
    }

    private void translate(String text) {
        if (TextUtils.isEmpty(text)) {
            if (transResult != null) transResult.setText("");
            updatePronunciationBar("", "", "");
            return;
        }
        if (bigBangLayoutWrapper != null) bigBangLayoutWrapper.setVisibility(View.GONE);
        if (transRl != null) transRl.setVisibility(View.VISIBLE);
        if (toTrans != null && !TextUtils.equals(toTrans.getText().toString(), text)) {
            toTrans.setText(text);
            toTrans.setSelection(text.length());
        }
        updatePronunciationBar("", "", "");
        if (transResult != null) {
            transResult.setText("正在翻译（离线词典 + 微软 Bing LLM 翻译）…");
        }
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
            if (result != null) {
                updatePronunciationBar(result.phoneticLine, result.speakableEnglish, result.speakableChinese);
            }
        });
    }

    @Override
    protected void onDestroy() {
        PronunciationPlayer.stop();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        PronunciationPlayer.stop();
        if (mDirectToolMode && TextUtils.isEmpty(originString)) {
            finish();
            return;
        }
        if (bigBangLayoutWrapper != null && bigBangLayoutWrapper.getVisibility() == View.GONE) {
            boolean stickSharebar = SPHelper.getBoolean(ConstantUtil.IS_STICK_SHAREBAR, false);
            if (mAppsRecyclerViewLL != null)
                mAppsRecyclerViewLL.setVisibility(stickSharebar ? View.VISIBLE : View.GONE);
            bigBangLayoutWrapper.setVisibility(View.VISIBLE);
            if (transRl != null) {
                transRl.setVisibility(View.GONE);
            }
            if (netWordSegments == null && !TextUtils.isEmpty(originString)) {
                bigBangLayoutWrapper.onSwitchType(SPHelper.getBoolean(ConstantUtil.DEFAULT_LOCAL, false));
            }
        } else {
            super.onBackPressed();
        }
    }
}
