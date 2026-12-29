package com.huiying.aiyugamepad;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 悬浮窗：悬浮球 + 控制面板 + 她说话的对话气泡。
 * 全部用 TYPE_ACCESSIBILITY_OVERLAY，由无障碍服务挂载，不需要悬浮窗权限。
 */
public class OverlayController {

    public interface Callbacks {
        void onStart();
        void onStop();
        void onSay();
        void onSettings();
    }

    private final Context ctx;
    private final Prefs prefs;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float density;
    private int screenW, screenH;
    // 状态栏 / 刘海 / 手势导航条的安全区，避免悬浮球被各品牌系统栏挡住
    private int safeL, safeT, safeR, safeB;
    private final int ballSize;

    private TextView ball;
    private WindowManager.LayoutParams ballLp;
    private boolean ballAdded;

    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private boolean panelAdded;

    private FrameLayout bubbleRoot;
    private TextView bubbleText;
    private WindowManager.LayoutParams bubbleLp;
    private boolean bubbleAdded;
    private boolean bubbleShowing;

    private TextView tvStatus, tvSpeech, tvAction, btnStart, btnStop;
    private boolean running;
    private boolean captureHidden;
    private Callbacks callbacks;

    private final Runnable hideBubble = new Runnable() {
        @Override public void run() {
            bubbleShowing = false;
            applyVisibility();
        }
    };

    public OverlayController(AccessibilityService service, Prefs prefs) {
        this.ctx = service;
        this.prefs = prefs;
        this.wm = (WindowManager) service.getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = service.getResources().getDisplayMetrics();
        this.density = dm.density;
        this.ballSize = dp(54);
        updateMetrics();
    }

    private void updateMetrics() {
        try {
            WindowMetrics wmMetrics = wm.getCurrentWindowMetrics();
            Rect b = wmMetrics.getBounds();
            if (b.width() > 0 && b.height() > 0) {
                screenW = b.width();
                screenH = b.height();
            }
            WindowInsets insets = wmMetrics.getWindowInsets();
            Insets sys = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            safeL = Math.max(0, sys.left);
            safeT = Math.max(0, sys.top);
            safeR = Math.max(0, sys.right);
            safeB = Math.max(0, sys.bottom);
        } catch (Throwable ignore) {
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            screenW = dm.widthPixels;
            screenH = dm.heightPixels;
            safeL = safeT = safeR = safeB = 0;
        }
        if (screenW < dp(120)) screenW = dp(120);
        if (screenH < dp(120)) screenH = dp(120);
        // 极端情况（横竖屏切换瞬间）安全区把可用范围挤没了就退回全屏
        if (safeL + safeR > screenW - dp(54)) { safeL = safeR = 0; }
        if (safeT + safeB > screenH - dp(54)) { safeT = safeB = 0; }
    }

    private int minBallX() { return safeL; }
    private int maxBallX() { return Math.max(safeL, screenW - safeR - ballSize); }
    private int minBallY() { return safeT; }
    private int maxBallY() { return Math.max(safeT, screenH - safeB - ballSize); }

    /** 旋转屏幕 / 折叠屏展开收起 / 分屏变化时，重新读取尺寸与安全区并夹回可见范围。 */
    public void refreshMetrics() {
        updateMetrics();
        if (ballLp != null) {
            ballLp.x = clamp(ballLp.x, minBallX(), maxBallX());
            ballLp.y = clamp(ballLp.y, minBallY(), maxBallY());
            try { if (ballAdded) wm.updateViewLayout(ball, ballLp); } catch (Throwable ignore) { }
        }
        if (panelAdded) hidePanel();
        if (bubbleText != null) {
            bubbleText.setMaxWidth((int) (Math.max(dp(120), screenW - safeL - safeR) * 0.8f));
        }
        if (bubbleLp != null) {
            bubbleLp.y = safeT + dp(20);
            try { if (bubbleAdded) wm.updateViewLayout(bubbleRoot, bubbleLp); } catch (Throwable ignore) { }
        }
        applyVisibility();
    }

