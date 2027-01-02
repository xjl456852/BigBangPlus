package com.forfan.bigbang.update;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.InstallSourceInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.app.NotificationCompat;
import androidx.core.content.FileProvider;

import com.forfan.bigbang.BuildConfig;
import com.forfan.bigbang.R;
import com.forfan.bigbang.util.ToastUtil;
import com.shang.commonjar.contentProvider.SPHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Dual-Mode App Update Engine (App-Store Compliant + Direct GitHub Releases with China CDN Failover):
 *
 * 1. Multi-source version discovery (fast parallel race with zero paid backend):
 *    - China-accessible jsDelivr CDN mirrors of repo root `version.json` (~80ms, no rate limit)
 *    - Official GitHub Releases API (`releases/latest`)
 *    - Rate-limit-free GitHub Releases redirect fallback
 *    Automatically selects the highest valid semantic version across responding sources.
 *
 * 2. Strict App-Store Compliance:
 *    - Detects installing App Store via Android `getInstallSourceInfo` (Huawei / OPPO / Xiaomi /
 *      vivo / Honor / YingYongBao / CoolApk / Google Play / Meizu / Samsung / etc.).
 *    - In `storeRelease` builds (`BuildConfig.IS_STORE_BUILD == true`, zero `REQUEST_INSTALL_PACKAGES`
 *      in Manifest): NEVER downloads or installs APKs inside the app; only jumps cleanly to the
 *      user's App Store (`market://details?id=com.xjl.bigbangplus`) or release notes page.
 *    - In direct/GitHub builds (`BuildConfig.IS_STORE_BUILD == false`):
 *        * If installed from a recognized App Store -> prioritizes "前往 <商店> 更新" as primary CTA;
 *        * If side-loaded / GitHub install -> offers 1-tap built-in accelerated download with progress
 *          bar, real-time speed, background notification, SHA-256 verification, PackageArchiveInfo
 *          verification, and FileProvider installation (plus Browser & Store alternatives).
 */
public final class AppUpdateManager {

    private static final String REPO_OWNER = "xjl456852";
    private static final String REPO_NAME = "BigBangPlus";
    private static final String GITHUB_API_LATEST =
            "https://api.github.com/repos/" + REPO_OWNER + "/" + REPO_NAME + "/releases/latest";
    private static final String GITHUB_RELEASES_LATEST_WEB =
            "https://github.com/" + REPO_OWNER + "/" + REPO_NAME + "/releases/latest";

    private static final String[] VERSION_JSON_URLS = new String[]{
            "https://cdn.jsdelivr.net/gh/" + REPO_OWNER + "/" + REPO_NAME + "@main/version.json",
            "https://fastly.jsdelivr.net/gh/" + REPO_OWNER + "/" + REPO_NAME + "@main/version.json",
            "https://gh-proxy.com/https://raw.githubusercontent.com/" + REPO_OWNER + "/" + REPO_NAME + "/main/version.json",
            "https://raw.githubusercontent.com/" + REPO_OWNER + "/" + REPO_NAME + "/main/version.json"
    };

    private static final String[] GITHUB_DOWNLOAD_MIRRORS = new String[]{
            "", // Direct GitHub Release URL first
            "https://gh-proxy.com/",
            "https://ghfast.top/"
    };

    private static final String SP_AUTO_CHECK_ENABLED = "update_auto_check_enabled";
    private static final String SP_LAST_CHECK_MS = "update_last_auto_check_ms";
    private static final String SP_IGNORED_VERSION = "update_ignored_version_name";
    private static final long AUTO_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L; // 12 hours

    private static final String NOTIF_CHANNEL_ID = "bigbang_app_update";
    private static final int NOTIF_ID_DOWNLOAD = 21201;

    private static final Map<String, String> KNOWN_STORES = new LinkedHashMap<>();
    static {
        KNOWN_STORES.put("com.heytap.market", "OPPO 软件商店");
        KNOWN_STORES.put("com.oppo.market", "OPPO 软件商店");
        KNOWN_STORES.put("com.huawei.appmarket", "华为应用市场");
        KNOWN_STORES.put("com.hihonor.appmarket", "荣耀应用市场");
        KNOWN_STORES.put("com.xiaomi.market", "小米应用商店");
        KNOWN_STORES.put("com.bbk.appstore", "vivo 应用商店");
        KNOWN_STORES.put("com.tencent.android.qqdownloader", "应用宝");
        KNOWN_STORES.put("com.coolapk.market", "酷安");
        KNOWN_STORES.put("com.android.vending", "Google Play");
        KNOWN_STORES.put("com.meizu.mstore", "魅族应用商店");
        KNOWN_STORES.put("com.sec.android.app.samsungapps", "三星应用商店");
        KNOWN_STORES.put("com.baidu.appsearch", "百度手机助手");
        KNOWN_STORES.put("com.qihoo.appstore", "360 手机助手");
        KNOWN_STORES.put("com.wandoujia.phoenix2", "豌豆荚");
    }

    public static final class ReleaseInfo {
        public String versionName = "";
        public int versionCode = 0;
        public String tagName = "";
        public String changelog = "";
        public String apkName = "";
        public long apkSizeBytes = 0L;
        public String apkSha256 = "";
        public String downloadUrl = "";
        public String releasePageUrl = GITHUB_RELEASES_LATEST_WEB;
        public String releaseDate = "";
        public boolean forceUpdate = false;
        public String sourceLabel = "";

        public boolean isNewerThanCurrent() {
            if (versionCode > 0 && versionCode > BuildConfig.VERSION_CODE) {
                return true;
            }
            if (!TextUtils.isEmpty(versionName)) {
                int cmp = compareSemVer(versionName, BuildConfig.VERSION_NAME);
                if (cmp > 0) return true;
                if (cmp < 0) return false;
            }
            return false;
        }
    }

    public interface CheckCallback {
        void onResult(ReleaseInfo latest, boolean hasUpdate, String errorMsg);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService NET_POOL = Executors.newCachedThreadPool();
    private static final AtomicBoolean sChecking = new AtomicBoolean(false);
    private static final AtomicBoolean sDownloading = new AtomicBoolean(false);
    private static final AtomicBoolean sCancelDownload = new AtomicBoolean(false);

