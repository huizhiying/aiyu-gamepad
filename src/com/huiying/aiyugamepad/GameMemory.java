package com.huiying.aiyugamepad;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 插件本地的「临时次记忆库」。
 * 游戏过程中的对话、动作只记在这里（存在手机本地），不写进爱语主对话/主记忆库；
 * 每回合把精简摘要拼进提示词，让她有连续性；一局结束/退出时 buildSummary() 生成回忆总结留在本地，
 * 另通过 SystemNote（switch_to_system 系统便签）往主聊天投一条极短便签（只留输赢/关键几手），
 * 不计轮数、不产生「待添加」；想让她长期记住时由用户复制精简回忆粘到主聊天，再去记忆库点「添加记忆」确认。
 *
 * 优化（按她的建议）：
 *  1. 「用户说 / 她说」不再只记干巴巴的文字，会自动带一个简短语气/心情标签
 *     （本地关键词/表情/标点推断，不额外消耗 token；也可由调用方显式传入心情）；
 *  2. 除了给提示词用的 36 条滚动窗口（events）和历史摘要（digest），另存一份不折叠的
 *     「本局全记录」（sessionFull）：超过 36 条只折叠 events，全记录一条不丢；
 *     本局归档时全记录连同标题和时间存进本地历史（保留最近 5 局），弹窗里也能完整翻看。
 */
public class GameMemory {

    private static final int MAX_EVENTS = 36;          // 提示词用的滚动窗口，超了自动折叠进 digest
    private static final int MAX_DIGEST = 300;         // 历史摘要上限（字符）
    private static final int MAX_CONTEXT = 520;        // 注入提示词上限（字符）
    private static final int MAX_FULL_LINES = 500;     // 本局全记录最多保留条数（远大于实际一局）
    private static final int MAX_FULL_LINE_LEN = 160;  // 全记录单条上限
    private static final int MAX_FULL_SHOW = 7000;     // 弹窗展示上限（本地存档不截）
    private static final int MAX_ARCHIVE = 5;          // 本地保留最近几局的全记录

    private final SharedPreferences sp;
    private final String key;
    private String digest = "";
    private final ArrayList<String> events = new ArrayList<>();
    private final ArrayList<String> sessionFull = new ArrayList<>(); // 本局全记录（不折叠）
    private final ArrayList<String> fullArchive = new ArrayList<>(); // 已归档的全记录文本（最新在前）

    public GameMemory(Context ctx, String key) {
        this.sp = ctx.getApplicationContext().getSharedPreferences("game_memory", Context.MODE_PRIVATE);
        this.key = key;
        load();
    }

