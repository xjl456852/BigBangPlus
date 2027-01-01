package com.shang.xposed;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.text.TextUtils;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import static com.shang.xposed.XposedConstant.EXTRA_VAULT_METHOD;
import static com.shang.xposed.XposedConstant.EXTRA_VAULT_PKG;
import static com.shang.xposed.XposedConstant.EXTRA_VAULT_TEXT;
import static com.shang.xposed.XposedConstant.EXTRA_VAULT_USER_ID;
import static com.shang.xposed.XposedConstant.LSPOSED_VAULT_TEXT_BROADCAST;
import static com.shang.xposed.XposedConstant.PACKAGE_NAME;
import static com.shang.xposed.XposedConstant.SIGNAL_A11Y_IPC_CLASS;
import static com.shang.xposed.XposedConstant.SIGNAL_DOUBLE_TAP_PREFIX;
import static com.shang.xposed.XposedConstant.SP_DOBLUE_CLICK;
import static com.shang.xposed.XposedConstant.SP_INPUT_DOUBLE_TAP_ENABLED;
import static com.shang.xposed.XposedConstant.SP_INPUT_DOUBLE_TAP_INTERVAL;
import static com.shang.xposed.XposedConstant.SP_NAME;
import static com.shang.xposed.XposedConstant.SP_UNLOCK_COPY_AND_SECURE;
import static com.shang.xposed.XposedConstant.VAULT_OPEN_QUICK_OVERLAY_BROADCAST;
import static de.robv.android.xposed.XposedHelpers.findAndHookMethod;

/**
 * Modernized LSPosed / Xposed entry point for Android 14 - Android 17 (SukiSU + LSPosed).
 * Supports:
 * 1. Direct in-process View tree Universal Copy (including WebView & non-selectable TextViews)
 * 2. Anti-Block Bypass: strips FLAG_SECURE, prevents apps from wiping clipboard on background,
 *    and mirrors copied text directly into BigBang's local Vault.
 * 3. Classic click / double-click / long-click BigBang text extraction.
 */
public class XposedBigBang implements IXposedHookLoadPackage {

    private static final String TAG = "XposedBigBang";
    public static final int NON_SELECTION = 3;
    // Guard against duplicate handleLoadPackage invocations inside multi-APK / Tinker apps (like WeChat!)
    private static final Set<String> sHookedPackages = Collections.synchronizedSet(new HashSet<>());

    private final TouchEventHandler mTouchHandler = new TouchEventHandler();
    private final XposedUniversalCopyHandler mUniversalCopyHandler = new XposedUniversalCopyHandler();
    private final List<Filter> mFilters = new ArrayList<>();
    private XSharedPreferences appXSP;
    private String mLastMirroredClip = "";
    private volatile boolean mAppInForeground = true;
    private volatile long mLastLegitCopyMs = 0L;

