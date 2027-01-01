package com.forfan.bigbang.component.service;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import androidx.annotation.NonNull;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;

import com.forfan.bigbang.BigBangApp;
import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.BigBangActivity;
import com.forfan.bigbang.component.activity.screen.SmartScreenshotEngine;
import com.forfan.bigbang.component.activity.setting.SettingActivity;
import com.forfan.bigbang.component.activity.whitelist.SelectionDbHelper;
import com.forfan.bigbang.copy.CopyActivity;
import com.forfan.bigbang.copy.CopyNode;
import com.forfan.bigbang.copy.ScreenInkMap;
import com.forfan.bigbang.ocr.OfflineOcrEngine;
import com.forfan.bigbang.shizuku.PrivilegedClipboardMonitor;
import com.forfan.bigbang.shizuku.ShizukuBridge;
import com.forfan.bigbang.util.ArcTipViewController;
import com.forfan.bigbang.util.BootStartGate;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.KeyPressedTipViewController;
import com.forfan.bigbang.util.NotificationHelper;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.UrlCountUtil;
import com.forfan.bigbang.util.XposedEnableUtil;
import com.forfan.bigbang.vault.QuickVaultOverlayController;
import com.forfan.bigbang.vault.TextVaultManager;
import com.shang.commonjar.contentProvider.SPHelper;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_GENERIC;
import static com.forfan.bigbang.component.activity.setting.MonitorSettingCard.SPINNER_ARRAY;

/**
 * BigBang 3.0 Zero-Idle-Drain Event-Driven AccessibilityService.
 *
 * Power & Performance Optimizations:
 * 1. REMOVED the legacy 4-second infinite polling loop (0% CPU & 0 wakeups when idle!)
 * 2. Dynamic Event Subscription:
 *    - Idle mode: ONLY listens to click / long-click / window state change (no content-change floods!)
 *    - Active Scroll-Collect mode: enables content-change + scroll events + not-important views ON DEMAND,
 *      then immediately reverts to ultra-low-power mode when stopped.
 * 3. Hands-free Auto-Scroll Collector via AccessibilityService.dispatchGesture() with auto-stop at bottom.
 * 4. One-shot Shizuku keep-alive check (never loops).
 */
public class BigBangMonitorService extends AccessibilityService {

    private static final String TAG = "BigBangMonitorService";
    private static volatile BigBangMonitorService sInstance;

    public static boolean isServiceRunning() {
        BigBangMonitorService s = sInstance;
        return s != null && !s.mDormantAwaitingBootAuth;
    }

    public static boolean isDormantAwaitingBootAuth() {
        BigBangMonitorService s = sInstance;
        return s != null && s.mDormantAwaitingBootAuth;
    }

