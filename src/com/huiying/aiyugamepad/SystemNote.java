package com.huiying.aiyugamepad;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * 爱语官方「外部消息转换为系统消息」的极简便签封装：
 *  - role=user + switch_to_system=true（仅纯文本有效）；
 *  - {system:可见内容} 是主聊天里用户看得到的轻提示，换行后的隐藏部分只给 AI 看；
 *  - 只用 switch_to_system 的消息不计入上下文轮数、不触发按轮数总结，
 *    所以不会在记忆库里刷出「待添加」候选，也不会撑大轮数。
 * 需爱语「外部访问服务 → 消息同步」开启「请求包含 APP 聊天记录」（非沙盒）才生效。
 */
public final class SystemNote {
    /** 主聊天可见的一行轻提示上限。 */
    public static final int MAX_VISIBLE = 60;
    /** 只给 AI 看的隐藏便签上限（刻意压短，避免塞多后把上下文撑臃肿）。 */
    public static final int MAX_HIDDEN = 260;

    private SystemNote() { }

    /** 拼装发给爱语的纯文本：{system:可见}\n隐藏。 */
    public static String content(String visible, String hidden) {
        String v = oneLine(visible);
        if (v.length() > MAX_VISIBLE) v = v.substring(0, MAX_VISIBLE) + "…";
        String h = hidden == null ? "" : hidden.trim();
        if (h.length() > MAX_HIDDEN) h = h.substring(0, MAX_HIDDEN) + "…";
        return "{system:" + v + "}" + (h.isEmpty() ? "" : "\n" + h);
    }

    /** 构造只含一条 switch_to_system 消息的 messages 数组（不再夹带普通消息，避免触发总结/待添加）。 */
    public static JSONArray messages(String visible, String hidden) throws JSONException {
        JSONArray msgs = new JSONArray();
        JSONObject m = new JSONObject();
        m.put("role", "user");
        m.put("switch_to_system", true);
        m.put("content", content(visible, hidden));
        msgs.put(m);
        return msgs;
    }

    private static String oneLine(String s) {
        if (s == null) return "";
        return s.replace('\n', ' ').replace('\r', ' ').replaceAll("\\s+", " ").trim();
    }
}