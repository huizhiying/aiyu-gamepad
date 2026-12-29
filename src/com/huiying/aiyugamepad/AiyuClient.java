package com.huiying.aiyugamepad;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 爱语「外部访问服务」客户端。
 * 爱语在手机本地开了一个 OpenAI 兼容接口：http://127.0.0.1:<端口>/v1/chat/completions
 * 我们把当前屏幕截图 + 可用工具发过去，她在回复里用 tool_calls 指挥我们点击/滑动。
 *
 * 另外：外部消息默认带 hide_in_ui=true（爱语官方支持），游戏提示不会刷在爱语聊天页上；
 * 请求体最外层同时带 hide_ai_reply_in_ui=true（爱语新版支持），本次外部访问触发的 AI 回复 / 工具调用标记
 * 也不显示在爱语聊天页（系统便签的 {system:可见} 行仍正常显示，AI 仍能收到全部内容）；
 * 想连主对话轮数/主记忆都不进，可在爱语「外部访问服务」里关闭「请求包含 APP 聊天记录」（沙盒模式）。
 */
public class AiyuClient {

    public static class ToolCall {
        public String id;
        public String name;
        public String arguments;
    }

    public static class ChatResult {
        public String content = "";
        public String finishReason = "";
        public final List<ToolCall> toolCalls = new ArrayList<>();
    }

    public static class ApiException extends Exception {
        public ApiException(String msg) { super(msg); }
    }

    /** 爱语把表情包/图片以 markdown 图片形式放在回复里：![? ](http://...png?key=aiyu) */
    private static final Pattern MD_IMAGE = Pattern.compile("!\\[[^\\]]*\\]\\(\\s*([^)\\s]+)(?:\\s+\"[^\"]*\")?\\s*\\)");

    private static final Pattern P_INVOKE = Pattern.compile("(?is)<[^>]*invoke\\s+name\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)(?:</[^>]*invoke\\s*>|$)");
    private static final Pattern P_PARAM = Pattern.compile("(?is)<[^>]*parameter\\s+name\\s*=\\s*[\"']([^\"']+)[\"']([^>]*)>(.*?)(?:</[^>]*parameter\\s*>|$)");
    private static final Pattern P_INVOKE_NAME = Pattern.compile("(?i)invoke\\s+name\\s*=");

