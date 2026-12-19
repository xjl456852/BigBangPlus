package com.forfan.bigbang.vault;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.TextUtils;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * High-Performance Local Clipboard-Independent Text Archive & Export Manager.
 *
 * Optimizations:
 * - In-memory cache + debounced background disk writer (eliminates O(N^2) JSON thrashing during scrolling!)
 * - O(1) normalized deduplication fingerprint set
 * - Automatic UI chrome noise filter (drops status-bar clock, battery %, common nav labels)
 * - Exports to Markdown (.md), Plain Text (.txt), and structured JSON (.json)
 */
public class TextVaultManager {

    public static final String ACTION_VAULT_UPDATED = "com.xjl.bigbangplus.ACTION_VAULT_UPDATED";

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

        public VaultEntry() {
        }

        public VaultEntry(String sourcePackage, String title, String text, String method) {
            this.id = UUID.randomUUID().toString();
            this.sourcePackage = sourcePackage == null ? "" : sourcePackage;
            this.title = title == null ? "" : title;
            this.text = text == null ? "" : text;
            this.method = method == null ? "采集" : method;
            this.timestamp = System.currentTimeMillis();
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

    // Cross-process safe cache (reloads if file lastModified changed externally)
    private List<VaultEntry> mCachedEntries = null;
    private long mLastLoadedModified = -1L;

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

    private File getVaultFile() {
        File dir = new File(mAppContext.getFilesDir(), "bigbang_vault");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return new File(dir, "vault.json");
    }

    public synchronized List<VaultEntry> loadEntries() {
        File file = getVaultFile();
        if (!file.exists()) {
            mCachedEntries = new ArrayList<>();
            mLastLoadedModified = 0L;
            return new ArrayList<>(mCachedEntries);
        }
        long mod = file.lastModified();
        if (mCachedEntries != null && mod == mLastLoadedModified) {
            return new ArrayList<>(mCachedEntries);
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
            mLastLoadedModified = mod;
            return new ArrayList<>(mCachedEntries);
        } catch (Throwable e) {
            e.printStackTrace();
            mCachedEntries = new ArrayList<>();
            return new ArrayList<>();
        }
    }

    private synchronized void scheduleSave() {
        if (mPendingFlush != null && !mPendingFlush.isDone()) {
            mPendingFlush.cancel(false);
        }
        mPendingFlush = mWriterExecutor.schedule(this::flushNow, 350, TimeUnit.MILLISECONDS);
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
            if (file.exists()) {
                file.delete();
            }
            tmp.renameTo(file);
            mLastLoadedModified = file.lastModified();
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    public synchronized VaultEntry addEntry(String sourcePackage, String title, String text, String method) {
        if (TextUtils.isEmpty(text) || text.trim().isEmpty()) {
            return null;
        }
        String trimmed = text.trim();
        loadEntries();
        // Smart deduplication: avoid duplicating identical consecutive captures (e.g. OCR -> BigBangActivity)
        if (!mCachedEntries.isEmpty()) {
            VaultEntry top = mCachedEntries.get(0);
            if (top != null && !TextUtils.isEmpty(top.text)
                    && fingerprint(top.text).equals(fingerprint(trimmed))) {
                top.timestamp = System.currentTimeMillis();
                flushNow();
                return top;
            }
        }
        VaultEntry entry = new VaultEntry(sourcePackage, title, trimmed, method);
        mCachedEntries.add(0, entry);
        flushNow();
        return entry;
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
            if (mCachedEntries.get(i).id != null && mCachedEntries.get(i).id.equals(id)) {
                mCachedEntries.remove(i);
                break;
            }
        }
        flushNow();
    }

    public synchronized void clearAll() {
        mCachedEntries = new ArrayList<>();
        flushNow();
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
            String fp = fingerprint(normalized);
            if (fp.isEmpty() || mSessionFingerprints.contains(fp)) continue;

            // Smart scroll-overlap boundary dedup:
            // 1) Skip incoming fragment if a recent line already contains it OR is >= 82% similar (OCR 1-char jitter)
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

            // 2) Replace a bottom-clipped fragment from the previous frame if this line completes it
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

    private String fingerprint(String s) {
        return s.replaceAll("\\s+", "")
                .replace('：', ':')
                .replace('，', ',')
                .replace('。', '.')
                .replace('（', '(')
                .replace('）', ')')
                .replace('！', '!')
                .replace('？', '?');
    }

    /**
     * Lightweight character-multiset similarity check for overlapping scroll OCR frames
     * (catches 1-char OCR jitter like "王靖" vs "土靖" or missing separator without false positives).
     */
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
                || s.contains("完成后自动打开炸词")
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
            sb.append("# 万能分词 (BigBangPlus) 文字采集归档\n\n");
            sb.append("> 导出时间：").append(fmt.format(new Date())).append(" | 共 ")
                    .append(entries.size()).append(" 条记录\n\n---\n\n");
        }
        for (int i = entries.size() - 1; i >= 0; i--) {
            VaultEntry e = entries.get(i);
            String timeStr = fmt.format(new Date(e.timestamp));
            if (asMarkdown) {
                sb.append("## ").append(TextUtils.isEmpty(e.title) ? "采集记录" : e.title).append("\n\n");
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
            return new ExportResult(false, "", null, "归档库为空，请先采集文字");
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
