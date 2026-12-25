package com.shang.xposed;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.Selection;
import android.text.TextUtils;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;
import android.widget.Toast;

import com.forfan.bigbang.copy.CopyNode;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.shang.xposed.XposedConstant.EXTRA_CAPTURE_JPEG_BYTES;
import static com.shang.xposed.XposedConstant.EXTRA_CAPTURE_METHOD;
import static com.shang.xposed.XposedConstant.EXTRA_CAPTURE_OUTPUT_URI;
import static com.shang.xposed.XposedConstant.EXTRA_CAPTURE_REQ_ID;
import static com.shang.xposed.XposedConstant.EXTRA_CAPTURE_SUCCESS;
import static com.shang.xposed.XposedConstant.EXTRA_CAPTURE_TARGET_PKG;
import static com.shang.xposed.XposedConstant.EXTRA_PASTE_EXPIRE_AT;
import static com.shang.xposed.XposedConstant.EXTRA_PASTE_METHOD;
import static com.shang.xposed.XposedConstant.EXTRA_PASTE_REQ_ID;
import static com.shang.xposed.XposedConstant.EXTRA_PASTE_SUCCESS;
import static com.shang.xposed.XposedConstant.EXTRA_PASTE_TARGET_PKG;
import static com.shang.xposed.XposedConstant.EXTRA_PASTE_TEXT;
import static com.shang.xposed.XposedConstant.EXTRA_PASTE_TEXT_B64;
import static com.shang.xposed.XposedConstant.EXTRA_VAULT_METHOD;
import static com.shang.xposed.XposedConstant.EXTRA_VAULT_PKG;
import static com.shang.xposed.XposedConstant.EXTRA_VAULT_TEXT;
import static com.shang.xposed.XposedConstant.LSPOSED_VAULT_TEXT_BROADCAST;
import static com.shang.xposed.XposedConstant.PACKAGE_NAME;
import static com.shang.xposed.XposedConstant.SIGNAL_A11Y_IPC_CLASS;
import static com.shang.xposed.XposedConstant.SIGNAL_PASTE_ACK_PREFIX;
import static com.shang.xposed.XposedConstant.UNIVERSAL_COPY_BROADCAST_XP;
import static com.shang.xposed.XposedConstant.VAULT_DIRECT_PASTE_ACK_BROADCAST;
import static com.shang.xposed.XposedConstant.VAULT_DIRECT_PASTE_BROADCAST;
import static com.shang.xposed.XposedConstant.XPOSED_CAPTURE_RESULT_BROADCAST;
import static com.shang.xposed.XposedConstant.XPOSED_CAPTURE_SCREEN_BROADCAST;

/**
 * Modernized In-Process View Tree Universal Copy Handler for LSPosed on Android 14-17.
 */
public class XposedUniversalCopyHandler {
    public static final String TAG = "UniversalCopyHandler";

    private static final Object PASTE_DEDUP_LOCK = new Object();
    private static volatile long sLastHandledPasteReqId = -1L;

    private final List<Activity> mActivities = new ArrayList<>();
    private WeakReference<Activity> mResumedActivityRef = new WeakReference<>(null);
    private WeakReference<View> mLastInputViewRef = new WeakReference<>(null);
    private WeakReference<Activity> mLastInputActivityRef = new WeakReference<>(null);
    private WeakReference<Context> mRegisteredReceiverCtxRef = new WeakReference<>(null);
    private String mHostPackageName = "";
    private final IntentFilter intentFilter = new IntentFilter();
    private Handler handler;
    private List<Filter> mFilters;
    private boolean mReceiverRegistered = false;

    public XposedUniversalCopyHandler() {
        intentFilter.addAction(UNIVERSAL_COPY_BROADCAST_XP);
        intentFilter.addAction(VAULT_DIRECT_PASTE_BROADCAST);
        intentFilter.addAction(XPOSED_CAPTURE_SCREEN_BROADCAST);
    }

    public void setHostPackageName(String hostPkg) {
        mHostPackageName = hostPkg == null ? "" : hostPkg;
    }

