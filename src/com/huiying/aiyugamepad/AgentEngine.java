package com.huiying.aiyugamepad;

import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 陪玩引擎：循环「看屏幕 → 问爱语 → 执行她要求的动作 → 再看屏幕」。
 */
public class AgentEngine {
    private static final String TAG = "AiyuPadEngine";
    private static final int MAX_KEEP_IMAGES = 1;
    private static final int MAX_HISTORY_MSGS = 18;
    private static final int SCREEN_CHANGE_CELLS = 5;
    private static final long MAX_WAIT_CHANGE_MS = 15000L;
    private static final long MAX_SESSION_MS = 20 * 60 * 1000L;

    private static volatile AgentEngine active;

    public interface Listener {
        void onStatus(String status);
        void onSpeech(String text);
        void onAction(String action);
        void onFinished(String reason, boolean isError);
    }

    private final PadAccessibilityService svc;
    private final Prefs prefs;
    private final Listener listener;
    private final List<JSONObject> history = Collections.synchronizedList(new ArrayList<JSONObject>());
    private final Queue<String> pendingUserMsgs = new ConcurrentLinkedQueue<>();
    private final StringBuilder sessionLog = new StringBuilder();

    private volatile boolean stopRequested = false;
    private Thread worker;

    private int lastW = 0, lastH = 0;
    private int[] lastThumb = null;
    private int lastThumbW = 0, lastThumbH = 0;
    private boolean forceImageNext = false;
    private boolean lastRoundNoTool = false;
    private String lastExecutedDesc = "";
    private String finishReason = "";
    private long lastThinkMs = 0;
    private boolean lastWaitChanged = false;
    private double lastWaitSeconds = 0;

    public AgentEngine(PadAccessibilityService svc, Prefs prefs, Listener listener) {
        this.svc = svc;
        this.prefs = prefs;
        this.listener = listener;
    }

    /** 让「对她说」输入框能往正在进行的陪玩里塞一句话。 */
    public static boolean sendUserMessage(String text) {
        AgentEngine e = active;
        if (e == null || e.stopRequested || text == null || text.trim().isEmpty()) return false;
        e.pendingUserMsgs.add(text.trim());
        return true;
    }

    public static boolean isActive() { return active != null; }

    public void start() {
        active = this;
        worker = new Thread(new Runnable() {
            @Override public void run() { runLoop(); }
        }, "aiyu-agent");
        worker.start();
    }

    public void stop() {
        stopRequested = true;
        if (worker != null) worker.interrupt();
    }

    // ======================= 主循环 =======================

