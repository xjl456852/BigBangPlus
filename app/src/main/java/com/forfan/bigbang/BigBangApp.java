package com.forfan.bigbang;

import android.app.Application;
import android.os.Looper;
import android.os.MessageQueue;

import com.forfan.bigbang.onestep.AppManager;
import com.forfan.bigbang.util.NotificationHelper;
import com.shang.commonjar.contentProvider.Global;

public class BigBangApp extends Application {
    private static BigBangApp instance;

    public static BigBangApp getInstance() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        Global.init(this);
        NotificationHelper.ensureChannels(this);
        Looper.myQueue().addIdleHandler(new MessageQueue.IdleHandler() {
            @Override
            public boolean queueIdle() {
                AppManager.getInstance(BigBangApp.this);
                return false;
            }
        });
    }
}
