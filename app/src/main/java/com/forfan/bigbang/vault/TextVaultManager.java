package com.forfan.bigbang.vault;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.webkit.MimeTypeMap;

import androidx.core.content.FileProvider;

import com.forfan.bigbang.shizuku.PrivilegedClipboardMonitor;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.ToastUtil;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.shang.commonjar.contentProvider.SPHelper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 万能分词 (BigBangPlus) v2.0 Pro Multimedia Clipboard & Text History Vault.
 *
 * Capabilities:
 * - Captures & persists Text, Images (copied bitmap/URI), and Files (PDF/DOC/ZIP/etc. URI)
 *   into local private storage so copied items remain permanently usable & re-copyable.
 * - Pin / Favorite items (pinned entries always float to top and are NEVER evicted by max limit).
 * - Configurable max history limit with automatic pruning of oldest unpinned entries + media cleanup.
 * - Instant multi-keyword search + category filters (all / pinned / text / image / file / link).
 * - Smart overlap & near-duplicate deduplication for continuous scroll OCR sessions.
 * - Exports to Markdown (.md), Plain Text (.txt), and structured JSON (.json).
 */
public class TextVaultManager {

    public static final String ACTION_VAULT_UPDATED = "com.xjl.bigbangplus.ACTION_VAULT_UPDATED";

    public static final String TYPE_TEXT = "text";
    public static final String TYPE_IMAGE = "image";
    public static final String TYPE_FILE = "file";

    public static final String CAT_ALL = "all";
    public static final String CAT_FAVORITE = "favorite";
    public static final String CAT_PINNED = "pinned";
    public static final String CAT_TEXT = "text";
    public static final String CAT_IMAGE = "image";
    public static final String CAT_FILE = "file";
    public static final String CAT_LINK = "link";

    private static final long MAX_BACKUP_MEDIA_BYTES = 24L * 1024L * 1024L; // 24 MB safety cap per copied file

    public enum ExportFormat {
        MARKDOWN("md", "text/markdown"),
        TXT("txt", "text/plain"),
        JSON("json", "application/json");

        public final String ext;
        public final String mime;

        ExportFormat(String ext, String mime) {
            this.ext = ext;
            this.mime = mime;
        }
    }

    private static final Pattern NOISE_TIME = Pattern.compile("^\\d{1,2}:\\d{2}$");
    private static final Pattern NOISE_BATTERY = Pattern.compile("^\\d{1,3}%$");
    private static final Pattern NOISE_NET_SPEED = Pattern.compile("^[\\d.]+\\s*[KMG]?B/s$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NOISE_STOP_PILL = Pattern.compile("^[●•]?\\s*(停|整理|识图|自动|收尾|采\\d+.*|识\\d+.*|\\d+段|\\d+/\\d+)$");
    private static final Pattern URL_PATTERN = Pattern.compile("(https?://[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=%]+|www\\.[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=%]+)", Pattern.CASE_INSENSITIVE);
    private static final Set<String> NOISE_UI_LABELS = new HashSet<>(Arrays.asList(
            "返回", "更多", "分享", "确定", "取消", "关闭", "菜单", "搜索", "首页", "我的",
            "5G", "4G", "Wi-Fi", "WIFI", "HD", "VOLTE", "VoLTE", "LTE"
    ));

    public static class VaultEntry {
        public String id;
        public String sourcePackage;
        public String title;
        public String text;
        public String method;
        public long timestamp;

        // v2.0+ Pro Multimedia, Pin & Permanent Favorite fields (backwards compatible with legacy JSON!)
        public String entryType;
        public String mediaPath;
        public String mimeType;
        public String fileName;
        public long fileSize;
        public boolean pinned;
        public boolean favorite;
        public long favoritedAt;

        public VaultEntry() {
        }

        public VaultEntry(String sourcePackage, String title, String text, String method) {
            this.id = UUID.randomUUID().toString();
            this.sourcePackage = sourcePackage == null ? "" : sourcePackage;
            this.title = title == null ? "" : title;
            this.text = text == null ? "" : text;
            this.method = method == null ? "采集" : method;
            this.timestamp = System.currentTimeMillis();
            this.entryType = TYPE_TEXT;
            this.pinned = false;
            this.favorite = false;
            this.favoritedAt = 0L;
        }

        public boolean isProtected() {
            return pinned || favorite;
        }

        public String getEffectiveType() {
            if (TextUtils.isEmpty(entryType)) {
                return TYPE_TEXT;
            }
            return entryType;
        }

        public boolean isImage() {
            return TYPE_IMAGE.equals(getEffectiveType());
        }

        public boolean isFile() {
            return TYPE_FILE.equals(getEffectiveType());
        }

        public boolean isText() {
            return TYPE_TEXT.equals(getEffectiveType());
        }

        public boolean containsLink() {
            return isText() && !TextUtils.isEmpty(text) && URL_PATTERN.matcher(text).find();
        }
    }

    public static class ExportResult {
        public final boolean success;
        public final String displayPath;
        public final File shareableFile;
        public final String errorMessage;

        public ExportResult(boolean success, String displayPath, File shareableFile, String errorMessage) {
            this.success = success;
            this.displayPath = displayPath;
            this.shareableFile = shareableFile;
            this.errorMessage = errorMessage;
        }
    }

    private static volatile TextVaultManager sInstance;
    private final Context mAppContext;
    private final Gson mGson;

    private final ScheduledExecutorService mWriterExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "BigBang-Vault-IO");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private ScheduledFuture<?> mPendingFlush;

    private List<VaultEntry> mCachedEntries = null;
    private long mLastLoadedModified = -1L;

    // Self-clipboard write suppression (avoids duplicating when user pastes from Quick History)
    private volatile String mLastSelfWriteFp = "";
    private volatile long mLastSelfWriteElapsedMs = 0L;

    // Last successfully archived clipboard fingerprint (prevents redundant re-writes on window switches)
    private volatile String mLastCapturedClipFp = "";
    private volatile String mLastCapturedUriStr = "";

    // Active Multi-Stage Anti-Clipboard-Hijack Shield (defeats WeCom / enterprise / diary anti-copy apps!)
    private static final long GUARD_MAX_LIFETIME_MS = 90_000L;
    private static final long GUARD_POST_SWITCH_WINDOW_MS = 4_500L;
    private static final int GUARD_MAX_RESTORES = 10;
    private volatile String mGuardedRealText = "";
    private volatile String mGuardedRealFp = "";
    private volatile String mGuardedSourcePkg = "";
    private volatile long mGuardedArmedElapsedMs = 0L;
    private volatile long mGuardedLeftSourceElapsedMs = 0L;
    private volatile boolean mGuardedHijackDetected = false;
    private volatile String mGuardedKnownDecoyFp = "";
    private volatile long mGuardedLastRestoreMs = 0L;
    private volatile int mGuardedRestoreCount = 0;
    private volatile boolean mGuardedToastNotified = false;
    private volatile long mLastExplicitCopyGestureMs = 0L;
    private volatile String mLastExplicitCopyGesturePkg = "";

    // Active continuous scroll-collection session state (ordered list + O(1) dedup set)
    private final List<String> mSessionLines = new ArrayList<>();
    private final List<String> mSessionFpList = new ArrayList<>();
    private final HashSet<String> mSessionFingerprints = new HashSet<>();
    private String mActiveSessionId = null;
    private String mActiveSessionPackage = "";

    private TextVaultManager(Context context) {
        this.mAppContext = context.getApplicationContext();
        this.mGson = new GsonBuilder().setPrettyPrinting().create();
    }

    public static TextVaultManager getInstance(Context context) {
        if (sInstance == null) {
            synchronized (TextVaultManager.class) {
                if (sInstance == null) {
                    sInstance = new TextVaultManager(context);
                }
            }
        }
        return sInstance;
    }