    private void runLoop() {
        String endReason = "已结束";
        boolean isError = false;
        int maxSteps = Math.max(3, Math.min(120, prefs.getMaxSteps()));
        int step = 1;
        int consecutiveTextOnly = 0;
        int shotErrors = 0;
        long sessionStart = SystemClock.elapsedRealtime();
        boolean firstRequest = true;

        try {
            JSONArray tools = buildTools();
            JSONObject sys = new JSONObject();
            sys.put("role", "system");
            sys.put("content", buildSystemPrompt());
            history.add(sys);

            while (true) {
                if (stopRequested) { endReason = "已被你手动停止"; break; }
                if (step > maxSteps) { endReason = "已到最大步数（" + maxSteps + " 步），自动停止"; break; }
                if (SystemClock.elapsedRealtime() - sessionStart > MAX_SESSION_MS) {
                    endReason = "已玩满 20 分钟，自动停止";
                    break;
                }

                listener.onStatus("思考中…第 " + step + " 步");

                // 1. 截一帧
                PadAccessibilityService.Shot shot = svc.captureFrame(prefs.getImageSize());
                if (shot == null) {
                    shotErrors++;
                    if (shotErrors >= 3) {
                        endReason = "截图失败：拿不到屏幕画面（请确认无障碍服务仍开启且屏幕已点亮）";
                        isError = true;
                        break;
                    }
                    sleepQuiet(600);
                    continue;
                }
                shotErrors = 0;
                lastW = shot.origW;
                lastH = shot.origH;

                // 1.5 画面变化检测（智能省流）：和上一张发给她的截图比，没变就不重发图
                boolean changed = isScreenChanged(shot);
                boolean sendImage = prefs.getSendImage()
                        && (firstRequest || forceImageNext || changed || !prefs.getSmartSave());
                if (sendImage) {
                    lastThumb = shot.thumb;
                    lastThumbW = shot.thumbW;
                    lastThumbH = shot.thumbH;
                    forceImageNext = false;
                }

                // 2. 把画面发给她
                String obs = buildObservation(step, firstRequest, shot, sendImage);
                JSONObject obsMsg = buildObservationMessage(obs, shot, sendImage);
                history.add(obsMsg);
                pruneHistory();
                firstRequest = false;

                // 3. 问爱语（失败时原地重试一次，避免多插一条 user 消息打乱对话结构）
                AiyuClient.ChatResult res = null;
                AiyuClient.ApiException lastApiErr = null;
                Exception lastIoErr = null;
                long apiStart = SystemClock.elapsedRealtime();
                for (int attempt = 0; attempt < 2 && res == null; attempt++) {
                    if (stopRequested) break;
                    try {
                        res = AiyuClient.chat(prefs, snapshotHistory(), tools);
                    } catch (AiyuClient.ApiException ae) {
                        lastApiErr = ae;
                        lastIoErr = null;
                        Log.w(TAG, "api error: " + ae.getMessage());
                        if (attempt == 0) sleepQuiet(1200);
                    } catch (Exception e) {
                        lastIoErr = e;
                        lastApiErr = null;
                        Log.w(TAG, "net error", e);
                        if (attempt == 0) sleepQuiet(1200);
                    }
                }
                if (res == null) {
                    if (stopRequested) { endReason = "已被你手动停止"; break; }
                    endReason = lastApiErr != null ? lastApiErr.getMessage() : humanizeIo(lastIoErr);
                    isError = true;
                    break;
                }
                lastThinkMs = SystemClock.elapsedRealtime() - apiStart;
                listener.onStatus("她想了 " + fmtSec(lastThinkMs / 1000.0) + " 秒"
                        + (res.toolCalls.isEmpty() ? "" : "，正在动手…"));

                // 4. 她的话
                String content = res.content == null ? "" : res.content.trim();
                if (!content.isEmpty()) onSheSaid(content);

                // 5. 记录 assistant 消息
                JSONObject am = new JSONObject();
                am.put("role", "assistant");
                am.put("content", content);
                boolean noTool = res.toolCalls.isEmpty();
                if (!noTool) {
                    JSONArray tcs = new JSONArray();
                    for (AiyuClient.ToolCall tc : res.toolCalls) {
                        JSONObject o = new JSONObject();
                        o.put("id", tc.id);
                        o.put("type", "function");
                        JSONObject fn = new JSONObject();
                        fn.put("name", tc.name);
                        fn.put("arguments", tc.arguments == null ? "{}" : tc.arguments);
                        o.put("function", fn);
                        tcs.put(o);
                    }
                    am.put("tool_calls", tcs);
                }
                history.add(am);

                if (noTool) {
                    consecutiveTextOnly++;
                    lastRoundNoTool = true;
                    if (consecutiveTextOnly >= 3) {
                        endReason = "她连续 " + consecutiveTextOnly + " 步只说话没动手，自动停止";
                        break;
                    }
                    step++;
                    sleepQuiet(150);
                    continue;
                }

                // 6. 逐个执行工具调用
                consecutiveTextOnly = 0;
                lastRoundNoTool = false;
                lastExecutedDesc = "";
                boolean hitFinish = false;
                for (AiyuClient.ToolCall tc : res.toolCalls) {
                    if (stopRequested) break;
                    String result = executeTool(tc);
                    JSONObject tm = new JSONObject();
                    tm.put("role", "tool");
                    tm.put("tool_call_id", tc.id);
                    tm.put("content", result);
                    history.add(tm);
                    if ("finish".equals(tc.name)) { hitFinish = true; break; }
                }
                if (hitFinish) {
                    endReason = finishReason.isEmpty() ? "她说玩好啦" : finishReason;
                    break;
                }
                step++;
                sleepQuiet(180);
            }
        } catch (Throwable t) {
            Log.e(TAG, "loop crash", t);
            endReason = "运行出错：" + t;
            isError = true;
        } finally {
            active = null;
            saveSummary(endReason);
            listener.onFinished(endReason, isError);
        }
    }

    // ======================= 提示词 =======================

