package io.github.hzkitty.ch_ppocr_rec;

import android.util.Log;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import io.github.hzkitty.RapidOCR;
import io.github.hzkitty.entity.WordBoxInfo;

/**
 * Drop-in Unicode-safe replacement for RapidOCR's CTCLabelDecode.
 * Placed in package io.github.hzkitty.ch_ppocr_rec to access package-private DecodeResult directly.
 *
 * Root cause fixed:
 *   rapidocr4j-android 1.0.0's CTCLabelDecode.decode() converts each dictionary token via:
 *       charList.add(character.get(idx).charAt(0));
 *   For every supplementary Unicode character (U+10000..U+10FFFF — including ALL 1,308 emojis
 *   inside PP-OCRv6_medium's ppocrv6_keys.txt like 🎉, 🎇, 🔥, 🌈, 🚀, 💰, 😊, 😂, 👍!),
 *   UTF-16 stores them as 2 chars (high + low surrogate pair). Calling .charAt(0) chops every
 *   single emoji in half into a broken lone high surrogate ('\uD83C' / '\uD83D'), which Android
 *   renders as the replacement diamond '' (U+FFFD)!
 */
public final class UnicodeSafeCTCLabelDecode extends CTCLabelDecode {

    private static final String TAG = "UnicodeSafeCTC";
    private final List<String> mCharacters;

    private UnicodeSafeCTCLabelDecode(List<String> fullCharacterList) {
        super(Collections.singletonList("a"), null);
        this.mCharacters = fullCharacterList;
    }

    @SuppressWarnings("unchecked")
    public static boolean install(RapidOCR paddle) {
        if (paddle == null) return false;
        try {
            Field recField = RapidOCR.class.getDeclaredField("textRec");
            recField.setAccessible(true);
            TextRecognizer textRec = (TextRecognizer) recField.get(paddle);
            if (textRec == null) return false;

            Field opField = TextRecognizer.class.getDeclaredField("postprocessOp");
            opField.setAccessible(true);
            CTCLabelDecode origOp = (CTCLabelDecode) opField.get(textRec);
            if (origOp == null || origOp instanceof UnicodeSafeCTCLabelDecode) {
                return origOp != null;
            }

            Field charField = CTCLabelDecode.class.getDeclaredField("character");
            charField.setAccessible(true);
            List<String> origChars = (List<String>) charField.get(origOp);
            if (origChars == null || origChars.isEmpty()) return false;

            UnicodeSafeCTCLabelDecode fixedOp = new UnicodeSafeCTCLabelDecode(new ArrayList<>(origChars));
            opField.set(textRec, fixedOp);
            Log.i(TAG, "Installed UnicodeSafeCTCLabelDecode successfully (vocab=" + origChars.size() + ")");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Failed to install UnicodeSafeCTCLabelDecode: " + t.getMessage());
            return false;
        }
    }

    @Override
    public List<DecodeResult> call(float[][][] preds, boolean returnWordBox,
                                   List<Float> whRatioList, float maxWhRatio) {
        int batch = preds.length;
        int timeSteps = preds[0].length;
        int numClasses = preds[0][0].length;

        int[][] predsIdx = new int[batch][timeSteps];
        float[][] predsProb = new float[batch][timeSteps];

        for (int b = 0; b < batch; b++) {
            for (int t = 0; t < timeSteps; t++) {
                float maxVal = Float.NEGATIVE_INFINITY;
                int maxIdx = 0;
                float[] row = preds[b][t];
                for (int c = 0; c < numClasses; c++) {
                    if (row[c] > maxVal) {
                        maxVal = row[c];
                        maxIdx = c;
                    }
                }
                predsIdx[b][t] = maxIdx;
                predsProb[b][t] = maxVal;
            }
        }

        List<DecodeResult> results = decodeFullUnicode(predsIdx, predsProb, returnWordBox);
        if (returnWordBox && whRatioList != null && maxWhRatio > 0f) {
            for (int i = 0; i < results.size() && i < whRatioList.size(); i++) {
                WordBoxInfo wbi = results.get(i).getWordBoxInfo();
                if (wbi != null && wbi.getTextIndexLen() != null) {
                    wbi.setTextIndexLen(wbi.getTextIndexLen() * (whRatioList.get(i) / (double) maxWhRatio));
                }
            }
        }
        return results;
    }

    private List<DecodeResult> decodeFullUnicode(int[][] textIndex, float[][] textProb, boolean returnWordBox) {
        List<DecodeResult> resultList = new ArrayList<>(textIndex.length);
        int vocabSize = mCharacters.size();

        for (int b = 0; b < textIndex.length; b++) {
            int[] idxSeq = textIndex[b];
            float[] probSeq = textProb[b];
            int len = idxSeq.length;
            boolean[] selection = new boolean[len];
            Arrays.fill(selection, true);

            for (int t = 1; t < len; t++) {
                if (idxSeq[t] == idxSeq[t - 1]) {
                    selection[t] = false;
                }
            }
            for (int t = 0; t < len; t++) {
                if (idxSeq[t] == 0) {
                    selection[t] = false;
                }
            }

            List<String> tokenStrings = new ArrayList<>();
            List<Float> confList = new ArrayList<>();
            StringBuilder sb = new StringBuilder();
            for (int t = 0; t < len; t++) {
                if (!selection[t]) continue;
                int tokenId = idxSeq[t];
                String tokenStr = (tokenId >= 0 && tokenId < vocabSize) ? mCharacters.get(tokenId) : " ";
                if (tokenStr == null || tokenStr.isEmpty()) tokenStr = " ";
                tokenStrings.add(tokenStr);
                sb.append(tokenStr);
                confList.add(probSeq[t]);
            }
            if (confList.isEmpty()) {
                confList.add(0f);
            }
            float probSum = 0f;
            for (Float f : confList) probSum += f;
            float avgConf = probSum / confList.size();
            String text = sb.toString();

            if (!returnWordBox) {
                resultList.add(new DecodeResult(text, avgConf));
            } else {
                WordBoxInfo wbi = buildWordBoxInfo(tokenStrings, selection, len, confList);
                resultList.add(new DecodeResult(text, avgConf, wbi));
            }
        }
        return resultList;
    }

    private WordBoxInfo buildWordBoxInfo(List<String> tokens, boolean[] selection, int totalSteps, List<Float> confList) {
        List<Integer> validCols = new ArrayList<>();
        for (int t = 0; t < selection.length; t++) {
            if (selection[t]) validCols.add(t);
        }
        List<List<String>> wordList = new ArrayList<>();
        List<List<Integer>> wordColList = new ArrayList<>();
        List<String> stateList = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            String tok = tokens.get(i);
            int cp = tok.codePointAt(0);
            String state = (cp >= 0x4E00 && cp <= 0x9FA5) ? "cn" : "en&num";
            wordList.add(Collections.singletonList(tok));
            wordColList.add(Collections.singletonList(i < validCols.size() ? validCols.get(i) : 0));
            stateList.add(state);
        }
        return new WordBoxInfo((double) totalSteps, wordList, wordColList, stateList, confList);
    }
}
