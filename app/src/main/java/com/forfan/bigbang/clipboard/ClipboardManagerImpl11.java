package com.forfan.bigbang.clipboard;

import android.annotation.TargetApi;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;

@TargetApi(Build.VERSION_CODES.HONEYCOMB)
public final class ClipboardManagerImpl11 extends ClipboardManagerCompat {

    ClipboardManager.OnPrimaryClipChangedListener mOnPrimaryClipChangedListener = new ClipboardManager.OnPrimaryClipChangedListener() {
        @Override
        public void onPrimaryClipChanged() {
            try {
                notifyPrimaryClipChanged();
            } catch (Throwable ignored) {
            }
        }
    };
    private final ClipboardManager mClipboardManager;

    public ClipboardManagerImpl11(Context context) {
        mClipboardManager = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
    }

    @Override
    public void addPrimaryClipChangedListener(OnPrimaryClipChangedListener listener) {
        super.addPrimaryClipChangedListener(listener);
        synchronized (mPrimaryClipChangedListeners) {
            if (mPrimaryClipChangedListeners.size() == 1 && mClipboardManager != null) {
                try {
                    mClipboardManager.removePrimaryClipChangedListener(mOnPrimaryClipChangedListener);
                    mClipboardManager.addPrimaryClipChangedListener(mOnPrimaryClipChangedListener);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @Override
    public void removePrimaryClipChangedListener(OnPrimaryClipChangedListener listener) {
        super.removePrimaryClipChangedListener(listener);
        synchronized (mPrimaryClipChangedListeners) {
            if (mPrimaryClipChangedListeners.size() == 0 && mClipboardManager != null) {
                try {
                    mClipboardManager.removePrimaryClipChangedListener(mOnPrimaryClipChangedListener);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @Override
    public CharSequence getText() {
        // Null-safe & Android 10-17 background-safe: prevents fatal NPE when getPrimaryClip()
        // returns null after losing focus or when an anti-copy app clears/replaces the clipboard!
        if (mClipboardManager == null) {
            return "";
        }
        try {
            if (!mClipboardManager.hasPrimaryClip()) {
                return "";
            }
            ClipData clip = mClipboardManager.getPrimaryClip();
            if (clip == null || clip.getItemCount() <= 0) {
                return "";
            }
            ClipData.Item item = clip.getItemAt(0);
            if (item == null) {
                return "";
            }
            CharSequence txt = item.getText();
            return txt != null ? txt : "";
        } catch (Throwable ignored) {
            return "";
        }
    }
}
