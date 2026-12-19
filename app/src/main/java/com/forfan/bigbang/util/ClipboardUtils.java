package com.forfan.bigbang.util;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;

/**
 * Crash-proof Android Clipboard utility (Android 10-17 safe).
 */
public class ClipboardUtils {

    private static ClipboardManager mClipboardManager;
    private static ClipboardManager mNewCliboardManager;

    private static boolean isNew() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.HONEYCOMB;
    }

    private static void instance(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (isNew()) {
            if (mNewCliboardManager == null) {
                mNewCliboardManager = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
            }
        } else {
            if (mClipboardManager == null) {
                mClipboardManager = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
            }
        }
    }

    public static void setText(Context context, CharSequence text) {
        if (context == null || text == null) return;
        try {
            if (isNew()) {
                instance(context);
                if (mNewCliboardManager != null) {
                    ClipData clip = ClipData.newPlainText("WanNengFenCi", text);
                    mNewCliboardManager.setPrimaryClip(clip);
                }
            } else {
                instance(context);
                if (mClipboardManager != null) {
                    mClipboardManager.setText(text);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static CharSequence getText(Context context) {
        StringBuilder sb = new StringBuilder();
        if (context == null) return "";
        try {
            if (isNew()) {
                instance(context);
                if (mNewCliboardManager == null || !mNewCliboardManager.hasPrimaryClip()) {
                    return "";
                }
                ClipData clipData = mNewCliboardManager.getPrimaryClip();
                if (clipData == null) {
                    return "";
                }
                int count = clipData.getItemCount();
                for (int i = 0; i < count; ++i) {
                    ClipData.Item item = clipData.getItemAt(i);
                    if (item != null) {
                        CharSequence str = item.coerceToText(context);
                        if (str != null) {
                            sb.append(str);
                        }
                    }
                }
            } else {
                instance(context);
                if (mClipboardManager != null && mClipboardManager.getText() != null) {
                    sb.append(mClipboardManager.getText());
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }
}