    private synchronized void load() {
        try {
            String raw = sp.getString(key, "");
            if (raw == null || raw.trim().isEmpty()) return;
            JSONObject o = new JSONObject(raw);
            digest = o.optString("digest", "");
            events.clear();
            JSONArray arr = o.optJSONArray("events");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "");
                    if (s != null && !s.isEmpty()) events.add(s);
                }
            }
            sessionFull.clear();
            JSONArray full = o.optJSONArray("full");
            if (full != null) {
                for (int i = 0; i < full.length(); i++) {
                    String s = full.optString(i, "");
                    if (s != null && !s.isEmpty()) sessionFull.add(s);
                }
            }
            // 旧版本存档迁移：以前没有 full，先用 events 顶上，避免升级后第一局全记录空白
            if (sessionFull.isEmpty()) sessionFull.addAll(events);
            fullArchive.clear();
            JSONArray arch = o.optJSONArray("archive");
            if (arch != null) {
                for (int i = 0; i < arch.length(); i++) {
                    String s = arch.optString(i, "");
                    if (s != null && !s.isEmpty()) fullArchive.add(s);
                }
            }
        } catch (Exception ignore) { }
    }

    private synchronized void save() {
        try {
            JSONObject o = new JSONObject();
            o.put("digest", digest);
            JSONArray arr = new JSONArray();
            for (String s : events) arr.put(s);
            o.put("events", arr);
            JSONArray full = new JSONArray();
            for (String s : sessionFull) full.put(s);
            o.put("full", full);
            JSONArray arch = new JSONArray();
            for (String s : fullArchive) arch.put(s);
            o.put("archive", arch);
            sp.edit().putString(key, o.toString()).apply();
        } catch (Exception ignore) { }
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace('\n', ' ').replace('\r', ' ').trim();
    }

    private static String shortOf(String s, int max) {
        String t = clean(s);
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    private static String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (s == null || s.isEmpty()) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(s);
        }
        return sb.toString();
    }

    private static boolean hasAny(String s, String... keys) {
        for (String k : keys) {
            if (s.contains(k)) return true;
        }
        return false;
    }

    /**
     * 根据文字里的关键词 / 表情 / 标点，推断一个简短的「语气 / 心情」标签。
     * 纯本地规则，不额外耗 token；调用方也可以直接传显式心情覆盖它。
     */
    public static String inferMood(String text) {
        String s = text == null ? "" : text;
        if (s.trim().isEmpty()) return "平和";
        if (hasAny(s, "呜呜", "哭了", "哭", "委屈", "伤心", "难过", "欺负", "不理你", "坏蛋", "😭", "😢", "🥹", "💔")) return "委屈巴巴";
        if (hasAny(s, "生气", "气死", "可恶", "烦死", "讨厌死了", "😠", "😡", "💢")) return "气鼓鼓";
        if (hasAny(s, "喜欢", "爱你", "想你", "贴贴", "抱抱", "亲亲", "最喜欢", "心动", "🥰", "❤", "💕", "😘", "😍")) return "心动黏人";
        if (hasAny(s, "哈哈", "嘻嘻", "嘿嘿", "开心", "高兴", "太好了", "好耶", "笑死", "棒", "😄", "😁", "😂", "🤣", "😊", "🙂")) return "开心";
        if (hasAny(s, "害羞", "脸红", "别夸", "讨厌啦", "😳", "🫣")) return "害羞";
        if (hasAny(s, "才不", "就不", "哼哼", "哼", "略略", "骗你的", "逗你", "捉弄", "笨蛋", "傻瓜", "谁要", "别误会", "😜", "😝", "😏")) return "傲娇俏皮";
        if (hasAny(s, "好不好", "求求", "人家", "拜托", "陪我", "嘛", "呗", "撒娇", "👉👈", "🥺")) return "撒娇";
        if (hasAny(s, "小心", "别累", "早点睡", "注意", "辛苦", "照顾", "担心", "没关系", "慢慢来", "休息", "别熬")) return "温柔关心";
        if (hasAny(s, "咦", "为什么", "怎么", "啥", "真的吗", "不会吧", "？", "?", "🤔")) return "疑惑";
        if (hasAny(s, "哇", "居然", "竟然", "天哪", "😲", "😮", "！？", "!?")) return "惊讶";
        if (hasAny(s, "期待", "好想", "快来", "等不及", "走咯", "出发")) return "期待";
        if (hasAny(s, "唉", "算了", "服了", "无奈", "又来了")) return "无奈";
        if (hasAny(s, "！", "!", "加油", "一定", "绝对", "必须")) return "起劲";
        return "平和";
    }

    private void appendDigest(String line) {
        String t = clean(line);
        if (t.isEmpty()) return;
        digest = digest.isEmpty() ? t : digest + "；" + t;
        if (digest.length() > MAX_DIGEST) {
            digest = "…" + digest.substring(digest.length() - MAX_DIGEST);
        }
    }

    private void compactIfNeeded() {
        while (events.size() > MAX_EVENTS) {
            appendDigest(shortOf(events.remove(0), 24));
        }
    }

    /** 同时写入「本局全记录」（不折叠，最多 500 条）和 36 条滚动窗口（超了折叠进 digest）。 */
    private void append(String fullLine, String shortLine) {
        String fl = shortOf(fullLine, MAX_FULL_LINE_LEN);
        if (!fl.isEmpty()) {
            sessionFull.add(fl);
            while (sessionFull.size() > MAX_FULL_LINES) sessionFull.remove(0);
        }
        String sl = shortOf(shortLine, 72);
        if (!sl.isEmpty()) {
            events.add(sl);
            compactIfNeeded();
        }
        save();
    }

    public synchronized void addEvent(String e) {
        String t = clean(e);
        if (t.isEmpty()) return;
        append(t, t);
    }

    public synchronized void addUserSay(String what) {
        addSay("用户说", what, null);
    }

    public synchronized void addUserSay(String what, String mood) {
        addSay("用户说", what, mood);
    }

    public synchronized void addHerSay(String what) {
        addSay("她说", what, null);
    }

    public synchronized void addHerSay(String what, String mood) {
        addSay("她说", what, mood);
    }

    private void addSay(String who, String what, String moodHint) {
        String t = clean(what);
        if (t.isEmpty()) return;
        String mood = clean(moodHint);
        if (mood.isEmpty()) mood = inferMood(t);
        if (mood.length() > 8) mood = mood.substring(0, 8);
        String fullLine = who + "（" + mood + "）：" + shortOf(t, 120);
        String shortLine = who + "（" + mood + "）：" + shortOf(t, 40);
        append(fullLine, shortLine);
    }

    public synchronized boolean hasContent() {
        return !digest.isEmpty() || !events.isEmpty() || !sessionFull.isEmpty();
    }

    public synchronized int eventCount() {
        return events.size();
    }

    public synchronized int fullLogCount() {
        return sessionFull.size();
    }

    public synchronized int archivedFullCount() {
        return fullArchive.size();
    }

    public synchronized String digestText() { return digest; }

    public synchronized List<String> recentEvents() { return new ArrayList<>(events); }

    /** 最近几条“动作”记录（过滤掉说话和「新的一天」），从旧到新，用于系统便签里的极简摘要。 */
    public synchronized List<String> recentActionLines(int max) {
        ArrayList<String> out = new ArrayList<>();
        if (max <= 0) return out;
        for (int i = events.size() - 1; i >= 0 && out.size() < max; i--) {
            String ev = events.get(i);
            if (ev == null || ev.isEmpty()) continue;
            if (ev.contains("说（") || ev.contains("说：") || ev.startsWith("新的一天")) continue;
            out.add(0, ev);
        }
        return out;
    }

    /** 把动作记录压成极短短语：去掉「第N天」前缀与坐标，最多 14 字。 */
    public static String compactAction(String event) {
        if (event == null) return "";
        String s = event.replaceAll("^第\\d+天\\s*", "");
        s = s.replaceAll("\\s*\\(\\d+\\s*,\\s*\\d+\\)", "");
        s = s.replaceAll("\\s+", " ").trim();
        if (s.length() > 14) s = s.substring(0, 14) + "…";
        return s;
    }

    public synchronized List<String> fullLogLines() { return new ArrayList<>(sessionFull); }

    public synchronized String latestArchivedFullText() {
        return fullArchive.isEmpty() ? "" : fullArchive.get(0);
    }

    /** 本局完整记录（不折叠）；超过弹窗展示上限时只截显示，本地存档仍是完整的。 */
    public synchronized String fullLogText() {
        if (sessionFull.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("【本局全记录】共").append(sessionFull.size()).append("条（完整不折叠，已存本地次记忆库）\n");
        for (int i = 0; i < sessionFull.size(); i++) {
            sb.append(i + 1).append(". ").append(sessionFull.get(i)).append("\n");
        }
        String out = sb.toString().trim();
        if (out.length() > MAX_FULL_SHOW) {
            int cut = out.lastIndexOf('\n', MAX_FULL_SHOW);
            if (cut < MAX_FULL_SHOW / 2) cut = MAX_FULL_SHOW;
            out = out.substring(0, cut) + "\n…（全记录较长，弹窗只展示前部分；本地存档保留全部 " + sessionFull.size() + " 条）";
        }
        return out;
    }

    /** 注入提示词的次记忆库摘要（≤约 520 字）。 */
    public synchronized String context() {
        if (!hasContent()) return "";
        boolean hasDigest = !digest.isEmpty();
        String header = "【游戏次记忆库（插件本地临时记录，不是主记忆）】\n";
        StringBuilder tail = new StringBuilder();
        if (hasDigest) tail.append("之前：").append(digest);
        // 从最新一条往前凑，控制总长度
        List<String> picked = new ArrayList<>();
        int budget = MAX_CONTEXT - header.length() - (hasDigest ? (digest.length() + 10) : 0);
        if (budget < 80) {
            // digest 太长就只截取尾部
            String d = digest.length() > 180 ? "…" + digest.substring(digest.length() - 180) : digest;
            tail.setLength(0);
            tail.append("之前：").append(d);
            budget = MAX_CONTEXT - header.length() - tail.length() - 12;
        }
        int used = 0;
        for (int i = events.size() - 1; i >= 0; i--) {
            String ev = events.get(i);
            if (used + ev.length() + 1 > budget && !picked.isEmpty()) break;
            picked.add(0, ev);
            used += ev.length() + 1;
            if (used >= budget) break;
        }
        if (hasDigest) tail.append("\n");
        if (!picked.isEmpty()) {
            tail.append("最近：").append(join(picked, "；"));
        } else if (!hasDigest) {
            tail.append("最近：（暂无）");
        }
        return header + tail + "\n";
    }

    /** 生成本局精简回忆总结（≤900 字）：留在本地弹窗/复制用，不自动当普通消息发进主聊天。 */
    public synchronized String buildSummary(String gameName, String extra) {
        StringBuilder sb = new StringBuilder();
        sb.append("【游戏回忆·").append(gameName).append("】");
        if (extra != null && !extra.trim().isEmpty()) sb.append(extra.trim());
        if (!digest.isEmpty()) sb.append("\n更早：").append(digest);
        if (!events.isEmpty()) sb.append("\n这次：").append(join(events, "；"));
        String s = sb.toString();
        if (s.length() > 900) s = s.substring(0, 900) + "…";
        return s;
    }

    /** 把当前局的摘要压成一行存进历史（digest），并把不折叠的「本局全记录」归档，清空本局事件。 */
    public synchronized void archiveCurrent(String line) {
        String title = clean(line);
        appendDigest(title);
        if (!sessionFull.isEmpty()) {
            String time = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date());
            StringBuilder sb = new StringBuilder();
            sb.append("【上一局全记录】").append(title.isEmpty() ? "未命名对局" : title)
                    .append("（").append(time).append("归档）\n");
            for (int i = 0; i < sessionFull.size(); i++) {
                sb.append(i + 1).append(". ").append(sessionFull.get(i)).append("\n");
            }
            fullArchive.add(0, sb.toString().trim());
            while (fullArchive.size() > MAX_ARCHIVE) fullArchive.remove(fullArchive.size() - 1);
        }
        events.clear();
        sessionFull.clear();
        save();
    }

    public synchronized void clearAll() {
        digest = "";
        events.clear();
        sessionFull.clear();
        fullArchive.clear();
        save();
    }
}