package com.forfan.bigbang.component.activity;

import android.os.Bundle;

import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.util.ToastUtil;

public class FeedbackActivity extends BaseActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ToastUtil.show("欢迎前往 GitHub 提交反馈：github.com/xjl456852/BigBangPlus");
        try {
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://github.com/xjl456852/BigBangPlus/issues"));
            startActivity(i);
        } catch (Throwable ignored) {
        }
        finish();
    }
}