    // Native window-level input-box rapid double-tap detector (100% immune to WeChat cedit, dkplugin clones, user-999 dual apps & dialogs!)
    private float mInputDownX = 0f;
    private float mInputDownY = 0f;
    private long mInputDownTime = 0L;
    private long mLastTouchDownTime = -1L;
    private long mLastHandledUpEventTime = -1L;
    private long mLastHandledUpDownTime = -1L;
    private long mLastInputTapUpTime = 0L;
    private float mLastTap1RawX = 0f;
    private int mLastInputTapViewHash = 0;
    private long mLastDoubleTapPrefReloadMs = 0L;
    private boolean mCachedDoubleTapEnabled = true;
    private int mCachedDoubleTapIntervalMs = 450;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam loadPackageParam) throws Throwable {
        if (loadPackageParam == null || TextUtils.isEmpty(loadPackageParam.packageName)) {
            return;
        }
        final String pkg = loadPackageParam.packageName;
        setXpoedEnable(loadPackageParam);

        if ("android".equals(pkg)) {
            hookSystemClipboardAccess(loadPackageParam);
            hookSystemDisableFlagSecure(loadPackageParam);
            return;
        }
        if (PACKAGE_NAME.equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "org.lsposed.manager".equals(pkg)
                || "de.robv.android.xposed.installer".equals(pkg)) {
            return;
        }
        if (!sHookedPackages.add(pkg)) {
            return;
        }

        try {
            appXSP = new XSharedPreferences(PACKAGE_NAME, SP_NAME);
            appXSP.reload();
        } catch (Throwable e) {
            Log.w(TAG, "XSharedPreferences load fallback: " + e.getMessage());
        }

        int type = appXSP != null ? appXSP.getInt(pkg, NON_SELECTION) : NON_SELECTION;
        boolean unlockCopyAndSecure = appXSP == null || appXSP.getBoolean(SP_UNLOCK_COPY_AND_SECURE, true);

        mFilters.clear();
        mFilters.add(new Filter.TextViewValidFilter());
        if ("com.tencent.mm".equals(pkg) || pkg.startsWith("dkplugin.")) {
            mFilters.add(new Filter.WeChatValidFilter(loadPackageParam.classLoader));
        }

        mUniversalCopyHandler.setHostPackageName(pkg);
        mUniversalCopyHandler.setFilters(mFilters);

        // Hook Activity lifecycle for direct in-process Universal Copy & Live Text Edit
        try {
            findAndHookMethod(Activity.class, "onCreate", android.os.Bundle.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mUniversalCopyHandler.onStart((Activity) param.thisObject);
                }
            });
            findAndHookMethod(Activity.class, "onStart", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mUniversalCopyHandler.onStart((Activity) param.thisObject);
                }
            });
            findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mAppInForeground = true;
                    mUniversalCopyHandler.onResume((Activity) param.thisObject);
                }
            });
            findAndHookMethod(Activity.class, "onPause", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    mAppInForeground = false;
                }
            });
            findAndHookMethod(Activity.class, "onStop", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    mAppInForeground = false;
                    mUniversalCopyHandler.onStop((Activity) param.thisObject);
                }
            });
        } catch (Throwable e) {
            Log.w(TAG, "Activity lifecycle hook failed: " + e.getMessage());
        }

        // Anti-Block Hooks for apps checked in Vector / LSPosed Manager scope
        if (unlockCopyAndSecure) {
            hookAntiBlockProtection(pkg);
        }

        // Native in-process input-box double-tap hook (penetrates WeChat CustomTextView, empty EditTexts, WeWork, etc.)
        hookInputBoxDoubleTap(pkg);

        // Classic touch-trigger BigBang hooks when configured per-app
        if (type != NON_SELECTION) {
            try {
                findAndHookMethod(View.class, "dispatchTouchEvent", MotionEvent.class, new ViewTouchEvent(pkg, type));
                findAndHookMethod(View.class, "setOnClickListener", View.OnClickListener.class, new ViewOnClickListenerHooker(pkg, type));
                findAndHookMethod(View.class, "setOnLongClickListener", View.OnLongClickListener.class, new ViewOnLongClickListenerHooker(pkg, type));
            } catch (Throwable e) {
                Log.w(TAG, "Touch hooks failed: " + e.getMessage());
            }
        }
    }

    private void hookAntiBlockProtection(final String pkg) {
        // 1. Strip FLAG_SECURE across Window, SurfaceView & WindowManagerGlobal so screenshot & offline OCR always work
        try {
            findAndHookMethod(Window.class, "setFlags", int.class, int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    int flags = (int) param.args[0];
                    int mask = (int) param.args[1];
                    if ((flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                        param.args[0] = flags & ~WindowManager.LayoutParams.FLAG_SECURE;
                        param.args[1] = mask & ~WindowManager.LayoutParams.FLAG_SECURE;
                    }
                }
            });
            findAndHookMethod(Window.class, "addFlags", int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    int flags = (int) param.args[0];
                    if ((flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                        param.args[0] = flags & ~WindowManager.LayoutParams.FLAG_SECURE;
                    }
                }
            });
            findAndHookMethod(android.view.SurfaceView.class, "setSecure", boolean.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(param.args[0])) {
                        param.args[0] = false;
                    }
                }
            });
        } catch (Throwable ignored) {
        }

        // 1a. Strip FLAG_SECURE inside WindowManagerGlobal.addView / updateViewLayout (catches Dialogs & custom floating windows!)
        try {
            Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
            XC_MethodHook stripWmSecure = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null) return;
                    for (Object arg : param.args) {
                        if (arg instanceof WindowManager.LayoutParams) {
                            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) arg;
                            if ((lp.flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                                lp.flags &= ~WindowManager.LayoutParams.FLAG_SECURE;
                            }
                        }
                    }
                }
            };
            XposedBridge.hookAllMethods(wmgCls, "addView", stripWmSecure);
            XposedBridge.hookAllMethods(wmgCls, "updateViewLayout", stripWmSecure);
        } catch (Throwable ignored) {
        }

        // 1b. Neutralize Android 12-17 Window.setHideOverlayWindows(true) (Alipay, Banking, Payment apps!)
        try {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                findAndHookMethod(Window.class, "setHideOverlayWindows", boolean.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (Boolean.TRUE.equals(param.args[0])) {
                            param.args[0] = false;
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }

        // 1c. Neutralize Android 14-17 screenshot & screen-recording detection callbacks so apps cannot hide content or warn
        try {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                XposedBridge.hookAllMethods(Activity.class, "registerScreenCaptureCallback", new XC_MethodReplacement() {
                    @Override
                    protected Object replaceHookedMethod(MethodHookParam param) {
                        return null;
                    }
                });
            }
        } catch (Throwable ignored) {
        }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 35) {
                Class<?> wmImpl = Class.forName("android.view.WindowManagerImpl");
                XposedBridge.hookAllMethods(wmImpl, "addScreenRecordingCallback", new XC_MethodReplacement() {
                    @Override
                    protected Object replaceHookedMethod(MethodHookParam param) {
                        return 0; // SCREEN_RECORDING_STATE_NOT_VISIBLE
                    }
                });
            }
        } catch (Throwable ignored) {
        }

        // 2. Smart Clipboard Mirror + Anti-Decoy Protection:
        //    - Mainstream multi-process apps (WeChat/QQ/Alipay/Browsers/Notes): NEVER block setPrimaryClip or clearPrimaryClip!
        //      (WeChat Official Account WebViews run in :tools/:toolsmp and proxy clipboard writes while main process mAppInForeground=false!)
        //    - HTML / Uri / Image clips: ALWAYS pass through untouched!
        //    - Real anti-copy apps: ONLY block background decoy overwrites when OS confirms process is genuinely backgrounded!
        //    - Passively mirror every copied text (plain or HTML-stripped) straight into WanNengFenCi History in afterHookedMethod!
        final boolean isMainstreamApp = isMainstreamNormalApp(pkg);
        try {
            findAndHookMethod(ClipboardManager.class, "setPrimaryClip", ClipData.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (isMainstreamApp) {
                        return; // NEVER block WeChat / QQ / Alipay / Browsers / Notes!
                    }
                    ClipData clip = (ClipData) param.args[0];
                    if (clip == null || clip.getItemCount() == 0) {
                        if (isProcessTrulyBackground()) {
                            param.setResult(null);
                        }
                        return;
                    }
                    ClipData.Item item = clip.getItemAt(0);
                    if (item == null || item.getUri() != null || item.getIntent() != null) {
                        return; // NEVER block image/file/URI/Intent clips!
                    }
                    CharSequence rawText = item.getText();
                    String htmlText = item.getHtmlText();
                    boolean isEmptyText = (rawText == null || rawText.toString().trim().isEmpty())
                            && (htmlText == null || htmlText.trim().isEmpty());
                    if (isEmptyText) {
                        // Block anti-copy app wiping clipboard with empty string
                        param.setResult(null);
                        return;
                    }
                    // Block anti-copy app replacing clipboard with fake decoy text during onPause/onStop or background,
                    // even when user copied via Global Copy / BigBang (mLastMirroredClip empty)!
                    // (Mainstream multi-process apps like WeChat/QQ/Alipay/Browsers/Notes already returned above.)
                    if (!mAppInForeground || isProcessTrulyBackground()) {
                        param.setResult(null);
                        return;
                    }
                    String copied = extractPlainTextFromClipItem(item);
                    long now = System.currentTimeMillis();
                    // Defeat instantaneous programmatic decoy overwrite (< 180ms after real copy) ONLY in non-mainstream anti-copy apps
                    if (!TextUtils.isEmpty(copied)
                            && !TextUtils.isEmpty(mLastMirroredClip)
                            && !copied.equals(mLastMirroredClip)
                            && (now - mLastLegitCopyMs) < 180L) {
                        param.setResult(null);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.getThrowable() != null) return;
                        ClipData clip = (ClipData) param.args[0];
                        if (clip == null || clip.getItemCount() == 0) return;
                        String copied = extractPlainTextFromClipItem(clip.getItemAt(0));
                        if (TextUtils.isEmpty(copied)) return;

                        long now = System.currentTimeMillis();
                        boolean isDuplicateBurst = copied.equals(mLastMirroredClip) && (now - mLastLegitCopyMs) < 600L;
                        mLastLegitCopyMs = now;
                        if (!isDuplicateBurst) {
                            mLastMirroredClip = copied;
                            Activity top = mUniversalCopyHandler.getCurrentActivity();
                            Context sendCtx = XposedUniversalCopyHandler.getRealHostContext(top);
                            if (sendCtx != null) {
                                sendToBigBangVault(sendCtx, pkg, copied, "Vector剪贴板直取");
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }

        if (!isMainstreamApp) {
            try {
                findAndHookMethod(ClipboardManager.class, "clearPrimaryClip", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        // Prevent anti-copy apps from wiping clipboard on onPause/onStop/background
                        if (!mAppInForeground || isProcessTrulyBackground() || !TextUtils.isEmpty(mLastMirroredClip)) {
                            param.setResult(null);
                        }
                    }
                });
            } catch (Throwable ignored) {
            }
        }
    }

    private boolean isMainstreamNormalApp(String pkg) {
        if (TextUtils.isEmpty(pkg)) return false;
        if ("com.tencent.mm".equals(pkg) || pkg.startsWith("dkplugin.")
                || "com.tencent.mobileqq".equals(pkg)
                || "com.tencent.tim".equals(pkg)
                || "com.eg.android.AlipayGphone".equals(pkg)
                || "com.android.chrome".equals(pkg)
                || "com.microsoft.emmx".equals(pkg)
                || "com.quark.browser".equals(pkg)
                || "com.UCMobile".equals(pkg)
                || "com.heytap.browser".equals(pkg)
                || "com.coloros.note".equals(pkg)
                || "com.oneplus.note".equals(pkg)) {
            return true;
        }
        String lower = pkg.toLowerCase(java.util.Locale.US);
        return lower.contains("browser") || lower.contains("note") || lower.contains("editor");
    }

    private boolean isProcessTrulyBackground() {
        try {
            android.app.ActivityManager.RunningAppProcessInfo info =
                    new android.app.ActivityManager.RunningAppProcessInfo();
            android.app.ActivityManager.getMyMemoryState(info);
            return info.importance > android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE;
        } catch (Throwable ignored) {
            return !mAppInForeground;
        }
    }

    private String extractPlainTextFromClipItem(ClipData.Item item) {
        if (item == null) return "";
        CharSequence t = item.getText();
        if (t != null && t.length() > 0) {
            String raw = t.toString();
            if (!raw.trim().isEmpty()) return raw;
            for (int i = 0; i < raw.length(); i++) {
                if (raw.charAt(i) > '\u0020') return raw;
            }
        }
        String html = item.getHtmlText();
        if (!TextUtils.isEmpty(html)) {
            try {
                CharSequence plain = android.os.Build.VERSION.SDK_INT >= 24
                        ? android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_LEGACY)
                        : android.text.Html.fromHtml(html);
                if (plain != null && plain.length() > 0) {
                    String raw = plain.toString();
                    if (!raw.trim().isEmpty()) return raw;
                }
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    /**
     * Hooks DecorView, Activity, Dialog, and PopupDecorView dispatchTouchEvent (deduped by MotionEvent timestamp)
     * to detect rapid double-taps directly on ANY editable input box — including WeChat CustomTextView (cedit),
     * virtual clone containers (dkplugin.* / Parallel / VirtualApp), Android multi-user clones (user 999),
     * modal dialogs, and already-focused empty EditTexts!
     */
    private void hookInputBoxDoubleTap(final String pkg) {
        try {
            findAndHookMethod(Activity.class, "dispatchTouchEvent", MotionEvent.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    recordTouchDown((MotionEvent) param.args[0]);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        MotionEvent ev = (MotionEvent) param.args[0];
                        Activity activity = (Activity) param.thisObject;
                        if (activity == null || activity.isFinishing()) return;
                        Window win = activity.getWindow();
                        View decor = win != null ? win.getDecorView() : null;
                        handleTouchUpForDoubleTap(activity, activity, decor, activity.getCurrentFocus(), ev, pkg);
                    } catch (Throwable ignored) {
                    }
                }
            });

            // Also hook Dialog.dispatchTouchEvent for login / password / comment modal dialogs!
            findAndHookMethod(Dialog.class, "dispatchTouchEvent", MotionEvent.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    recordTouchDown((MotionEvent) param.args[0]);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        MotionEvent ev = (MotionEvent) param.args[0];
                        Dialog dialog = (Dialog) param.thisObject;
                        if (dialog == null || !dialog.isShowing()) return;
                        Window win = dialog.getWindow();
                        View decor = win != null ? win.getDecorView() : null;
                        handleTouchUpForDoubleTap(dialog.getContext(), mUniversalCopyHandler.getCurrentActivity(),
                                decor, dialog.getCurrentFocus(), ev, pkg);
                    } catch (Throwable ignored) {
                    }
                }
            });

            // Hook Android framework DecorView.dispatchTouchEvent directly!
            // Penetrates virtual containers (dkplugin.* / VirtualApp / RePlugin) whose StubActivity bypasses Activity.dispatchTouchEvent!
            try {
                Class<?> decorCls = Class.forName("com.android.internal.policy.DecorView");
                findAndHookMethod(decorCls, "dispatchTouchEvent", MotionEvent.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        recordTouchDown((MotionEvent) param.args[0]);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            MotionEvent ev = (MotionEvent) param.args[0];
                            View decor = (View) param.thisObject;
                            if (decor == null) return;
                            handleTouchUpForDoubleTap(decor.getContext(), mUniversalCopyHandler.getCurrentActivity(),
                                    decor, decor.findFocus(), ev, pkg);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            } catch (Throwable ignored) {
            }

            // Also hook PopupWindow$PopupDecorView for floating comment/search popups
            try {
                Class<?> popupDecorCls = Class.forName("android.widget.PopupWindow$PopupDecorView");
                findAndHookMethod(popupDecorCls, "dispatchTouchEvent", MotionEvent.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        recordTouchDown((MotionEvent) param.args[0]);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            MotionEvent ev = (MotionEvent) param.args[0];
                            View decor = (View) param.thisObject;
                            if (decor == null) return;
                            handleTouchUpForDoubleTap(decor.getContext(), mUniversalCopyHandler.getCurrentActivity(),
                                    decor, decor.findFocus(), ev, pkg);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            } catch (Throwable ignored) {
            }
        } catch (Throwable e) {
            Log.w(TAG, "hookInputBoxDoubleTap failed: " + e.getMessage());
        }
    }

    private void recordTouchDown(MotionEvent ev) {
        if (ev == null || ev.getActionMasked() != MotionEvent.ACTION_DOWN) return;
        long downTime = ev.getDownTime();
        if (downTime == mLastTouchDownTime) return;
        mLastTouchDownTime = downTime;
        mInputDownX = ev.getRawX();
        mInputDownY = ev.getRawY();
        mInputDownTime = ev.getEventTime();
    }

    private void handleTouchUpForDoubleTap(Context ctx, Activity hostActivity, View decor,
                                           View currentFocus, MotionEvent ev, String hostPkg) {
        if (ev == null || ev.getActionMasked() != MotionEvent.ACTION_UP) return;
        if (ctx == null || decor == null) return;
        // Dedup across DecorView / Activity / Dialog hooks for the exact same physical MotionEvent
        long upTime = ev.getEventTime();
        long downTime = ev.getDownTime();
        if (upTime == mLastHandledUpEventTime && downTime == mLastHandledUpDownTime) {
            return;
        }
        mLastHandledUpEventTime = upTime;
        mLastHandledUpDownTime = downTime;

        if (isKeyBoardOrLauncher(ctx, hostPkg)) {
            return;
        }
        float density = ctx.getResources().getDisplayMetrics().density;
        float maxSlop = Math.max(18f, 18f * density);
        long pressDuration = upTime - mInputDownTime;
        float rawX = ev.getRawX();
        float rawY = ev.getRawY();
        double moveDist = Math.hypot(rawX - mInputDownX, rawY - mInputDownY);
        // Any long-press (>260ms) or finger drag (>18dp) cancels pending double-tap state!
        if (pressDuration < 0 || pressDuration > 260L || moveDist > maxSlop) {
            mLastInputTapUpTime = 0L;
            mLastInputTapViewHash = 0;
            return;
        }

        int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
        int pad = Math.round(18f * density);
        View matchedInput = null;
        if (currentFocus != null && isLikelyInputView(currentFocus, screenH)
                && isPointInsideView(currentFocus, rawX, rawY, pad)) {
            matchedInput = currentFocus;
        }
        if (matchedInput == null) {
            matchedInput = findTappedInputViewRecursive(decor, rawX, rawY, pad, screenH, 0);
        }
        if (matchedInput == null) {
            return;
        }
        // Always remember the latest tapped live input View (works across Activity, Dialog, PopupWindow & dkplugin!)
        mUniversalCopyHandler.recordLastInputView(hostActivity, matchedInput);

        if (!isInputDoubleTapEnabledCached()) {
            return;
        }

        long now = android.os.SystemClock.elapsedRealtime();
        int thresholdMs = Math.max(200, Math.min(1000, mCachedDoubleTapIntervalMs));
        long dt = now - mLastInputTapUpTime;
        float maxHorizontalDrift = Math.max(48f, 64f * density);
        boolean nearSameX = Math.abs(rawX - mLastTap1RawX) <= maxHorizontalDrift;
        if (mLastInputTapUpTime > 0 && dt >= 45L && dt <= thresholdMs && nearSameX) {
            mLastInputTapUpTime = 0L;
            mLastInputTapViewHash = 0;
            dispatchOpenQuickOverlay(ctx, hostPkg);
        } else {
            mLastInputTapUpTime = now;
            mLastTap1RawX = rawX;
            mLastInputTapViewHash = System.identityHashCode(matchedInput);
        }
    }

    /**
     * Dual-channel IPC trigger for Quick History Overlay:
     * 1. AccessibilityManager direct system_server signal -> 100% bypasses dkplugin/VirtualApp broadcast
     *    sandboxing, crosses Android multi-user boundaries (ColorOS/MIUI user 999 -> user 0), AND immune to HMA-OSS!
     * 2. Real un-proxied host Context foreground broadcast -> ultra-fast User 0 direct path!
     * QuickVaultOverlayController deduplicates within 350ms so the sheet always opens cleanly ONCE.
     */
    private void dispatchOpenQuickOverlay(Context ctx, String hostPkg) {
        int myUserId = android.os.Process.myUid() / 100000;
        Context realCtx = XposedUniversalCopyHandler.getRealHostContext(ctx);

        // Channel 0: cross-user loopback signal (works in USER 999 clones even when that user has no
        // accessibility service and no WanNengFenCi installed — zero root, zero shell commands!)
        LoopbackSignal.sendDoubleTap(hostPkg, myUserId);

        // Channel 1: Direct AccessibilityManager IPC (penetrates dkplugin.* & user 999 system clones!)
        try {
            AccessibilityManager am = (AccessibilityManager) realCtx.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am != null && am.isEnabled()) {
                AccessibilityEvent aev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED);
                aev.setPackageName(hostPkg);
                aev.setClassName(SIGNAL_A11Y_IPC_CLASS);
                String payload = SIGNAL_DOUBLE_TAP_PREFIX + hostPkg + "|" + myUserId;
                aev.setContentDescription(payload);
                aev.getText().add(payload);
                am.sendAccessibilityEvent(aev);
            }
        } catch (Throwable ignored) {
        }

        // Channel 2: Foreground broadcast via real host Application context
        try {
            Intent openIntent = new Intent(VAULT_OPEN_QUICK_OVERLAY_BROADCAST);
            openIntent.setPackage(PACKAGE_NAME);
            openIntent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND | Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            openIntent.putExtra(EXTRA_VAULT_PKG, hostPkg);
            openIntent.putExtra(EXTRA_VAULT_USER_ID, myUserId);
            realCtx.sendBroadcast(openIntent);
        } catch (Throwable ignored) {
        }
    }

    private boolean isInputDoubleTapEnabledCached() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (appXSP != null && (now - mLastDoubleTapPrefReloadMs) > 4000L) {
            mLastDoubleTapPrefReloadMs = now;
            try {
                appXSP.reload();
                mCachedDoubleTapEnabled = appXSP.getBoolean(SP_INPUT_DOUBLE_TAP_ENABLED, true);
                mCachedDoubleTapIntervalMs = appXSP.getInt(SP_INPUT_DOUBLE_TAP_INTERVAL, 450);
            } catch (Throwable ignored) {
            }
        }
        return mCachedDoubleTapEnabled;
    }

    private View resolveTappedInputView(Activity activity, float rawX, float rawY, float density, int screenH) {
        int pad = Math.round(18f * density);
        View focus = activity.getCurrentFocus();
        if (focus != null && isLikelyInputView(focus, screenH) && isPointInsideView(focus, rawX, rawY, pad)) {
            return focus;
        }
        Window win = activity.getWindow();
        View decor = win != null ? win.getDecorView() : null;
        if (decor != null) {
            return findTappedInputViewRecursive(decor, rawX, rawY, pad, screenH, 0);
        }
        return null;
    }

    private View findTappedInputViewRecursive(View v, float rawX, float rawY, int pad, int screenH, int depth) {
        if (v == null || depth > 22 || !v.isShown()) return null;
        if (!isPointInsideView(v, rawX, rawY, pad)) return null;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) v;
            for (int i = vg.getChildCount() - 1; i >= 0; i--) {
                View hit = findTappedInputViewRecursive(vg.getChildAt(i), rawX, rawY, pad, screenH, depth + 1);
                if (hit != null) return hit;
            }
        }
        return isLikelyInputView(v, screenH) ? v : null;
    }

    private boolean isPointInsideView(View v, float rawX, float rawY, int pad) {
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        int w = v.getWidth();
        int h = v.getHeight();
        if (w <= 0 || h <= 0) return false;
        return rawX >= (loc[0] - pad) && rawX <= (loc[0] + w + pad)
                && rawY >= (loc[1] - pad) && rawY <= (loc[1] + h + pad);
    }

    private boolean isLikelyInputView(View v, int screenH) {
        if (v == null || !v.isEnabled()) return false;
        if (v instanceof android.widget.EditText) {
            return true;
        }
        String cls = v.getClass().getName();
        String lower = cls.toLowerCase(java.util.Locale.US);
        // Never treat a WebView / XWeb / TBS / Surface / Compose root as an input box (prevents WeChat Official Account handle-drag false popups!)
        if (lower.contains("webview") || lower.contains("xweb") || lower.contains("tencent.smtt")
                || lower.contains("tbs") || lower.contains("chromium") || lower.contains("contentview")
                || lower.contains("flutterview") || lower.contains("surfaceview")) {
            return false;
        }
        if (cls.contains("CustomTextView") || cls.contains("MMFlexEdit") || cls.contains("PasterEdit")
                || cls.contains("MMEditText") || cls.contains("ChatEdit") || lower.contains("cedit")
                || lower.contains("edittext") || lower.contains("password") || lower.contains("passwd")
                || lower.contains("pwdinput") || lower.contains("pwdedit") || lower.contains("safeedit")) {
            return true;
        }
        try {
            if (v.onCheckIsTextEditor()) {
                int h = v.getHeight();
                // Compact text editor widget (not a full-screen canvas)
                return h > 24 && (screenH <= 0 || h < screenH * 0.45f);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * When "System Framework (android)" is checked in Vector / LSPosed Manager,
     * grants WanNengFenCi (com.xjl.bigbangplus) official OS-level background clipboard read & change notifications
     * across ALL apps & ALL users with 0% idle battery and zero focus-peek overhead!
     */
    private void hookSystemClipboardAccess(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> csClass = XposedHelpers.findClassIfExists(
                    "com.android.server.clipboard.ClipboardService", lpparam.classLoader);
            if (csClass == null) return;
            XC_MethodHook allowHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null) return;
                    for (Object arg : param.args) {
                        if (PACKAGE_NAME.equals(arg)) {
                            param.setResult(true);
                            return;
                        }
                    }
                }
            };
            XposedBridge.hookAllMethods(csClass, "clipboardAccessAllowed", allowHook);
            XposedBridge.hookAllMethods(csClass, "isClipboardAccessAllowed", allowHook);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Built-in DisableFlagSecure / Enable Screenshot system_server hook (Android 10-17 & ColorOS safe).
     * When "System Framework (android)" is checked in Vector / LSPosed Manager, hooks only the
     * canonical boolean isSecureLocked() getters in WindowState & WindowManagerService so FLAG_SECURE
     * windows render cleanly in screenshots & offline OCR without black screens or bootloop risk.
     */
    private void hookSystemDisableFlagSecure(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> wsClass = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.WindowState", lpparam.classLoader);
            if (wsClass != null) {
                XposedBridge.hookAllMethods(wsClass, "isSecureLocked", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.method instanceof java.lang.reflect.Method
                                && ((java.lang.reflect.Method) param.method).getReturnType() == boolean.class) {
                            param.setResult(false);
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> wmsClass = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.WindowManagerService", lpparam.classLoader);
            if (wmsClass != null) {
                XposedBridge.hookAllMethods(wmsClass, "isSecureLocked", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.method instanceof java.lang.reflect.Method
                                && ((java.lang.reflect.Method) param.method).getReturnType() == boolean.class) {
                            param.setResult(false);
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    private void sendToBigBangVault(Context context, String pkg, String text, String method) {
        try {
            Intent intent = new Intent(LSPOSED_VAULT_TEXT_BROADCAST);
            intent.setPackage(PACKAGE_NAME);
            intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            intent.putExtra(EXTRA_VAULT_PKG, pkg);
            intent.putExtra(EXTRA_VAULT_TEXT, text);
            intent.putExtra(EXTRA_VAULT_METHOD, method);
            context.sendBroadcast(intent);
        } catch (Throwable ignored) {
        }
    }

    private void setXpoedEnable(XC_LoadPackage.LoadPackageParam loadPackageParam) {
        if (loadPackageParam.packageName.equals(PACKAGE_NAME)) {
            try {
                findAndHookMethod(
                        loadPackageParam.classLoader.loadClass("com.shang.xposed.XposedEnable"),
                        "isEnable",
                        new XC_MethodReplacement() {
                            @Override
                            protected Object replaceHookedMethod(MethodHookParam methodHookParam) {
                                return true;
                            }
                        });
            } catch (Throwable ignored) {
            }
        }
    }

    private Set<String> getLauncherAsWhiteList(Context c) {
        HashSet<String> packages = new HashSet<>();
        try {
            PackageManager packageManager = c.getPackageManager();
            final Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_HOME);
            List<ResolveInfo> resolveInfo = packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY);
            for (ResolveInfo ri : resolveInfo) {
                packages.add(ri.activityInfo.packageName);
            }
        } catch (Throwable ignored) {
        }
        return packages;
    }

    private Set<String> getInputMethodAsWhiteList(Context context) {
        HashSet<String> packages = new HashSet<>();
        try {
            InputMethodManager imm = (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                List<InputMethodInfo> methodList = imm.getInputMethodList();
                for (InputMethodInfo info : methodList) {
                    packages.add(info.getPackageName());
                }
            }
        } catch (Throwable ignored) {
        }
        return packages;
    }

    private boolean isKeyBoardOrLauncher = false;
    private boolean isKeyBoardOrLauncherChecked = false;

    private boolean isKeyBoardOrLauncher(Context context, String packageName) {
        if (isKeyBoardOrLauncherChecked) {
            return isKeyBoardOrLauncher;
        }
        if (context == null) {
            isKeyBoardOrLauncher = true;
            isKeyBoardOrLauncherChecked = true;
            return true;
        }
        for (String pkg : getInputMethodAsWhiteList(context)) {
            if (pkg.equals(packageName)) {
                isKeyBoardOrLauncher = true;
                isKeyBoardOrLauncherChecked = true;
                return true;
            }
        }
        for (String pkg : getLauncherAsWhiteList(context)) {
            if (pkg.equals(packageName)) {
                isKeyBoardOrLauncher = true;
                isKeyBoardOrLauncherChecked = true;
                return true;
            }
        }
        isKeyBoardOrLauncher = false;
        isKeyBoardOrLauncherChecked = true;
        return false;
    }

    private void setClickTypeToTouchHandler(int type) {
        if (type == 0) {
            mTouchHandler.setUseClick(true);
        } else if (type == 1) {
            mTouchHandler.setUseLongClick(true);
        } else if (type == 2) {
            mTouchHandler.setUseDoubleClick(true);
        }
    }

    private int getDoubleClickInterval() {
        return appXSP != null ? appXSP.getInt(SP_DOBLUE_CLICK, 1000) : 1000;
    }

    private class ViewTouchEvent extends XC_MethodHook {
        private final String packageName;
        Class<?> viewRootImplClass;

        public ViewTouchEvent(String packageName, int type) {
            this.packageName = packageName;
            try {
                viewRootImplClass = this.getClass().getClassLoader().loadClass("android.view.ViewRootImpl");
            } catch (ClassNotFoundException ignored) {
            }
            setClickTypeToTouchHandler(type);
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            View view = (View) param.thisObject;
            if (isKeyBoardOrLauncher(view.getContext(), packageName)) {
                return;
            }
            MotionEvent event = (MotionEvent) param.args[0];
            if (Boolean.TRUE.equals(param.getResult())
                    || view.getParent() == null
                    || (viewRootImplClass != null && viewRootImplClass.isInstance(view.getParent()))) {
                mTouchHandler.hookTouchEvent(view, event, mFilters, true, getDoubleClickInterval());
            }
        }
    }

    private class ViewOnClickListenerHooker extends XC_MethodHook {
        private final String packageName;

        public ViewOnClickListenerHooker(String packageName, int type) {
            this.packageName = packageName;
            setClickTypeToTouchHandler(type);
        }

        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            View view = (View) param.thisObject;
            final View.OnClickListener listener = (View.OnClickListener) param.args[0];
            if (isKeyBoardOrLauncher(view.getContext(), packageName)) {
                return;
            }
            param.args[0] = (View.OnClickListener) v -> {
                mTouchHandler.hookOnClickListener(v, mFilters);
                if (listener != null) {
                    listener.onClick(v);
                }
            };
        }
    }

    private class ViewOnLongClickListenerHooker extends XC_MethodHook {
        private final String packageName;

        public ViewOnLongClickListenerHooker(String packageName, int type) {
            this.packageName = packageName;
            setClickTypeToTouchHandler(type);
        }

        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            View view = (View) param.thisObject;
            final View.OnLongClickListener listener = (View.OnLongClickListener) param.args[0];
            if (isKeyBoardOrLauncher(view.getContext(), packageName)) {
                return;
            }
            param.args[0] = (View.OnLongClickListener) v -> {
                mTouchHandler.hookOnLongClickListener(v, mFilters);
                return listener != null && listener.onLongClick(v);
            };
        }
    }
}