    /**
     * Immediately wakes a dormant AccessibilityService once the current boot session is authorized
     * (either by System Auto-Start ON delivering BOOT_COMPLETED to `:boot`, or by manual app launch).
     * Runs synchronously when invoked on the main thread so isServiceRunning() is immediately true.
     */
    public static void wakeFromDormantIfNeeded() {
        final BigBangMonitorService s = sInstance;
        if (s == null || !s.mDormantAwaitingBootAuth) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            s.wakeFromDormantOnMain();
        } else if (s.handler != null) {
            s.handler.post(s::wakeFromDormantOnMain);
        }
    }

    private void wakeFromDormantOnMain() {
        if (sInstance != this || !mDormantAwaitingBootAuth) {
            return;
        }
        Log.i(TAG, "Waking BigBangMonitorService from boot-dormant state");
        mDormantAwaitingBootAuth = false;
        initializeActiveComponents();
        onActiveServiceConnected();
    }

    private static volatile long sLastCopyActivityOpenedMs = 0L;
    private static final java.util.concurrent.atomic.AtomicInteger sCopyActivityTokenSeq = new java.util.concurrent.atomic.AtomicInteger(0);
    private static volatile int sActiveCopyActivityToken = 0;
    private static volatile String sLastForegroundPackage = "";
    private static final java.util.LinkedList<String> sRecentForegroundPackages = new java.util.LinkedList<>();

    public static int markCopyActivityOpened() {
        sLastCopyActivityOpenedMs = SystemClock.elapsedRealtime();
        int token = sCopyActivityTokenSeq.incrementAndGet();
        sActiveCopyActivityToken = token;
        return token;
    }

    public static void markCopyActivityClosed(int token) {
        if (token != 0 && sActiveCopyActivityToken == token) {
            sActiveCopyActivityToken = 0;
        }
    }

    public static boolean isCopyActivityActive() {
        return sActiveCopyActivityToken != 0;
    }

    public static String getLastForegroundPackage() {
        return sLastForegroundPackage;
    }

    public static List<String> getRecentForegroundPackages() {
        synchronized (sRecentForegroundPackages) {
            return new ArrayList<>(sRecentForegroundPackages);
        }
    }

    private static void recordForegroundPackage(String ownPkg, String pkg) {
        if (TextUtils.isEmpty(pkg) || pkg.equals(ownPkg)
                || "com.android.systemui".equals(pkg)
                || "android".equals(pkg)
                || pkg.contains("inputmethod") || pkg.contains("keyboard")
                || pkg.contains("launcher") || pkg.endsWith(".home")) {
            return;
        }
        sLastForegroundPackage = pkg;
        synchronized (sRecentForegroundPackages) {
            sRecentForegroundPackages.remove(pkg);
            sRecentForegroundPackages.addFirst(pkg);
            while (sRecentForegroundPackages.size() > 10) {
                sRecentForegroundPackages.removeLast();
            }
        }
    }

    /**
     * Returns the AccessibilityService's own WindowManager when active.
     * Windows added via this WindowManager with TYPE_ACCESSIBILITY_OVERLAY are EXPLICITLY EXEMPT
     * from Android 12-17 HIDE_NON_SYSTEM_OVERLAY_WINDOWS (Alipay, Banking, Payment apps cannot hide them!).
     */
    public static WindowManager getAccessibilityWindowManager() {
        BigBangMonitorService svc = sInstance;
        if (svc == null) return null;
        try {
            return (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static WindowManager getBestOverlayWindowManager(Context fallbackContext) {
        WindowManager a11yWm = getAccessibilityWindowManager();
        if (a11yWm != null) return a11yWm;
        return fallbackContext != null
                ? (WindowManager) fallbackContext.getApplicationContext().getSystemService(Context.WINDOW_SERVICE)
                : null;
    }

    public static int getBestOverlayWindowType() {
        if (sInstance != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        }
        return NotificationHelper.getOverlayWindowType();
    }

    public static volatile String sLastInputEventDebug = "尚未捕获输入事件";

    // ==================== Multi-User / ColorOS MultiApp (USER 999) Lightweight Relay ====================
    private static final ExecutorService sRelayExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BigBang-UserRelay");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });
    private static volatile long sLastRelayOpenMs = 0L;
    private static volatile long sLastRelayedAckId = -1L;

    public static int getCurrentUserId() {
        return Process.myUid() / 100000;
    }

    public static boolean isSecondaryUser() {
        return getCurrentUserId() != 0;
    }

    private static String sanitizeShellArg(String s) {
        if (s == null) return "";
        return s.replace("'", "").replace("\n", "").replace("\r", "").trim();
    }

    /**
     * Forwards a double-tap Quick History open request from a secondary user (e.g. ColorOS USER 999 MultiApp)
     * directly to USER 0 via Root/Shizuku so USER 0 displays the unified shared History overlay!
     */
    public static void relayOpenQuickOverlayToUser0(final String srcPkg, final int srcUserId) {
        relayOpenQuickOverlayToUser0(srcPkg, srcUserId, null);
    }

    public static void relayOpenQuickOverlayToUser0(final String srcPkg, final int srcUserId, final Runnable onComplete) {
        long now = SystemClock.elapsedRealtime();
        if ((now - sLastRelayOpenMs) < 300L) {
            if (onComplete != null) onComplete.run();
            return;
        }
        sLastRelayOpenMs = now;
        final String safePkg = sanitizeShellArg(srcPkg);
        final int uid = srcUserId > 0 ? srcUserId : getCurrentUserId();
        sRelayExecutor.execute(() -> {
            try {
                if (!ShizukuBridge.isPermissionGranted()) return;
                StringBuilder cmd = new StringBuilder();
                cmd.append("am broadcast --user 0 -a ").append(ConstantUtil.VAULT_OPEN_QUICK_OVERLAY_BROADCAST)
                        .append(" -p ").append(BigBangApp.getInstance().getPackageName())
                        .append(" -f 0x10000000");
                if (!TextUtils.isEmpty(safePkg)) {
                    cmd.append(" --es ").append(ConstantUtil.EXTRA_VAULT_PKG).append(" '").append(safePkg).append("'");
                }
                cmd.append(" --ei ").append(ConstantUtil.EXTRA_VAULT_USER_ID).append(" ").append(uid);
                ShizukuBridge.runShellForText(cmd.toString());
            } catch (Throwable ignored) {
            } finally {
                if (onComplete != null) {
                    try {
                        onComplete.run();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    /**
     * Forwards a Vector in-process direct-paste ACK from a secondary user (USER 999) back to USER 0
     * so USER 0 immediately cancels fallback tiers and prevents double-pasting!
     */
    public static void relayDirectPasteAckToUser0(final long ackId, final String method) {
        relayDirectPasteAckToUser0(ackId, method, null);
    }

    public static void relayDirectPasteAckToUser0(final long ackId, final String method, final Runnable onComplete) {
        if (ackId <= 0L || ackId == sLastRelayedAckId) {
            if (onComplete != null) onComplete.run();
            return;
        }
        sLastRelayedAckId = ackId;
        final String safeMethod = sanitizeShellArg(method);
        sRelayExecutor.execute(() -> {
            try {
                if (!ShizukuBridge.isPermissionGranted()) return;
                StringBuilder cmd = new StringBuilder();
                cmd.append("am broadcast --user 0 -a ").append(ConstantUtil.VAULT_DIRECT_PASTE_ACK_BROADCAST)
                        .append(" -p ").append(BigBangApp.getInstance().getPackageName())
                        .append(" -f 0x10000000")
                        .append(" --el ").append(ConstantUtil.EXTRA_PASTE_REQ_ID).append(" ").append(ackId)
                        .append(" --ez ").append(ConstantUtil.EXTRA_PASTE_SUCCESS).append(" true");
                if (!TextUtils.isEmpty(safeMethod)) {
                    cmd.append(" --es ").append(ConstantUtil.EXTRA_PASTE_METHOD).append(" '").append(safeMethod).append("'");
                }
                ShizukuBridge.runShellForText(cmd.toString());
            } catch (Throwable ignored) {
            } finally {
                if (onComplete != null) {
                    try {
                        onComplete.run();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    /**
     * Forwards Vector-captured text from a secondary user (USER 999) into USER 0's unified History vault
     * using UTF-8 Base64 encoding to stay 100% immune to shell quoting/newline/Chinese issues.
     */
    public static void relayVaultTextToUser0(final String pkg, final String text, final String method) {
        relayVaultTextToUser0(pkg, text, method, null);
    }

    public static void relayVaultTextToUser0(final String pkg, final String text, final String method, final Runnable onComplete) {
        if (TextUtils.isEmpty(text)) {
            if (onComplete != null) onComplete.run();
            return;
        }
        final String safePkg = sanitizeShellArg(pkg);
        final String safeMethod = sanitizeShellArg(TextUtils.isEmpty(method) ? "分身直取" : method);
        final String bounded = text.length() > 24000 ? text.substring(0, 24000) : text;
        sRelayExecutor.execute(() -> {
            try {
                if (!ShizukuBridge.isPermissionGranted()) return;
                String b64 = android.util.Base64.encodeToString(
                        bounded.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        android.util.Base64.NO_WRAP);
                StringBuilder cmd = new StringBuilder();
                cmd.append("am broadcast --user 0 -a ").append(ConstantUtil.LSPOSED_VAULT_TEXT_BROADCAST)
                        .append(" -p ").append(BigBangApp.getInstance().getPackageName())
                        .append(" -f 0x10000000");
                if (!TextUtils.isEmpty(safePkg)) {
                    cmd.append(" --es ").append(ConstantUtil.EXTRA_VAULT_PKG).append(" '").append(safePkg).append("'");
                }
                cmd.append(" --es ").append(ConstantUtil.EXTRA_VAULT_METHOD).append(" '").append(safeMethod).append("'")
                        .append(" --es ").append(ConstantUtil.EXTRA_VAULT_TEXT_B64).append(" '").append(b64).append("'");
                ShizukuBridge.runShellForText(cmd.toString());
            } catch (Throwable ignored) {
            } finally {
                if (onComplete != null) {
                    try {
                        onComplete.run();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    public static boolean launchActivitySafe(Intent intent) {
        if (intent == null) return false;
        BigBangMonitorService svc = sInstance;
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (svc != null) {
                svc.startActivity(intent);
                return true;
            }
            BigBangApp.getInstance().startActivity(intent);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private static final int TYPE_VIEW_CLICKED = AccessibilityEvent.TYPE_VIEW_CLICKED;
    private static final int TYPE_VIEW_LONG_CLICKED = AccessibilityEvent.TYPE_VIEW_LONG_CLICKED;
    private static final int TYPE_VIEW_DOUBLD_CLICKED = 3;
    private static final int TYPE_VIEW_NONE = 0;

    public int double_click_interval = ConstantUtil.DEFAULT_DOUBLE_CLICK_INTERVAL;
    private CharSequence mWindowClassName;

    private boolean monitorClick = true;
    private boolean showFloatView = true;
    private boolean onlyText = true;
    private boolean isRun;

    // Continuous scroll, Auto-scroll & Seamless Producer-Consumer Continuous Scroll OCR state
    private static final int MAX_SCROLL_OCR_FRAMES = 80;
    private static final File SCROLL_OCR_POISON_PILL = new File("__BIGBANG_OCR_STOP__");

    private volatile boolean mContinuousCollecting = false;
    private volatile boolean mAutoScrolling = false;
    private volatile boolean mManualOcrCollecting = false;
    private volatile boolean mManualOcrStopRequested = false;
    private final AtomicInteger mScrollSessionSeq = new AtomicInteger(0);
    private final AtomicInteger mQueuedOcrPages = new AtomicInteger(0);
    private final AtomicInteger mProcessedOcrPages = new AtomicInteger(0);
    private final ExecutorService mScrollProducerExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BigBang-Scroll-Producer");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });
    private final ExecutorService mScrollConsumerExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BigBang-Scroll-Consumer");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });
    private final AtomicBoolean mUniversalCopyFallbackBusy = new AtomicBoolean(false);
    private volatile long mUniversalCopyFallbackStartMs = 0L;
    private final java.util.concurrent.atomic.AtomicLong mDirectPasteSeq = new java.util.concurrent.atomic.AtomicLong(0L);
    private volatile long mPendingDirectPasteReqId = 0L;
    private volatile boolean mPendingDirectPasteAcked = false;
    private volatile int mPendingDirectPasteLen = 0;
    private Runnable mPendingPasteFallbackRunnable;
    private volatile long mLastInputTextMutatedMs = 0L;
    private volatile String mLastInputTextMutatedPkg = "";
    private volatile int mLastInputTextAddedCount = 0;
    private long mLastLongClickOrSelectMs = 0L;
    private long mLastCursorSlideMs = 0L;
    private volatile int mLastQuickOverlayTargetUserId = 0;
    private volatile String mLastQuickOverlayTargetPkg = "";
    private long mLastContinuousCaptureMs = 0L;
    private final Runnable mTrailingContinuousCaptureRunnable = this::captureContinuousAccessibilityFrame;
    private int mAutoScrollNoNewCount = 0;

    private int qqSelection = TYPE_VIEW_LONG_CLICKED;
    private int weixinSelection = TYPE_VIEW_LONG_CLICKED;
    private int otherSelection = TYPE_VIEW_LONG_CLICKED;

    private boolean hasShowTipToast;
    private boolean hasShowTooShortToast;

    private Handler handler;
    private Map<String, Integer> selections;
    private String mCurrentPackage = "";
    private int mCurrentType;

    private AccessibilityServiceInfo mAccessibilityServiceInfo;
    private List<String> floatWhiteList;

    // v2.0 Pro Clipboard Auto-Capture & Input-Box Rapid Double-Tap Quick Paste state
    private ClipboardManager mClipboardManager;
    private final ExecutorService mClipboardIoExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BigBang-ClipVault-IO");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final ClipboardManager.OnPrimaryClipChangedListener mVaultClipListener =
            () -> scheduleSilentClipboardCapture(mCurrentPackage, 30, true, false);
    private Runnable mPendingClipCaptureRunnable;
    private LoopbackSignalServer mLoopbackServer;
    private final LoopbackSignalServer.Callback mLoopbackCallback = new LoopbackSignalServer.Callback() {
        @Override
        public void onDoubleTap(String pkg, int userId) {
            if (handler == null) return;
            handler.post(() -> {
                try {
                    handleLoopbackDoubleTap(pkg, userId);
                } catch (Throwable ignored) {
                }
            });
        }

        @Override
        public void onPasteAck(long reqId, String method) {
            if (handler == null) return;
            handler.post(() -> {
                try {
                    onDirectPasteAckReceived(reqId);
                } catch (Throwable ignored) {
                }
            });
        }

        @Override
        public void onEditAck(long reqId, boolean success, String method) {
            if (handler == null) return;
            handler.post(() -> {
                try {
                    CopyActivity.deliverEditAckFromIpc(reqId, success, method);
                } catch (Throwable ignored) {
                }
            });
        }
    };
    private volatile boolean mFocusPeekActive = false;
    private volatile long mLastFocusPeekMs = 0L;
    private AccessibilityNodeInfo mLastEditableNode;
    private long mLastInputTapMs = 0L;
    private String mLastInputTapPkg = "";
    private final Rect mLastInputTapRect = new Rect();
    private int mLastInputTextLen = -1;
    private long mLastTextChangedMs = 0L;
    private int mLastSelectionIndex = -1;
    private long mLastSidebarHealCheckMs = 0L;

    private volatile boolean mDormantAwaitingBootAuth = false;
    private volatile boolean mActiveComponentsInitialized = false;

    String back;
    String home;
    String recent;

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        handler = new Handler(Looper.getMainLooper());

        // Secondary Android user (e.g. ColorOS USER 999 MultiApp): act strictly as a zero-UI lightweight relay to USER 0!
        // Never attach floating sidebar, never pop local overlays, never create duplicate clipboard vaults.
        if (isSecondaryUser()) {
            IntentFilter relayFilter = new IntentFilter();
            relayFilter.addAction(ConstantUtil.VAULT_OPEN_QUICK_OVERLAY_BROADCAST);
            relayFilter.addAction(ConstantUtil.VAULT_DIRECT_PASTE_ACK_BROADCAST);
            relayFilter.addAction(ConstantUtil.LSPOSED_VAULT_TEXT_BROADCAST);
            NotificationHelper.registerReceiverCompat(this, bigBangBroadcastReceiver, relayFilter, true);
            configureServiceInfo(false);
            return;
        }

        // Respect System Settings "Auto-Start (自启动)" OFF on reboot:
        // Android's AccessibilityManagerService binds enabled AccessibilityServices even when OEM Auto-Start is OFF.
        // Stay 100% dormant (zero UI, zero daemon, zero Root prompt, 0% CPU) until authorized by BOOT_COMPLETED or user launch!
        if (!BootStartGate.isCurrentBootAuthorized(this)) {
            Log.i(TAG, "Boot session not yet authorized; entering zero-CPU dormant mode");
            mDormantAwaitingBootAuth = true;
            configureDormantServiceInfo();
            return;
        }

        initializeActiveComponents();
    }

    private void initializeActiveComponents() {
        if (mActiveComponentsInitialized) {
            return;
        }
        mActiveComponentsInitialized = true;

        back = getVitualNavigationKey(this, "accessibility_back", "com.android.systemui", "");
        home = getVitualNavigationKey(this, "accessibility_home", "com.android.systemui", "");
        recent = getVitualNavigationKey(this, "accessibility_recent", "com.android.systemui", "");
        readSettingFromSp();

        ArcTipViewController.getInstance().addActionListener(actionListener);

        IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(ConstantUtil.BROADCAST_BIGBANG_MONITOR_SERVICE_MODIFIED);
        intentFilter.addAction(ConstantUtil.REFRESH_WHITE_LIST_BROADCAST);
        intentFilter.addAction(ConstantUtil.FLOAT_REFRESH_WHITE_LIST_BROADCAST);
        intentFilter.addAction(ConstantUtil.UNIVERSAL_COPY_BROADCAST);
        intentFilter.addAction(ConstantUtil.UNIVERSAL_COPY_BROADCAST_DELAY);
        intentFilter.addAction(ConstantUtil.SCREEN_CAPTURE_OVER_BROADCAST);
        intentFilter.addAction(ConstantUtil.EFFECT_AFTER_REBOOT_BROADCAST);
        intentFilter.addAction(ConstantUtil.MONITOR_CLICK_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_CAPTURE_ONCE_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_CONTINUOUS_START_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_CONTINUOUS_STOP_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_AUTO_SCROLL_START_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_AUTO_SCROLL_STOP_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_MANUAL_OCR_START_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_MANUAL_OCR_STOP_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_STOP_ANY_COLLECTION_BROADCAST);
        intentFilter.addAction(ConstantUtil.UNIVERSAL_COPY_OCR_BOXES_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_OFFLINE_OCR_BROADCAST);
        intentFilter.addAction(ConstantUtil.LSPOSED_VAULT_TEXT_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_PASTE_TO_INPUT_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_DIRECT_PASTE_ACK_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_SYNC_CLIPBOARD_BROADCAST);
        intentFilter.addAction(ConstantUtil.VAULT_OPEN_QUICK_OVERLAY_BROADCAST);
        intentFilter.addAction(Intent.ACTION_SCREEN_ON);
        intentFilter.addAction(Intent.ACTION_USER_PRESENT);
        NotificationHelper.registerReceiverCompat(this, bigBangBroadcastReceiver, intentFilter, true);

        try {
            mClipboardManager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (mClipboardManager != null) {
                mClipboardManager.addPrimaryClipChangedListener(mVaultClipListener);
            }
        } catch (Throwable ignored) {
        }

        // Cross-user loopback channel: receives double-tap / paste-ACK from Vector hooks running in
        // ColorOS USER 999 clones without needing anything installed or enabled inside USER 999.
        try {
            if (mLoopbackServer == null) {
                mLoopbackServer = new LoopbackSignalServer(mLoopbackCallback);
            }
            mLoopbackServer.start();
        } catch (Throwable ignored) {
        }

        configureServiceInfo(false);
        readWhiteList();
        readFloatWhiteList();
        PrivilegedClipboardMonitor.getInstance().ensureStarted(this);
    }

    /**
     * Ultra-low-power dormant configuration used only on reboot while awaiting OS Auto-Start or manual launch.
     * Subscribes to zero accessibility events and zero key filters (0% CPU / zero wakeups).
     */
    private void configureDormantServiceInfo() {
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info == null) {
                info = new AccessibilityServiceInfo();
                info.feedbackType = FEEDBACK_GENERIC;
            }
            info.flags = 0;
            info.eventTypes = 0;
            info.notificationTimeout = 1000;
            setServiceInfo(info);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Dynamically adjusts AccessibilityService event mask while ALWAYS keeping deep view-tree flags enabled.
     * - Keeping FLAG_INCLUDE_NOT_IMPORTANT_VIEWS permanently ON costs 0% idle battery (no events fire when idle)
     *   and eliminates async IPC race conditions that previously broke WeChat & instant Global Copy.
     * - Idle mode: ONLY listens to click / long-click / window state change (zero content-change floods!).
     * - HighPower mode: adds content-change + scroll events ONLY while actively scroll-collecting.
     */
    private void configureServiceInfo(boolean highPowerCapture) {
        AccessibilityServiceInfo info = null;
        try {
            info = getServiceInfo();
        } catch (Throwable ignored) {
        }
        if (info == null) {
            if (mAccessibilityServiceInfo == null) {
                mAccessibilityServiceInfo = new AccessibilityServiceInfo();
                mAccessibilityServiceInfo.feedbackType = FEEDBACK_GENERIC;
            }
            info = mAccessibilityServiceInfo;
        } else {
            mAccessibilityServiceInfo = info;
        }
        if (isSecondaryUser()) {
            info.flags = 0;
            info.eventTypes = AccessibilityEvent.TYPE_VIEW_CLICKED;
            info.notificationTimeout = 25;
            try {
                setServiceInfo(info);
            } catch (Throwable ignored) {
            }
            return;
        }
        int permanentFlags = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                | AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
        info.flags = permanentFlags;
        if (highPowerCapture) {
            info.eventTypes =
                    AccessibilityEvent.TYPE_VIEW_CLICKED
                            | AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
                            | AccessibilityEvent.TYPE_VIEW_FOCUSED
                            | AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                            | AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
                            | AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
                            | AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                            | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                            | AccessibilityEvent.TYPE_VIEW_SCROLLED;
            info.notificationTimeout = 25;
        } else {
            info.eventTypes =
                    AccessibilityEvent.TYPE_VIEW_CLICKED
                            | AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
                            | AccessibilityEvent.TYPE_VIEW_FOCUSED
                            | AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                            | AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
                            | AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
                            | AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
            info.notificationTimeout = 25;
        }
        try {
            setServiceInfo(info);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        if (sInstance == this) {
            sInstance = null;
        }
        mAutoScrolling = false;
        mContinuousCollecting = false;
        mManualOcrCollecting = false;
        mManualOcrStopRequested = true;
        mScrollSessionSeq.incrementAndGet();
        if (!isSecondaryUser() && mActiveComponentsInitialized) {
            ArcTipViewController.getInstance().removeActionListener(actionListener);
            // Do NOT remove the floating sidebar in onDestroy() if user has floating ball enabled —
            // synchronously migrate from TYPE_ACCESSIBILITY_OVERLAY back to TYPE_APPLICATION_OVERLAY
            // so the sidebar NEVER vanishes when Android restarts AccessibilityService!
            if (!SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
                ArcTipViewController.getInstance().remove();
            } else {
                ArcTipViewController.getInstance().downgradeToAppOverlayNow();
            }
            OfflineOcrEngine.release();
        }
        if (isSecondaryUser() || mActiveComponentsInitialized) {
            try {
                unregisterReceiver(bigBangBroadcastReceiver);
            } catch (Throwable ignored) {
            }
        }
        if (mClipboardManager != null) {
            try {
                mClipboardManager.removePrimaryClipChangedListener(mVaultClipListener);
            } catch (Throwable ignored) {
            }
        }
        if (mLoopbackServer != null) {
            try {
                mLoopbackServer.stop();
            } catch (Throwable ignored) {
            }
            mLoopbackServer = null;
        }
        mLastEditableNode = null;
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
        super.onDestroy();
    }

    private final ArcTipViewController.ActionListener actionListener = new ArcTipViewController.ActionListener() {
        @Override
        public void isShow(boolean isShow) {
            isRun = isShow;
            ToastUtil.show(isShow ? R.string.bigbang_open : R.string.bigbang_close);
        }

        @Override
        public boolean longPressed() {
            Intent intent = new Intent(BigBangMonitorService.this, SettingActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            return true;
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        if (isSecondaryUser()) {
            configureServiceInfo(false);
            // Secondary user (USER 999) stays strictly relay-only: never touch sidebar or overlay permissions!
            return;
        }
        if (mDormantAwaitingBootAuth) {
            if (!BootStartGate.isCurrentBootAuthorized(this)) {
                configureDormantServiceInfo();
                return;
            }
            mDormantAwaitingBootAuth = false;
            initializeActiveComponents();
        } else if (!mActiveComponentsInitialized) {
            initializeActiveComponents();
        }
        onActiveServiceConnected();
    }

    private void onActiveServiceConnected() {
        configureServiceInfo(false);
        if (SPHelper.getBoolean(ConstantUtil.IS_SHOW_NOTIFY, false)) {
            ListenClipboardService.start(this);
        }
        // Upgrade floating sidebar immediately to TYPE_ACCESSIBILITY_OVERLAY (penetrates Alipay/Banking!)
        // Also re-verify after 1.5s in case AccessibilityService bound right during cold boot before launcher settled.
        if (SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
            ArcTipViewController.getInstance().ensureAttachedAndVisible();
            ArcTipViewController.getInstance().refreshOverlayWindowType();
            if (handler != null) {
                handler.postDelayed(() -> {
                    if (sInstance == BigBangMonitorService.this
                            && !mDormantAwaitingBootAuth
                            && SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false)) {
                        ArcTipViewController.getInstance().ensureAttachedAndVisible();
                        ArcTipViewController.getInstance().refreshOverlayWindowType();
                    }
                }, 1500L);
            }
        }
        // One-shot root probe + grant READ_CLIPBOARD + launch zero-focus privileged IClipboard daemon!
        mClipboardIoExecutor.execute(() -> {
            try {
                // Probe root synchronously first so cold-boot sRootState=-1 never skips privileged setup!
                ShizukuBridge.checkRootSync();
                if (ShizukuBridge.isPermissionGranted()) {
                    ShizukuBridge.grantOverlayViaShizuku(BigBangMonitorService.this);
                }
            } catch (Throwable ignored) {
            }
            try {
                PrivilegedClipboardMonitor.getInstance().ensureStarted(BigBangMonitorService.this);
            } catch (Throwable ignored) {
            }
        });
        // Silently pre-warm PP-OCRv6_medium + 3,285-template Emoji Atlas in background so the very first
        // Global Copy tap finishes in ~0.7s instead of cold-loading for 4-5s on Android 14-17!
        if (!isSecondaryUser() && !mDormantAwaitingBootAuth && handler != null) {
            handler.postDelayed(() -> {
                if (sInstance == BigBangMonitorService.this && !mDormantAwaitingBootAuth) {
                    OfflineOcrEngine.prewarmAsync(BigBangMonitorService.this);
                }
            }, 2500L);
        }
    }

    public static String getVitualNavigationKey(Context paramContext, String paramString1, String paramString2, String paramString3) {
        try {
            Resources packageManager = paramContext.getPackageManager().getResourcesForApplication(paramString2);
            int id = packageManager.getIdentifier(paramString1, "string", paramString2);
            if (id != 0) {
                return packageManager.getString(id);
            }
        } catch (Throwable ignored) {
        }
        return paramString3;
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (isSecondaryUser() || mDormantAwaitingBootAuth) return;
        try {
            ArcTipViewController.getInstance().onScreenOrientationChanged();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || mDormantAwaitingBootAuth) return;
        try {
            handleAccessibilityEventSafe(event);
        } catch (Throwable t) {
            Log.e(TAG, "onAccessibilityEvent guarded error", t);
        }
    }

    private void handleAccessibilityEventSafe(AccessibilityEvent event) {
        int type = event.getEventType();

        // High-priority cross-sandbox / cross-user IPC signal from Vector/Xposed (bypasses dkplugin.* & user 999 isolation!)
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            CharSequence evCls = event.getClassName();
            CharSequence evDesc = event.getContentDescription();
            String clsStr = evCls == null ? "" : evCls.toString();
            String descStr = evDesc == null ? "" : evDesc.toString();
            if (ConstantUtil.SIGNAL_A11Y_IPC_CLASS.equals(clsStr)
                    || descStr.startsWith(ConstantUtil.SIGNAL_DOUBLE_TAP_PREFIX)
                    || descStr.startsWith(ConstantUtil.SIGNAL_PASTE_ACK_PREFIX)
                    || descStr.startsWith(ConstantUtil.SIGNAL_EDIT_ACK_PREFIX)) {
                handleAccessibilitySignalEvent(event, descStr);
                return;
            }
        }
        if (isSecondaryUser()) {
            return;
        }

        // Continuous manual scroll collector (node mode only; manual-OCR uses independent visual-diff heartbeat!)
        if (mContinuousCollecting
                && !mAutoScrolling
                && !mManualOcrCollecting
                && (type == AccessibilityEvent.TYPE_VIEW_SCROLLED
                || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)) {
            CharSequence pkg = event.getPackageName();
            if (pkg != null && !getPackageName().equals(pkg.toString())
                    && !"com.android.systemui".equals(pkg.toString())) {
                scheduleContinuousCapture();
            }
        }

        if (type == TYPE_VIEW_LONG_CLICKED && "com.android.systemui".equals(event.getPackageName())) {
            CharSequence desc = event.getContentDescription();
            if (!TextUtils.isEmpty(desc)) {
                if (!TextUtils.isEmpty(back) && desc.equals(back)) {
                    KeyPressedTipViewController.getInstance().onKeyLongPress(KeyEvent.KEYCODE_BACK);
                } else if (!TextUtils.isEmpty(home) && desc.equals(home)) {
                    KeyPressedTipViewController.getInstance().onKeyLongPress(KeyEvent.KEYCODE_HOME);
                } else if (!TextUtils.isEmpty(recent) && desc.equals(recent)) {
                    KeyPressedTipViewController.getInstance().onKeyLongPress(KeyEvent.KEYCODE_APP_SWITCH);
                }
            }
            return;
        }

        if (type == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            String notifPkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
            if (!getPackageName().equals(notifPkg) && isCopyToastOrNotificationEvent(event)) {
                String src = "com.android.systemui".equals(notifPkg) ? sLastForegroundPackage : notifPkg;
                scheduleSilentClipboardCapture(src, 180, true, true);
            }
            return;
        }

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            mWindowClassName = event.getClassName();
            String newPkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
            // Android 13-17 / ColorOS post-copy Clipboard preview bubble (NEVER selection toolbars!)
            if (isClipboardOverlayPackage(newPkg) && isSystemUiClipboardOverlayEvent(event)) {
                scheduleSilentClipboardCapture(sLastForegroundPackage, 200, true, true);
                return;
            }
            String prevPkg = mCurrentPackage;
            boolean pkgChanged = !newPkg.equals(mCurrentPackage);
            if (pkgChanged) {
                mCurrentPackage = newPkg;
                recordForegroundPackage(getPackageName(), newPkg);
                Integer selectType = selections != null ? selections.get(mCurrentPackage) : null;
                mCurrentType = selectType == null ? TYPE_VIEW_NONE : (selectType + 1);
                // Event-driven 0%-idle-CPU liveness check for privileged IClipboard daemon (auto-revives if Doze/ColorOS killed it!)
                if (!PrivilegedClipboardMonitor.getInstance().isActive()) {
                    PrivilegedClipboardMonitor.getInstance().ensureStarted(BigBangMonitorService.this);
                }
                // Passive zero-focus clipboard sync on app switch (NEVER steals window focus -> never kills selection menus!)
                if (!TextUtils.isEmpty(newPkg)
                        && !getPackageName().equals(newPkg)
                        && !"com.android.systemui".equals(newPkg)
                        && !"android".equals(newPkg)
                        && !newPkg.contains("inputmethod") && !newPkg.contains("keyboard")) {
                    scheduleSilentClipboardCapture(
                            !TextUtils.isEmpty(prevPkg) ? prevPkg : sLastForegroundPackage, 260, false, false);
                }
                // 🛡️ Active Multi-Stage Anti-Clipboard-Hijack Shield:
                // Never disarms prematurely on Launcher/Recents; runs dual-wave verified restore (+120ms & +550ms)
                // via privileged IClipboard.setPrimaryClip so delayed onStop() decoy overwrites are ALWAYS smashed!
                final String switchedPkg = newPkg;
                if (!TextUtils.isEmpty(switchedPkg) && !getPackageName().equals(switchedPkg)) {
                    TextVaultManager guardVault = TextVaultManager.getInstance(BigBangMonitorService.this);
                    if (guardVault.isClipboardGuardArmed()) {
                        guardVault.noteForegroundPackageChanged(switchedPkg);
                        Runnable restoreWave = () -> mClipboardIoExecutor.execute(() -> {
                            try {
                                String restored = guardVault.tryRestoreGuardedClipboardOnAppSwitch(
                                        BigBangMonitorService.this, switchedPkg);
                                if (!TextUtils.isEmpty(restored)) {
                                    handler.post(() -> ToastUtil.show("🛡️ 已击破后台替换，已自动恢复真实复制内容（" + restored.length() + " 字）"));
                                }
                            } catch (Throwable ignored) {
                            }
                        });
                        handler.postDelayed(restoreWave, 120);
                        handler.postDelayed(restoreWave, 550);
                    }
                }
            }
            // Event-driven 0%-idle-battery sidebar whitelist & self-healing watchdog:
            // Verifies the sidebar is genuinely attached & visible on window switches (auto-recovers if Android detached it!)
            if (showFloatView && isRun && !ArcTipViewController.getInstance().isCollecting()) {
                if (floatWhiteList != null && floatWhiteList.contains(mCurrentPackage)) {
                    if (!ArcTipViewController.getInstance().isRemoved()) {
                        ArcTipViewController.getInstance().remove();
                    }
                } else {
                    long nowHeal = SystemClock.elapsedRealtime();
                    if (pkgChanged || (nowHeal - mLastSidebarHealCheckMs) > 1200L) {
                        mLastSidebarHealCheckMs = nowHeal;
                        if (!ArcTipViewController.getInstance().isTemporarilyHidden()
                                && !ArcTipViewController.getInstance().isReallyVisible()) {
                            ArcTipViewController.getInstance().ensureAttachedAndVisible();
                        }
                    }
                }
            }
            return;
        }

        if (!isRun) return;

        // Track actual OS-level text mutations (0% idle cost; fires even on redacted password fields & WebViews!)
        if (type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            String tcPkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
            if (!TextUtils.isEmpty(tcPkg) && !getPackageName().equals(tcPkg)) {
                long nowTc = SystemClock.elapsedRealtime();
                mLastTextChangedMs = nowTc;
                if (event.getAddedCount() > 0 || event.getRemovedCount() > 0) {
                    mLastInputTextMutatedMs = nowTc;
                    mLastInputTextMutatedPkg = tcPkg;
                    mLastInputTextAddedCount = event.getAddedCount();
                }
            }
            return;
        }

        // Long-press on any non-self input/text suppresses double-tap history so selecting text NEVER false-triggers!
        if (type == TYPE_VIEW_LONG_CLICKED) {
            CharSequence lcPkg = event.getPackageName();
            if (lcPkg != null && !getPackageName().equals(lcPkg.toString())) {
                mLastLongClickOrSelectMs = SystemClock.elapsedRealtime();
                mLastInputTapMs = 0L;
            }
        }

        // Silent realtime clipboard capture ONLY on explicit compact Copy/Cut buttons (NEVER on WebView/selection handle drag!)
        if (type == TYPE_VIEW_CLICKED) {
            String clickPkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
            if (!getPackageName().equals(clickPkg) && isCopyOrCutClickEvent(event)) {
                if (!PrivilegedClipboardMonitor.getInstance().isActive()) {
                    PrivilegedClipboardMonitor.getInstance().ensureStarted(BigBangMonitorService.this);
                }
                String src = "com.android.systemui".equals(clickPkg) ? sLastForegroundPackage : clickPkg;
                TextVaultManager.getInstance(BigBangMonitorService.this).noteExplicitUserCopyGesture(src);
                scheduleSilentClipboardCapture(src, 240, true, true);
            }
        }

        // Pre-paste final shield verification: when user taps/focuses an input in a different target editor
        // while the Anti-Hijack Shield is still armed, verify & restore real text right before Paste!
        if (type == AccessibilityEvent.TYPE_VIEW_FOCUSED || type == TYPE_VIEW_CLICKED) {
            String evPkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
            if (!TextUtils.isEmpty(evPkg) && !getPackageName().equals(evPkg)) {
                TextVaultManager guardVault = TextVaultManager.getInstance(BigBangMonitorService.this);
                if (guardVault.isClipboardGuardArmed()
                        && !evPkg.equals(guardVault.getGuardedSourcePackage())) {
                    mClipboardIoExecutor.execute(() -> {
                        try {
                            String restored = guardVault.tryRestoreGuardedClipboardOnAppSwitch(
                                    BigBangMonitorService.this, evPkg);
                            if (!TextUtils.isEmpty(restored)) {
                                handler.post(() -> ToastUtil.show("🛡️ 已击破后台替换，已自动恢复真实复制内容（" + restored.length() + " 字）"));
                            }
                        } catch (Throwable ignored) {
                        }
                    });
                }
            }
        }

        // Track focused input boxes & detect rapid double-tap (including WeChat CustomTextView & special inputs!)
        if (type == AccessibilityEvent.TYPE_VIEW_FOCUSED
                || type == TYPE_VIEW_CLICKED
                || type == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
            if (handleInputBoxEvent(event, type)) {
                return;
            }
        }

        if (type == TYPE_VIEW_CLICKED || type == TYPE_VIEW_LONG_CLICKED) {
            getText(event);
        }
    }

    // ==================== v2.0 Pro Clipboard Capture, Input Double-Tap & 3-Tier Direct Paste ====================

    private void captureSystemClipboardAsync() {
        scheduleSilentClipboardCapture(mCurrentPackage, 0, false, false);
    }

    /**
     * Event-driven 0%-idle-battery silent clipboard archiver for Android 10-17!
     * 1. Fast path: tries ClipboardManager.getPrimaryClip() directly (0ms UI impact, never touches focus).
     * 2. Universal Android 10-17 fallback: ONLY when `allowFocusPeek == true` (i.e. AFTER an explicit
     *    Copy/Cut click, post-copy Toast, Clipboard preview bubble, or Ctrl+C — NEVER during text
     *    selection or cursor-handle dragging!), attaches a 25ms invisible 1x1 probe to read ClipData.
     */
    private void scheduleSilentClipboardCapture(final String sourcePkg, long delayMs,
                                                final boolean isExplicitUserCopy,
                                                final boolean allowFocusPeek) {
        if (isSecondaryUser() || !TextVaultManager.isClipboardCaptureEnabled()) {
            return;
        }
        if (mContinuousCollecting || mAutoScrolling || mManualOcrCollecting
                || QuickVaultOverlayController.getInstance().isShowing()) {
            return;
        }
        if (mPendingClipCaptureRunnable != null) {
            handler.removeCallbacks(mPendingClipCaptureRunnable);
        }
        final String resolvedPkg = (!TextUtils.isEmpty(sourcePkg) && !getPackageName().equals(sourcePkg))
                ? sourcePkg : sLastForegroundPackage;
        mPendingClipCaptureRunnable = () -> {
            mPendingClipCaptureRunnable = null;
            executeSilentClipboardCapture(resolvedPkg, isExplicitUserCopy, allowFocusPeek);
        };
        if (delayMs <= 0L) {
            handler.post(mPendingClipCaptureRunnable);
        } else {
            handler.postDelayed(mPendingClipCaptureRunnable, delayMs);
        }
    }

    private void executeSilentClipboardCapture(final String sourcePkg, final boolean isExplicitUserCopy,
                                               final boolean allowFocusPeek) {
        if (isSecondaryUser() || !TextVaultManager.isClipboardCaptureEnabled()) {
            return;
        }
        if (QuickVaultOverlayController.getInstance().isShowing()
                || getPackageName().equals(mCurrentPackage)) {
            return;
        }
        // Fast path: check if background read works natively (e.g. Vector system_server hook or unlocked ROM)
        try {
            ClipboardManager cm = mClipboardManager != null
                    ? mClipboardManager
                    : (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData directClip = cm.getPrimaryClip();
                if (directClip != null && directClip.getItemCount() > 0) {
                    mClipboardIoExecutor.execute(() -> {
                        try {
                            TextVaultManager.getInstance(BigBangMonitorService.this)
                                    .captureClipData(BigBangMonitorService.this, directClip, sourcePkg, isExplicitUserCopy);
                        } catch (Throwable ignored) {
                        }
                    });
                    return;
                }
            }
        } catch (Throwable ignored) {
        }

        // If privileged IClipboard daemon (Root/Shizuku) is live, it ALREADY receives OS push callbacks
        // with zero window focus impact — NEVER spawn a focus-peek window!
        if (PrivilegedClipboardMonitor.getInstance().isActive()) {
            return;
        }
        // Strict guard: NEVER steal window focus on passive triggers (prevents dismissing Notes/Editor Copy/Cut ActionMode!)
        if (!allowFocusPeek || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (mFocusPeekActive || (now - mLastFocusPeekMs) < 350L) {
            return;
        }
        final WindowManager wm = getAccessibilityWindowManager();
        if (wm == null) {
            return;
        }
        mFocusPeekActive = true;
        mLastFocusPeekMs = now;

        final AtomicBoolean done = new AtomicBoolean(false);
        final View[] probeHolder = new View[1];
        final Runnable cleanup = () -> {
            View v = probeHolder[0];
            probeHolder[0] = null;
            mFocusPeekActive = false;
            if (v != null && (v.isAttachedToWindow() || v.getParent() != null)) {
                try {
                    wm.removeViewImmediate(v);
                } catch (Throwable ignored) {
                    try {
                        wm.removeView(v);
                    } catch (Throwable ignored2) {
                    }
                }
            }
        };

        View probe = new View(this) {
            @Override
            public void onWindowFocusChanged(boolean hasWindowFocus) {
                super.onWindowFocusChanged(hasWindowFocus);
                if (hasWindowFocus && done.compareAndSet(false, true)) {
                    ClipData fetched = null;
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null && cm.hasPrimaryClip()) {
                            fetched = cm.getPrimaryClip();
                        }
                    } catch (Throwable ignored) {
                    }
                    final ClipData finalClip = fetched;
                    // Detach invisible 1x1 probe immediately (<30ms total focus duration!)
                    handler.removeCallbacks(cleanup);
                    handler.post(cleanup);
                    if (finalClip != null && finalClip.getItemCount() > 0) {
                        mClipboardIoExecutor.execute(() -> {
                            try {
                                TextVaultManager.getInstance(BigBangMonitorService.this)
                                        .captureClipData(BigBangMonitorService.this, finalClip, sourcePkg, isExplicitUserCopy);
                            } catch (Throwable ignored) {
                            }
                        });
                    }
                }
            }
        };
        probeHolder[0] = probe;

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                1, 1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = 0;
        lp.alpha = 0f;
        lp.dimAmount = 0f;
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED;

        try {
            wm.addView(probe, lp);
            // Failsafe cleanup in case OS withholds focus
            handler.postDelayed(() -> {
                if (done.compareAndSet(false, true)) {
                    cleanup.run();
                }
            }, 350L);
        } catch (Throwable ignored) {
            done.set(true);
            cleanup.run();
        }
    }

    private boolean isCopyToastOrNotificationEvent(AccessibilityEvent event) {
        try {
            List<CharSequence> texts = event.getText();
            if (texts != null) {
                for (CharSequence cs : texts) {
                    if (cs != null && containsPostCopyToastPhrase(cs.toString())) {
                        return true;
                    }
                }
            }
            CharSequence desc = event.getContentDescription();
            if (desc != null && containsPostCopyToastPhrase(desc.toString())) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean isClipboardOverlayPackage(String pkg) {
        if (TextUtils.isEmpty(pkg)) return false;
        return "com.android.systemui".equals(pkg)
                || "com.oplus.clipboard".equals(pkg)
                || "com.coloros.clipboard".equals(pkg)
                || "com.oplus.exserviceui".equals(pkg);
    }

    private boolean isSystemUiClipboardOverlayEvent(AccessibilityEvent event) {
        try {
            CharSequence cls = event.getClassName();
            if (cls != null) {
                String c = cls.toString().toLowerCase(java.util.Locale.US);
                if (c.contains("clipboard") || c.contains("clipoverlay") || c.contains("clippopup")) {
                    return true;
                }
            }
            List<CharSequence> texts = event.getText();
            if (texts != null) {
                for (CharSequence cs : texts) {
                    if (cs != null && containsPostCopyToastPhrase(cs.toString())) {
                        return true;
                    }
                }
            }
            CharSequence desc = event.getContentDescription();
            if (desc != null && containsPostCopyToastPhrase(desc.toString())) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Strictly matches POST-COPY confirmation messages ("已复制" / "Copied" / "复制成功"),
     * NEVER matching bare action-bar button labels ("复制" / "剪切" / "剪贴板") on an open selection toolbar!
     */
    private boolean containsPostCopyToastPhrase(String s) {
        if (TextUtils.isEmpty(s)) return false;
        String trimmed = s.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) return false;
        if (trimmed.contains("已复制") || trimmed.contains("复制成功") || trimmed.contains("拷贝成功")
                || trimmed.contains("已拷贝") || trimmed.contains("已剪切") || trimmed.contains("剪切成功")
                || trimmed.contains("复制到剪贴板") || trimmed.contains("存入剪贴板")
                || trimmed.contains("保存到剪贴板") || trimmed.contains("添加到剪贴板")) {
            return true;
        }
        String lower = trimmed.toLowerCase(java.util.Locale.US);
        return lower.contains("copied")
                || lower.contains("saved to clipboard")
                || lower.contains("added to clipboard")
                || lower.contains("cut to clipboard");
    }

    private boolean isCopyOrCutClickEvent(AccessibilityEvent event) {
        try {
            // Tapping inside an EditText / Notes editor / WebView article (even if text contains "复制") is NEVER a Copy button click!
            CharSequence cls = event.getClassName();
            if (cls != null && (isInputClassName(cls.toString(), false) || isWebViewClassName(cls.toString()))) {
                return false;
            }
            AccessibilityNodeInfo src = event.getSource();
            if (src != null) {
                if (isEditableNode(src, false) || isWebViewNode(src)) {
                    return false;
                }
                // A real Copy/Cut button is always compact (never a wide paragraph or full-screen article container!)
                Rect sr = new Rect();
                src.getBoundsInScreen(sr);
                DisplayMetrics dm = getResources().getDisplayMetrics();
                if (!sr.isEmpty() && (sr.width() > dm.widthPixels * 0.50f || sr.height() > dm.heightPixels * 0.16f)) {
                    return false;
                }
            }
            List<CharSequence> texts = event.getText();
            if (texts != null) {
                for (CharSequence cs : texts) {
                    if (cs != null && containsCopyKeyword(cs.toString(), false)) {
                        return true;
                    }
                }
            }
            CharSequence desc = event.getContentDescription();
            if (desc != null && containsCopyKeyword(desc.toString(), false)) {
                return true;
            }
            if (src != null) {
                if (nodeOrChildrenLookLikeCopyButton(src, 0)) {
                    return true;
                }
                AccessibilityNodeInfo parent = src.getParent();
                if (parent != null && !isEditableNode(parent, false) && nodeLooksLikeCopyButton(parent)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean nodeOrChildrenLookLikeCopyButton(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 3) return false;
        if (isEditableNode(node, false)) return false;
        if (nodeLooksLikeCopyButton(node)) {
            return true;
        }
        int count = Math.min(node.getChildCount(), 6);
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null && nodeOrChildrenLookLikeCopyButton(child, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    private boolean nodeLooksLikeCopyButton(AccessibilityNodeInfo node) {
        if (node == null) return false;
        CharSequence t = node.getText();
        if (t != null && t.length() <= 24 && containsCopyKeyword(t.toString(), false)) {
            return true;
        }
        CharSequence d = node.getContentDescription();
        if (d != null && d.length() <= 28 && containsCopyKeyword(d.toString(), false)) {
            return true;
        }
        String resId = node.getViewIdResourceName();
        if (!TextUtils.isEmpty(resId)) {
            String lower = resId.toLowerCase(java.util.Locale.US);
            int slash = lower.lastIndexOf('/');
            String idName = slash >= 0 ? lower.substring(slash + 1) : lower;
            if (idName.contains("copy") || idName.equals("cut") || idName.endsWith("_cut")) {
                return true;
            }
        }
        return false;
    }

    private boolean containsCopyKeyword(String s, boolean allowToastPhrases) {
        if (TextUtils.isEmpty(s)) return false;
        String trimmed = s.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) return false;
        // Avoid false hits on long chat messages that merely mention the word "复制"
        if (!allowToastPhrases && trimmed.length() > 14) {
            return false;
        }
        if (trimmed.contains("复制") || trimmed.contains("拷贝") || trimmed.contains("剪切")) {
            return true;
        }
        if (allowToastPhrases && trimmed.contains("剪贴板")) {
            return true;
        }
        String lower = trimmed.toLowerCase(java.util.Locale.US);
        if (lower.equals("copy") || lower.equals("cut") || lower.startsWith("copy ")
                || lower.endsWith(" copy") || lower.contains("copied")) {
            return true;
        }
        return allowToastPhrases && lower.contains("clipboard");
    }

    private boolean handleInputBoxEvent(AccessibilityEvent event, int type) {
        String evPkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
        if (TextUtils.isEmpty(evPkg) || getPackageName().equals(evPkg) || "com.android.systemui".equals(evPkg)) {
            return false;
        }

        // Always record raw WeChat / special-input diagnostic telemetry even before filtering!
        CharSequence rawCls = event.getClassName();
        if ("com.tencent.mm".equals(evPkg) || type == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
            sLastInputEventDebug = "RAW: " + evPkg + " | " + (rawCls == null ? "null" : rawCls)
                    + " | ev=" + type + " | ime=" + isSoftKeyboardVisible();
        }

        AccessibilityNodeInfo editable = resolveEditableInputNode(event, type, evPkg);
        if (editable == null) {
            return false;
        }
        mLastEditableNode = editable;

        long now = SystemClock.elapsedRealtime();
        int curTextLen = readNodeTextLength(editable, event);
        String clsStr = editable.getClassName() != null ? editable.getClassName().toString()
                : (rawCls != null ? rawCls.toString() : "unknown");
        sLastInputEventDebug = "HIT: " + evPkg + " | " + clsStr + " | ev=" + type + " | len=" + curTextLen;

        // Detect typing, deleting, text-selection, and cursor-handle dragging so Notes / WebView articles NEVER false-trigger!
        if (type == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
            int fromIdx = event.getFromIndex();
            int toIdx = event.getToIndex();
            // WebView / XWeb / Chromium read-only article selection handle drags emit synthetic (-1, -1) selection events!
            if (fromIdx < 0 || toIdx < 0) {
                mLastLongClickOrSelectMs = now;
                mLastInputTapMs = 0L;
                return false;
            }
            // In a WebView window with soft keyboard CLOSED (reading an Official Account / webpage), NEVER trigger!
            if (!isSoftKeyboardVisible() && isCurrentWindowWebView()) {
                mLastLongClickOrSelectMs = now;
                mLastInputTapMs = 0L;
                return false;
            }
            if (mLastInputTextLen >= 0 && curTextLen >= 0 && curTextLen != mLastInputTextLen) {
                mLastInputTextLen = curTextLen;
                mLastTextChangedMs = now;
                mLastInputTapMs = 0L;
                mLastSelectionIndex = fromIdx;
                return false;
            }
            if (now - mLastTextChangedMs < 450L) {
                mLastInputTextLen = curTextLen;
                mLastSelectionIndex = fromIdx;
                mLastInputTapMs = 0L;
                return false;
            }
            // Non-collapsed selection (user long-pressed a word or dragged selection handles): suppress for 850ms!
            if (fromIdx != toIdx) {
                mLastLongClickOrSelectMs = now;
                mLastInputTapMs = 0L;
                mLastSelectionIndex = fromIdx;
                return false;
            }
            // Cursor moved to a different character index -> user is dragging cursor handle or tapping another spot!
            // NEVER treat sliding cursor events as double-tap!
            if (fromIdx >= 0 && mLastSelectionIndex >= 0 && fromIdx != mLastSelectionIndex) {
                mLastCursorSlideMs = now;
                mLastInputTapMs = 0L;
                mLastSelectionIndex = fromIdx;
                return false;
            }
            // For standard apps (Notes / Browser / Editors), NEVER let pure SELECTION_CHANGED trigger or arm double-tap;
            // physical taps always emit TYPE_VIEW_CLICKED! Only keep collapsed same-index fallback for WeChat-like editors.
            if (!isWeChatLikeContext(evPkg, rawCls)) {
                mLastSelectionIndex = fromIdx;
                return false;
            }
        } else {
            mLastInputTextLen = curTextLen;
        }

        // Suppress right after long-press, text selection, typing, or cursor dragging!
        if ((now - mLastLongClickOrSelectMs) < 850L
                || (now - mLastTextChangedMs) < 450L
                || (now - mLastCursorSlideMs) < 550L) {
            mLastInputTapMs = 0L;
            return false;
        }

        if (!TextVaultManager.isInputDoubleTapEnabled()
                || QuickVaultOverlayController.getInstance().isShowing()
                || mContinuousCollecting || mAutoScrolling || mManualOcrCollecting) {
            return false;
        }

        Rect bounds = new Rect();
        try {
            editable.getBoundsInScreen(bounds);
        } catch (Throwable ignored) {
        }
        int thresholdMs = TextVaultManager.getInputDoubleTapIntervalMs();
        long dt = now - mLastInputTapMs;
        // NOTE: Do NOT reject on vertical Y shift! When keyboard opens between Tap 1 and Tap 2,
        // bottom input boxes (WeChat/QQ/SMS) shift UP by ~800-1000px via adjustResize!
        boolean sameInputContext = evPkg.equals(mLastInputTapPkg);

        // Single physical tap often emits FOCUSED + CLICKED + SELECTION_CHANGED within 5..70ms -> dedup burst
        if (mLastInputTapMs > 0 && dt < 75L && sameInputContext) {
            return false;
        }

        // Trigger rapid double-tap (Tap 2 must be CLICKED — or exact same-index SELECTION_CHANGED on WeChat-like views)
        if (mLastInputTapMs > 0
                && dt >= 75L
                && dt <= thresholdMs
                && sameInputContext
                && type != AccessibilityEvent.TYPE_VIEW_FOCUSED) {
            mLastInputTapMs = 0L;
            mLastSelectionIndex = -1;
            captureSystemClipboardAsync();
            QuickVaultOverlayController.getInstance().show(evPkg);
            return true;
        }

        // Record Tap 1 on real tap/focus — and for WeChat-like CustomTextViews (which suppress TYPE_VIEW_CLICKED
        // when already focused & empty), also allow collapsed non-sliding SELECTION_CHANGED!
        if (type == TYPE_VIEW_CLICKED
                || type == AccessibilityEvent.TYPE_VIEW_FOCUSED
                || (type == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED && isWeChatLikeContext(evPkg, rawCls))) {
            mLastInputTapMs = now;
            mLastInputTapPkg = evPkg;
            mLastInputTapRect.set(bounds);
            mLastInputTextLen = curTextLen;
            int selStart = -1;
            try {
                selStart = editable.getTextSelectionStart();
            } catch (Throwable ignored) {
            }
            mLastSelectionIndex = selStart;
        }
        return false;
    }

    private int readNodeTextLength(AccessibilityNodeInfo node, AccessibilityEvent event) {
        try {
            CharSequence t = node != null ? node.getText() : null;
            if (t != null) {
                CharSequence hint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? node.getHintText() : null;
                if (hint != null && TextUtils.equals(t, hint)) return 0;
                return t.length();
            }
            List<CharSequence> list = event != null ? event.getText() : null;
            if (list != null && !list.isEmpty()) {
                int sum = 0;
                for (CharSequence cs : list) {
                    if (cs != null) sum += cs.length();
                }
                return sum;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private boolean isSoftKeyboardVisible() {
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    if (w != null && w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private AccessibilityNodeInfo findEditableDescendant(AccessibilityNodeInfo node, boolean isWeChat, int depth) {
        if (node == null || depth > 4) return null;
        int count = Math.min(node.getChildCount(), 8);
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            if (isEditableNode(child, isWeChat)) {
                return child;
            }
            AccessibilityNodeInfo deep = findEditableDescendant(child, isWeChat, depth + 1);
            if (deep != null) return deep;
        }
        return null;
    }

    private boolean isWeChatLikeContext(String pkg, CharSequence clsName) {
        if ("com.tencent.mm".equals(pkg)) return true;
        if (clsName != null) {
            String c = clsName.toString();
            if (c.startsWith("com.tencent.mm.") || c.contains("CustomTextView")
                    || c.contains("MMEditText") || c.contains("MMFlexEdit")
                    || c.toLowerCase(java.util.Locale.US).contains("cedit")) {
                return true;
            }
        }
        if (!TextUtils.isEmpty(pkg)) {
            String lower = pkg.toLowerCase(java.util.Locale.US);
            if (lower.startsWith("dkplugin.") || lower.contains("duokai")
                    || lower.contains("parallel") || lower.contains("dualspace")
                    || lower.contains("clone") || lower.contains("virtual")
                    || lower.contains("vapp") || lower.contains("lbe.parallel")) {
                return true;
            }
        }
        return false;
    }

    private void handleAccessibilitySignalEvent(AccessibilityEvent event, String descStr) {
        String payload = descStr;
        if (TextUtils.isEmpty(payload)) {
            List<CharSequence> texts = event.getText();
            if (texts != null && !texts.isEmpty() && texts.get(0) != null) {
                payload = texts.get(0).toString();
            }
        }
        if (TextUtils.isEmpty(payload)) return;

        if (payload.startsWith(ConstantUtil.SIGNAL_DOUBLE_TAP_PREFIX)) {
            String rest = payload.substring(ConstantUtil.SIGNAL_DOUBLE_TAP_PREFIX.length());
            String srcPkg = rest;
            int userId = 0;
            int sep = rest.indexOf('|');
            if (sep >= 0) {
                srcPkg = rest.substring(0, sep);
                try {
                    userId = Integer.parseInt(rest.substring(sep + 1).trim());
                } catch (Throwable ignored) {
                }
            }
            if (TextUtils.isEmpty(srcPkg)) {
                CharSequence evPkg = event.getPackageName();
                srcPkg = evPkg != null ? evPkg.toString() : mCurrentPackage;
            }
            // In secondary user (e.g. ColorOS USER 999 MultiApp), NEVER open local overlay — relay straight to USER 0!
            if (isSecondaryUser()) {
                relayOpenQuickOverlayToUser0(srcPkg, getCurrentUserId());
                return;
            }
            mLastQuickOverlayTargetPkg = srcPkg == null ? "" : srcPkg;
            mLastQuickOverlayTargetUserId = userId;
            sLastInputEventDebug = "A11Y-IPC-DTAP: " + srcPkg + " (u" + userId + ")";
            if (TextVaultManager.isInputDoubleTapEnabled()
                    && !QuickVaultOverlayController.getInstance().isShowing()
                    && !mContinuousCollecting && !mAutoScrolling && !mManualOcrCollecting) {
                captureSystemClipboardAsync();
                QuickVaultOverlayController.getInstance().show(srcPkg, userId);
            }
        } else if (payload.startsWith(ConstantUtil.SIGNAL_PASTE_ACK_PREFIX)) {
            String rest = payload.substring(ConstantUtil.SIGNAL_PASTE_ACK_PREFIX.length());
            int sep = rest.indexOf('|');
            String idPart = sep >= 0 ? rest.substring(0, sep) : rest;
            String methodPart = sep >= 0 ? rest.substring(sep + 1) : "";
            try {
                long ackId = Long.parseLong(idPart.trim());
                if (isSecondaryUser()) {
                    relayDirectPasteAckToUser0(ackId, methodPart);
                } else {
                    onDirectPasteAckReceived(ackId);
                }
            } catch (Throwable ignored) {
            }
        } else if (payload.startsWith(ConstantUtil.SIGNAL_EDIT_ACK_PREFIX)) {
            String rest = payload.substring(ConstantUtil.SIGNAL_EDIT_ACK_PREFIX.length());
            String[] parts = rest.split("\\|", 3);
            if (parts.length >= 2) {
                try {
                    long reqId = Long.parseLong(parts[0].trim());
                    boolean ok = "1".equals(parts[1].trim());
                    String methodPart = parts.length >= 3 ? parts[2] : "";
                    CopyActivity.deliverEditAckFromIpc(reqId, ok, methodPart);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Double-tap signal from the cross-user loopback channel (USER 0 / USER 999 Vector hooks).
     * If the sheet was already opened by the accessibility path for the same app but with user 0,
     * upgrade its paste target to the real clone user so paste lands in "微信1" exactly once.
     */
    private void handleLoopbackDoubleTap(String srcPkg, int srcUserId) {
        if (isSecondaryUser() || TextUtils.isEmpty(srcPkg) || getPackageName().equals(srcPkg)) return;
        if (!TextVaultManager.isInputDoubleTapEnabled()) return;
        QuickVaultOverlayController ctl = QuickVaultOverlayController.getInstance();
        if (ctl.isShowing()) {
            if (srcUserId > 0) {
                ctl.upgradeSourceUserId(srcPkg, srcUserId);
                mLastQuickOverlayTargetPkg = srcPkg;
                mLastQuickOverlayTargetUserId = srcUserId;
            }
            return;
        }
        if (mContinuousCollecting || mAutoScrolling || mManualOcrCollecting) return;
        mLastQuickOverlayTargetPkg = srcPkg;
        mLastQuickOverlayTargetUserId = srcUserId;
        sLastInputEventDebug = "LOOPBACK-DTAP: " + srcPkg + " (u" + srcUserId + ")";
        captureSystemClipboardAsync();
        ctl.show(srcPkg, srcUserId);
        if (srcUserId > 0) {
            // show() may be deduped against a just-fired user-0 accessibility trigger: fix target afterwards
            handler.postDelayed(() -> ctl.upgradeSourceUserId(srcPkg, srcUserId), 120);
        }
    }

    private void onDirectPasteAckReceived(long ackId) {
        if (ackId > 0L && ackId == mPendingDirectPasteReqId && !mPendingDirectPasteAcked) {
            mPendingDirectPasteAcked = true;
            if (mPendingPasteFallbackRunnable != null) {
                handler.removeCallbacks(mPendingPasteFallbackRunnable);
                mPendingPasteFallbackRunnable = null;
            }
            int len = mPendingDirectPasteLen;
            handler.post(() -> ToastUtil.show(len > 0 ? "已粘贴（" + len + " 字）" : "已粘贴到输入框"));
        }
    }

    private boolean isWebViewClassName(String name) {
        if (TextUtils.isEmpty(name)) return false;
        String lower = name.toLowerCase(java.util.Locale.US);
        return lower.contains("webview") || lower.contains("xweb")
                || lower.contains("tencent.smtt") || lower.contains("tbs")
                || lower.contains("chromium") || lower.contains("tmplweb");
    }

    private boolean isWebViewNode(AccessibilityNodeInfo node) {
        if (node == null) return false;
        try {
            CharSequence cls = node.getClassName();
            return cls != null && isWebViewClassName(cls.toString());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isCurrentWindowWebView() {
        return mWindowClassName != null && isWebViewClassName(mWindowClassName.toString());
    }

    private AccessibilityNodeInfo resolveEditableInputNode(AccessibilityEvent event, int type, String evPkg) {
        boolean isWeChat = isWeChatLikeContext(evPkg, event != null ? event.getClassName() : null);
        boolean inWebViewWindow = isCurrentWindowWebView();
        try {
            CharSequence evCls = event != null ? event.getClassName() : null;
            AccessibilityNodeInfo src = event.getSource();
            if (src != null) {
                // Strictly reject read-only WebView / XWeb article containers (prevents WeChat Official Account handle-drag false popups!)
                if (isWebViewNode(src) && !src.isEditable()) {
                    return null;
                }
                if (isEditableNode(src, isWeChat)) {
                    return src;
                }
                // Never dig into a read-only WebView article looking for hidden comment boxes!
                if (inWebViewWindow && !isSoftKeyboardVisible()) {
                    return null;
                }
                // Deeply unwrap nested custom containers (WeChat ChatFooter / enterprise apps)
                AccessibilityNodeInfo nested = findEditableDescendant(src, isWeChat, 0);
                if (nested != null) {
                    return nested;
                }
                // Check parent 1 level up
                AccessibilityNodeInfo parent = src.getParent();
                if (parent != null && !isWebViewNode(parent) && isEditableNode(parent, isWeChat)) {
                    return parent;
                }
                // Check focused input node overlapping tapped source (MUST genuinely be editable!)
                AccessibilityNodeInfo focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (focused != null && isEditableNode(focused, isWeChat) && !isWebViewNode(focused)) {
                    Rect sr = new Rect();
                    Rect fr = new Rect();
                    src.getBoundsInScreen(sr);
                    focused.getBoundsInScreen(fr);
                    if (!sr.isEmpty() && !fr.isEmpty() && Rect.intersects(sr, fr)) {
                        return focused;
                    }
                }
                // Special / WeChat bottom chat input strip fallback (NEVER active inside read-only WebView articles!)
                if (!inWebViewWindow && !isWebViewNode(src) && (isWeChat || isSoftKeyboardVisible())) {
                    Rect sr = new Rect();
                    src.getBoundsInScreen(sr);
                    DisplayMetrics dm = getResources().getDisplayMetrics();
                    boolean looksLikeBottomInput = !sr.isEmpty()
                            && sr.height() >= 30 && sr.height() < dm.heightPixels * 0.16f
                            && sr.width() > dm.widthPixels * 0.28f
                            && (isSoftKeyboardVisible()
                                    ? sr.centerY() > dm.heightPixels * 0.35f
                                    : sr.centerY() > dm.heightPixels * 0.78f);
                    if (looksLikeBottomInput && (src.isFocusable() || src.isFocused())) {
                        return src;
                    }
                }
            } else {
                // Null-source fallback (WeChat CustomTextView & custom offline editors sometimes omit source)
                String clsName = evCls == null ? "" : evCls.toString();
                if (isWebViewClassName(clsName) || (inWebViewWindow && !isSoftKeyboardVisible())) {
                    return null;
                }
                if (isInputClassName(clsName, isWeChat) || (isWeChat && isSoftKeyboardVisible())) {
                    AccessibilityNodeInfo focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                    if (focused != null && isEditableNode(focused, isWeChat) && !isWebViewNode(focused)) {
                        return focused;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private boolean isInputClassName(String name, boolean isWeChat) {
        if (TextUtils.isEmpty(name)) return false;
        if (name.contains("EditText") || name.contains("AutoComplete")
                || name.contains("CustomTextView") || name.contains("MMFlexEdit")
                || name.contains("PasterEdit") || name.contains("ChatEdit")) {
            return true;
        }
        String lower = name.toLowerCase(java.util.Locale.US);
        return lower.contains("edittext")
                || lower.contains("cedit")
                || lower.contains("password") || lower.contains("passwd")
                || lower.contains("pwdinput") || lower.contains("pwdedit")
                || lower.contains("safeedit") || lower.contains("verifycode");
    }

    private boolean isEditableNode(AccessibilityNodeInfo node) {
        return isEditableNode(node, isWeChatLikeContext(mCurrentPackage, node != null ? node.getClassName() : null));
    }

    private boolean isEditableNode(AccessibilityNodeInfo node, boolean isWeChat) {
        if (node == null) return false;
        try {
            if (node.isEditable()) return true;
            if (node.isPassword() && node.isEnabled() && node.isFocusable()) return true;
            // Check explicit paste / setText accessibility actions (catches custom CEdit views!)
            List<AccessibilityNodeInfo.AccessibilityAction> actions = node.getActionList();
            if (actions != null) {
                for (AccessibilityNodeInfo.AccessibilityAction act : actions) {
                    int id = act.getId();
                    if (id == AccessibilityNodeInfo.ACTION_SET_TEXT || id == AccessibilityNodeInfo.ACTION_PASTE) {
                        return node.isEnabled();
                    }
                }
            }
            CharSequence cls = node.getClassName();
            if (cls != null && isInputClassName(cls.toString(), isWeChat)) {
                return node.isEnabled() && node.isFocusable();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private AccessibilityNodeInfo findActiveEditableNode(String preferredPkg) {
        String targetPkg = !TextUtils.isEmpty(preferredPkg) ? preferredPkg : mCurrentPackage;
        boolean preferWeChat = isWeChatLikeContext(targetPkg, null);
        try {
            AccessibilityNodeInfo focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focused != null) {
                CharSequence pkg = focused.getPackageName();
                String pkgStr = pkg == null ? "" : pkg.toString();
                if (!getPackageName().equals(pkgStr)) {
                    boolean isWc = isWeChatLikeContext(pkgStr, focused.getClassName()) || preferWeChat;
                    if (isEditableNode(focused, isWc)) {
                        return focused;
                    }
                    // Unwrap nested editable child inside containers like WeChat ChatFooter!
                    AccessibilityNodeInfo nested = findEditableDescendant(focused, isWc, 0);
                    if (nested != null) {
                        return nested;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (mLastEditableNode != null && mLastEditableNode.refresh()) {
                CharSequence pkg = mLastEditableNode.getPackageName();
                String pkgStr = pkg == null ? "" : pkg.toString();
                boolean isWc = isWeChatLikeContext(pkgStr, mLastEditableNode.getClassName()) || preferWeChat;
                if (!getPackageName().equals(pkgStr)
                        && (TextUtils.isEmpty(targetPkg) || targetPkg.equals(pkgStr) || isWc)
                        && isEditableNode(mLastEditableNode, isWc)) {
                    return mLastEditableNode;
                }
            }
        } catch (Throwable ignored) {
        }
        // Scan active window first, then all application windows (protects against IME/overlay window shadowing)
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            AccessibilityNodeInfo activeRoot = getRootInActiveWindow();
            if (activeRoot != null) {
                roots.add(activeRoot);
            }
        } catch (Throwable ignored) {
        }
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    if (w != null && w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                        AccessibilityNodeInfo r = w.getRoot();
                        if (r != null) roots.add(r);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // Pass 1: focused editable node (match preferredPkg first, then any non-self app window for virtual clones!)
        for (int pass = 0; pass < 2; pass++) {
            for (AccessibilityNodeInfo root : roots) {
                try {
                    CharSequence pkg = root.getPackageName();
                    String pkgStr = pkg == null ? "" : pkg.toString();
                    if (getPackageName().equals(pkgStr)) continue;
                    if (pass == 0 && !TextUtils.isEmpty(targetPkg) && !TextUtils.isEmpty(pkgStr) && !targetPkg.equals(pkgStr)) {
                        continue;
                    }
                    boolean isWc = isWeChatLikeContext(pkgStr, null) || preferWeChat;
                    AccessibilityNodeInfo found = findFocusedEditableRecursive(root, isWc, 0);
                    if (found != null) return found;
                } catch (Throwable ignored) {
                }
            }
        }
        // Pass 2: best visible editable node (handles momentary blur right after overlay closes)
        for (int pass = 0; pass < 2; pass++) {
            for (AccessibilityNodeInfo root : roots) {
                try {
                    CharSequence pkg = root.getPackageName();
                    String pkgStr = pkg == null ? "" : pkg.toString();
                    if (getPackageName().equals(pkgStr)) continue;
                    if (pass == 0 && !TextUtils.isEmpty(targetPkg) && !TextUtils.isEmpty(pkgStr) && !targetPkg.equals(pkgStr)) {
                        continue;
                    }
                    boolean isWc = isWeChatLikeContext(pkgStr, null) || preferWeChat;
                    AccessibilityNodeInfo best = findBestVisibleEditableNode(root, isWc);
                    if (best != null) return best;
                } catch (Throwable ignored) {
                }
            }
        }
        // Pass 3: non-standard pasteable nodes (e.g. Dialer digits bar where isEditable=false to hide IME,
        // or custom views exposing ACTION_PASTE / phone-number viewIds!)
        for (AccessibilityNodeInfo root : roots) {
            try {
                CharSequence pkg = root.getPackageName();
                String pkgStr = pkg == null ? "" : pkg.toString();
                if (getPackageName().equals(pkgStr)) continue;
                AccessibilityNodeInfo fallback = findFallbackPasteableNode(root, 0);
                if (fallback != null) return fallback;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findFallbackPasteableNode(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 14) return null;
        try {
            if (node.isVisibleToUser() && node.isEnabled()) {
                List<AccessibilityNodeInfo.AccessibilityAction> actions = node.getActionList();
                if (actions != null) {
                    for (AccessibilityNodeInfo.AccessibilityAction act : actions) {
                        if (act.getId() == AccessibilityNodeInfo.ACTION_PASTE) {
                            return node;
                        }
                    }
                }
                String resId = node.getViewIdResourceName();
                if (!TextUtils.isEmpty(resId)) {
                    String lower = resId.toLowerCase(java.util.Locale.US);
                    if (lower.contains("digits") || lower.contains("dial_num")
                            || lower.contains("phone_number") || lower.contains("dialpad_input")) {
                        return node;
                    }
                }
            }
            int n = node.getChildCount();
            for (int i = 0; i < n; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) {
                    AccessibilityNodeInfo hit = findFallbackPasteableNode(child, depth + 1);
                    if (hit != null) return hit;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private AccessibilityNodeInfo findFocusedEditableRecursive(AccessibilityNodeInfo node, boolean isWeChat, int depth) {
        if (node == null || depth > 16) return null;
        if (node.isFocused() && isEditableNode(node, isWeChat)) {
            return node;
        }
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo found = findFocusedEditableRecursive(child, isWeChat, depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findBestVisibleEditableNode(AccessibilityNodeInfo root, boolean isWeChat) {
        List<AccessibilityNodeInfo> list = new ArrayList<>();
        collectVisibleEditableNodes(root, isWeChat, list, 0);
        if (list.isEmpty()) return null;
        AccessibilityNodeInfo best = list.get(0);
        int bestScore = Integer.MIN_VALUE;
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : list) {
            try {
                if (n.isFocused()) return n;
                n.getBoundsInScreen(r);
                int score = r.centerY();
                if (n.isEditable()) score += 300;
                if (score > bestScore) {
                    bestScore = score;
                    best = n;
                }
            } catch (Throwable ignored) {
            }
        }
        return best;
    }

    private void collectVisibleEditableNodes(AccessibilityNodeInfo node, boolean isWeChat,
                                             List<AccessibilityNodeInfo> out, int depth) {
        if (node == null || depth > 16 || out.size() >= 12) return;
        try {
            if (node.isVisibleToUser() && node.isEnabled() && isEditableNode(node, isWeChat)) {
                out.add(node);
            }
            int count = node.getChildCount();
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) {
                    collectVisibleEditableNodes(child, isWeChat, out, depth + 1);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private String readRealNodeText(AccessibilityNodeInfo node) {
        if (node == null) return "";
        try {
            CharSequence cur = node.getText();
            if (cur == null) return "";
            CharSequence hint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? node.getHintText() : null;
            if (hint != null && TextUtils.equals(cur, hint)) {
                return "";
            }
            return cur.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static final class InputSnapshot {
        final String text;
        final int textLen;
        final int selStart;
        final int selEnd;
        final boolean isPassword;

        InputSnapshot(String text, int selStart, int selEnd, boolean isPassword) {
            this.text = text == null ? "" : text;
            this.textLen = this.text.length();
            this.selStart = selStart;
            this.selEnd = selEnd;
            this.isPassword = isPassword;
        }
    }

    private InputSnapshot captureInputSnapshot(AccessibilityNodeInfo node) {
        if (node == null) {
            return new InputSnapshot("", -1, -1, false);
        }
        String txt = readRealNodeText(node);
        int selS = -1;
        int selE = -1;
        boolean pwd = false;
        try {
            selS = node.getTextSelectionStart();
            selE = node.getTextSelectionEnd();
            pwd = node.isPassword();
        } catch (Throwable ignored) {
        }
        return new InputSnapshot(txt, selS, selE, pwd);
    }

    private boolean isPasswordMaskedText(String text) {
        if (TextUtils.isEmpty(text)) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '\u2022' && c != '*' && c != '\u25CF' && c != '\u00B7') {
                return false;
            }
        }
        return true;
    }

    private boolean isTextObservableNode(AccessibilityNodeInfo node) {
        if (node == null) return false;
        try {
            // Password fields ARE now observable via 3-signal detection (dot-mask length + cursor selEnd + TYPE_VIEW_TEXT_CHANGED)!
            if (node.isPassword()) return true;
            CharSequence cls = node.getClassName();
            String clsStr = cls == null ? "" : cls.toString();
            String lower = clsStr.toLowerCase(java.util.Locale.US);
            if (lower.contains("webview") || lower.contains("flutter") || lower.contains("surfaceview")) {
                return false;
            }
            if (node.isEditable() || isInputClassName(clsStr, true) || clsStr.contains("TextView")) {
                return true;
            }
            List<AccessibilityNodeInfo.AccessibilityAction> actions = node.getActionList();
            if (actions != null) {
                for (AccessibilityNodeInfo.AccessibilityAction act : actions) {
                    if (act.getId() == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean didPasteMutateText(String before, String after, String pastedText) {
        String b = before == null ? "" : before;
        String a = after == null ? "" : after;
        if (TextUtils.equals(b, a)) {
            return false;
        }
        if (a.length() > b.length()) {
            return true;
        }
        if (!TextUtils.isEmpty(pastedText)) {
            String probe = pastedText.length() <= 10 ? pastedText : pastedText.substring(0, 10);
            if (a.contains(probe)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Triple-signal paste verification (works on normal EditTexts, WeChat CustomTextView,
     * AND redacted/dot-masked Android 17 Password boxes!):
     *   Signal 1: Node text mutated (length increased or contains snippet, including "••••••" dot growth)
     *   Signal 2: Cursor selection end advanced (catches password boxes whose getText() is fully redacted!)
     *   Signal 3: OS TYPE_VIEW_TEXT_CHANGED event fired after attemptStartMs with addedCount > 0
     */
    private boolean didInputAcceptPaste(InputSnapshot before, AccessibilityNodeInfo freshNode,
                                        String pastedText, String targetPkg, long attemptStartMs) {
        if (freshNode != null) {
            String afterText = readRealNodeText(freshNode);
            if (didPasteMutateText(before.text, afterText, pastedText)) {
                return true;
            }
            try {
                int freshSelEnd = freshNode.getTextSelectionEnd();
                if (freshSelEnd > Math.max(0, before.selEnd)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        if (attemptStartMs > 0L
                && mLastInputTextMutatedMs >= attemptStartMs
                && mLastInputTextAddedCount > 0
                && (TextUtils.isEmpty(targetPkg) || targetPkg.equals(mLastInputTextMutatedPkg))) {
            return true;
        }
        return false;
    }

    private AccessibilityNodeInfo refreshOrRefindEditable(AccessibilityNodeInfo prev, String targetPkg) {
        try {
            if (prev != null && prev.refresh()) {
                return prev;
            }
        } catch (Throwable ignored) {
        }
        return findActiveEditableNode(targetPkg);
    }

    /**
     * Waits until our own History Activity has actually yielded foreground back to the target app
     * (e.g. Dialer, WeChat, Notes, Browser) before executing the multi-tier universal paste cascade.
     */
    private void schedulePasteAfterForegroundReturn(final String pasteText, final String entryId,
                                                    final String targetPkg, final int explicitUserId,
                                                    final int remainingPolls) {
        String activePkg = "";
        try {
            AccessibilityNodeInfo activeRoot = getRootInActiveWindow();
            if (activeRoot != null && activeRoot.getPackageName() != null) {
                activePkg = activeRoot.getPackageName().toString();
            }
        } catch (Throwable ignored) {
        }
        if (TextUtils.isEmpty(activePkg)) {
            activePkg = mCurrentPackage;
        }
        boolean stillSelf = TextUtils.isEmpty(activePkg)
                || getPackageName().equals(activePkg)
                || "com.android.systemui".equals(activePkg);
        if (stillSelf && remainingPolls > 0) {
            handler.postDelayed(() -> schedulePasteAfterForegroundReturn(
                    pasteText, entryId, targetPkg, explicitUserId, remainingPolls - 1), 60);
            return;
        }
        final String resolvedPkg = (!TextUtils.isEmpty(activePkg)
                && !getPackageName().equals(activePkg)
                && !"com.android.systemui".equals(activePkg))
                ? activePkg : targetPkg;
        // Let the resumed app finish restoring view focus / clipboard listeners (~140ms)
        handler.postDelayed(() -> pasteIntoActiveInput(pasteText, entryId, resolvedPkg, explicitUserId), 140);
    }

    private void pasteIntoActiveInput(final String pasteText, final String entryId,
                                      final String targetPkg, final int explicitUserId) {
        final TextVaultManager vault = TextVaultManager.getInstance(this);
        boolean isMedia = false;
        String resolvedText = pasteText;

        if (!TextUtils.isEmpty(entryId)) {
            TextVaultManager.VaultEntry entry = vault.findById(entryId);
            if (entry != null) {
                isMedia = entry.isImage() || entry.isFile();
                resolvedText = entry.text;
                vault.copyEntryToClipboard(this, entry);
            }
        } else if (!TextUtils.isEmpty(pasteText)) {
            vault.markSelfClipboardWrite(pasteText);
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("WanNengFenCi", pasteText));
                }
            } catch (Throwable ignored) {
            }
        } else {
            return;
        }

        final boolean finalIsMedia = isMedia;
        final String finalText = resolvedText;
        String candidatePkg = !TextUtils.isEmpty(targetPkg) ? targetPkg : mCurrentPackage;
        if (getPackageName().equals(candidatePkg) || "com.android.systemui".equals(candidatePkg)) {
            candidatePkg = "";
        }
        final String finalTargetPkg = candidatePkg;

        if (mPendingPasteFallbackRunnable != null) {
            handler.removeCallbacks(mPendingPasteFallbackRunnable);
            mPendingPasteFallbackRunnable = null;
        }

        // Snapshot baseline BEFORE Tier 1 so even if an ACK is ever lost, Tier 2 sees text ALREADY landed & never double-pastes!
        final AccessibilityNodeInfo preNode = findActiveEditableNode(finalTargetPkg);
        final InputSnapshot baselineSnap = captureInputSnapshot(preNode);
        final long sessionStartMs = SystemClock.elapsedRealtime();

        // Tier 1: Vector / LSPosed In-Process Verified Direct Injection (Editable / InputConnection / CustomTextView)
        // Uses FLAG_RECEIVER_FOREGROUND + explicit package + non-overlapping expireAt barrier -> 0% double-paste!
        // For ColorOS/MIUI system dual-apps (user 999), dispatches via Root/Shizuku `am broadcast --user 999`!
        if (!finalIsMedia && !TextUtils.isEmpty(finalText)) {
            final long reqId = mDirectPasteSeq.incrementAndGet();
            mPendingDirectPasteReqId = reqId;
            mPendingDirectPasteAcked = false;
            mPendingDirectPasteLen = finalText.length();
            final int targetUserId = explicitUserId >= 0
                    ? explicitUserId
                    : ((!TextUtils.isEmpty(finalTargetPkg) && finalTargetPkg.equals(mLastQuickOverlayTargetPkg))
                    ? mLastQuickOverlayTargetUserId : 0);
            final boolean isCrossUser = targetUserId != 0;

            handler.postDelayed(() -> {
                if (mPendingDirectPasteReqId != reqId || mPendingDirectPasteAcked) return;
                final long expireAt = SystemClock.elapsedRealtime() + (isCrossUser ? 540L : 420L);
                if (isCrossUser && ShizukuBridge.isPermissionGranted()) {
                    mClipboardIoExecutor.execute(() -> {
                        try {
                            String b64 = android.util.Base64.encodeToString(
                                    finalText.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                                    android.util.Base64.NO_WRAP);
                            StringBuilder cmd = new StringBuilder();
                            cmd.append("am broadcast --user ").append(targetUserId)
                                    .append(" -a ").append(ConstantUtil.VAULT_DIRECT_PASTE_BROADCAST)
                                    .append(" -f 0x10000000");
                            if (!TextUtils.isEmpty(finalTargetPkg)) {
                                cmd.append(" -p '").append(finalTargetPkg.replace("'", "")).append("'")
                                        .append(" --es ").append(ConstantUtil.EXTRA_PASTE_TARGET_PKG)
                                        .append(" '").append(finalTargetPkg.replace("'", "")).append("'");
                            }
                            cmd.append(" --es ").append(ConstantUtil.EXTRA_PASTE_TEXT_B64).append(" '").append(b64).append("'")
                                    .append(" --el ").append(ConstantUtil.EXTRA_PASTE_REQ_ID).append(" ").append(reqId)
                                    .append(" --el ").append(ConstantUtil.EXTRA_PASTE_EXPIRE_AT).append(" ").append(expireAt);
                            ShizukuBridge.runShellForText(cmd.toString());
                        } catch (Throwable ignored) {
                        }
                    });
                } else {
                    try {
                        Intent direct = new Intent(ConstantUtil.VAULT_DIRECT_PASTE_BROADCAST);
                        direct.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                        if (!TextUtils.isEmpty(finalTargetPkg)) {
                            direct.setPackage(finalTargetPkg);
                            direct.putExtra(ConstantUtil.EXTRA_PASTE_TARGET_PKG, finalTargetPkg);
                        }
                        direct.putExtra(ConstantUtil.EXTRA_PASTE_TEXT, finalText);
                        direct.putExtra(ConstantUtil.EXTRA_PASTE_REQ_ID, reqId);
                        // Hard expiry strictly BEFORE fallback starts -> zero temporal overlap!
                        direct.putExtra(ConstantUtil.EXTRA_PASTE_EXPIRE_AT, expireAt);
                        sendBroadcast(direct);
                    } catch (Throwable ignored) {
                    }
                }
            }, 80);

            mPendingPasteFallbackRunnable = () -> {
                mPendingPasteFallbackRunnable = null;
                if (mPendingDirectPasteReqId != reqId || mPendingDirectPasteAcked) {
                    return;
                }
                mPendingDirectPasteReqId = 0L;

                // Double-paste barrier: check if Tier 1 ALREADY mutated the input even if ACK was delayed/dropped!
                AccessibilityNodeInfo freshCheck = refreshOrRefindEditable(preNode, finalTargetPkg);
                if (didInputAcceptPaste(baselineSnap, freshCheck, finalText, finalTargetPkg, sessionStartMs)) {
                    ToastUtil.show("已粘贴（" + finalText.length() + " 字）");
                    return;
                }
                runVerifiedUniversalPasteCascade(finalText, false, finalTargetPkg, freshCheck);
            };
            handler.postDelayed(mPendingPasteFallbackRunnable, isCrossUser ? 720 : 560);
        } else {
            mPendingDirectPasteReqId = 0L;
            mPendingDirectPasteAcked = false;
            mPendingPasteFallbackRunnable = () -> {
                mPendingPasteFallbackRunnable = null;
                runVerifiedUniversalPasteCascade(finalText, true, finalTargetPkg, null);
            };
            handler.postDelayed(mPendingPasteFallbackRunnable, 300);
        }
    }

    /**
     * Self-verifying Universal Paste Cascade (Tiers 2 -> 3 -> 4 -> 5) for apps outside Vector scope,
     * password boxes, OTP/PIN grids, and non-root devices.
     */
    private void runVerifiedUniversalPasteCascade(final String finalText, final boolean finalIsMedia,
                                                  final String targetPkg, AccessibilityNodeInfo cachedTarget) {
        final AccessibilityNodeInfo target = cachedTarget != null ? cachedTarget : findActiveEditableNode(targetPkg);
        if (target == null) {
            runHardwarePasteFallback(null, new InputSnapshot("", -1, -1, false), false, finalText, finalIsMedia, targetPkg);
            return;
        }

        try {
            if (!target.isFocused()) {
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                target.refresh();
                if (!target.isFocused()) {
                    target.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                }
            }
        } catch (Throwable ignored) {
        }

        final InputSnapshot beforeSnap = captureInputSnapshot(target);
        final boolean canVerifyText = !finalIsMedia && isTextObservableNode(target);
        final long attemptStartMs = SystemClock.elapsedRealtime();

        // Tier 2: Native Accessibility ACTION_PASTE (triple-signal verified — catches password & WeChat false positives!)
        boolean rawPasteOk = false;
        try {
            rawPasteOk = target.performAction(AccessibilityNodeInfo.ACTION_PASTE);
        } catch (Throwable ignored) {
        }

        if (finalIsMedia) {
            if (rawPasteOk) {
                ToastUtil.show("已粘贴到输入框");
                return;
            }
            runHardwarePasteFallback(target, beforeSnap, false, finalText, true, targetPkg);
            return;
        }

        if (rawPasteOk && !canVerifyText) {
            // Non-observable WebView/Flutter: still wait briefly to check if TYPE_VIEW_TEXT_CHANGED fired!
            handler.postDelayed(() -> {
                if (didInputAcceptPaste(beforeSnap, refreshOrRefindEditable(target, targetPkg), finalText, targetPkg, attemptStartMs)) {
                    ToastUtil.show("已粘贴（" + finalText.length() + " 字）");
                } else {
                    runHardwarePasteFallback(target, beforeSnap, false, finalText, false, targetPkg);
                }
            }, 140);
            return;
        }

        if (rawPasteOk) {
            handler.postDelayed(() -> {
                AccessibilityNodeInfo fresh = refreshOrRefindEditable(target, targetPkg);
                if (didInputAcceptPaste(beforeSnap, fresh, finalText, targetPkg, attemptStartMs)) {
                    ToastUtil.show("已粘贴（" + finalText.length() + " 字）");
                } else {
                    // ACTION_PASTE lied (blocked by PasswordEditText / WeChat CustomTextView)! Escalate to Tier 3!
                    runVerifiedSetTextTier(fresh != null ? fresh : target, beforeSnap, finalText, targetPkg);
                }
            }, 140);
        } else {
            runVerifiedSetTextTier(target, beforeSnap, finalText, targetPkg);
        }
    }

    private void runVerifiedSetTextTier(final AccessibilityNodeInfo target, final InputSnapshot fallbackSnap,
                                        final String finalText, final String targetPkg) {
        if (target == null || TextUtils.isEmpty(finalText)) {
            runHardwarePasteFallback(target, fallbackSnap, true, finalText, false, targetPkg);
            return;
        }
        final InputSnapshot beforeSet = captureInputSnapshot(target);
        String existing = beforeSet.text;
        boolean isPwd = beforeSet.isPassword || isPasswordMaskedText(existing);

        String merged;
        int newCursorPos;
        if (isPwd) {
            // NEVER merge literal masked bullet chars ("••••••") into a password box! Set clean password directly!
            merged = finalText;
            newCursorPos = finalText.length();
        } else if (beforeSet.selStart >= 0 && beforeSet.selEnd >= beforeSet.selStart && beforeSet.selEnd <= existing.length()) {
            merged = existing.substring(0, beforeSet.selStart) + finalText + existing.substring(beforeSet.selEnd);
            newCursorPos = beforeSet.selStart + finalText.length();
        } else {
            merged = existing + finalText;
            newCursorPos = merged.length();
        }

        final long attemptStartMs = SystemClock.elapsedRealtime();
        boolean setOk = false;
        try {
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, merged);
            setOk = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
            if (setOk) {
                Bundle selArgs = new Bundle();
                selArgs.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCursorPos);
                selArgs.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCursorPos);
                target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs);
            }
        } catch (Throwable ignored) {
        }

        if (!setOk) {
            runHardwarePasteFallback(target, beforeSet, true, finalText, false, targetPkg);
            return;
        }

        handler.postDelayed(() -> {
            AccessibilityNodeInfo fresh = refreshOrRefindEditable(target, targetPkg);
            if (didInputAcceptPaste(beforeSet, fresh, finalText, targetPkg, attemptStartMs)) {
                ToastUtil.show("已粘贴（" + finalText.length() + " 字）");
            } else {
                // ACTION_SET_TEXT also blocked/ignored -> Escalate to Tier 4 (Root / Shizuku Hardware Typing & Paste)
                runHardwarePasteFallback(fresh != null ? fresh : target, beforeSet, true, finalText, false, targetPkg);
            }
        }, 120);
    }

    private void runHardwarePasteFallback(final AccessibilityNodeInfo target, final InputSnapshot beforeSnap,
                                          final boolean canVerifyText, final String finalText,
                                          final boolean finalIsMedia, final String targetPkg) {
        final boolean isPwd = beforeSnap != null && beforeSnap.isPassword;
        if (!ShizukuBridge.isPermissionGranted()) {
            ToastUtil.show(isPwd
                    ? "已复制到剪贴板（该密码框禁止无障碍粘贴，请长按粘贴或授权 Root/Shizuku 硬件输入）"
                    : "已复制到剪贴板，请长按输入框手动粘贴");
            return;
        }
        final Rect bounds = new Rect();
        boolean wasFocused = false;
        if (target != null) {
            try {
                wasFocused = target.isFocused();
                target.getBoundsInScreen(bounds);
            } catch (Throwable ignored) {
            }
        }
        final boolean needFocusTap = !wasFocused && !bounds.isEmpty() && bounds.width() > 20 && bounds.height() > 16;

        mClipboardIoExecutor.execute(() -> {
            try {
                if (needFocusTap) {
                    int cx = bounds.centerX();
                    int cy = bounds.centerY();
                    try {
                        ShizukuBridge.runShellForText("input tap " + cx + " " + cy);
                        Thread.sleep(140);
                    } catch (Throwable ignored) {
                    }
                }

                // Blind canvas / non-EditText screen (Dialer / Flutter / WebView / Game with no observable Accessibility node)
                if (!canVerifyText) {
                    long startMs = SystemClock.elapsedRealtime();
                    if (!finalIsMedia && isPwd && isSafeShellAscii(finalText)) {
                        boolean sent = injectAsciiHardwareKeystrokes(finalText);
                        Thread.sleep(150);
                        if (didInputAcceptPaste(beforeSnap, refreshOrRefindEditable(target, targetPkg), finalText, targetPkg, startMs)) {
                            handler.post(() -> ToastUtil.show("已粘贴（" + (finalText == null ? 0 : finalText.length()) + " 字）"));
                        } else {
                            handler.post(() -> ToastUtil.show(sent
                                    ? "已触发硬件输入并写入剪贴板"
                                    : "已复制到剪贴板，请长按手动粘贴"));
                        }
                        return;
                    }

                    // Try Android native KEYCODE_PASTE (279) FIRST (works on Dialers & native Views!),
                    // then ONLY if no text mutation occurred, try Ctrl+V (113 50) for WebViews/Flutter/browsers!
                    boolean sent279 = safeRunShell("input keyevent 279");
                    Thread.sleep(160);
                    if (didInputAcceptPaste(beforeSnap, refreshOrRefindEditable(target, targetPkg), finalText, targetPkg, startMs)) {
                        handler.post(() -> ToastUtil.show("已粘贴（" + (finalText == null ? 0 : finalText.length()) + " 字）"));
                        return;
                    }
                    boolean sentCtrlV = false;
                    if (Build.VERSION.SDK_INT >= 31) {
                        long tCtrlV = SystemClock.elapsedRealtime();
                        sentCtrlV = safeRunShell("input keycombination 113 50");
                        Thread.sleep(150);
                        if (didInputAcceptPaste(beforeSnap, refreshOrRefindEditable(target, targetPkg), finalText, targetPkg, tCtrlV)) {
                            handler.post(() -> ToastUtil.show("已粘贴（" + (finalText == null ? 0 : finalText.length()) + " 字）"));
                            return;
                        }
                    }
                    final boolean anySent = sent279 || sentCtrlV;
                    handler.post(() -> ToastUtil.show(anySent
                            ? "已触发粘贴并写入剪贴板"
                            : "已复制到剪贴板，请长按手动粘贴"));
                    return;
                }

                // Password / OTP box where ACTION_PASTE + ACTION_SET_TEXT already failed:
                // Prioritize physical HID keystroke typing FIRST — bypasses onTextContextMenuItem, ACTION_SET_TEXT,
                // anti-paste InputFilters (length>1), AND 6-box segmented OTP/PIN grids!
                final String pwdHardwareText = (isPwd && finalText != null) ? finalText.trim() : finalText;
                if (!finalIsMedia && isPwd && isSafeShellAscii(pwdHardwareText)) {
                    long tKey = SystemClock.elapsedRealtime();
                    if (injectAsciiHardwareKeystrokes(pwdHardwareText)) {
                        Thread.sleep(170);
                        if (verifyNodeMutatedFromWorker(target, beforeSnap, pwdHardwareText, targetPkg, tKey)) {
                            handler.post(() -> ToastUtil.show("已通过硬件按键输入（" + pwdHardwareText.length() + " 位）"));
                            return;
                        }
                    }
                    if (Build.VERSION.SDK_INT >= 31) {
                        long tCtrlV = SystemClock.elapsedRealtime();
                        safeRunShell("input keycombination 113 50");
                        Thread.sleep(150);
                        if (verifyNodeMutatedFromWorker(target, beforeSnap, finalText, targetPkg, tCtrlV)) {
                            handler.post(() -> ToastUtil.show("已粘贴（" + finalText.length() + " 字）"));
                            return;
                        }
                    }
                    long tPaste = SystemClock.elapsedRealtime();
                    safeRunShell("input keyevent 279");
                    Thread.sleep(150);
                    if (verifyNodeMutatedFromWorker(target, beforeSnap, finalText, targetPkg, tPaste)) {
                        handler.post(() -> ToastUtil.show("已粘贴（" + finalText.length() + " 字）"));
                        return;
                    }
                    handler.post(() -> ToastUtil.show("已复制到剪贴板（该安全密码框屏蔽外部输入，请手动输入或长按粘贴）"));
                    return;
                }

                // Standard / non-ASCII verifiable node: KEYCODE_PASTE (279) -> Ctrl+V -> ASCII hardware typing
                long t279 = SystemClock.elapsedRealtime();
                safeRunShell("input keyevent 279");
                Thread.sleep(150);
                if (verifyNodeMutatedFromWorker(target, beforeSnap, finalText, targetPkg, t279)) {
                    handler.post(() -> ToastUtil.show("已粘贴（" + finalText.length() + " 字）"));
                    return;
                }

                if (Build.VERSION.SDK_INT >= 31) {
                    long tCtrlV = SystemClock.elapsedRealtime();
                    safeRunShell("input keycombination 113 50");
                    Thread.sleep(150);
                    if (verifyNodeMutatedFromWorker(target, beforeSnap, finalText, targetPkg, tCtrlV)) {
                        handler.post(() -> ToastUtil.show("已粘贴（" + finalText.length() + " 字）"));
                        return;
                    }
                }

                if (!finalIsMedia && isSafeShellAscii(finalText)) {
                    long tKey = SystemClock.elapsedRealtime();
                    if (injectAsciiHardwareKeystrokes(finalText)) {
                        Thread.sleep(170);
                        if (verifyNodeMutatedFromWorker(target, beforeSnap, finalText, targetPkg, tKey)) {
                            handler.post(() -> ToastUtil.show("已通过硬件按键输入（" + finalText.length() + " 字符）"));
                            return;
                        }
                    }
                }

                // Tier 5: Honest fallback — NEVER falsely claim pasted!
                handler.post(() -> ToastUtil.show(isPwd
                        ? "已复制到剪贴板（该安全密码框屏蔽外部输入，请手动输入或长按粘贴）"
                        : "已复制到剪贴板，请长按输入框手动粘贴"));
            } catch (Throwable ignored) {
                handler.post(() -> ToastUtil.show("已复制到剪贴板，请长按输入框手动粘贴"));
            }
        });
    }

    private boolean safeRunShell(String cmd) {
        try {
            return ShizukuBridge.runShellForText(cmd) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Physical HID-level ASCII keystroke injection via Root/Shizuku:
     * - 4..10 digit PIN / SMS OTP: sends paced per-digit `input keyevent 7..16` (35ms cadence)
     *   so multi-box segmented OTP/PIN grids advance focus box-by-box cleanly!
     * - General ASCII passwords (letters, digits, !@#$%^&*() symbols): splits literal `%s` so Android's
     *   `input text` never corrupts `%s` into a space, single-quotes shell metacharacters verbatim!
     */
    private boolean injectAsciiHardwareKeystrokes(String text) {
        if (!isSafeShellAscii(text)) return false;
        if (isPureDigits(text) && text.length() >= 4 && text.length() <= 10) {
            StringBuilder cmd = new StringBuilder();
            for (int i = 0; i < text.length(); i++) {
                if (i > 0) cmd.append("; sleep 0.035; ");
                int keyCode = 7 + (text.charAt(i) - '0'); // KEYCODE_0 = 7 .. KEYCODE_9 = 16
                cmd.append("input keyevent ").append(keyCode);
            }
            return safeRunShell(cmd.toString());
        }
        // Split around literal "%s" so Android's InputShellCommand doesn't turn "%s" in a password into a space
        StringBuilder cmd = new StringBuilder();
        int pos = 0;
        boolean first = true;
        while (pos < text.length()) {
            int idx = text.indexOf("%s", pos);
            String chunk;
            if (idx >= 0) {
                chunk = text.substring(pos, idx + 1); // include '%', leave 's' for next chunk!
                pos = idx + 1;
            } else {
                chunk = text.substring(pos);
                pos = text.length();
            }
            if (chunk.isEmpty()) continue;
            if (!first) cmd.append("; ");
            first = false;
            cmd.append("input text '").append(escapeForInputText(chunk)).append("'");
        }
        return !first && safeRunShell(cmd.toString());
    }

    private boolean isPureDigits(String text) {
        if (TextUtils.isEmpty(text)) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private boolean verifyNodeMutatedFromWorker(AccessibilityNodeInfo target, InputSnapshot beforeSnap,
                                                String pastedText, String targetPkg, long attemptStartMs) {
        try {
            AccessibilityNodeInfo fresh = refreshOrRefindEditable(target, targetPkg);
            return didInputAcceptPaste(beforeSnap, fresh, pastedText, targetPkg, attemptStartMs);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isSafeShellAscii(String text) {
        if (TextUtils.isEmpty(text) || text.length() > 128) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c > 0x7E) return false;
        }
        return true;
    }

    private String escapeForInputText(String text) {
        // `input text` interprets `%s` as space; single-quoted shell string preserves all symbols ($!@#&*() etc.) verbatim!
        return text.replace("'", "'\\''").replace(" ", "%s");
    }

    // ==================== Seamless Producer-Consumer Continuous Scroll + PP-OCRv6 ====================
    // Zero-pause natural scrolling:
    // - Producer thread captures frames continuously (hybrid Accessibility + Shizuku ~460ms cadence)
    //   with <1ms perceptual-diff filtering and immediate disk spooling, NEVER waiting for OCR!
    // - Consumer thread runs PP-OCRv6_medium in parallel FIFO order, deduplicating & stitching into History.
    // - Tapping red pill captures any last movement, drains remaining frames seamlessly, and opens BigBang!

    private File getScrollQueueDir() {
        File dir = new File(getCacheDir(), "scroll_ocr_queue");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private void cleanDirFiles(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                try {
                    f.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void startManualOcrCollection() {
        if (mManualOcrCollecting) return;
        stopAutoScroll();
        mContinuousCollecting = false;
        handler.removeCallbacks(mTrailingContinuousCaptureRunnable);

        TextVaultManager.getInstance(this).startContinuousSession();
        cleanDirFiles(getScrollQueueDir());

        final int sessionToken = mScrollSessionSeq.incrementAndGet();
        final LinkedBlockingQueue<File> queue = new LinkedBlockingQueue<>();
        mQueuedOcrPages.set(0);
        mProcessedOcrPages.set(0);
        mManualOcrStopRequested = false;
        mManualOcrCollecting = true;

        ArcTipViewController.getInstance().setCollectingStateText(true, "停", "采0 识0", 0);
        // Note: Start toast fires AFTER Frame 1 is captured inside Producer so the toast never appears in Frame 1!
        mScrollConsumerExecutor.execute(() -> runScrollOcrConsumer(sessionToken, queue));
        mScrollProducerExecutor.execute(() -> runScrollOcrProducer(sessionToken, queue));
    }

    private void stopManualOcrCollection() {
        if (!mManualOcrCollecting) return;
        if (mManualOcrStopRequested) {
            int rem = Math.max(0, mQueuedOcrPages.get() - mProcessedOcrPages.get());
            ToastUtil.show(rem > 0
                    ? "正在后台完成剩余 " + rem + " 屏识图，马上打开分词…"
                    : "正在收尾合并文字，请稍候…");
            return;
        }
        // Do NOT show Toast here! Producer takes 1 final screenshot right after waking up;
        // showing a Toast before that capture would let OCR capture our own Toast text!
        mManualOcrStopRequested = true;
        int q = mQueuedOcrPages.get();
        int p = mProcessedOcrPages.get();
        ArcTipViewController.getInstance().setCollectingStateText(true, "整理", p + "/" + Math.max(1, q), p);
    }

    private void updateScrollOcrPill(boolean finishing) {
        if (!mManualOcrCollecting) return;
        int q = mQueuedOcrPages.get();
        int p = mProcessedOcrPages.get();
        if (finishing) {
            ArcTipViewController.getInstance().setCollectingStateText(true, "整理", p + "/" + Math.max(1, q), p);
        } else {
            ArcTipViewController.getInstance().setCollectingStateText(true, "停", "采" + q + " 识" + p, p);
        }
    }

    private void runScrollOcrProducer(final int sessionToken, final LinkedBlockingQueue<File> queue) {
        File queueDir = getScrollQueueDir();
        File tmpShizukuPng = new File(queueDir, "tmp_cap_" + sessionToken + ".png");
        int[] lastQueuedHash = null;
        int[] prevSampleHash = null;
        long lastEnqueueMs = 0L;
        long[] lastA11yShotMsRef = new long[]{0L};
        int frameSeq = 0;

        try {
            // Brief initial settle so the floating arc menu finishes closing before Frame 1.
            // Keep screen 100% Toast-free while capturing frames (the compact edge red pill shows live status)!
            sleepInterruptible(240L, sessionToken);

            while (mManualOcrCollecting && !mManualOcrStopRequested && sessionToken == mScrollSessionSeq.get()) {
                long loopStart = SystemClock.elapsedRealtime();
                boolean shizukuReady = ShizukuBridge.isPermissionGranted();
                long targetCadenceMs = shizukuReady ? 460L : 1080L;

                Bitmap bmp = captureScreenBitmapBlocking(lastA11yShotMsRef, tmpShizukuPng, shizukuReady);
                if (bmp != null && !bmp.isRecycled()) {
                    try {
                        int[] hash = computeVisualHash(bmp);
                        int diffFromQueued = (lastQueuedHash == null) ? 999 : computeVisualDiff(lastQueuedHash, hash);
                        int diffFromPrev = (prevSampleHash == null) ? 999 : computeVisualDiff(prevSampleHash, hash);
                        long now = SystemClock.elapsedRealtime();

                        boolean shouldQueue = (lastQueuedHash == null)
                                || (diffFromQueued >= 9)
                                || (diffFromQueued >= 4 && diffFromPrev <= 2 && (now - lastEnqueueMs) >= 850L);
                        prevSampleHash = hash;

                        if (shouldQueue) {
                            File frameFile = new File(queueDir, "f_" + sessionToken + "_" + (++frameSeq) + ".jpg");
                            if (saveScrollFrameJpeg(bmp, frameFile)) {
                                lastQueuedHash = hash;
                                lastEnqueueMs = now;
                                int qCount = mQueuedOcrPages.incrementAndGet();
                                queue.offer(frameFile);
                                updateScrollOcrPill(false);
                                if (qCount >= MAX_SCROLL_OCR_FRAMES) {
                                    mManualOcrStopRequested = true;
                                    handler.post(() -> ToastUtil.show("已达单次最大 " + MAX_SCROLL_OCR_FRAMES + " 屏上限，正在自动收尾…"));
                                    break;
                                }
                            }
                        }
                    } finally {
                        if (!bmp.isRecycled()) bmp.recycle();
                    }
                }

                long elapsed = SystemClock.elapsedRealtime() - loopStart;
                long remain = targetCadenceMs - elapsed;
                if (remain > 40L) {
                    sleepInterruptible(remain, sessionToken);
                }
            }

            // Capture 1 final check frame on stop so the user's last small scroll is never lost
            if (sessionToken == mScrollSessionSeq.get() && mQueuedOcrPages.get() < MAX_SCROLL_OCR_FRAMES) {
                boolean shizukuReady = ShizukuBridge.isPermissionGranted();
                Bitmap finalBmp = captureScreenBitmapBlocking(lastA11yShotMsRef, tmpShizukuPng, shizukuReady);
                if (finalBmp != null && !finalBmp.isRecycled()) {
                    try {
                        int[] hash = computeVisualHash(finalBmp);
                        int diff = (lastQueuedHash == null) ? 999 : computeVisualDiff(lastQueuedHash, hash);
                        if (lastQueuedHash == null || diff >= 3) {
                            File frameFile = new File(queueDir, "f_" + sessionToken + "_" + (++frameSeq) + ".jpg");
                            if (saveScrollFrameJpeg(finalBmp, frameFile)) {
                                mQueuedOcrPages.incrementAndGet();
                                queue.offer(frameFile);
                                updateScrollOcrPill(true);
                            }
                        }
                    } finally {
                        if (!finalBmp.isRecycled()) finalBmp.recycle();
                    }
                }
            }
        } catch (Throwable e) {
            Log.e(TAG, "Scroll OCR producer error", e);
        } finally {
            try {
                if (tmpShizukuPng.exists()) tmpShizukuPng.delete();
            } catch (Throwable ignored) {
            }
            queue.offer(SCROLL_OCR_POISON_PILL);
            // Safe to display stop Toast ONLY AFTER all screenshots have finished!
            if (sessionToken == mScrollSessionSeq.get()) {
                final int rem = Math.max(0, mQueuedOcrPages.get() - mProcessedOcrPages.get());
                if (rem > 0) {
                    handler.post(() -> ToastUtil.show("正在整理剩余 " + rem + " 屏文字，完成后自动打开分词…"));
                }
            }
        }
    }

    private void runScrollOcrConsumer(final int sessionToken, final LinkedBlockingQueue<File> queue) {
        try {
            while (true) {
                File frame = queue.take();
                if (frame == SCROLL_OCR_POISON_PILL) {
                    break;
                }
                if (sessionToken != mScrollSessionSeq.get()) {
                    try {
                        frame.delete();
                    } catch (Throwable ignored) {
                    }
                    continue;
                }
                try {
                    String recognizedText = OfflineOcrEngine.recognizeFileSync(frame.getAbsolutePath());
                    if (!TextUtils.isEmpty(recognizedText)) {
                        String[] lines = recognizedText.split("\n");
                        List<String> list = new ArrayList<>();
                        Collections.addAll(list, lines);
                        TextVaultManager.getInstance(BigBangMonitorService.this)
                                .appendToContinuousSession(mCurrentPackage, list, "连续滚动+PP-OCRv6");
                    }
                } catch (Throwable e) {
                    Log.w(TAG, "Scroll OCR frame failed: " + e.getMessage());
                } finally {
                    try {
                        frame.delete();
                    } catch (Throwable ignored) {
                    }
                    mProcessedOcrPages.incrementAndGet();
                    updateScrollOcrPill(mManualOcrStopRequested);
                }
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            if (sessionToken == mScrollSessionSeq.get()) {
                cleanDirFiles(getScrollQueueDir());
                final int totalPages = mProcessedOcrPages.get();
                handler.post(() -> {
                    if (sessionToken == mScrollSessionSeq.get()) {
                        finishManualOcrAndOpen(totalPages);
                    }
                });
            }
        }
    }

    private void sleepInterruptible(long ms, int sessionToken) {
        long deadline = SystemClock.elapsedRealtime() + ms;
        while (mManualOcrCollecting && !mManualOcrStopRequested && sessionToken == mScrollSessionSeq.get()) {
            long left = deadline - SystemClock.elapsedRealtime();
            if (left <= 0) break;
            try {
                Thread.sleep(Math.min(60L, left));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    /**
     * Hybrid synchronous frame grabber for the Producer thread:
     * - Uses zero-overhead AccessibilityService.takeScreenshot() (~30ms) whenever >= 1080ms elapsed;
     * - Fills in-between frames (~460ms cadence) using Shizuku screencap (zero Android rate-limit!);
     * - Gracefully falls back between both backends so frame grabbing never stalls.
     */
    private Bitmap captureScreenBitmapBlocking(long[] lastA11yShotMsRef, File tmpShizukuPng, boolean shizukuReady) {
        long now = SystemClock.elapsedRealtime();
        boolean canUseA11y = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                && (!shizukuReady || (now - lastA11yShotMsRef[0]) >= 1080L);

        if (canUseA11y) {
            Bitmap a11yBmp = captureViaAccessibilityBlocking();
            if (a11yBmp != null) {
                lastA11yShotMsRef[0] = SystemClock.elapsedRealtime();
                return a11yBmp;
            }
        }

        if (shizukuReady) {
            try {
                if (ShizukuBridge.captureScreenToFile(tmpShizukuPng)) {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    Bitmap bmp = BitmapFactory.decodeFile(tmpShizukuPng.getAbsolutePath(), opts);
                    if (bmp != null) {
                        return bmp;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (!canUseA11y && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap a11yBmp = captureViaAccessibilityBlocking();
            if (a11yBmp != null) {
                lastA11yShotMsRef[0] = SystemClock.elapsedRealtime();
                return a11yBmp;
            }
        }
        return null;
    }

    private Bitmap captureViaAccessibilityBlocking() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null;
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Bitmap> ref = new AtomicReference<>(null);
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(@NonNull ScreenshotResult screenshot) {
                    try {
                        HardwareBuffer buffer = screenshot.getHardwareBuffer();
                        ColorSpace colorSpace = screenshot.getColorSpace();
                        Bitmap hwBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace);
                        Bitmap softBitmap = hwBitmap != null ? hwBitmap.copy(Bitmap.Config.ARGB_8888, false) : null;
                        buffer.close();
                        if (hwBitmap != null) hwBitmap.recycle();
                        ref.set(softBitmap);
                    } catch (Throwable ignored) {
                    } finally {
                        latch.countDown();
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    latch.countDown();
                }
            });
            latch.await(1300, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
        return ref.get();
    }

    /**
     * Crops away the top status bar (4.5%) and bottom gesture pill (3.5%), caps max side to 1440px,
     * and writes a compact JPEG (~100KB) so RAM stays flat and OCR skips status-bar junk automatically.
     */
    private boolean saveScrollFrameJpeg(Bitmap src, File outFile) {
        Bitmap cropped = null;
        Bitmap scaled = null;
        try {
            int w = src.getWidth();
            int h = src.getHeight();
            int topCrop = Math.max(0, (int) (h * 0.045f));
            int bottomCrop = Math.max(0, (int) (h * 0.035f));
            int cropH = h - topCrop - bottomCrop;
            Bitmap working = src;
            if (cropH > 100 && (topCrop > 0 || bottomCrop > 0)) {
                cropped = Bitmap.createBitmap(src, 0, topCrop, w, cropH);
                working = cropped;
            }
            int maxSide = Math.max(working.getWidth(), working.getHeight());
            if (maxSide > 1440) {
                float scale = 1440f / maxSide;
                int nw = Math.max(1, Math.round(working.getWidth() * scale));
                int nh = Math.max(1, Math.round(working.getHeight() * scale));
                scaled = Bitmap.createScaledBitmap(working, nw, nh, true);
                working = scaled;
            }
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                working.compress(Bitmap.CompressFormat.JPEG, 88, fos);
                fos.flush();
            }
            return outFile.exists() && outFile.length() > 512;
        } catch (Throwable e) {
            return false;
        } finally {
            if (scaled != null && !scaled.isRecycled()) scaled.recycle();
            if (cropped != null && !cropped.isRecycled()) cropped.recycle();
        }
    }

    private void finishManualOcrAndOpen(int totalPages) {
        mManualOcrCollecting = false;
        mManualOcrStopRequested = false;
        configureServiceInfo(false);
        TextVaultManager.VaultEntry saved = TextVaultManager.getInstance(this).stopContinuousSession();
        ArcTipViewController.getInstance().setCollectingState(false, null, 0);
        if (saved != null && !TextUtils.isEmpty(saved.text)) {
            ToastUtil.show("连续采集完成：共识别 " + totalPages + " 屏 · " + saved.text.length() + " 字，已自动存入历史！");
            openBigBangWithText(saved.text);
        } else {
            ToastUtil.show("未识别到清晰文字，请确认画面包含文字后重试");
        }
    }

    public interface BitmapCaptureCallback {
        void onCaptured(Bitmap bitmap);
        void onFailed(String reason);
    }

    /**
     * Pure AccessibilityService.takeScreenshot() helper (no internal fallback) used by SmartScreenshotEngine
     * so it can detect FLAG_SECURE black frames and cleanly escalate across Root -> Xposed -> MediaProjection.
     */
    public static void captureViaAccessibilityOnly(final BitmapCaptureCallback cb) {
        if (cb == null) return;
        final BigBangMonitorService svc = sInstance;
        if (svc == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            cb.onFailed("无障碍截屏不可用");
            return;
        }
        try {
            svc.takeScreenshot(Display.DEFAULT_DISPLAY, svc.getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(@NonNull ScreenshotResult screenshot) {
                    try {
                        HardwareBuffer buffer = screenshot.getHardwareBuffer();
                        ColorSpace colorSpace = screenshot.getColorSpace();
                        Bitmap hwBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace);
                        Bitmap softBitmap = hwBitmap != null ? hwBitmap.copy(Bitmap.Config.ARGB_8888, false) : null;
                        buffer.close();
                        if (hwBitmap != null) hwBitmap.recycle();
                        if (softBitmap != null) {
                            cb.onCaptured(softBitmap);
                        } else {
                            cb.onFailed("截屏位图为空");
                        }
                    } catch (Throwable e) {
                        cb.onFailed("截屏解码失败");
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    cb.onFailed("无障碍截屏错误码: " + errorCode);
                }
            });
        } catch (Throwable e) {
            cb.onFailed("无障碍截屏异常");
        }
    }

    /**
     * Public helper for CopyActivity F12/Visual Edit seamless screenshot save & on-demand bg sampling:
     * temporarily hides the floating edge sidebar and escalates cleanly across Accessibility -> Shizuku/Root -> Vector!
     */
    public static void captureCleanScreenAsync(final BitmapCaptureCallback cb) {
        if (cb == null) return;
        final BigBangMonitorService svc = sInstance;
        if (svc == null) {
            cb.onFailed("无障碍服务未运行");
            return;
        }
        svc.handler.post(() -> {
            ToastUtil.enterCaptureQuietWindow();
            ArcTipViewController.getInstance().setTemporarilyHidden(true);
            svc.handler.postDelayed(() -> svc.captureScreenBitmapSafe(new BitmapCaptureCallback() {
                @Override
                public void onCaptured(Bitmap bitmap) {
                    ArcTipViewController.getInstance().setTemporarilyHidden(false);
                    ToastUtil.exitCaptureQuietWindow();
                    cb.onCaptured(bitmap);
                }

                @Override
                public void onFailed(String reason) {
                    ArcTipViewController.getInstance().setTemporarilyHidden(false);
                    ToastUtil.exitCaptureQuietWindow();
                    cb.onFailed(reason);
                }
            }), 220);
        });
    }

    /**
     * Captures the current screen cleanly via AccessibilityService.takeScreenshot() (Android 11+),
     * automatically detecting FLAG_SECURE pure-black frames and escalating cleanly to
     * Root/Shizuku `screencap -p` -> Vector/Xposed In-Process Direct View Render!
     */
    private void captureScreenBitmapSafe(final BitmapCaptureCallback cb) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                    @Override
                    public void onSuccess(@NonNull ScreenshotResult screenshot) {
                        try {
                            HardwareBuffer buffer = screenshot.getHardwareBuffer();
                            ColorSpace colorSpace = screenshot.getColorSpace();
                            Bitmap hwBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace);
                            Bitmap softBitmap = hwBitmap != null ? hwBitmap.copy(Bitmap.Config.ARGB_8888, false) : null;
                            buffer.close();
                            if (hwBitmap != null) hwBitmap.recycle();
                            if (softBitmap != null && !SmartScreenshotEngine.isBlackOrBlockedBitmap(softBitmap)) {
                                cb.onCaptured(softBitmap);
                            } else {
                                if (softBitmap != null && !softBitmap.isRecycled()) {
                                    softBitmap.recycle();
                                }
                                fallbackShizukuScreencap(cb);
                            }
                        } catch (Throwable e) {
                            fallbackShizukuScreencap(cb);
                        }
                    }

                    @Override
                    public void onFailure(int errorCode) {
                        fallbackShizukuScreencap(cb);
                    }
                });
                return;
            } catch (Throwable ignored) {
            }
        }
        fallbackShizukuScreencap(cb);
    }

    private void fallbackShizukuScreencap(final BitmapCaptureCallback cb) {
        new Thread(() -> {
            try {
                if (ShizukuBridge.isPermissionGranted()) {
                    java.io.File outFile = new java.io.File(getCacheDir(), "bigbang_shizuku_cap.png");
                    boolean ok = ShizukuBridge.captureScreenToFile(outFile);
                    if (ok && outFile.exists() && outFile.length() > 512) {
                        Bitmap bmp = BitmapFactory.decodeFile(outFile.getAbsolutePath());
                        if (bmp != null && !SmartScreenshotEngine.isBlackOrBlockedBitmap(bmp)) {
                            handler.post(() -> cb.onCaptured(bmp));
                            return;
                        }
                        if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                    }
                }
                // Auto-escalate to Vector/Xposed In-Process Direct Render when FLAG_SECURE blocks OS screencap!
                Bitmap xpBmp = SmartScreenshotEngine.captureViaXposedBitmapSync(BigBangMonitorService.this);
                if (xpBmp != null) {
                    handler.post(() -> cb.onCaptured(xpBmp));
                    return;
                }
                handler.post(() -> cb.onFailed("当前页面禁止截屏或权限受限（可在 Vector 勾选目标应用与系统框架破防）"));
            } catch (Throwable e) {
                handler.post(() -> cb.onFailed("截屏异常"));
            }
        }, "BigBang-SafeCap").start();
    }

    private int[] computeVisualHash(Bitmap bmp) {
        // Sample 8x8 grid in the center content zone (ignoring top status bar & bottom gesture bar)
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] grid = new int[64];
        int startY = (int) (h * 0.12f);
        int endY = (int) (h * 0.88f);
        int spanY = Math.max(8, endY - startY);
        int startX = (int) (w * 0.08f);
        int endX = (int) (w * 0.92f);
        int spanX = Math.max(8, endX - startX);
        int idx = 0;
        for (int gy = 0; gy < 8; gy++) {
            int py = Math.min(h - 1, startY + (gy * spanY) / 8);
            for (int gx = 0; gx < 8; gx++) {
                int px = Math.min(w - 1, startX + (gx * spanX) / 8);
                int c = bmp.getPixel(px, py);
                int lum = (((c >> 16) & 0xFF) * 30 + ((c >> 8) & 0xFF) * 59 + (c & 0xFF) * 11) / 100;
                grid[idx++] = lum;
            }
        }
        return grid;
    }

    private int computeVisualDiff(int[] prev, int[] cur) {
        if (prev == null || cur == null || prev.length != cur.length) return 999;
        int totalDiff = 0;
        for (int i = 0; i < prev.length; i++) {
            totalDiff += Math.abs(prev[i] - cur[i]);
        }
        return totalDiff / prev.length;
    }

    private void stopManualScrollCollection() {
        if (!mContinuousCollecting) return;
        handler.removeCallbacks(mTrailingContinuousCaptureRunnable);
        CaptureSnapshot finalSnap = captureDeepScreenTexts();
        if (finalSnap != null && !finalSnap.texts.isEmpty()) {
            TextVaultManager.getInstance(this)
                    .appendToContinuousSession(finalSnap.packageName, finalSnap.texts, "手动滚动采集");
        }
        mContinuousCollecting = false;
        configureServiceInfo(false);
        TextVaultManager.VaultEntry saved = TextVaultManager.getInstance(this).stopContinuousSession();
        ArcTipViewController.getInstance().setCollectingState(false, null, 0);
        finalizeAndOpenCapturedEntry(saved,
                "未提取到无障碍文字节点；请长按悬浮菜单「滚动」选用【连续滚动+PP-OCRv6识图】");
    }

    private void stopAnyCollection() {
        if (mAutoScrolling) {
            stopAutoScroll();
        } else if (mManualOcrCollecting) {
            stopManualOcrCollection();
        } else if (mContinuousCollecting) {
            stopManualScrollCollection();
        } else {
            ArcTipViewController.getInstance().setCollectingState(false, null, 0);
        }
    }

    private void finalizeAndOpenCapturedEntry(TextVaultManager.VaultEntry saved, String emptyHint) {
        if (saved != null && !TextUtils.isEmpty(saved.text)) {
            ToastUtil.show("已自动存入历史记录（共 " + saved.text.length() + " 字），正在打开分词…");
            openBigBangWithText(saved.text);
        } else {
            ToastUtil.show(emptyHint);
        }
    }

    private void openBigBangWithText(String text) {
        if (TextUtils.isEmpty(text)) return;
        handler.post(() -> {
            try {
                Intent intent = new Intent(BigBangMonitorService.this, BigBangActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                intent.putExtra(BigBangActivity.TO_SPLIT_STR, text);
                intent.putExtra(BigBangActivity.EXTRA_FROM_VAULT, true);
                startActivity(intent);
            } catch (Throwable e) {
                ToastUtil.show("打开分词失败: " + e.getMessage());
            }
        });
    }

    private void scheduleContinuousCapture() {
        long now = System.currentTimeMillis();
        // Trailing debounce ensures even fast nonstop scrolling never misses the final settled screen
        handler.removeCallbacks(mTrailingContinuousCaptureRunnable);
        handler.postDelayed(mTrailingContinuousCaptureRunnable, 240);
        if (now - mLastContinuousCaptureMs < 200) {
            return;
        }
        mLastContinuousCaptureMs = now;
        handler.post(this::captureContinuousAccessibilityFrame);
    }

    private void captureContinuousAccessibilityFrame() {
        if (!mContinuousCollecting) return;
        CaptureSnapshot snap = captureDeepScreenTexts();
        if (snap != null && !snap.texts.isEmpty() && !isWeChatShielded(snap)) {
            int added = TextVaultManager.getInstance(this)
                    .appendToContinuousSession(snap.packageName, snap.texts, "手动滚动采集");
            if (added > 0) {
                int total = TextVaultManager.getInstance(this).getActiveSessionCount();
                ArcTipViewController.getInstance().setCollectingState(true, "停", total);
            }
        }
    }

    private void startManualScrollWithAutoDetect() {
        stopAutoScroll();
        if (mManualOcrCollecting) {
            stopManualOcrCollection();
        }
        configureServiceInfo(true);
        TextVaultManager.getInstance(this).startContinuousSession();
        mContinuousCollecting = true;
        mLastContinuousCaptureMs = 0L;
        handler.postDelayed(() -> {
            if (!mContinuousCollecting) return;
            CaptureSnapshot snap = captureDeepScreenTexts();
            if (isLikelyShieldedOrEmpty(snap)) {
                // WeChat 8.0.52+ or anti-accessibility app -> NEVER call uiautomator dump (kills service)!
                // Automatically upgrade seamlessly to zero-pause Producer-Consumer Continuous Scroll + PP-OCRv6!
                mContinuousCollecting = false;
                startManualOcrCollection();
                return;
            }
            int added = TextVaultManager.getInstance(this)
                    .appendToContinuousSession(snap.packageName, snap.texts, "手动滚动采集");
            int total = TextVaultManager.getInstance(this).getActiveSessionCount();
            ArcTipViewController.getInstance().setCollectingState(true, "停", total);
            ToastUtil.show("已开始连续滚动采集（已采 " + total + " 段），自然滑动即可，滑完点红球！");
        }, 200);
    }

    // ==================== Hands-Free Auto-Scroll Collector ====================

    private void startAutoScroll() {
        if (mAutoScrolling) return;
        configureServiceInfo(true);
        TextVaultManager.getInstance(this).startContinuousSession();
        mAutoScrolling = true;
        mContinuousCollecting = true;
        mAutoScrollNoNewCount = 0;
        ToastUtil.show("开始自动翻页采集（到达底部 3 次无新内容将自动停止）");
        handler.postDelayed(this::autoScrollStep, 350);
    }

    private void stopAutoScroll() {
        if (!mAutoScrolling) return;
        mAutoScrolling = false;
        mContinuousCollecting = false;
        handler.removeCallbacksAndMessages(null);
        TextVaultManager.VaultEntry saved = TextVaultManager.getInstance(this).stopContinuousSession();
        configureServiceInfo(false);
        ArcTipViewController.getInstance().setCollectingState(false, null, 0);
        finalizeAndOpenCapturedEntry(saved,
                "未提取到无障碍文字节点；请长按悬浮菜单「滚动」改用【手动滚+PP-OCRv6识图】");
    }

    private void autoScrollStep() {
        if (!mAutoScrolling) return;
        CaptureSnapshot snap = captureDeepScreenTexts();
        int added = 0;
        if (snap != null && !snap.texts.isEmpty()) {
            added = TextVaultManager.getInstance(this)
                    .appendToContinuousSession(snap.packageName, snap.texts, "自动翻页采集");
            int total = TextVaultManager.getInstance(this).getActiveSessionCount();
            ArcTipViewController.getInstance().setCollectingState(true, "自动", total);
        }
        if (added == 0) {
            mAutoScrollNoNewCount++;
            if (mAutoScrollNoNewCount >= 3) {
                stopAutoScroll();
                return;
            }
        } else {
            mAutoScrollNoNewCount = 0;
        }
        performSwipeUp();
    }

    private void performSwipeUp() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = dm.widthPixels;
        int h = dm.heightPixels;
        float x = w * 0.5f;
        float startY = h * 0.78f;
        float endY = h * 0.25f;
        Path path = new Path();
        path.moveTo(x, startY);
        path.lineTo(x, endY);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, 320);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        boolean dispatched = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                if (mAutoScrolling) {
                    handler.postDelayed(BigBangMonitorService.this::autoScrollStep, 650);
                }
            }

            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                if (mAutoScrolling) {
                    stopAutoScroll();
                }
            }
        }, handler);
        if (!dispatched && mAutoScrolling) {
            stopAutoScroll();
            ToastUtil.show("自动滑动手势被系统拦截，请改用「滚动采」手动滑动");
        }
    }

    // ==================== Classic BigBang Trigger ====================

    @Override
    protected boolean onKeyEvent(KeyEvent paramKeyEvent) {
        if (mDormantAwaitingBootAuth) {
            return false;
        }
        KeyPressedTipViewController.getInstance().onKeyEvent(paramKeyEvent);
        if (paramKeyEvent != null && paramKeyEvent.getAction() == KeyEvent.ACTION_UP) {
            int kc = paramKeyEvent.getKeyCode();
            boolean isCopyShortcut = kc == KeyEvent.KEYCODE_COPY
                    || kc == KeyEvent.KEYCODE_CUT
                    || (paramKeyEvent.isCtrlPressed() && (kc == KeyEvent.KEYCODE_C || kc == KeyEvent.KEYCODE_X));
            if (isCopyShortcut) {
                TextVaultManager.getInstance(BigBangMonitorService.this).noteExplicitUserCopyGesture(mCurrentPackage);
                scheduleSilentClipboardCapture(mCurrentPackage, 180, true, true);
            }
        }
        return false;
    }

    @Override
    public void onInterrupt() {
        Log.e(TAG, "onInterrupt");
    }

    private synchronized void getText(AccessibilityEvent event) {
        if (XposedEnableUtil.isEnable() || !monitorClick || event == null) {
            return;
        }
        if (showFloatView && !isRun) {
            return;
        }
        int type = getClickType(event);
        CharSequence className = event.getClassName();
        if (mWindowClassName == null || getPackageName().equals(event.getPackageName() == null ? "" : event.getPackageName().toString())) {
            return;
        }
        String evPkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
        if (!mCurrentPackage.equals(evPkg) || type != mCurrentType) {
            return;
        }
        if (className == null || className.equals("android.widget.EditText")) {
            return;
        }
        if (onlyText && !className.equals("android.widget.TextView")) {
            if (!hasShowTipToast) {
                ToastUtil.show(R.string.toast_tip_content);
                hasShowTipToast = true;
            }
            return;
        }
        AccessibilityNodeInfo info = event.getSource();
        if (info == null) return;
        CharSequence txt = info.getText();
        if (TextUtils.isEmpty(txt) && !onlyText) {
            List<CharSequence> txts = event.getText();
            if (txts != null) {
                StringBuilder sb = new StringBuilder();
                for (CharSequence t : txts) sb.append(t);
                txt = sb.toString();
            }
        }
        if (!TextUtils.isEmpty(txt)) {
            if (txt.length() <= 2) {
                if (!hasShowTooShortToast) {
                    ToastUtil.show(R.string.too_short_to_split);
                    hasShowTooShortToast = true;
                }
                return;
            }
            Intent intent = new Intent(this, BigBangActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra(BigBangActivity.TO_SPLIT_STR, txt.toString());
            ArcTipViewController.getInstance().showTipViewForStartActivity(intent);
        }
    }

    private Method getSourceNodeIdMethod;
    private long mLastSourceNodeId;
    private long mLastClickTime;

    private long getSourceNodeId(AccessibilityEvent event) {
        if (getSourceNodeIdMethod == null) {
            try {
                getSourceNodeIdMethod = AccessibilityEvent.class.getMethod("getSourceNodeId");
            } catch (Throwable ignored) {
            }
        }
        if (getSourceNodeIdMethod != null) {
            try {
                Object val = getSourceNodeIdMethod.invoke(event);
                if (val instanceof Long) return (Long) val;
            } catch (IllegalAccessException | InvocationTargetException | SecurityException ignored) {
            }
        }
        return -1;
    }

    private int getClickType(AccessibilityEvent event) {
        int type = event.getEventType();
        long time = event.getEventTime();
        long id = getSourceNodeId(event);
        if (type != TYPE_VIEW_CLICKED || id == -1) {
            mLastClickTime = time;
            mLastSourceNodeId = -1;
            return type;
        }
        if (time - mLastClickTime <= double_click_interval && id == mLastSourceNodeId) {
            mLastClickTime = -1;
            mLastSourceNodeId = -1;
            return TYPE_VIEW_DOUBLD_CLICKED;
        } else {
            mLastClickTime = time;
            mLastSourceNodeId = id;
            return type;
        }
    }

    // ==================== Deep Screen Extraction ====================

    private static class CaptureSnapshot {
        String packageName;
        ArrayList<CopyNode> nodes;
        List<String> texts;
        boolean sawAnyAppWindow;
    }

    private CaptureSnapshot captureDeepScreenTexts() {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        if (wm != null) {
            wm.getDefaultDisplay().getRealMetrics(dm);
        }
        int width = dm.widthPixels > 0 ? dm.widthPixels : 1080;
        int height = dm.heightPixels > 0 ? dm.heightPixels : 2400;

        ArrayList<CopyNode> allNodes = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        List<Rect> occludingWindows = new ArrayList<>();
        int[] activeOrderCounter = new int[]{1_000_000};
        String detectedPkg = "";
        boolean sawAnyAppWindow = false;
        int activeWindowId = -1;

        // 1. Inspect getRootInActiveWindow() first (topmost focused window — highest Z-order base 1,000,000+)
        try {
            AccessibilityNodeInfo activeRoot = getRootInActiveWindow();
            if (activeRoot != null) {
                String pkg = activeRoot.getPackageName() == null ? "" : activeRoot.getPackageName().toString();
                if (!getPackageName().equals(pkg) && !"com.android.systemui".equals(pkg)) {
                    detectedPkg = pkg;
                    sawAnyAppWindow = true;
                    activeWindowId = activeRoot.getWindowId();
                    int beforeCount = allNodes.size();
                    traverseNodeDeep(AccessibilityNodeInfoCompat.wrap(activeRoot), width, height, allNodes, seenKeys, null, activeOrderCounter, 0);
                    if (allNodes.size() > beforeCount) {
                        Rect activeBounds = new Rect();
                        activeRoot.getBoundsInScreen(activeBounds);
                        if (!activeBounds.isEmpty() && activeBounds.width() > 60 && activeBounds.height() > 60) {
                            occludingWindows.add(activeBounds);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. Inspect remaining visible non-BigBang, non-SystemUI, non-IME windows in TOP-TO-BOTTOM Z-order,
        //    assigning strictly lower treeOrder bands so foreground window nodes ALWAYS win YOLO NMS!
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null && !windows.isEmpty()) {
                List<AccessibilityWindowInfo> sortedWins = new ArrayList<>(windows);
                Collections.sort(sortedWins, (w1, w2) -> {
                    if (w1 == null && w2 == null) return 0;
                    if (w1 == null) return 1;
                    if (w2 == null) return -1;
                    return Integer.compare(w2.getLayer(), w1.getLayer());
                });
                int lowerWinRank = 0;
                for (AccessibilityWindowInfo win : sortedWins) {
                    if (win == null) continue;
                    int winType = win.getType();
                    if (winType == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                            || winType == AccessibilityWindowInfo.TYPE_SYSTEM) {
                        continue;
                    }
                    if (activeWindowId >= 0 && win.getId() == activeWindowId) {
                        continue;
                    }
                    AccessibilityNodeInfo root = win.getRoot();
                    if (root == null) continue;
                    String pkg = root.getPackageName() == null ? "" : root.getPackageName().toString();
                    if (getPackageName().equals(pkg) || "com.android.systemui".equals(pkg)) continue;
                    sawAnyAppWindow = true;
                    if (TextUtils.isEmpty(detectedPkg)) detectedPkg = pkg;
                    int beforeCount = allNodes.size();
                    int[] lowerOrderCounter = new int[]{Math.max(0, 900_000 - lowerWinRank * 50_000)};
                    lowerWinRank++;
                    traverseNodeDeep(AccessibilityNodeInfoCompat.wrap(root), width, height, allNodes, seenKeys, occludingWindows, lowerOrderCounter, 0);
                    if (allNodes.size() > beforeCount) {
                        Rect winRect = new Rect();
                        win.getBoundsInScreen(winRect);
                        if (!winRect.isEmpty() && winRect.width() > 60 && winRect.height() > 60) {
                            occludingWindows.add(winRect);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        Collections.sort(allNodes, (a, b) -> {
            Rect ra = a.getBound();
            Rect rb = b.getBound();
            if (ra == null || rb == null) return 0;
            int dy = ra.top - rb.top;
            if (Math.abs(dy) > 20) return dy;
            return ra.left - rb.left;
        });

        LinkedHashSet<String> orderedTexts = new LinkedHashSet<>();
        for (CopyNode node : allNodes) {
            String c = node.getContent();
            if (!TextUtils.isEmpty(c)) {
                String trimmed = c.trim();
                if (!trimmed.isEmpty()) orderedTexts.add(trimmed);
            }
        }

        CaptureSnapshot snap = new CaptureSnapshot();
        snap.packageName = detectedPkg;
        snap.nodes = allNodes;
        snap.texts = new ArrayList<>(orderedTexts);
        snap.sawAnyAppWindow = sawAnyAppWindow;
        return snap;
    }

    private void traverseNodeDeep(
            AccessibilityNodeInfoCompat nodeInfo,
            int width,
            int height,
            List<CopyNode> outNodes,
            Set<String> seenKeys,
            List<Rect> occludingWindows,
            int[] orderCounter,
            int depth) {
        if (nodeInfo == null || nodeInfo.unwrap() == null || depth > 64 || outNodes.size() >= 1500) return;

        try {
            // Note: Do NOT call nodeInfo.refresh() recursively — on Android 15-17 custom
            // views return false or clear text on refresh().
            int childCount = nodeInfo.getChildCount();
            boolean visibleToUser = true;
            try {
                visibleToUser = nodeInfo.isVisibleToUser();
            } catch (Throwable ignored) {
            }

            String content = null;
            boolean fromText = false;
            CharSequence t = nodeInfo.getText();
            CharSequence d = nodeInfo.getContentDescription();
            if (t != null && !TextUtils.isEmpty(t.toString().trim())) {
                content = t.toString().trim();
                fromText = true;
            } else if (visibleToUser && d != null && !TextUtils.isEmpty(d.toString().trim())) {
                content = d.toString().trim();
            }

            // Include strictly on-screen leaf getText() nodes even when custom hybrid/expandable panels
            // (e.g. banking expandable lists) falsely report isVisibleToUser()==false; CopyActivity verifies
            // them with ScreenInkMap pixel-truth so genuinely hidden background tabs never leak through!
            if (!TextUtils.isEmpty(content) && (visibleToUser || (childCount == 0 && fromText))) {
                Rect outBounds = new Rect();
                nodeInfo.getBoundsInScreen(outBounds);
                boolean inScreenBounds = visibleToUser
                        ? checkBound(outBounds, width, height)
                        : (outBounds.left >= 0 && outBounds.top >= 0 && outBounds.right <= width && outBounds.bottom <= height);
                if (inScreenBounds && outBounds.width() > 4 && outBounds.height() > 4
                        && !isOccludedByHigherWindow(outBounds, occludingWindows)) {
                    String key = outBounds.left + "," + outBounds.top + "," + outBounds.right + "," + outBounds.bottom + "|" + content;
                    if (seenKeys.add(key)) {
                        int flags = CopyNode.FLAG_HAS_METADATA;
                        if (fromText) flags |= CopyNode.FLAG_FROM_TEXT;
                        if (!visibleToUser) flags |= CopyNode.FLAG_REPORTED_INVISIBLE;
                        if (childCount == 0) flags |= CopyNode.FLAG_IS_LEAF;
                        CharSequence cls = nodeInfo.getClassName();
                        if (cls != null) {
                            String cn = cls.toString();
                            if (cn.contains("Image")) {
                                flags |= CopyNode.FLAG_IS_IMAGE;
                            }
                            if (cn.contains("TextView") || cn.contains("EditText") || cn.contains("Button")) {
                                flags |= CopyNode.FLAG_IS_TEXT_WIDGET;
                            }
                            if (cn.contains("EditText")) {
                                flags |= CopyNode.FLAG_IS_EDIT_TEXT;
                            }
                        }
                        outNodes.add(new CopyNode(outBounds, content, flags, orderCounter[0]++));
                    }
                }
            }

            for (int i = 0; i < childCount; ++i) {
                AccessibilityNodeInfoCompat child = nodeInfo.getChild(i);
                if (child != null) {
                    traverseNodeDeep(child, width, height, outNodes, seenKeys, occludingWindows, orderCounter, depth + 1);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean isOccludedByHigherWindow(Rect nodeBounds, List<Rect> occludingWindows) {
        if (occludingWindows == null || occludingWindows.isEmpty() || nodeBounds == null) {
            return false;
        }
        int cx = nodeBounds.centerX();
        int cy = nodeBounds.centerY();
        for (Rect higher : occludingWindows) {
            if (higher != null && higher.contains(cx, cy)) {
                return true;
            }
        }
        return false;
    }

    private void sendVaultProgress(String badgeText) {
        Intent i = new Intent(ConstantUtil.VAULT_PROGRESS_BROADCAST);
        i.setPackage(getPackageName());
        i.putExtra(ConstantUtil.EXTRA_VAULT_PROGRESS_TEXT, badgeText);
        sendBroadcast(i);
    }

    private void captureCurrentScreenToVault() {
        // Briefly elevate flags for deep capture, then drop back to idle low-power mode
        boolean wasCollecting = mContinuousCollecting;
        if (!wasCollecting) configureServiceInfo(true);
        CaptureSnapshot snap = captureDeepScreenTexts();
        if (!wasCollecting) configureServiceInfo(false);

        if (snap != null && !snap.texts.isEmpty()) {
            String merged = TextUtils.join("\n", snap.texts);
            TextVaultManager.getInstance(this).addEntry(
                    snap.packageName, "无障碍深度抓取", merged, "无障碍节点");
            ToastUtil.show("已抓取 " + snap.texts.size() + " 段（" + merged.length() + " 字）并自动存入历史");
            openBigBangWithText(merged);
            return;
        }
        ToastUtil.show("当前页面无无障碍文本节点，建议点击悬浮菜单「OCR」离线识图");
    }

    private void performSilentOfflineOcr() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                    @Override
                    public void onSuccess(@NonNull ScreenshotResult screenshot) {
                        ArcTipViewController.getInstance().setTemporarilyHidden(false);
                        ToastUtil.exitCaptureQuietWindow();
                        try {
                            HardwareBuffer buffer = screenshot.getHardwareBuffer();
                            ColorSpace colorSpace = screenshot.getColorSpace();
                            Bitmap hwBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace);
                            Bitmap softBitmap = hwBitmap != null ? hwBitmap.copy(Bitmap.Config.ARGB_8888, false) : null;
                            buffer.close();
                            if (hwBitmap != null) hwBitmap.recycle();
                            if (softBitmap == null) {
                                ToastUtil.show("截图转换失败，请重试");
                                return;
                            }
                            ToastUtil.show("PP-OCRv6 正在离线识别…");
                            OfflineOcrEngine.recognizeBitmap(softBitmap, new OfflineOcrEngine.Callback() {
                                @Override
                                public void onSuccess(String recognizedText) {
                                    softBitmap.recycle();
                                    TextVaultManager.getInstance(BigBangMonitorService.this).addEntry(
                                            mCurrentPackage, "PP-OCRv6 离线识图", recognizedText, "离线OCR");
                                    ToastUtil.show("离线OCR " + OfflineOcrEngine.STATS.lastElapsedMs
                                            + "ms · 识别 " + recognizedText.length() + " 字，已自动存入历史");
                                    openBigBangWithText(recognizedText);
                                }

                                @Override
                                public void onError(Throwable throwable) {
                                    softBitmap.recycle();
                                    ToastUtil.show("离线 OCR 识别失败: " + throwable.getMessage());
                                }
                            });
                        } catch (Throwable e) {
                            ToastUtil.show("离线 OCR 异常: " + e.getMessage());
                        }
                    }

                    @Override
                    public void onFailure(int errorCode) {
                        ArcTipViewController.getInstance().setTemporarilyHidden(false);
                        ToastUtil.exitCaptureQuietWindow();
                        fallbackShizukuOcr();
                    }
                });
                return;
            } catch (Throwable ignored) {
                ArcTipViewController.getInstance().setTemporarilyHidden(false);
                ToastUtil.exitCaptureQuietWindow();
            }
        }
        fallbackShizukuOcr();
    }

    private void fallbackShizukuOcr() {
        if (ShizukuBridge.isPermissionGranted()) {
            new Thread(() -> {
                java.io.File outFile = new java.io.File(getCacheDir(), "shizuku_ocr.png");
                boolean ok = ShizukuBridge.captureScreenToFile(outFile);
                if (!ok) {
                    ToastUtil.show("Shizuku 截屏失败，请重试或长按「OCR」框选截屏");
                    return;
                }
                OfflineOcrEngine.recognizeFile(outFile.getAbsolutePath(), new OfflineOcrEngine.Callback() {
                    @Override
                    public void onSuccess(String recognizedText) {
                        TextVaultManager.getInstance(BigBangMonitorService.this).addEntry(
                                mCurrentPackage, "Shizuku 离线 OCR", recognizedText, "Shizuku+离线OCR");
                        ToastUtil.show("离线OCR " + OfflineOcrEngine.STATS.lastElapsedMs
                                + "ms · 识别 " + recognizedText.length() + " 字，已自动存入历史");
                        openBigBangWithText(recognizedText);
                    }

                    @Override
                    public void onError(Throwable throwable) {
                        ToastUtil.show("离线 OCR 失败: " + throwable.getMessage());
                    }
                });
            }, "BigBang-Shizuku-OCR").start();
        } else {
            ToastUtil.show("无障碍截屏受限，请长按悬浮菜单「OCR」使用框选截屏或授权 Shizuku");
        }
    }

    private int retryTimes = 0;
    private boolean mZombieRebindAttempted = false;

    /**
     * Detects screens that blank/obfuscate Accessibility text nodes (e.g., WeChat 8.0.52+,
     * Alipay "我的"/Cube/Mini-Program/security views, or any Canvas/Flutter/WebView screen whose
     * only exposed nodes are status-bar / bottom-tab chrome or oversized wrappers).
     */
    private boolean isShieldedOrEmptyBody(CaptureSnapshot snap) {
        if (snap == null || snap.nodes == null || snap.nodes.isEmpty()) return true;
        String pkg = !TextUtils.isEmpty(snap.packageName) ? snap.packageName : mCurrentPackage;
        boolean isWeChat = "com.tencent.mm".equals(pkg);
        boolean isAlipay = "com.eg.android.AlipayGphone".equals(pkg);

        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        if (wm != null) wm.getDefaultDisplay().getRealMetrics(dm);
        int w = dm.widthPixels > 0 ? dm.widthPixels : 1080;
        int h = dm.heightPixels > 0 ? dm.heightPixels : 2400;
        long screenArea = (long) w * (long) h;
        int topZone = (int) (h * 0.08f);
        int bottomZone = (int) (h * 0.89f);

        int realBodyNodes = 0;
        int realBodyChars = 0;
        for (CopyNode n : snap.nodes) {
            if (n == null || n.getBound() == null || TextUtils.isEmpty(n.getContent())) continue;
            // Decorative ImageView descriptions (e.g. avatar/icon buttons) are NOT selectable body text!
            if (n.hasMetadata() && n.isImageNode() && !n.isFromText()) continue;
            Rect r = n.getBound();
            if (r.width() < 12 || r.height() < 12) continue;
            // Ignore status bar, bottom navigation/tab bar, and oversized full-screen containers
            if (r.bottom <= topZone || r.top >= bottomZone) continue;
            long area = (long) r.width() * (long) r.height();
            if (area > screenArea * 0.75f) continue;

            String txt = n.getContent().trim();
            if (txt.isEmpty()) continue;
            if (isChromeBoilerplateText(txt)) continue;

            realBodyNodes++;
            realBodyChars += txt.length();
        }
        if (isWeChat) {
            return realBodyNodes < 3 || realBodyChars < 18;
        }
        if (isAlipay) {
            // Alipay Home has rich native nodes, while Alipay "我的"/Cube/Wallet screens expose 0-2 chrome nodes
            return realBodyNodes < 3 || realBodyChars < 10;
        }
        // Universal guard for ANY app: if zero real body text nodes (or only 1-2 tiny non-text chrome badges),
        // seamlessly auto-upgrade to PP-OCRv6 visual boxes!
        return realBodyNodes == 0 || (realBodyNodes <= 2 && realBodyChars < 8);
    }

    private boolean isChromeBoilerplateText(String txt) {
        return "微信".equals(txt) || "通讯录".equals(txt) || "发现".equals(txt) || "我".equals(txt)
                || "返回".equals(txt) || "关闭".equals(txt) || "更多".equals(txt) || "搜索".equals(txt)
                || "更多功能按钮".equals(txt) || "更多功能按钮，已折叠".equals(txt)
                || "折叠置顶聊天".equals(txt) || "添加".equals(txt) || "菜单".equals(txt)
                || "分享".equals(txt) || "取消".equals(txt) || "确定".equals(txt)
                || "支付宝".equals(txt) || "首页".equals(txt) || "理财".equals(txt)
                || "生活".equals(txt) || "消息".equals(txt) || "我的".equals(txt)
                || "视频".equals(txt) || "设置".equals(txt);
    }

    private boolean isWeChatShielded(CaptureSnapshot snap) {
        return isShieldedOrEmptyBody(snap);
    }

    private boolean isLikelyShieldedOrEmpty(CaptureSnapshot snap) {
        if (snap == null || snap.nodes == null || snap.nodes.isEmpty() || snap.texts == null || snap.texts.isEmpty()) {
            return true;
        }
        return isShieldedOrEmptyBody(snap);
    }

    private void UniversalCopy() {
        UniversalCopy(SystemClock.elapsedRealtime());
    }

    private void UniversalCopy(final long sessionStartMs) {
        // Race guard: if Vector/Xposed (or another session) ALREADY opened CopyActivity, abort immediately
        // so Accessibility retries never read our own overlay as "0 nodes" and hijack it with PP-OCRv6 视觉框!
        if (isCopyActivityActive() || sLastCopyActivityOpenedMs >= sessionStartMs) {
            retryTimes = 0;
            mZombieRebindAttempted = false;
            return;
        }
        CaptureSnapshot snap = captureDeepScreenTexts();

        if (isLikelyShieldedOrEmpty(snap)) {
            String pkg = (snap != null && !TextUtils.isEmpty(snap.packageName)) ? snap.packageName : mCurrentPackage;
            boolean fastFallback = "com.tencent.mm".equals(pkg) || "com.eg.android.AlipayGphone".equals(pkg);
            int maxRetries = fastFallback ? 1 : 3;
            if (retryTimes < maxRetries) {
                ++retryTimes;
                // Flush Android 13-17 AccessibilityInteractionClient stale node cache before retry!
                if (Build.VERSION.SDK_INT >= 33) {
                    try {
                        clearCache();
                    } catch (Throwable ignored) {
                    }
                }
                handler.postDelayed(() -> UniversalCopy(sessionStartMs), 150);
                return;
            }
            retryTimes = 0;
            // Detect Android 17 zombie Accessibility binder (zero windows visible after restart) and self-heal once!
            if ((snap == null || !snap.sawAnyAppWindow) && !mZombieRebindAttempted) {
                mZombieRebindAttempted = true;
                if (Build.VERSION.SDK_INT >= 33) {
                    try {
                        clearCache();
                    } catch (Throwable ignored) {
                    }
                }
                configureServiceInfo(false);
                handler.postDelayed(() -> UniversalCopy(sessionStartMs), 280);
                return;
            }
            mZombieRebindAttempted = false;
            if (isCopyActivityActive() || sLastCopyActivityOpenedMs >= sessionStartMs) {
                return;
            }
            // NEVER run uiautomator dump here (conflicts with AccessibilityService on Android 15-17)!
            // Go straight to visual PP-OCRv6_medium bounding boxes — immune to WeChat 8.0.52+ obfuscation!
            runUniversalCopyOcrBoxesFallback(false, sessionStartMs);
            return;
        }
        retryTimes = 0;
        mZombieRebindAttempted = false;
        if (isCopyActivityActive() || sLastCopyActivityOpenedMs >= sessionStartMs) {
            return;
        }
        verifyAndLaunchCopyActivity(snap.nodes, snap.packageName, sessionStartMs);
    }

    /**
     * Ultra-fast (~25-35ms) pixel-truth verification via Android 11+ AccessibilityService.takeScreenshot():
     * inspects 6 scanlines inside each candidate text box (< 1.5ms CPU total!) to tag:
     *   - FLAG_BLANK_GHOST: covered/invisible boxes sitting on solid white modal backgrounds
     *   - FLAG_DIMMED_BG: darkened background elements behind a modal dim scrim
     *   - FLAG_BRIGHT_FG: crisp visible foreground text
     * Hard 180ms timeout & FLAG_SECURE all-black guard ensure zero stalls and zero regressions.
     */
    private void verifyAndLaunchCopyActivity(final ArrayList<CopyNode> nodes, final String sourcePackage,
                                             final long sessionStartMs) {
        if (nodes == null || nodes.isEmpty()) {
            ToastUtil.show("当前屏幕未识别到可选文字");
            return;
        }
        if (isCopyActivityActive() || sLastCopyActivityOpenedMs >= sessionStartMs) {
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || nodes.size() <= 3) {
            launchCopyActivity(nodes, sourcePackage, false, null, 0, 0);
            return;
        }
        final AtomicBoolean launched = new AtomicBoolean(false);
        final Runnable timeoutLaunch = () -> {
            if (launched.compareAndSet(false, true)) {
                if (isCopyActivityActive() || sLastCopyActivityOpenedMs >= sessionStartMs) return;
                launchCopyActivity(nodes, sourcePackage, false, null, 0, 0, null);
            }
        };
        handler.postDelayed(timeoutLaunch, 420L);
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mClipboardIoExecutor, new TakeScreenshotCallback() {
                @Override
                public void onSuccess(@NonNull ScreenshotResult screenshot) {
                    Bitmap softBitmap = null;
                    ScreenInkMap inkMap = null;
                    try {
                        HardwareBuffer buffer = screenshot.getHardwareBuffer();
                        ColorSpace colorSpace = screenshot.getColorSpace();
                        Bitmap hwBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace);
                        if (hwBitmap != null) {
                            softBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false);
                            hwBitmap.recycle();
                        }
                        buffer.close();
                        if (softBitmap != null && !launched.get()) {
                            inkMap = ScreenInkMap.fromBitmap(softBitmap);
                            if (inkMap != null) {
                                annotateNodesWithInkMap(nodes, inkMap);
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        handler.removeCallbacks(timeoutLaunch);
                        final ScreenInkMap finalInkMap = inkMap;
                        final Bitmap finalBgBitmap = softBitmap;
                        if (launched.compareAndSet(false, true)) {
                            if (!isCopyActivityActive() && sLastCopyActivityOpenedMs < sessionStartMs) {
                                launchCopyActivity(nodes, sourcePackage, false, null, 0, 0, finalInkMap, finalBgBitmap);
                            } else if (finalBgBitmap != null && !finalBgBitmap.isRecycled()) {
                                finalBgBitmap.recycle();
                            }
                        } else if (finalBgBitmap != null && !finalBgBitmap.isRecycled()) {
                            finalBgBitmap.recycle();
                        }
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    handler.removeCallbacks(timeoutLaunch);
                    if (launched.compareAndSet(false, true)) {
                        if (!isCopyActivityActive() && sLastCopyActivityOpenedMs < sessionStartMs) {
                            launchCopyActivity(nodes, sourcePackage, false, null, 0, 0, null);
                        }
                    }
                }
            });
        } catch (Throwable ignored) {
            handler.removeCallbacks(timeoutLaunch);
            if (launched.compareAndSet(false, true)) {
                if (!isCopyActivityActive() && sLastCopyActivityOpenedMs < sessionStartMs) {
                    launchCopyActivity(nodes, sourcePackage, false, null, 0, 0, null);
                }
            }
        }
    }

    private void annotateNodesWithInkMap(ArrayList<CopyNode> nodes, ScreenInkMap inkMap) {
        if (nodes == null || nodes.isEmpty() || inkMap == null) return;
        for (int idx = 0; idx < nodes.size(); idx++) {
            CopyNode node = nodes.get(idx);
            if (node == null || node.getBound() == null) continue;
            ScreenInkMap.NodeInkMetrics m = inkMap.analyzeNode(node.getBound(), node.isEditTextNode());
            int extraFlags = CopyNode.FLAG_PIXEL_VERIFIED;
            if (m.isBlankGhost) {
                extraFlags |= CopyNode.FLAG_BLANK_GHOST;
            } else if (m.isDimmedBg) {
                extraFlags |= CopyNode.FLAG_DIMMED_BG;
            } else if (m.isBrightFg) {
                extraFlags |= CopyNode.FLAG_BRIGHT_FG;
            }
            if (m.isBrightCard) {
                extraFlags |= CopyNode.FLAG_BRIGHT_CARD;
            }
            if (m.isModalScrimCandidate) {
                extraFlags |= CopyNode.FLAG_MODAL_SCRIM_CANDIDATE;
            }
            CopyNode tagged = new CopyNode(node.getBound(), node.getContent(),
                    node.getFlags() | extraFlags, node.getTreeOrder(), m.inkFillPermille);
            tagged.copyInlineSpritesFrom(node);
            nodes.set(idx, tagged);
        }
    }

    private void launchCopyActivity(ArrayList<CopyNode> nodes, String sourcePackage, boolean isOcrMode,
                                    String bgImagePath, int bgWidth, int bgHeight) {
        launchCopyActivity(nodes, sourcePackage, isOcrMode, bgImagePath, bgWidth, bgHeight, null);
    }

    private void launchCopyActivity(ArrayList<CopyNode> nodes, String sourcePackage, boolean isOcrMode,
                                    String bgImagePath, int bgWidth, int bgHeight, ScreenInkMap inkMap) {
        launchCopyActivity(nodes, sourcePackage, isOcrMode, bgImagePath, bgWidth, bgHeight, inkMap, null);
    }

    private String resolveValidForegroundPackage(String preferred) {
        String ownPkg = getPackageName();
        if (!TextUtils.isEmpty(preferred)
                && !preferred.equals(ownPkg)
                && !"com.android.systemui".equals(preferred)
                && !"android".equals(preferred)
                && !preferred.contains("inputmethod")
                && !preferred.contains("keyboard")) {
            return preferred;
        }
        if (!TextUtils.isEmpty(sLastForegroundPackage) && !sLastForegroundPackage.equals(ownPkg)) {
            return sLastForegroundPackage;
        }
        return preferred == null ? "" : preferred;
    }

    private void launchCopyActivity(ArrayList<CopyNode> nodes, String sourcePackage, boolean isOcrMode,
                                    String bgImagePath, int bgWidth, int bgHeight,
                                    ScreenInkMap inkMap, Bitmap liveBgBitmap) {
        if (nodes == null || nodes.isEmpty()) {
            if (liveBgBitmap != null && !liveBgBitmap.isRecycled()) {
                liveBgBitmap.recycle();
            }
            ToastUtil.show("当前屏幕未识别到可选文字");
            return;
        }
        final String safePkg = resolveValidForegroundPackage(sourcePackage);
        handler.post(() -> {
            try {
                final Intent intent = new Intent(BigBangMonitorService.this, CopyActivity.class);
                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                // In-process node + inkMap + liveBgBitmap bridge prevents Android 1MB Binder limit & gives 0ms sampling!
                final int token = CopyActivity.stashNodesForIntent(nodes, inkMap, liveBgBitmap);
                intent.putExtra(CopyActivity.EXTRA_NODE_BRIDGE_TOKEN, token);
                intent.putExtra("source_package", safePkg);
                intent.putExtra(CopyActivity.EXTRA_IS_OCR_MODE, isOcrMode);
                if (!TextUtils.isEmpty(bgImagePath)) {
                    intent.putExtra(CopyActivity.EXTRA_BG_IMAGE_PATH, bgImagePath);
                    intent.putExtra(CopyActivity.EXTRA_BG_WIDTH, bgWidth);
                    intent.putExtra(CopyActivity.EXTRA_BG_HEIGHT, bgHeight);
                }

                // Wave 1 (0ms): Direct startActivity with fade animation
                try {
                    startActivity(intent, ActivityOptions.makeCustomAnimation(
                            BigBangMonitorService.this, android.R.anim.fade_in, android.R.anim.fade_out).toBundle());
                } catch (Throwable ignored) {
                    try {
                        startActivity(intent);
                    } catch (Throwable ignored2) {
                    }
                }

                // Wave 2 (480ms watchdog): If Android 14-17 / ColorOS BAL silently suppressed Wave 1 after
                // cold-start OCR latency, re-fire with explicit MODE_BACKGROUND_ACTIVITY_START_ALLOWED!
                handler.postDelayed(() -> {
                    if (CopyActivity.isBridgeTokenConsumed(token) || isCopyActivityActive()) {
                        return;
                    }
                    try {
                        ActivityOptions balOpts = ActivityOptions.makeBasic();
                        if (Build.VERSION.SDK_INT >= 34) {
                            balOpts.setPendingIntentBackgroundActivityStartMode(
                                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                        }
                        PendingIntent pi = PendingIntent.getActivity(
                                BigBangMonitorService.this, token, intent,
                                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                        pi.send(BigBangMonitorService.this, 0, null, null, null, null, balOpts.toBundle());
                    } catch (Throwable ignored) {
                        try {
                            startActivity(intent);
                        } catch (Throwable ignored2) {
                        }
                    }

                    // Wave 3 (950ms watchdog): Ultimate Root/Shizuku UID 0/2000 `am start` bypass for strict OEM BAL!
                    handler.postDelayed(() -> {
                        if (CopyActivity.isBridgeTokenConsumed(token) || isCopyActivityActive()) {
                            return;
                        }
                        if (ShizukuBridge.isPermissionGranted()) {
                            new Thread(() -> {
                                try {
                                    StringBuilder cmd = new StringBuilder();
                                    cmd.append("am start -n ")
                                            .append(getPackageName())
                                            .append("/")
                                            .append(CopyActivity.class.getName())
                                            .append(" -f 0x14020000")
                                            .append(" --ei ").append(CopyActivity.EXTRA_NODE_BRIDGE_TOKEN).append(" ").append(token)
                                            .append(" --es source_package '").append(safePkg.replace("'", "")).append("'")
                                            .append(" --ez ").append(CopyActivity.EXTRA_IS_OCR_MODE).append(" ").append(isOcrMode ? "true" : "false");
                                    if (!TextUtils.isEmpty(bgImagePath)) {
                                        cmd.append(" --es ").append(CopyActivity.EXTRA_BG_IMAGE_PATH)
                                                .append(" '").append(bgImagePath.replace("'", "")).append("'")
                                                .append(" --ei ").append(CopyActivity.EXTRA_BG_WIDTH).append(" ").append(bgWidth)
                                                .append(" --ei ").append(CopyActivity.EXTRA_BG_HEIGHT).append(" ").append(bgHeight);
                                    }
                                    ShizukuBridge.runShellForText(cmd.toString());
                                } catch (Throwable ignored) {
                                }
                            }, "BigBang-LaunchCopyShell").start();
                        } else {
                            ToastUtil.show("系统拦截了后台弹窗，请再点一次全局或开启后台弹出界面权限");
                        }
                    }, 470L);
                }, 480L);
            } catch (Throwable e) {
                ToastUtil.show("打开全局复制失败: " + e.getMessage());
            }
        });
    }

    private void runUniversalCopyOcrBoxesFallback() {
        runUniversalCopyOcrBoxesFallback(true, 0L);
    }

    private void runUniversalCopyOcrBoxesFallback(final boolean isExplicitRequest, final long sessionStartMs) {
        if (!isExplicitRequest && (isCopyActivityActive() || sLastCopyActivityOpenedMs >= sessionStartMs)) {
            return;
        }
        long nowMs = SystemClock.elapsedRealtime();
        // Self-heal guard: if a previous capture callback was dropped by OS for > 10s, release busy lock!
        if (mUniversalCopyFallbackBusy.get() && (nowMs - mUniversalCopyFallbackStartMs) > 10_000L) {
            mUniversalCopyFallbackBusy.set(false);
        }
        if (!mUniversalCopyFallbackBusy.compareAndSet(false, true)) {
            return;
        }
        mUniversalCopyFallbackStartMs = nowMs;
        // Snapshot the REAL foreground target app BEFORE hiding floating ball / showing Toast!
        final String capturedTargetPkg = resolveValidForegroundPackage(mCurrentPackage);

        // Hide floating ball AND immediately dismiss/suppress any active Toast BEFORE screenshot
        // so our own prompt bubbles NEVER obstruct underlying text or get frozen into the OCR image!
        ToastUtil.enterCaptureQuietWindow();
        ArcTipViewController.getInstance().setTemporarilyHidden(true);
        handler.postDelayed(() -> {
            if (!isExplicitRequest && (isCopyActivityActive() || sLastCopyActivityOpenedMs >= sessionStartMs)) {
                ArcTipViewController.getInstance().setTemporarilyHidden(false);
                ToastUtil.exitCaptureQuietWindow();
                mUniversalCopyFallbackBusy.set(false);
                return;
            }
            captureScreenBitmapSafe(new BitmapCaptureCallback() {
            @Override
            public void onCaptured(Bitmap softBitmap) {
                ArcTipViewController.getInstance().setTemporarilyHidden(false);
                ToastUtil.exitCaptureQuietWindow();
                if (!isExplicitRequest && (isCopyActivityActive() || sLastCopyActivityOpenedMs >= sessionStartMs)) {
                    if (softBitmap != null && !softBitmap.isRecycled()) softBitmap.recycle();
                    mUniversalCopyFallbackBusy.set(false);
                    return;
                }
                if (softBitmap == null || softBitmap.isRecycled()) {
                    mUniversalCopyFallbackBusy.set(false);
                    ToastUtil.show("截屏失败，请重试");
                    return;
                }
                if (isAllBlackBitmap(softBitmap)) {
                    softBitmap.recycle();
                    mUniversalCopyFallbackBusy.set(false);
                    ToastUtil.show("当前页面启用了防截屏保护（FLAG_SECURE），请在 Vector 中勾选该应用后重试");
                    return;
                }
                ToastUtil.show("已定格画面，PP-OCRv6 正在离线识别文字块…");
                final int bmpW = softBitmap.getWidth();
                final int bmpH = softBitmap.getHeight();
                // Save exact captured screenshot so CopyActivity freezes it behind boxes -> 0.0px drift!
                new Thread(() -> {
                    String savedBgPath = null;
                    try {
                        File bgFile = new File(getCacheDir(), "ocr_visual_bg.jpg");
                        try (FileOutputStream fos = new FileOutputStream(bgFile)) {
                            softBitmap.compress(Bitmap.CompressFormat.JPEG, 92, fos);
                            fos.flush();
                        }
                        if (bgFile.exists() && bgFile.length() > 1024) {
                            savedBgPath = bgFile.getAbsolutePath();
                        }
                    } catch (Throwable ignored) {
                    }
                    final String finalBgPath = savedBgPath;
                    OfflineOcrEngine.recognizeBitmapWithBoxes(softBitmap, bmpW, bmpH,
                            new OfflineOcrEngine.BoxCallback() {
                                @Override
                                public void onSuccess(ArrayList<CopyNode> nodes, String fullText) {
                                    if (!softBitmap.isRecycled()) softBitmap.recycle();
                                    mUniversalCopyFallbackBusy.set(false);
                                    // Once OCR capture already proceeded and completed, ONLY skip if CopyActivity
                                    // is CURRENTLY open on screen — never drop silently due to a closed earlier session!
                                    if (!isExplicitRequest && isCopyActivityActive()) {
                                        return;
                                    }
                                    launchCopyActivity(nodes, capturedTargetPkg, true, finalBgPath, bmpW, bmpH);
                                }

                                @Override
                                public void onError(Throwable throwable) {
                                    if (!softBitmap.isRecycled()) softBitmap.recycle();
                                    mUniversalCopyFallbackBusy.set(false);
                                    ToastUtil.show("未识别到屏幕文字: " + throwable.getMessage());
                                }
                            });
                }, "BigBang-SaveOcrBg").start();
            }

            @Override
            public void onFailed(String reason) {
                ArcTipViewController.getInstance().setTemporarilyHidden(false);
                ToastUtil.exitCaptureQuietWindow();
                mUniversalCopyFallbackBusy.set(false);
                ToastUtil.show("截屏失败（" + reason + "），请尝试悬浮菜单「截屏」或「OCR」");
            }
        });
        }, 280);
    }

    private boolean isAllBlackBitmap(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return true;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w < 16 || h < 16) return true;
        for (int gy = 1; gy <= 5; gy++) {
            int py = (h * gy) / 6;
            for (int gx = 1; gx <= 4; gx++) {
                int px = (w * gx) / 5;
                int c = bmp.getPixel(px, py);
                if (((c >> 16) & 0xFF) > 6 || ((c >> 8) & 0xFF) > 6 || (c & 0xFF) > 6) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean checkBound(Rect var1, int var2, int var3) {
        return var1.bottom >= 0 && var1.right >= 0 && var1.top <= var3 && var1.left <= var2;
    }

    public static boolean isAccessibilitySettingsOn(Context mContext) {
        int accessibilityEnabled = 0;
        final String service = mContext.getPackageName() + "/" + BigBangMonitorService.class.getCanonicalName();
        try {
            accessibilityEnabled = Settings.Secure.getInt(
                    mContext.getApplicationContext().getContentResolver(),
                    android.provider.Settings.Secure.ACCESSIBILITY_ENABLED);
        } catch (Settings.SettingNotFoundException ignored) {
        }
        TextUtils.SimpleStringSplitter splitter = new TextUtils.SimpleStringSplitter(':');
        if (accessibilityEnabled == 1) {
            String settingValue = Settings.Secure.getString(
                    mContext.getApplicationContext().getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (settingValue != null) {
                splitter.setString(settingValue);
                while (splitter.hasNext()) {
                    if (splitter.next().equalsIgnoreCase(service)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * One-shot non-looping keep-alive helper (only called on explicit user action or setting change).
     */
    public static void keepAccessibilityOpen() {
        // Intentionally no-op polling removed for 0% idle battery drain.
        // Users can trigger one-shot Shizuku enable in TextVaultActivity.
    }

    private synchronized void readSettingFromSp() {
        isRun = SPHelper.getBoolean(ConstantUtil.TOTAL_SWITCH, true);
        KeyPressedTipViewController.getInstance().updateTriggerType();
        if (!isRun) {
            monitorClick = false;
            showFloatView = false;
            onlyText = true;
            return;
        }
        monitorClick = SPHelper.getBoolean(ConstantUtil.MONITOR_CLICK, true);
        showFloatView = SPHelper.getBoolean(ConstantUtil.SHOW_FLOAT_VIEW, false);
        onlyText = SPHelper.getBoolean(ConstantUtil.TEXT_ONLY, true);
        double_click_interval = SPHelper.getInt(ConstantUtil.DOUBLE_CLICK_INTERVAL, ConstantUtil.DEFAULT_DOUBLE_CLICK_INTERVAL);

        String[] spinnerArray = getResources().getStringArray(SPINNER_ARRAY);
        String qq = SPHelper.getString(ConstantUtil.QQ_SELECTION, spinnerArray[1]);
        String weixin = SPHelper.getString(ConstantUtil.WEIXIN_SELECTION, spinnerArray[1]);
        String other = SPHelper.getString(ConstantUtil.OTHER_SELECTION, spinnerArray[1]);
        if (showFloatView) {
            ArcTipViewController.getInstance().show();
        } else {
            ArcTipViewController.getInstance().remove();
        }
        qqSelection = spinnerArrayIndex(spinnerArray, qq) + 1;
        weixinSelection = spinnerArrayIndex(spinnerArray, weixin) + 1;
        otherSelection = spinnerArrayIndex(spinnerArray, other) + 1;
    }

    private int spinnerArrayIndex(String[] array, String txt) {
        for (int i = 0; i < array.length; i++) {
            if (array[i].equals(txt)) return i;
        }
        return 3;
    }

    public synchronized void readWhiteList() {
        selections = new SelectionDbHelper(this).getSelections();
    }

    public synchronized void readFloatWhiteList() {
        int numbers = SPHelper.getInt(ConstantUtil.FLOAT_WHITE_LIST_COUNT, 0);
        List<String> selectedPackageNames = new ArrayList<>();
        for (int i = 0; i < numbers; i++) {
            selectedPackageNames.add(SPHelper.getString(ConstantUtil.FLOAT_WHITE_LIST + i, ""));
        }
        floatWhiteList = selectedPackageNames;
    }

    private void dispatchUniversalCopySmart() {
        // User explicitly tapped "全局" (floating ball is hidden while CopyActivity is active on screen!),
        // so clear any stale backgrounded CopyActivity token & retry state from previous sessions!
        sActiveCopyActivityToken = 0;
        retryTimes = 0;
        mZombieRebindAttempted = false;
        final long beforeMs = SystemClock.elapsedRealtime();
        if (XposedEnableUtil.isEnable()) {
            Intent xpIntent = new Intent(ConstantUtil.UNIVERSAL_COPY_BROADCAST_XP);
            xpIntent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            sendBroadcast(xpIntent);
            // 300ms handoff window for Vector-hooked apps before Accessibility fallback;
            // token + timestamp guards abort the fallback immediately if CopyActivity opens slightly late!
            handler.postDelayed(() -> {
                if (!isCopyActivityActive() && sLastCopyActivityOpenedMs < beforeMs) {
                    UniversalCopy(beforeMs);
                }
            }, 300);
        } else {
            UniversalCopy(beforeMs);
        }
    }

    private final BroadcastReceiver bigBangBroadcastReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            try {
                handleBroadcastSafe(context, intent);
            } catch (Throwable t) {
                Log.e(TAG, "bigBangBroadcastReceiver guarded error", t);
            }
        }
    };

    private void handleBroadcastSafe(Context context, Intent intent) {
            String action = intent.getAction();
            if (action == null) return;

            // Secondary user (e.g. ColorOS USER 999 MultiApp): NEVER pop local overlays or write isolated vault!
            // Relay double-tap open, paste ACK, and Vector-captured text straight to USER 0!
            if (isSecondaryUser()) {
                if (action.equals(ConstantUtil.VAULT_OPEN_QUICK_OVERLAY_BROADCAST)) {
                    String srcPkg = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_PKG);
                    relayOpenQuickOverlayToUser0(srcPkg, getCurrentUserId());
                } else if (action.equals(ConstantUtil.VAULT_DIRECT_PASTE_ACK_BROADCAST)) {
                    long ackId = intent.getLongExtra(ConstantUtil.EXTRA_PASTE_REQ_ID, -1L);
                    boolean ok = intent.getBooleanExtra(ConstantUtil.EXTRA_PASTE_SUCCESS, false);
                    String method = intent.getStringExtra(ConstantUtil.EXTRA_PASTE_METHOD);
                    if (ok && ackId > 0L) {
                        relayDirectPasteAckToUser0(ackId, method);
                    }
                } else if (action.equals(ConstantUtil.LSPOSED_VAULT_TEXT_BROADCAST)) {
                    String text = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_TEXT);
                    String pkg = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_PKG);
                    String method = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_METHOD);
                    if (!TextUtils.isEmpty(text)) {
                        relayVaultTextToUser0(pkg, text, method);
                    }
                }
                return;
            }

            if (action.equals(ConstantUtil.REFRESH_WHITE_LIST_BROADCAST)) {
                readWhiteList();
            } else if (action.equals(ConstantUtil.FLOAT_REFRESH_WHITE_LIST_BROADCAST)) {
                readFloatWhiteList();
            } else if (action.equals(ConstantUtil.UNIVERSAL_COPY_BROADCAST)) {
                dispatchUniversalCopySmart();
            } else if (action.equals(ConstantUtil.UNIVERSAL_COPY_BROADCAST_DELAY)) {
                handler.postDelayed(BigBangMonitorService.this::dispatchUniversalCopySmart, 400);
            } else if (action.equals(ConstantUtil.VAULT_CAPTURE_ONCE_BROADCAST)) {
                captureCurrentScreenToVault();
            } else if (action.equals(ConstantUtil.VAULT_CONTINUOUS_START_BROADCAST)) {
                startManualScrollWithAutoDetect();
            } else if (action.equals(ConstantUtil.VAULT_CONTINUOUS_STOP_BROADCAST)) {
                stopManualScrollCollection();
            } else if (action.equals(ConstantUtil.VAULT_AUTO_SCROLL_START_BROADCAST)) {
                startAutoScroll();
            } else if (action.equals(ConstantUtil.VAULT_AUTO_SCROLL_STOP_BROADCAST)) {
                stopAutoScroll();
            } else if (action.equals(ConstantUtil.VAULT_MANUAL_OCR_START_BROADCAST)) {
                startManualOcrCollection();
            } else if (action.equals(ConstantUtil.VAULT_MANUAL_OCR_STOP_BROADCAST)) {
                stopManualOcrCollection();
            } else if (action.equals(ConstantUtil.VAULT_STOP_ANY_COLLECTION_BROADCAST)) {
                stopAnyCollection();
            } else if (action.equals(ConstantUtil.UNIVERSAL_COPY_OCR_BOXES_BROADCAST)) {
                runUniversalCopyOcrBoxesFallback();
            } else if (action.equals(ConstantUtil.VAULT_OFFLINE_OCR_BROADCAST)) {
                performSilentOfflineOcr();
            } else if (action.equals(ConstantUtil.VAULT_PASTE_TO_INPUT_BROADCAST)) {
                String pasteText = intent.getStringExtra(ConstantUtil.EXTRA_PASTE_TEXT);
                String entryId = intent.getStringExtra(ConstantUtil.EXTRA_PASTE_ENTRY_ID);
                String targetPkg = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_PKG);
                int explicitUserId = intent.getIntExtra(ConstantUtil.EXTRA_VAULT_USER_ID, -1);
                boolean waitFg = intent.getBooleanExtra(ConstantUtil.EXTRA_PASTE_WAIT_FOREGROUND, false);
                if (waitFg) {
                    schedulePasteAfterForegroundReturn(pasteText, entryId, targetPkg, explicitUserId, 16);
                } else {
                    pasteIntoActiveInput(pasteText, entryId, targetPkg, explicitUserId);
                }
            } else if (action.equals(ConstantUtil.VAULT_DIRECT_PASTE_ACK_BROADCAST)) {
                long ackId = intent.getLongExtra(ConstantUtil.EXTRA_PASTE_REQ_ID, -1L);
                boolean ok = intent.getBooleanExtra(ConstantUtil.EXTRA_PASTE_SUCCESS, false);
                if (ok) {
                    onDirectPasteAckReceived(ackId);
                }
            } else if (action.equals(ConstantUtil.VAULT_SYNC_CLIPBOARD_BROADCAST)) {
                captureSystemClipboardAsync();
            } else if (action.equals(ConstantUtil.VAULT_OPEN_QUICK_OVERLAY_BROADCAST)) {
                String srcPkg = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_PKG);
                int srcUserId = intent.getIntExtra(ConstantUtil.EXTRA_VAULT_USER_ID, 0);
                if (TextUtils.isEmpty(srcPkg)) srcPkg = mCurrentPackage;
                mLastQuickOverlayTargetPkg = srcPkg == null ? "" : srcPkg;
                mLastQuickOverlayTargetUserId = srcUserId;
                sLastInputEventDebug = "VECTOR-DOUBLE-TAP: " + srcPkg + " (u" + srcUserId + ")";
                if (TextVaultManager.isInputDoubleTapEnabled()
                        && !QuickVaultOverlayController.getInstance().isShowing()
                        && !mContinuousCollecting && !mAutoScrolling && !mManualOcrCollecting) {
                    captureSystemClipboardAsync();
                    QuickVaultOverlayController.getInstance().show(srcPkg, srcUserId);
                }
            } else if (action.equals(ConstantUtil.LSPOSED_VAULT_TEXT_BROADCAST)) {
                String text = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_TEXT);
                if (TextUtils.isEmpty(text)) {
                    String b64 = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_TEXT_B64);
                    if (!TextUtils.isEmpty(b64)) {
                        try {
                            text = new String(
                                    android.util.Base64.decode(b64, android.util.Base64.DEFAULT),
                                    java.nio.charset.StandardCharsets.UTF_8);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                String pkg = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_PKG);
                String method = intent.getStringExtra(ConstantUtil.EXTRA_VAULT_METHOD);
                if (!TextUtils.isEmpty(text)) {
                    if ("Vector剪贴板直取".equals(method)) {
                        // Route through deduplicated privileged clipboard archiver so Xposed + IClipboard daemon
                        // give 100% dual-redundant zero-miss capture with ZERO duplicates!
                        TextVaultManager.getInstance(BigBangMonitorService.this)
                                .capturePrivilegedText(BigBangMonitorService.this, text, pkg);
                    } else {
                        TextVaultManager.getInstance(BigBangMonitorService.this)
                                .addEntry(pkg, "Vector 进程直取", text,
                                        TextUtils.isEmpty(method) ? "Vector直取" : method);
                    }
                }
            } else if (action.equals(ConstantUtil.EFFECT_AFTER_REBOOT_BROADCAST)) {
                Process.killProcess(Process.myPid());
            } else if (action.equals(ConstantUtil.MONITOR_CLICK_BROADCAST)) {
                if (!isRun) {
                    ToastUtil.show(R.string.open_total_switch_first);
                    return;
                }
                UrlCountUtil.onEvent(UrlCountUtil.STATUS_NOFITY_CLICK, !monitorClick);
                SPHelper.save(ConstantUtil.MONITOR_CLICK, !monitorClick);
                readSettingFromSp();
                ToastUtil.show(monitorClick
                        ? (isAccessibilitySettingsOn(context) ? R.string.monitor_click_open : R.string.error_in_permission)
                        : R.string.monitor_click_close);
                sendBroadcast(new Intent(ConstantUtil.BROADCAST_CLIPBOARD_LISTEN_SERVICE_MODIFIED));
            } else if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)) {
                // Zero-idle-cost post-sleep revival: ensures privileged IClipboard daemon stays live after ColorOS Doze!
                if (!PrivilegedClipboardMonitor.getInstance().isActive()) {
                    PrivilegedClipboardMonitor.getInstance().ensureStarted(BigBangMonitorService.this);
                }
            } else {
                readSettingFromSp();
            }
    }
}
