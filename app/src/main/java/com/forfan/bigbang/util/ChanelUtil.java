package com.forfan.bigbang.util;

import android.content.Context;

public class ChanelUtil {

    public static String getChanelName(Context context) {
        return "enhanced";
    }

    public static boolean is360SDK(Context context) {
        return false;
    }

    public static boolean isForTest(Context context) {
        return false;
    }

    public static boolean isXposedApk(Context context) {
        return true;
    }
}
