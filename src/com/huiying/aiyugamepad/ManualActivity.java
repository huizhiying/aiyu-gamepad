package com.huiying.aiyugamepad;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 内置使用说明：把打包进 APK 的 assets/manual.md 用纯文本方式展示。
 * 首次启动（Prefs.isManualRead()==false）自动打开，点「已阅，不再提醒」后记录并关闭；
 * 之后可在主界面最下面「查看使用说明」再次打开。
 */
public class ManualActivity extends Activity {

    private static final int PINK = 0xFFE86A92;
    private static final int PINK_DARK = 0xFFD4537C;
    private static final int DARK = 0xFF2A2A32;
    private static final int GRAY = 0xFF8A8A96;

    private boolean firstLaunch = false;
    private Prefs prefs;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        firstLaunch = getIntent() != null && getIntent().getBooleanExtra("first", false);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFFF7F4F8);

        // 顶部标题
        TextView title = new TextView(this);
        title.setText(firstLaunch ? "📖 使用说明（先看一下再开始玩）" : "📖 使用说明");
        title.setTextColor(DARK);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setBackgroundColor(Color.WHITE);
        title.setPadding(dp(18), dp(14), dp(18), dp(12));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        root.addView(title, tlp);

        // 正文滚动
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        TextView body = new TextView(this);
        body.setText(readManual());
        body.setTextColor(0xFF3A3A44);
        body.setTextSize(13);
        body.setLineSpacing(dp(3), 1f);
        body.setTextIsSelectable(true);
        body.setPadding(dp(16), dp(12), dp(16), dp(20));
        sv.addView(body, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        slp.topMargin = dp(52);
        slp.bottomMargin = dp(68);
        root.addView(sv, slp);

        // 底部固定按钮条
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER);
        bottom.setBackgroundColor(Color.WHITE);
        bottom.setPadding(dp(14), dp(10), dp(14), dp(10));

        TextView close = new TextView(this);
        close.setText(firstLaunch ? "已阅，不再提醒" : "关闭");
        close.setTextColor(Color.WHITE);
        close.setTextSize(16);
        close.setTypeface(Typeface.DEFAULT_BOLD);
        close.setGravity(Gravity.CENTER);
        close.setPadding(0, dp(11), 0, dp(11));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFFF8FB0, PINK});
        bg.setCornerRadius(dp(14));
        close.setBackground(bg);
        close.setClickable(true);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { markReadAndFinish(); }
        });
        bottom.addView(close, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        root.addView(bottom, blp);

        setContentView(root);
    }

    @Override
    public void onBackPressed() {
        if (firstLaunch) {
            markReadAndFinish();
            return;
        }
        super.onBackPressed();
    }

    private void markReadAndFinish() {
        if (firstLaunch || !prefs.isManualRead()) {
            prefs.setManualRead(true);
        }
        if (firstLaunch) {
            Toast.makeText(this, "已不再提醒；以后可在主界面最下面再次查看", Toast.LENGTH_SHORT).show();
        }
        finish();
    }

    private String readManual() {
        InputStream is = null;
        try {
            is = getAssets().open("manual.md");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            String s = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            if (!s.trim().isEmpty()) return s;
        } catch (Throwable ignore) {
        } finally {
            try { if (is != null) is.close(); } catch (Throwable ignore) { }
        }
        return "使用说明读取失败。\n请确认安装的是完整版 APK，或重新安装一次。\n\n" +
                "简要玩法：\n" +
                "1. 在主界面顶部「插件总开关」打开插件，并开启无障碍服务；\n" +
                "2. 在「连接爱语」里填外部访问服务的地址/伪 Key/模型名，测试连接；\n" +
                "3. 在「游戏中心」打开内置五子棋或已导入的游戏包；\n" +
                "4. 不玩时关闭插件总开关，避免和其他爱语插件冲突。";
    }
}