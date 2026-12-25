package com.forfan.bigbang.translate;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hybrid Offline-First + Multi-Route Free High-Concurrency Neural Translator (v2.5.0).
 *
 * Architecture:
 * 1. Instant Offline Dictionary (ECDICT full SQLite, <2ms, 0 network, permanent & unlimited):
 *    - Immediately shows IPA phonetics, exam tags, and full definitions for English words/phrases
 *      and reverse Chinese -> English lookups even in airplane mode!
 * 2. Multi-Route Free Keyless Online Neural Translation (zero API key, auto-failover):
 *    - Route 1: Microsoft Bing LLM Translator (`cn.bing.com/translator` -> `ttranslatev3`,
 *      directly accessible in Mainland China without VPN, cached token + cookies!)
 *    - Route 2: Google Translate GTX (`translate.googleapis.com/translate_a/single?client=gtx`)
 *    - Route 3: MyMemory Public Translation API (`api.mymemory.translated.net/get`)
 *    - Route 4: Youdao / Baidu Dict Suggest (`dict.youdao.com/suggest`, direct in China)
 * 3. Graceful Offline Sentence Glossary fallback when completely offline.
 */
public final class SmartTranslator {

    public static final String TARGET_AUTO = "auto";
    public static final String TARGET_ZH = "zh";
    public static final String TARGET_ZH_TW = "zh-TW";
    public static final String TARGET_EN = "en";
    public static final String TARGET_JA = "ja";
    public static final String TARGET_KO = "ko";
    public static final String TARGET_FR = "fr";
    public static final String TARGET_DE = "de";
    public static final String TARGET_RU = "ru";
    public static final String TARGET_ES = "es";

    public static final String[] ALL_TARGET_MODES = {
            TARGET_AUTO, TARGET_ZH, TARGET_EN, TARGET_JA, TARGET_KO,
            TARGET_FR, TARGET_DE, TARGET_RU, TARGET_ES, TARGET_ZH_TW
    };

    public static final String[] ALL_TARGET_MENU_LABELS = {
            "自动互译（中 ↔ 英）",
            "译为 简体中文",
            "译为 英语 (English)",
            "译为 日语 (日本語)",
            "译为 韩语 (한국어)",
            "译为 法语 (Français)",
            "译为 德语 (Deutsch)",
            "译为 俄语 (Русский)",
            "译为 西班牙语 (Español)",
            "译为 繁体中文（繁體）"
    };

