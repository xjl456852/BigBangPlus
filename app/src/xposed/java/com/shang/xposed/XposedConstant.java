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

    // LSPosed / Vector 直接推送文字到 万能分词 归档库
    public static final String LSPOSED_VAULT_TEXT_BROADCAST = "com.xjl.bigbangplus.LSPOSED_VAULT_TEXT";
    public static final String EXTRA_VAULT_TEXT = "vault_text";
    public static final String EXTRA_VAULT_PKG = "vault_pkg";
    public static final String EXTRA_VAULT_METHOD = "vault_method";

    // Vector / LSPosed 原生输入框双击秒弹历史列表（100% 穿透微信 CustomTextView / 分身 / 多开沙盒 / 空白输入框）
    public static final String VAULT_OPEN_QUICK_OVERLAY_BROADCAST = "com.xjl.bigbangplus.VAULT_OPEN_QUICK_OVERLAY";
    public static final String VAULT_DIRECT_PASTE_BROADCAST = "com.xjl.bigbangplus.VAULT_DIRECT_PASTE";
    public static final String VAULT_DIRECT_PASTE_ACK_BROADCAST = "com.xjl.bigbangplus.VAULT_DIRECT_PASTE_ACK";
    public static final String EXTRA_PASTE_TEXT = "paste_text";
    public static final String EXTRA_PASTE_TEXT_B64 = "paste_text_b64";
    public static final String EXTRA_PASTE_REQ_ID = "paste_req_id";
    public static final String EXTRA_PASTE_TARGET_PKG = "paste_target_pkg";
    public static final String EXTRA_PASTE_EXPIRE_AT = "paste_expire_at";
    public static final String EXTRA_PASTE_SUCCESS = "paste_success";
    public static final String EXTRA_PASTE_METHOD = "paste_method";
    public static final String EXTRA_VAULT_USER_ID = "vault_user_id";
    public static final String SIGNAL_A11Y_IPC_CLASS = "com.xjl.bigbangplus.IpcSignal";
    public static final String SIGNAL_DOUBLE_TAP_PREFIX = "__BB_DTAP__|";
    public static final String SIGNAL_PASTE_ACK_PREFIX = "__BB_PACK__|";
    public static final String SP_INPUT_DOUBLE_TAP_ENABLED = "sp_input_double_tap_enabled";
    public static final String SP_INPUT_DOUBLE_TAP_INTERVAL = "sp_input_double_tap_interval";

    // Vector / Xposed 进程内直绘强抓截屏（专治 FLAG_SECURE 禁止截图与黑屏）
    public static final String XPOSED_CAPTURE_SCREEN_BROADCAST = "com.xjl.bigbangplus.XPOSED_CAPTURE_SCREEN";
    public static final String XPOSED_CAPTURE_RESULT_BROADCAST = "com.xjl.bigbangplus.XPOSED_CAPTURE_RESULT";
    public static final String EXTRA_CAPTURE_REQ_ID = "capture_req_id";
    public static final String EXTRA_CAPTURE_OUTPUT_URI = "capture_output_uri";
    public static final String EXTRA_CAPTURE_TARGET_PKG = "capture_target_pkg";
    public static final String EXTRA_CAPTURE_SUCCESS = "capture_success";
    public static final String EXTRA_CAPTURE_JPEG_BYTES = "capture_jpeg_bytes";
    public static final String EXTRA_CAPTURE_METHOD = "capture_method";

    // Vector / Xposed 原始文字修改（直接修改目标软件原生 View 与 WebView DOM 文字内容）
    public static final String XPOSED_EDIT_TEXT_BROADCAST = "com.xjl.bigbangplus.XPOSED_EDIT_TEXT";
    public static final String XPOSED_EDIT_TEXT_ACK_BROADCAST = "com.xjl.bigbangplus.XPOSED_EDIT_TEXT_ACK";
    public static final String SIGNAL_EDIT_ACK_PREFIX = "__BB_EACK__|";
    public static final String EXTRA_EDIT_REQ_ID = "edit_req_id";
    public static final String EXTRA_EDIT_TARGET_PKG = "edit_target_pkg";
    public static final String EXTRA_EDIT_ACTION = "edit_action"; // "modify" | "delete" | "restore" | "restore_all"
    public static final String EXTRA_EDIT_ORIG_TEXT = "edit_orig_text";
    public static final String EXTRA_EDIT_ORIG_TEXT_B64 = "edit_orig_text_b64";
    public static final String EXTRA_EDIT_NEW_TEXT = "edit_new_text";
    public static final String EXTRA_EDIT_NEW_TEXT_B64 = "edit_new_text_b64";
    public static final String EXTRA_EDIT_HIDE_VIEW = "edit_hide_view";
    public static final String EXTRA_EDIT_LEFT = "edit_left";
    public static final String EXTRA_EDIT_TOP = "edit_top";
    public static final String EXTRA_EDIT_RIGHT = "edit_right";
    public static final String EXTRA_EDIT_BOTTOM = "edit_bottom";
    public static final String EXTRA_EDIT_SUCCESS = "edit_success";
    public static final String EXTRA_EDIT_METHOD = "edit_method";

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