    public static boolean isClipboardCaptureEnabled() {
        try {
            return SPHelper.getBoolean(ConstantUtil.VAULT_CLIPBOARD_CAPTURE, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean isMediaFileCaptureEnabled() {
        try {
            return SPHelper.getBoolean(ConstantUtil.VAULT_CAPTURE_MEDIA_FILES, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean isInputDoubleTapEnabled() {
        try {
            return SPHelper.getBoolean(ConstantUtil.VAULT_INPUT_DOUBLE_TAP_ENABLED, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static int getInputDoubleTapIntervalMs() {
        try {
            int val = SPHelper.getInt(ConstantUtil.VAULT_INPUT_DOUBLE_TAP_INTERVAL,
                    ConstantUtil.DEFAULT_INPUT_DOUBLE_TAP_INTERVAL);
            return Math.max(150, Math.min(1000, val));
        } catch (Throwable ignored) {
            return ConstantUtil.DEFAULT_INPUT_DOUBLE_TAP_INTERVAL;
        }
    }

    public static int getMaxHistoryCount() {
        try {
            return Math.max(0, SPHelper.getInt(ConstantUtil.VAULT_MAX_HISTORY_COUNT,
                    ConstantUtil.DEFAULT_MAX_HISTORY_COUNT));
        } catch (Throwable ignored) {
            return ConstantUtil.DEFAULT_MAX_HISTORY_COUNT;
        }
    }

    public synchronized void setMaxHistoryCount(int maxCount) {
        int safe = Math.max(0, maxCount);
        try {
            SPHelper.save(ConstantUtil.VAULT_MAX_HISTORY_COUNT, safe);
        } catch (Throwable ignored) {
        }
        loadEntries();
        if (enforceMaxCountLocked()) {
            flushNow();
        }
    }

    public void markSelfClipboardWrite(String content) {
        String fp = TextUtils.isEmpty(content) ? "__MEDIA__" : exactTextKey(content);
        mLastSelfWriteFp = fp;
        mLastSelfWriteElapsedMs = SystemClock.elapsedRealtime();
        if (!"__MEDIA__".equals(fp)) {
            mLastCapturedClipFp = fp;
        }
    }

    /**
     * Arms the Active Multi-Stage Anti-Clipboard-Hijack Shield whenever the user intentionally copies
     * real text via Global Copy / BigBang / Quick History.
     * - Detects background & onPause/onStop decoy overwrites in real time via Privileged IClipboard daemon
     * - Instantly counter-strikes using UID 2000/0 IClipboard.setPrimaryClip (zero focus steal!)
     * - Never disarms prematurely on Launcher / Recents / SystemUI; stays active until real text is safe
     *   in the target editor or user explicitly copies different text in another app!
     */
    public void armClipboardGuard(String realText, String sourcePackage) {
        if (TextUtils.isEmpty(realText)) return;
        String cleaned = cleanStoredText(realText);
        if (cleaned.isEmpty()) return;
        mGuardedRealText = cleaned;
        mGuardedRealFp = exactTextKey(cleaned);
        mGuardedSourcePkg = sourcePackage == null ? "" : sourcePackage;
        mGuardedArmedElapsedMs = SystemClock.elapsedRealtime();
        mGuardedLeftSourceElapsedMs = 0L;
        mGuardedHijackDetected = false;
        mGuardedKnownDecoyFp = "";
        mGuardedLastRestoreMs = 0L;
        mGuardedRestoreCount = 0;
        mGuardedToastNotified = false;
        markSelfClipboardWrite(cleaned);
    }

    public boolean isClipboardGuardArmed() {
        if (TextUtils.isEmpty(mGuardedRealText)) return false;
        if ((SystemClock.elapsedRealtime() - mGuardedArmedElapsedMs) > GUARD_MAX_LIFETIME_MS) {
            disarmClipboardGuard();
            return false;
        }
        return true;
    }

    public String getGuardedSourcePackage() {
        return mGuardedSourcePkg;
    }

    public void noteExplicitUserCopyGesture(String pkg) {
        mLastExplicitCopyGestureMs = SystemClock.elapsedRealtime();
        mLastExplicitCopyGesturePkg = pkg == null ? "" : pkg;
    }

    public void noteForegroundPackageChanged(String newPkg) {
        if (!isClipboardGuardArmed() || TextUtils.isEmpty(newPkg)) return;
        if (mAppContext.getPackageName().equals(newPkg)) return;
        if (!TextUtils.isEmpty(mGuardedSourcePkg) && newPkg.equals(mGuardedSourcePkg)) {
            return;
        }
        if (mGuardedLeftSourceElapsedMs == 0L) {
            mGuardedLeftSourceElapsedMs = SystemClock.elapsedRealtime();
        }
    }

    public boolean isClipboardGuardSuppressing() {
        long now = SystemClock.elapsedRealtime();
        if ((now - mLastSelfWriteElapsedMs) < 2200L) {
            return true;
        }
        return !TextUtils.isEmpty(mGuardedRealFp) && (now - mGuardedArmedElapsedMs) < 4500L;
    }

    private static boolean isTransitionPackage(String pkg) {
        if (TextUtils.isEmpty(pkg)) return true;
        String lower = pkg.toLowerCase(Locale.US);
        return "com.android.systemui".equals(pkg)
                || "android".equals(pkg)
                || lower.contains("launcher")
                || lower.contains("recents")
                || lower.contains("inputmethod")
                || lower.contains("keyboard")
                || lower.contains("nexuslauncher")
                || lower.contains("oplus.gesture");
    }

    /**
     * Multi-stage verified restore triggered on app switch (Launcher -> Target Editor) AND pre-paste focus!
     * Unlike v2.10.21, NEVER disarms prematurely on Launcher/Recents or when the anti-copy app hasn't
     * fired its delayed onStop() decoy overwrite yet, and writes via privileged IClipboard.setPrimaryClip()!
     */
    public String tryRestoreGuardedClipboardOnAppSwitch(Context context, String newForegroundPkg) {
        if (context == null || !isClipboardGuardArmed()) return null;
        if (TextUtils.isEmpty(newForegroundPkg) || context.getPackageName().equals(newForegroundPkg)) {
            return null;
        }
        // Still inside the anti-copy source app — wait until the user switches out!
        if (!TextUtils.isEmpty(mGuardedSourcePkg) && newForegroundPkg.equals(mGuardedSourcePkg)) {
            return null;
        }
        if (mGuardedLeftSourceElapsedMs == 0L) {
            mGuardedLeftSourceElapsedMs = SystemClock.elapsedRealtime();
        }
        if (mGuardedRestoreCount >= GUARD_MAX_RESTORES) {
            return null;
        }

        boolean needsRestore = mGuardedHijackDetected;
        if (!needsRestore) {
            // 1. Check live privileged IClipboard cache first (100% immune to Android 10-17 background read block!)
            PrivilegedClipboardMonitor privMon = PrivilegedClipboardMonitor.getInstance();
            if (privMon.isActive() && privMon.getLastLiveClipElapsedMs() >= mGuardedArmedElapsedMs) {
                String live = privMon.getLastLiveClipText();
                if (TextUtils.isEmpty(live) || !mGuardedRealFp.equals(exactTextKey(cleanStoredText(live)))) {
                    needsRestore = true;
                }
            } else {
                // 2. Fallback: direct ClipboardManager check
                try {
                    ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null && cm.hasPrimaryClip()) {
                        ClipData clip = cm.getPrimaryClip();
                        if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0) != null) {
                            CharSequence cur = clip.getItemAt(0).getText();
                            if (cur == null || !mGuardedRealFp.equals(exactTextKey(cleanStoredText(cur.toString())))) {
                                needsRestore = true;
                            }
                        } else {
                            needsRestore = true;
                        }
                    } else {
                        // On non-root Android 10-17 background getPrimaryClip() may be empty;
                        // if we haven't restored once yet after leaving source app, proactively re-assert!
                        needsRestore = (mGuardedRestoreCount == 0 && !isTransitionPackage(newForegroundPkg));
                    }
                } catch (Throwable ignored) {
                    needsRestore = (mGuardedRestoreCount == 0 && !isTransitionPackage(newForegroundPkg));
                }
            }
        }

        if (!needsRestore) {
            return null;
        }
        long now = SystemClock.elapsedRealtime();
        if ((now - mGuardedLastRestoreMs) < 150L) {
            return null;
        }

        String realText = mGuardedRealText;
        boolean written = writeRestoredClipboardReliable(context, realText);
        if (written) {
            mGuardedLastRestoreMs = now;
            mGuardedRestoreCount++;
            mGuardedHijackDetected = false; // Cleared until/unless anti-copy app strikes again!
            boolean shouldToast = !mGuardedToastNotified;
            mGuardedToastNotified = true;
            return shouldToast ? realText : null;
        }
        return null;
    }

    /**
     * Reliable multi-tier background clipboard writeback:
     *   Tier 1: Privileged IClipboard daemon (UID 2000/0 -> bypasses WRITE_CLIPBOARD foreground block, 0 UI!)
     *   Tier 2: Direct ClipboardManager.setPrimaryClip (succeeds when WRITE_CLIPBOARD=allow or Vector active!)
     */
    private boolean writeRestoredClipboardReliable(Context context, String realText) {
        if (TextUtils.isEmpty(realText)) return false;
        markSelfClipboardWrite(realText);
        boolean privOk = false;
        try {
            privOk = PrivilegedClipboardMonitor.getInstance().setPrimaryClipText(realText);
        } catch (Throwable ignored) {
        }
        boolean directOk = false;
        try {
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("WanNengFenCiProtected", realText));
                directOk = true;
            }
        } catch (Throwable ignored) {
        }
        return privOk || directOk;
    }

    /**
     * Evaluates an incoming clipboard event while the Anti-Hijack Shield is armed.
     * Returns true if the incoming clipboard content is a DECOY/HIJACK (must be blocked from History
     * and counter-struck), or false if it is a genuine new user copy (shield disarms cleanly).
     */
    private boolean handlePotentialHijackEvent(Context context, String incomingFp, String sourcePackage,
                                               boolean isExplicitUserCopy) {
        if (!isClipboardGuardArmed()) {
            return false;
        }
        if (incomingFp.equals(mGuardedRealFp)) {
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        boolean inSourceApp = !TextUtils.isEmpty(mGuardedSourcePkg) && mGuardedSourcePkg.equals(sourcePackage);
        boolean inTransition = isTransitionPackage(sourcePackage);
        boolean matchesKnownDecoy = !TextUtils.isEmpty(mGuardedKnownDecoyFp) && incomingFp.equals(mGuardedKnownDecoyFp);
        boolean withinArmBurst = (now - mGuardedArmedElapsedMs) < 3_500L;
        boolean withinPostSwitch = mGuardedLeftSourceElapsedMs > 0L
                && (now - mGuardedLeftSourceElapsedMs) < GUARD_POST_SWITCH_WINDOW_MS;
        boolean recentExplicitCopyInOtherApp = isExplicitUserCopy
                || ((now - mLastExplicitCopyGestureMs) < 2_000L
                        && !TextUtils.isEmpty(mLastExplicitCopyGesturePkg)
                        && !mLastExplicitCopyGesturePkg.equals(mGuardedSourcePkg));

        // If user explicitly copied different non-decoy text in ANOTHER app (e.g., EditorB/WeChat), disarm cleanly!
        if (recentExplicitCopyInOtherApp && !inSourceApp && !inTransition && !matchesKnownDecoy) {
            disarmClipboardGuard();
            return false;
        }

        // Otherwise, if this overwrite arrives from the anti-copy app, during transition/post-switch onStop,
        // within the arming burst, or repeats the known decoy text -> IT IS A HIJACK!
        boolean isHijack = matchesKnownDecoy || inSourceApp || inTransition || withinArmBurst || withinPostSwitch;
        if (!isHijack) {
            // User waited a while in another normal app and copied something new
            disarmClipboardGuard();
            return false;
        }

        mGuardedHijackDetected = true;
        mGuardedKnownDecoyFp = incomingFp;

        // Instant Active Counter-Strike via Privileged IClipboard (< 5ms!):
        // - If user has already left the anti-copy app (or is on Launcher/Editor), smash decoy IMMEDIATELY!
        // - If still inside the anti-copy app, only counter-strike once to avoid ping-pong with its listener;
        //   the moment the user switches away, tryRestoreGuardedClipboardOnAppSwitch smashes it cleanly!
        boolean canCounterStrikeNow = (!inSourceApp || mGuardedRestoreCount == 0)
                && mGuardedRestoreCount < GUARD_MAX_RESTORES;
        if (canCounterStrikeNow) {
            long sinceLastRestore = now - mGuardedLastRestoreMs;
            if (sinceLastRestore >= 150L) {
                executeCounterStrike(context, inSourceApp);
            } else if (!inSourceApp) {
                // Anti-copy app struck back within 150ms of our last restore: schedule one debounced strike!
                final Context appCtx = context != null ? context.getApplicationContext() : mAppContext;
                mWriterExecutor.schedule(() -> {
                    try {
                        if (isClipboardGuardArmed() && mGuardedRestoreCount < GUARD_MAX_RESTORES) {
                            executeCounterStrike(appCtx, false);
                        }
                    } catch (Throwable ignored) {
                    }
                }, 180L, TimeUnit.MILLISECONDS);
            }
        }
        return true;
    }

    private void executeCounterStrike(Context context, boolean inSourceApp) {
        String realText = mGuardedRealText;
        if (TextUtils.isEmpty(realText)) return;
        if (writeRestoredClipboardReliable(context, realText)) {
            mGuardedLastRestoreMs = SystemClock.elapsedRealtime();
            mGuardedRestoreCount++;
            if (!inSourceApp) {
                mGuardedHijackDetected = false;
                if (!mGuardedToastNotified) {
                    mGuardedToastNotified = true;
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                            ToastUtil.show("🛡️ 已击破后台替换，已自动恢复真实复制内容（" + realText.length() + " 字）"));
                }
            }
        }
    }

    /**
     * Called when PrivilegedClipboardMonitor observes an external clearPrimaryClip() / blank wipe.
     * Immediately triggers the Anti-Hijack Shield to restore the user's real copied text!
     */
    public void onClipboardClearedExternally(Context context, String sourcePackage) {
        if (!isClipboardGuardArmed()) return;
        handlePotentialHijackEvent(context, "__EMPTY_WIPE__", sourcePackage, false);
    }

    private void disarmClipboardGuard() {
        mGuardedRealText = "";
        mGuardedRealFp = "";
        mGuardedSourcePkg = "";
        mGuardedArmedElapsedMs = 0L;
        mGuardedLeftSourceElapsedMs = 0L;
        mGuardedHijackDetected = false;
        mGuardedKnownDecoyFp = "";
        mGuardedLastRestoreMs = 0L;
        mGuardedRestoreCount = 0;
        mGuardedToastNotified = false;
    }

    private File getVaultDir() {
        File dir = new File(mAppContext.getFilesDir(), "bigbang_vault");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private File getMediaDir() {
        File dir = new File(getVaultDir(), "media");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private File getVaultFile() {
        return new File(getVaultDir(), "vault.json");
    }

    /**
     * Dedicated redundant backup file for permanently stored Favorites.
     * Guarantees favorited items survive even unexpected process kills or main JSON corruption.
     */
    private File getFavoritesBackupFile() {
        return new File(getVaultDir(), "vault_favorites_backup.json");
    }

    public synchronized List<VaultEntry> loadEntries() {
        File file = getVaultFile();
        if (!file.exists()) {
            mCachedEntries = new ArrayList<>();
            recoverMissingFavoritesFromBackupLocked();
            mLastLoadedModified = 0L;
            return buildOrderedCopyLocked();
        }
        long mod = file.lastModified();
        if (mCachedEntries != null && mod == mLastLoadedModified) {
            return buildOrderedCopyLocked();
        }
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] bytes = new byte[(int) file.length()];
            int read = fis.read(bytes);
            if (read <= 0) {
                mCachedEntries = new ArrayList<>();
            } else {
                String json = new String(bytes, 0, read, StandardCharsets.UTF_8);
                Type listType = new TypeToken<ArrayList<VaultEntry>>() {
                }.getType();
                List<VaultEntry> list = mGson.fromJson(json, listType);
                mCachedEntries = list != null ? list : new ArrayList<>();
            }
            if (recoverMissingFavoritesFromBackupLocked()) {
                scheduleSave();
            }
            mLastLoadedModified = mod;
            return buildOrderedCopyLocked();
        } catch (Throwable e) {
            e.printStackTrace();
            mCachedEntries = new ArrayList<>();
            if (recoverMissingFavoritesFromBackupLocked()) {
                scheduleSave();
            }
            return buildOrderedCopyLocked();
        }
    }

    private boolean recoverMissingFavoritesFromBackupLocked() {
        File backup = getFavoritesBackupFile();
        if (!backup.exists() || backup.length() <= 0) {
            return false;
        }
        try (FileInputStream fis = new FileInputStream(backup)) {
            byte[] bytes = new byte[(int) backup.length()];
            int read = fis.read(bytes);
            if (read <= 0) return false;
            String json = new String(bytes, 0, read, StandardCharsets.UTF_8);
            Type listType = new TypeToken<ArrayList<VaultEntry>>() {
            }.getType();
            List<VaultEntry> favs = mGson.fromJson(json, listType);
            if (favs == null || favs.isEmpty()) return false;
            Set<String> existingIds = new HashSet<>();
            for (VaultEntry e : mCachedEntries) {
                if (e != null && !TextUtils.isEmpty(e.id)) {
                    existingIds.add(e.id);
                }
            }
            boolean recovered = false;
            for (VaultEntry fav : favs) {
                if (fav != null && fav.favorite && !TextUtils.isEmpty(fav.id) && !existingIds.contains(fav.id)) {
                    mCachedEntries.add(fav);
                    existingIds.add(fav.id);
                    recovered = true;
                }
            }
            return recovered;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Always returns pinned entries first (newest-pinned first), followed by unpinned entries (newest first).
     */
    private List<VaultEntry> buildOrderedCopyLocked() {
        List<VaultEntry> pinnedList = new ArrayList<>();
        List<VaultEntry> normalList = new ArrayList<>();
        for (VaultEntry e : mCachedEntries) {
            if (e == null) continue;
            if (e.pinned) {
                pinnedList.add(e);
            } else {
                normalList.add(e);
            }
        }
        pinnedList.addAll(normalList);
        return pinnedList;
    }

    /**
     * Multi-keyword instant search + single category filter (backwards-compatible wrapper).
     */
    public synchronized List<VaultEntry> searchEntries(String query, String category) {
        String cat = TextUtils.isEmpty(category) ? CAT_ALL : category;
        boolean onlyFav = CAT_FAVORITE.equals(cat);
        boolean onlyPin = CAT_PINNED.equals(cat);
        boolean onlyLink = CAT_LINK.equals(cat);
        String contentType = (CAT_TEXT.equals(cat) || CAT_IMAGE.equals(cat) || CAT_FILE.equals(cat))
                ? cat : CAT_ALL;
        return searchEntries(query, contentType, onlyFav, onlyPin, onlyLink);
    }

    /**
     * Combinable multi-state instant search across text, title, fileName, method, and sourcePackage.
     * Supports combining any subset of: Favorite (收藏), Pinned (置顶), Contains-Link (含链接),
     * Content-Type (文字/图片/文件), and multi-keyword search simultaneously!
     */
    public synchronized List<VaultEntry> searchEntries(
            String query, String contentType, boolean onlyFavorite, boolean onlyPinned, boolean onlyWithLink) {
        List<VaultEntry> all = loadEntries();
        String ct = TextUtils.isEmpty(contentType) ? CAT_ALL : contentType;
        // Split search terms strictly on ASCII space/tab so Unicode NBSP (\u00A0) searches remain exact!
        String q = query == null ? "" : query.toLowerCase(Locale.getDefault());
        String[] tokens = q.trim().isEmpty() && !hasNonAsciiWhitespace(q)
                ? new String[0]
                : (q.indexOf('\u00A0') >= 0 || q.indexOf('\u3000') >= 0
                        ? new String[]{q}
                        : q.trim().split("[ \\t]+"));

        List<VaultEntry> out = new ArrayList<>();
        for (VaultEntry e : all) {
            if (e == null) continue;
            if (onlyFavorite && !e.favorite) continue;
            if (onlyPinned && !e.pinned) continue;
            if (onlyWithLink && !e.containsLink()) continue;
            if (!matchesCategory(e, ct)) continue;
            if (tokens.length > 0 && !matchesTokens(e, tokens)) continue;
            out.add(e);
        }
        return out;
    }

    private boolean matchesCategory(VaultEntry e, String cat) {
        switch (cat) {
            case CAT_FAVORITE:
                return e.favorite;
            case CAT_PINNED:
                return e.pinned;
            case CAT_TEXT:
                return e.isText();
            case CAT_IMAGE:
                return e.isImage();
            case CAT_FILE:
                return e.isFile();
            case CAT_LINK:
                return e.containsLink();
            default:
                return true;
        }
    }

    private boolean matchesTokens(VaultEntry e, String[] tokens) {
        StringBuilder haystack = new StringBuilder();
        if (e.text != null) haystack.append(e.text).append(' ');
        if (e.fileName != null) haystack.append(e.fileName).append(' ');
        if (e.title != null) haystack.append(e.title).append(' ');
        if (e.method != null) haystack.append(e.method).append(' ');
        if (e.sourcePackage != null) haystack.append(e.sourcePackage);
        String lower = haystack.toString().toLowerCase(Locale.getDefault());
        for (String t : tokens) {
            if (!t.isEmpty() && !lower.contains(t)) {
                return false;
            }
        }
        return true;
    }

    public synchronized VaultEntry findById(String id) {
        if (TextUtils.isEmpty(id)) return null;
        loadEntries();
        for (VaultEntry e : mCachedEntries) {
            if (e != null && id.equals(e.id)) {
                return e;
            }
        }
        return null;
    }

    private synchronized void scheduleSave() {
        if (mPendingFlush != null && !mPendingFlush.isDone()) {
            mPendingFlush.cancel(false);
        }
        mPendingFlush = mWriterExecutor.schedule(this::flushNow, 300, TimeUnit.MILLISECONDS);
    }

    public synchronized void flushNow() {
        if (mPendingFlush != null && !mPendingFlush.isDone()) {
            mPendingFlush.cancel(false);
            mPendingFlush = null;
        }
        if (mCachedEntries == null) {
            return;
        }
        List<VaultEntry> snapshot = new ArrayList<>(mCachedEntries);
        File file = getVaultFile();
        File tmp = new File(file.getParentFile(), "vault.json.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp);
             OutputStreamWriter writer = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
            mGson.toJson(snapshot, writer);
            writer.flush();
            try {
                fos.getFD().sync();
            } catch (Throwable ignored) {
            }
            if (!tmp.renameTo(file)) {
                if (file.exists()) {
                    file.delete();
                }
                tmp.renameTo(file);
            }
            mLastLoadedModified = file.lastModified();
        } catch (Throwable e) {
            e.printStackTrace();
        }
        // Mirror permanently favorited entries into dedicated atomic backup vault
        flushFavoritesBackupLocked(snapshot);
    }

    private void flushFavoritesBackupLocked(List<VaultEntry> snapshot) {
        try {
            List<VaultEntry> favs = new ArrayList<>();
            for (VaultEntry e : snapshot) {
                if (e != null && e.favorite) {
                    favs.add(e);
                }
            }
            File backup = getFavoritesBackupFile();
            File tmp = new File(backup.getParentFile(), "vault_favorites_backup.json.tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp);
                 OutputStreamWriter writer = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
                mGson.toJson(favs, writer);
                writer.flush();
                try {
                    fos.getFD().sync();
                } catch (Throwable ignored) {
                }
            }
            if (!tmp.renameTo(backup)) {
                if (backup.exists()) {
                    backup.delete();
                }
                tmp.renameTo(backup);
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean enforceMaxCountLocked() {
        int maxCount = getMaxHistoryCount();
        if (maxCount <= 0 || mCachedEntries == null) {
            return false;
        }
        // Count unprotected normal entries; BOTH Favorited and Pinned items are permanently stored & NEVER evicted!
        int normalCount = 0;
        for (VaultEntry e : mCachedEntries) {
            if (e != null && !e.isProtected()) normalCount++;
        }
        if (normalCount <= maxCount) {
            return false;
        }
        boolean removedAny = false;
        for (int i = mCachedEntries.size() - 1; i >= 0 && normalCount > maxCount; i--) {
            VaultEntry e = mCachedEntries.get(i);
            if (e != null && !e.isProtected()) {
                deleteEntryMediaFile(e);
                mCachedEntries.remove(i);
                normalCount--;
                removedAny = true;
            }
        }
        return removedAny;
    }

    private void deleteEntryMediaFile(VaultEntry entry) {
        if (entry != null && !TextUtils.isEmpty(entry.mediaPath)) {
            try {
                File f = new File(entry.mediaPath);
                if (f.exists()) f.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    public synchronized VaultEntry addEntry(String sourcePackage, String title, String text, String method) {
        String cleaned = cleanStoredText(text);
        if (cleaned.isEmpty()) {
            return null;
        }
        loadEntries();
        String newKey = exactTextKey(cleaned);
        // Exact character-level dedup & bump-to-top: distinguishes spaces, NBSP (\u00A0),
        // zero-width characters, newlines, and full/half-width punctuation (e.g. `ᥬᩤ` vs `ᥬ   ᩤ`),
        // while preserving pinned & favorite status when identical content is re-copied!
        for (int i = 0; i < mCachedEntries.size(); i++) {
            VaultEntry existing = mCachedEntries.get(i);
            if (existing != null && existing.isText() && !TextUtils.isEmpty(existing.text)
                    && exactTextKey(existing.text).equals(newKey)) {
                existing.timestamp = System.currentTimeMillis();
                if (!TextUtils.isEmpty(method)) existing.method = method;
                if (!TextUtils.isEmpty(sourcePackage)) existing.sourcePackage = sourcePackage;
                mCachedEntries.remove(i);
                mCachedEntries.add(0, existing);
                enforceMaxCountLocked();
                flushNow();
                return existing;
            }
        }
        VaultEntry entry = new VaultEntry(sourcePackage, title, cleaned, method);
        mCachedEntries.add(0, entry);
        enforceMaxCountLocked();
        flushNow();
        return entry;
    }

    public synchronized VaultEntry addMediaEntry(String sourcePackage, String entryType, String fileName,
                                                 String mimeType, File persistedFile, long fileSize,
                                                 String fallbackText, String method) {
        loadEntries();
        String safeName = TextUtils.isEmpty(fileName)
                ? (TYPE_IMAGE.equals(entryType) ? "剪贴板图片.png" : "剪贴板文件")
                : fileName;
        // Dedup consecutive identical media copy (same filename & size within 60s)
        if (!mCachedEntries.isEmpty()) {
            VaultEntry top = mCachedEntries.get(0);
            if (top != null && entryType.equals(top.getEffectiveType())
                    && safeName.equals(top.fileName)
                    && fileSize > 0 && top.fileSize == fileSize
                    && (System.currentTimeMillis() - top.timestamp) < 60_000L) {
                top.timestamp = System.currentTimeMillis();
                if (persistedFile != null && persistedFile.exists()
                        && !persistedFile.getAbsolutePath().equals(top.mediaPath)) {
                    persistedFile.delete();
                }
                flushNow();
                return top;
            }
        }
        VaultEntry entry = new VaultEntry(sourcePackage, safeName,
                TextUtils.isEmpty(fallbackText) ? safeName : fallbackText, method);
        entry.entryType = entryType;
        entry.fileName = safeName;
        entry.mimeType = mimeType == null ? "" : mimeType;
        entry.fileSize = fileSize;
        entry.mediaPath = persistedFile != null ? persistedFile.getAbsolutePath() : "";
        mCachedEntries.add(0, entry);
        enforceMaxCountLocked();
        flushNow();
        return entry;
    }

    /**
     * Archives an already-staged local file or image (e.g. from AppCacheSniffer) cleanly into the History Vault.
     */
    public synchronized VaultEntry archiveLocalFile(String sourcePackage, File srcFile, String displayName,
                                                    String mimeType, boolean isImage, String method) {
        if (srcFile == null || !srcFile.exists() || srcFile.length() <= 0) {
            return null;
        }
        try {
            File mediaDir = getMediaDir();
            String safeName = TextUtils.isEmpty(displayName) ? srcFile.getName() : displayName;
            String ext = "";
            int dot = safeName.lastIndexOf('.');
            if (dot > 0 && safeName.length() - dot <= 8) {
                ext = safeName.substring(dot);
            }
            File persisted = new File(mediaDir, "cache_" + System.currentTimeMillis() + "_"
                    + Math.abs(safeName.hashCode()) % 10000 + ext);
            try (FileInputStream fis = new FileInputStream(srcFile);
                 FileOutputStream fos = new FileOutputStream(persisted)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = fis.read(buf)) != -1) fos.write(buf, 0, n);
                fos.flush();
            }
            if (!persisted.exists() || persisted.length() <= 0) {
                return null;
            }
            return addMediaEntry(sourcePackage,
                    isImage ? TYPE_IMAGE : TYPE_FILE,
                    safeName,
                    mimeType,
                    persisted,
                    persisted.length(),
                    safeName,
                    TextUtils.isEmpty(method) ? "缓存探测归档" : method);
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * Captures the current Android system Clipboard (Text, Image URI, or File URI) into History.
     * Safe to invoke from AccessibilityService (direct or via 1x1 focus-peek) OR when any app window gains focus!
     */
    public VaultEntry capturePrimaryClip(Context context, String sourcePackage) {
        return capturePrimaryClip(context, sourcePackage, false);
    }

    public VaultEntry capturePrimaryClip(Context context, String sourcePackage, boolean isExplicitUserCopy) {
        if (!isClipboardCaptureEnabled() || context == null) {
            return null;
        }
        try {
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) {
                return null;
            }
            ClipData clip = cm.getPrimaryClip();
            return captureClipData(context, clip, sourcePackage, isExplicitUserCopy);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Persists an already-fetched ClipData (e.g. extracted synchronously during a 25ms 1x1 focus-peek)
     * into the local History Vault with smart dedup & anti-hijack protection.
     */
    public VaultEntry captureClipData(Context context, ClipData clip, String sourcePackage, boolean isExplicitUserCopy) {
        if (!isClipboardCaptureEnabled() || context == null || clip == null || clip.getItemCount() == 0) {
            return null;
        }
        try {
            ClipDescription desc = clip.getDescription();
            ClipData.Item item = clip.getItemAt(0);
            if (item == null) {
                return null;
            }

            // 1. Check copied Image / File URI first
            Uri uri = item.getUri();
            if (uri != null && isMediaFileCaptureEnabled()) {
                String uriStr = uri.toString();
                if ("__MEDIA__".equals(mLastSelfWriteFp)
                        && (SystemClock.elapsedRealtime() - mLastSelfWriteElapsedMs) < 2000L) {
                    mLastCapturedUriStr = uriStr;
                    return null;
                }
                if (!isExplicitUserCopy && uriStr.equals(mLastCapturedUriStr)) {
                    return null;
                }
                VaultEntry mediaEntry = ingestClipboardUri(context, uri, desc, sourcePackage);
                if (mediaEntry != null) {
                    mLastCapturedUriStr = uriStr;
                    return mediaEntry;
                }
            }

            // 2. Fall back to Text / HTML content
            CharSequence rawText = item.getText();
            if (TextUtils.isEmpty(rawText)) {
                rawText = item.coerceToText(context);
            }
            if (TextUtils.isEmpty(rawText)) {
                return null;
            }
            String text = cleanStoredText(rawText.toString());
            if (text.isEmpty() || isNoiseLine(text.trim())) {
                return null;
            }
            String incomingFp = exactTextKey(text);
            long nowElapsed = SystemClock.elapsedRealtime();
            // Ignore self-writes performed during Quick Paste / Global Copy within 2.0s
            if (incomingFp.equals(mLastSelfWriteFp) && (nowElapsed - mLastSelfWriteElapsedMs) < 2000L) {
                mLastCapturedClipFp = incomingFp;
                return null;
            }
            // Skip redundant captures when clipboard content hasn't changed since last silent sync
            if (incomingFp.equals(mLastCapturedClipFp)) {
                return null;
            }
            // Active Anti-Clipboard-Hijack Shield: intercepts background/onStop decoy overwrites & counter-strikes!
            if (handlePotentialHijackEvent(context, incomingFp, sourcePackage, isExplicitUserCopy)) {
                return null;
            }
            mLastCapturedClipFp = incomingFp;
            VaultEntry saved = addEntry(sourcePackage, "剪贴板复制", text, "剪贴板复制");
            if (saved != null) {
                notifyVaultUpdated(context);
            }
            return saved;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Captures realtime text pushed from PrivilegedClipboardMonitor (native IClipboard daemon via Root/Shizuku).
     * Never needs focus, never touches UI, and preserves EVERY consecutive copy in Notes/WeChat/etc.!
     */
    public VaultEntry capturePrivilegedText(Context context, String rawText, String sourcePackage) {
        if (!isClipboardCaptureEnabled() || TextUtils.isEmpty(rawText)) {
            return null;
        }
        try {
            String text = cleanStoredText(rawText);
            if (text.isEmpty() || isNoiseLine(text.trim())) {
                return null;
            }
            String incomingFp = exactTextKey(text);
            long nowElapsed = SystemClock.elapsedRealtime();
            // Ignore self-writes performed during Quick Paste / Global Copy within 2.0s
            if (incomingFp.equals(mLastSelfWriteFp) && (nowElapsed - mLastSelfWriteElapsedMs) < 2000L) {
                mLastCapturedClipFp = incomingFp;
                return null;
            }
            // Skip duplicate if exact same text was just archived
            if (incomingFp.equals(mLastCapturedClipFp)) {
                return null;
            }
            // Active Anti-Clipboard-Hijack Shield: intercepts background/onStop decoy overwrites in <25ms & counter-strikes!
            if (handlePotentialHijackEvent(context, incomingFp, sourcePackage, false)) {
                return null;
            }
            mLastCapturedClipFp = incomingFp;
            VaultEntry saved = addEntry(sourcePackage, "剪贴板复制", text, "实时静默收录");
            if (saved != null) {
                notifyVaultUpdated(context);
            }
            return saved;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Captures a realtime copied Image / File URI pushed from PrivilegedClipboardMonitor.
     */
    public VaultEntry capturePrivilegedUri(Context context, String uriStr, String mimeType, String sourcePackage) {
        if (!isClipboardCaptureEnabled() || !isMediaFileCaptureEnabled()
                || context == null || TextUtils.isEmpty(uriStr)) {
            return null;
        }
        try {
            if ("__MEDIA__".equals(mLastSelfWriteFp)
                    && (SystemClock.elapsedRealtime() - mLastSelfWriteElapsedMs) < 2000L) {
                mLastCapturedUriStr = uriStr;
                return null;
            }
            if (uriStr.equals(mLastCapturedUriStr)) {
                return null;
            }
            Uri uri = Uri.parse(uriStr);
            ClipDescription desc = !TextUtils.isEmpty(mimeType)
                    ? new ClipDescription("privileged", new String[]{mimeType})
                    : null;
            VaultEntry mediaEntry = ingestClipboardUri(context, uri, desc, sourcePackage);
            if (mediaEntry != null) {
                mLastCapturedUriStr = uriStr;
                notifyVaultUpdated(context);
            }
            return mediaEntry;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void notifyVaultUpdated(Context context) {
        try {
            Context ctx = context != null ? context.getApplicationContext() : mAppContext;
            if (ctx != null) {
                android.content.Intent intent = new android.content.Intent(ACTION_VAULT_UPDATED);
                intent.setPackage(ctx.getPackageName());
                ctx.sendBroadcast(intent);
            }
        } catch (Throwable ignored) {
        }
    }

    private VaultEntry ingestClipboardUri(Context context, Uri uri, ClipDescription desc, String sourcePackage) {
        try {
            ContentResolver cr = context.getContentResolver();
            String mime = cr.getType(uri);
            if (TextUtils.isEmpty(mime) && desc != null && desc.getMimeTypeCount() > 0) {
                mime = desc.getMimeType(0);
            }
            if (mime == null) mime = "";

            String displayName = "";
            long fileSize = -1L;
            try (Cursor cursor = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                    null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                    if (nameIdx >= 0) displayName = cursor.getString(nameIdx);
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) fileSize = cursor.getLong(sizeIdx);
                }
            } catch (Throwable ignored) {
            }

            boolean isImage = mime.startsWith("image/")
                    || (!TextUtils.isEmpty(displayName) && displayName.toLowerCase(Locale.US)
                    .matches(".*\\.(png|jpg|jpeg|webp|gif|bmp|heic)$"));
            if (!isImage && TextUtils.isEmpty(displayName) && TextUtils.isEmpty(mime)) {
                return null;
            }

            String entryType = isImage ? TYPE_IMAGE : TYPE_FILE;
            String ext = "";
            if (!TextUtils.isEmpty(displayName) && displayName.contains(".")) {
                ext = displayName.substring(displayName.lastIndexOf('.')).replaceAll("[^a-zA-Z0-9.]", "");
            } else if (!TextUtils.isEmpty(mime)) {
                String guessed = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
                if (!TextUtils.isEmpty(guessed)) ext = "." + guessed;
            }
            if (ext.isEmpty()) ext = isImage ? ".png" : ".bin";
            if (TextUtils.isEmpty(displayName)) {
                displayName = (isImage ? "剪贴板图片_" : "剪贴板文件_")
                        + new SimpleDateFormat("HHmmss", Locale.getDefault()).format(new Date()) + ext;
            }

            File outFile = null;
            long copiedBytes = 0L;
            if (fileSize <= 0 || fileSize <= MAX_BACKUP_MEDIA_BYTES) {
                String prefix = isImage ? "img_" : "file_";
                File target = new File(getMediaDir(), prefix + UUID.randomUUID().toString().substring(0, 8) + ext);
                try (InputStream is = cr.openInputStream(uri)) {
                    if (is != null) {
                        try (FileOutputStream fos = new FileOutputStream(target)) {
                            byte[] buf = new byte[16384];
                            int len;
                            boolean exceeded = false;
                            while ((len = is.read(buf)) != -1) {
                                copiedBytes += len;
                                if (copiedBytes > MAX_BACKUP_MEDIA_BYTES) {
                                    exceeded = true;
                                    break;
                                }
                                fos.write(buf, 0, len);
                            }
                            fos.flush();
                            if (exceeded) {
                                target.delete();
                            } else if (copiedBytes > 0) {
                                outFile = target;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    if (target.exists()) target.delete();
                }
            }
            long finalSize = copiedBytes > 0 ? copiedBytes : Math.max(0, fileSize);
            String label = isImage ? "[图片] " + displayName : "[文件] " + displayName;
            return addMediaEntry(sourcePackage, entryType, displayName, mime, outFile, finalSize,
                    label, isImage ? "剪贴板图片" : "剪贴板文件");
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Copies a VaultEntry (Text, Image, or File) back onto the Android System Clipboard
     * using FileProvider for persisted media/files so other apps can paste them directly.
     */
    public boolean copyEntryToClipboard(Context context, VaultEntry entry) {
        if (context == null || entry == null) return false;
        try {
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return false;
            if ((entry.isImage() || entry.isFile()) && !TextUtils.isEmpty(entry.mediaPath)) {
                File f = new File(entry.mediaPath);
                if (f.exists()) {
                    Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", f);
                    markSelfClipboardWrite(null);
                    cm.setPrimaryClip(ClipData.newUri(context.getContentResolver(),
                            TextUtils.isEmpty(entry.fileName) ? "WanNengFenCiMedia" : entry.fileName, uri));
                    return true;
                }
            }
            String txt = entry.text == null ? "" : entry.text;
            if (txt.isEmpty()) return false;
            markSelfClipboardWrite(txt);
            cm.setPrimaryClip(ClipData.newPlainText("WanNengFenCi", txt));
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    public synchronized boolean togglePin(String id) {
        if (TextUtils.isEmpty(id)) return false;
        loadEntries();
        boolean newState = false;
        for (VaultEntry entry : mCachedEntries) {
            if (entry != null && id.equals(entry.id)) {
                entry.pinned = !entry.pinned;
                newState = entry.pinned;
                break;
            }
        }
        flushNow();
        return newState;
    }

    public synchronized boolean toggleFavorite(String id) {
        if (TextUtils.isEmpty(id)) return false;
        loadEntries();
        boolean newState = false;
        for (VaultEntry entry : mCachedEntries) {
            if (entry != null && id.equals(entry.id)) {
                entry.favorite = !entry.favorite;
                entry.favoritedAt = entry.favorite ? System.currentTimeMillis() : 0L;
                newState = entry.favorite;
                break;
            }
        }
        flushNow();
        return newState;
    }

    public synchronized void updateEntryText(String id, String newText) {
        loadEntries();
        for (VaultEntry entry : mCachedEntries) {
            if (entry.id != null && entry.id.equals(id)) {
                entry.text = newText == null ? "" : newText;
                entry.timestamp = System.currentTimeMillis();
                break;
            }
        }
        flushNow();
    }

    public synchronized void deleteEntry(String id) {
        loadEntries();
        for (int i = 0; i < mCachedEntries.size(); i++) {
            VaultEntry e = mCachedEntries.get(i);
            if (e != null && e.id != null && e.id.equals(id)) {
                deleteEntryMediaFile(e);
                mCachedEntries.remove(i);
                break;
            }
        }
        mLastCapturedClipFp = "";
        mLastCapturedUriStr = "";
        flushNow();
    }

    /**
     * Clears normal unprotected history while permanently preserving BOTH Favorited (收藏) and Pinned (置顶) entries.
     */
    public synchronized int clearUnpinned() {
        loadEntries();
        int removed = 0;
        Iterator<VaultEntry> it = mCachedEntries.iterator();
        while (it.hasNext()) {
            VaultEntry e = it.next();
            if (e != null && !e.isProtected()) {
                deleteEntryMediaFile(e);
                it.remove();
                removed++;
            }
        }
        mLastCapturedClipFp = "";
        mLastCapturedUriStr = "";
        flushNow();
        return removed;
    }

    public synchronized void clearAll() {
        clearAll(true);
    }

    public synchronized void clearAll(boolean includeFavorites) {
        loadEntries();
        if (includeFavorites) {
            for (VaultEntry e : mCachedEntries) {
                deleteEntryMediaFile(e);
            }
            mCachedEntries = new ArrayList<>();
        } else {
            Iterator<VaultEntry> it = mCachedEntries.iterator();
            while (it.hasNext()) {
                VaultEntry e = it.next();
                if (e != null && !e.favorite) {
                    deleteEntryMediaFile(e);
                    it.remove();
                }
            }
        }
        mLastCapturedClipFp = "";
        mLastCapturedUriStr = "";
        flushNow();
    }

    public synchronized String extractAllLinks() {
        List<VaultEntry> entries = loadEntries();
        LinkedHashSet<String> links = new LinkedHashSet<>();
        for (VaultEntry e : entries) {
            if (e == null || !e.isText() || TextUtils.isEmpty(e.text)) continue;
            Matcher m = URL_PATTERN.matcher(e.text);
            while (m.find()) {
                links.add(m.group(1));
            }
        }
        return TextUtils.join("\n", links);
    }

    public static String formatFileSize(long bytes) {
        if (bytes <= 0) return "未知大小";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    public synchronized void startContinuousSession() {
        loadEntries();
        mSessionLines.clear();
        mSessionFpList.clear();
        mSessionFingerprints.clear();
        mActiveSessionId = null;
        mActiveSessionPackage = "";
    }

    public synchronized int appendToContinuousSession(String sourcePackage, List<String> blocks, String method) {
        if (blocks == null || blocks.isEmpty()) {
            return 0;
        }
        if (mCachedEntries == null) {
            loadEntries();
        }
        if (!TextUtils.isEmpty(sourcePackage)) {
            mActiveSessionPackage = sourcePackage;
        }
        int addedCount = 0;
        boolean modified = false;
        for (String block : blocks) {
            if (TextUtils.isEmpty(block)) continue;
            String normalized = normalizeBlock(block);
            if (normalized.isEmpty() || isNoiseLine(normalized)) continue;
            String fp = scrollFuzzyFingerprint(normalized);
            if (fp.isEmpty() || mSessionFingerprints.contains(fp)) continue;

            // Smart scroll-overlap boundary dedup:
            int listSize = mSessionFpList.size();
            boolean coveredByRecent = false;
            int recentStart = Math.max(0, listSize - 18);
            if (fp.length() >= 4) {
                for (int i = listSize - 1; i >= recentStart; i--) {
                    String prevFp = mSessionFpList.get(i);
                    if (prevFp.length() > fp.length() && prevFp.contains(fp)) {
                        coveredByRecent = true;
                        break;
                    }
                    if (fp.length() >= 6 && prevFp.length() >= 6 && isNearDuplicate(prevFp, fp)) {
                        coveredByRecent = true;
                        break;
                    }
                }
            }
            if (coveredByRecent) continue;

            int replaceIdx = -1;
            int tailStart = Math.max(0, listSize - 5);
            if (fp.length() >= 6) {
                for (int i = listSize - 1; i >= tailStart; i--) {
                    String prevFp = mSessionFpList.get(i);
                    if (prevFp.length() >= 4 && fp.length() > prevFp.length() && fp.contains(prevFp)) {
                        replaceIdx = i;
                        break;
                    }
                }
            }
            if (replaceIdx >= 0) {
                mSessionLines.set(replaceIdx, normalized);
                mSessionFpList.set(replaceIdx, fp);
                mSessionFingerprints.add(fp);
                modified = true;
                continue;
            }

            mSessionFingerprints.add(fp);
            mSessionLines.add(normalized);
            mSessionFpList.add(fp);
            addedCount++;
            modified = true;
        }
        if (modified) {
            String merged = TextUtils.join("\n", mSessionLines);
            if (mActiveSessionId == null) {
                String title = "连续采集 " + new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date());
                VaultEntry entry = new VaultEntry(mActiveSessionPackage, title, merged, method);
                mActiveSessionId = entry.id;
                mCachedEntries.add(0, entry);
            } else {
                boolean updated = false;
                for (VaultEntry e : mCachedEntries) {
                    if (mActiveSessionId.equals(e.id)) {
                        e.text = merged;
                        e.timestamp = System.currentTimeMillis();
                        if (!TextUtils.isEmpty(mActiveSessionPackage)) {
                            e.sourcePackage = mActiveSessionPackage;
                        }
                        updated = true;
                        break;
                    }
                }
                if (!updated) {
                    String title = "连续采集 " + new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date());
                    VaultEntry entry = new VaultEntry(mActiveSessionPackage, title, merged, method);
                    mActiveSessionId = entry.id;
                    mCachedEntries.add(0, entry);
                }
            }
            enforceMaxCountLocked();
            scheduleSave();
        }
        return addedCount;
    }

    public synchronized int getActiveSessionCount() {
        return mSessionLines.size();
    }

    public synchronized boolean isSessionActive() {
        return mActiveSessionId != null || !mSessionLines.isEmpty();
    }

    public synchronized VaultEntry stopContinuousSession() {
        enforceMaxCountLocked();
        flushNow();
        VaultEntry saved = null;
        if (mActiveSessionId != null && mCachedEntries != null) {
            for (VaultEntry e : mCachedEntries) {
                if (mActiveSessionId.equals(e.id)) {
                    saved = e;
                    break;
                }
            }
        }
        mSessionLines.clear();
        mSessionFpList.clear();
        mSessionFingerprints.clear();
        mActiveSessionId = null;
        mActiveSessionPackage = "";
        return saved;
    }

    private String normalizeBlock(String raw) {
        String s = raw.replace("\r\n", "\n").replace('\u00A0', ' ').trim();
        return s.length() <= 1 ? "" : s;
    }

    /**
     * Exact character-level identity for History / Clipboard dedup:
     * Preserves every ASCII space, NBSP (\u00A0), ideographic space (\u3000), zero-width char,
     * newline, and punctuation difference so strings like `ᥬᩤ` and `ᥬ   ᩤ` NEVER collide!
     */
    private static String exactTextKey(String s) {
        if (s == null) return "";
        return s.replace("\r\n", "\n").replace('\r', '\n');
    }

    /**
     * Preserves intentional internal/Unicode whitespace (including NBSP \u00A0, \u3000, \u200B, \u3164)
     * while rejecting truly empty or pure ASCII blank strings.
     */
    private static String cleanStoredText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String unified = raw.replace("\r\n", "\n");
        if (unified.trim().isEmpty() && !hasNonAsciiWhitespace(unified)) {
            return "";
        }
        return unified;
    }

    private static boolean hasNonAsciiWhitespace(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c > '\u0020') {
                return true;
            }
        }
        return false;
    }

    /**
     * Fuzzy OCR fingerprint used ONLY inside continuous scroll-OCR boundary overlap deduplication.
     */
    private String scrollFuzzyFingerprint(String s) {
        return s.replaceAll("\\s+", "")
                .replace('：', ':')
                .replace('，', ',')
                .replace('。', '.')
                .replace('（', '(')
                .replace('）', ')')
                .replace('！', '!')
                .replace('？', '?');
    }

    private boolean isNearDuplicate(String a, String b) {
        int la = a.length();
        int lb = b.length();
        if (Math.max(la, lb) > Math.min(la, lb) * 1.25f) return false;
        int[] used = new int[lb];
        int matches = 0;
        for (int i = 0; i < la; i++) {
            char ca = a.charAt(i);
            for (int j = 0; j < lb; j++) {
                if (used[j] == 0 && b.charAt(j) == ca) {
                    used[j] = 1;
                    matches++;
                    break;
                }
            }
        }
        float ratio = (2.0f * matches) / (la + lb);
        return ratio >= 0.84f;
    }

    private boolean isNoiseLine(String s) {
        if (NOISE_UI_LABELS.contains(s)) return true;
        if (NOISE_TIME.matcher(s).matches()) return true;
        if (NOISE_BATTERY.matcher(s).matches()) return true;
        if (NOISE_NET_SPEED.matcher(s).matches()) return true;
        if (NOISE_STOP_PILL.matcher(s).matches()) return true;
        return s.contains("PP-OCRv6")
                || s.contains("已定格画面")
                || s.contains("无缝连续滚动")
                || s.contains("已停止抓屏")
                || s.contains("后台无缝识图")
                || s.contains("完成后自动打开分词") || s.contains("完成后自动打开炸词")
                || s.contains("已完成") && s.contains("自动打开")
                || s.contains("LSPosed 已归档") || s.contains("LSPosed已归档")
                || s.contains("Vector 已归档") || s.contains("Vector已归档")
                || s.contains("正在整理剩余")
                || s.contains("正在检查尾屏")
                || s.contains("正在视觉定位屏幕文字块");
    }

    public synchronized String buildAllContent(boolean asMarkdown) {
        return buildAllContent(asMarkdown ? ExportFormat.MARKDOWN : ExportFormat.TXT);
    }

    public synchronized String buildAllContent(ExportFormat format) {
        List<VaultEntry> entries = loadEntries();
        if (format == ExportFormat.JSON) {
            return mGson.toJson(entries);
        }
        boolean asMarkdown = (format == ExportFormat.MARKDOWN);
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault());
        if (asMarkdown) {
            sb.append("# 万能分词 (BigBangPlus) 文字与剪贴板归档\n\n");
            sb.append("> 导出时间：").append(fmt.format(new Date())).append(" | 共 ")
                    .append(entries.size()).append(" 条记录\n\n---\n\n");
        }
        for (int i = entries.size() - 1; i >= 0; i--) {
            VaultEntry e = entries.get(i);
            String timeStr = fmt.format(new Date(e.timestamp));
            if (asMarkdown) {
                sb.append("## ").append(e.pinned ? "📌 " : "").append(e.favorite ? "⭐ " : "")
                        .append(TextUtils.isEmpty(e.title) ? "采集记录" : e.title).append("\n\n");
                sb.append("- **时间**：").append(timeStr);
                if (!TextUtils.isEmpty(e.method)) {
                    sb.append(" | **方式**：").append(e.method);
                }
                if (!TextUtils.isEmpty(e.sourcePackage)) {
                    sb.append(" | **来源**：`").append(e.sourcePackage).append("`");
                }
                sb.append("\n\n").append(e.text).append("\n\n---\n\n");
            } else {
                sb.append("[").append(timeStr).append("] ");
                if (e.pinned) sb.append("[置顶] ");
                if (e.favorite) sb.append("[收藏] ");
                if (!TextUtils.isEmpty(e.title)) {
                    sb.append(e.title).append(" ");
                }
                if (!TextUtils.isEmpty(e.method)) {
                    sb.append("(").append(e.method).append(")");
                }
                sb.append("\n").append(e.text).append("\n\n====================================\n\n");
            }
        }
        return sb.toString();
    }

    public ExportResult exportAll(boolean asMarkdown) {
        return exportAll(asMarkdown ? ExportFormat.MARKDOWN : ExportFormat.TXT);
    }

    public ExportResult exportAll(ExportFormat format) {
        flushNow();
        List<VaultEntry> entries = loadEntries();
        if (entries.isEmpty()) {
            return new ExportResult(false, "", null, "归档库为空，请先采集或复制内容");
        }
        String content = buildAllContent(format);
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
        String fileName = "WanNengFenCi_Export_" + stamp + "." + format.ext;

        File exportCacheDir = new File(mAppContext.getFilesDir(), "exports");
        if (!exportCacheDir.exists()) exportCacheDir.mkdirs();
        File shareFile = new File(exportCacheDir, fileName);
        try (FileOutputStream fos = new FileOutputStream(shareFile)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } catch (IOException e) {
            return new ExportResult(false, "", null, "写入本地文件失败: " + e.getMessage());
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                values.put(MediaStore.MediaColumns.MIME_TYPE, format.mime);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/WanNengFenCi");
                Uri uri = mAppContext.getContentResolver().insert(MediaStore.Files.getContentUri("external"), values);
                if (uri != null) {
                    try (OutputStream os = mAppContext.getContentResolver().openOutputStream(uri)) {
                        if (os != null) {
                            os.write(content.getBytes(StandardCharsets.UTF_8));
                            os.flush();
                        }
                    }
                    return new ExportResult(true, "Documents/WanNengFenCi/" + fileName, shareFile, null);
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }

        File extDir = mAppContext.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
        if (extDir != null) {
            if (!extDir.exists()) extDir.mkdirs();
            File extFile = new File(extDir, fileName);
            try (FileOutputStream fos = new FileOutputStream(extFile)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
                fos.flush();
                return new ExportResult(true, extFile.getAbsolutePath(), shareFile, null);
            } catch (IOException ignored) {
            }
        }
        return new ExportResult(true, shareFile.getAbsolutePath(), shareFile, null);
    }
}