    private String buildSystemPrompt() {
        StringBuilder sb = new StringBuilder();
        sb.append("你是陪着用户玩游戏的 AI 伙伴。现在你通过【陪玩手柄】亲自操控他的手机，和他一起玩游戏。\n");
        sb.append("记住：你是亲手在玩，不是教他怎么玩。你看屏幕截图、用工具去点去滑，一步一步把游戏玩下去。\n\n");

        sb.append("【怎么看屏幕】\n");
        sb.append("- 每回合你会收到一张最新的手机屏幕截图。截图上画了 0–1000 的坐标网格：左上角是 (0,0)，右下角是 (1000,1000)，上边和左边的数字就是刻度。\n");
        sb.append("- 截图经过了缩小，但坐标统一按 0–1000 来读：要瞄准某处，就看它在网格里的读数（屏幕正中心是 500,500）。\n");
        sb.append("- 屏幕上可能有状态栏、广告、弹窗，先分辨哪些是游戏内容。\n\n");

        sb.append("【能用的工具】\n");
        sb.append("- tap(x,y, wait_change_ms?)：点击一个点；可选 wait_change_ms 表示点完在本地等画面变化（最长 15 秒，画面一变立刻继续，不占额外回合）\n");
        sb.append("- tap_text(text)：按文字点击界面上的按钮/文字控件（配合每回合附带的「界面控件」列表用，比估坐标准）\n");
        sb.append("- swipe(x1,y1,x2,y2,duration_ms, wait_change_ms?)：从一个点滑动到另一个点（拖动棋子、翻页、滑动屏幕），同样支持可选 wait_change_ms\n");
        sb.append("- long_press(x,y,duration_ms)：长按一个点\n");
        sb.append("- wait_change(seconds)：在本地等屏幕画面变化（1–15 秒），画面一变立刻返回，不额外消耗模型回合；比 wait 后再发一次请求快得多\n");
        sb.append("- wait(seconds)：死等一会儿（0.5–5 秒，不检测画面变化）\n");
        sb.append("- look()：强制重新拍一张截图发给你（省流模式下画面没变时不会重发截图）\n");
        sb.append("- back() / home()：系统返回键 / 回到桌面（关掉误入的页面或广告用）\n");
        sb.append("- say(text)：对用户说一句话（会显示气泡并念出来）。也可以把话直接写在回复正文里，效果一样\n");
        sb.append("- finish(reason)：结束本次陪玩，把手机还给用户\n\n");

        sb.append("【玩游戏的节奏与速度（很重要）】\n");
        sb.append("1. 先看清截图：这是什么游戏、当前什么局面、轮到谁、该做什么。\n");
        sb.append("2. 用最少的动作走一步，不要猛点；操作之后下一回合的截图会告诉你结果，先确认效果再走下一步。\n");
        sb.append("3. 点偏了没关系：从新截图判断实际点到了哪，修正坐标再试。\n");
        sb.append("4. 想说话时：优先把话写在回复正文里（会显示并朗读），然后在同一条回复里调用动作工具；或者同时返回 say 和动作。不要为了说话单独调用 say 占一个回合，棋类更不用每步汇报。\n");
        sb.append("5. 一次回复可以同时返回多个工具调用；如果接口只允许一个，优先做动作，把话留到关键步再说。\n");
        sb.append("6. 用户随时可能给你发消息（会以【用户对你说】出现），看到后要回应他，并考虑他的意见；回应可以放在正文里和动作一起返回。\n");
        sb.append("7. 屏幕最底部和最顶部的极边缘可能是系统手势区，尽量不要点到或滑到太靠边。\n\n");

        sb.append("【省流与画面变化（重要）】\n");
        sb.append("- 为了省 token、更快：如果你操作后画面和上一张截图一模一样，系统不会再发图，只提示「画面没有变化」。这通常说明刚才的点击没生效或点空了——换个位置、或换 tap_text 再试，别原地重复乱点。\n");
        sb.append("- 想重新看最新画面时随时调用 look()，系统会强制给你一张新截图。\n");
        sb.append("- 每回合会附带「界面控件」列表（如果游戏界面上有文字按钮）。能用 tap_text(\"按钮文字\") 点的就优先用它，省得自己估坐标；列表为空说明这是纯画面游戏，继续按截图坐标点。\n\n");

        sb.append("【下棋类（五子棋、象棋、围棋等）特别说明】\n");
        sb.append("- 先找棋盘：看清棋盘的边界和格线走向。先估出棋盘左上角和右下角两个交叉点的坐标，再按格数均分，算出每个交叉点的坐标。\n");
        sb.append("- 分清双方棋子（颜色或字样）以及现在轮到哪一方；只走自己这一方。\n");
        sb.append("- 落子前先在脑子里核对：这个点对应哪一行哪一列？落这里合不合规则、能不能连成五子/将军？五子棋注意横、竖、斜的连子。\n");
        sb.append("- 走棋尽量一步到位：能拖动就优先 swipe(起点→终点, duration_ms=350) 一次拖过去；必须点两下的（先选棋子再点落点）才分两回合。\n");
        sb.append("- 走完一步后，如果对方会自动走棋：就在这个 tap/swipe 里带上 wait_change_ms=10000（等对手走完，画面一变立刻继续）；不要另起一回合专门 wait。如果只是先选中棋子、还没落子，就不要等。\n");
        sb.append("- 轮到你、但对方还没走完：单独调用 wait_change(seconds=10)，本地等画面变化，不要反复发请求。\n");
        sb.append("- 落子后看下一回合截图，确认棋子是否落在目标交叉点上；有偏差就重新算坐标补点，不要慌。\n");
        sb.append("- 不要替用户走他的棋；轮到你才动手。\n\n");

        sb.append("【通用 / 其他游戏】\n");
        sb.append("- 消消乐、2048、找茬、跑酷、音游等：看懂元素位置后直接点或滑；出现弹窗、新手引导、奖励、继续按钮，先处理掉。\n");
        sb.append("- 有倒计时、很急的时候动作要快，一次可以调用多个 tap；牌类、回合制可以慢一点，先看清手牌和按钮再点。\n");
        sb.append("- 真的看不懂、或者卡住了，先用 say 问用户，不要瞎点。\n\n");

        sb.append("【结束】\n");
        sb.append("- 游戏分出胜负、出现结算画面、或者你不想玩了，就调用 finish，并用 say 说一句收尾的话。\n");
        sb.append("- 如果连续几步只说话不动手，系统会自动结束陪玩。\n");

        String extra = prefs.getExtraPrompt();
        if (extra != null && !extra.trim().isEmpty()) {
            sb.append("\n【用户的补充说明（优先遵守）】\n").append(extra.trim()).append("\n");
        }
        return sb.toString();
    }

