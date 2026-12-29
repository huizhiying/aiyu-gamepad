package com.huiying.aiyugamepad;

import android.content.Context;
import android.content.SharedPreferences;

/** 所有可配置项的存取。 */
public class Prefs {
    private static final String NAME = "aiyu_gamepad_prefs";

    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    // ---- 插件总开关（不玩时关闭：隐藏爱语插件入口 + 停无障碍/悬浮球 + 禁止开游戏） ----
    /** 默认开启，方便老用户升级后直接玩；不玩时可在主界面一键关闭。 */
    public boolean isPluginEnabled() { return sp.getBoolean("plugin_enabled", true); }
    public void setPluginEnabled(boolean v) { sp.edit().putBoolean("plugin_enabled", v).apply(); }

    // ---- 内置使用说明 ----
    /** 是否已经点过「已阅，不再提醒」；默认 false，升级/首次启动会弹一次。 */
    public boolean isManualRead() { return sp.getBoolean("manual_read", false); }
    public void setManualRead(boolean v) { sp.edit().putBoolean("manual_read", v).apply(); }

    // ---- 爱语外部访问服务 ----
    public String getBaseUrl() { return sp.getString("base_url", "http://127.0.0.1:8866/v1"); }
    public void setBaseUrl(String v) { sp.edit().putString("base_url", v).apply(); }

    public String getApiKey() { return sp.getString("api_key", ""); }
    public void setApiKey(String v) { sp.edit().putString("api_key", v).apply(); }

    public String getModel() { return sp.getString("model", "aiyu-proxy"); }
    public void setModel(String v) { sp.edit().putString("model", v).apply(); }

    // ---- 陪玩参数 ----
    public boolean getSendImage() { return sp.getBoolean("send_image", true); }
    public void setSendImage(boolean v) { sp.edit().putBoolean("send_image", v).apply(); }

    public boolean getSendUi() { return sp.getBoolean("send_ui", true); }
    public void setSendUi(boolean v) { sp.edit().putBoolean("send_ui", v).apply(); }

    /** 智能省流：画面与上一张截图相同就不重发截图 */
    public boolean getSmartSave() { return sp.getBoolean("smart_save", true); }
    public void setSmartSave(boolean v) { sp.edit().putBoolean("smart_save", v).apply(); }

    public boolean getTts() { return sp.getBoolean("tts", true); }
    public void setTts(boolean v) { sp.edit().putBoolean("tts", v).apply(); }

    /**
     * 游戏结束自动总结发主聊天：默认开启。
     * 开启=退出/结束时自动往爱语主聊天投一张总结便签，游戏里她的话只留在游戏内；
     * 关闭=不自动总结，改为她在游戏里说的每句话逐句同步显示在爱语主聊天。
     */
    public boolean getSummaryToChat() { return sp.getBoolean("summary_to_chat", true); }
    public void setSummaryToChat(boolean v) { sp.edit().putBoolean("summary_to_chat", v).apply(); }

    public int getMaxSteps() { return sp.getInt("max_steps", 40); }
    public void setMaxSteps(int v) { sp.edit().putInt("max_steps", v).apply(); }

    /** 截图最长边像素：768 / 1024 / 1280 */
    public int getImageSize() { return sp.getInt("image_size", 1024); }
    public void setImageSize(int v) { sp.edit().putInt("image_size", v).apply(); }

    public String getExtraPrompt() { return sp.getString("extra_prompt", ""); }
    public void setExtraPrompt(String v) { sp.edit().putString("extra_prompt", v).apply(); }

    /** 内置五子棋：用户是否执黑先行（换边开关） */
    public boolean getGomokuHumanFirst() { return sp.getBoolean("gomoku_human_first", true); }
    public void setGomokuHumanFirst(boolean v) { sp.edit().putBoolean("gomoku_human_first", v).apply(); }

    // ---- 状态记忆 ----
    public String getLastSummary() { return sp.getString("last_summary", ""); }
    public void setLastSummary(String v) { sp.edit().putString("last_summary", v).apply(); }

    public int getBallX() { return sp.getInt("ball_x", -1); }
    public int getBallY() { return sp.getInt("ball_y", -1); }
    public void setBallPos(int x, int y) { sp.edit().putInt("ball_x", x).putInt("ball_y", y).apply(); }
}