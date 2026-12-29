package com.huiying.aiyugamepad;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;

/**
 * 主流安卓机型的系统适配：识别品牌 / ROM，给出对应的无障碍、自启动、后台保活说明，
 * 并提供尽量直达各厂商设置页的入口（失败时回退到应用详情 / 电池优化列表）。
 * 华为 / 鸿蒙（HUAWEI）因系统限制较多、适配难度较大，当前版本暂未适配；荣耀 HONOR 属于独立 MagicOS，正常适配。
 */
public class OemCompat {

    public static final int BRAND_XIAOMI = 0;   // 小米 / Redmi / POCO（MIUI / HyperOS）
    public static final int BRAND_COLOROS = 1;  // OPPO / OnePlus / realme（ColorOS / OxygenOS）
    public static final int BRAND_VIVO = 2;     // vivo / iQOO（OriginOS / Funtouch）
    public static final int BRAND_HONOR = 3;    // 荣耀（MagicOS）
    public static final int BRAND_SAMSUNG = 4;  // 三星（One UI）
    public static final int BRAND_MEIZU = 5;    // 魅族（Flyme）
    public static final int BRAND_HUAWEI = 6;   // 华为 / 鸿蒙（系统限制较多、适配难度较大，当前版本暂未适配）
    public static final int BRAND_AOSP = 7;     // 原生 Android / Pixel / 摩托罗拉 / 其他

    private static String low(String s) {
        return s == null ? "" : s.toLowerCase();
    }

