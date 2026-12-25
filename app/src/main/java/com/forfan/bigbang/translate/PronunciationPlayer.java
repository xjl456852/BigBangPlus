package com.forfan.bigbang.translate;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.text.TextUtils;

import com.forfan.bigbang.util.ToastUtil;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hybrid Online Human MP3 + 100% Offline Android TextToSpeech Pronunciation Engine.
 *
 * - English UK (`type=1`) & US (`type=2`): fetches studio human pronunciation MP3 via Youdao DictVoice
 *   (fast & direct in Mainland China, cached in cacheDir/tts_cache/ so repeat plays are 0ms & work offline!),
 *   falling back seamlessly to Android built-in offline TextToSpeech (Locale.UK / Locale.US) when offline!
 * - Chinese: instant offline Android TextToSpeech (Locale.SIMPLIFIED_CHINESE) with online fallback.
 */
public final class PronunciationPlayer {

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BigBang-Pronunciation");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });

    private static final AtomicInteger sPlaySeq = new AtomicInteger(0);
    private static MediaPlayer sMediaPlayer;
    private static TextToSpeech sTts;
    private static volatile boolean sTtsReady = false;
    private static volatile String sPendingTtsText = null;
    private static volatile Locale sPendingTtsLocale = null;

    private PronunciationPlayer() {
    }

    public static void speakEnglishUk(Context context, String text) {
        speakOnlineWithTtsFallback(context, text, 1, Locale.UK, "英式发音");
    }

    public static void speakEnglishUs(Context context, String text) {
        speakOnlineWithTtsFallback(context, text, 2, Locale.US, "美式发音");
    }

    public static void speakChinese(Context context, String text) {
        if (context == null || TextUtils.isEmpty(text)) return;
        String clean = sanitizeText(text, 220);
        if (clean.isEmpty()) return;
        sPlaySeq.incrementAndGet();
        stopMediaOnly();
        speakOfflineTts(context.getApplicationContext(), clean, Locale.SIMPLIFIED_CHINESE, true);
    }

