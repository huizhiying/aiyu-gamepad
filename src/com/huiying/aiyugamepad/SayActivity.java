package com.huiying.aiyugamepad;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** 「对她说句话」输入框：会连同下一张游戏截图一起发给她。 */
public class SayActivity extends Activity {

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(18), dp(20), dp(14));

        TextView title = new TextView(this);
        title.setText("对她说句话");
        title.setTextColor(0xFF2A2A32);
        title.setTextSize(17);
        title.getPaint().setFakeBoldText(true);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("会连同当前游戏画面一起发给她，她在下一步就能看到");
        sub.setTextColor(0xFF8A8A96);
        sub.setTextSize(12);
        sub.setPadding(0, dp(4), 0, dp(10));
        root.addView(sub);

        final EditText et = new EditText(this);
        et.setHint("比如：让让我嘛～ / 点右上角那个 / 你执白");
        et.setHintTextColor(0xFFB0B0BA);
        et.setTextColor(0xFF2A2A32);
        et.setTextSize(15);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setMinLines(2);
        et.setMaxLines(4);
        et.setGravity(Gravity.TOP);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(0xFFF6F2F5);
        bg.setStroke(dp(1), 0x22000000);
        et.setBackground(bg);
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
        root.addView(et, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(12), 0, 0);

        TextView cancel = pill("取消", 0xFFF0EDF1, 0xFF55555F);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });

        final TextView send = pill("发送", 0xFFE86A92, 0xFFFFFFFF);
        send.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doSend(et); }
        });

        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p1.setMargins(0, 0, dp(6), 0);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p2.setMargins(dp(6), 0, 0, 0);
        row.addView(cancel, p1);
        row.addView(send, p2);
        root.addView(row);

        et.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                    doSend(et);
                    return true;
                }
                return false;
            }
        });

        setContentView(root);
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.88f);
            getWindow().setAttributes(lp);
        } catch (Throwable ignore) { }
        et.requestFocus();
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private TextView pill(String text, int bg, int fg) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(15);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(11), 0, dp(11));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(12));
        g.setColor(bg);
        tv.setBackground(g);
        tv.setClickable(true);
        return tv;
    }

    private void doSend(EditText et) {
        String t = et.getText().toString().trim();
        if (t.isEmpty()) {
            Toast.makeText(this, "先说点什么吧～", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean ok = AgentEngine.sendUserMessage(t);
        if (ok) Toast.makeText(this, "已发送，她下一步就能看到", Toast.LENGTH_SHORT).show();
        else Toast.makeText(this, "现在还没开始陪玩，发送失败", Toast.LENGTH_SHORT).show();
        finish();
    }
}