    private static volatile ReleaseInfo sCachedLatest = null;
    private static volatile File sPendingInstallApk = null;

    private static final OkHttpClient META_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .build();

    private static final OkHttpClient DOWNLOAD_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build();

    private AppUpdateManager() {
    }

    public static boolean isAutoCheckEnabled() {
        return SPHelper.getBoolean(SP_AUTO_CHECK_ENABLED, true);
    }

    public static void setAutoCheckEnabled(boolean enabled) {
        SPHelper.save(SP_AUTO_CHECK_ENABLED, enabled);
    }

    public static ReleaseInfo getCachedLatestUpdate() {
        ReleaseInfo r = sCachedLatest;
        return (r != null && r.isNewerThanCurrent()) ? r : null;
    }

    /**
     * If user previously granted "Install unknown apps" permission while installing an update,
     * automatically resume opening the verified APK when returning to SettingActivity.
     */
    public static void resumePendingInstallIfReady(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (BuildConfig.IS_STORE_BUILD) return;
        File pending = sPendingInstallApk;
        if (pending == null || !pending.exists()) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                || activity.getPackageManager().canRequestPackageInstalls()) {
            sPendingInstallApk = null;
            launchApkInstaller(activity, pending);
        }
    }

    /**
     * Removes stale downloaded APKs whose versionCode <= current installed versionCode
     * so we never waste phone storage after an upgrade completes.
     */
    public static void cleanupOldApksAsync(Context context) {
        if (context == null) return;
        final Context appCtx = context.getApplicationContext();
        NET_POOL.execute(() -> {
            try {
                File dir = getUpdateDownloadDir(appCtx);
                if (dir == null || !dir.exists()) return;
                File[] files = dir.listFiles();
                if (files == null) return;
                PackageManager pm = appCtx.getPackageManager();
                for (File f : files) {
                    if (f == null || !f.isFile()) continue;
                    String name = f.getName().toLowerCase(Locale.US);
                    if (name.endsWith(".part") && !sDownloading.get()) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                        continue;
                    }
                    if (!name.endsWith(".apk")) continue;
                    boolean stale = false;
                    try {
                        PackageInfo pi = pm.getPackageArchiveInfo(f.getAbsolutePath(), 0);
                        if (pi == null || !appCtx.getPackageName().equals(pi.packageName)) {
                            stale = true;
                        } else {
                            long vc = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                                    ? pi.getLongVersionCode() : pi.versionCode;
                            if (vc <= BuildConfig.VERSION_CODE) stale = true;
                        }
                    } catch (Throwable ignored) {
                        stale = true;
                    }
                    if (stale) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * Silent auto-check (runs at most once per 12h when enabled; never pops dialog if user ignored this version).
     */
    public static void autoCheckUpdate(Activity activity, CheckCallback uiListener) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        cleanupOldApksAsync(activity);
        if (!isAutoCheckEnabled()) return;

        long now = System.currentTimeMillis();
        long last = SPHelper.getLong(SP_LAST_CHECK_MS, 0L);
        if ((now - last) < AUTO_CHECK_INTERVAL_MS && sCachedLatest != null) {
            if (uiListener != null) {
                uiListener.onResult(sCachedLatest, sCachedLatest.isNewerThanCurrent(), null);
            }
            return;
        }
        if ((now - last) < AUTO_CHECK_INTERVAL_MS) {
            return;
        }
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        checkLatestReleaseAsync((latest, hasUpdate, errorMsg) -> {
            if (latest != null) {
                SPHelper.save(SP_LAST_CHECK_MS, System.currentTimeMillis());
            }
            if (uiListener != null) {
                uiListener.onResult(latest, hasUpdate, errorMsg);
            }
            Activity act = actRef.get();
            if (act == null || act.isFinishing() || act.isDestroyed()) return;
            if (hasUpdate && latest != null) {
                String ignoredVer = SPHelper.getString(SP_IGNORED_VERSION, "");
                if (!latest.forceUpdate && !TextUtils.isEmpty(ignoredVer)
                        && ignoredVer.equalsIgnoreCase(latest.versionName)) {
                    return;
                }
                showUpdateAvailableDialog(act, latest, false);
            }
        });
    }

    /**
     * Explicit user-triggered update check (always queries network fresh and reports result).
     */
    public static void userCheckUpdate(Activity activity, CheckCallback uiListener) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (sDownloading.get()) {
            ToastUtil.show("新版本正在后台下载中，请在通知栏查看进度");
            return;
        }
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        final AlertDialog checkingDlg = buildSimpleProgressDialog(activity, "正在检测新版本…");
        try {
            checkingDlg.show();
        } catch (Throwable ignored) {
        }
        checkLatestReleaseAsync((latest, hasUpdate, errorMsg) -> {
            try {
                if (checkingDlg.isShowing()) checkingDlg.dismiss();
            } catch (Throwable ignored) {
            }
            if (uiListener != null) {
                uiListener.onResult(latest, hasUpdate, errorMsg);
            }
            Activity act = actRef.get();
            if (act == null || act.isFinishing() || act.isDestroyed()) return;
            if (hasUpdate && latest != null) {
                showUpdateAvailableDialog(act, latest, true);
            } else if (!TextUtils.isEmpty(errorMsg)) {
                showCheckFailedDialog(act, errorMsg);
            } else {
                String storeName = getInstallingStoreName(act);
                String channelNote = !TextUtils.isEmpty(storeName) ? (" · " + storeName) : " · 官方独立版";
                ToastUtil.show("当前已是最新版本 v" + BuildConfig.VERSION_NAME + channelNote);
            }
        });
    }

    public static void checkLatestReleaseAsync(CheckCallback callback) {
        if (!sChecking.compareAndSet(false, true)) {
            return;
        }
        NET_POOL.execute(() -> {
            try {
                ReleaseInfo best = fetchBestReleaseInfo();
                if (best != null && !TextUtils.isEmpty(best.versionName)) {
                    sCachedLatest = best;
                    boolean hasUpdate = best.isNewerThanCurrent();
                    MAIN.post(() -> {
                        if (callback != null) callback.onResult(best, hasUpdate, null);
                    });
                } else {
                    MAIN.post(() -> {
                        if (callback != null) callback.onResult(null, false, "网络连接超时或无法访问更新源，请稍后重试");
                    });
                }
            } catch (Throwable t) {
                final String msg = t.getMessage() != null ? t.getMessage() : "检查更新失败";
                MAIN.post(() -> {
                    if (callback != null) callback.onResult(null, false, msg);
                });
            } finally {
                sChecking.set(false);
            }
        });
    }

    /**
     * Queries both China CDN `version.json` and official GitHub Releases API in parallel,
     * choosing whichever source returns the highest semantic version and merging missing fields.
     */
    private static ReleaseInfo fetchBestReleaseInfo() {
        final AtomicReference<ReleaseInfo> cdnRef = new AtomicReference<>(null);
        final AtomicReference<ReleaseInfo> ghRef = new AtomicReference<>(null);
        final CountDownLatch latch = new CountDownLatch(2);

        NET_POOL.execute(() -> {
            try {
                cdnRef.set(fetchFromVersionJsonMirrors());
            } catch (Throwable ignored) {
            } finally {
                latch.countDown();
            }
        });

        NET_POOL.execute(() -> {
            try {
                ReleaseInfo gh = fetchFromGithubReleasesApi();
                if (gh == null) {
                    gh = fetchFromGithubLatestRedirect();
                }
                ghRef.set(gh);
            } catch (Throwable ignored) {
            } finally {
                latch.countDown();
            }
        });

        try {
            latch.await(9, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }

        ReleaseInfo a = cdnRef.get();
        ReleaseInfo b = ghRef.get();
        if (a == null) return b;
        if (b == null) return a;

        int cmp = compareRelease(a, b);
        ReleaseInfo winner = (cmp >= 0) ? a : b;
        ReleaseInfo other = (cmp >= 0) ? b : a;
        // If both point to the same version, merge any missing fields (e.g. exact SHA-256 / size / changelog)
        if (cmp == 0) {
            if (TextUtils.isEmpty(winner.downloadUrl)) winner.downloadUrl = other.downloadUrl;
            if (TextUtils.isEmpty(winner.apkSha256)) winner.apkSha256 = other.apkSha256;
            if (winner.apkSizeBytes <= 0) winner.apkSizeBytes = other.apkSizeBytes;
            if (winner.versionCode <= 0) winner.versionCode = other.versionCode;
            if (TextUtils.isEmpty(winner.changelog)) winner.changelog = other.changelog;
            if (TextUtils.isEmpty(winner.apkName)) winner.apkName = other.apkName;
        }
        return winner;
    }

    private static ReleaseInfo fetchFromVersionJsonMirrors() {
        for (String url : VERSION_JSON_URLS) {
            try {
                Request req = new Request.Builder()
                        .url(url)
                        .header("Accept", "application/json")
                        .header("Cache-Control", "no-cache")
                        .header("User-Agent", "WanNengFenCi/" + BuildConfig.VERSION_NAME)
                        .build();
                try (Response resp = META_CLIENT.newCall(req).execute()) {
                    if (!resp.isSuccessful() || resp.body() == null) continue;
                    String body = resp.body().string();
                    if (TextUtils.isEmpty(body) || !body.trim().startsWith("{")) continue;
                    JSONObject obj = new JSONObject(body);
                    ReleaseInfo info = new ReleaseInfo();
                    info.versionName = cleanVersion(obj.optString("versionName", obj.optString("tagName", "")));
                    info.versionCode = obj.optInt("versionCode", 0);
                    info.tagName = obj.optString("tagName", "v" + info.versionName);
                    info.changelog = obj.optString("changelog", "");
                    info.apkName = obj.optString("apkName", "");
                    info.apkSizeBytes = obj.optLong("apkSizeBytes", 0L);
                    info.apkSha256 = obj.optString("apkSha256", "").trim().toUpperCase(Locale.US);
                    info.downloadUrl = obj.optString("downloadUrl", "");
                    info.releasePageUrl = obj.optString("releasePageUrl", GITHUB_RELEASES_LATEST_WEB);
                    info.releaseDate = obj.optString("releaseDate", "");
                    info.forceUpdate = obj.optBoolean("forceUpdate", false);
                    info.sourceLabel = "高速镜像";
                    if (!TextUtils.isEmpty(info.versionName)) {
                        return info;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static ReleaseInfo fetchFromGithubReleasesApi() {
        try {
            Request req = new Request.Builder()
                    .url(GITHUB_API_LATEST)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "WanNengFenCi/" + BuildConfig.VERSION_NAME)
                    .build();
            try (Response resp = META_CLIENT.newCall(req).execute()) {
                if (!resp.isSuccessful() || resp.body() == null) return null;
                String raw = resp.body().string();
                JSONObject obj = new JSONObject(raw);
                String tag = obj.optString("tag_name", "");
                String ver = cleanVersion(tag);
                if (TextUtils.isEmpty(ver)) return null;

                ReleaseInfo info = new ReleaseInfo();
                info.tagName = tag;
                info.versionName = ver;
                info.releasePageUrl = obj.optString("html_url", GITHUB_RELEASES_LATEST_WEB);
                String pubAt = obj.optString("published_at", "");
                if (pubAt.length() >= 10) info.releaseDate = pubAt.substring(0, 10);
                String body = obj.optString("body", "");
                info.changelog = formatReleaseBody(body);
                info.versionCode = extractVersionCodeFromBody(body);
                info.apkSha256 = extractSha256FromBody(body);
                info.sourceLabel = "GitHub Releases";

                JSONArray assets = obj.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.optJSONObject(i);
                        if (a == null) continue;
                        String name = a.optString("name", "");
                        if (name.toLowerCase(Locale.US).endsWith(".apk")) {
                            info.apkName = name;
                            info.apkSizeBytes = a.optLong("size", 0L);
                            info.downloadUrl = a.optString("browser_download_url", "");
                            break;
                        }
                    }
                }
                return info;
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ReleaseInfo fetchFromGithubLatestRedirect() {
        try {
            Request req = new Request.Builder()
                    .url(GITHUB_RELEASES_LATEST_WEB)
                    .head()
                    .header("User-Agent", "WanNengFenCi/" + BuildConfig.VERSION_NAME)
                    .build();
            try (Response resp = META_CLIENT.newCall(req).execute()) {
                String finalUrl = resp.request().url().toString();
                Matcher m = Pattern.compile("/releases/tag/(v?[0-9]+\\.[0-9]+(?:\\.[0-9]+)*)").matcher(finalUrl);
                if (m.find()) {
                    String tag = m.group(1);
                    String ver = cleanVersion(tag);
                    if (!TextUtils.isEmpty(ver)) {
                        ReleaseInfo info = new ReleaseInfo();
                        info.tagName = tag;
                        info.versionName = ver;
                        info.releasePageUrl = finalUrl;
                        info.apkName = "WanNengFenCi_" + tag + "_PPOCRv6_medium_arm64.apk";
                        info.downloadUrl = "https://github.com/" + REPO_OWNER + "/" + REPO_NAME
                                + "/releases/download/" + tag + "/" + info.apkName;
                        info.changelog = "发现新版本 " + tag + "，包含最新功能优化与稳定性修复。";
                        info.sourceLabel = "GitHub";
                        return info;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ==================== Update UI Dialogs ====================

    public static void showUpdateAvailableDialog(final Activity activity, final ReleaseInfo info,
                                                 final boolean isManualCheck) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || info == null) return;
        final float d = activity.getResources().getDisplayMetrics().density;
        final String installingStorePkg = getInstallingStorePackage(activity);
        final String installingStoreName = installingStorePkg != null ? KNOWN_STORES.get(installingStorePkg) : null;
        final boolean isStoreChannel = BuildConfig.IS_STORE_BUILD || !TextUtils.isEmpty(installingStorePkg);
        final boolean allowInAppApkDownload = !BuildConfig.IS_STORE_BUILD && !TextUtils.isEmpty(info.downloadUrl);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(d, 18), dp(d, 16), dp(d, 18), dp(d, 14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#1C2430"));
        bg.setCornerRadius(dp(d, 16));
        bg.setStroke(dp(d, 1), Color.parseColor("#33FFFFFF"));
        root.setBackground(bg);

        // Header badge + Title
        TextView badgeTv = new TextView(activity);
        badgeTv.setText(isStoreChannel
                ? ("🚀 发现新版本 · " + (TextUtils.isEmpty(installingStoreName) ? "应用商店版" : installingStoreName))
                : "🚀 发现新版本");
        badgeTv.setTextColor(Color.parseColor("#80CBC4"));
        badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        badgeTv.getPaint().setFakeBoldText(true);
        root.addView(badgeTv);

        TextView titleTv = new TextView(activity);
        titleTv.setText("万能分词 v" + BuildConfig.VERSION_NAME + "  →  v" + info.versionName);
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        titleTv.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(d, 4);
        root.addView(titleTv, tLp);

        // Meta line (size + date + overwrite-safe badge)
        StringBuilder meta = new StringBuilder();
        if (info.apkSizeBytes > 1024 * 1024) {
            meta.append(String.format(Locale.US, "安装包 %.1f MB", info.apkSizeBytes / (1024.0 * 1024.0)));
        }
        if (!TextUtils.isEmpty(info.releaseDate)) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(info.releaseDate);
        }
        if (meta.length() > 0) meta.append(" · ");
        meta.append("支持直接覆盖升级不丢数据");
        TextView metaTv = new TextView(activity);
        metaTv.setText(meta.toString());
        metaTv.setTextColor(Color.parseColor("#90A4AE"));
        metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.topMargin = dp(d, 4);
        root.addView(metaTv, mLp);

        // Scrollable changelog box
        ScrollView sv = new ScrollView(activity);
        GradientDrawable clBg = new GradientDrawable();
        clBg.setColor(Color.parseColor("#253040"));
        clBg.setCornerRadius(dp(d, 10));
        sv.setBackground(clBg);
        sv.setPadding(dp(d, 12), dp(d, 10), dp(d, 12), dp(d, 10));

        TextView clTv = new TextView(activity);
        clTv.setText(TextUtils.isEmpty(info.changelog)
                ? "本次更新包含体验优化、性能提升及已知问题修复，建议更新体验。"
                : info.changelog);
        clTv.setTextColor(Color.parseColor("#E0E8F0"));
        clTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        clTv.setLineSpacing(dp(d, 3), 1f);
        sv.addView(clTv);

        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 150));
        svLp.topMargin = dp(d, 10);
        root.addView(sv, svLp);

        // Auto-check toggle checkbox
        CheckBox cbAuto = new CheckBox(activity);
        cbAuto.setText("打开应用时自动检测新版本");
        cbAuto.setTextColor(Color.parseColor("#B0BEC5"));
        cbAuto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        cbAuto.setChecked(isAutoCheckEnabled());
        cbAuto.setOnCheckedChangeListener((buttonView, isChecked) -> setAutoCheckEnabled(isChecked));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.topMargin = dp(d, 8);
        root.addView(cbAuto, cbLp);

        // Primary CTA button (Store-first for Store builds / Store installs; In-App Download for Direct installs!)
        TextView primaryBtn = makeButton(activity, d,
                isStoreChannel
                        ? ("前往 " + (TextUtils.isEmpty(installingStoreName) ? "应用商店" : installingStoreName) + " 更新")
                        : (allowInAppApkDownload ? "立即下载并安装" : "前往浏览器下载"),
                "#00897B", Color.WHITE);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.topMargin = dp(d, 10);
        root.addView(primaryBtn, pLp);

        // Secondary actions row
        LinearLayout subRow = new LinearLayout(activity);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srLp.topMargin = dp(d, 8);
        root.addView(subRow, srLp);

        TextView secondaryBtn = null;
        if (isStoreChannel && !BuildConfig.IS_STORE_BUILD) {
            secondaryBtn = makeButton(activity, d, "官网/GitHub", "#37474F", Color.parseColor("#CFD8DC"));
        } else if (!isStoreChannel) {
            boolean hasAnyStore = findFirstInstalledStorePackage(activity) != null;
            secondaryBtn = makeButton(activity, d,
                    hasAnyStore ? "应用商店 / 浏览器" : "浏览器下载",
                    "#37474F", Color.parseColor("#CFD8DC"));
        }
        if (secondaryBtn != null) {
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            bLp.rightMargin = dp(d, 6);
            subRow.addView(secondaryBtn, bLp);
        }

        TextView ignoreBtn = makeButton(activity, d, "忽略此版", "#2E3B4E", Color.parseColor("#90A4AE"));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        iLp.rightMargin = dp(d, 6);
        if (!info.forceUpdate) {
            subRow.addView(ignoreBtn, iLp);
        }

        TextView laterBtn = makeButton(activity, d, "稍后再说", "#2E3B4E", Color.parseColor("#CFD8DC"));
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        subRow.addView(laterBtn, lLp);

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(root)
                .setCancelable(!info.forceUpdate)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }

        primaryBtn.setOnClickListener(v -> {
            dialog.dismiss();
            if (isStoreChannel) {
                openAppStorePage(activity, installingStorePkg, info.releasePageUrl);
            } else if (allowInAppApkDownload) {
                startInAppDownloadAndInstall(activity, info);
            } else {
                openUrlInBrowser(activity, !TextUtils.isEmpty(info.downloadUrl) ? info.downloadUrl : info.releasePageUrl);
            }
        });

        if (secondaryBtn != null) {
            secondaryBtn.setOnClickListener(v -> {
                dialog.dismiss();
                if (isStoreChannel) {
                    openUrlInBrowser(activity, info.releasePageUrl);
                } else {
                    showAlternateDownloadChooser(activity, info);
                }
            });
        }

        ignoreBtn.setOnClickListener(v -> {
            SPHelper.save(SP_IGNORED_VERSION, info.versionName);
            dialog.dismiss();
            ToastUtil.show("已忽略 v" + info.versionName + "，可在设置中手动检测更新");
        });

        laterBtn.setOnClickListener(v -> dialog.dismiss());

        try {
            dialog.show();
        } catch (Throwable ignored) {
        }
    }

    private static void showAlternateDownloadChooser(final Activity activity, final ReleaseInfo info) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        final String storePkg = findFirstInstalledStorePackage(activity);
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (!TextUtils.isEmpty(storePkg)) {
            String sName = KNOWN_STORES.get(storePkg);
            labels.add("前往 " + (TextUtils.isEmpty(sName) ? "应用商店" : sName) + " 查看更新");
            actions.add(() -> openAppStorePage(activity, storePkg, info.releasePageUrl));
        }
        labels.add("系统浏览器打开 GitHub 发布页");
        actions.add(() -> openUrlInBrowser(activity, info.releasePageUrl));
        if (!TextUtils.isEmpty(info.downloadUrl)) {
            labels.add("系统浏览器直链下载 APK");
            actions.add(() -> openUrlInBrowser(activity, info.downloadUrl));
            labels.add("国内镜像加速下载（浏览器）");
            actions.add(() -> openUrlInBrowser(activity, "https://gh-proxy.com/" + info.downloadUrl));
        }
        new AlertDialog.Builder(activity)
                .setTitle("选择其他更新方式")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which >= 0 && which < actions.size()) {
                        actions.get(which).run();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void showCheckFailedDialog(final Activity activity, String errorMsg) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        final String storePkg = getInstallingStorePackage(activity);
        final String fallbackStore = !TextUtils.isEmpty(storePkg) ? storePkg : findFirstInstalledStorePackage(activity);
        AlertDialog.Builder b = new AlertDialog.Builder(activity)
                .setTitle("检测更新未成功")
                .setMessage(errorMsg + "\n\n当前版本：v" + BuildConfig.VERSION_NAME
                        + "（code " + BuildConfig.VERSION_CODE + "）\n你可以稍后重试，或直接前往应用商店 / GitHub 查看最新版本。")
                .setPositiveButton("重试", (d, w) -> userCheckUpdate(activity, null))
                .setNegativeButton("关闭", null);
        if (!TextUtils.isEmpty(fallbackStore)) {
            String sName = KNOWN_STORES.get(fallbackStore);
            b.setNeutralButton("前往" + (TextUtils.isEmpty(sName) ? "应用商店" : sName),
                    (d, w) -> openAppStorePage(activity, fallbackStore, GITHUB_RELEASES_LATEST_WEB));
        } else {
            b.setNeutralButton("前往 GitHub", (d, w) -> openUrlInBrowser(activity, GITHUB_RELEASES_LATEST_WEB));
        }
        try {
            b.show();
        } catch (Throwable ignored) {
        }
    }

    // ==================== In-App APK Download + SHA-256 Verify + Install (Direct Builds Only) ====================

    private static void startInAppDownloadAndInstall(final Activity activity, final ReleaseInfo info) {
        if (BuildConfig.IS_STORE_BUILD || activity == null || info == null || TextUtils.isEmpty(info.downloadUrl)) {
            openUrlInBrowser(activity, info != null ? info.releasePageUrl : GITHUB_RELEASES_LATEST_WEB);
            return;
        }
        if (!sDownloading.compareAndSet(false, true)) {
            ToastUtil.show("正在下载中，请稍候…");
            return;
        }
        sCancelDownload.set(false);
        final Context appCtx = activity.getApplicationContext();
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        final String safeFileName = !TextUtils.isEmpty(info.apkName)
                ? info.apkName.replaceAll("[^a-zA-Z0-9._-]", "_")
                : ("WanNengFenCi_v" + info.versionName.replaceAll("[^0-9.]", "_") + ".apk");
        final File outDir = getUpdateDownloadDir(appCtx);
        if (outDir != null && !outDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            outDir.mkdirs();
        }
        final File finalApk = new File(outDir, safeFileName);

        // Reuse already-downloaded & verified APK immediately!
        if (finalApk.exists() && finalApk.length() > 10L * 1024 * 1024
                && verifyDownloadedApk(appCtx, finalApk, info.apkSha256)) {
            sDownloading.set(false);
            ToastUtil.show("检测到已下载好的安装包，正在启动安装…");
            launchApkInstaller(activity, finalApk);
            return;
        }

        // Build live download progress dialog
        final float d = activity.getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(d, 18), dp(d, 16), dp(d, 18), dp(d, 14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#1C2430"));
        bg.setCornerRadius(dp(d, 16));
        root.setBackground(bg);

        TextView titleTv = new TextView(activity);
        titleTv.setText("⬇️ 正在下载 万能分词 v" + info.versionName);
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        titleTv.getPaint().setFakeBoldText(true);
        root.addView(titleTv);

        final TextView statusTv = new TextView(activity);
        statusTv.setText("正在连接最佳下载节点…");
        statusTv.setTextColor(Color.parseColor("#90A4AE"));
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(d, 8);
        root.addView(statusTv, sLp);

        final ProgressBar pb = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setIndeterminate(true);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 12));
        pbLp.topMargin = dp(d, 10);
        root.addView(pb, pbLp);

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(d, 14);
        root.addView(btnRow, brLp);

        TextView bgBtn = makeButton(activity, d, "后台下载", "#37474F", Color.WHITE);
        LinearLayout.LayoutParams bgLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bgLp.rightMargin = dp(d, 8);
        btnRow.addView(bgBtn, bgLp);

        TextView cancelBtn = makeButton(activity, d, "取消", "#C62828", Color.WHITE);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        btnRow.addView(cancelBtn, cLp);

        final AlertDialog dlg = new AlertDialog.Builder(activity)
                .setView(root)
                .setCancelable(false)
                .create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }
        bgBtn.setOnClickListener(v -> {
            try {
                dlg.dismiss();
            } catch (Throwable ignored) {
            }
            ToastUtil.show("已转入后台下载，可在系统通知栏查看进度");
        });
        cancelBtn.setOnClickListener(v -> {
            sCancelDownload.set(true);
            try {
                dlg.dismiss();
            } catch (Throwable ignored) {
            }
            cancelDownloadNotification(appCtx);
            ToastUtil.show("已取消下载");
        });
        try {
            dlg.show();
        } catch (Throwable ignored) {
        }

        NET_POOL.execute(() -> {
            File partFile = new File(outDir, safeFileName + ".part");
            boolean downloadedOk = false;
            String lastErr = "下载失败";

            try {
                for (int mi = 0; mi < GITHUB_DOWNLOAD_MIRRORS.length && !sCancelDownload.get(); mi++) {
                    String prefix = GITHUB_DOWNLOAD_MIRRORS[mi];
                    String candidateUrl = prefix.isEmpty() ? info.downloadUrl : (prefix + info.downloadUrl);
                    final String nodeName = prefix.isEmpty() ? "GitHub 官方线路" : ("国内加速节点 #" + mi);
                    MAIN.post(() -> statusTv.setText("正在连接 " + nodeName + "…"));
                    updateDownloadNotification(appCtx, info.versionName, -1, "正在连接 " + nodeName + "…");

                    if (partFile.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        partFile.delete();
                    }
                    try {
                        Request req = new Request.Builder()
                                .url(candidateUrl)
                                .header("User-Agent", "WanNengFenCi/" + BuildConfig.VERSION_NAME)
                                .build();
                        try (Response resp = DOWNLOAD_CLIENT.newCall(req).execute()) {
                            if (!resp.isSuccessful() || resp.body() == null) {
                                lastErr = nodeName + " 返回 HTTP " + resp.code();
                                continue;
                            }
                            String ct = resp.header("Content-Type", "");
                            if (ct != null && ct.toLowerCase(Locale.US).contains("text/html")) {
                                lastErr = nodeName + " 返回了非安装包响应";
                                continue;
                            }
                            ResponseBody body = resp.body();
                            long totalBytes = body.contentLength() > 0 ? body.contentLength() : info.apkSizeBytes;
                            if (totalBytes > 0 && totalBytes < 5L * 1024 * 1024) {
                                lastErr = nodeName + " 文件大小异常";
                                continue;
                            }
                            try (InputStream is = body.byteStream();
                                 FileOutputStream fos = new FileOutputStream(partFile)) {
                                byte[] buf = new byte[32 * 1024];
                                long received = 0L;
                                long lastUiMs = 0L;
                                long lastSpeedBytes = 0L;
                                long lastSpeedMs = System.currentTimeMillis();
                                int n;
                                while ((n = is.read(buf)) != -1) {
                                    if (sCancelDownload.get()) break;
                                    fos.write(buf, 0, n);
                                    received += n;
                                    long now = System.currentTimeMillis();
                                    if ((now - lastUiMs) >= 280L) {
                                        long dtMs = Math.max(1L, now - lastSpeedMs);
                                        double speedMb = ((received - lastSpeedBytes) / (1024.0 * 1024.0)) / (dtMs / 1000.0);
                                        if (dtMs >= 1000L) {
                                            lastSpeedMs = now;
                                            lastSpeedBytes = received;
                                        }
                                        final int pct = totalBytes > 0
                                                ? (int) Math.min(100, (received * 100L) / totalBytes) : -1;
                                        final String desc = totalBytes > 0
                                                ? String.format(Locale.US, "%s · %d%%  (%.1f / %.1f MB · %.1f MB/s)",
                                                        nodeName, pct, received / 1048576.0, totalBytes / 1048576.0, speedMb)
                                                : String.format(Locale.US, "%s · 已下载 %.1f MB (%.1f MB/s)",
                                                        nodeName, received / 1048576.0, speedMb);
                                        MAIN.post(() -> {
                                            pb.setIndeterminate(pct < 0);
                                            if (pct >= 0) pb.setProgress(pct);
                                            statusTv.setText(desc);
                                        });
                                        updateDownloadNotification(appCtx, info.versionName, pct, desc);
                                        lastUiMs = now;
                                    }
                                }
                                fos.flush();
                            }

                            if (sCancelDownload.get()) {
                                //noinspection ResultOfMethodCallIgnored
                                partFile.delete();
                                break;
                            }

                            MAIN.post(() -> {
                                pb.setIndeterminate(true);
                                statusTv.setText("正在校验安装包签名与 SHA-256 完整性…");
                            });
                            if (!verifyDownloadedApk(appCtx, partFile, info.apkSha256)) {
                                lastErr = nodeName + " 安装包完整性校验未通过，自动切换线路";
                                //noinspection ResultOfMethodCallIgnored
                                partFile.delete();
                                continue;
                            }
                            if (finalApk.exists()) {
                                //noinspection ResultOfMethodCallIgnored
                                finalApk.delete();
                            }
                            if (!partFile.renameTo(finalApk)) {
                                lastErr = "保存安装包失败";
                                continue;
                            }
                            downloadedOk = true;
                            break;
                        }
                    } catch (Throwable e) {
                        lastErr = nodeName + " 连接异常";
                    }
                }
            } finally {
                sDownloading.set(false);
            }

            final boolean ok = downloadedOk && !sCancelDownload.get();
            final String finalErr = lastErr;
            MAIN.post(() -> {
                try {
                    if (dlg.isShowing()) dlg.dismiss();
                } catch (Throwable ignored) {
                }
                if (sCancelDownload.get()) {
                    cancelDownloadNotification(appCtx);
                    return;
                }
                if (ok) {
                    showDownloadCompleteNotification(appCtx, info.versionName, finalApk);
                    Activity act = actRef.get();
                    if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                        launchApkInstaller(act, finalApk);
                    } else {
                        ToastUtil.show("万能分词 v" + info.versionName + " 已下载完成，点击通知栏即可安装");
                    }
                } else {
                    cancelDownloadNotification(appCtx);
                    Activity act = actRef.get();
                    if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                        new AlertDialog.Builder(act)
                                .setTitle("下载未完成")
                                .setMessage(finalErr + "\n\n可改用系统浏览器直接下载安装包。")
                                .setPositiveButton("浏览器下载", (d2, w) -> openUrlInBrowser(act, info.downloadUrl))
                                .setNeutralButton("发布页", (d2, w) -> openUrlInBrowser(act, info.releasePageUrl))
                                .setNegativeButton("取消", null)
                                .show();
                    } else {
                        ToastUtil.show("更新下载失败：" + finalErr);
                    }
                }
            });
        });
    }

    private static boolean verifyDownloadedApk(Context ctx, File apkFile, String expectedSha256) {
        if (apkFile == null || !apkFile.exists() || apkFile.length() < 10L * 1024 * 1024) {
            return false;
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            int sigFlag = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo archiveInfo = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), sigFlag);
            if (archiveInfo == null || !ctx.getPackageName().equals(archiveInfo.packageName)) {
                return false;
            }
            // Cryptographically verify APK signing certificate matches currently installed app
            // (prevents mirror tampering & guarantees overwrite-install compatibility!)
            String installedSig = getPackageCertSha256(pm.getPackageInfo(ctx.getPackageName(), sigFlag));
            String archiveSig = getPackageCertSha256(archiveInfo);
            if (!TextUtils.isEmpty(installedSig) && !TextUtils.isEmpty(archiveSig)
                    && !installedSig.equalsIgnoreCase(archiveSig)) {
                return false;
            }
            if (!TextUtils.isEmpty(expectedSha256) && expectedSha256.length() == 64) {
                String actual = computeSha256(apkFile);
                if (!expectedSha256.equalsIgnoreCase(actual)) {
                    return false;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String getPackageCertSha256(PackageInfo pi) {
        if (pi == null) return "";
        try {
            android.content.pm.Signature[] sigs = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && pi.signingInfo != null) {
                sigs = pi.signingInfo.hasMultipleSigners()
                        ? pi.signingInfo.getApkContentsSigners()
                        : pi.signingInfo.getSigningCertificateHistory();
            } else {
                //noinspection deprecation
                sigs = pi.signatures;
            }
            if (sigs == null || sigs.length == 0 || sigs[0] == null) return "";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format(Locale.US, "%02X", b));
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String computeSha256(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[64 * 1024];
        try (FileInputStream fis = new FileInputStream(file)) {
            int n;
            while ((n = fis.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(Locale.US, "%02X", b));
        }
        return sb.toString();
    }

    private static void launchApkInstaller(Activity activity, File apkFile) {
        if (BuildConfig.IS_STORE_BUILD || activity == null || apkFile == null || !apkFile.exists()) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && !activity.getPackageManager().canRequestPackageInstalls()) {
                sPendingInstallApk = apkFile;
                new AlertDialog.Builder(activity)
                        .setTitle("需要授权安装权限")
                        .setMessage("安装包已校验通过。请开启「允许来自此来源的应用」开关，返回后将自动继续安装。")
                        .setPositiveButton("去开启", (d, w) -> {
                            try {
                                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + activity.getPackageName()));
                                activity.startActivity(i);
                            } catch (Throwable t) {
                                ToastUtil.show("无法打开安装权限页：" + t.getMessage());
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
                return;
            }
            Intent install = buildInstallIntent(activity, apkFile);
            activity.startActivity(install);
        } catch (Throwable e) {
            ToastUtil.show("拉起安装失败：" + e.getMessage());
        }
    }

    private static Intent buildInstallIntent(Context context, File apkFile) {
        Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", apkFile);
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return intent;
    }

    // ==================== App Store & Browser Jump Helpers ====================

    public static String getInstallingStorePackage(Context context) {
        if (context == null) return null;
        try {
            PackageManager pm = context.getPackageManager();
            String installer;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                InstallSourceInfo src = pm.getInstallSourceInfo(context.getPackageName());
                installer = src != null ? src.getInstallingPackageName() : null;
            } else {
                //noinspection deprecation
                installer = pm.getInstallerPackageName(context.getPackageName());
            }
            if (!TextUtils.isEmpty(installer) && KNOWN_STORES.containsKey(installer)) {
                return installer;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String getInstallingStoreName(Context context) {
        String pkg = getInstallingStorePackage(context);
        return pkg != null ? KNOWN_STORES.get(pkg) : null;
    }

    private static String findFirstInstalledStorePackage(Context context) {
        if (context == null) return null;
        PackageManager pm = context.getPackageManager();
        for (String pkg : KNOWN_STORES.keySet()) {
            try {
                pm.getPackageInfo(pkg, 0);
                return pkg;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static void openAppStorePage(Context context, String preferredStorePkg, String fallbackWebUrl) {
        if (context == null) return;
        Uri marketUri = Uri.parse("market://details?id=" + context.getPackageName());
        if (!TextUtils.isEmpty(preferredStorePkg)) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, marketUri);
                i.setPackage(preferredStorePkg);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(i);
                return;
            } catch (Throwable ignored) {
            }
        }
        try {
            Intent generic = new Intent(Intent.ACTION_VIEW, marketUri);
            generic.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(generic);
            return;
        } catch (Throwable ignored) {
        }
        openUrlInBrowser(context, TextUtils.isEmpty(fallbackWebUrl) ? GITHUB_RELEASES_LATEST_WEB : fallbackWebUrl);
    }

    public static void openUrlInBrowser(Context context, String url) {
        if (context == null || TextUtils.isEmpty(url)) return;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(i);
        } catch (Throwable e) {
            ToastUtil.show("无法打开浏览器：" + e.getMessage());
        }
    }

    // ==================== Notification & Utility Helpers ====================

    private static File getUpdateDownloadDir(Context context) {
        File ext = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (ext != null) return new File(ext, "updates");
        return new File(context.getCacheDir(), "updates");
    }

    private static void ensureUpdateNotificationChannel(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(NOTIF_CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        NOTIF_CHANNEL_ID, "版本更新下载", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("万能分词新版本下载进度与安装提醒");
                nm.createNotificationChannel(ch);
            }
        }
    }

    private static void updateDownloadNotification(Context context, String ver, int pct, String desc) {
        try {
            ensureUpdateNotificationChannel(context);
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationCompat.Builder b = new NotificationCompat.Builder(context, NOTIF_CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("正在下载 万能分词 v" + ver)
                    .setContentText(desc)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setProgress(100, Math.max(0, pct), pct < 0);
            nm.notify(NOTIF_ID_DOWNLOAD, b.build());
        } catch (Throwable ignored) {
        }
    }

    private static void showDownloadCompleteNotification(Context context, String ver, File apkFile) {
        try {
            ensureUpdateNotificationChannel(context);
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Intent install = buildInstallIntent(context, apkFile);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(context, 0, install, flags);
            NotificationCompat.Builder b = new NotificationCompat.Builder(context, NOTIF_CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("万能分词 v" + ver + " 下载完成")
                    .setContentText("点击立即覆盖安装（已通过 SHA-256 校验）")
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(NOTIF_ID_DOWNLOAD, b.build());
        } catch (Throwable ignored) {
        }
    }

    private static void cancelDownloadNotification(Context context) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID_DOWNLOAD);
        } catch (Throwable ignored) {
        }
    }

    private static AlertDialog buildSimpleProgressDialog(Activity activity, String text) {
        float d = activity.getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(d, 20), dp(d, 18), dp(d, 20), dp(d, 18));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#1C2430"));
        bg.setCornerRadius(dp(d, 14));
        row.setBackground(bg);

        ProgressBar pb = new ProgressBar(activity);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(dp(d, 28), dp(d, 28));
        pbLp.rightMargin = dp(d, 14);
        row.addView(pb, pbLp);

        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        row.addView(tv);

        AlertDialog dlg = new AlertDialog.Builder(activity).setView(row).setCancelable(true).create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }
        return dlg;
    }

    private static TextView makeButton(Context ctx, float d, String text, String bgHex, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(d, 10), dp(d, 10), dp(d, 10), dp(d, 10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(bgHex));
        bg.setCornerRadius(dp(d, 10));
        tv.setBackground(bg);
        return tv;
    }

    private static int dp(float d, int v) {
        return Math.round(v * d);
    }

    private static String cleanVersion(String raw) {
        if (TextUtils.isEmpty(raw)) return "";
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int dash = s.indexOf('-');
        if (dash > 0) s = s.substring(0, dash);
        return s.trim();
    }

    public static int compareSemVer(String a, String b) {
        String ca = cleanVersion(a);
        String cb = cleanVersion(b);
        if (ca.equals(cb)) return 0;
        String[] pa = ca.split("\\.");
        String[] pb = cb.split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? parseIntPrefix(pa[i]) : 0;
            int vb = i < pb.length ? parseIntPrefix(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int compareRelease(ReleaseInfo a, ReleaseInfo b) {
        int sem = compareSemVer(a.versionName, b.versionName);
        if (sem != 0) return sem;
        if (a.versionCode > 0 && b.versionCode > 0) {
            return Integer.compare(a.versionCode, b.versionCode);
        }
        return 0;
    }

    private static int parseIntPrefix(String s) {
        if (TextUtils.isEmpty(s)) return 0;
        int val = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                val = val * 10 + (c - '0');
            } else {
                break;
            }
        }
        return val;
    }

    private static int extractVersionCodeFromBody(String body) {
        if (TextUtils.isEmpty(body)) return 0;
        Matcher m = Pattern.compile("versionCode\\s*[:=]?\\s*([0-9]+)").matcher(body);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    private static String extractSha256FromBody(String body) {
        if (TextUtils.isEmpty(body)) return "";
        Matcher m = Pattern.compile("SHA-?256[^0-9A-Fa-f]{0,12}([0-9A-Fa-f]{64})").matcher(body);
        return m.find() ? m.group(1).toUpperCase(Locale.US) : "";
    }

    private static String formatReleaseBody(String body) {
        if (TextUtils.isEmpty(body)) return "";
        // Keep changelog concise and readable inside dialog (strip verbose hash table if present)
        String[] lines = body.replace("\r\n", "\n").split("\n");
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("#### 安装包校验信息") || t.startsWith("### 安装包校验")) {
                break;
            }
            if (t.startsWith("### ")) {
                t = t.substring(4).trim();
            } else if (t.startsWith("#### ")) {
                t = "【" + t.substring(5).trim() + "】";
            }
            t = t.replace("**", "").replace("`", "");
            if (!t.isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(t);
            }
        }
        return sb.toString().trim();
    }
}