    /** 把用户填的地址整理成 http://host:port/v1 的形式。 */
    public static String normalizeBase(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) s = "http://127.0.0.1:8866/v1";
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (!s.endsWith("/v1")) s = s + "/v1";
        return s;
    }

    /** 发一次 chat/completions 请求（默认把外部消息标成 hide_in_ui：AI 看得见，但不在爱语聊天页显示）。 */
    public static ChatResult chat(Prefs prefs, JSONArray messages, JSONArray tools)
            throws IOException, ApiException {
        return chat(prefs, messages, tools, true);
    }

    /**
     * @param hideExternal true=给 role 为 user/assistant 的消息加 "hide_in_ui": true；
     *                     false=原样发送（用于系统便签）
     */
    public static ChatResult chat(Prefs prefs, JSONArray messages, JSONArray tools, boolean hideExternal)
            throws IOException, ApiException {
        return chat(prefs, messages, tools, hideExternal, false, false);
    }

    /**
     * @param suppressReply true=便签专用：max_tokens=1 + temperature=0 + stop 截断，尽量让模型一个气泡都不回
     * @param allowEmpty    true=流式响应里没有任何内容也算成功（便签被截成空回复属正常）
     */
    private static ChatResult chat(Prefs prefs, JSONArray messages, JSONArray tools,
                                   boolean hideExternal, boolean suppressReply, boolean allowEmpty)
            throws IOException, ApiException {
        if (!prefs.isPluginEnabled()) {
            throw new ApiException("陪玩插件已关闭（请在主界面打开插件总开关）");
        }
        String base = normalizeBase(prefs.getBaseUrl());
        HttpURLConnection conn = null;
        try {
            URL url = new URL(base + "/chat/completions");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(180000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            String key = prefs.getApiKey();
            if (key != null && !key.trim().isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + key.trim());
            }

            JSONObject body = new JSONObject();
            try {
                body.put("model", prefs.getModel());
                body.put("stream", false);
                // 官方参数：本次外部请求触发的所有 AI 回复（含工具调用标记）都不显示在爱语聊天页，AI 仍正常返回/看见
                body.put("hide_ai_reply_in_ui", true);
                body.put("messages", hideExternal ? markHidden(messages) : messages);
                if (tools != null && tools.length() > 0) {
                    body.put("tools", tools);
                    body.put("tool_choice", "auto");
                }
                if (suppressReply) {
                    body.put("max_tokens", 1);
                    body.put("temperature", 0);
                    // 模型若惯性继续输出工具调用/DSML（以 < 开头）或“好/（…”等应声，第一个 token 就截断成空。
                    JSONArray stop = new JSONArray();
                    stop.put("<");
                    stop.put("\n");
                    stop.put("（");
                    stop.put("好");
                    body.put("stop", stop);
                }
            } catch (JSONException e) {
                throw new IOException("构造请求失败：" + e.getMessage());
            }

            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
                os.flush();
            }

            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String text = readAll(is);

            if (code < 200 || code >= 300) {
                String msg = text;
                try {
                    JSONObject err = new JSONObject(text);
                    Object e = err.opt("error");
                    if (e instanceof JSONObject) {
                        msg = ((JSONObject) e).optString("message", e.toString());
                    } else if (e != null) {
                        msg = String.valueOf(e);
                    }
                } catch (Exception ignore) { }
                throw new ApiException("爱语接口返回 HTTP " + code + "：" + truncate(msg, 300));
            }
            String trimmed = text == null ? "" : text.trim();
            boolean looksSse = trimmed.startsWith("data:") || trimmed.contains("\ndata:") || trimmed.contains("\r\ndata:");
            if (looksSse) {
                return parseStreamResponse(trimmed, allowEmpty);
            }
            return parseResponse(text);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * 往爱语主聊天投一条极短「系统便签」：
     * role=user + switch_to_system=true → 在 APP 内转成系统消息；
     * {system:可见} 给用户看一行，隐藏部分只给 AI 看；不加 hide_in_ui（可见行要显示）。
     * 只用 switch_to_system 的消息不计入上下文轮数、不触发按轮数总结，所以不会刷「待添加」候选记忆；
     * 需爱语开启「请求包含 APP 聊天记录」（非沙盒模式）才写入。
     * 远端模型收到的指令是「游戏已结束，只输出空内容」；同时请求带 max_tokens=1 / temperature=0 / stop，
     * 就算模型惯性继续下棋吐 DSML，也会在第一个字符被截断成空回复，避免主聊天刷出英文乱码。
     */
    public static ChatResult sendSystemNote(Prefs prefs, String visible, String hidden)
            throws IOException, ApiException {
        JSONArray msgs;
        try {
            msgs = SystemNote.messages(visible, hidden);
        } catch (JSONException e) {
            throw new IOException("构造系统便签失败：" + e.getMessage());
        }
        return chat(prefs, msgs, null, false, true, true);
    }

    /** 复制一份 messages，并给 user/assistant 消息加上爱语官方的 hide_in_ui=true。 */
    private static JSONArray markHidden(JSONArray messages) throws JSONException {
        JSONArray out = new JSONArray();
        if (messages == null) return out;
        for (int i = 0; i < messages.length(); i++) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            String role = m.optString("role", "");
            JSONObject c = new JSONObject(m.toString());
            if ("user".equals(role) || "assistant".equals(role)) {
                c.put("hide_in_ui", true);
            }
            out.put(c);
        }
        return out;
    }

    // ======================= 表情包 markdown 处理 =======================

    /** 取出回复里所有 markdown 图片 URL（爱语表情包）。 */
    public static List<String> imageUrls(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        Matcher m = MD_IMAGE.matcher(text);
        while (m.find()) {
            String u = m.group(1);
            if (u != null && !u.isEmpty()) out.add(u);
        }
        return out;
    }

    /** 去掉 markdown 图片语法，只留下文字（用于气泡文字 / 朗读 / 记忆）。 */
    public static String stripImages(String text) {
        if (text == null) return "";
        String s = MD_IMAGE.matcher(text).replaceAll("");
        s = s.replaceAll("[ \\t]+\\n", "\n");
        s = s.replaceAll("\\n{3,}", "\n\n");
        return s.trim();
    }

    // ======================= DSML 原始工具调用兜底解析 =======================

    private static boolean looksLikeDsml(String s) {
        if (s == null || s.isEmpty()) return false;
        return s.contains("DSML") || P_INVOKE_NAME.matcher(s).find();
    }

    private static String normalizeDsml(String s) {
        return s.replace('\uFF5C', '|')   // ｜
                .replace('\uFF5E', '~')
                .replace('\uFF1C', '<')
                .replace('\uFF1E', '>')
                .replace('\uFF1D', '=')
                .replace('\uFF02', '"')
                .replace('\u2581', '_');
    }

    private static String cleanDsml(String raw) {
        if (raw == null) return "";
        String t = raw;
        // 去掉整段 invoke ... /invoke
        t = t.replaceAll("(?is)<[^>]*invoke[^>]*>.*?</[^>]*invoke\\s*>", "");
        // 去掉残留的特殊标记标签
        t = t.replaceAll("(?is)<[^>]*(DSML|calls|invoke|parameter)[^>]*>", "");
        t = t.replaceAll("(?im)^\\s*(DSML|\\|+)\\s*$", "");
        t = t.replaceAll("[ \\t]+\\n", "\n");
        t = t.replaceAll("\\n{3,}", "\n\n");
        return t.trim();
    }

    /**
     * 有的模型/代理会把工具调用以 DeepSeek DSML 原文塞进 content：
     *   <｜｜calls><｜｜invoke name="place"><｜｜parameter name="col" string="false">10</｜｜parameter>...
     * 这里兜底解析出 ToolCall，并把标记从显示文字里清掉。
     */
    private static void postProcessDsml(ChatResult res) {
        String content = res.content == null ? "" : res.content;
        if (!looksLikeDsml(content)) return;
        String norm = normalizeDsml(content);
        List<ToolCall> parsed = new ArrayList<>();
        Matcher mi = P_INVOKE.matcher(norm);
        int idx = 0;
        while (mi.find()) {
            String name = mi.group(1) == null ? "" : mi.group(1).trim();
            String body = mi.group(2) == null ? "" : mi.group(2);
            if (name.isEmpty()) continue;
            JSONObject args = new JSONObject();
            Matcher mp = P_PARAM.matcher(body);
            while (mp.find()) {
                String pname = mp.group(1) == null ? "" : mp.group(1).trim();
                String attrs = mp.group(2) == null ? "" : mp.group(2).toLowerCase();
                String val = mp.group(3) == null ? "" : mp.group(3).trim();
                if (pname.isEmpty()) continue;
                boolean isString = attrs.contains("string=\"true\"") || attrs.contains("string='true'");
                try {
                    if (isString) {
                        args.put(pname, val);
                    } else if (val.matches("-?\\d+")) {
                        long n = Long.parseLong(val);
                        if (n >= Integer.MIN_VALUE && n <= Integer.MAX_VALUE) args.put(pname, (int) n);
                        else args.put(pname, n);
                    } else if ("true".equalsIgnoreCase(val)) {
                        args.put(pname, true);
                    } else if ("false".equalsIgnoreCase(val)) {
                        args.put(pname, false);
                    } else if (val.startsWith("{") || val.startsWith("[")) {
                        try { args.put(pname, new JSONObject().put("v", val)); } catch (Exception e) { args.put(pname, val); }
                    } else {
                        args.put(pname, val);
                    }
                } catch (Exception ignore) { }
            }
            ToolCall tc = new ToolCall();
            tc.id = "call_dsml_" + idx + "_" + System.currentTimeMillis();
            tc.name = name;
            tc.arguments = args.toString();
            parsed.add(tc);
            idx++;
        }
        if (res.toolCalls.isEmpty() && !parsed.isEmpty()) {
            res.toolCalls.addAll(parsed);
        }
        res.content = cleanDsml(content);
    }

    /** 兼容：有的服务端会无视 stream=false，直接返回 SSE 流式数据。这里把增量拼回完整结果。 */
    private static ChatResult parseStreamResponse(String text, boolean allowEmpty) throws ApiException {
        ChatResult res = new ChatResult();
        StringBuilder content = new StringBuilder();
        List<ToolCall> acc = new ArrayList<>();
        String[] lines = text.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (!line.startsWith("data:")) continue;
            String payload = line.substring(5).trim();
            if (payload.isEmpty() || "[DONE]".equals(payload)) continue;
            try {
                JSONObject chunk = new JSONObject(payload);
                if (chunk.has("error") && !chunk.isNull("error")) {
                    Object e = chunk.opt("error");
                    String msg = (e instanceof JSONObject) ? ((JSONObject) e).optString("message", e.toString()) : String.valueOf(e);
                    throw new ApiException("爱语返回错误：" + truncate(msg, 300));
                }
                JSONArray choices = chunk.optJSONArray("choices");
                if (choices == null || choices.length() == 0) continue;
                JSONObject ch = choices.optJSONObject(0);
                if (ch == null) continue;
                if (ch.has("finish_reason") && !ch.isNull("finish_reason")) {
                    res.finishReason = ch.optString("finish_reason", "");
                }
                JSONObject delta = ch.optJSONObject("delta");
                if (delta == null) delta = ch.optJSONObject("message");
                if (delta == null) continue;
                Object c = delta.opt("content");
                if (c instanceof String) {
                    content.append((String) c);
                } else if (c instanceof JSONArray) {
                    JSONArray arr = (JSONArray) c;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject part = arr.optJSONObject(i);
                        if (part != null && part.has("text")) content.append(part.optString("text", ""));
                    }
                }
                JSONArray tcs = delta.optJSONArray("tool_calls");
                if (tcs != null) {
                    for (int i = 0; i < tcs.length(); i++) {
                        JSONObject tc = tcs.optJSONObject(i);
                        if (tc == null) continue;
                        int idx = tc.optInt("index", acc.size());
                        while (acc.size() <= idx) {
                            ToolCall blank = new ToolCall();
                            blank.id = "";
                            blank.name = "";
                            blank.arguments = "";
                            acc.add(blank);
                        }
                        ToolCall cur = acc.get(idx);
                        String id = tc.optString("id", "");
                        if (!id.isEmpty()) cur.id = id;
                        JSONObject fn = tc.optJSONObject("function");
                        if (fn != null) {
                            String nm = fn.optString("name", "");
                            if (!nm.isEmpty()) cur.name = (cur.name == null || cur.name.isEmpty() || cur.name.equals(nm)) ? nm : cur.name + nm;
                            Object args = fn.opt("arguments");
                            if (args instanceof String) {
                                cur.arguments = (cur.arguments == null ? "" : cur.arguments) + args;
                            } else if (args instanceof JSONObject) {
                                cur.arguments = args.toString();
                            }
                        }
                    }
                }
            } catch (ApiException ae) {
                throw ae;
            } catch (Exception ignore) { }
        }
        res.content = content.toString();
        postProcessDsml(res);
        for (int i = 0; i < acc.size(); i++) {
            ToolCall c = acc.get(i);
            if (c.name != null && !c.name.isEmpty()) {
                if (c.id == null || c.id.isEmpty()) c.id = "call_stream_" + i + "_" + System.currentTimeMillis();
                res.toolCalls.add(c);
            }
        }
        if (res.content.isEmpty() && res.toolCalls.isEmpty()) {
            if (allowEmpty) return res; // 便签被 stop/max_tokens 截成空回复：正常，说明没在主聊天多出气泡
            throw new ApiException("解析流式回复失败：没有得到任何内容（原文：" + truncate(text, 160) + "）");
        }
        return res;
    }

    private static ChatResult parseResponse(String text) throws ApiException {
        ChatResult res = new ChatResult();
        try {
            JSONObject root = new JSONObject(text);
            if (root.has("error") && !root.isNull("error")) {
                Object e = root.opt("error");
                String msg = (e instanceof JSONObject) ? ((JSONObject) e).optString("message", e.toString()) : String.valueOf(e);
                throw new ApiException("爱语返回错误：" + truncate(msg, 300));
            }
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                throw new ApiException("爱语返回里没有 choices：" + truncate(text, 200));
            }
            JSONObject ch0 = choices.optJSONObject(0);
            if (ch0 == null) throw new ApiException("爱语返回的 choices[0] 格式异常");
            res.finishReason = ch0.optString("finish_reason", "");
            JSONObject msg = ch0.optJSONObject("message");
            if (msg == null) throw new ApiException("爱语返回缺少 message 字段");

            Object content = msg.opt("content");
            if (content instanceof String) {
                res.content = (String) content;
            } else if (content instanceof JSONArray) {
                StringBuilder sb = new StringBuilder();
                JSONArray arr = (JSONArray) content;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject part = arr.optJSONObject(i);
                    if (part != null && part.has("text")) sb.append(part.optString("text", ""));
                }
                res.content = sb.toString();
            } else if (content instanceof JSONObject) {
                res.content = ((JSONObject) content).optString("text", "");
            }

            JSONArray tcs = msg.optJSONArray("tool_calls");
            if (tcs != null) {
                for (int i = 0; i < tcs.length(); i++) {
                    JSONObject tc = tcs.optJSONObject(i);
                    if (tc == null) continue;
                    JSONObject fn = tc.optJSONObject("function");
                    if (fn == null) continue;
                    ToolCall c = new ToolCall();
                    c.id = tc.optString("id", "call_" + i + "_" + System.currentTimeMillis());
                    c.name = fn.optString("name", "");
                    Object args = fn.opt("arguments");
                    if (args instanceof String) {
                        c.arguments = (String) args;
                    } else if (args instanceof JSONObject) {
                        c.arguments = args.toString();
                    } else {
                        c.arguments = "{}";
                    }
                    if (!c.name.isEmpty()) res.toolCalls.add(c);
                }
            }
            postProcessDsml(res);
            return res;
        } catch (ApiException ae) {
            throw ae;
        } catch (Exception e) {
            throw new ApiException("解析爱语回复失败：" + e.getMessage() + "（原文：" + truncate(text, 160) + "）");
        }
    }

    /** 测试连通性（不给她发消息）。 */
    public static String testConnection(Prefs prefs) {
        String base = normalizeBase(prefs.getBaseUrl());
        HttpURLConnection conn = null;
        try {
            URL url = new URL(base + "/models");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            String key = prefs.getApiKey();
            if (key != null && !key.trim().isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + key.trim());
            }
            int code = conn.getResponseCode();
            if (code == 200) return "✓ 连通成功：爱语服务在线";
            if (code == 401 || code == 403) return "✗ 服务在线，但 API Key 被拒绝（HTTP " + code + "），请核对伪 API key";
            return "✓ 服务可达（/models 返回 HTTP " + code + "；部分版本没这个接口，属正常，直接试玩即可）";
        } catch (Exception e) {
            try {
                URL u = new URL(base);
                int port = u.getPort() == -1 ? ("https".equals(u.getProtocol()) ? 443 : 80) : u.getPort();
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(u.getHost(), port), 3000);
                    return "✓ 端口可连通（" + u.getHost() + ":" + port + "）；若待会还是失败，请确认爱语里已打开「启用外部访问服务」";
                } catch (Exception e2) {
                    return "✗ 连不上 " + u.getHost() + ":" + port + " —— 请确认爱语「外部访问服务」已启用、地址端口正确，并允许爱语在后台运行";
                }
            } catch (Exception e3) {
                return "✗ 地址格式不对：" + base;
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readAll(InputStream is) throws IOException {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) != -1) sb.append(buf, 0, n);
        }
        return sb.toString();
    }

    static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}