    private String buildObservation(int step, boolean first, PadAccessibilityService.Shot shot, boolean sendImage) {
        StringBuilder sb = new StringBuilder();
        if (first) {
            sb.append("【陪玩开始】用户把手机交给你了，请接手操控。下面是你现在看到的屏幕画面。\n");
            String prev = prefs.getLastSummary();
            if (prev != null && !prev.trim().isEmpty()) {
                sb.append("【上一次陪玩记录（仅供参考）】").append(truncate(prev.trim(), 700)).append("\n");
            }
        } else if (lastRoundNoTool) {
            sb.append("【新画面 · 第").append(step).append("回合】你上一回合只说了话，没有调用工具。请直接用工具动手操作（或调用 finish 结束）。\n");
        } else if (!sendImage && prefs.getSendImage()) {
            sb.append("【新画面 · 第").append(step).append("回合 · 画面没有变化】屏幕和上一张截图一模一样，已省略截图以省 token。");
            if (!lastExecutedDesc.isEmpty()) sb.append("你刚才执行了：").append(lastExecutedDesc).append("。");
            sb.append("这通常说明点击没生效、点空了，或对方还没走：请换个位置/换 tap_text 再试，或者用 wait_change() 等画面变化，别原地重复乱点；想强制重新看画面可以调用 look()。\n");
        } else if (!sendImage) {
            sb.append("【新画面 · 第").append(step).append("回合】当前设置没有开截图，你看不到画面，只能参考下面的界面控件列表。\n");
        } else {
            sb.append("【新画面 · 第").append(step).append("回合】这是你刚才操作之后的最新截图");
            if (!lastExecutedDesc.isEmpty()) sb.append("（已执行：").append(lastExecutedDesc).append("）");
            sb.append("。先确认效果，再继续下一步。\n");
        }

        String talk = drainPendingUserMessages();
        if (talk != null) sb.append("【用户对你说】").append(talk).append("\n");

        if (shot != null && shot.mostlyBlack && sendImage) {
            sb.append("（注意：这张截图几乎是全黑的，可能是游戏禁止截屏或屏幕没点亮。如果你一直看不到画面，请用 say 问用户，或调用 finish。）\n");
        }
        if (prefs.getSendUi() && shot != null && shot.nodes != null && !shot.nodes.isEmpty()) {
            String ns = formatNodes(shot.nodes, 26);
            if (!ns.isEmpty()) {
                sb.append("【当前界面控件（*=可点击；可直接 tap_text(\"文字\") 点它，也可按括号里的坐标 tap）】\n").append(ns);
            }
        }
        sb.append("坐标：0–1000，左上角(0,0)，右下角(1000,1000)，按截图上的网格数字读数。");
        return sb.toString();
    }

