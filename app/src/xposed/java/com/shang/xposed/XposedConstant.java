package com.shang.xposed;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;

public class XposedConstant {

    public static final String SP_NAME = "sp_name";
    public static final String PACKAGE_NAME = "com.xjl.bigbangplus";
    public static final String SP_DISABLE_KEY = "sp_disable_key";
    public static final String MAINSPNAME = "1232";
    public static final String XPOSED_USE_CLICK = "12312";
    public static final String SP_DOBLUE_CLICK = "sp_doblue_click";
    public static final String SP_UNLOCK_COPY_AND_SECURE = "sp_unlock_copy_and_secure";

    // xp全局复制
    public static final String UNIVERSAL_COPY_BROADCAST_XP = "universal_copy_broadcast_xp";

    // LSPosed 直接推送文字到 万能分词 归档库
    public static final String LSPOSED_VAULT_TEXT_BROADCAST = "com.xjl.bigbangplus.LSPOSED_VAULT_TEXT";
    public static final String EXTRA_VAULT_TEXT = "vault_text";
    public static final String EXTRA_VAULT_PKG = "vault_pkg";
    public static final String EXTRA_VAULT_METHOD = "vault_method";

    /**
     * Safely obtains LSPosed world-readable SharedPreferences when LSPosed is active,
     * falling back to MODE_PRIVATE without crashing on unrooted Android 7-17 devices.
     */
    @SuppressLint("WorldReadableFiles")
    @SuppressWarnings("deprecation")
    public static SharedPreferences getSafePrefs(Context context) {
        try {
            return context.getSharedPreferences(SP_NAME, Context.MODE_WORLD_READABLE);
        } catch (SecurityException e) {
            return context.getSharedPreferences(SP_NAME, Context.MODE_PRIVATE);
        }
    }
}
