package com.forfan.bigbang.translate;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.forfan.bigbang.util.LocalWordSegmenter;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;

/**
 * 100% Offline Complete Chinese Dictionary Engine (v2.10.0).
 *
 * Built-in pre-indexed WITHOUT ROWID SQLite database (`assets/dict/chinese_dict_offline.db.gz`):
 * 1. 新华字典 (chars): 16,142+ full Xinhua single-character entries (tone-marked Pinyin, radical,
 *    stroke count, traditional variant, full explanation) + 41,000+ CJK Unicode character Pinyin table.
 * 2. 现代汉语词典 (words): 264,000+ modern Chinese words with polyphone-disambiguated tone-marked Pinyin & definitions.
 * 3. 汉语成语大词典 (idioms): 30,895 Chinese idioms with tone-marked Pinyin, explanation, derivation (出处),
 *    example (例句), and pinyin-initial abbreviation index (e.g. "hldj" -> 画龙点睛).
 * 4. 全句多音字智能注音: Longest-match phrase Pinyin annotator for arbitrary Chinese sentences/poems/names.
 *
 * - Zero idle RAM overhead (lazily unpacked once to filesDir/dict/ on first lookup).
 * - Pure Android built-in SQLite -> zero native .so libraries -> 100% 16 KB page-size safe!
 */
public final class OfflineChineseDictionary {

    private static final String ASSET_PATH_RAW = "dict/chinese_dict_offline.db";
    private static final String ASSET_PATH_GZ = "dict/chinese_dict_offline.db.gz";
    private static final String DB_FILE_NAME = "chinese_dict_offline_v2.db";

    private static volatile SQLiteDatabase sDb;
    private static volatile String sLastError = "";
    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BigBang-CnDict");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });

    private OfflineChineseDictionary() {
    }

    public static final class LookupResult {
        public final String formattedText;
        public final String badge;
        public final boolean found;
        public final String phoneticLine;
        public final String speakableEnglish;
        public final String speakableChinese;

        public LookupResult(String formattedText, String badge, boolean found) {
            this(formattedText, badge, found, "", "", "");
        }

        public LookupResult(String formattedText, String badge, boolean found,
                            String phoneticLine, String speakableEnglish, String speakableChinese) {
            this.formattedText = formattedText;
            this.badge = badge;
            this.found = found;
            this.phoneticLine = phoneticLine == null ? "" : phoneticLine;
            this.speakableEnglish = speakableEnglish == null ? "" : speakableEnglish;
            this.speakableChinese = speakableChinese == null ? "" : speakableChinese;
        }
    }

    public interface Callback {
        void onResult(LookupResult result);
    }

    private static InputStream openDictAssetStream(Context appCtx) throws Exception {
        try {
            return appCtx.getAssets().open(ASSET_PATH_RAW);
        } catch (Throwable ignored) {
            return appCtx.getAssets().open(ASSET_PATH_GZ);
        }
    }

