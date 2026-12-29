package com.huiying.aiyugamepad;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * 游戏包管理：游戏包是独立的 APK，声明 action com.huiying.aiyugamepad.GAME_PACK 即可被这里发现；
 * 启动时把手柄里配好的连接信息（地址/伪 key/模型/语音）透传过去，游戏包不用重复设置。
 */
public class GamePackManager {
    public static final String ACTION_GAME_PACK = "com.huiying.aiyugamepad.GAME_PACK";
    public static final String META_NAME = "com.huiying.aiyugamepad.pack.name";
    public static final String META_DESC = "com.huiying.aiyugamepad.pack.desc";

    public static class Pack {
        public String pkg;
        public String activity;
        public String name;
        public String desc;
    }

    public static List<Pack> listPacks(Context ctx) {
        List<Pack> out = new ArrayList<>();
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent intent = new Intent(ACTION_GAME_PACK);
            intent.addCategory(Intent.CATEGORY_DEFAULT);
            List<ResolveInfo> ris = pm.queryIntentActivities(intent, PackageManager.GET_META_DATA);
            for (ResolveInfo ri : ris) {
                if (ri.activityInfo == null) continue;
                if (ctx.getPackageName().equals(ri.activityInfo.packageName)) continue;
                Pack p = new Pack();
                p.pkg = ri.activityInfo.packageName;
                p.activity = ri.activityInfo.name;
                String nm = null, ds = null;
                if (ri.activityInfo.metaData != null) {
                    nm = ri.activityInfo.metaData.getString(META_NAME);
                    ds = ri.activityInfo.metaData.getString(META_DESC);
                }
                if (nm == null || nm.trim().isEmpty()) {
                    CharSequence lbl = ri.loadLabel(pm);
                    nm = lbl == null ? p.pkg : lbl.toString();
                }
                p.name = nm;
                p.desc = ds == null ? "" : ds;
                boolean dup = false;
                for (Pack q : out) {
                    if (q.pkg.equals(p.pkg) && q.activity.equals(p.activity)) dup = true;
                }
                if (!dup) out.add(p);
            }
        } catch (Throwable ignore) { }
        return out;
    }

    public static Intent launchIntent(Context ctx, Pack p, Prefs prefs) {
        Intent i = new Intent(ACTION_GAME_PACK);
        i.setClassName(p.pkg, p.activity);
        // NEW_TASK + CLEAR_TOP + SINGLE_TOP：游戏包已在后台任务里时复用它并回调 onNewIntent，
        // 这样手柄里刚改过的开关（主聊天同步方式等）重开游戏包也能立刻生效，不会沿用旧配置。
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        i.putExtra("base_url", prefs.getBaseUrl());
        i.putExtra("api_key", prefs.getApiKey());
        i.putExtra("model", prefs.getModel());
        i.putExtra("tts", prefs.getTts());
        i.putExtra("auto_summary", prefs.getSummaryToChat());
        return i;
    }
}