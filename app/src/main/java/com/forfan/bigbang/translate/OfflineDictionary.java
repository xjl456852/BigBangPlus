package com.forfan.bigbang.translate;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.text.TextUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * 100% Offline Full English <-> Chinese Dictionary powered by ECDICT SQLite (WITHOUT ROWID B-tree).
 *
 * - Zero idle RAM overhead (lazily unpacked once to filesDir/dict/ on first lookup).
 * - <2ms O(log N) exact lookup with automatic English inflection lemmatization (-s/-es/-ed/-ing/-ies/-ly).
 * - Supports reverse Chinese -> English lookup and offline sentence keyword glossary fallback.
 * - Zero native .so dependencies (uses Android built-in SQLite -> 100% 16 KB page-size safe!).
 */
public final class OfflineDictionary {

    private static final String ASSET_PATH_RAW = "dict/ecdict_offline.db";
    private static final String ASSET_PATH_GZ = "dict/ecdict_offline.db.gz";
    private static final String DB_FILE_NAME = "ecdict_offline_v2.db";
    private static final Pattern EN_WORD = Pattern.compile("[a-zA-Z][a-zA-Z'\\-]{1,36}");

    private static volatile SQLiteDatabase sDb;
    private static final Object LOCK = new Object();

    private OfflineDictionary() {
    }

    public static class DictEntry {
        public final String word;
        public final String phonetic;
        public final String tags;
        public final String translation;

        public DictEntry(String word, String phonetic, String tags, String translation) {
            this.word = word;
            this.phonetic = normalizeIpa(phonetic);
            this.tags = tags == null ? "" : tags;
            this.translation = translation == null ? "" : translation.replace("\\n", "\n");
        }

        public static String normalizeIpa(String raw) {
            if (raw == null || raw.trim().isEmpty()) return "";
            // Convert legacy ECDICT ASCII stress marks & Cyrillic schwa into crisp standard IPA
            return raw.trim()
                    .replace("'", "ˈ")
                    .replace(",", "ˌ")
                    .replace('\u04d9', '\u0259')
                    .replace('\u0261', 'g');
        }

