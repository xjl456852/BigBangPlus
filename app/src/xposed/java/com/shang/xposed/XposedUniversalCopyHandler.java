package com.shang.xposed;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Toast;

import com.forfan.bigbang.copy.CopyNode;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

import static com.shang.xposed.XposedConstant.EXTRA_VAULT_METHOD;
import static com.shang.xposed.XposedConstant.EXTRA_VAULT_PKG;
import static com.shang.xposed.XposedConstant.EXTRA_VAULT_TEXT;
import static com.shang.xposed.XposedConstant.LSPOSED_VAULT_TEXT_BROADCAST;
import static com.shang.xposed.XposedConstant.PACKAGE_NAME;
import static com.shang.xposed.XposedConstant.UNIVERSAL_COPY_BROADCAST_XP;

/**
 * Modernized In-Process View Tree Universal Copy Handler for LSPosed on Android 14-17.
 */
public class XposedUniversalCopyHandler {
    public static final String TAG = "UniversalCopyHandler";

    private final List<Activity> mActivities = new ArrayList<>();
    private WeakReference<Activity> mResumedActivityRef = new WeakReference<>(null);
    private final IntentFilter intentFilter = new IntentFilter(UNIVERSAL_COPY_BROADCAST_XP);
    private Handler handler;
    private List<Filter> mFilters;
    private boolean mReceiverRegistered = false;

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
        if (!mReceiverRegistered) {
            try {
                Context app = activity.getApplication();
                if (Build.VERSION.SDK_INT >= 33) {
                    app.registerReceiver(mUniversalCopyBR, intentFilter, Context.RECEIVER_EXPORTED);
                } else {
                    app.registerReceiver(mUniversalCopyBR, intentFilter);
                }
                mReceiverRegistered = true;
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }
    }

    public void onResume(Activity activity) {
        mResumedActivityRef = new WeakReference<>(activity);
    }

    public void onStop(Activity activity) {
        mActivities.remove(activity);
        if (mActivities.isEmpty() && mReceiverRegistered) {
            try {
                activity.getApplication().unregisterReceiver(mUniversalCopyBR);
            } catch (Throwable ignored) {
            }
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

        ArrayList<CopyNode> nodeList = traverseNode(decorView, screenWidth, screenHeight);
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

    private ArrayList<CopyNode> traverseNode(View nodeInfo, int screenWidth, int screenHeight) {
        ArrayList<CopyNode> nodeList = new ArrayList<>();
        if (nodeInfo == null || !nodeInfo.isShown()) {
            return nodeList;
        }
        String content = null;
        if (nodeInfo.getContentDescription() != null && !TextUtils.isEmpty(nodeInfo.getContentDescription().toString().trim())) {
            content = nodeInfo.getContentDescription().toString().trim();
        }
        String text = getTextInFilters(nodeInfo, mFilters);
        if (!TextUtils.isEmpty(text)) {
            content = text.trim();
        }
        if (!TextUtils.isEmpty(content)) {
            Rect rect = new Rect();
            if (nodeInfo.getGlobalVisibleRect(rect)
                    && checkBound(rect, screenWidth, screenHeight)
                    && rect.width() > 8 && rect.height() > 8) {
                nodeList.add(new CopyNode(rect, content));
            }
        }
        if (nodeInfo instanceof ViewGroup) {
            ViewGroup viewGroup = (ViewGroup) nodeInfo;
            for (int i = 0; i < viewGroup.getChildCount(); ++i) {
                nodeList.addAll(this.traverseNode(viewGroup.getChildAt(i), screenWidth, screenHeight));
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
            if (handler == null) {
                handler = new Handler(Looper.getMainLooper());
            }
            handler.post(XposedUniversalCopyHandler.this::startUniversalCopy);
        }
    };
}
