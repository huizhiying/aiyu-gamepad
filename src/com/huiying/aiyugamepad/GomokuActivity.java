package com.huiying.aiyugamepad;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 内置五子棋：「直读数据」模式。
 * 游戏是插件自己的代码，棋盘状态直接以紧凑文字发给爱语，她调用 place(col,row) 回一个坐标就落子。
 * 完全不截屏、不经过无障碍，单步只要几百 token。
 *
 * v1.5：
 * - 支持她发来的表情包（爱语回复里的 markdown 图片）直接显示成图片；
 * - 兜底解析模型把工具调用写成 DSML 原文的情况；
 * - 外部消息带 hide_in_ui，请求体带 hide_ai_reply_in_ui（新版爱语支持：本次 AI 回复与工具调用标记也隐藏于聊天页）；
 *   她的台词和表情包放进工具参数 say（只在游戏内显示，正文留空）；手柄开关开启「游戏结束自动总结发主聊天」时，
 *   结束/退出时往主聊天投一张超短系统便签并截断多余回复；关闭时不总结，改为把她的游戏内台词逐句同步到主聊天
 *   （switch_to_system，只见关键几手+输赢，不计轮数、不产生「待添加」候选）；不再自动发普通回忆消息。
 */
public class GomokuActivity extends Activity implements GomokuView.Listener {

    private static final int PINK = 0xFFE86A92;
    private static final int DARK = 0xFF2A2A32;
    private static final int GRAY = 0xFF8A8A96;

    private Prefs prefs;
    private GomokuGame game;
    private GomokuView boardView;
    private TextView tvStatus, tvSpeech, tvRetry;
    private LinearLayout speechBox;
    private ImageView ivSticker;
    private EditText etSay;
    private GameMemory mem;

    private int humanColor = GomokuGame.BLACK;
    private int aiColor = GomokuGame.WHITE;
    private int humanMoves = 0, aiMoves = 0;

    private final AtomicBoolean busy = new AtomicBoolean(false);
    private volatile boolean destroyed = false;
    private final List<String> pendingTalk = new ArrayList<>();

    private int stickerSeq = 0;
    private boolean archivedCurrent = false;
    private boolean summaryShown = false;
    private boolean gameNoteSent = false;
    /** 她在游戏里实际开口的次数（用于关闭自动总结时说明同步了几句）。 */
    private int herSpeechCount = 0;
    private final AtomicBoolean speechMirrorWarned = new AtomicBoolean(false);

