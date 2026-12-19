package com.forfan.bigbang.component.base;

import android.content.Intent;
import android.text.Html;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.forfan.bigbang.R;
import com.forfan.bigbang.util.EasyPermissions;

import java.util.List;

import rx.Observable;

public class PermissionActivity extends AppCompatActivity implements
        EasyPermissions.PermissionCallbacks {

    protected static final int RC_PERM = 123;
    protected static int reSting = R.string.ask_again;

    private CheckPermListener mListener;

    public interface CheckPermListener {
        void grantPermission();
        void denyPermission();
    }

    /**
     * Compatibility replacement for RxLifecycle bindToLifecycle().
     */
    public <T> Observable.Transformer<T, T> bindToLifecycle() {
        return observable -> observable.takeUntil(Observable.never());
    }

    public void checkPermission(CheckPermListener listener, int resString, String... mPerms) {
        mListener = listener;
        if (EasyPermissions.hasPermissions(this, mPerms)) {
            if (mListener != null) {
                mListener.grantPermission();
            }
        } else {
            CharSequence text = Html.fromHtml("<font color=\"#000000\">" + getString(resString) + "</font>");
            EasyPermissions.requestPermissions(this, text, RC_PERM, mPerms);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        EasyPermissions.onRequestPermissionsResult(requestCode, permissions, grantResults, this);
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onPermissionsGranted(int requestCode, List<String> perms) {
        if (mListener != null) {
            mListener.denyPermission();
        }
    }

    @Override
    public void onPermissionsAllGranted() {
        if (mListener != null) {
            mListener.grantPermission();
        }
    }

    @Override
    public void onPermissionsDenied(int requestCode, List<String> perms) {
        if (!EasyPermissions.checkDeniedPermissionsNeverAskAgain(this,
                getString(R.string.perm_tip),
                R.string.setting, R.string.cancel, null, perms)) {
            if (mListener != null) {
                mListener.denyPermission();
            }
        }
    }
}