    private static String prop(String key) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Object v = c.getMethod("get", String.class, String.class).invoke(null, key, "");
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable ignore) {
            return "";
        }
    }

    public static int brand() {
        String man = low(android.os.Build.MANUFACTURER);
        String br = low(android.os.Build.BRAND);
        String model = low(android.os.Build.MODEL);
        String all = man + "|" + br + "|" + model;

        // 荣耀新机统一报 HONOR；先于华为判断，避免误伤
        if (all.contains("honor") || all.contains("hihonor")) return BRAND_HONOR;
        if (all.contains("huawei") || all.contains("harmony") || all.contains("harmonyos")
                || !prop("ro.build.version.harmony").isEmpty()
                || !prop("ro.build.version.emui").isEmpty()) {
            return BRAND_HUAWEI;
        }
        if (all.contains("xiaomi") || all.contains("redmi") || all.contains("poco")
                || !prop("ro.miui.ui.version.name").isEmpty()
                || !prop("ro.mi.os.version.name").isEmpty()) {
            return BRAND_XIAOMI;
        }
        if (all.contains("oppo") || all.contains("oneplus") || all.contains("realme")
                || all.contains("oplus") || !prop("ro.build.version.oplusrom").isEmpty()
                || !prop("ro.build.version.opporom").isEmpty()) {
            return BRAND_COLOROS;
        }
        if (all.contains("vivo") || all.contains("iqoo") || !prop("ro.vivo.os.version").isEmpty()) {
            return BRAND_VIVO;
        }
        if (all.contains("samsung")) return BRAND_SAMSUNG;
        if (all.contains("meizu") || all.contains("flyme") || !prop("ro.build.display.id").isEmpty() && low(prop("ro.build.display.id")).contains("flyme")) {
            return BRAND_MEIZU;
        }
        return BRAND_AOSP;
    }

    public static boolean isHuawei() {
        return brand() == BRAND_HUAWEI;
    }

    public static String brandName() {
        switch (brand()) {
            case BRAND_XIAOMI: return "小米 / Redmi / POCO（MIUI / HyperOS）";
            case BRAND_COLOROS: return "OPPO / OnePlus / realme（ColorOS / OxygenOS）";
            case BRAND_VIVO: return "vivo / iQOO（OriginOS / Funtouch）";
            case BRAND_HONOR: return "荣耀（MagicOS）";
            case BRAND_SAMSUNG: return "三星（One UI）";
            case BRAND_MEIZU: return "魅族（Flyme）";
            case BRAND_HUAWEI: return "华为（HarmonyOS / EMUI，系统限制较多、适配难度较大，暂未适配）";
            default: return "原生 Android / 其他安卓系统";
        }
    }

    /** 无障碍开启路径 + 受限设置提示（按当前品牌动态显示）。 */
    public static String accessibilityGuide(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("已识别当前系统：").append(brandName()).append("\n");
        switch (brand()) {
            case BRAND_XIAOMI:
                sb.append("无障碍路径：设置 → 更多设置 → 无障碍 → 已安装的服务 → 爱语陪玩手柄 → 开启。\n")
                  .append("若提示「受限设置 / 无法开启」：到 设置 → 应用设置 → 应用管理 → 爱语陪玩手柄 → 右上角 ⋮ → 允许受限设置（不同 HyperOS 版本叫「允许受限制的设置」），再回来开启。\n");
                break;
            case BRAND_COLOROS:
                sb.append("无障碍路径：设置 → 其他设置（或系统设置）→ 无障碍 → 已安装的应用 → 爱语陪玩手柄 → 开启。\n")
                  .append("若提示「受限设置 / 不允许开启」：到 设置 → 应用 → 应用管理 → 爱语陪玩手柄 → 右上角 ⋮ → 允许受限设置（或「允许受限制的设置」），再回来开启。\n");
                break;
            case BRAND_VIVO:
                sb.append("无障碍路径：设置 → 快捷与辅助 → 无障碍 → 已安装的服务 → 爱语陪玩手柄 → 开启。\n")
                  .append("若提示「受限设置」不让开：设置 → 应用与权限 → 应用管理 → 爱语陪玩手柄 → 右上角 ⋮ → 允许受限设置，再回来开启。\n");
                break;
            case BRAND_HONOR:
                sb.append("无障碍路径：设置 → 辅助功能 → 无障碍 → 已安装的服务 → 爱语陪玩手柄 → 开启。\n")
                  .append("若提示受限/无法开启：到 设置 → 应用 → 应用管理 → 爱语陪玩手柄 → 右上角 ⋮ → 允许受限设置（部分 MagicOS 有），再回来开启。\n");
                break;
            case BRAND_SAMSUNG:
                sb.append("无障碍路径：设置 → 辅助功能 → 已安装的服务 → 爱语陪玩手柄 → 开启。\n")
                  .append("Samsung 部分系统会弹出「授予完全控制权」确认框，请点允许。\n");
                break;
            case BRAND_MEIZU:
                sb.append("无障碍路径：设置 → 辅助功能 → 无障碍 → 已安装的服务 → 爱语陪玩手柄 → 开启。\n");
                break;
            case BRAND_HUAWEI:
                sb.append("华为 / 鸿蒙因系统限制较多、适配难度较大，当前版本暂未适配；系统可能拦截无障碍或后台保活，建议改用其他安卓手机。\n");
                break;
            default:
                sb.append("无障碍路径：设置 → 无障碍 → 已下载的应用（或已安装的服务）→ 爱语陪玩手柄 → 开启。\n")
                  .append("部分系统把已安装服务放在「无障碍 → 已安装的服务 / 更多设置」里，找不到时直接点下方按钮跳转。\n");
                break;
        }
        sb.append("开启成功后，屏幕边缘会出现一个 🎮 悬浮球（可拖动）。");
        return sb.toString();
    }

    /** 后台保活 / 自启动说明（按当前品牌动态显示）。 */
    public static String keepAliveGuide(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("当前系统：").append(brandName()).append("\n");
        switch (brand()) {
            case BRAND_XIAOMI:
                sb.append("自启动：手机管家 → 应用管理 → 权限 → 自启动管理 → 允许「爱语」和「爱语陪玩手柄」。\n")
                  .append("省电策略：设置 → 应用设置 → 应用管理 → 爱语 / 爱语陪玩手柄 → 省电策略 → 无限制（或「不限制」）；")
                  .append("多任务界面把本应用卡片下拉锁定。");
                break;
            case BRAND_COLOROS:
                sb.append("自启动：手机管家 → 权限隐私 → 自启动管理 → 允许「爱语」和「爱语陪玩手柄」。\n")
                  .append("后台耗电：设置 → 电池 → 应用耗电管理 → 爱语 / 爱语陪玩手柄 → 允许后台运行（或「允许完全后台行为」）；")
                  .append("多任务界面点卡片右上角 ⋮ 选择锁定。");
                break;
            case BRAND_VIVO:
                sb.append("后台耗电：设置 → 电池 → 后台耗电管理 → 爱语 / 爱语陪玩手柄 均设为「允许后台高耗电」。\n")
                  .append("自启动：i管家 → 应用管理 → 自启动 → 允许「爱语」和「爱语陪玩手柄」；多任务界面下拉锁定后台。");
                break;
            case BRAND_HONOR:
                sb.append("应用启动管理：设置 → 应用 → 应用启动管理 → 爱语 / 爱语陪玩手柄 关闭「自动管理」，手动打开「允许自启动、允许关联启动、允许后台活动」。\n")
                  .append("电池：设置 → 电池 → 启动管理/耗电管理（若有）→ 允许后台活动。");
                break;
            case BRAND_SAMSUNG:
                sb.append("休眠设置：设置 → 电池 → 后台使用限制 → 从不休眠的应用 → 添加「爱语」和「爱语陪玩手柄」。\n")
                  .append("电池：设置 → 应用 → 爱语 / 爱语陪玩手柄 → 电池 → 选择「不受限制」。");
                break;
            case BRAND_MEIZU:
                sb.append("后台管理：手机管家 → 权限管理 → 后台管理 / 自启动管理 → 允许「爱语」和「爱语陪玩手柄」后台运行和自启动。\n")
                  .append("设置 → 电池 → 耗电管理 → 应用耗电管理 → 允许后台运行。");
                break;
            case BRAND_HUAWEI:
                sb.append("华为 / 鸿蒙因系统限制较多、适配难度较大，当前版本暂未适配；自启动与后台保活可能被系统限制，出现掉线需手动重新开启无障碍与后台权限。");
                break;
            default:
                sb.append("电池优化：设置 → 应用 → 爱语 / 爱语陪玩手柄 → 电池 → 选择「不受限制」。\n")
                  .append("设置 → 电池 → 电池优化 → 找到「爱语」和「爱语陪玩手柄」改为「不优化」；多任务界面把本应用卡片锁定。");
                break;
        }
        sb.append("\n提示：陪玩手柄靠无障碍服务运行，系统清理后台或关掉无障碍后，悬浮球会消失、她会停下。");
        return sb.toString();
    }

    /** 打开本应用详情页（所有安卓系统通用）。 */
    public static boolean openAppDetails(Activity a) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + a.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 打开系统无障碍设置页（所有安卓系统通用）。 */
    public static boolean openAccessibilitySettings(Activity a) {
        try {
            a.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isIgnoringBattery(Activity a) {
        try {
            PowerManager pm = (PowerManager) a.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(a.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 申请忽略电池优化（通用），失败时退回系统电池优化列表；返回是否成功拉起页面。 */
    public static boolean requestIgnoreBattery(Activity a) {
        if (isIgnoringBattery(a)) return true;
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + a.getPackageName()));
            a.startActivity(i);
            return true;
        } catch (Throwable ignore) { }
        try {
            a.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            return true;
        } catch (Throwable ignore) { }
        return false;
    }

    /** 按品牌尝试直达自启动/后台管理页；找不到返回 false，由调用方回退到应用详情。 */
    public static boolean openAutoStart(Activity a) {
        String[][] list;
        switch (brand()) {
            case BRAND_XIAOMI:
                list = new String[][]{
                        {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                        {"com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"}
                };
                break;
            case BRAND_COLOROS:
                list = new String[][]{
                        {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                        {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"},
                        {"com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"},
                        {"com.coloros.phonemanager", "com.coloros.phonemanager.startupapp.StartupAppListActivity"},
                        {"com.oneplus.security", "com.oneplus.security.startupapp.StartupAppListActivity"}
                };
                break;
            case BRAND_VIVO:
                list = new String[][]{
                        {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
                        {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"}
                };
                break;
            case BRAND_HONOR:
                list = new String[][]{
                        {"com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                        {"com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"}
                };
                break;
            case BRAND_MEIZU:
                list = new String[][]{
                        {"com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"},
                        {"com.meizu.safe", "com.meizu.safe.security.SafeActivity"}
                };
                break;
            default:
                return false;
        }
        for (String[] pair : list) {
            try {
                ComponentName cn = new ComponentName(pair[0], pair[1]);
                Intent i = new Intent();
                i.setComponent(cn);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                // 不先用 resolveActivity 过滤：Android 11+ 包可见性可能让 resolveActivity 误报 null，
                // 直接尝试拉起，失败（找不到/无权限）就继续试下一个，最后回退应用详情。
                a.startActivity(i);
                return true;
            } catch (Throwable ignore) { }
        }
        return false;
    }
}