    public static String getTargetPillLabel(String mode) {
        if (TARGET_ZH.equals(mode)) return "→ 简体中文 ▾";
        if (TARGET_ZH_TW.equals(mode)) return "→ 繁体中文 ▾";
        if (TARGET_EN.equals(mode)) return "→ 英语 ▾";
        if (TARGET_JA.equals(mode)) return "→ 日语 ▾";
        if (TARGET_KO.equals(mode)) return "→ 韩语 ▾";
        if (TARGET_FR.equals(mode)) return "→ 法语 ▾";
        if (TARGET_DE.equals(mode)) return "→ 德语 ▾";
        if (TARGET_RU.equals(mode)) return "→ 俄语 ▾";
        if (TARGET_ES.equals(mode)) return "→ 西班牙语 ▾";
        return "自动中英 ▾";
    }

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "BigBang-Translator");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // Cached Bing cn.bing.com session tokens (reused for 8 minutes -> ~150ms fast POSTs!)
    private static final Object BING_LOCK = new Object();
    private static String sBingIg = "";
    private static String sBingKey = "";
    private static String sBingToken = "";
    private static String sBingCookies = "";
    private static long sBingTokenFetchedMs = 0L;

    private static final Pattern BING_IG_PATTERN = Pattern.compile("IG:\"([^\"]+)\"");
    private static final Pattern BING_PARAMS_PATTERN =
            Pattern.compile("params_AbusePreventionHelper\\s*=\\s*\\[(\\d+),\"([^\"]+)\"");

    private SmartTranslator() {
    }

    public static class Result {
        public final String translatedText;
        public final String engineName;
        public final boolean isFinal;
        public final String phoneticLine;
        public final String speakableEnglish;
        public final String speakableChinese;

        public Result(String translatedText, String engineName, boolean isFinal) {
            this(translatedText, engineName, isFinal, "", "", "");
        }

        public Result(String translatedText, String engineName, boolean isFinal,
                      String phoneticLine, String speakableEnglish, String speakableChinese) {
            this.translatedText = translatedText;
            this.engineName = engineName;
            this.isFinal = isFinal;
            this.phoneticLine = phoneticLine == null ? "" : phoneticLine;
            this.speakableEnglish = speakableEnglish == null ? "" : speakableEnglish;
            this.speakableChinese = speakableChinese == null ? "" : speakableChinese;
        }
    }

    public interface Callback {
        void onResult(Result result);
    }

    private static final class OfflinePreview {
        String dictBlock;
        String phoneticLine = "";
        String speakableEnglish = "";
    }

    public static void translateAsync(Context context, String rawText, String targetMode, Callback cb) {
        if (cb == null) return;
        final String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) {
            MAIN.post(() -> cb.onResult(new Result("", "", true)));
            return;
        }
        final Context appCtx = context.getApplicationContext();
        final String resolvedTarget = resolveTargetLang(text, targetMode);
        final boolean isMostlyChinese = isMostlyChinese(text);
        final boolean inputHasEnglish = !isMostlyChinese && containsAsciiLetter(text);

        EXECUTOR.execute(() -> {
            // Phase 1: Instant Offline ECDICT Dictionary lookup (<2ms, works 100% offline with IPA!)
            OfflinePreview offline = tryOfflineDictionaryPreview(appCtx, text, isMostlyChinese);
            String offlineDictBlock = offline.dictBlock;

            // Strict symmetry for audio buttons:
            // - English -> Chinese: input IS already the English word -> show UK/US buttons immediately, wait for Chinese for 朗读.
            // - Chinese -> English: wait until the REAL English translation arrives before showing UK/US buttons & IPA!
            String phase1SpeakEn = inputHasEnglish
                    ? (!TextUtils.isEmpty(offline.speakableEnglish) ? offline.speakableEnglish : cleanSingleLine(text))
                    : "";
            String phase1SpeakCn = isMostlyChinese ? cleanSingleLine(text) : "";
            String phase1Phonetic = inputHasEnglish ? offline.phoneticLine : "";

            if (!TextUtils.isEmpty(offlineDictBlock)) {
                final String partial = offlineDictBlock + "\n\n⏳ 正在同步获取在线神经译文与真人音标…";
                final String pLine = phase1Phonetic;
                final String pEn = phase1SpeakEn;
                final String pCn = phase1SpeakCn;
                MAIN.post(() -> cb.onResult(new Result(partial, "离线 ECDICT 全量词典", false, pLine, pEn, pCn)));
            } else if (!TextUtils.isEmpty(phase1SpeakCn) || !TextUtils.isEmpty(phase1SpeakEn)) {
                final String waiting = "正在翻译（微软 Bing LLM 翻译）…";
                final String pLine = phase1Phonetic;
                final String pEn = phase1SpeakEn;
                final String pCn = phase1SpeakCn;
                MAIN.post(() -> cb.onResult(new Result(waiting, "离线词典 + 多路免费神经翻译", false, pLine, pEn, pCn)));
            }

            // Phase 2: Multi-route Free Online Neural Translation cascade
            String onlineText = null;
            String onlineEngine = null;

            // Route 1: Microsoft Bing LLM Translator (cn.bing.com - fast & direct in Mainland China!)
            onlineText = tryBingChinaTranslate(text, resolvedTarget);
            if (!TextUtils.isEmpty(onlineText)) {
                onlineEngine = "微软 Bing LLM 翻译";
            }

            // Route 2: Google GTX (ultra-accurate global endpoint)
            if (TextUtils.isEmpty(onlineText)) {
                onlineText = tryGoogleGtxTranslate(text, resolvedTarget);
                if (!TextUtils.isEmpty(onlineText)) {
                    onlineEngine = "Google 神经翻译";
                }
            }

            // Route 3: MyMemory Public API (documented keyless fallback)
            if (TextUtils.isEmpty(onlineText)) {
                onlineText = tryMyMemoryTranslate(text, isMostlyChinese, resolvedTarget);
                if (!TextUtils.isEmpty(onlineText)) {
                    onlineEngine = "MyMemory 公共翻译";
                }
            }

            // Route 4: Youdao Dict Suggest (direct-in-China word/phrase fallback)
            if (TextUtils.isEmpty(onlineText) && text.length() <= 60) {
                onlineText = tryYoudaoSuggest(text);
                if (!TextUtils.isEmpty(onlineText)) {
                    onlineEngine = "有道在线词典";
                }
            }

            // Compose clean final output + Online UK/US IPA Phonetics + Audio targets
            if (!TextUtils.isEmpty(onlineText)) {
                String finalSpeakEn = phase1SpeakEn;
                String finalSpeakCn = phase1SpeakCn;
                String phoneticTarget = "";

                if (inputHasEnglish) {
                    finalSpeakEn = cleanSingleLine(text);
                    if (isMostlyChinese(onlineText)) {
                        finalSpeakCn = cleanSingleLine(onlineText);
                    }
                    phoneticTarget = stripEdgePunct(text);
                } else if (TARGET_EN.equals(resolvedTarget) && containsAsciiLetter(onlineText)) {
                    finalSpeakEn = cleanSingleLine(onlineText);
                    phoneticTarget = stripEdgePunct(onlineText);
                }

                // When Chinese -> English produces an actual English word/phrase (e.g. "Time"),
                // look up THAT exact English word in offline ECDICT so we show its full authentic dictionary entry
                // instead of unrelated reverse-search candidates!
                String finalPhonetic = phase1Phonetic;
                if (!TextUtils.isEmpty(phoneticTarget) && isShortEnglishPhraseForPhonetics(phoneticTarget)) {
                    if (isMostlyChinese) {
                        OfflineDictionary.DictEntry outEn = OfflineDictionary.lookupEnglish(appCtx, phoneticTarget);
                        if (outEn != null) {
                            offlineDictBlock = outEn.formatReadable();
                            if (!TextUtils.isEmpty(outEn.phonetic)) {
                                finalPhonetic = "离线音标  /" + outEn.phonetic + "/";
                            }
                        }
                    } else if (TextUtils.isEmpty(finalPhonetic)) {
                        OfflineDictionary.DictEntry outEn = OfflineDictionary.lookupEnglish(appCtx, phoneticTarget);
                        if (outEn != null && !TextUtils.isEmpty(outEn.phonetic)) {
                            finalPhonetic = "离线音标  /" + outEn.phonetic + "/";
                        }
                    }
                    String onlinePhonetics = fetchOnlinePhonetics(phoneticTarget);
                    if (!TextUtils.isEmpty(onlinePhonetics)) {
                        finalPhonetic = onlinePhonetics;
                    }
                }

                String combined;
                String badge;
                if (!TextUtils.isEmpty(offlineDictBlock)) {
                    combined = onlineText + "\n\n─── 📖 本地离线词典（ECDICT）───\n" + offlineDictBlock;
                    badge = onlineEngine + " + 离线词典";
                } else {
                    combined = onlineText;
                    badge = onlineEngine;
                }
                final String finalOut = combined;
                final String finalBadge = badge;
                final String outPhonetic = finalPhonetic;
                final String outSpeakEn = finalSpeakEn;
                final String outSpeakCn = finalSpeakCn;
                MAIN.post(() -> cb.onResult(new Result(finalOut, finalBadge, true, outPhonetic, outSpeakEn, outSpeakCn)));
                return;
            }

            // Phase 3: Fully Offline Fallback (Airplane mode / no network!)
            // Only here (when no online translation is available) do we expose the ranked offline English match!
            if (!TextUtils.isEmpty(offlineDictBlock)) {
                final String out = offlineDictBlock;
                final boolean allowOfflineEn = inputHasEnglish || TARGET_EN.equals(resolvedTarget);
                final String outPhonetic = allowOfflineEn ? offline.phoneticLine : "";
                final String outSpeakEn = allowOfflineEn
                        ? (!TextUtils.isEmpty(offline.speakableEnglish) ? offline.speakableEnglish : phase1SpeakEn)
                        : "";
                final String outSpeakCn = phase1SpeakCn;
                MAIN.post(() -> cb.onResult(new Result(out, "离线 ECDICT 全量词典（当前离线）", true,
                        outPhonetic, outSpeakEn, outSpeakCn)));
                return;
            }
            if (!isMostlyChinese) {
                String glossary = OfflineDictionary.buildOfflineSentenceGlossary(appCtx, text);
                if (!TextUtils.isEmpty(glossary)) {
                    final String out = "【当前离线 · 关键词离线释义】\n" + glossary;
                    final String outSpeakEn = phase1SpeakEn;
                    MAIN.post(() -> cb.onResult(new Result(out, "离线 ECDICT 逐词释义", true, "", outSpeakEn, "")));
                    return;
                }
            }

            final String failSpeakEn = phase1SpeakEn;
            final String failSpeakCn = phase1SpeakCn;
            MAIN.post(() -> cb.onResult(new Result(
                    "暂时无法连接在线翻译服务，且本地离线词典未命中该句。\n请检查网络后点击右上角重试，或选中单个英文/中文词汇使用离线词典速查。",
                    "网络不可用", true, phase1Phonetic, failSpeakEn, failSpeakCn)));
        });
    }

    private static OfflinePreview tryOfflineDictionaryPreview(Context ctx, String text, boolean isMostlyChinese) {
        OfflinePreview preview = new OfflinePreview();
        if (text.length() > 48 || text.contains("\n")) return preview;
        if (!isMostlyChinese) {
            String cleanEn = stripEdgePunct(text);
            String[] tokens = cleanEn.split("\\s+");
            if (tokens.length <= 4 && !cleanEn.isEmpty()) {
                OfflineDictionary.DictEntry entry = OfflineDictionary.lookupEnglish(ctx, cleanEn);
                if (entry != null) {
                    preview.dictBlock = entry.formatReadable();
                    preview.speakableEnglish = entry.word;
                    if (!TextUtils.isEmpty(entry.phonetic)) {
                        preview.phoneticLine = "离线音标  /" + entry.phonetic + "/";
                    }
                    return preview;
                }
            }
        } else if (text.length() <= 6) {
            List<OfflineDictionary.DictEntry> hits = OfflineDictionary.lookupChineseReverse(ctx, text, 6);
            if (!hits.isEmpty()) {
                OfflineDictionary.DictEntry top = hits.get(0);
                if (!TextUtils.isEmpty(top.phonetic)) {
                    preview.speakableEnglish = top.word;
                    preview.phoneticLine = top.word + "  /" + top.phonetic + "/";
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < hits.size(); i++) {
                    OfflineDictionary.DictEntry e = hits.get(i);
                    if (i > 0) sb.append("\n");
                    sb.append("• ").append(e.word);
                    if (!e.phonetic.isEmpty()) sb.append("  /").append(e.phonetic).append("/");
                    sb.append(" — ").append(e.translation.split("\n")[0]);
                }
                preview.dictBlock = sb.toString();
                return preview;
            }
        }
        return preview;
    }

    private static boolean containsAsciiLetter(String text) {
        if (TextUtils.isEmpty(text)) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) return true;
        }
        return false;
    }

    private static String stripEdgePunct(String s) {
        if (s == null) return "";
        return s.replaceAll("^[\\p{P}\\p{S}\\s]+|[\\p{P}\\p{S}\\s]+$", "").trim();
    }

    private static String cleanSingleLine(String s) {
        if (s == null) return "";
        String one = s.replaceAll("[\\r\\n]+", " ").replaceAll("\\s+", " ").trim();
        return one.length() > 180 ? one.substring(0, 180).trim() : one;
    }

    private static boolean isShortEnglishPhraseForPhonetics(String s) {
        if (TextUtils.isEmpty(s) || s.length() > 36) return false;
        if (!s.matches("[A-Za-z][A-Za-z\\s'\\-]{0,35}")) return false;
        return s.split("\\s+").length <= 2;
    }

    /**
     * Fetches dual UK / US IPA phonetics online (Youdao JSON direct in China -> Free Dictionary API fallback).
     */
    private static String fetchOnlinePhonetics(String englishWord) {
        String youdao = fetchYoudaoPhonetics(englishWord);
        if (!TextUtils.isEmpty(youdao)) return youdao;
        if (!englishWord.contains(" ")) {
            return fetchFreeDictPhonetics(englishWord);
        }
        return null;
    }

    private static String fetchYoudaoPhonetics(String word) {
        HttpURLConnection conn = null;
        try {
            String urlStr = "https://dict.youdao.com/jsonapi?q=" + URLEncoder.encode(word, "UTF-8");
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(2200);
            conn.setReadTimeout(3000);
            conn.setRequestProperty("User-Agent", UA);
            if (conn.getResponseCode() != 200) return null;
            JSONObject root = new JSONObject(readStream(conn));
            String uk = "";
            String us = "";
            String single = "";

            JSONObject ec = root.optJSONObject("ec");
            JSONArray ecWords = ec != null ? ec.optJSONArray("word") : null;
            if (ecWords != null && ecWords.length() > 0) {
                JSONObject w0 = ecWords.optJSONObject(0);
                if (w0 != null) {
                    uk = w0.optString("ukphone", "").trim();
                    us = w0.optString("usphone", "").trim();
                    single = w0.optString("phone", "").trim();
                }
            }
            if (uk.isEmpty() && us.isEmpty()) {
                JSONObject simple = root.optJSONObject("simple");
                JSONArray sWords = simple != null ? simple.optJSONArray("word") : null;
                if (sWords != null && sWords.length() > 0) {
                    JSONObject w0 = sWords.optJSONObject(0);
                    if (w0 != null) {
                        uk = w0.optString("ukphone", "").trim();
                        us = w0.optString("usphone", "").trim();
                        if (single.isEmpty()) single = w0.optString("phone", "").trim();
                    }
                }
            }
            uk = OfflineDictionary.DictEntry.normalizeIpa(uk);
            us = OfflineDictionary.DictEntry.normalizeIpa(us);
            single = OfflineDictionary.DictEntry.normalizeIpa(single);
            if (!uk.isEmpty() && !us.isEmpty()) {
                return "英 /" + uk + "/   美 /" + us + "/";
            }
            if (!uk.isEmpty()) return "英 /" + uk + "/";
            if (!us.isEmpty()) return "美 /" + us + "/";
            if (!single.isEmpty()) return "/" + single + "/";
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    private static String fetchFreeDictPhonetics(String word) {
        HttpURLConnection conn = null;
        try {
            String urlStr = "https://api.dictionaryapi.dev/api/v2/entries/en/" + URLEncoder.encode(word, "UTF-8");
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(2200);
            conn.setReadTimeout(3000);
            conn.setRequestProperty("User-Agent", UA);
            if (conn.getResponseCode() != 200) return null;
            JSONArray arr = new JSONArray(readStream(conn));
            if (arr.length() == 0) return null;
            JSONObject first = arr.optJSONObject(0);
            if (first == null) return null;
            String p = first.optString("phonetic", "").trim();
            if (p.isEmpty()) {
                JSONArray phonetics = first.optJSONArray("phonetics");
                if (phonetics != null) {
                    for (int i = 0; i < phonetics.length(); i++) {
                        JSONObject item = phonetics.optJSONObject(i);
                        if (item != null) {
                            String txt = item.optString("text", "").trim();
                            if (!txt.isEmpty()) {
                                p = txt;
                                break;
                            }
                        }
                    }
                }
            }
            if (!p.isEmpty()) {
                p = p.replaceAll("^/|/$", "");
                return "/" + OfflineDictionary.DictEntry.normalizeIpa(p) + "/";
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    private static boolean isMostlyChinese(String text) {
        int cn = 0;
        int alpha = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') {
                cn++;
            } else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                alpha++;
            }
        }
        return cn > 0 && cn * 2 >= alpha;
    }

    private static String resolveTargetLang(String text, String mode) {
        if (TARGET_ZH.equals(mode)) return TARGET_ZH;
        if (TARGET_ZH_TW.equals(mode)) return TARGET_ZH_TW;
        if (TARGET_EN.equals(mode)) return TARGET_EN;
        if (TARGET_JA.equals(mode)) return TARGET_JA;
        if (TARGET_KO.equals(mode)) return TARGET_KO;
        if (TARGET_FR.equals(mode)) return TARGET_FR;
        if (TARGET_DE.equals(mode)) return TARGET_DE;
        if (TARGET_RU.equals(mode)) return TARGET_RU;
        if (TARGET_ES.equals(mode)) return TARGET_ES;
        return isMostlyChinese(text) ? TARGET_EN : TARGET_ZH;
    }

    // ==================== Route 1: Microsoft Bing cn.bing.com LLM Translator ====================

    private static String tryBingChinaTranslate(String text, String target) {
        String bingTo;
        if (TARGET_EN.equals(target)) bingTo = "en";
        else if (TARGET_JA.equals(target)) bingTo = "ja";
        else if (TARGET_KO.equals(target)) bingTo = "ko";
        else if (TARGET_FR.equals(target)) bingTo = "fr";
        else if (TARGET_DE.equals(target)) bingTo = "de";
        else if (TARGET_RU.equals(target)) bingTo = "ru";
        else if (TARGET_ES.equals(target)) bingTo = "es";
        else if (TARGET_ZH_TW.equals(target)) bingTo = "zh-Hant";
        else bingTo = "zh-Hans";

        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                if (attempt == 1 || !hasFreshBingSession()) {
                    if (!refreshBingSession()) return null;
                }
                String ig, key, token, cookies;
                synchronized (BING_LOCK) {
                    ig = sBingIg;
                    key = sBingKey;
                    token = sBingToken;
                    cookies = sBingCookies;
                }
                String postUrl = "https://cn.bing.com/ttranslatev3?isVertical=1&&IG="
                        + URLEncoder.encode(ig, "UTF-8") + "&IID=translator.5028.1";
                String form = "fromLang=auto-detect"
                        + "&text=" + URLEncoder.encode(text, "UTF-8")
                        + "&to=" + URLEncoder.encode(bingTo, "UTF-8")
                        + "&token=" + URLEncoder.encode(token, "UTF-8")
                        + "&key=" + URLEncoder.encode(key, "UTF-8");

                HttpURLConnection conn = (HttpURLConnection) new URL(postUrl).openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(4500);
                conn.setReadTimeout(6500);
                conn.setDoOutput(true);
                conn.setRequestProperty("User-Agent", UA);
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                conn.setRequestProperty("Origin", "https://cn.bing.com");
                conn.setRequestProperty("Referer", "https://cn.bing.com/translator");
                if (!TextUtils.isEmpty(cookies)) {
                    conn.setRequestProperty("Cookie", cookies);
                }
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(form.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
                int code = conn.getResponseCode();
                if (code != 200) {
                    invalidateBingSession();
                    conn.disconnect();
                    continue;
                }
                String body = readStream(conn);
                conn.disconnect();
                if (TextUtils.isEmpty(body) || !body.trim().startsWith("[")) {
                    invalidateBingSession();
                    continue;
                }
                JSONArray arr = new JSONArray(body);
                if (arr.length() > 0) {
                    JSONObject first = arr.getJSONObject(0);
                    JSONArray translations = first.optJSONArray("translations");
                    if (translations != null && translations.length() > 0) {
                        String translated = translations.getJSONObject(0).optString("text", "").trim();
                        if (!translated.isEmpty()) {
                            return translated;
                        }
                    }
                }
                invalidateBingSession();
            } catch (Throwable ignored) {
                invalidateBingSession();
            }
        }
        return null;
    }

    private static boolean hasFreshBingSession() {
        synchronized (BING_LOCK) {
            return !TextUtils.isEmpty(sBingIg)
                    && !TextUtils.isEmpty(sBingKey)
                    && !TextUtils.isEmpty(sBingToken)
                    && (SystemClock.elapsedRealtime() - sBingTokenFetchedMs) < 8 * 60_000L;
        }
    }

    private static void invalidateBingSession() {
        synchronized (BING_LOCK) {
            sBingTokenFetchedMs = 0L;
        }
    }

    private static boolean refreshBingSession() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("https://cn.bing.com/translator").openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(6000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            if (conn.getResponseCode() != 200) return false;

            StringBuilder cookieBuf = new StringBuilder();
            List<String> setCookies = conn.getHeaderFields().get("Set-Cookie");
            if (setCookies != null) {
                for (String sc : setCookies) {
                    if (TextUtils.isEmpty(sc)) continue;
                    int semi = sc.indexOf(';');
                    String kv = semi > 0 ? sc.substring(0, semi).trim() : sc.trim();
                    if (!kv.isEmpty()) {
                        if (cookieBuf.length() > 0) cookieBuf.append("; ");
                        cookieBuf.append(kv);
                    }
                }
            }
            String html = readStream(conn);
            Matcher mIg = BING_IG_PATTERN.matcher(html);
            Matcher mParams = BING_PARAMS_PATTERN.matcher(html);
            if (!mIg.find() || !mParams.find()) {
                return false;
            }
            synchronized (BING_LOCK) {
                sBingIg = mIg.group(1);
                sBingKey = mParams.group(1);
                sBingToken = mParams.group(2);
                sBingCookies = cookieBuf.toString();
                sBingTokenFetchedMs = SystemClock.elapsedRealtime();
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ==================== Route 2: Google Translate GTX ====================

    private static String tryGoogleGtxTranslate(String text, String target) {
        HttpURLConnection conn = null;
        try {
            String tl;
            if (TARGET_EN.equals(target)) tl = "en";
            else if (TARGET_JA.equals(target)) tl = "ja";
            else if (TARGET_KO.equals(target)) tl = "ko";
            else if (TARGET_FR.equals(target)) tl = "fr";
            else if (TARGET_DE.equals(target)) tl = "de";
            else if (TARGET_RU.equals(target)) tl = "ru";
            else if (TARGET_ES.equals(target)) tl = "es";
            else if (TARGET_ZH_TW.equals(target)) tl = "zh-TW";
            else tl = "zh-CN";

            String urlStr = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl="
                    + URLEncoder.encode(tl, "UTF-8")
                    + "&dt=t&q=" + URLEncoder.encode(text, "UTF-8");
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("User-Agent", UA);
            if (conn.getResponseCode() != 200) return null;
            String body = readStream(conn);
            JSONArray root = new JSONArray(body);
            JSONArray sentences = root.optJSONArray(0);
            if (sentences == null) return null;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < sentences.length(); i++) {
                JSONArray seg = sentences.optJSONArray(i);
                if (seg != null) {
                    String piece = seg.optString(0, "");
                    if (!TextUtils.isEmpty(piece)) sb.append(piece);
                }
            }
            String out = sb.toString().trim();
            return out.isEmpty() ? null : out;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ==================== Route 3: MyMemory Public Free API ====================

    private static String tryMyMemoryTranslate(String text, boolean isMostlyChinese, String target) {
        if (text.length() > 480) return null; // MyMemory single-request cap ~500 bytes
        HttpURLConnection conn = null;
        try {
            String from = isMostlyChinese ? "zh-CN" : "en";
            String to;
            if (TARGET_EN.equals(target)) to = "en";
            else if (TARGET_JA.equals(target)) to = "ja";
            else if (TARGET_KO.equals(target)) to = "ko";
            else if (TARGET_FR.equals(target)) to = "fr";
            else if (TARGET_DE.equals(target)) to = "de";
            else if (TARGET_RU.equals(target)) to = "ru";
            else if (TARGET_ES.equals(target)) to = "es";
            else if (TARGET_ZH_TW.equals(target)) to = "zh-TW";
            else to = "zh-CN";
            if (from.equals(to)) from = TARGET_EN.equals(to) ? "zh-CN" : "en";

            String urlStr = "https://api.mymemory.translated.net/get?q="
                    + URLEncoder.encode(text, "UTF-8")
                    + "&langpair=" + URLEncoder.encode(from + "|" + to, "UTF-8");
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5500);
            conn.setRequestProperty("User-Agent", UA);
            if (conn.getResponseCode() != 200) return null;
            JSONObject obj = new JSONObject(readStream(conn));
            if (obj.optInt("responseStatus", 0) != 200) return null;
            JSONObject rd = obj.optJSONObject("responseData");
            if (rd == null) return null;
            String out = rd.optString("translatedText", "").trim();
            return out.isEmpty() ? null : out;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ==================== Route 4: Youdao Dict Suggest (Direct in China) ====================

    private static String tryYoudaoSuggest(String text) {
        HttpURLConnection conn = null;
        try {
            String urlStr = "https://dict.youdao.com/suggest?num=5&doctype=json&q="
                    + URLEncoder.encode(text, "UTF-8");
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(4500);
            conn.setRequestProperty("User-Agent", UA);
            if (conn.getResponseCode() != 200) return null;
            JSONObject obj = new JSONObject(readStream(conn));
            JSONObject data = obj.optJSONObject("data");
            JSONArray entries = data != null ? data.optJSONArray("entries") : null;
            if (entries == null || entries.length() == 0) return null;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(entries.length(), 4); i++) {
                JSONObject e = entries.getJSONObject(i);
                String entry = e.optString("entry", "");
                String explain = e.optString("explain", "");
                if (!entry.isEmpty() && !explain.isEmpty()) {
                    if (sb.length() > 0) sb.append("\n");
                    sb.append(entry).append("：").append(explain);
                }
            }
            return sb.length() > 0 ? sb.toString() : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readStream(HttpURLConnection conn) throws Exception {
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line);
            }
            return sb.toString();
        }
    }
}
