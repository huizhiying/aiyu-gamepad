package com.huiying.aiyugamepad;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.util.Base64;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 无障碍服务：负责
 *  1) 悬浮球 / 面板（OverlayController）
 *  2) 截图（takeScreenshot）
 *  3) 手势（dispatchGesture：点击 / 长按 / 滑动）
 *  4) 读取当前界面文字
 *  5) 托管陪玩引擎（AgentEngine）与语音朗读
 */
public class PadAccessibilityService extends AccessibilityService {
    private static final String TAG = "AiyuPadSvc";

    private static volatile PadAccessibilityService instance;

    public static PadAccessibilityService get() { return instance; }

    private Prefs prefs;
    private OverlayController overlay;
    private AgentEngine engine;
    private TextToSpeech tts;
    private volatile boolean ttsReady = false;

    private final Handler main = new Handler(Looper.getMainLooper());
    private long lastShotAt = 0;
    private volatile int screenW = 0, screenH = 0;

    /** 一帧截图处理后的成果。 */
    public static class Shot {
        public String jpegBase64;
        public int origW, origH;
        public boolean mostlyBlack;
        public int[] thumb;
        public int thumbW, thumbH;
        public List<UiNode> nodes = new ArrayList<>();
    }

    /** 界面上的一个文字/按钮控件（坐标已归一化到 0–1000）。 */
    public static class UiNode {
        public String text;
        public boolean clickable;
        public int nx, ny;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        prefs = new Prefs(this);
        // 插件总开关关闭时：不挂悬浮球、不接管任何事件，并主动把自己从系统无障碍里停掉。
        if (!prefs.isPluginEnabled()) {
            if (instance == this) instance = null;
            try { disableSelf(); } catch (Throwable ignore) { }
            return;
        }
        instance = this;
        refreshScreenSize();

        overlay = new OverlayController(this, prefs);
        overlay.setCallbacks(new OverlayController.Callbacks() {
            @Override public void onStart() { startSession(); }
            @Override public void onStop() { stopSession(); }
            @Override public void onSay() { openSayActivity(); }
            @Override public void onSettings() { openMainActivity(); }
        });
        overlay.attach();