    /**
     * Resolves the real un-proxied host Application Context via ActivityThread.currentApplication().
     * Essential inside virtual containers like dkplugin.* (多开分身) where activity.getApplication()
     * returns a sandboxed virtual Application whose broadcasts & receivers are isolated!
     */
    public static Context getRealHostContext(Context fallback) {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Method currentApp = atCls.getDeclaredMethod("currentApplication");
            currentApp.setAccessible(true);
            Object app = currentApp.invoke(null);
            if (app instanceof Context) {
                return (Context) app;
            }
        } catch (Throwable ignored) {
        }
        if (fallback != null) {
            Context appCtx = fallback.getApplicationContext();
            return appCtx != null ? appCtx : fallback;
        }
        return null;
    }

    public void recordLastInputView(Activity activity, View view) {
        if (view != null) {
            mLastInputViewRef = new WeakReference<>(view);
            ensureReceiverRegistered(view.getContext());
        }
        if (activity != null) {
            mLastInputActivityRef = new WeakReference<>(activity);
        }
    }

    private void ensureReceiverRegistered(Context ctx) {
        if (mReceiverRegistered || ctx == null) return;
        try {
            Context hostApp = getRealHostContext(ctx);
            if (hostApp == null) return;
            if (Build.VERSION.SDK_INT >= 33) {
                hostApp.registerReceiver(mUniversalCopyBR, intentFilter, Context.RECEIVER_EXPORTED);
            } else {
                hostApp.registerReceiver(mUniversalCopyBR, intentFilter);
            }
            mRegisteredReceiverCtxRef = new WeakReference<>(hostApp);
            mReceiverRegistered = true;
        } catch (Throwable ignored) {
        }
    }

    public void setFilters(List<Filter> mFilters) {
        this.mFilters = mFilters;
    }

    public Activity getCurrentActivity() {
        Activity a = mResumedActivityRef.get();
        if (a != null && !a.isFinishing() && !a.isDestroyed()) {
            return a;
        }
        for (int i = mActivities.size() - 1; i >= 0; i--) {
            Activity act = mActivities.get(i);
            if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                return act;
            }
        }
        return null;
    }

    public void onStart(Activity activity) {
        if (!mActivities.contains(activity)) {
            mActivities.add(activity);
        }
        ensureReceiverRegistered(activity);
    }

    public void onResume(Activity activity) {
        mResumedActivityRef = new WeakReference<>(activity);
        ensureReceiverRegistered(activity);
    }

    public void onStop(Activity activity) {
        mActivities.remove(activity);
        if (mActivities.isEmpty() && mReceiverRegistered) {
            try {
                Context regCtx = mRegisteredReceiverCtxRef.get();
                if (regCtx != null) {
                    regCtx.unregisterReceiver(mUniversalCopyBR);
                } else {
                    activity.getApplication().unregisterReceiver(mUniversalCopyBR);
                }
            } catch (Throwable ignored) {
            }
            mRegisteredReceiverCtxRef = new WeakReference<>(null);
            mReceiverRegistered = false;
        }
    }

    private void startUniversalCopy() {
        Activity topActivity = getCurrentActivity();
        if (topActivity != null) {
            UniversalCopy(topActivity);
        }
    }

    private void UniversalCopy(final Activity activity) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        View decorView = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
        if (decorView == null) {
            return;
        }
        String packageName = activity.getPackageName();
        WindowManager wm = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics displayMetrics = new DisplayMetrics();
        if (wm != null) {
            wm.getDefaultDisplay().getRealMetrics(displayMetrics);
        }
        int screenHeight = displayMetrics.heightPixels > 0 ? displayMetrics.heightPixels : 2400;
        int screenWidth = displayMetrics.widthPixels > 0 ? displayMetrics.widthPixels : 1080;

        ArrayList<CopyNode> nodeList = traverseNode(decorView, screenWidth, screenHeight, new int[]{0});
        // Count real visible body nodes in the middle content zone (excluding status/bottom tab chrome & wrappers)
        long screenArea = (long) screenWidth * (long) screenHeight;
        int topZone = (int) (screenHeight * 0.08f);
        int bottomZone = (int) (screenHeight * 0.89f);
        int realBodyCount = 0;
        for (CopyNode n : nodeList) {
            Rect r = n.getBound();
            if (r == null || r.width() < 12 || r.height() < 12) continue;
            if (r.bottom <= topZone || r.top >= bottomZone) continue;
            if ((long) r.width() * (long) r.height() > screenArea * 0.75f) continue;
            realBodyCount++;
        }
        boolean isHybridShieldedApp = "com.eg.android.AlipayGphone".equals(packageName)
                || "com.tencent.mm".equals(packageName);
        boolean enoughBodyNodes = isHybridShieldedApp ? (realBodyCount >= 3) : (realBodyCount >= 1);

        if (enoughBodyNodes) {
            // Also send all extracted text straight into BigBang's Vault so nothing is ever lost
            StringBuilder fullText = new StringBuilder();
            for (CopyNode node : nodeList) {
                if (!TextUtils.isEmpty(node.getContent())) {
                    if (fullText.length() > 0) fullText.append("\n");
                    fullText.append(node.getContent().trim());
                }
            }
            try {
                Intent vaultIntent = new Intent(LSPOSED_VAULT_TEXT_BROADCAST);
                vaultIntent.setPackage(PACKAGE_NAME);
                vaultIntent.putExtra(EXTRA_VAULT_PKG, packageName);
                vaultIntent.putExtra(EXTRA_VAULT_TEXT, fullText.toString());
                vaultIntent.putExtra(EXTRA_VAULT_METHOD, "Vector视图树直取");
                activity.sendBroadcast(vaultIntent);
            } catch (Throwable ignored) {
            }

            // Cap cross-process Parcelable list to avoid Android's 1MB Binder TransactionTooLargeException
            ArrayList<CopyNode> safeNodes = nodeList.size() > 400
                    ? new ArrayList<>(nodeList.subList(0, 400))
                    : nodeList;

            Intent intent = new Intent();
            intent.setComponent(new ComponentName(PACKAGE_NAME, "com.forfan.bigbang.copy.CopyActivity"));
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Bundle bundle = new Bundle();
            bundle.setClassLoader(CopyNode.class.getClassLoader());
            bundle.putString("source_package", packageName);
            bundle.putParcelableArrayList("copy_nodes", safeNodes);
            intent.putExtras(bundle);
            try {
                activity.startActivity(intent);
            } catch (Throwable e) {
                Log.w(TAG, "start CopyActivity failed: " + e.getMessage());
            }
        }
        // If not enough native body views exist (e.g. Alipay "我的"/Cube/WeChat/Canvas), silently return so
        // BigBangMonitorService's 550ms fallback automatically upgrades to PP-OCRv6 visual bounding boxes!
    }

    private ArrayList<CopyNode> traverseNode(View nodeInfo, int screenWidth, int screenHeight, int[] orderCounter) {
        ArrayList<CopyNode> nodeList = new ArrayList<>();
        if (nodeInfo == null || !nodeInfo.isShown() || nodeInfo.getAlpha() < 0.05f) {
            return nodeList;
        }
        String content = null;
        boolean fromText = false;
        String text = getTextInFilters(nodeInfo, mFilters);
        if (!TextUtils.isEmpty(text)) {
            content = text.trim();
            fromText = true;
        } else if (nodeInfo.getContentDescription() != null
                && !TextUtils.isEmpty(nodeInfo.getContentDescription().toString().trim())) {
            content = nodeInfo.getContentDescription().toString().trim();
        }
        boolean isGroupWithChildren = (nodeInfo instanceof ViewGroup) && ((ViewGroup) nodeInfo).getChildCount() > 0;
        if (!TextUtils.isEmpty(content)) {
            Rect rect = new Rect();
            if (nodeInfo.getGlobalVisibleRect(rect)
                    && checkBound(rect, screenWidth, screenHeight)
                    && rect.width() > 8 && rect.height() > 8) {
                int flags = CopyNode.FLAG_HAS_METADATA;
                if (fromText) flags |= CopyNode.FLAG_FROM_TEXT;
                if (!isGroupWithChildren) flags |= CopyNode.FLAG_IS_LEAF;
                String cn = nodeInfo.getClass().getName();
                if (nodeInfo instanceof android.widget.ImageView || cn.contains("Image")) {
                    flags |= CopyNode.FLAG_IS_IMAGE;
                }
                if (nodeInfo instanceof android.widget.TextView || cn.contains("TextView")) {
                    flags |= CopyNode.FLAG_IS_TEXT_WIDGET;
                }
                nodeList.add(new CopyNode(rect, content, flags, orderCounter[0]++));
            }
        }
        if (nodeInfo instanceof ViewGroup) {
            ViewGroup viewGroup = (ViewGroup) nodeInfo;
            for (int i = 0; i < viewGroup.getChildCount(); ++i) {
                nodeList.addAll(this.traverseNode(viewGroup.getChildAt(i), screenWidth, screenHeight, orderCounter));
            }
        }
        return nodeList;
    }

    private String getTextInFilters(View v, List<Filter> filters) {
        if (filters == null) return null;
        for (Filter filter : filters) {
            if (filter.filter(v)) {
                return filter.getContent(v);
            }
        }
        return null;
    }

    private boolean checkBound(Rect r, int w, int h) {
        return r.bottom >= 0 && r.right >= 0 && r.top <= h && r.left <= w;
    }

    private final BroadcastReceiver mUniversalCopyBR = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            if (handler == null) {
                handler = new Handler(Looper.getMainLooper());
            }
            String action = intent.getAction();
            if (VAULT_DIRECT_PASTE_BROADCAST.equals(action)) {
                String pasteText = intent.getStringExtra(EXTRA_PASTE_TEXT);
                if (TextUtils.isEmpty(pasteText)) {
                    String b64 = intent.getStringExtra(EXTRA_PASTE_TEXT_B64);
                    if (!TextUtils.isEmpty(b64)) {
                        try {
                            pasteText = new String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                final String finalPasteText = pasteText;
                final long reqId = intent.getLongExtra(EXTRA_PASTE_REQ_ID, 0L);
                final String targetPkg = intent.getStringExtra(EXTRA_PASTE_TARGET_PKG);
                final long expireAt = intent.getLongExtra(EXTRA_PASTE_EXPIRE_AT, 0L);
                handler.post(() -> handleDirectPaste(finalPasteText, reqId, targetPkg, expireAt));
            } else if (UNIVERSAL_COPY_BROADCAST_XP.equals(action)) {
                handler.post(XposedUniversalCopyHandler.this::startUniversalCopy);
            } else if (XPOSED_CAPTURE_SCREEN_BROADCAST.equals(action)) {
                final long reqId = intent.getLongExtra(EXTRA_CAPTURE_REQ_ID, 0L);
                final String targetPkg = intent.getStringExtra(EXTRA_CAPTURE_TARGET_PKG);
                final String outputUriStr = intent.getStringExtra(EXTRA_CAPTURE_OUTPUT_URI);
                handler.post(() -> handleDirectScreenCapture(reqId, targetPkg, outputUriStr));
            }
        }
    };

    // ==================== Vector / Xposed In-Process Direct Render Screenshot (Bypasses FLAG_SECURE 100%) ====================

    private static volatile long sLastHandledCaptureReqId = -1L;

    private void handleDirectScreenCapture(final long reqId, final String targetPkg, final String outputUriStr) {
        if (reqId > 0L && reqId == sLastHandledCaptureReqId) {
            return;
        }
        Activity top = getCurrentActivity();
        if (top == null || top.isFinishing() || top.isDestroyed()) {
            return;
        }
        String activityPkg = top.getPackageName();
        String effectiveHostPkg = !TextUtils.isEmpty(mHostPackageName) ? mHostPackageName : activityPkg;
        if (!TextUtils.isEmpty(targetPkg)
                && !targetPkg.equals(effectiveHostPkg)
                && !targetPkg.equals(activityPkg)) {
            return;
        }
        View decor = top.getWindow() != null ? top.getWindow().getDecorView() : null;
        if (decor == null || decor.getWindowVisibility() != View.VISIBLE || !decor.isAttachedToWindow()) {
            return;
        }
        if (TextUtils.isEmpty(targetPkg) && mResumedActivityRef.get() != top) {
            return;
        }
        if (reqId > 0L) {
            sLastHandledCaptureReqId = reqId;
        }

        try {
            WindowManager wm = (WindowManager) top.getSystemService(Context.WINDOW_SERVICE);
            DisplayMetrics dm = new DisplayMetrics();
            if (wm != null) {
                wm.getDefaultDisplay().getRealMetrics(dm);
            }
            int sw = dm.widthPixels > 0 ? dm.widthPixels : Math.max(1, decor.getWidth());
            int sh = dm.heightPixels > 0 ? dm.heightPixels : Math.max(1, decor.getHeight());

            // Collect ALL visible window roots in this process (Activity + Dialogs + PopupWindows) in z-order!
            List<View> rootViews = collectVisibleProcessRoots(decor);
            final Bitmap bmp = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            canvas.drawColor(Color.BLACK);
            int[] loc = new int[2];
            for (View rv : rootViews) {
                if (rv == null || rv.getVisibility() != View.VISIBLE || rv.getWidth() <= 0 || rv.getHeight() <= 0) {
                    continue;
                }
                try {
                    rv.getLocationOnScreen(loc);
                    int save = canvas.save();
                    canvas.translate(loc[0], loc[1]);
                    rv.draw(canvas);
                    canvas.restoreToCount(save);
                } catch (Throwable ignored) {
                }
            }

            final Context realCtx = getRealHostContext(top);
            new Thread(() -> {
                boolean writtenToUri = false;
                byte[] fallbackJpeg = null;
                try {
                    if (!TextUtils.isEmpty(outputUriStr) && realCtx != null) {
                        try {
                            Uri uri = Uri.parse(outputUriStr);
                            try (OutputStream os = realCtx.getContentResolver().openOutputStream(uri, "w")) {
                                if (os != null) {
                                    writtenToUri = bmp.compress(Bitmap.CompressFormat.PNG, 95, os);
                                    os.flush();
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!writtenToUri) {
                        // Safe Binder-sized JPEG fallback (< 360 KB) when cross-user FileProvider write isn't permitted
                        Bitmap scaled = bmp;
                        int maxDim = Math.max(bmp.getWidth(), bmp.getHeight());
                        if (maxDim > 1440) {
                            float ratio = 1440f / maxDim;
                            scaled = Bitmap.createScaledBitmap(bmp,
                                    Math.max(1, Math.round(bmp.getWidth() * ratio)),
                                    Math.max(1, Math.round(bmp.getHeight() * ratio)), true);
                        }
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        int q = 84;
                        scaled.compress(Bitmap.CompressFormat.JPEG, q, baos);
                        while (baos.size() > 360 * 1024 && q > 45) {
                            baos.reset();
                            q -= 12;
                            scaled.compress(Bitmap.CompressFormat.JPEG, q, baos);
                        }
                        fallbackJpeg = baos.toByteArray();
                        if (scaled != bmp && !scaled.isRecycled()) {
                            scaled.recycle();
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (!bmp.isRecycled()) {
                        bmp.recycle();
                    }
                }

                if (realCtx != null && (writtenToUri || (fallbackJpeg != null && fallbackJpeg.length > 512))) {
                    try {
                        Intent res = new Intent(XPOSED_CAPTURE_RESULT_BROADCAST);
                        res.setPackage(PACKAGE_NAME);
                        res.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                        res.putExtra(EXTRA_CAPTURE_REQ_ID, reqId);
                        res.putExtra(EXTRA_CAPTURE_SUCCESS, true);
                        res.putExtra(EXTRA_CAPTURE_METHOD, "Vector/Xposed 进程直绘");
                        if (!writtenToUri && fallbackJpeg != null) {
                            res.putExtra(EXTRA_CAPTURE_JPEG_BYTES, fallbackJpeg);
                        }
                        realCtx.sendBroadcast(res);
                    } catch (Throwable ignored) {
                    }
                }
            }, "BigBang-XpCapOut").start();
        } catch (Throwable e) {
            Log.w(TAG, "handleDirectScreenCapture failed: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private List<View> collectVisibleProcessRoots(View fallbackDecor) {
        List<View> out = new ArrayList<>();
        try {
            Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
            Method getInst = wmgCls.getDeclaredMethod("getInstance");
            getInst.setAccessible(true);
            Object wmg = getInst.invoke(null);
            Field mViewsField = wmgCls.getDeclaredField("mViews");
            mViewsField.setAccessible(true);
            Object raw = mViewsField.get(wmg);
            if (raw instanceof List) {
                List<?> list = (List<?>) raw;
                for (Object item : list) {
                    if (item instanceof View) {
                        View v = (View) item;
                        if (v.getWindowVisibility() == View.VISIBLE && v.getVisibility() == View.VISIBLE
                                && v.isAttachedToWindow() && v.getWidth() > 0 && v.getHeight() > 0) {
                            out.add(v);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (out.isEmpty() && fallbackDecor != null) {
            out.add(fallbackDecor);
        }
        return out;
    }

    // ==================== Vector / LSPosed In-Process Verified Direct Paste Engine ====================
    // Penetrates WeChat CustomTextView (cedit), MMEditText, WeWork, QQ, Alipay, Compose, Flutter,
    // WebView/X5, and custom anti-paste editors with zero clipboard race conditions & real verification!

    private void handleDirectPaste(String text, long reqId, String targetPkg, long expireAt) {
        if (TextUtils.isEmpty(text)) {
            return;
        }
        // Strict expiration barrier: if OS broadcast queue delayed this past the fallback boundary, drop it so double-paste is IMPOSSIBLE!
        if (expireAt > 0L && SystemClock.elapsedRealtime() > expireAt) {
            return;
        }
        Activity top = getCurrentActivity();
        View cachedLiveInput = mLastInputViewRef.get();
        boolean cachedLiveReady = cachedLiveInput != null
                && cachedLiveInput.isAttachedToWindow()
                && cachedLiveInput.isShown()
                && cachedLiveInput.isEnabled()
                && cachedLiveInput.getWindowVisibility() == View.VISIBLE;

        if ((top == null || top.isFinishing() || top.isDestroyed()) && !cachedLiveReady) {
            return;
        }
        String activityPkg = top != null ? top.getPackageName() : "";
        String effectiveHostPkg = !TextUtils.isEmpty(mHostPackageName) ? mHostPackageName : activityPkg;
        // Inside dkplugin.* (多开分身), host package is "dkplugin.sbr.vsg" while spoofed Activity pkg is "com.tencent.mm": match EITHER!
        if (!TextUtils.isEmpty(targetPkg)
                && !targetPkg.equals(effectiveHostPkg)
                && !targetPkg.equals(activityPkg)) {
            return;
        }
        View decor = (top != null && top.getWindow() != null) ? top.getWindow().getDecorView() : null;
        if ((decor == null || decor.getWindowVisibility() != View.VISIBLE) && !cachedLiveReady) {
            return;
        }
        // Multi-process guard (WeChat :tools / :appbrand0 / :push): if targetPkg is unspecified, require resumed Activity or live cached input
        if (TextUtils.isEmpty(targetPkg) && !cachedLiveReady && mResumedActivityRef.get() != top) {
            return;
        }

        // Process-wide reqId dedup guard (prevents double-execution even in multi-APK / Tinker apps)
        if (reqId > 0L) {
            synchronized (PASTE_DEDUP_LOCK) {
                if (reqId == sLastHandledPasteReqId) {
                    return;
                }
                sLastHandledPasteReqId = reqId;
            }
        }

        View target = resolveTargetInputView(top, decor);
        if (target == null) {
            return;
        }

        try {
            if (!target.isFocused() && target.isFocusable()) {
                target.requestFocus();
            }
        } catch (Throwable ignored) {
        }

        String method = injectTextIntoView(top, target, text);
        if (!TextUtils.isEmpty(method)) {
            Context realCtx = getRealHostContext(top != null ? top : target.getContext());
            // ACK Channel 0: cross-user loopback (always reaches USER 0, prevents fallback double paste in clones)
            LoopbackSignal.sendPasteAck(reqId, method);
            // ACK Channel 1: Direct AccessibilityManager IPC (crosses user 999 -> user 0 & bypasses dkplugin sandbox!)
            try {
                if (realCtx != null) {
                    AccessibilityManager am = (AccessibilityManager) realCtx.getSystemService(Context.ACCESSIBILITY_SERVICE);
                    if (am != null && am.isEnabled()) {
                        AccessibilityEvent aev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED);
                        aev.setPackageName(effectiveHostPkg);
                        aev.setClassName(SIGNAL_A11Y_IPC_CLASS);
                        String payload = SIGNAL_PASTE_ACK_PREFIX + reqId + "|" + method;
                        aev.setContentDescription(payload);
                        aev.getText().add(payload);
                        am.sendAccessibilityEvent(aev);
                    }
                }
            } catch (Throwable ignored) {
            }
            // ACK Channel 2: Foreground broadcast via real host Context
            try {
                if (realCtx != null) {
                    Intent ack = new Intent(VAULT_DIRECT_PASTE_ACK_BROADCAST);
                    ack.setPackage(PACKAGE_NAME);
                    ack.addFlags(Intent.FLAG_RECEIVER_FOREGROUND | Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                    ack.putExtra(EXTRA_PASTE_REQ_ID, reqId);
                    ack.putExtra(EXTRA_PASTE_SUCCESS, true);
                    ack.putExtra(EXTRA_PASTE_METHOD, method);
                    ack.putExtra(EXTRA_VAULT_PKG, effectiveHostPkg);
                    realCtx.sendBroadcast(ack);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private View resolveTargetInputView(Activity top, View decor) {
        // 1. Exact live input View captured when user tapped/double-tapped the input box (including Dialog/PopupWindow/dkplugin!)
        View cached = mLastInputViewRef.get();
        if (cached != null && cached.isAttachedToWindow() && cached.isShown() && cached.isEnabled()
                && cached.getWindowVisibility() == View.VISIBLE) {
            if (cached instanceof ViewGroup) {
                View inner = findEditableInTree(cached, false, 0);
                if (inner != null) return inner;
            }
            if (isEditableTargetView(cached)) {
                return cached;
            }
        }

        if (top == null) return null;

        // 2. Currently focused View in this Activity
        View focus = top.getCurrentFocus();
        if (focus != null && focus.isShown() && focus.isEnabled()) {
            if (focus instanceof ViewGroup) {
                View inner = findEditableInTree(focus, true, 0);
                if (inner == null) inner = findEditableInTree(focus, false, 0);
                if (inner != null) return inner;
            }
            if (isEditableTargetView(focus)) {
                return focus;
            }
        }

        if (decor == null) return null;

        // 3. Focused editable View anywhere in DecorView
        View focusedEditable = findEditableInTree(decor, true, 0);
        if (focusedEditable != null) {
            return focusedEditable;
        }

        // 4. Best visible editable View in DecorView (prefer bottom-half chat input box)
        return findBestVisibleEditable(decor);
    }

    private View findEditableInTree(View node, boolean requireFocused, int depth) {
        if (node == null || depth > 22 || !node.isShown()) return null;
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            for (int i = vg.getChildCount() - 1; i >= 0; i--) {
                View hit = findEditableInTree(vg.getChildAt(i), requireFocused, depth + 1);
                if (hit != null) return hit;
            }
        }
        if ((!requireFocused || node.isFocused()) && node.isEnabled() && isEditableTargetView(node)) {
            return node;
        }
        return null;
    }

    private View findBestVisibleEditable(View decor) {
        List<View> candidates = new ArrayList<>();
        collectEditableViews(decor, candidates, 0);
        if (candidates.isEmpty()) return null;
        if (candidates.size() == 1) return candidates.get(0);
        // Prefer focused, otherwise lower on screen (chat input boxes like WeChat/WeWork/QQ sit at bottom)
        View best = candidates.get(0);
        int bestScore = Integer.MIN_VALUE;
        int[] loc = new int[2];
        for (View v : candidates) {
            if (v.isFocused()) return v;
            v.getLocationOnScreen(loc);
            int score = loc[1];
            if (v instanceof EditText) score += 200;
            if (score > bestScore) {
                bestScore = score;
                best = v;
            }
        }
        return best;
    }

    private void collectEditableViews(View node, List<View> out, int depth) {
        if (node == null || depth > 22 || !node.isShown()) return;
        if (node.isEnabled() && isEditableTargetView(node)) {
            out.add(node);
        }
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectEditableViews(vg.getChildAt(i), out, depth + 1);
            }
        }
    }

    private boolean isEditableTargetView(View v) {
        if (v == null || !v.isEnabled()) return false;
        if (v instanceof EditText) return true;
        String cls = v.getClass().getName();
        String lower = cls.toLowerCase(Locale.US);
        if (cls.contains("CustomTextView") || cls.contains("MMFlexEdit") || cls.contains("PasterEdit")
                || cls.contains("MMEditText") || cls.contains("ChatEdit") || lower.contains("cedit")
                || lower.contains("edittext") || lower.contains("password") || lower.contains("passwd")
                || lower.contains("pwdinput") || lower.contains("pwdedit") || lower.contains("safeedit")) {
            return true;
        }
        try {
            if (v.onCheckIsTextEditor()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return v.isFocused() && isAsyncInputView(v);
    }

    private boolean isAsyncInputView(View v) {
        if (v == null) return false;
        String lower = v.getClass().getName().toLowerCase(Locale.US);
        return lower.contains("webview") || lower.contains("flutter")
                || lower.contains("compose") || lower.contains("x5") || lower.contains("tbs");
    }

    private String injectTextIntoView(Activity top, View target, String text) {
        // Strategy 1: Native android.widget.EditText (MMEditText, WeWork, QQ, Alipay, standard inputs)
        if (target instanceof EditText) {
            try {
                EditText et = (EditText) target;
                Editable editable = et.getText();
                if (editable != null && insertIntoEditableVerified(editable, text, target)) {
                    return "EditText直写";
                }
            } catch (Throwable ignored) {
            }
        }

        // Strategy 2: Custom TextView forks (WeChat cedit.edit.CustomTextView / MMCustomEditText) via getEditableText()/getText()
        try {
            Editable ed = extractEditableViaMethods(target);
            if (ed != null && insertIntoEditableVerified(ed, text, target)) {
                try {
                    target.invalidate();
                } catch (Throwable ignored) {
                }
                return "CustomEditable直写";
            }
        } catch (Throwable ignored) {
        }

        // Strategy 3: Un-obfuscatable Android Framework View.onCreateInputConnection(EditorInfo) -> commitText(text, 1)
        // Penetrates ProGuard-obfuscated WeChat CustomTextView, Jetpack Compose, Flutter, WebView/X5, MiniPrograms!
        try {
            if (injectViaInputConnection(target, text)) {
                return "InputConnection直写";
            }
            View focus = top != null ? top.getCurrentFocus() : null;
            if (focus != null && focus != target && injectViaInputConnection(focus, text)) {
                return "InputConnection直写";
            }
        } catch (Throwable ignored) {
        }

        // Strategy 4: ProGuard-proof Editable backing-field scan on custom View subclasses
        try {
            Editable fieldEd = findEditableField(target);
            if (fieldEd != null && insertIntoEditableVerified(fieldEd, text, target)) {
                try {
                    target.invalidate();
                    target.requestLayout();
                } catch (Throwable ignored) {
                }
                return "Editable字段直写";
            }
        } catch (Throwable ignored) {
        }

        // Strategy 5: Reflected append(CharSequence) / setText(CharSequence) fallback for non-Editable custom inputs
        try {
            if (injectViaSetOrAppend(target, text)) {
                return "SetText直写";
            }
        } catch (Throwable ignored) {
        }

        return null;
    }

    private boolean insertIntoEditableVerified(Editable editable, String text, View hostView) {
        if (editable == null || TextUtils.isEmpty(text)) return false;
        String beforeStr = editable.toString();
        int lenBefore = editable.length();
        int selStart = Selection.getSelectionStart(editable);
        int selEnd = Selection.getSelectionEnd(editable);
        if (selStart < 0 || selEnd < 0) {
            int[] hostSel = readSelectionFromView(hostView);
            if (hostSel != null) {
                selStart = hostSel[0];
                selEnd = hostSel[1];
            }
        }
        if (selStart < 0 || selEnd < 0) {
            selStart = lenBefore;
            selEnd = lenBefore;
        }
        int start = Math.max(0, Math.min(selStart, lenBefore));
        int end = Math.max(0, Math.min(selEnd, lenBefore));
        if (start > end) {
            int tmp = start;
            start = end;
            end = tmp;
        }
        String replacedSlice = (start < end && end <= beforeStr.length()) ? beforeStr.substring(start, end) : "";

        try {
            BaseInputConnection.removeComposingSpans(editable);
        } catch (Throwable ignored) {
        }
        try {
            if (Selection.getSelectionStart(editable) < 0) {
                Selection.setSelection(editable, start, end);
            }
        } catch (Throwable ignored) {
        }

        editable.replace(start, end, text);
        int newCursor = Math.min(editable.length(), start + text.length());
        try {
            Selection.setSelection(editable, newCursor);
        } catch (Throwable ignored) {
        }
        applyViewSelection(hostView, newCursor);

        String afterStr = editable.toString();
        if (!TextUtils.equals(beforeStr, afterStr) || TextUtils.equals(replacedSlice, text)) {
            return true;
        }

        // Anti-paste InputFilter bypass: some password/bank EditTexts reject bulk inserts (source.length() > 1)!
        // Retrying character-by-character sends length=1 edits that pass single-keystroke InputFilters cleanly!
        if (text.length() > 1 && text.length() <= 64) {
            int cur = Math.max(0, Math.min(start, editable.length()));
            if (end > start && end <= editable.length()) {
                try {
                    editable.delete(start, end);
                    cur = Math.min(start, editable.length());
                } catch (Throwable ignored) {
                }
            }
            for (int i = 0; i < text.length(); i++) {
                int beforeCharLen = editable.length();
                int safeCur = Math.max(0, Math.min(cur, beforeCharLen));
                editable.insert(safeCur, String.valueOf(text.charAt(i)));
                if (editable.length() > beforeCharLen) {
                    cur = safeCur + (editable.length() - beforeCharLen);
                } else {
                    cur = Math.min(safeCur + 1, editable.length());
                }
            }
            int finalCursor = Math.min(editable.length(), cur);
            try {
                Selection.setSelection(editable, finalCursor);
            } catch (Throwable ignored) {
            }
            applyViewSelection(hostView, finalCursor);
            return !TextUtils.equals(beforeStr, editable.toString());
        }
        return false;
    }

    private int[] readSelectionFromView(View v) {
        if (v == null) return null;
        try {
            Object s = invokeZeroArg(v, "getSelectionStart");
            Object e = invokeZeroArg(v, "getSelectionEnd");
            if (s instanceof Integer && e instanceof Integer) {
                int si = (Integer) s;
                int ei = (Integer) e;
                if (si >= 0 && ei >= 0) {
                    return new int[]{si, ei};
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void applyViewSelection(View v, int cursor) {
        if (v == null || cursor < 0) return;
        try {
            if (v instanceof EditText) {
                EditText et = (EditText) v;
                et.setSelection(Math.min(cursor, et.length()));
                return;
            }
            Method m = findMethod(v.getClass(), "setSelection", int.class);
            if (m != null) {
                m.setAccessible(true);
                m.invoke(v, cursor);
            }
        } catch (Throwable ignored) {
        }
    }

    private Editable extractEditableViaMethods(View target) {
        Object res = invokeZeroArg(target, "getEditableText");
        if (res instanceof Editable) {
            return (Editable) res;
        }
        res = invokeZeroArg(target, "getText");
        if (res instanceof Editable) {
            return (Editable) res;
        }
        return null;
    }

    private boolean injectViaInputConnection(View target, String text) {
        if (target == null || TextUtils.isEmpty(text)) return false;
        EditorInfo ei = new EditorInfo();
        InputConnection ic = target.onCreateInputConnection(ei);
        if (ic == null) return false;

        boolean asyncEngine = isAsyncInputView(target);
        String beforeViewText = readTextFromView(target);
        CharSequence beforeCursor = safeGetTextBeforeCursor(ic, 24);

        boolean committed = false;
        try {
            ic.beginBatchEdit();
        } catch (Throwable ignored) {
        }
        try {
            committed = ic.commitText(text, 1);
        } finally {
            try {
                ic.endBatchEdit();
            } catch (Throwable ignored) {
            }
        }

        if (asyncEngine) {
            return committed;
        }

        String afterViewText = readTextFromView(target);
        if (beforeViewText != null && afterViewText != null && !TextUtils.equals(beforeViewText, afterViewText)) {
            return true;
        }
        CharSequence afterCursor = safeGetTextBeforeCursor(ic, Math.min(32, text.length() + 4));
        if (afterCursor != null && afterCursor.length() > 0) {
            String tail = text.length() <= 8 ? text : text.substring(text.length() - 8);
            if (afterCursor.toString().contains(tail)) {
                return true;
            }
            if (beforeCursor != null && !TextUtils.equals(beforeCursor, afterCursor)) {
                return true;
            }
        }
        // If bulk commitText was rejected by a length>1 anti-paste filter, retry char-by-char!
        if (text.length() > 1 && text.length() <= 64
                && ((beforeViewText != null && afterViewText != null && TextUtils.equals(beforeViewText, afterViewText))
                || (beforeCursor != null && afterCursor != null && TextUtils.equals(beforeCursor, afterCursor)))) {
            for (int i = 0; i < text.length(); i++) {
                try {
                    ic.commitText(String.valueOf(text.charAt(i)), 1);
                } catch (Throwable ignored) {
                }
            }
            String afterCharView = readTextFromView(target);
            if (beforeViewText != null && afterCharView != null && !TextUtils.equals(beforeViewText, afterCharView)) {
                return true;
            }
            CharSequence afterCharCursor = safeGetTextBeforeCursor(ic, Math.min(32, text.length() + 4));
            if (afterCharCursor != null && beforeCursor != null && !TextUtils.equals(beforeCursor, afterCharCursor)) {
                return true;
            }
            return false;
        }
        // If we could synchronously observe before & after text and NOTHING changed, reject false positive!
        if (beforeViewText != null && afterViewText != null && TextUtils.equals(beforeViewText, afterViewText)) {
            return false;
        }
        if (beforeCursor != null && afterCursor != null && TextUtils.equals(beforeCursor, afterCursor)) {
            return false;
        }
        return committed;
    }

    private CharSequence safeGetTextBeforeCursor(InputConnection ic, int n) {
        try {
            return ic.getTextBeforeCursor(n, 0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Editable findEditableField(View target) {
        Class<?> cls = target.getClass();
        while (cls != null && cls != View.class && cls != Object.class) {
            try {
                Field[] fields = cls.getDeclaredFields();
                for (Field f : fields) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    String name = f.getName().toLowerCase(Locale.US);
                    if (name.contains("hint") || name.contains("transformed")
                            || name.contains("layout") || name.contains("marquee")) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object val = f.get(target);
                    if (val instanceof Editable) {
                        return (Editable) val;
                    }
                }
            } catch (Throwable ignored) {
            }
            cls = cls.getSuperclass();
        }
        return null;
    }

    private boolean injectViaSetOrAppend(View target, String text) {
        String before = readTextFromView(target);
        Method append = findMethod(target.getClass(), "append", CharSequence.class);
        if (append != null) {
            try {
                append.setAccessible(true);
                append.invoke(target, text);
                String after = readTextFromView(target);
                if (after != null && !TextUtils.equals(before, after)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        Method setText = findMethod(target.getClass(), "setText", CharSequence.class);
        if (setText != null) {
            try {
                String existing = before == null ? "" : before;
                String merged = existing + text;
                setText.setAccessible(true);
                setText.invoke(target, merged);
                applyViewSelection(target, merged.length());
                String after = readTextFromView(target);
                if (after != null && !TextUtils.equals(before, after)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private String readTextFromView(View target) {
        if (target == null) return null;
        try {
            Object t = invokeZeroArg(target, "getText");
            if (t instanceof CharSequence) {
                return t.toString();
            }
            Object et = invokeZeroArg(target, "getEditableText");
            if (et instanceof CharSequence) {
                return et.toString();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private Object invokeZeroArg(Object target, String name) {
        if (target == null) return null;
        try {
            Method m = findMethod(target.getClass(), name);
            if (m != null) {
                m.setAccessible(true);
                return m.invoke(target);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private Method findMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (Throwable ignored) {
        }
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                return cur.getDeclaredMethod(name, params);
            } catch (Throwable ignored) {
            }
            cur = cur.getSuperclass();
        }
        return null;
    }
}