    public void setCallbacks(Callbacks c) { this.callbacks = c; }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }

    private int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private int overlayFlags() {
        return WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
    }

    // ======================= 挂载 / 卸载 =======================

    public void attach() {
        buildBall();
        buildPanel();
        buildBubble();
        ballLp = new WindowManager.LayoutParams(ballSize, ballSize,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                overlayFlags(), PixelFormat.TRANSLUCENT);
        ballLp.gravity = Gravity.TOP | Gravity.START;
        int bx = prefs.getBallX(), by = prefs.getBallY();
        ballLp.x = bx >= 0 ? clamp(bx, minBallX(), maxBallX()) : maxBallX() - dp(8);
        ballLp.y = by >= 0 ? clamp(by, minBallY(), maxBallY())
                : clamp((int) (screenH * 0.36f), minBallY(), maxBallY());
        try {
            wm.addView(ball, ballLp);
            ballAdded = true;
        } catch (Throwable ignore) { }
        applyVisibility();
    }

    public void detach() {
        main.removeCallbacksAndMessages(null);
        bubbleShowing = false;
        try { if (ballAdded) wm.removeView(ball); } catch (Throwable ignore) { }
        try { if (panelAdded) wm.removeView(panel); } catch (Throwable ignore) { }
        try { if (bubbleAdded) wm.removeView(bubbleRoot); } catch (Throwable ignore) { }
        ballAdded = panelAdded = bubbleAdded = false;
        callbacks = null;
    }

    // ======================= 构建视图 =======================

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private void buildBall() {
        ball = new TextView(ctx);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFFF9DB8, 0xFFE86A92});
        g.setShape(GradientDrawable.OVAL);
        g.setStroke(dp(2), 0x88FFFFFF);
        ball.setBackground(g);
        ball.setText("🎮");
        ball.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23);
        ball.setGravity(Gravity.CENTER);
        ball.setElevation(dp(6));
        ball.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            int startX, startY;
            boolean moved;

            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        startX = ballLp.x;
                        startY = ballLp.y;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        int dx = Math.round(e.getRawX() - downRawX);
                        int dy = Math.round(e.getRawY() - downRawY);
                        if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) moved = true;
                        ballLp.x = clamp(startX + dx, minBallX(), maxBallX());
                        ballLp.y = clamp(startY + dy, minBallY(), maxBallY());
                        try { if (ballAdded) wm.updateViewLayout(ball, ballLp); } catch (Throwable ignore) { }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (!moved && e.getActionMasked() == MotionEvent.ACTION_UP) {
                            togglePanel();
                        } else if (moved) {
                            prefs.setBallPos(ballLp.x, ballLp.y);
                        }
                        return true;
                }
                return false;
            }
        });
    }

    private TextView pill(String text, int bgColor, int fgColor, float sp, int padVDp) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fgColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(padVDp), dp(8), dp(padVDp));
        tv.setBackground(round(bgColor, 12));
        tv.setClickable(true);
        tv.setFocusable(false);
        return tv;
    }

    private LinearLayout.LayoutParams lp(int w, int h, int mtDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                w == 0 ? LinearLayout.LayoutParams.MATCH_PARENT : (w < 0 ? w : dp(w)),
                h == 0 ? LinearLayout.LayoutParams.WRAP_CONTENT : (h < 0 ? h : dp(h)));
        p.topMargin = dp(mtDp);
        return p;
    }

    private void buildPanel() {
        panel = new LinearLayout(ctx);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = round(0xFFFFFFFF, 18);
        bg.setStroke(dp(1), 0x22000000);
        panel.setBackground(bg);
        panel.setElevation(dp(8));

        // 标题行
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(ctx);
        title.setText("陪玩手柄");
        title.setTextColor(0xFF2A2A32);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        tvStatus = new TextView(ctx);
        tvStatus.setText("待命");
        tvStatus.setTextColor(0xFFE86A92);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        header.addView(tvStatus);
        panel.addView(header);

        // 她的话
        tvSpeech = new TextView(ctx);
        tvSpeech.setTextColor(0xFF3A3A44);
        tvSpeech.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvSpeech.setMaxLines(4);
        tvSpeech.setLineSpacing(dp(2), 1f);
        tvSpeech.setVisibility(View.GONE);
        panel.addView(tvSpeech, lp(0, 0, 8));

        // 最近动作
        tvAction = new TextView(ctx);
        tvAction.setTextColor(0xFF9898A4);
        tvAction.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvAction.setMaxLines(2);
        tvAction.setVisibility(View.GONE);
        panel.addView(tvAction, lp(0, 0, 4));

        // 开始 / 停止
        btnStart = pill("▶  让她来玩", 0xFFE86A92, 0xFFFFFFFF, 15, 11);
        btnStart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                hidePanel();
                if (callbacks != null) callbacks.onStart();
            }
        });
        panel.addView(btnStart, lp(0, 44, 12));

        btnStop = pill("■  停止陪玩", 0xFF34343E, 0xFFFFFFFF, 15, 11);
        btnStop.setVisibility(View.GONE);
        btnStop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (callbacks != null) callbacks.onStop();
            }
        });
        panel.addView(btnStop, lp(0, 44, 12));

        // 底部小按钮行
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);

        TextView btnSay = pill("💬 对她说", 0xFFF4EEF2, 0xFF55555F, 12, 8);
        btnSay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                hidePanel();
                if (callbacks != null) callbacks.onSay();
            }
        });

        TextView btnSet = pill("⚙ 设置", 0xFFF4EEF2, 0xFF55555F, 12, 8);
        btnSet.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                hidePanel();
                if (callbacks != null) callbacks.onSettings();
            }
        });

        TextView btnFold = pill("收起", 0xFFF4EEF2, 0xFF55555F, 12, 8);
        btnFold.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { hidePanel(); }
        });

        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p1.setMargins(0, 0, dp(5), 0);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p2.setMargins(dp(2), 0, dp(2), 0);
        LinearLayout.LayoutParams p3 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.8f);
        p3.setMargins(dp(5), 0, 0, 0);
        row.addView(btnSay, p1);
        row.addView(btnSet, p2);
        row.addView(btnFold, p3);
        panel.addView(row, lp(0, 0, 10));

        panelLp = new WindowManager.LayoutParams(dp(258), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                overlayFlags(), PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        applyPanelState();
    }

    private void buildBubble() {
        bubbleRoot = new FrameLayout(ctx);
        bubbleRoot.setPadding(dp(14), dp(9), dp(14), dp(9));
        GradientDrawable bg = round(0xE622222B, 18);
        bg.setStroke(dp(1), 0x33FFFFFF);
        bubbleRoot.setBackground(bg);
        bubbleText = new TextView(ctx);
        bubbleText.setTextColor(0xFFFFFFFF);
        bubbleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        bubbleText.setMaxLines(4);
        bubbleText.setMaxWidth((int) (Math.max(dp(120), screenW - safeL - safeR) * 0.8f));
        bubbleText.setLineSpacing(dp(2), 1f);
        bubbleRoot.addView(bubbleText);
        bubbleRoot.setVisibility(View.GONE);

        bubbleLp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                overlayFlags() | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        bubbleLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        bubbleLp.y = safeT + dp(20);
    }

    // ======================= 面板显示 / 隐藏 =======================

    private void togglePanel() {
        if (panelAdded) hidePanel();
        else showPanel();
    }

    private void showPanel() {
        if (panelAdded || panel == null) return;
        int availW = Math.max(dp(180), screenW - safeL - safeR - dp(12));
        int pw = Math.min(dp(258), availW);
        panelLp.width = pw;
        panelLp.x = clamp(ballLp.x + ballSize - pw, safeL + dp(6), Math.max(safeL + dp(6), screenW - safeR - pw - dp(6)));
        panelLp.y = clamp(ballLp.y - dp(30), safeT + dp(6), Math.max(safeT + dp(6), screenH - safeB - dp(330)));
        try {
            wm.addView(panel, panelLp);
            panelAdded = true;
        } catch (Throwable ignore) { }
        applyVisibility();
    }

    private void hidePanel() {
        if (!panelAdded) return;
        try { wm.removeView(panel); } catch (Throwable ignore) { }
        panelAdded = false;
    }

    private void applyVisibility() {
        if (ball != null) ball.setVisibility(captureHidden ? View.INVISIBLE : View.VISIBLE);
        if (panel != null && panelAdded) panel.setVisibility(captureHidden ? View.INVISIBLE : View.VISIBLE);
        if (bubbleRoot != null) {
            boolean show = bubbleAdded && bubbleShowing && !captureHidden;
            bubbleRoot.setVisibility(show ? View.VISIBLE : (bubbleAdded ? View.INVISIBLE : View.GONE));
            if (!bubbleAdded) bubbleRoot.setVisibility(View.GONE);
        }
    }

    private void applyPanelState() {
        if (btnStart != null) btnStart.setVisibility(running ? View.GONE : View.VISIBLE);
        if (btnStop != null) btnStop.setVisibility(running ? View.VISIBLE : View.GONE);
        if (ball != null) ball.setText(running ? "⏳" : "🎮");
    }

    // ======================= 对外接口 =======================

    public void setRunning(boolean r) {
        running = r;
        applyPanelState();
        if (r) {
            setStatus("运行中");
        } else {
            setStatus("待命");
        }
    }

    public boolean isRunning() { return running; }

    public void setStatus(String text) {
        if (tvStatus != null) tvStatus.setText(text == null ? "" : text);
    }

    public void setSpeech(String text) {
        if (tvSpeech == null) return;
        if (text == null || text.trim().isEmpty()) {
            tvSpeech.setVisibility(View.GONE);
            tvSpeech.setText("");
        } else {
            tvSpeech.setText(text.trim());
            tvSpeech.setVisibility(View.VISIBLE);
            showBubble(text.trim(), 9000);
        }
    }

    public void setAction(String text) {
        if (tvAction == null) return;
        if (text == null || text.trim().isEmpty()) {
            tvAction.setVisibility(View.GONE);
            tvAction.setText("");
        } else {
            tvAction.setText(text.trim());
            tvAction.setVisibility(View.VISIBLE);
        }
    }

    /** 只在屏幕上飘一个气泡（不依赖面板）。 */
    public void showBubble(String text, long durationMs) {
        if (bubbleRoot == null || text == null || text.trim().isEmpty()) return;
        bubbleText.setText(text.trim());
        bubbleShowing = true;
        main.removeCallbacks(hideBubble);
        if (!bubbleAdded) {
            try {
                wm.addView(bubbleRoot, bubbleLp);
                bubbleAdded = true;
            } catch (Throwable ignore) { }
        }
        applyVisibility();
        main.postDelayed(hideBubble, durationMs);
    }

    /** 截图前把悬浮窗藏起来，避免挡住游戏画面（截图发给她的她不该看到按键）。 */
    public void setCaptureHidden(boolean hidden) {
        captureHidden = hidden;
        applyVisibility();
    }
}