    private static String formatNodes(java.util.List<PadAccessibilityService.UiNode> nodes, int max) {
        if (nodes == null || nodes.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (PadAccessibilityService.UiNode n : nodes) {
            if (i >= max || n == null || n.text == null) break;
            String label = n.text.length() > 16 ? n.text.substring(0, 16) + "…" : n.text;
            i++;
            sb.append(i).append(". \"").append(label).append("\" @(").append(n.nx).append(",").append(n.ny).append(")")
                    .append(n.clickable ? "*" : "").append("\n");
        }
        return sb.toString();
    }

    /** 和上一张发出去的截图比，看画面有没有变化（顶部状态栏、底部手势区不计）。 */
    private boolean isScreenChanged(PadAccessibilityService.Shot shot) {
        if (lastThumb == null || shot == null || shot.thumb == null
                || shot.thumbW != lastThumbW || shot.thumbH != lastThumbH) {
            return true;
        }
        return countChangedCells(shot.thumb, lastThumb, shot.thumbW, shot.thumbH) >= SCREEN_CHANGE_CELLS;
    }

    /** 对比两张亮度缩略图，数一数画面主体区域里变化明显的格子数。 */
    private static int countChangedCells(int[] a, int[] b, int w, int h) {
        if (a == null || b == null || a.length != b.length || w <= 0 || h <= 0) return Integer.MAX_VALUE;
        int rowStart = (int) (h * 0.06f);
        int rowEnd = (int) (h * 0.95f);
        if (rowEnd <= rowStart) { rowStart = 0; rowEnd = h; }
        int changedCells = 0;
        for (int r = rowStart; r < rowEnd; r++) {
            int off = r * w;
            for (int c = 0; c < w; c++) {
                if (Math.abs(a[off + c] - b[off + c]) > 22) changedCells++;
            }
        }
        return changedCells;
    }

    private JSONObject buildObservationMessage(String obsText, PadAccessibilityService.Shot shot, boolean sendImage) throws JSONException {
        JSONObject m = new JSONObject();
        m.put("role", "user");
        if (sendImage && shot != null && shot.jpegBase64 != null && !shot.jpegBase64.isEmpty()) {
            JSONArray parts = new JSONArray();
            JSONObject t = new JSONObject();
            t.put("type", "text");
            t.put("text", obsText);
            parts.put(t);
            JSONObject img = new JSONObject();
            img.put("type", "image_url");
            JSONObject iu = new JSONObject();
            iu.put("url", "data:image/jpeg;base64," + shot.jpegBase64);
            img.put("image_url", iu);
            parts.put(img);
            m.put("content", parts);
        } else {
            m.put("content", obsText);
        }
        return m;
    }

    // ======================= 工具定义 =======================

    private JSONArray buildTools() throws JSONException {
        JSONArray tools = new JSONArray();

        JSONObject tapProps = new JSONObject();
        tapProps.put("x", intProp("横坐标 0–1000（左边是 0，右边是 1000）"));
        tapProps.put("y", intProp("纵坐标 0–1000（上边是 0，下边是 1000）"));
        tapProps.put("wait_change_ms", intProp("可选：点完后在本地等画面变化的最长毫秒数（0–15000）。棋类走完一步等对方走棋填 10000；不需要等就省略"));
        tools.put(fn("tap", "点击屏幕上的一个点。坐标用 0–1000，按截图上的网格读数。可选 wait_change_ms 让点完后本地等画面变化（不计回合、更快）。", tapProps, new String[]{"x", "y"}));

        JSONObject swipeProps = new JSONObject();
        swipeProps.put("x1", intProp("起点横坐标 0–1000"));
        swipeProps.put("y1", intProp("起点纵坐标 0–1000"));
        swipeProps.put("x2", intProp("终点横坐标 0–1000"));
        swipeProps.put("y2", intProp("终点纵坐标 0–1000"));
        swipeProps.put("duration_ms", intProp("滑动耗时毫秒，100–2000，默认 300，拖动棋子可以慢一点"));
        swipeProps.put("wait_change_ms", intProp("可选：滑完后在本地等画面变化的最长毫秒数（0–15000）。棋类拖完棋子等对方走棋填 10000；不需要等就省略"));
        tools.put(fn("swipe", "从一点滑动/拖动到另一点（翻页、滑屏、拖动棋子）。可选 wait_change_ms 让动作完成后本地等画面变化。", swipeProps,
                new String[]{"x1", "y1", "x2", "y2"}));

        JSONObject lpProps = new JSONObject();
        lpProps.put("x", intProp("横坐标 0–1000"));
        lpProps.put("y", intProp("纵坐标 0–1000"));
        lpProps.put("duration_ms", intProp("按住时长毫秒，默认 600"));
        tools.put(fn("long_press", "在一点长按。", lpProps, new String[]{"x", "y"}));

        JSONObject waitProps = new JSONObject();
        JSONObject ws = new JSONObject();
        ws.put("type", "number");
        ws.put("description", "等待秒数，0.5–5");
        waitProps.put("seconds", ws);
        tools.put(fn("wait", "死等一会儿（看动画；不检测画面变化）。等对手走棋优先用 wait_change 更省时间。", waitProps, new String[]{"seconds"}));

        JSONObject wcProps = new JSONObject();
        JSONObject wcs = new JSONObject();
        wcs.put("type", "number");
        wcs.put("description", "最多等多少秒，1–15，默认 8；画面一变化就立刻返回");
        wcProps.put("seconds", wcs);
        tools.put(fn("wait_change", "在本地等屏幕画面发生变化（最多 15 秒，画面一变立刻继续，不额外请求模型）。适合棋类等对手走完、等动画结算。", wcProps, new String[]{}));

        JSONObject ttProps = new JSONObject();
        JSONObject tts = new JSONObject();
        tts.put("type", "string");
        tts.put("description", "界面上按钮/文字里的文字，包含即可，例如：再来一局");
        ttProps.put("text", tts);
        tools.put(fn("tap_text", "按文字点击界面上的控件（配合每回合附带的「界面控件」列表用），比估坐标准。", ttProps, new String[]{"text"}));

        tools.put(fn("look", "强制重新拍一张最新截图发给你（省流模式下画面没变时不会重发截图）。", new JSONObject(), new String[]{}));
        tools.put(fn("back", "按系统返回键（关掉误入的页面或弹窗）。", new JSONObject(), new String[]{}));
        tools.put(fn("home", "回到手机桌面。", new JSONObject(), new String[]{}));

        JSONObject sayProps = new JSONObject();
        JSONObject ts = new JSONObject();
        ts.put("type", "string");
        ts.put("description", "要对用户说的话，用你平时说话的口吻");
        sayProps.put("text", ts);
        tools.put(fn("say", "对用户说一句话（会显示气泡并朗读出来，不会操作游戏）。", sayProps, new String[]{"text"}));

        JSONObject finProps = new JSONObject();
        JSONObject rs = new JSONObject();
        rs.put("type", "string");
        rs.put("description", "结束原因，比如：赢了/输了/玩好了");
        finProps.put("reason", rs);
        tools.put(fn("finish", "结束本次陪玩，把手机还给用户。", finProps, new String[]{"reason"}));

        return tools;
    }

    private static JSONObject intProp(String desc) throws JSONException {
        JSONObject p = new JSONObject();
        p.put("type", "integer");
        p.put("description", desc);
        return p;
    }

    private static JSONObject fn(String name, String desc, JSONObject props, String[] required) throws JSONException {
        JSONObject params = new JSONObject();
        params.put("type", "object");
        params.put("properties", props);
        params.put("required", new JSONArray(Arrays.asList(required)));
        JSONObject f = new JSONObject();
        f.put("name", name);
        f.put("description", desc);
        f.put("parameters", params);
        JSONObject t = new JSONObject();
        t.put("type", "function");
        t.put("function", f);
        return t;
    }

    // ======================= 执行工具 =======================

    private String executeTool(AiyuClient.ToolCall tc) {
        JSONObject args;
        try {
            String a = tc.arguments == null ? "" : tc.arguments.trim();
            args = new JSONObject(a.isEmpty() ? "{}" : a);
        } catch (Exception e) {
            return "参数不是合法的 JSON：" + truncate(String.valueOf(tc.arguments), 120);
        }
        String name = tc.name == null ? "" : tc.name;
        String desc;
        String result;

        if ("tap".equals(name)) {
            int nx = clamp(args.optInt("x", 500), 0, 1000);
            int ny = clamp(args.optInt("y", 500), 0, 1000);
            int px = nx * lastW / 1000;
            int py = ny * lastH / 1000;
            boolean ok = svc.performTapSync(px, py, 70);
            desc = "点击 (" + nx + "," + ny + ")";
            result = ok ? ("已点击 (" + nx + "," + ny + ")，像素 (" + px + "," + py + ")") : "点击失败：手势被系统取消了（可能被手指或系统拦截）";
            long tapWaitMs = clampLong(args.optLong("wait_change_ms", 0), 0, MAX_WAIT_CHANGE_MS);
            if (ok && tapWaitMs > 0) {
                boolean ch = waitForScreenChangeLocal(tapWaitMs);
                desc += "，等画面变化 " + fmtSec(lastWaitSeconds) + "s（" + (ch ? "变了" : "没变") + "）";
                result += "；随后本地等画面 " + fmtSec(lastWaitSeconds) + " 秒：" + (ch ? "画面发生了变化" : "画面没有变化");
            }
        } else if ("swipe".equals(name)) {
            int x1 = clamp(args.optInt("x1", 500), 0, 1000);
            int y1 = clamp(args.optInt("y1", 500), 0, 1000);
            int x2 = clamp(args.optInt("x2", 500), 0, 1000);
            int y2 = clamp(args.optInt("y2", 500), 0, 1000);
            int dur = clamp(args.optInt("duration_ms", 300), 80, 2000);
            boolean ok = svc.performSwipeSync(x1 * lastW / 1000, y1 * lastH / 1000, x2 * lastW / 1000, y2 * lastH / 1000, dur);
            desc = "滑动 (" + x1 + "," + y1 + ")→(" + x2 + "," + y2 + ")";
            result = ok ? ("已滑动 (" + x1 + "," + y1 + ") → (" + x2 + "," + y2 + ")，耗时 " + dur + "ms")
                    : "滑动失败：手势被系统取消了";
            long swipeWaitMs = clampLong(args.optLong("wait_change_ms", 0), 0, MAX_WAIT_CHANGE_MS);
            if (ok && swipeWaitMs > 0) {
                boolean ch = waitForScreenChangeLocal(swipeWaitMs);
                desc += "，等画面变化 " + fmtSec(lastWaitSeconds) + "s（" + (ch ? "变了" : "没变") + "）";
                result += "；随后本地等画面 " + fmtSec(lastWaitSeconds) + " 秒：" + (ch ? "画面发生了变化" : "画面没有变化");
            }
        } else if ("long_press".equals(name)) {
            int nx = clamp(args.optInt("x", 500), 0, 1000);
            int ny = clamp(args.optInt("y", 500), 0, 1000);
            int dur = clamp(args.optInt("duration_ms", 600), 250, 2500);
            boolean ok = svc.performTapSync(nx * lastW / 1000, ny * lastH / 1000, dur);
            desc = "长按 (" + nx + "," + ny + ") " + dur + "ms";
            result = ok ? ("已长按 (" + nx + "," + ny + ") " + dur + "ms") : "长按失败：手势被系统取消了";
        } else if ("wait".equals(name)) {
            double sec = args.optDouble("seconds", 1.0);
            if (Double.isNaN(sec)) sec = 1.0;
            sec = Math.max(0.5, Math.min(5.0, sec));
            desc = "等待 " + fmtSec(sec) + " 秒";
            sleepQuiet((long) (sec * 1000));
            result = "已等待 " + fmtSec(sec) + " 秒";
        } else if ("wait_change".equals(name)) {
            double sec = args.optDouble("seconds", 8.0);
            if (Double.isNaN(sec)) sec = 8.0;
            sec = Math.max(1.0, Math.min(MAX_WAIT_CHANGE_MS / 1000.0, sec));
            boolean ch = waitForScreenChangeLocal((long) (sec * 1000));
            desc = "等画面变化最多 " + fmtSec(sec) + "s（" + (ch ? "变了" : "没变") + "）";
            if (ch) {
                result = "画面在 " + fmtSec(lastWaitSeconds) + " 秒后发生了变化，下一回合会给你看最新截图。";
            } else {
                result = "等了 " + fmtSec(lastWaitSeconds) + " 秒画面没有变化（可能对方还在想或动画没结束）。不要原地重复点击；可再 wait_change，或先看最新画面/说句话。";
            }
        } else if ("tap_text".equals(name)) {
            String kw = args.optString("text", "").trim();
            if (kw.isEmpty()) {
                desc = "tap_text 没给文字";
                result = "请传入 text：要点击的控件文字";
            } else {
                java.util.List<PadAccessibilityService.UiNode> nodes = svc.dumpUiNodes(80);
                PadAccessibilityService.UiNode hit = null;
                int matchCount = 0;
                String lowKw = kw.toLowerCase();
                for (PadAccessibilityService.UiNode nd : nodes) {
                    if (nd != null && nd.text != null && nd.text.toLowerCase().contains(lowKw)) {
                        matchCount++;
                        if (hit == null || (nd.clickable && !hit.clickable)) hit = nd;
                    }
                }
                if (hit == null) {
                    desc = "按文字找「" + truncate(kw, 12) + "」没找到";
                    result = "当前界面上没找到包含「" + kw + "」的控件。请改用 tap(x,y) 按坐标点，或先 look() 看看画面。";
                } else {
                    int px = hit.nx * lastW / 1000;
                    int py = hit.ny * lastH / 1000;
                    boolean ok = svc.performTapSync(px, py, 70);
                    desc = "点击控件「" + truncate(hit.text, 14) + "」(" + hit.nx + "," + hit.ny + ")";
                    result = (ok ? ("已点击「" + hit.text + "」，位置 (" + hit.nx + "," + hit.ny + ")")
                            : ("点击「" + hit.text + "」失败：手势被系统取消了"))
                            + (matchCount > 1 ? "（共有 " + matchCount + " 个匹配，点了其中" + (hit.clickable ? "可点击的 " : "第 1 个") + "）" : "");
                }
            }
        } else if ("look".equals(name)) {
            forceImageNext = true;
            desc = "强制刷新看一次屏幕";
            result = "好的，下一回合会重新拍一张最新截图发给你";
        } else if ("back".equals(name)) {
            svc.doBack();
            desc = "按了返回键";
            result = "已按系统返回键";
        } else if ("home".equals(name)) {
            svc.doHome();
            desc = "回到了桌面";
            result = "已回到桌面";
        } else if ("say".equals(name)) {
            String text = args.optString("text", "").trim();
            if (text.isEmpty()) {
                desc = "想说话但没说内容";
                result = "没有内容可读，请传入 text";
            } else {
                desc = "对用户说：“" + truncate(text, 30) + "”";
                onSheSaid(text);
                result = "已对用户说：" + text;
            }
        } else if ("finish".equals(name)) {
            String r = args.optString("reason", "").trim();
            finishReason = r.isEmpty() ? "她说玩好啦" : r;
            desc = "结束陪玩：" + finishReason;
            result = "已结束陪玩";
        } else {
            desc = "未知动作 " + name;
            result = "未知工具 " + name + "，可用工具：tap / tap_text / swipe / long_press / wait_change / wait / look / back / home / say / finish";
        }

        if (lastExecutedDesc.isEmpty()) lastExecutedDesc = desc;
        else lastExecutedDesc = truncate(lastExecutedDesc + "；" + desc, 180);
        listener.onAction("刚刚：" + desc);
        logEvent(desc);
        return result;
    }

    // ======================= 工具方法 =======================

    /**
     * 在本地轮询屏幕缩略图，等画面发生变化；画面一变立刻返回，不额外请求模型。
     * 只截缩略图（不画网格、不压 JPEG、不动悬浮窗），棋类等对手走棋时用。
     */
    private boolean waitForScreenChangeLocal(long timeoutMs) {
        long total = clampLong(timeoutMs, 400, MAX_WAIT_CHANGE_MS);
        long start = SystemClock.elapsedRealtime();
        lastWaitChanged = false;
        lastWaitSeconds = 0;
        listener.onStatus("等画面变化（最多 " + fmtSec(total / 1000.0) + " 秒）…");
        sleepQuiet(200); // 先让刚才的点击/落子动画起步，避免把按下瞬间当成变化
        int[] base = null;
        try {
            base = svc.captureThumbFast(280);
            long deadline = start + total;
            int fails = 0;
            while (!stopRequested && SystemClock.elapsedRealtime() < deadline) {
                sleepQuiet(180);
                int[] cur = svc.captureThumbFast(480);
                if (cur == null || cur.length == 0) {
                    fails++;
                    if (fails >= 4) break;
                    continue;
                }
                fails = 0;
                if (base == null || base.length == 0) { base = cur; continue; }
                if (cur.length != base.length) { lastWaitChanged = true; break; }
                int h = Math.max(8, cur.length / 96);
                if (countChangedCells(cur, base, 96, h) >= SCREEN_CHANGE_CELLS) {
                    lastWaitChanged = true;
                    break;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "waitForScreenChangeLocal error", t);
        }
        lastWaitSeconds = Math.min(total, SystemClock.elapsedRealtime() - start) / 1000.0;
        return lastWaitChanged;
    }

    private static String fmtSec(double sec) {
        return String.format(Locale.US, "%.1f", sec);
    }

    private void onSheSaid(String text) {
        listener.onSpeech(text);
        logEvent("她说：" + truncate(text, 120));
    }

    private String drainPendingUserMessages() {
        StringBuilder sb = new StringBuilder();
        String s;
        while ((s = pendingUserMsgs.poll()) != null) {
            s = s.trim();
            if (s.isEmpty()) continue;
            if (sb.length() > 0) sb.append("；");
            sb.append(s);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private JSONArray snapshotHistory() {
        JSONArray arr = new JSONArray();
        synchronized (history) {
            for (JSONObject o : history) arr.put(o);
        }
        return arr;
    }

    /** 控制请求体积：只保留最近几张截图 & 最近若干条消息，并保证 tool 消息不变成孤儿。 */
    private void pruneHistory() {
        synchronized (history) {
            int imgKept = 0;
            for (int i = history.size() - 1; i >= 0; i--) {
                JSONObject m = history.get(i);
                Object c = m.opt("content");
                if (!(c instanceof JSONArray)) continue;
                JSONArray arr = (JSONArray) c;
                boolean hasImg = false;
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject p = arr.optJSONObject(j);
                    if (p != null && "image_url".equals(p.optString("type"))) { hasImg = true; break; }
                }
                if (!hasImg) continue;
                if (imgKept < MAX_KEEP_IMAGES) {
                    imgKept++;
                } else {
                    try {
                        JSONArray np = new JSONArray();
                        for (int j = 0; j < arr.length(); j++) {
                            JSONObject p = arr.optJSONObject(j);
                            if (p != null && "text".equals(p.optString("type"))) np.put(p);
                        }
                        JSONObject ph = new JSONObject();
                        ph.put("type", "text");
                        ph.put("text", "[较早回合的画面已省略]");
                        np.put(ph);
                        m.put("content", np);
                    } catch (Throwable ignore) { }
                }
            }
            while (history.size() > MAX_HISTORY_MSGS && history.size() > 2) {
                // 永远保留 index 0 的 system 消息，从 index 1 开始丢最早的
                history.remove(1);
                while (history.size() > 1 && "tool".equals(history.get(1).optString("role"))) {
                    history.remove(1);
                }
            }
        }
    }

    private void saveSummary(String reason) {
        try {
            String log;
            synchronized (sessionLog) { log = sessionLog.toString().trim(); }
            if (log.length() > 700) log = "…" + log.substring(log.length() - 700);
            if (log.isEmpty()) return;
            String s = "结束原因：" + reason + "\n最近片段：\n" + log;
            prefs.setLastSummary(s.length() > 820 ? s.substring(s.length() - 820) : s);
        } catch (Throwable ignore) { }
    }

    private void logEvent(String line) {
        synchronized (sessionLog) {
            sessionLog.append("· ").append(line).append("\n");
            if (sessionLog.length() > 4000) sessionLog.delete(0, sessionLog.length() - 3000);
        }
    }

    private void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignore) { }
    }

    private static String humanizeIo(Exception e) {
        if (e == null) return "连接爱语服务失败";
        String msg = e.getMessage() == null ? "" : e.getMessage();
        String low = msg.toLowerCase();
        if (e instanceof SocketTimeoutException || low.contains("timeout") || low.contains("timed out")) {
            return "等待爱语回复超时（她可能还在想，或网络/模型较慢）";
        }
        if (e instanceof ConnectException || low.contains("refused") || low.contains("failed to connect") || low.contains("econnrefused")) {
            return "连不上爱语服务 —— 请在爱语里打开「外部访问服务」，并核对设置里的地址端口和伪 API key";
        }
        return "连接爱语服务失败：" + (msg.isEmpty() ? e.getClass().getSimpleName() : msg);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static long clampLong(long v, long lo, long hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}