        public String formatReadable() {
            StringBuilder sb = new StringBuilder();
            sb.append(word);
            if (!phonetic.isEmpty()) {
                sb.append("  /").append(phonetic).append("/");
            }
            if (!tags.isEmpty()) {
                sb.append("  [").append(tags).append("]");
            }
            sb.append("\n").append(translation);
            return sb.toString();
        }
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
                File oldV1 = new File(dir, "ecdict_offline_v1.db");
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
                        tmp.renameTo(dbFile);
                    }
                }
                if (dbFile.exists() && dbFile.length() > 65536L) {
                    sDb = SQLiteDatabase.openDatabase(
                            dbFile.getAbsolutePath(), null,
                            SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
                }
            } catch (Throwable t) {
                android.util.Log.e("OfflineEnDict", "Failed to open offline ECDICT", t);
            }
            return sDb;
        }
    }

    /**
     * Looks up an English word or short phrase offline with automatic stem/inflection fallback.
     */
    public static DictEntry lookupEnglish(Context context, String rawQuery) {
        if (TextUtils.isEmpty(rawQuery)) return null;
        String clean = rawQuery.trim().replaceAll("^[^a-zA-Z]+|[^a-zA-Z]+$", "");
        if (clean.isEmpty() || clean.length() > 64) return null;

        SQLiteDatabase db = getDb(context);
        if (db == null) return null;

        String lower = clean.toLowerCase(Locale.US);
        DictEntry exact = queryExact(db, lower);
        if (exact != null) return exact;

        // Try common English inflection roots (plurals, past tense, gerunds, adverbs, comparatives)
        for (String stem : generateCandidateStems(lower)) {
            DictEntry hit = queryExact(db, stem);
            if (hit != null) return hit;
        }
        return null;
    }

    /**
     * Reverse offline lookup for short Chinese words/phrases (1-6 chars) -> matching English words.
     */
    public static List<DictEntry> lookupChineseReverse(Context context, String cnQuery, int limit) {
        List<DictEntry> out = new ArrayList<>();
        if (TextUtils.isEmpty(cnQuery)) return out;
        String q = cnQuery.trim();
        if (q.isEmpty() || q.length() > 8) return out;
        SQLiteDatabase db = getDb(context);
        if (db == null) return out;

        // Prioritize core/tagged entries first (g != '') so common everyday English words appear at the top!
        String likeArg = "%" + q + "%";
        try (Cursor c = db.rawQuery(
                "SELECT w, p, g, t FROM dict WHERE g != '' AND t LIKE ? ORDER BY length(w) ASC LIMIT ?",
                new String[]{likeArg, String.valueOf(limit)})) {
            while (c.moveToNext()) {
                out.add(new DictEntry(c.getString(0), c.getString(1), c.getString(2), c.getString(3)));
            }
        } catch (Throwable ignored) {
        }
        if (out.isEmpty()) {
            try (Cursor c = db.rawQuery(
                    "SELECT w, p, g, t FROM dict WHERE t LIKE ? ORDER BY length(w) ASC LIMIT ?",
                    new String[]{likeArg, String.valueOf(limit)})) {
                while (c.moveToNext()) {
                    out.add(new DictEntry(c.getString(0), c.getString(1), c.getString(2), c.getString(3)));
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /**
     * Offline sentence glossary fallback when device has no internet: looks up key English words in the sentence.
     */
    public static String buildOfflineSentenceGlossary(Context context, String text) {
        if (TextUtils.isEmpty(text)) return "";
        Matcher m = EN_WORD.matcher(text);
        LinkedHashSet<String> words = new LinkedHashSet<>();
        while (m.find() && words.size() < 12) {
            String w = m.group().toLowerCase(Locale.US);
            if (w.length() >= 3 && !isStopWord(w)) {
                words.add(w);
            }
        }
        if (words.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int hits = 0;
        for (String w : words) {
            DictEntry e = lookupEnglish(context, w);
            if (e != null) {
                if (hits > 0) sb.append("\n");
                String firstLine = e.translation.split("\n")[0];
                sb.append("• ").append(e.word);
                if (!e.phonetic.isEmpty()) sb.append(" /").append(e.phonetic).append("/");
                sb.append("：").append(firstLine);
                hits++;
            }
        }
        return sb.toString();
    }

    private static DictEntry queryExact(SQLiteDatabase db, String lowerKey) {
        try (Cursor c = db.rawQuery(
                "SELECT w, p, g, t FROM dict WHERE k = ? LIMIT 1",
                new String[]{lowerKey})) {
            if (c.moveToFirst()) {
                return new DictEntry(c.getString(0), c.getString(1), c.getString(2), c.getString(3));
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static List<String> generateCandidateStems(String w) {
        List<String> list = new ArrayList<>();
        int len = w.length();
        if (len <= 3) return list;
        if (w.endsWith("ies") && len > 4) list.add(w.substring(0, len - 3) + "y");
        if (w.endsWith("ves") && len > 4) {
            list.add(w.substring(0, len - 3) + "f");
            list.add(w.substring(0, len - 3) + "fe");
        }
        if (w.endsWith("es") && len > 4) list.add(w.substring(0, len - 2));
        if (w.endsWith("s") && !w.endsWith("ss")) list.add(w.substring(0, len - 1));
        if (w.endsWith("ied") && len > 4) list.add(w.substring(0, len - 3) + "y");
        if (w.endsWith("ed") && len > 4) {
            String base = w.substring(0, len - 2);
            list.add(base);
            list.add(base + "e");
            if (base.length() >= 3 && base.charAt(base.length() - 1) == base.charAt(base.length() - 2)) {
                list.add(base.substring(0, base.length() - 1));
            }
        }
        if (w.endsWith("ing") && len > 5) {
            String base = w.substring(0, len - 3);
            list.add(base);
            list.add(base + "e");
            if (base.length() >= 3 && base.charAt(base.length() - 1) == base.charAt(base.length() - 2)) {
                list.add(base.substring(0, base.length() - 1));
            }
        }
        if (w.endsWith("ily") && len > 5) list.add(w.substring(0, len - 3) + "y");
        if (w.endsWith("ly") && len > 4) list.add(w.substring(0, len - 2));
        if (w.endsWith("er") && len > 4) {
            list.add(w.substring(0, len - 2));
            list.add(w.substring(0, len - 1));
        }
        if (w.endsWith("est") && len > 5) {
            list.add(w.substring(0, len - 3));
            list.add(w.substring(0, len - 2));
        }
        return list;
    }

    private static boolean isStopWord(String w) {
        return "the".equals(w) || "and".equals(w) || "for".equals(w) || "that".equals(w)
                || "this".equals(w) || "with".equals(w) || "from".equals(w) || "are".equals(w)
                || "was".equals(w) || "were".equals(w) || "have".equals(w) || "has".equals(w)
                || "not".equals(w) || "but".equals(w) || "you".equals(w) || "your".equals(w);
    }
}
