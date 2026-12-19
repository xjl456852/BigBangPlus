package com.shang.xposed;

import android.app.Activity;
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
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import static com.shang.xposed.XposedConstant.EXTRA_VAULT_METHOD;
import static com.shang.xposed.XposedConstant.EXTRA_VAULT_PKG;
import static com.shang.xposed.XposedConstant.EXTRA_VAULT_TEXT;
import static com.shang.xposed.XposedConstant.LSPOSED_VAULT_TEXT_BROADCAST;
import static com.shang.xposed.XposedConstant.PACKAGE_NAME;
import static com.shang.xposed.XposedConstant.SP_DOBLUE_CLICK;
import static com.shang.xposed.XposedConstant.SP_NAME;
import static com.shang.xposed.XposedConstant.SP_UNLOCK_COPY_AND_SECURE;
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

    private final TouchEventHandler mTouchHandler = new TouchEventHandler();
    private final XposedUniversalCopyHandler mUniversalCopyHandler = new XposedUniversalCopyHandler();
    private final List<Filter> mFilters = new ArrayList<>();
    private XSharedPreferences appXSP;
    private String mLastMirroredClip = "";
    private volatile boolean mAppInForeground = true;
    private volatile long mLastLegitCopyMs = 0L;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam loadPackageParam) throws Throwable {
        if (loadPackageParam == null || TextUtils.isEmpty(loadPackageParam.packageName)) {
            return;
        }
        final String pkg = loadPackageParam.packageName;
        setXpoedEnable(loadPackageParam);

        if (PACKAGE_NAME.equals(pkg)
                || "android".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "org.lsposed.manager".equals(pkg)
                || "de.robv.android.xposed.installer".equals(pkg)) {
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
        if ("com.tencent.mm".equals(pkg)) {
            mFilters.add(new Filter.WeChatValidFilter(loadPackageParam.classLoader));
        }

        mUniversalCopyHandler.setFilters(mFilters);

        // Hook Activity lifecycle for direct in-process Universal Copy
        try {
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

        // Anti-Block Hooks for apps checked in LSPosed Manager scope
        if (unlockCopyAndSecure) {
            hookAntiBlockProtection(pkg);
        }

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
        // 1. Strip FLAG_SECURE so screenshot & offline OCR always work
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

        // 2. Defeat anti-copy clipboard wiping AND background decoy-text replacement!
        try {
            findAndHookMethod(ClipboardManager.class, "setPrimaryClip", ClipData.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    ClipData clip = (ClipData) param.args[0];
                    if (clip == null || clip.getItemCount() == 0) {
                        param.setResult(null);
                        return;
                    }
                    CharSequence text = clip.getItemAt(0).getText();
                    if (text == null || text.toString().trim().isEmpty()) {
                        // Block target app's attempt to wipe clipboard when leaving the app
                        param.setResult(null);
                        return;
                    }
                    // Block anti-copy apps replacing clipboard with fake decoy text after going background!
                    if (!mAppInForeground) {
                        param.setResult(null);
                        return;
                    }
                    String copied = text.toString().trim();
                    long now = System.currentTimeMillis();
                    // Defeat rapid "copy-then-overwrite-with-decoy" pattern (< 900ms after real copy)
                    if (!TextUtils.isEmpty(mLastMirroredClip)
                            && !copied.equals(mLastMirroredClip)
                            && (now - mLastLegitCopyMs) < 900L) {
                        param.setResult(null);
                        return;
                    }
                    mLastLegitCopyMs = now;
                    if (!copied.equals(mLastMirroredClip)) {
                        mLastMirroredClip = copied;
                        Activity top = mUniversalCopyHandler.getCurrentActivity();
                        if (top != null) {
                            sendToBigBangVault(top, pkg, copied, "LSPosed剪贴板直取");
                        }
                    }
                }
            });
        } catch (Throwable ignored) {
        }

        try {
            findAndHookMethod(ClipboardManager.class, "clearPrimaryClip", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // Prevent target app from clearing clipboard on background
                    param.setResult(null);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private void sendToBigBangVault(Context context, String pkg, String text, String method) {
        try {
            Intent intent = new Intent(LSPOSED_VAULT_TEXT_BROADCAST);
            intent.setPackage(PACKAGE_NAME);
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
