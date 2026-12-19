package com.forfan.bigbang.util;

import android.view.View;

public class UpdateUtil {

    public static void autoCheckUpdate() {
        // Legacy 360 Update SDK removed for Android 17 compatibility
    }

    public static void UserCheckUpdate(final View view) {
        SnackBarUtil.show(view, "当前为 万能分词 BigBangPlus v1.0.0（全离线 PP-OCRv6 + Jieba · 作者：解江磊）");
    }
}