    public static void stop() {
        sPlaySeq.incrementAndGet();
        sPendingTtsText = null;
        sPendingTtsLocale = null;
        stopMediaOnly();
        if (sTts != null) {
            try {
                sTts.stop();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void stopMediaOnly() {
        MAIN.post(() -> {
            if (sMediaPlayer != null) {
                try {
                    if (sMediaPlayer.isPlaying()) sMediaPlayer.stop();
                } catch (Throwable ignored) {
                }
                try {
                    sMediaPlayer.release();
                } catch (Throwable ignored) {
                }
                sMediaPlayer = null;
            }
        });
    }

    private static void speakOnlineWithTtsFallback(Context context, String rawText,
                                                   final int youdaoType, final Locale fallbackLocale,
                                                   final String label) {
        if (context == null || TextUtils.isEmpty(rawText)) return;
        final String clean = sanitizeText(rawText, 180);
        if (clean.isEmpty()) return;

        final Context appCtx = context.getApplicationContext();
        final int seq = sPlaySeq.incrementAndGet();
        stopMediaOnly();

        EXECUTOR.execute(() -> {
            if (seq != sPlaySeq.get()) return;
            File mp3 = fetchOrGetCachedMp3(appCtx, clean, youdaoType);
            if (seq != sPlaySeq.get()) return;
            if (mp3 != null && mp3.exists() && mp3.length() > 512) {
                playMp3File(appCtx, mp3, seq, clean, fallbackLocale);
            } else {
                // Seamless offline TTS fallback (works in airplane mode!)
                speakOfflineTts(appCtx, clean, fallbackLocale, true);
            }
        });
    }

    private static File fetchOrGetCachedMp3(Context appCtx, String text, int youdaoType) {
        try {
            File dir = new File(appCtx.getCacheDir(), "tts_cache");
            if (!dir.exists()) dir.mkdirs();
            String key = md5(youdaoType + "|" + text.toLowerCase(Locale.US));
            File cached = new File(dir, key + ".mp3");
            if (cached.exists() && cached.length() > 512) {
                return cached;
            }
            // Trim cache if > 80 files so storage stays tiny
            File[] existing = dir.listFiles();
            if (existing != null && existing.length > 80) {
                for (int i = 0; i < 20 && i < existing.length; i++) {
                    existing[i].delete();
                }
            }

            String urlStr = "https://dict.youdao.com/dictvoice?audio="
                    + URLEncoder.encode(text, "UTF-8") + "&type=" + youdaoType;
            HttpURLConnection conn = null;
            File tmp = new File(dir, key + ".tmp");
            try {
                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(4500);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", UA);
                if (conn.getResponseCode() != 200) {
                    return null;
                }
                String ctype = conn.getContentType();
                if (ctype != null && ctype.toLowerCase(Locale.US).contains("text/html")) {
                    return null;
                }
                try (InputStream is = conn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[8192];
                    int n;
                    long total = 0;
                    while ((n = is.read(buf)) != -1) {
                        fos.write(buf, 0, n);
                        total += n;
                        if (total > 2 * 1024 * 1024) break;
                    }
                    fos.flush();
                }
                if (tmp.exists() && tmp.length() > 512) {
                    if (cached.exists()) cached.delete();
                    if (tmp.renameTo(cached)) {
                        return cached;
                    }
                    return tmp;
                }
            } finally {
                if (conn != null) conn.disconnect();
                if (tmp.exists() && !tmp.equals(cached)) tmp.delete();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void playMp3File(Context appCtx, File mp3, int seq, String fallbackText, Locale fallbackLocale) {
        MAIN.post(() -> {
            if (seq != sPlaySeq.get()) return;
            try {
                if (sMediaPlayer != null) {
                    try {
                        sMediaPlayer.release();
                    } catch (Throwable ignored) {
                    }
                    sMediaPlayer = null;
                }
                MediaPlayer mp = new MediaPlayer();
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build());
                mp.setDataSource(mp3.getAbsolutePath());
                mp.setOnCompletionListener(player -> {
                    try {
                        player.release();
                    } catch (Throwable ignored) {
                    }
                    if (sMediaPlayer == player) sMediaPlayer = null;
                });
                mp.setOnErrorListener((player, what, extra) -> {
                    try {
                        player.release();
                    } catch (Throwable ignored) {
                    }
                    if (sMediaPlayer == player) sMediaPlayer = null;
                    mp3.delete();
                    speakOfflineTts(appCtx, fallbackText, fallbackLocale, false);
                    return true;
                });
                mp.prepare();
                sMediaPlayer = mp;
                mp.start();
            } catch (Throwable ignored) {
                mp3.delete();
                speakOfflineTts(appCtx, fallbackText, fallbackLocale, false);
            }
        });
    }

    private static void speakOfflineTts(Context appCtx, String text, Locale locale, boolean showFailureToast) {
        MAIN.post(() -> {
            if (sTts != null && sTtsReady) {
                doSpeakTts(text, locale, showFailureToast);
                return;
            }
            sPendingTtsText = text;
            sPendingTtsLocale = locale;
            if (sTts == null) {
                try {
                    sTts = new TextToSpeech(appCtx, status -> {
                        sTtsReady = (status == TextToSpeech.SUCCESS);
                        if (sTtsReady && !TextUtils.isEmpty(sPendingTtsText)) {
                            String pending = sPendingTtsText;
                            Locale loc = sPendingTtsLocale != null ? sPendingTtsLocale : Locale.US;
                            sPendingTtsText = null;
                            sPendingTtsLocale = null;
                            doSpeakTts(pending, loc, showFailureToast);
                        } else if (!sTtsReady && showFailureToast) {
                            ToastUtil.show("系统离线语音引擎未安装，联网时可播放真人发音");
                        }
                    });
                } catch (Throwable ignored) {
                    if (showFailureToast) {
                        ToastUtil.show("当前设备不支持离线朗读");
                    }
                }
            }
        });
    }

    private static void doSpeakTts(String text, Locale locale, boolean showFailureToast) {
        if (sTts == null || !sTtsReady || TextUtils.isEmpty(text)) return;
        try {
            int res = sTts.setLanguage(locale);
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                if (Locale.UK.equals(locale)) {
                    res = sTts.setLanguage(Locale.US);
                } else if (Locale.US.equals(locale)) {
                    res = sTts.setLanguage(Locale.ENGLISH);
                }
            }
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                if (showFailureToast) {
                    ToastUtil.show("系统未安装该语种离线语音包");
                }
                return;
            }
            sTts.setSpeechRate(0.95f);
            sTts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "bbp_" + System.currentTimeMillis());
        } catch (Throwable ignored) {
        }
    }

    private static String sanitizeText(String raw, int maxLen) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("[\\r\\n]+", " ").replaceAll("\\s+", " ").trim();
        if (cleaned.length() > maxLen) {
            cleaned = cleaned.substring(0, maxLen).trim();
        }
        return cleaned;
    }

    private static String md5(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] bytes = md.digest(input.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) {
                sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return String.valueOf(Math.abs(input.hashCode()));
        }
    }
}