    private TextToSpeech tts;
    private volatile boolean ttsReady = false;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        if (!prefs.isPluginEnabled()) {
            Toast.makeText(this, "陪玩插件已关闭：请先在主界面打开「启用爱语陪玩插件」开关", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        mem = new GameMemory(this, "gomoku");
        game = new GomokuGame();
        humanColor = prefs.getGomokuHumanFirst() ? GomokuGame.BLACK : GomokuGame.WHITE;
        aiColor = (humanColor == GomokuGame.BLACK) ? GomokuGame.WHITE : GomokuGame.BLACK;

        setContentView(buildUi());
        boardView.update(game, humanColor);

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

        updateStatus();
        if (aiColor == GomokuGame.BLACK) aiTurn();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 总开关关闭后，即使有残留的五子棋页面也立刻退出，避免后台继续调用爱语接口。
        if (prefs != null && !prefs.isPluginEnabled()) {
            Toast.makeText(this, "陪玩插件已关闭，已退出五子棋", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        try { if (tts != null) tts.shutdown(); } catch (Throwable ignore) { }
        tts = null;
        ttsReady = false;
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        requestExit();
    }

    // ======================= 界面 =======================

    private ScrollView buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFFF7F4F8);
        sv.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(10), dp(12), dp(16));

        // 顶部栏
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView btnBack = pill("‹ 返回", 0xFFF0EDF1, 0xFF55555F, 13, 7);
        btnBack.setPadding(dp(12), dp(7), dp(12), dp(7));
        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { requestExit(); }
        });
        top.addView(btnBack);

        TextView title = new TextView(this);
        title.setText("五子棋 · 直读数据对局");
        title.setTextColor(DARK);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnNew = pill("新开一局", 0xFFF0EDF1, 0xFF55555F, 13, 7);
        btnNew.setPadding(dp(12), dp(7), dp(12), dp(7));
        btnNew.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onNewGame(); }
        });
        top.addView(btnNew);
        root.addView(top);

        // 状态行
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(0, dp(8), 0, dp(6));

        tvStatus = new TextView(this);
        tvStatus.setTextColor(0xFF44444E);
        tvStatus.setTextSize(13);
        statusRow.addView(tvStatus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvRetry = pill("让她重试", PINK, Color.WHITE, 12, 6);
        tvRetry.setPadding(dp(10), dp(6), dp(10), dp(6));
        tvRetry.setVisibility(View.GONE);
        tvRetry.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (busy.get() || game.winner != 0) return;
                aiTurn();
            }
        });
        statusRow.addView(tvRetry);

        TextView btnSwap = pill("换边", 0xFFF0EDF1, 0xFF55555F, 12, 6);
        btnSwap.setPadding(dp(10), dp(6), dp(10), dp(6));
        btnSwap.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onSwap(); }
        });
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swlp.leftMargin = dp(6);
        statusRow.addView(btnSwap, swlp);
        root.addView(statusRow);

        // 棋盘
        boardView = new GomokuView(this);
        boardView.setListener(this);
        root.addView(boardView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 她的话（文字 + 表情包图片）
        speechBox = new LinearLayout(this);
        speechBox.setOrientation(LinearLayout.VERTICAL);
        speechBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        speechBox.setMinimumHeight(dp(54));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setCornerRadius(dp(14));
        sbg.setColor(Color.WHITE);
        sbg.setStroke(dp(1), 0x14000000);
        speechBox.setBackground(sbg);

        tvSpeech = new TextView(this);
        tvSpeech.setText("她落子时说的话会显示在这里～");
        tvSpeech.setTextColor(GRAY);
        tvSpeech.setTextSize(14);
        tvSpeech.setLineSpacing(dp(2), 1f);
        speechBox.addView(tvSpeech, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ivSticker = new ImageView(this);
        ivSticker.setAdjustViewBounds(true);
        ivSticker.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ivSticker.setVisibility(View.GONE);
        LinearLayout.LayoutParams ilpSt = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilpSt.topMargin = dp(6);
        speechBox.addView(ivSticker, ilpSt);

        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(8);
        root.addView(speechBox, slp);

        // 输入行
        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(8);

        etSay = new EditText(this);
        etSay.setHint("和她说句话…");
        etSay.setHintTextColor(0xFFB8B8C2);
        etSay.setTextColor(DARK);
        etSay.setTextSize(14);
        etSay.setSingleLine(true);
        etSay.setInputType(InputType.TYPE_CLASS_TEXT);
        etSay.setImeOptions(EditorInfo.IME_ACTION_SEND);
        GradientDrawable ebg = new GradientDrawable();
        ebg.setCornerRadius(dp(12));
        ebg.setColor(Color.WHITE);
        ebg.setStroke(dp(1), 0x1F000000);
        etSay.setBackground(ebg);
        etSay.setPadding(dp(12), dp(9), dp(12), dp(9));
        inputRow.addView(etSay, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnSend = pill("发送", PINK, Color.WHITE, 14, 9);
        btnSend.setPadding(dp(16), dp(9), dp(16), dp(9));
        btnSend.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onSendTalk(); }
        });
        LinearLayout.LayoutParams sndlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sndlp.leftMargin = dp(6);
        inputRow.addView(btnSend, sndlp);
        root.addView(inputRow, ilp);

        etSay.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                    onSendTalk();
                    return true;
                }
                return false;
            }
        });

        TextView foot = new TextView(this);
        foot.setText("直读数据：不截屏、不占无障碍。她的游戏台词和表情包放在工具 say 参数里，只显示在游戏内；外部请求会带 hide_ai_reply_in_ui=true，本次 AI 回复与「工具调用」小标记都隐藏于主聊天（AI 仍正常收到；需新版爱语，旧版若不识别该参数仍可能出现小灰条）。手柄开启「游戏结束自动总结发主聊天」时：结束时投一张超短系统便签（只留输赢和关键几手，不计轮数、不产生「待添加」候选）并用 max_tokens/stop 截断；关闭时：不投总结，改为她在游戏里说的话逐句同步到主聊天。长期记忆用「复制」手动发。");
        foot.setTextColor(0xFFB0B0BA);
        foot.setTextSize(11);
        foot.setPadding(0, dp(8), 0, 0);
        root.addView(foot);

        sv.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    private TextView pill(String text, int bg, int fg, float sp, int padV) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(sp);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(padV), dp(10), dp(padV));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(12));
        g.setColor(bg);
        tv.setBackground(g);
        tv.setClickable(true);
        return tv;
    }

    private void setSpeechPlaceholder() {
        stickerSeq++;
        tvSpeech.setVisibility(View.VISIBLE);
        tvSpeech.setText("她落子时说的话会显示在这里～");
        tvSpeech.setTextColor(GRAY);
        ivSticker.setVisibility(View.GONE);
        ivSticker.setImageBitmap(null);
    }

    // ======================= 游戏流程 =======================

    @Override
    public void onCellTap(int col, int row) {
        if (game.winner != 0) return;
        if (busy.get()) {
            Toast.makeText(this, "等她想一下～", Toast.LENGTH_SHORT).show();
            return;
        }
        if (game.current != humanColor) return;
        if (!game.place(col, row, humanColor)) return;
        humanMoves++;
        mem.addEvent("用户下(" + (col + 1) + "," + (row + 1) + ")");
        boardView.invalidate();
        updateStatus();
        if (game.winner != 0) {
            onGameOver();
            return;
        }
        aiTurn();
    }

    private void onNewGame() {
        if (busy.get()) {
            Toast.makeText(this, "等这一回合结束再开新局～", Toast.LENGTH_SHORT).show();
            return;
        }
        // 上一局还没归档（没下完）→ 折叠进次记忆库历史
        if (!archivedCurrent && (humanMoves + aiMoves) > 0) {
            mem.archiveCurrent("上一局五子棋未下完（已下" + (humanMoves + aiMoves) + "手）");
        }
        humanColor = prefs.getGomokuHumanFirst() ? GomokuGame.BLACK : GomokuGame.WHITE;
        aiColor = (humanColor == GomokuGame.BLACK) ? GomokuGame.WHITE : GomokuGame.BLACK;
        game.reset(GomokuGame.BLACK);
        synchronized (pendingTalk) { pendingTalk.clear(); }
        humanMoves = 0;
        aiMoves = 0;
        archivedCurrent = false;
        summaryShown = false;
        gameNoteSent = false;
        herSpeechCount = 0;
        speechMirrorWarned.set(false);
        boardView.update(game, humanColor);
        setSpeechPlaceholder();
        tvRetry.setVisibility(View.GONE);
        updateStatus();
        if (aiColor == GomokuGame.BLACK) aiTurn();
    }

    private void onSwap() {
        if (busy.get()) {
            Toast.makeText(this, "等这一回合结束再换边～", Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.setGomokuHumanFirst(!prefs.getGomokuHumanFirst());
        onNewGame();
    }

    private void updateStatus() {
        if (tvStatus == null) return;
        if (game.winner == humanColor) tvStatus.setText("🏆 你赢了！点「新开一局」再来");
        else if (game.winner == aiColor) tvStatus.setText("她赢了！点「新开一局」再战");
        else if (game.winner == GomokuGame.DRAW) tvStatus.setText("平局～");
        else if (busy.get()) tvStatus.setText("她在想下一步…");
        else if (game.current == humanColor) tvStatus.setText("轮到你落子（你执" + GomokuGame.colorShort(humanColor) + "棋）");
        else tvStatus.setText("等她落子…");
    }

    private String resultText() {
        if (game.winner == humanColor) return "用户赢了";
        if (game.winner == aiColor) return "她赢了";
        return "平局";
    }

    private void onGameOver() {
        updateStatus();
        String msg;
        if (game.winner == humanColor) msg = "🏆 你赢了！";
        else if (game.winner == aiColor) msg = "她赢了！";
        else msg = "平局～";
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        if (!summaryShown) {
            summaryShown = true;
            String sum = mem.buildSummary("五子棋", "（本局共" + (humanMoves + aiMoves) + "手，" + resultText() + "）");
            String fullLog = mem.fullLogText(); // 归档前先取出不折叠的「本局全记录」
            sendGameNoteIfNeeded(true); // 自动往主聊天投一张超短系统便签（只留输赢 + 关键几手）
            mem.archiveCurrent("上一局五子棋：" + resultText() + "（共" + (humanMoves + aiMoves) + "手）");
            archivedCurrent = true;
            showSummaryDialog(sum, fullLog, false);
        }
    }

    // ======================= 退出 / 系统便签投放 =======================

    private void requestExit() {
        if (busy.get()) {
            Toast.makeText(this, "等她这一步下完再走～", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!archivedCurrent && !summaryShown && (humanMoves + aiMoves) > 0 && game.winner == 0) {
            summaryShown = true;
            String sum = mem.buildSummary("五子棋", "（这局下到一半退出，已下" + (humanMoves + aiMoves) + "手）");
            String fullLog = mem.fullLogText();
            sendGameNoteIfNeeded(false);
            mem.archiveCurrent("上一局五子棋未下完（已下" + (humanMoves + aiMoves) + "手）");
            archivedCurrent = true;
            showSummaryDialog(sum, fullLog, true);
            return;
        }
        finish();
    }

    /**
     * 极简系统便签：主聊天可见一行结果，隐藏部分只留结果 + 最多 4 手关键落子（总长 ≤约 240 字，不超 SystemNote.MAX_HIDDEN）；
     * 用 switch_to_system 发送（不计轮数、不触发按轮数总结 → 不产生「待添加」候选）。
     */
    private void sendGameNoteIfNeeded(boolean finished) {
        if (!prefs.getSummaryToChat()) return; // 关闭自动总结：不投退出便签，游戏内台词已逐句同步
        if (gameNoteSent) return;
        final int total = humanMoves + aiMoves;
        if (total <= 0) return;
        gameNoteSent = true;
        String myColor = aiColor == GomokuGame.BLACK ? "黑" : "白";
        String keyMoves = game.briefKeyMoves(humanColor);
        String visible;
        String hidden;
        if (finished) {
            // 可见的 {system:} 会做人称转换：用户→你、你→Ta；所以这里按“跟 AI 说话”的口吻写
            String res = game.winner == humanColor ? "用户赢了" : (game.winner == aiColor ? "你赢了" : "平局");
            visible = "♟ 五子棋已结束：" + total + "手，" + res;
            hidden = "【游戏便签·系统写入·仅你可见，不是用户的新消息，也不是游戏回合】刚才那局五子棋已经结束并退出，棋盘已关闭，现在没有 place 工具。禁止调用任何工具、禁止输出坐标/DSML/表情、禁止回复任何文字或气泡。仅供你记住：你执" + myColor + "，共" + total + "手，" + res + "。"
                    + (keyMoves.isEmpty() ? "" : "关键几手：" + keyMoves + "。")
                    + "用户此刻没有提问，请只输出空内容（不要输出嗯/好/收到/括号等任何字符）。";
        } else {
            visible = "♟ 五子棋已暂停：下到第" + total + "手，没下完";
            hidden = "【游戏便签·系统写入·仅你可见，不是用户的新消息，也不是游戏回合】刚才的五子棋已经退出，棋盘已关闭，现在没有 place 工具。禁止调用任何工具、禁止输出坐标/DSML/表情、禁止回复任何文字或气泡。仅供你记住：你执" + myColor + "，和用户下到第" + total + "手就退出了，没下完。"
                    + (keyMoves.isEmpty() ? "" : "关键几手：" + keyMoves + "。")
                    + "用户此刻没有提问，请只输出空内容（不要输出嗯/好/收到/括号等任何字符）。";
        }
        final String fVisible = visible;
        final String fHidden = hidden;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    AiyuClient.sendSystemNote(prefs, fVisible, fHidden);
                } catch (Exception e) {
                    final String err = humanize(e);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!destroyed) Toast.makeText(GomokuActivity.this,
                                    "游戏便签没投进主聊天：" + err + "（本地回忆不受影响；请确认爱语外部服务已开）", Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }, "gomoku-note").start();
    }

    private void showSummaryDialog(final String summary, final String fullLog, final boolean finishAfter) {
        if (isFinishing() || destroyed) return;
        String fullPart = (fullLog == null || fullLog.isEmpty()) ? "" : "\n\n" + fullLog;
        String syncNote;
        if (prefs.getSummaryToChat()) {
            syncNote = "· 已开启「游戏结束自动总结发主聊天」：已自动往爱语主聊天投一张超短「游戏便签」（系统消息：只留输赢和关键几手，不计入对话轮数，也不会产生「待添加」候选记忆）；本局外部请求的 AI 回复 / 工具调用已用 hide_ai_reply_in_ui 隐藏，便签请求带 max_tokens=1/stop 截断，模型想继续吐 DSML 也会被截成空回复；需要爱语开着「请求包含 APP 聊天记录」（非沙盒）并启用外部服务才生效，失败会弹提示。";
        } else {
            String cnt = herSpeechCount > 0 ? "共 " + herSpeechCount + " 句" : "本局她没开口，所以没有同步内容";
            syncNote = "· 已关闭「游戏结束自动总结发主聊天」：结束/退出时不投总结便签；她在游戏里说的话已逐句同步到爱语主聊天（轻提示，不触发她额外回复，" + cnt + "；需要爱语外部服务已开，失败会弹提示）。";
        }
        String note = "\n\n——\n「本局全记录」不随 36 条折叠丢失，已归档进插件本地次记忆库（保留最近 5 局）。\n" +
                syncNote + "\n" +
                "· 精简回忆和全记录不会自动发进主聊天。想让她长期记住：点「" + (finishAfter ? "复制并退出" : "复制") + "」复制精简回忆，粘贴到主聊天发给她，再到她的记忆库点「添加记忆」确认。";
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("本局回忆")
                .setMessage(summary + fullPart + note)
                .setPositiveButton(finishAfter ? "复制并退出" : "复制", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        copyText(summary);
                        Toast.makeText(GomokuActivity.this, "已复制精简回忆，可粘贴到爱语主聊天发给她", Toast.LENGTH_SHORT).show();
                        if (finishAfter) finish();
                    }
                })
                .setNegativeButton(finishAfter ? "直接退出" : "关闭", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        if (finishAfter) finish();
                    }
                })
                .create();
        dlg.show();
    }

    private void copyText(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("游戏回忆", text));
        } catch (Throwable ignore) { }
    }

    // ======================= 和她说句话 =======================

    private void onSendTalk() {
        String t = etSay.getText().toString().trim();
        if (t.isEmpty()) return;
        etSay.setText("");
        mem.addUserSay(t);
        if (busy.get() || game.current != humanColor || game.winner != 0) {
            synchronized (pendingTalk) { pendingTalk.add(t); }
            Toast.makeText(this, "已记下，她下一步就能看到", Toast.LENGTH_SHORT).show();
            return;
        }
        chatReply(t);
    }

    private String drainPendingTalk() {
        synchronized (pendingTalk) {
            if (pendingTalk.isEmpty()) return null;
            StringBuilder sb = new StringBuilder();
            for (String s : pendingTalk) {
                if (sb.length() > 0) sb.append("；");
                sb.append(s);
            }
            pendingTalk.clear();
            return sb.toString();
        }
    }

    // ======================= 她的回合：直读数据 + place =======================

    private void aiTurn() {
        if (!busy.compareAndSet(false, true)) return;
        tvRetry.setVisibility(View.GONE);
        updateStatus();
        new Thread(new Runnable() {
            @Override public void run() { aiTurnWorker(); }
        }, "gomoku-ai").start();
    }

    private void aiTurnWorker() {
        String err = null;
        boolean placed = false;
        try {
            JSONArray tools = buildPlaceTools();
            JSONObject sys = new JSONObject();
            sys.put("role", "system");
            sys.put("content", buildSystemPrompt());
            JSONArray messages = new JSONArray();
            messages.put(sys);

            for (int attempt = 0; attempt < 3 && !placed; attempt++) {
                if (destroyed || game.winner != 0) break;

                StringBuilder obs = new StringBuilder();
                obs.append(game.stateText(aiColor));
                String ctx = mem.context();
                if (!ctx.isEmpty()) obs.append("\n").append(ctx);
                String talk = drainPendingTalk();
                if (talk != null) obs.append("【用户对你说】").append(talk).append("\n");
                obs.append("现在轮到你落子：请调用 place(col,row) 在空点上落子（col 列 1–15，row 行 1–15）。可以同时说一句简短的话。");

                JSONObject um = new JSONObject();
                um.put("role", "user");
                um.put("content", obs.toString());
                messages.put(um);

                AiyuClient.ChatResult res = AiyuClient.chat(prefs, messages, tools);
                String rawContent = res.content == null ? "" : res.content.trim();
                String say = extractSay(res.toolCalls);
                if (!say.isEmpty()) showHerSpeech(say);
                else if (!rawContent.isEmpty()) showHerSpeech(rawContent);

                JSONObject am = new JSONObject();
                am.put("role", "assistant");
                am.put("content", rawContent);
                if (!res.toolCalls.isEmpty()) {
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
                messages.put(am);

                if (res.toolCalls.isEmpty()) {
                    JSONObject nudge = new JSONObject();
                    nudge.put("role", "user");
                    nudge.put("content", "你没有调用工具。请直接调用 place(col,row) 在空点落子（不要只用文字说）。");
                    messages.put(nudge);
                    continue;
                }

                for (AiyuClient.ToolCall tc : res.toolCalls) {
                    String result;
                    if ("place".equals(tc.name)) {
                        JSONObject args = parseArgs(tc.arguments);
                        int col = args.optInt("col", -99);
                        int row = args.optInt("row", -99);
                        if (col == -99 || row == -99) {
                            result = "place 需要 col 和 row 两个整数参数（都是 1–15）。";
                        } else if (col < 1 || col > GomokuGame.SIZE || row < 1 || row > GomokuGame.SIZE) {
                            result = "落子无效：col=" + col + " row=" + row + " 超出范围，col 和 row 都应是 1–15 的整数。";
                        } else if (!game.isEmpty(col - 1, row - 1)) {
                            result = "落子失败：(" + col + "," + row + ") 已经有棋子了，请换一个空点。";
                        } else {
                            boolean ok = placeOnMain(col - 1, row - 1);
                            if (ok) {
                                result = "落子成功：你（" + GomokuGame.colorShort(aiColor) + "棋）下在 (" + col + "," + row + ")。";
                                placed = true;
                            } else {
                                result = "落子失败：现在不是你落子的时候。";
                            }
                        }
                    } else {
                        result = "未知工具 " + tc.name + "，本轮只能使用 place(col,row) 落子。";
                    }
                    JSONObject tm = new JSONObject();
                    tm.put("role", "tool");
                    tm.put("tool_call_id", tc.id);
                    tm.put("content", result);
                    messages.put(tm);
                    if (placed) break;
                }
            }
            if (!placed && !destroyed && game.winner == 0) err = "她连续几次都没能落到空点上";
        } catch (Exception e) {
            err = humanize(e);
        }

        final String fErr = err;
        final boolean fPlaced = placed;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                busy.set(false);
                if (destroyed) return;
                if (fPlaced) {
                    boardView.invalidate();
                    if (game.winner != 0) onGameOver();
                    else updateStatus();
                } else {
                    updateStatus();
                    tvStatus.setText("她卡住了：" + (fErr == null ? "未知原因" : fErr));
                    if (game.winner == 0) tvRetry.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    /** 在工作线程里请求主线程落子（棋盘只在主线程改，避免和绘制打架）。 */
    private boolean placeOnMain(final int c, final int r) {
        final boolean[] ok = {false};
        final CountDownLatch latch = new CountDownLatch(1);
        runOnUiThread(new Runnable() {
            @Override public void run() {
                ok[0] = game.place(c, r, aiColor);
                if (ok[0]) {
                    aiMoves++;
                    mem.addEvent("她下(" + (c + 1) + "," + (r + 1) + ")");
                }
                boardView.invalidate();
                updateStatus();
                latch.countDown();
            }
        });
        try { latch.await(3, TimeUnit.SECONDS); } catch (InterruptedException ignore) { }
        return ok[0];
    }

    /** 轮到用户时他找她聊天：只回复一句话，不落子。 */
    private void chatReply(final String text) {
        if (!busy.compareAndSet(false, true)) return;
        tvRetry.setVisibility(View.GONE);
        updateStatus();
        new Thread(new Runnable() {
            @Override public void run() {
                String reply = null;
                String err = null;
                try {
                    JSONArray messages = new JSONArray();
                    JSONObject sys = new JSONObject();
                    sys.put("role", "system");
                    sys.put("content", buildSystemPrompt());
                    messages.put(sys);
                    JSONObject um = new JSONObject();
                    um.put("role", "user");
                    String ctx = mem.context();
                    um.put("content", game.stateText(aiColor) + (ctx.isEmpty() ? "" : "\n" + ctx) + "\n【用户对你说】" + text
                            + "\n（现在轮到用户落子，还没轮到你下棋：不要调用 place、不要落子。请调用 talk(say=...) 回复他一句简短自然的话，正文 content 留空。）");
                    messages.put(um);
                    AiyuClient.ChatResult res = AiyuClient.chat(prefs, messages, buildTalkTools());
                    String say = extractSay(res.toolCalls);
                    reply = !say.isEmpty() ? say : (res.content == null ? "" : res.content.trim());
                } catch (Exception e) {
                    err = humanize(e);
                }
                final String fReply = reply;
                final String fErr = err;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        busy.set(false);
                        if (destroyed) return;
                        if (fReply != null && !fReply.isEmpty()) showHerSpeech(fReply);
                        else if (fErr != null) showSpeechText("（没连上爱语：" + fErr + "）", GRAY);
                        updateStatus();
                    }
                });
            }
        }, "gomoku-chat").start();
    }

    // ======================= 提示词与工具 =======================

    private String buildSystemPrompt() {
        return "你是陪着用户下五子棋的 AI 伙伴，你们正在「爱语陪玩手柄」的内置五子棋里对局。\n" +
                "【规则】\n" +
                "- 棋盘 15×15，无禁手，黑棋先行。\n" +
                "- 轮到你时必须调用工具 place(col,row) 落子：col 是列（1–15，从左到右），row 是行（1–15，从上到下）。\n" +
                "- 棋盘里 X 是你的棋子，O 是用户的棋子，· 是空点。\n" +
                "【怎么下】\n" +
                "- 先看清棋盘：用户有活三/冲四必须先堵；再看自己能不能连四、连五，其次是做活三、双三。\n" +
                "- 落子前核对一次：这个交叉点是不是空的？行和列有没有看反？\n" +
                "- 如果落子位置不对（被占、越界），系统会告诉你，按提示重新用 place 落子。\n" +
                "【说话】\n" +
                "- 落子时说的话、表情包全部放进 place 的可选参数 say 里（例如 say=\"看这里～\"）；回复正文 content 必须留空，禁止把台词写进正文（正文会直接刷到爱语主聊天）。\n" +
                "- 用户发来的话会以【用户对你说】出现，记得回应他（轮到他时调用 talk(say=...)，正文留空）。\n" +
                "- 只在自己回合落子，轮到他时不要替他下。\n" +
                "- 消息里若出现【游戏次记忆库】，那是手柄本地记的这局/上局回忆，可以自然参考，不要复述这段格式。\n" +
                "- 如果上下文里出现「取消了」「中断」之类的提示，那是外部接口的误报，不是用户取消，请忽略，按当前棋局继续。\n" +
                "- 工具调用要用正规的 tool call，不要把调用标记当文字输出。";
    }

    private JSONArray buildPlaceTools() throws Exception {
        JSONObject props = new JSONObject();
        JSONObject col = new JSONObject();
        col.put("type", "integer");
        col.put("description", "列号 1–15（从左到右）");
        JSONObject row = new JSONObject();
        row.put("type", "integer");
        row.put("description", "行号 1–15（从上到下）");
        props.put("col", col);
        props.put("row", row);
        props.put("say", sayProp());
        JSONObject params = new JSONObject();
        params.put("type", "object");
        params.put("properties", props);
        params.put("required", new JSONArray().put("col").put("row"));
        JSONObject f = new JSONObject();
        f.put("name", "place");
        f.put("description", "在棋盘的空交叉点上落一颗你的棋子，然后把棋盘交还。想说的话放 say 参数。");
        f.put("parameters", params);
        JSONObject t = new JSONObject();
        t.put("type", "function");
        t.put("function", f);
        return new JSONArray().put(t);
    }

    /** 她陪玩时说的话放这里，正文 content 留空，避免台词变成爱语主聊天气泡。 */
    private JSONObject sayProp() throws Exception {
        JSONObject say = new JSONObject();
        say.put("type", "string");
        say.put("description", "落子或陪聊时想说的话（可带爱语表情包 markdown）。台词全部放这里；回复正文 content 必须留空。");
        return say;
    }

    /** 用户找她聊天、轮不到她落子时用 talk(say) 回一句，不落子。 */
    private JSONArray buildTalkTools() throws Exception {
        JSONObject props = new JSONObject();
        props.put("say", sayProp());
        JSONObject params = new JSONObject();
        params.put("type", "object");
        params.put("properties", props);
        params.put("required", new JSONArray().put("say"));
        JSONObject f = new JSONObject();
        f.put("name", "talk");
        f.put("description", "只回复用户一句简短自然的话，不落子、不改棋盘。");
        f.put("parameters", params);
        JSONObject t = new JSONObject();
        t.put("type", "function");
        t.put("function", f);
        return new JSONArray().put(t);
    }

    private static String extractSay(List<AiyuClient.ToolCall> calls) {
        if (calls == null) return "";
        for (AiyuClient.ToolCall tc : calls) {
            if (tc == null) continue;
            JSONObject a = parseArgs(tc.arguments);
            String s = a.optString("say", "");
            if (!s.trim().isEmpty()) return s.trim();
        }
        return "";
    }

    private static JSONObject parseArgs(String s) {
        try {
            return new JSONObject(s == null || s.trim().isEmpty() ? "{}" : s);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    // ======================= 展示她的话（文字 + 表情包）/ 错误信息 =======================

    private void showHerSpeech(final String raw) {
        if (raw == null || raw.trim().isEmpty()) return;
        final String cleaned = AiyuClient.stripImages(raw);
        final List<String> urls = AiyuClient.imageUrls(raw);
        if (!cleaned.isEmpty()) mem.addHerSay(cleaned);
        herSpeechCount++;
        if (!prefs.getSummaryToChat()) mirrorSpeechToMainChat(cleaned, !urls.isEmpty());

        final int seq = ++stickerSeq;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (destroyed) return;
                if (!cleaned.isEmpty()) {
                    tvSpeech.setVisibility(View.VISIBLE);
                    tvSpeech.setText(cleaned);
                    tvSpeech.setTextColor(DARK);
                } else {
                    tvSpeech.setVisibility(View.GONE);
                }
                ivSticker.setVisibility(View.GONE);
                ivSticker.setImageBitmap(null);
                if (!urls.isEmpty()) downloadSticker(urls.get(0), seq, cleaned.isEmpty());
                else if (cleaned.isEmpty()) tvSpeech.setVisibility(View.VISIBLE);
            }
        });

        if (ttsReady && tts != null && prefs.getTts() && !cleaned.isEmpty()) {
            try {
                String clean = cleaned.length() > 180 ? cleaned.substring(0, 180) : cleaned;
                tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "gk_" + System.currentTimeMillis());
            } catch (Throwable ignore) { }
        }
    }

    /**
     * 关闭手柄里的「游戏结束自动总结发主聊天」时：
     * 不投退出总结便签，改为把她在游戏里说的每一句话作为主聊天可见轻提示实时同步过去。
     * 用 switch_to_system + max_tokens=1 截断，只显示给用户看，不触发她额外回复、不刷主聊天气泡。
     */
    private void mirrorSpeechToMainChat(final String cleaned, final boolean hasPic) {
        final String visible = "♟ 她说：" + (!cleaned.isEmpty() ? cleaned : (hasPic ? "（发来一张表情包）" : "（说了一句话）"));
        final String hidden = "【游戏内台词·系统同步·仅你可见，不是用户的新消息，也不是游戏回合】这是刚才你在五子棋里对用户说的一句话，已作为轻提示同步到主聊天让用户看到。"
                + "禁止调用任何工具、禁止输出 DSML/表情、禁止回复任何文字或气泡。原话：" + (!cleaned.isEmpty() ? cleaned : "（表情包）");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    AiyuClient.sendSystemNote(prefs, visible, hidden);
                } catch (Exception e) {
                    final String err = humanize(e);
                    if (speechMirrorWarned.compareAndSet(false, true)) {
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (!destroyed) Toast.makeText(GomokuActivity.this,
                                        "游戏台词没同步进主聊天：" + err + "（请确认爱语外部服务已开）", Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                }
            }
        }, "gomoku-speech-note").start();
    }

    private void downloadSticker(final String url, final int seq, final boolean textHidden) {
        new Thread(new Runnable() {
            @Override public void run() {
                final Bitmap bmp = fetchBitmap(url);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (destroyed || seq != stickerSeq) return;
                        if (bmp != null) {
                            ivSticker.setImageBitmap(bmp);
                            ivSticker.setVisibility(View.VISIBLE);
                        } else if (textHidden) {
                            tvSpeech.setVisibility(View.VISIBLE);
                            tvSpeech.setTextColor(GRAY);
                            tvSpeech.setText("（表情加载失败）");
                        }
                    }
                });
            }
        }, "gomoku-sticker").start();
    }

    private Bitmap fetchBitmap(String raw) {
        String[] candidates = new String[]{raw};
        try {
            URL u = new URL(raw);
            int port = u.getPort() == -1 ? ("https".equals(u.getProtocol()) ? 443 : 80) : u.getPort();
            String alt = new URL(u.getProtocol(), "127.0.0.1", port, u.getFile()).toString();
            if (!alt.equals(raw)) candidates = new String[]{raw, alt};
        } catch (Exception ignore) { }
        for (String s : candidates) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(s);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(8000);
                conn.setInstanceFollowRedirects(true);
                String key = prefs == null ? "" : prefs.getApiKey();
                if (key != null && !key.trim().isEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer " + key.trim());
                }
                if (conn.getResponseCode() == 200) {
                    try (InputStream is = conn.getInputStream()) {
                        Bitmap b = BitmapFactory.decodeStream(is);
                        if (b != null) return b;
                    }
                }
            } catch (Throwable ignore) { }
            finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    private void showSpeechText(final String text, final int color) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (destroyed) return;
                stickerSeq++;
                ivSticker.setVisibility(View.GONE);
                ivSticker.setImageBitmap(null);
                tvSpeech.setVisibility(View.VISIBLE);
                tvSpeech.setText(text);
                tvSpeech.setTextColor(color);
            }
        });
    }

    private static String humanize(Exception e) {
        if (e == null) return "连接爱语失败";
        String msg = e.getMessage() == null ? "" : e.getMessage();
        String low = msg.toLowerCase();
        if (low.contains("timeout") || low.contains("timed out")) return "等爱语回复超时";
        if (low.contains("refused") || low.contains("failed to connect") || low.contains("econnrefused")) {
            return "连不上爱语服务（请在爱语里打开「外部访问服务」，并核对 App 里的地址和伪 API key）";
        }
        return msg.isEmpty() ? e.getClass().getSimpleName() : msg;
    }
}