    private static SQLiteDatabase getDb(Context context) {
        if (sDb != null && sDb.isOpen()) {
            return sDb;
        }
        synchronized (LOCK) {
            if (sDb != null && sDb.isOpen()) {
                return sDb;
            }
            if (context == null) return null;
            Context appCtx = context.getApplicationContext();
            try {
                File dir = new File(appCtx.getFilesDir(), "dict");
                if (!dir.exists()) dir.mkdirs();
                File dbFile = new File(dir, DB_FILE_NAME);
                // Clean up obsolete v1 cache if present
                File oldV1 = new File(dir, "chinese_dict_offline_v1.db");
                if (oldV1.exists()) oldV1.delete();

                if (!dbFile.exists() || dbFile.length() < 65536L) {
                    File tmp = new File(dir, DB_FILE_NAME + ".tmp");
                    if (tmp.exists()) tmp.delete();
                    try (InputStream raw = openDictAssetStream(appCtx);
                         PushbackInputStream pb = new PushbackInputStream(raw, 2)) {
                        byte[] magic = new byte[2];
                        int readMagic = pb.read(magic);
                        if (readMagic > 0) {
                            pb.unread(magic, 0, readMagic);
                        }
                        boolean isGzip = readMagic == 2
                                && (magic[0] & 0xFF) == 0x1F
                                && (magic[1] & 0xFF) == 0x8B;
                        try (InputStream src = isGzip ? new GZIPInputStream(pb, 32768) : pb;
                             FileOutputStream fos = new FileOutputStream(tmp)) {
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = src.read(buf)) != -1) {
                                fos.write(buf, 0, n);
                            }
                            fos.flush();
                        }
                    }
                    if (tmp.exists() && tmp.length() > 65536L) {
                        if (dbFile.exists()) dbFile.delete();
                        if (!tmp.renameTo(dbFile)) {
                            throw new IllegalStateException("rename failed: " + tmp.getAbsolutePath());
                        }
                    } else {
                        throw new IllegalStateException("unpacked dict too small: " + tmp.length());
                    }
                }
                if (dbFile.exists() && dbFile.length() > 65536L) {
                    sDb = SQLiteDatabase.openDatabase(
                            dbFile.getAbsolutePath(), null,
                            SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
                    sLastError = "";
                }
            } catch (Throwable t) {
                sLastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                android.util.Log.e("OfflineCnDict", "Failed to open offline Chinese dict", t);
            }
            return sDb;
        }
    }

    public static void lookupAsync(Context context, String rawQuery, Callback cb) {
        if (cb == null) return;
        final String q = rawQuery == null ? "" : rawQuery.trim();
        if (q.isEmpty()) {
            MAIN.post(() -> cb.onResult(new LookupResult("", "离线中文字典", false)));
            return;
        }
        final Context appCtx = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            LookupResult res = lookupSync(appCtx, q);
            MAIN.post(() -> cb.onResult(res));
        });
    }

    public static LookupResult lookupSync(Context context, String rawQuery) {
        String q = rawQuery == null ? "" : rawQuery.trim();
        if (q.isEmpty()) {
            return new LookupResult("", "离线中文字典", false);
        }
        SQLiteDatabase db = getDb(context);
        if (db == null) {
            String detail = TextUtils.isEmpty(sLastError) ? "" : ("\n原因：" + sLastError);
            return new LookupResult("本地离线中文词典尚未就绪，请稍后重试。" + detail, "离线词典未就绪", false);
        }

        // Case 1: Pure English / ASCII words, phrases, sentences & Idiom pinyin-initial search!
        if (q.matches("[A-Za-z][A-Za-z0-9\\s'\\-\\.,!?;:]{0,160}")) {
            String cleanEn = q.replaceAll("^[\\p{P}\\s]+|[\\p{P}\\s]+$", "");
            if (cleanEn.isEmpty()) cleanEn = q;
            OfflineDictionary.DictEntry en = OfflineDictionary.lookupEnglish(context, cleanEn);
            List<String> abbrMatches = cleanEn.matches("[A-Za-z]{2,10}")
                    ? queryIdiomsByAbbr(db, cleanEn.toLowerCase(Locale.US), 8)
                    : new ArrayList<>();

            if (en != null) {
                StringBuilder sb = new StringBuilder();
                sb.append("【离线英汉词典（ECDICT）】\n").append(en.formatReadable());
                if (!abbrMatches.isEmpty()) {
                    sb.append("\n\n─── 🏮 同首字母成语反查（")
                            .append(cleanEn.toLowerCase(Locale.US)).append("）───");
                    for (String m : abbrMatches) {
                        sb.append("\n\n").append(m);
                    }
                }
                String phoneticLine = !TextUtils.isEmpty(en.phonetic)
                        ? ("离线音标  /" + en.phonetic + "/")
                        : "";
                return new LookupResult(
                        sb.toString(),
                        "离线英汉词典（ECDICT 77万词条 · 带音标）",
                        true,
                        phoneticLine,
                        en.word,
                        "");
            }
            if (!abbrMatches.isEmpty()) {
                String lower = cleanEn.toLowerCase(Locale.US);
                StringBuilder sb = new StringBuilder();
                sb.append("【成语首字母反查：").append(lower).append("】\n");
                for (int i = 0; i < abbrMatches.size(); i++) {
                    if (i > 0) sb.append("\n\n");
                    sb.append(abbrMatches.get(i));
                }
                return new LookupResult(sb.toString(), "离线成语词典 · 首字母检索（3.1万条）", true, "", "", "");
            }
            String glossary = OfflineDictionary.buildOfflineSentenceGlossary(context, cleanEn);
            if (!TextUtils.isEmpty(glossary)) {
                return new LookupResult(
                        "【离线英汉逐词释义（ECDICT）】\n" + glossary,
                        "离线英汉词典（ECDICT 逐词释义）",
                        true,
                        "",
                        cleanEn,
                        "");
            }
            return new LookupResult(
                    "离线英汉词典暂未收录「" + q + "」，可切换上方「智能翻译」获取在线释义与双语发音。",
                    "离线英汉词典（ECDICT 77万词条）",
                    false,
                    "",
                    cleanEn,
                    "");
        }

        // Strip edge punctuation for clean dictionary lookup while preserving full query for sentence annotation
        String cleanCn = q.replaceAll("^[\\p{P}\\p{S}\\s]+|[\\p{P}\\p{S}\\s]+$", "");
        if (cleanCn.isEmpty()) cleanCn = q;

        // Pre-query ranked offline reverse Chinese -> English hits for short Chinese terms (provides offline English + IPA!)
        String reverseEnPhonetic = "";
        String reverseSpeakEn = "";
        String reverseEnBlock = "";
        if (containsAnyCjk(cleanCn) && cleanCn.length() <= 6) {
            List<OfflineDictionary.DictEntry> revHits = OfflineDictionary.lookupChineseReverse(context, cleanCn, 4);
            if (revHits != null && !revHits.isEmpty()) {
                OfflineDictionary.DictEntry top = revHits.get(0);
                // Only bind English UK/US audio buttons when top ranked hit is a real word with IPA phonetic (never random abbreviations!)
                if (!TextUtils.isEmpty(top.phonetic)) {
                    reverseSpeakEn = top.word;
                    reverseEnPhonetic = "英译：" + top.word + "  /" + top.phonetic + "/";
                }
                StringBuilder rb = new StringBuilder();
                for (int i = 0; i < revHits.size(); i++) {
                    OfflineDictionary.DictEntry e = revHits.get(i);
                    if (i > 0) rb.append("\n");
                    rb.append("• ").append(e.word);
                    if (!TextUtils.isEmpty(e.phonetic)) rb.append("  /").append(e.phonetic).append("/");
                    rb.append(" — ").append(e.translation.split("\n")[0]);
                }
                reverseEnBlock = rb.toString();
            }
        }

        StringBuilder out = new StringBuilder();
        List<String> hitModules = new ArrayList<>();

        // Case 2: Exact Single Hanzi (新华字典)
        if (cleanCn.length() == 1 && isCjk(cleanCn.charAt(0))) {
            String charBlock = querySingleChar(db, cleanCn);
            if (!TextUtils.isEmpty(charBlock)) {
                out.append(charBlock);
                hitModules.add("新华字典");
            }
            if (!TextUtils.isEmpty(reverseEnBlock)) {
                if (out.length() > 0) out.append("\n\n");
                out.append("─── 🌐 对应英文（离线 ECDICT）───\n").append(reverseEnBlock);
            }
            // Append related idioms & common words starting with or containing this character
            List<String> relIdioms = queryIdiomsContaining(db, cleanCn, 5);
            if (!relIdioms.isEmpty()) {
                if (out.length() > 0) out.append("\n\n");
                out.append("─── 🏮 相关成语 ───");
                for (String idm : relIdioms) {
                    out.append("\n• ").append(idm);
                }
            }
            List<String> relWords = queryWordsStartingWith(db, cleanCn, 6);
            if (!relWords.isEmpty()) {
                if (out.length() > 0) out.append("\n\n");
                out.append("─── 📚 常见组词 ───");
                for (String wd : relWords) {
                    out.append("\n• ").append(wd);
                }
            }
            if (out.length() > 0) {
                return new LookupResult(out.toString(), "离线 " + TextUtils.join(" + ", hitModules),
                        true, reverseEnPhonetic, reverseSpeakEn, cleanCn);
            }
        }

        // Case 3: Exact Idiom (成语大词典)
        String idiomBlock = queryExactIdiom(db, cleanCn);
        if (!TextUtils.isEmpty(idiomBlock)) {
            out.append(idiomBlock);
            hitModules.add("成语大词典");
        }

        // Case 4: Exact Modern Chinese Word (现代汉语词典)
        String wordBlock = queryExactWord(db, cleanCn);
        if (!TextUtils.isEmpty(wordBlock)) {
            if (out.length() > 0) out.append("\n\n");
            out.append(wordBlock);
            hitModules.add("现代汉语词典");
        }

        // For short exact idiom/word (2..6 Hanzi), also append quick per-character radical/stroke/pinyin breakdown
        if (out.length() > 0 && cleanCn.length() >= 2 && cleanCn.length() <= 6 && containsAnyCjk(cleanCn)) {
            if (!TextUtils.isEmpty(reverseEnBlock)) {
                out.append("\n\n─── 🌐 对应英文（离线 ECDICT）───\n").append(reverseEnBlock);
            }
            String breakdown = buildCompactCharBreakdown(db, cleanCn);
            if (!TextUtils.isEmpty(breakdown)) {
                out.append("\n\n─── 🔤 逐字拼音与部首 ───\n").append(breakdown);
            }
            return new LookupResult(out.toString(), "离线 " + TextUtils.join(" + ", hitModules) + "（带拼音）",
                    true, reverseEnPhonetic, reverseSpeakEn, cleanCn);
        }

        // Case 5: Fuzzy partial match for short Chinese query (2..6 chars) + full Pinyin annotation
        if (containsAnyCjk(cleanCn)) {
            String annotated = annotateSentencePinyin(db, q);
            if (!TextUtils.isEmpty(annotated)) {
                out.append("【全句智能注音（含多音字识别）】\n").append(annotated);
                hitModules.add("全量注音");
            }
            if (!TextUtils.isEmpty(reverseEnBlock)) {
                out.append("\n\n─── 🌐 对应英文（离线 ECDICT）───\n").append(reverseEnBlock);
            }

            if (cleanCn.length() <= 6) {
                List<String> fuzzyIdioms = queryIdiomsContaining(db, cleanCn, 6);
                if (!fuzzyIdioms.isEmpty()) {
                    out.append("\n\n─── 🏮 匹配成语 ───");
                    for (String s : fuzzyIdioms) out.append("\n• ").append(s);
                    hitModules.add("成语检索");
                }
                List<String> fuzzyWords = queryWordsStartingWith(db, cleanCn, 6);
                if (!fuzzyWords.isEmpty()) {
                    out.append("\n\n─── 📚 匹配词语 ───");
                    for (String s : fuzzyWords) out.append("\n• ").append(s);
                    hitModules.add("词典检索");
                }
            } else {
                // Longer sentence: extract embedded idioms & key words via Jieba offline segmenter!
                String extracted = extractSentenceGlossary(db, q);
                if (!TextUtils.isEmpty(extracted)) {
                    out.append("\n\n─── 📖 句中成语与词语释义 ───\n").append(extracted);
                    hitModules.add("词典拆解");
                }
            }

            if (cleanCn.length() <= 8) {
                String breakdown = buildCompactCharBreakdown(db, cleanCn);
                if (!TextUtils.isEmpty(breakdown)) {
                    out.append("\n\n─── 🔤 逐字新华字典 ───\n").append(breakdown);
                }
            }
            if (out.length() > 0) {
                return new LookupResult(out.toString(), "离线 " + TextUtils.join(" + ", hitModules),
                        true, reverseEnPhonetic, reverseSpeakEn, q);
            }
        }

        return new LookupResult(
                "未在离线中文字典/词典/成语库中命中「" + q + "」。\n支持输入：英文单词/词组（带音标发音）、单个汉字、现代汉语词语、成语、成语拼音首字母（如 hldj）或整段中文自动注音。",
                "离线中英词典（108万词条）", false);
    }

    private static String querySingleChar(SQLiteDatabase db, String ch) {
        try (Cursor c = db.rawQuery(
                "SELECT w, p, r, s, o, e FROM chars WHERE w = ? LIMIT 1",
                new String[]{ch})) {
            if (c.moveToFirst()) {
                String w = c.getString(0);
                String py = safeStr(c.getString(1));
                String rad = safeStr(c.getString(2));
                int strokes = c.getInt(3);
                String oldW = safeStr(c.getString(4));
                String expl = safeStr(c.getString(5));

                StringBuilder sb = new StringBuilder();
                sb.append("【新华字典】 ").append(w);
                if (!py.isEmpty()) sb.append("   [ ").append(py).append(" ]");
                List<String> meta = new ArrayList<>();
                if (!rad.isEmpty()) meta.add("部首：" + rad);
                if (strokes > 0) meta.add("笔画：" + strokes + "画");
                if (!oldW.isEmpty()) meta.add("繁体：" + oldW);
                if (!meta.isEmpty()) {
                    sb.append("\n").append(TextUtils.join("  ·  ", meta));
                }
                if (!expl.isEmpty()) {
                    sb.append("\n\n").append(expl);
                } else {
                    sb.append("\n\n（生僻/扩展字，已标注标准汉语拼音）");
                }
                return sb.toString();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String queryExactIdiom(SQLiteDatabase db, String q) {
        try (Cursor c = db.rawQuery(
                "SELECT w, p, a, e, d, x FROM idioms WHERE w = ? LIMIT 1",
                new String[]{q})) {
            if (c.moveToFirst()) {
                String w = c.getString(0);
                String py = safeStr(c.getString(1));
                String abbr = safeStr(c.getString(2));
                String expl = safeStr(c.getString(3));
                String deriv = safeStr(c.getString(4));
                String ex = safeStr(c.getString(5));

                StringBuilder sb = new StringBuilder();
                sb.append("【汉语成语】 ").append(w);
                if (!py.isEmpty()) sb.append("\n拼音：").append(py);
                if (!abbr.isEmpty()) sb.append("   （缩写：").append(abbr).append("）");
                if (!expl.isEmpty()) sb.append("\n\n释义：").append(expl);
                if (!deriv.isEmpty()) sb.append("\n出处：").append(deriv);
                if (!ex.isEmpty()) sb.append("\n例句：").append(ex);
                return sb.toString();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String queryExactWord(SQLiteDatabase db, String q) {
        try (Cursor c = db.rawQuery(
                "SELECT w, p, e FROM words WHERE w = ? LIMIT 1",
                new String[]{q})) {
            if (c.moveToFirst()) {
                String w = c.getString(0);
                String py = safeStr(c.getString(1));
                String expl = safeStr(c.getString(2));
                StringBuilder sb = new StringBuilder();
                sb.append("【现代汉语词典】 ").append(w);
                if (!py.isEmpty()) sb.append("   [ ").append(py).append(" ]");
                if (!expl.isEmpty()) sb.append("\n\n").append(expl);
                return sb.toString();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static List<String> queryIdiomsByAbbr(SQLiteDatabase db, String abbr, int limit) {
        List<String> out = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT w, p, e FROM idioms WHERE a = ? LIMIT ?",
                new String[]{abbr, String.valueOf(limit)})) {
            while (c.moveToNext()) {
                String w = c.getString(0);
                String py = safeStr(c.getString(1));
                String expl = safeStr(c.getString(2));
                out.add("• " + w + (py.isEmpty() ? "" : " [" + py + "]")
                        + (expl.isEmpty() ? "" : "\n  " + trimSnippet(expl, 90)));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static List<String> queryIdiomsContaining(SQLiteDatabase db, String sub, int limit) {
        List<String> out = new ArrayList<>();
        // First fast prefix match (uses PRIMARY KEY B-tree!), then contains match if room left
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        try (Cursor c = db.rawQuery(
                "SELECT w, p, e FROM idioms WHERE w >= ? AND w < ? LIMIT ?",
                new String[]{sub, nextPrefixUpperBound(sub), String.valueOf(limit)})) {
            while (c.moveToNext()) {
                String w = c.getString(0);
                if (seen.add(w)) {
                    String py = safeStr(c.getString(1));
                    String expl = safeStr(c.getString(2));
                    out.add(w + (py.isEmpty() ? "" : " [" + py + "]") + " — " + trimSnippet(expl, 65));
                }
            }
        } catch (Throwable ignored) {
        }
        if (out.size() < limit) {
            try (Cursor c = db.rawQuery(
                    "SELECT w, p, e FROM idioms WHERE w LIKE ? LIMIT ?",
                    new String[]{"%" + sub + "%", String.valueOf(limit + 3)})) {
                while (c.moveToNext() && out.size() < limit) {
                    String w = c.getString(0);
                    if (seen.add(w)) {
                        String py = safeStr(c.getString(1));
                        String expl = safeStr(c.getString(2));
                        out.add(w + (py.isEmpty() ? "" : " [" + py + "]") + " — " + trimSnippet(expl, 65));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static List<String> queryWordsStartingWith(SQLiteDatabase db, String prefix, int limit) {
        List<String> out = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT w, p, e FROM words WHERE w >= ? AND w < ? LIMIT ?",
                new String[]{prefix, nextPrefixUpperBound(prefix), String.valueOf(limit + 2)})) {
            while (c.moveToNext() && out.size() < limit) {
                String w = c.getString(0);
                if (prefix.equals(w)) continue;
                String py = safeStr(c.getString(1));
                String expl = safeStr(c.getString(2));
                out.add(w + (py.isEmpty() ? "" : " [" + py + "]") + " — " + trimSnippet(expl, 55));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String buildCompactCharBreakdown(SQLiteDatabase db, String text) {
        StringBuilder sb = new StringBuilder();
        LinkedHashSet<Character> seen = new LinkedHashSet<>();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (!isCjk(ch) || !seen.add(ch)) continue;
            try (Cursor c = db.rawQuery(
                    "SELECT p, r, s, o, e FROM chars WHERE w = ? LIMIT 1",
                    new String[]{String.valueOf(ch)})) {
                if (c.moveToFirst()) {
                    if (sb.length() > 0) sb.append("\n");
                    String py = safeStr(c.getString(0));
                    String rad = safeStr(c.getString(1));
                    int strokes = c.getInt(2);
                    String oldW = safeStr(c.getString(3));
                    String expl = safeStr(c.getString(4));
                    sb.append("• ").append(ch);
                    if (!py.isEmpty()) sb.append(" [").append(py).append("]");
                    if (!rad.isEmpty()) sb.append("  部首:").append(rad);
                    if (strokes > 0) sb.append(" ").append(strokes).append("画");
                    if (!oldW.isEmpty()) sb.append(" 繁:").append(oldW);
                    if (!expl.isEmpty()) sb.append("\n  ").append(trimSnippet(expl.replace("\n", " "), 70));
                }
            } catch (Throwable ignored) {
            }
        }
        return sb.toString();
    }

    /**
     * Longest-match offline Chinese Pinyin annotator (handles multi-char polyphones like 银行/成长/重庆/音乐!).
     */
    private static String annotateSentencePinyin(SQLiteDatabase db, String text) {
        if (TextUtils.isEmpty(text)) return "";
        String bounded = text.length() > 260 ? text.substring(0, 260) + "…" : text;
        StringBuilder pyLine = new StringBuilder();
        int n = bounded.length();
        int i = 0;
        while (i < n) {
            char ch = bounded.charAt(i);
            if (!isCjk(ch)) {
                pyLine.append(ch);
                i++;
                continue;
            }
            String matchedPy = null;
            int matchedLen = 0;
            int maxL = Math.min(4, n - i);
            for (int l = maxL; l >= 2; l--) {
                String sub = bounded.substring(i, i + l);
                if (!allCjk(sub)) continue;
                String hit = queryPhrasePinyinOnly(db, sub);
                if (!TextUtils.isEmpty(hit)) {
                    matchedPy = hit;
                    matchedLen = l;
                    break;
                }
            }
            if (matchedPy == null) {
                matchedPy = querySingleCharPrimaryPinyin(db, String.valueOf(ch));
                matchedLen = 1;
            }
            if (pyLine.length() > 0 && pyLine.charAt(pyLine.length() - 1) != ' '
                    && pyLine.charAt(pyLine.length() - 1) != '\n') {
                pyLine.append(' ');
            }
            pyLine.append(TextUtils.isEmpty(matchedPy) ? bounded.substring(i, i + matchedLen) : matchedPy);
            i += matchedLen;
            if (i < n && isCjk(bounded.charAt(i))) {
                pyLine.append(' ');
            }
        }
        return bounded + "\n" + pyLine.toString().replaceAll(" {2,}", " ").trim();
    }

    private static String extractSentenceGlossary(SQLiteDatabase db, String text) {
        List<String> tokens = LocalWordSegmenter.segmentSmart(text);
        LinkedHashSet<String> checked = new LinkedHashSet<>();
        StringBuilder sb = new StringBuilder();
        int count = 0;
        // Pass 1: 4-char idioms / multi-char words
        for (String tok : tokens) {
            if (count >= 10) break;
            if (tok == null || tok.length() < 2 || !allCjk(tok) || !checked.add(tok)) continue;
            try (Cursor c = db.rawQuery("SELECT p, e FROM idioms WHERE w = ? LIMIT 1", new String[]{tok})) {
                if (c.moveToFirst()) {
                    if (sb.length() > 0) sb.append("\n");
                    sb.append("• [成语] ").append(tok).append(" [").append(safeStr(c.getString(0)))
                            .append("]：").append(trimSnippet(safeStr(c.getString(1)), 75));
                    count++;
                    continue;
                }
            } catch (Throwable ignored) {
            }
            try (Cursor c = db.rawQuery("SELECT p, e FROM words WHERE w = ? LIMIT 1", new String[]{tok})) {
                if (c.moveToFirst()) {
                    if (sb.length() > 0) sb.append("\n");
                    sb.append("• ").append(tok).append(" [").append(safeStr(c.getString(0)))
                            .append("]：").append(trimSnippet(safeStr(c.getString(1)), 65));
                    count++;
                }
            } catch (Throwable ignored) {
            }
        }
        return sb.toString();
    }

    private static String queryPhrasePinyinOnly(SQLiteDatabase db, String phrase) {
        try (Cursor c = db.rawQuery("SELECT p FROM phrase_py WHERE w = ? LIMIT 1", new String[]{phrase})) {
            if (c.moveToFirst()) return safeStr(c.getString(0));
        } catch (Throwable ignored) {
        }
        try (Cursor c = db.rawQuery("SELECT p FROM idioms WHERE w = ? LIMIT 1", new String[]{phrase})) {
            if (c.moveToFirst()) return safeStr(c.getString(0));
        } catch (Throwable ignored) {
        }
        try (Cursor c = db.rawQuery("SELECT p FROM words WHERE w = ? LIMIT 1", new String[]{phrase})) {
            if (c.moveToFirst()) return safeStr(c.getString(0));
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String querySingleCharPrimaryPinyin(SQLiteDatabase db, String ch) {
        try (Cursor c = db.rawQuery("SELECT p FROM chars WHERE w = ? LIMIT 1", new String[]{ch})) {
            if (c.moveToFirst()) {
                String p = safeStr(c.getString(0));
                int comma = p.indexOf(',');
                return comma > 0 ? p.substring(0, comma).trim() : p;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String nextPrefixUpperBound(String prefix) {
        if (TextUtils.isEmpty(prefix)) return "\uFFFF";
        char last = prefix.charAt(prefix.length() - 1);
        return prefix.substring(0, prefix.length() - 1) + (char) (last + 1);
    }

    private static boolean isCjk(char c) {
        return (c >= '\u4e00' && c <= '\u9fff')
                || (c >= '\u3400' && c <= '\u4dbf')
                || (c >= '\uf900' && c <= '\ufaff');
    }

    private static boolean containsAnyCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (isCjk(s.charAt(i))) return true;
        }
        return false;
    }

    private static boolean allCjk(String s) {
        if (TextUtils.isEmpty(s)) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!isCjk(s.charAt(i))) return false;
        }
        return true;
    }

    private static String safeStr(String s) {
        return s == null ? "" : s.trim();
    }

    private static String trimSnippet(String s, int maxLen) {
        if (TextUtils.isEmpty(s)) return "";
        String flat = s.replace("\n", " ").trim();
        return flat.length() <= maxLen ? flat : flat.substring(0, maxLen) + "…";
    }
}