        try {
            tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
                @Override public void onInit(int status) {
                    if (status == TextToSpeech.SUCCESS && tts != null) {
                        try {
                            tts.setLanguage(Locale.SIMPLIFIED_CHINESE);
                            ttsReady = true;
                        } catch (Throwable ignore) { }
                    }
                }
            });
        } catch (Throwable ignore) { }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        refreshScreenSize();
        try { if (overlay != null) overlay.refreshMetrics(); } catch (Throwable ignore) { }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override
    public void onInterrupt() { }

    @Override
    public boolean onUnbind(Intent intent) {
        cleanup();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    private void cleanup() {
        try { if (engine != null) { engine.stop(); engine = null; } } catch (Throwable ignore) { }
        try { if (overlay != null) { overlay.detach(); overlay = null; } } catch (Throwable ignore) { }
        try { if (tts != null) { tts.shutdown(); } } catch (Throwable ignore) { }
        tts = null;
        ttsReady = false;
        if (instance == this) instance = null;
    }

    /**
     * 主界面总开关关闭时调用：停掉陪玩引擎 → 立刻摘掉悬浮球/气泡面板 → disableSelf() 关闭无障碍服务。
     * 关闭后本服务不会留在后台，也不会再往爱语发任何请求。
     */
    public void shutdownAndDisable() {
        try { if (engine != null) { engine.stop(); } } catch (Throwable ignore) { }
        engine = null;
        cleanup();
        try { disableSelf(); } catch (Throwable ignore) { }
    }

    // ======================= 会话控制 =======================

    private void startSession() {
        if (engine != null) return;
        if (overlay == null) return;
        engine = new AgentEngine(this, prefs, new AgentEngine.Listener() {
            @Override public void onStatus(final String s) {
                main.post(new Runnable() { @Override public void run() {
                    if (overlay != null) overlay.setStatus(s);
                } });
            }
            @Override public void onSpeech(final String text) {
                main.post(new Runnable() { @Override public void run() {
                    if (overlay != null) overlay.setSpeech(text);
                    speak(text);
                } });
            }
            @Override public void onAction(final String a) {
                main.post(new Runnable() { @Override public void run() {
                    if (overlay != null) overlay.setAction(a);
                } });
            }
            @Override public void onFinished(final String reason, final boolean isError) {
                main.post(new Runnable() { @Override public void run() {
                    if (overlay != null) {
                        overlay.setRunning(false);
                        overlay.setStatus(isError ? "出错了" : "已停止");
                        overlay.setAction(reason);
                        overlay.showBubble((isError ? "⚠ " : "🎮 ") + reason, 7000);
                    }
                } });
                engine = null;
            }
        });
        overlay.setRunning(true);
        overlay.setSpeech("");
        overlay.setAction("");
        overlay.setStatus("准备开始…");
        engine.start();
    }

    private void stopSession() {
        if (engine != null) engine.stop();
    }

    private void speak(String text) {
        if (text == null || text.isEmpty()) return;
        if (!ttsReady || tts == null || prefs == null || !prefs.getTts()) return;
        String clean = text.length() > 180 ? text.substring(0, 180) : text;
        try {
            tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "aiyu_" + System.currentTimeMillis());
        } catch (Throwable ignore) { }
    }

    private void openSayActivity() {
        try {
            Intent i = new Intent(this, SayActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Log.w(TAG, "openSayActivity failed", t);
        }
    }

    private void openMainActivity() {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Log.w(TAG, "openMainActivity failed", t);
        }
    }

    // ======================= 屏幕尺寸 =======================

    private void refreshScreenSize() {
        try {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            Rect b = wm.getCurrentWindowMetrics().getBounds();
            screenW = b.width();
            screenH = b.height();
        } catch (Throwable t) {
            screenW = getResources().getDisplayMetrics().widthPixels;
            screenH = getResources().getDisplayMetrics().heightPixels;
        }
    }

    // ======================= 截图 =======================

    /** 同步截一张图（阻塞，工作线程调用），返回带坐标网格的 JPEG base64。 */
    public Shot captureFrame(int maxSide) {
        Bitmap raw = takeScreenshotBlocking();
        if (raw == null) return null;
        refreshScreenSize();
        Shot s = new Shot();
        try {
            ImageAnnotator.Frame fr = ImageAnnotator.annotate(raw, maxSide);
            s.origW = fr.origW;
            s.origH = fr.origH;
            s.mostlyBlack = fr.mostlyBlack;
            s.thumb = fr.thumb;
            s.thumbW = fr.thumbW;
            s.thumbH = fr.thumbH;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            fr.annotated.compress(Bitmap.CompressFormat.JPEG, 74, bos);
            s.jpegBase64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
            if (fr.annotated != raw) {
                try { fr.annotated.recycle(); } catch (Throwable ignore) { }
            }
        } catch (Throwable t) {
            Log.w(TAG, "annotate failed", t);
            return null;
        } finally {
            try { raw.recycle(); } catch (Throwable ignore) { }
        }
        s.nodes = dumpUiNodes(40);
        return s;
    }

    private Bitmap takeScreenshotBlocking() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null;

        // 系统限制截图频率，距离上次太近就等一等
        long wait = 480 - (SystemClock.elapsedRealtime() - lastShotAt);
        if (wait > 0) SystemClock.sleep(wait);

        // 先把悬浮窗藏起来，别挡着游戏画面
        main.post(new Runnable() { @Override public void run() {
            if (overlay != null) overlay.setCaptureHidden(true);
        } });
        SystemClock.sleep(100);

        Bitmap result = null;
        try {
            for (int attempt = 0; attempt < 3 && result == null; attempt++) {
                result = takeOneScreenshot(3500);
                lastShotAt = SystemClock.elapsedRealtime();
                if (result == null) {
                    SystemClock.sleep(420);
                }
            }
        } finally {
            main.post(new Runnable() { @Override public void run() {
                if (overlay != null) overlay.setCaptureHidden(false);
            } });
        }
        return result;
    }

    /**
     * 快速截一张原图并只生成 96 列亮度缩略图（不画网格、不压 JPEG、不动悬浮窗），
     * 给棋类/回合制「本地等画面变化」轮询用，省掉每秒钟一次模型请求。
     */
    public int[] captureThumbFast(long minIntervalMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null;
        long wait = Math.max(0, minIntervalMs) - (SystemClock.elapsedRealtime() - lastShotAt);
        if (wait > 0) SystemClock.sleep(wait);
        Bitmap raw = null;
        for (int attempt = 0; attempt < 2 && raw == null; attempt++) {
            raw = takeOneScreenshot(1600);
            lastShotAt = SystemClock.elapsedRealtime();
            if (raw == null) SystemClock.sleep(180);
        }
        if (raw == null) return null;
        try {
            return ImageAnnotator.thumbOf(raw);
        } finally {
            try { raw.recycle(); } catch (Throwable ignore) { }
        }
    }

    private Bitmap takeOneScreenshot(long timeoutMs) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Bitmap> ref = new AtomicReference<>();
        final AtomicReference<String> errRef = new AtomicReference<>("timeout");
        main.post(new Runnable() {
            @Override public void run() {
                try {
                    takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                        @Override public void onSuccess(ScreenshotResult res) {
                            try {
                                Bitmap hb = Bitmap.wrapHardwareBuffer(res.getHardwareBuffer(), res.getColorSpace());
                                if (hb != null) {
                                    Bitmap sw = hb.copy(Bitmap.Config.ARGB_8888, false);
                                    if (sw != null) ref.set(sw);
                                }
                            } catch (Throwable t) {
                                errRef.set(String.valueOf(t));
                            } finally {
                                try { res.getHardwareBuffer().close(); } catch (Throwable ignore) { }
                                latch.countDown();
                            }
                        }

                        @Override public void onFailure(int errorCode) {
                            errRef.set("失败码 " + errorCode);
                            latch.countDown();
                        }
                    });
                } catch (Throwable t) {
                    errRef.set(String.valueOf(t));
                    latch.countDown();
                }
            }
        });
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignore) {
        }
        Bitmap result = ref.get();
        if (result == null) Log.w(TAG, "takeScreenshot failed: " + errRef.get());
        return result;
    }

    // ======================= 手势 =======================

    public boolean performTapSync(int x, int y, long durationMs) {
        refreshScreenSize();
        final int px = clamp(x, 0, Math.max(0, screenW - 1));
        final int py = clamp(y, 0, Math.max(0, screenH - 1));
        Path p = new Path();
        p.moveTo(px, py);
        p.lineTo(px, py);
        return performGestureSync(p, Math.max(30, durationMs));
    }

    public boolean performSwipeSync(int x1, int y1, int x2, int y2, long durationMs) {
        refreshScreenSize();
        Path p = new Path();
        p.moveTo(clamp(x1, 0, Math.max(0, screenW - 1)), clamp(y1, 0, Math.max(0, screenH - 1)));
        p.lineTo(clamp(x2, 0, Math.max(0, screenW - 1)), clamp(y2, 0, Math.max(0, screenH - 1)));
        return performGestureSync(p, Math.max(60, durationMs));
    }

    private boolean performGestureSync(Path path, long durationMs) {
        try {
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, durationMs);
            final GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
            final CountDownLatch latch = new CountDownLatch(1);
            final boolean[] ok = {false};
            main.post(new Runnable() {
                @Override public void run() {
                    try {
                        dispatchGesture(gd, new GestureResultCallback() {
                            @Override public void onCompleted(GestureDescription g) {
                                ok[0] = true;
                                latch.countDown();
                            }
                            @Override public void onCancelled(GestureDescription g) {
                                ok[0] = false;
                                latch.countDown();
                            }
                        }, null);
                    } catch (Throwable t) {
                        Log.w(TAG, "dispatchGesture error", t);
                        latch.countDown();
                    }
                }
            });
            latch.await(durationMs + 2500, TimeUnit.MILLISECONDS);
            return ok[0];
        } catch (Throwable t) {
            Log.w(TAG, "gesture error", t);
            return false;
        }
    }

    public void doBack() {
        try { performGlobalAction(GLOBAL_ACTION_BACK); } catch (Throwable ignore) { }
    }

    public void doHome() {
        try { performGlobalAction(GLOBAL_ACTION_HOME); } catch (Throwable ignore) { }
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ======================= 读取界面控件（文字 + 坐标） =======================

    /** 把当前界面上的文字/按钮控件收集成紧凑列表（借鉴 dsh-mobile-use 的"文字树"思路）。 */
    public List<UiNode> dumpUiNodes(int maxNodes) {
        List<UiNode> out = new ArrayList<>();
        try {
            refreshScreenSize();
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) collectNodes(root, out, 0, maxNodes);
        } catch (Throwable ignore) { }
        return out;
    }

    private void collectNodes(AccessibilityNodeInfo n, List<UiNode> out, int depth, int maxNodes) {
        if (n == null || depth > 20 || out.size() >= maxNodes) return;
        try {
            String label = "";
            CharSequence t = n.getText();
            if (t != null) label = t.toString().trim();
            if (label.isEmpty()) {
                CharSequence d = n.getContentDescription();
                if (d != null) label = d.toString().trim();
            }
            if (!label.isEmpty() && label.length() <= 28 && screenW > 0 && screenH > 0) {
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                if (r.width() > 0 && r.height() > 0) {
                    UiNode node = new UiNode();
                    node.text = label.replace("\n", " ");
                    node.clickable = n.isClickable() || n.isCheckable();
                    node.nx = clamp(Math.round(r.centerX() * 1000f / screenW), 0, 1000);
                    node.ny = clamp(Math.round(r.centerY() * 1000f / screenH), 0, 1000);
                    // 去重：同文字且位置相近
                    boolean dup = false;
                    for (UiNode e : out) {
                        if (e.text.equals(node.text) && Math.abs(e.nx - node.nx) < 15 && Math.abs(e.ny - node.ny) < 15) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) out.add(node);
                }
            }
            int cnt = n.getChildCount();
            for (int i = 0; i < cnt; i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) collectNodes(c, out, depth + 1, maxNodes);
            }
        } catch (Throwable ignore) { }
    }
}