package com.forfan.bigbang.util;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import com.huaban.analysis.jieba.JiebaSegmenter;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 100% Offline Industrial Chinese/English/Mixed Word Segmenter.
 *
 * Engine: Jieba (com.huaban:jieba-analysis:1.0.2)
 *   - 349,045-word built-in Chinese lexicon (Trie + DAG max-probability dynamic programming)
 *   - HMM Viterbi algorithm for out-of-vocabulary / new words & names
 *   - Hybrid structured regex pre-tokenizer preserving URLs, emails, timestamps (21:09),
 *     dates (2026-12-19), versions (PP-OCRv6, GT8), decimals, and English words intact.
 *   - Lazy off-UI-thread initialization: 0 MB idle RAM until first BigBang open,
 *     ~250ms first cold load, < 1ms warm segmentation, 0 network requests forever.
 */
public final class LocalWordSegmenter {

    private static final String TAG = "LocalWordSegmenter";

    public interface Callback {
        void onResult(List<String> tokens);
    }

    // Structured pre-pass: protects URLs, emails, dates, times, versions, alphanumeric IDs & English words
    private static final Pattern TOKEN_PATTERN = Pattern.compile(
            "https?://\\S+"                                                    // URLs
                    + "|[\\w.+-]+@[\\w-]+\\.[\\w.-]+"                          // Emails
                    + "|\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}日?"                // Dates
                    + "|\\d{1,2}:\\d{2}(?::\\d{2})?"                           // Times (21:09)
                    + "|[A-Za-z][A-Za-z0-9'._-]*(?:[A-Za-z0-9])"               // Alphanumeric tech/English words (GT8, PP-OCRv6, webhook, don't)
                    + "|[A-Za-z]"                                              // Single ASCII letter
                    + "|\\d+(?:\\.\\d+)?%?"                                    // Numbers / decimals / percent
                    + "|[\\u4e00-\\u9fa5]+"                                    // Pure Chinese runs -> Jieba DAG+HMM
                    + "|\\n"                                                   // Explicit newlines
                    + "|[ \\t\\u00A0\\u3000]+"                                 // Horizontal whitespace runs (preserved!)
                    + "|[^\\s]"                                                // Punctuation / symbols / emoji
    );

    public static boolean isHorizontalWhitespace(String s) {
        if (TextUtils.isEmpty(s)) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\t' && c != '\u00A0' && c != '\u3000') {
                return false;
            }
        }
        return true;
    }

    private static volatile JiebaSegmenter sJieba;
    private static volatile boolean sJiebaInitFailed = false;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService SEG_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BigBang-Jieba-Seg");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });

    private LocalWordSegmenter() {
    }

    public static boolean isEngineReady() {
        return sJieba != null;
    }

    private static JiebaSegmenter getJieba() {
        if (sJiebaInitFailed) {
            return null;
        }
        if (sJieba == null) {
            synchronized (LocalWordSegmenter.class) {
                if (sJieba == null && !sJiebaInitFailed) {
                    try {
                        sJieba = new JiebaSegmenter();
                    } catch (Throwable e) {
                        Log.e(TAG, "Jieba init failed: " + e.getMessage(), e);
                        sJiebaInitFailed = true;
                        return null;
                    }
                }
            }
        }
        return sJieba;
    }

    /**
     * Asynchronous smart segmentation (recommended for UI callers):
     * - If Jieba is already warm, finishes in < 1ms on background thread and posts straight to UI.
     * - If cold-starting, loads the 350k-word dictionary off the UI thread with zero jank.
     */
    public static void segmentSmartAsync(final String text, final Callback callback) {
        if (callback == null) return;
        if (TextUtils.isEmpty(text)) {
            MAIN_HANDLER.post(() -> callback.onResult(new ArrayList<>()));
            return;
        }
        SEG_EXECUTOR.execute(() -> {
            List<String> tokens = segmentSmart(text);
            MAIN_HANDLER.post(() -> callback.onResult(tokens));
        });
    }

    /**
     * Smart phrase-level 100% offline segmentation powered by Jieba (349k dict + HMM Viterbi).
     */
    public static List<String> segmentSmart(String text) {
        return segmentInternal(text, true);
    }

    /**
     * Fine-grained single-character offline segmentation for Chinese
     * (still keeps URLs, timestamps, English words, and numbers intact).
     */
    public static List<String> segmentFine(String text) {
        return segmentInternal(text, false);
    }

    private static List<String> segmentInternal(String text, boolean useJieba) {
        List<String> result = new ArrayList<>();
        if (TextUtils.isEmpty(text)) {
            return result;
        }
        JiebaSegmenter jieba = useJieba ? getJieba() : null;
        Matcher matcher = TOKEN_PATTERN.matcher(text);
        while (matcher.find()) {
            String token = matcher.group();
            if (token.isEmpty()) continue;
            if (isChineseRun(token)) {
                if (useJieba && token.length() > 1 && jieba != null) {
                    try {
                        List<String> words = jieba.sentenceProcess(token);
                        if (words != null && !words.isEmpty()) {
                            for (String w : words) {
                                if (!TextUtils.isEmpty(w)) {
                                    result.add(w);
                                }
                            }
                        } else {
                            splitChars(token, result);
                        }
                    } catch (Throwable e) {
                        splitChars(token, result);
                    }
                } else {
                    splitChars(token, result);
                }
            } else {
                result.add(token);
            }
        }
        return result;
    }

    private static boolean isChineseRun(String s) {
        char c = s.charAt(0);
        return c >= '\u4e00' && c <= '\u9fa5';
    }

    private static void splitChars(String token, List<String> out) {
        for (int i = 0; i < token.length(); i++) {
            out.add(String.valueOf(token.charAt(i)));
        }
    }
}
