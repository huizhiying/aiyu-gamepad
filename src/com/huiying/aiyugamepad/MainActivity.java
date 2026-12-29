package com.huiying.aiyugamepad;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** 主界面：状态检查 + 连接设置 + 游戏中心（内置五子棋 + 游戏包导入）+ 陪玩参数 + 使用说明。 */
public class MainActivity extends Activity {

    private static final int REQ_IMPORT_PACK = 3001;

    private static final int PINK = 0xFFE86A92;
    private static final int PINK_DARK = 0xFFD4537C;
    private static final int DARK = 0xFF2A2A32;
    private static final int GRAY = 0xFF8A8A96;
    private static final int GREEN = 0xFF2FA36B;
    private static final int RED = 0xFFE05555;
    private static final int AMBER = 0xFFB8791A;
    /** Manifest 里承载 com.shuoshuo.aiyu.PLUGIN 的 activity-alias（开关关闭时禁用，爱语就识别不到本插件） */
    private static final String PLUGIN_ALIAS = "com.huiying.aiyugamepad.PluginEntry";

    private Prefs prefs;

    private TextView tvAccStatus, tvAiyuStatus, tvTest, tvPluginStatus;
    private Switch swPlugin;
    private boolean loadingUi = false;
    private EditText etUrl, etKey, etModel, etSteps, etExtra;
    private Switch swImg, swUi, swTts, swSmart, swSummary;
    private Spinner spSize;
    private LinearLayout packBox;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        setContentView(buildUi());
        loadValues();
        applyPluginAlias(prefs.isPluginEnabled());
        if (savedInstanceState == null && !prefs.isManualRead()) {
            try {
                startActivity(new Intent(this, ManualActivity.class).putExtra("first", true));
            } catch (Throwable ignore) { }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
        refreshPacks();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_IMPORT_PACK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(uri, "application/vnd.android.package-archive");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                Toast.makeText(this, "请在系统安装界面点「安装」，装完回到本页即可看到游戏包", Toast.LENGTH_LONG).show();
            } catch (Throwable t) {
                Toast.makeText(this, "调不起安装器：" + t + "\n请用文件管理器找到这个游戏包 APK 手动安装", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (prefs != null && etUrl != null) saveAll(false);
    }

    // ======================= 界面 =======================

    private ScrollView buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(0xFFF7F4F8);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(18), dp(16), dp(26));

        // ---- 头部 ----
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView logo = new TextView(this);
        logo.setText("🎮");
        logo.setTextSize(32);
        head.addView(logo, new LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout headCol = new LinearLayout(this);
        headCol.setOrientation(LinearLayout.VERTICAL);
        TextView name = text("爱语陪玩手柄", 22, DARK, true);
        headCol.addView(name);
        headCol.addView(text("让爱语里的她亲自看屏幕、动手陪你玩游戏 · v1.5.14", 12, GRAY, false));
        head.addView(headCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(head);

        TextView intro = text("这是给爱语做的 APK 插件：用无障碍服务读屏和点按，再通过爱语自带「外部访问服务」把画面交给她，她在回复里指挥点击和滑动——是她本人在玩，不是教你玩。所有数据都在你手机本地。", 13, 0xFF55555F, false);
        intro.setLineSpacing(dp(2), 1f);
        intro.setPadding(0, dp(10), 0, dp(14));
        root.addView(intro);

        // ---- ⓪ 插件总开关（不玩时关闭，防止和其他爱语插件冲突）----
        LinearLayout c0 = card("🔌 插件总开关（不玩时建议关闭）");
        TextView swTip = text("关闭后：① 爱语「扩展 → 插件」识别不到本插件；② 无障碍服务和悬浮球一起停掉；③ 游戏中心禁止开游戏、不会向爱语发任何请求。想玩时再打开，无障碍若被停了到下面①重新开启即可。", 12, GRAY, false);
        swTip.setLineSpacing(dp(2), 1f);
        c0.addView(swTip, lpTop(6));

        swPlugin = makeSwitch();
        swPlugin.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                if (loadingUi) return;
                onPluginSwitchChanged(isChecked);
            }
        });
        c0.addView(switchRow("启用爱语陪玩插件", swPlugin), lpTop(10));

        tvPluginStatus = text("", 12, GRAY, false);
        tvPluginStatus.setLineSpacing(dp(2), 1f);
        c0.addView(tvPluginStatus, lpTop(8));
        root.addView(c0);

        // ---- ① 无障碍 ----
        LinearLayout c1 = card("① 开启无障碍服务");
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setGravity(Gravity.CENTER_VERTICAL);
        r1.addView(text("当前状态", 13, GRAY, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvAccStatus = text("○ 未开启", 13, RED, true);
        r1.addView(tvAccStatus);
        c1.addView(r1, lpTop(6));

        TextView btnAcc = primaryBtn("去开启无障碍服务");
        btnAcc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!prefs.isPluginEnabled()) {
                    Toast.makeText(MainActivity.this, "请先打开顶部「启用爱语陪玩插件」总开关，再去开启无障碍服务", Toast.LENGTH_LONG).show();
                    return;
                }
                if (!OemCompat.openAccessibilitySettings(MainActivity.this)) {
                    Toast.makeText(MainActivity.this, "打不开无障碍设置，请手动到 设置 → 无障碍 里开启", Toast.LENGTH_LONG).show();
                }
            }
        });
        c1.addView(btnAcc, lpTop(10));

        TextView tip1 = text(OemCompat.accessibilityGuide(this), 12, GRAY, false);
        tip1.setLineSpacing(dp(2), 1f);
        c1.addView(tip1, lpTop(10));
        root.addView(c1);

        // ---- ①.5 系统适配与后台保活（按品牌自动识别；华为 / 鸿蒙暂未适配）----
        LinearLayout cSys = card("🛡️ 系统适配与后台保活（主流安卓 · 自动识别）");
        TextView tvSysGuide = text(OemCompat.keepAliveGuide(this), 12, GRAY, false);
        tvSysGuide.setLineSpacing(dp(2), 1f);
        cSys.addView(tvSysGuide, lpTop(6));
        TextView sysNote = text("支持：小米/Redmi（MIUI/HyperOS）、OPPO/OnePlus/realme（ColorOS）、vivo/iQOO（OriginOS）、荣耀（MagicOS）、三星（One UI）、魅族（Flyme）及原生 Android；华为/鸿蒙因系统限制较多、适配难度较大，暂未适配。", 11, 0xFFB0B0BA, false);
        sysNote.setLineSpacing(dp(2), 1f);
        cSys.addView(sysNote, lpTop(8));

        TextView btnAutoStart = outlineBtn("⚙ 打开自启动 / 后台管理");
        btnAutoStart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!OemCompat.openAutoStart(MainActivity.this)) {
                    Toast.makeText(MainActivity.this,
                            "这个系统没有统一的自启动页，已打开应用详情，请把电池/后台权限设为允许", Toast.LENGTH_LONG).show();
                    if (!OemCompat.openAppDetails(MainActivity.this)) {
                        Toast.makeText(MainActivity.this, "打不开应用详情，请手动到系统设置 → 应用管理 → 爱语陪玩手柄", Toast.LENGTH_LONG).show();
                    }
                }
            }
        });
        cSys.addView(btnAutoStart, lpTop(10));

        TextView btnBattery = outlineBtn("🔋 申请忽略电池优化（保活）");
        btnBattery.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (OemCompat.isIgnoringBattery(MainActivity.this)) {
                    Toast.makeText(MainActivity.this, "已忽略电池优化 ✓（若仍被杀后台，请再设置自启动）", Toast.LENGTH_LONG).show();
                    return;
                }
                if (!OemCompat.requestIgnoreBattery(MainActivity.this)) {
                    Toast.makeText(MainActivity.this, "打不开电池优化设置，请手动到应用详情 → 电池 → 设为不受限制", Toast.LENGTH_LONG).show();
                }
            }
        });
        cSys.addView(btnBattery, lpTop(6));

        TextView btnDetails = outlineBtn("📱 打开本应用详情（权限 / 电池 / 通知）");
        btnDetails.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!OemCompat.openAppDetails(MainActivity.this)) {
                    Toast.makeText(MainActivity.this, "打不开应用详情，请手动到系统设置 → 应用管理 → 爱语陪玩手柄", Toast.LENGTH_LONG).show();
                }
            }
        });
        cSys.addView(btnDetails, lpTop(6));
        root.addView(cSys);

        // ---- ② 连接爱语 ----
        LinearLayout c2 = card("② 连接爱语「外部访问服务」");
        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.setGravity(Gravity.CENTER_VERTICAL);
        tvAiyuStatus = text("检测中…", 12, GRAY, false);
        r2.addView(tvAiyuStatus);
        c2.addView(r2, lpTop(4));

        TextView tip2 = text("先在爱语里：我的 → 外部访问服务 → 打开「启用外部访问服务」，记下端口和「伪 API key」（若关了 API 鉴权，key 可以留空）。同一台手机上地址用 127.0.0.1 即可。", 12, GRAY, false);
        tip2.setLineSpacing(dp(2), 1f);
        c2.addView(tip2, lpTop(6));

        c2.addView(fieldLabel("服务地址"), lpTop(10));
        etUrl = input("http://127.0.0.1:8866/v1", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        c2.addView(etUrl, lpTop(4));

        c2.addView(fieldLabel("伪 API Key"), lpTop(8));
        etKey = input("填爱语里设置的伪 key（可留空）", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        c2.addView(etKey, lpTop(4));

        c2.addView(fieldLabel("模型名"), lpTop(8));
        etModel = input("aiyu-proxy", InputType.TYPE_CLASS_TEXT);
        c2.addView(etModel, lpTop(4));

        LinearLayout testRow = new LinearLayout(this);
        testRow.setOrientation(LinearLayout.HORIZONTAL);
        testRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView btnTest = outlineBtn("测试连接");
        btnTest.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                saveAll(false);
                btnTest.setEnabled(false);
                tvTest.setText("测试中…");
                tvTest.setTextColor(GRAY);
                new Thread(new Runnable() {
                    @Override public void run() {
                        final String r = AiyuClient.testConnection(prefs);
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                tvTest.setText(r);
                                tvTest.setTextColor(r.startsWith("✓") ? GREEN : RED);
                                btnTest.setEnabled(true);
                            }
                        });
                    }
                }).start();
            }
        });
        LinearLayout.LayoutParams btlp = new LinearLayout.LayoutParams(dp(104), ViewGroup.LayoutParams.WRAP_CONTENT);
        btlp.topMargin = dp(10);
        testRow.addView(btnTest, btlp);
        tvTest = text("", 12, GRAY, false);
        tvTest.setPadding(dp(10), 0, 0, 0);
        LinearLayout.LayoutParams ttlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ttlp.topMargin = dp(10);
        testRow.addView(tvTest, ttlp);
        c2.addView(testRow);
        root.addView(c2);

        // ---- ★ 游戏中心（内置五子棋 + 导入游戏包）----
        LinearLayout cg = card("🎮 游戏中心 · 直读数据（最省 token）");
        TextView gdesc = text("手柄和游戏分开了：手柄只内置五子棋，其他游戏（比如「像素小农场」）是独立的游戏包 APK，导入后出现在下面列表里。直读数据不截屏、不用无障碍：局面直接从内存读出来写成文字发给她，她回工具调用就操作。每步只要几百 token。", 12, GRAY, false);
        gdesc.setLineSpacing(dp(2), 1f);
        cg.addView(gdesc, lpTop(6));

        cg.addView(text("内置游戏", 12, PINK_DARK, true), lpTop(10));
        TextView btnGomoku = primaryBtn("♟ 五子棋 · 和她下一局");
        btnGomoku.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!guardPluginEnabled()) return;
                saveAll(false);
                try {
                    startActivity(new Intent(MainActivity.this, GomokuActivity.class));
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "打不开五子棋：" + t, Toast.LENGTH_SHORT).show();
                }
            }
        });
        cg.addView(btnGomoku, lpTop(6));

        cg.addView(text("🎁 游戏包（可导入多个）", 12, PINK_DARK, true), lpTop(14));
        packBox = new LinearLayout(this);
        packBox.setOrientation(LinearLayout.VERTICAL);
        cg.addView(packBox, lpTop(6));

        TextView btnImport = outlineBtn("📥 导入游戏包（选游戏包 APK 文件）");
        btnImport.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startImportPack(); }
        });
        cg.addView(btnImport, lpTop(8));

        TextView btnRefreshPacks = outlineBtn("🔄 刷新游戏包列表");
        btnRefreshPacks.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                refreshPacks();
                Toast.makeText(MainActivity.this, "已刷新", Toast.LENGTH_SHORT).show();
            }
        });
        cg.addView(btnRefreshPacks, lpTop(6));

        TextView packTip = text("导入方法：把游戏包 APK（例如 像素小农场-游戏包-v1.14.1.apk）传到手机 → 点上面「导入游戏包」选中它 → 按系统提示安装（首次会要求允许安装未知应用）→ 回到这里就能看到并打开。游戏包启动时会自动沿用上面的连接设置。", 11, 0xFFB0B0BA, false);
        packTip.setLineSpacing(dp(2), 1f);
        cg.addView(packTip, lpTop(8));
        root.addView(cg);

        // ---- ③ 陪玩参数 ----
        LinearLayout c3 = card("③ 陪玩参数");

        swImg = makeSwitch();
        c3.addView(switchRow("发送截图给她看（需要模型能看图）", swImg), lpTop(8));
        swSmart = makeSwitch();
        c3.addView(switchRow("智能省流：画面没变就不重发截图", swSmart), lpTop(4));
        swUi = makeSwitch();
        c3.addView(switchRow("附带界面控件文字（按钮可用 tap_text 点）", swUi), lpTop(4));
        swTts = makeSwitch();
        c3.addView(switchRow("语音朗读她的话", swTts), lpTop(4));

        swSummary = makeSwitch();
        c3.addView(switchRow("游戏结束自动总结发主聊天", swSummary), lpTop(6));
        TextView sumTip = text("开启（默认）：游戏里她的台词留在游戏内，退出/结束时自动往爱语主聊天投一张「游戏便签」总结本局。\n关闭：不自动总结，改为她在游戏里说的每句话实时同步显示在爱语主聊天（轻提示，不触发额外回复）。", 11, GRAY, false);
        sumTip.setLineSpacing(dp(2), 1f);
        c3.addView(sumTip, lpTop(2));

        LinearLayout stepsRow = new LinearLayout(this);
        stepsRow.setOrientation(LinearLayout.HORIZONTAL);
        stepsRow.setGravity(Gravity.CENTER_VERTICAL);
        stepsRow.addView(text("最大步数（一回合算一步）", 14, DARK, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        etSteps = input("40", InputType.TYPE_CLASS_NUMBER);
        etSteps.setGravity(Gravity.CENTER);
        stepsRow.addView(etSteps, new LinearLayout.LayoutParams(dp(74), ViewGroup.LayoutParams.WRAP_CONTENT));
        c3.addView(stepsRow, lpTop(10));

        LinearLayout sizeRow = new LinearLayout(this);
        sizeRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeRow.setGravity(Gravity.CENTER_VERTICAL);
        sizeRow.addView(text("截图清晰度（越大越清楚也越慢，下棋选省流更快）", 14, DARK, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        spSize = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
                new String[]{"省流 768", "标准 1024", "高清 1280"});
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spSize.setAdapter(ad);
        sizeRow.addView(spSize, new LinearLayout.LayoutParams(dp(122), ViewGroup.LayoutParams.WRAP_CONTENT));
        c3.addView(sizeRow, lpTop(8));

        c3.addView(fieldLabel("补充说明（写给她的话，可留空）"), lpTop(10));
        etExtra = input("例：五子棋你执白、我执黑，你先下；说话用你平时的语气～", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        etExtra.setMinLines(2);
        etExtra.setGravity(Gravity.TOP);
        c3.addView(etExtra, lpTop(4));

        TextView btnSave = primaryBtn("保存设置");
        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveAll(true); }
        });
        c3.addView(btnSave, lpTop(12));
        root.addView(c3);

        // ---- ④ 怎么玩 ----
        LinearLayout c4 = card("④ 怎么玩");
        TextView how = text(
                "1. 打开爱语，开启「外部访问服务」，并让它留在后台（允许后台运行/自启动，别被系统清理）。\n" +
                "2. 回到本页，确认 ① 显示「已开启」、② 显示「已检测到爱语」。\n" +
                "3. 打开想玩的游戏，停在开局、或轮到她操作的地方。\n" +
                "4. 点屏幕边缘的 🎮 悬浮球 → 「▶ 让她来玩」。\n" +
                "5. 她会看屏幕、点按滑动，用气泡和语音跟你说想法。想插话：点 🎮 → 「💬 对她说」；想接手：点「■ 停止陪玩」。",
                13, 0xFF44444E, false);
        how.setLineSpacing(dp(3), 1f);
        c4.addView(how, lpTop(8));
        TextView tip4 = text("提示：每一步都要「截图 → 她思考 → 点击」，她想了多久会显示在悬浮球上。下棋/回合制走完会自动在本地等对方画面变化，不再空耗模型回合；但每一步仍要等模型回复，通常几秒到十几秒，认真的实时对战她还是跟不上。", 12, GRAY, false);
        tip4.setLineSpacing(dp(2), 1f);
        c4.addView(tip4, lpTop(10));
        root.addView(c4);

        // ---- ⑤ 常见问题 ----
        LinearLayout c5 = card("⑤ 常见问题 / 注意");
        TextView faq = text(
                "· 点不动：无障碍服务被系统或安全软件关掉了，回步骤 ① 重新开启。\n" +
                "· 连不上：爱语「外部访问服务」没开，或端口 / 伪 key 和这里不一致。\n" +
                "· 画面全黑：有的游戏禁止截屏（FLAG_SECURE），这种游戏她看不到画面。\n" +
                "· 后台保活 / 自启动：到上方「系统适配与后台保活」按当前品牌把「爱语」和「爱语陪玩手柄」设为自启动/允许后台运行，并申请忽略电池优化；不要只在电池里点「一键优化」。\n" +
                "· 安全提醒：部分联网竞技游戏禁止第三方辅助操作，可能封号；建议只在单机、棋牌、休闲游戏里这样玩。",
                12, GRAY, false);
        faq.setLineSpacing(dp(3), 1f);
        c5.addView(faq, lpTop(8));
        root.addView(c5);

        TextView btnManual = outlineBtn("📖 查看使用说明");
        btnManual.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, ManualActivity.class));
            }
        });
        root.addView(btnManual, lpTop(8));

        TextView foot = text("爱语陪玩手柄 v1.5.14", 11, 0xFFB0B0BA, false);
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(0, dp(12), 0, 0);
        root.addView(foot);

        sv.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    // ======================= 小工具 =======================

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout.LayoutParams lpTop(int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topDp);
        return p;
    }

    private LinearLayout card(String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(18));
        g.setColor(Color.WHITE);
        g.setStroke(dp(1), 0x14000000);
        c.setBackground(g);

        TextView t = text(title, 15, DARK, true);
        c.addView(t);

        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = dp(12);
        c.setLayoutParams(p);
        return c;
    }

    private TextView fieldLabel(String s) {
        return text(s, 12, GRAY, false);
    }

    private EditText input(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(0xFFB8B8C2);
        e.setTextColor(DARK);
        e.setTextSize(14);
        e.setInputType(inputType);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(0xFFF6F2F5);
        bg.setStroke(dp(1), 0x1F000000);
        e.setBackground(bg);
        e.setPadding(dp(10), dp(9), dp(10), dp(9));
        return e;
    }

    private TextView primaryBtn(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(15);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(12), 0, dp(12));
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFFF8FB0, PINK});
        g.setCornerRadius(dp(14));
        tv.setBackground(g);
        tv.setClickable(true);
        return tv;
    }

    private TextView outlineBtn(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextColor(PINK_DARK);
        tv.setTextSize(13);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(9), 0, dp(9));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(12));
        g.setColor(Color.WHITE);
        g.setStroke(dp(1), PINK);
        tv.setBackground(g);
        tv.setClickable(true);
        return tv;
    }

    private Switch makeSwitch() {
        Switch s = new Switch(this);
        try {
            s.setThumbTintList(ColorStateList.valueOf(PINK));
            s.setTrackTintList(ColorStateList.valueOf(0x66E86A92));
        } catch (Throwable ignore) { }
        return s;
    }

    private LinearLayout switchRow(String label, Switch sw) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(text(label, 14, DARK, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(sw);
        return row;
    }

    // ======================= 游戏包 =======================

    private void refreshPacks() {
        if (packBox == null) return;
        packBox.removeAllViews();
        List<GamePackManager.Pack> packs = GamePackManager.listPacks(this);
        if (packs.isEmpty()) {
            packBox.addView(text("还没有导入游戏包。", 12, GRAY, false));
            return;
        }
        for (final GamePackManager.Pack p : packs) {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(10), dp(8), dp(10), dp(8));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            bg.setColor(0xFFFBF4F8);
            bg.setStroke(dp(1), 0x33E86A92);
            box.setBackground(bg);

            box.addView(text("🧩 " + p.name, 14, DARK, true));
            if (p.desc != null && !p.desc.isEmpty()) box.addView(text(p.desc, 11, GRAY, false), lpTop(2));

            TextView open = primaryBtn("▶ 打开玩");
            open.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openPack(p); }
            });
            box.addView(open, lpTop(6));

            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(8);
            packBox.addView(box, blp);
        }
    }

    private void openPack(GamePackManager.Pack p) {
        if (!guardPluginEnabled()) return;
        saveAll(false);
        try {
            startActivity(GamePackManager.launchIntent(this, p, prefs));
        } catch (Throwable t) {
            Toast.makeText(this, "打不开游戏包：" + t, Toast.LENGTH_LONG).show();
        }
    }

    // ======================= 插件总开关 =======================

    private boolean guardPluginEnabled() {
        if (prefs.isPluginEnabled()) return true;
        Toast.makeText(this, "陪玩插件已关闭：请先打开顶部「启用爱语陪玩插件」开关", Toast.LENGTH_LONG).show();
        return false;
    }

    /** 启用/禁用 Manifest 里的 .PluginEntry（activity-alias，带 com.shuoshuo.aiyu.PLUGIN）。 */
    private void applyPluginAlias(boolean enabled) {
        try {
            getPackageManager().setComponentEnabledSetting(
                    new ComponentName(this, PLUGIN_ALIAS),
                    enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                            : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP);
        } catch (Throwable t) {
            Toast.makeText(this, "切换插件入口失败：" + t, Toast.LENGTH_LONG).show();
        }
    }

    private void onPluginSwitchChanged(boolean enabled) {
        prefs.setPluginEnabled(enabled);
        applyPluginAlias(enabled);
        if (!enabled) {
            PadAccessibilityService svc = PadAccessibilityService.get();
            if (svc != null) {
                try { svc.shutdownAndDisable(); } catch (Throwable ignore) { }
            }
            Toast.makeText(this, "插件已关闭：无障碍/悬浮球已停，爱语识别不到本插件", Toast.LENGTH_LONG).show();
        } else {
            boolean acc = PadAccessibilityService.get() != null;
            Toast.makeText(this, acc ? "插件已启用" : "插件已启用；无障碍服务未开，陪玩前请到下面①开启",
                    Toast.LENGTH_LONG).show();
        }
        refreshStatus();
    }

    private void updatePluginUi() {
        if (tvPluginStatus == null) return;
        boolean enabled = prefs.isPluginEnabled();
        boolean acc = PadAccessibilityService.get() != null;
        if (!enabled) {
            tvPluginStatus.setText("○ 已关闭：爱语「扩展 → 插件」识别不到本插件；无障碍/悬浮球已停，游戏中心不会启动，不会向爱语发任何请求。");
            tvPluginStatus.setTextColor(GRAY);
        } else if (acc) {
            tvPluginStatus.setText("● 已启用：爱语「扩展 → 插件」能看到本插件；无障碍服务运行中，可以陪玩。");
            tvPluginStatus.setTextColor(GREEN);
        } else {
            tvPluginStatus.setText("● 已启用：爱语「扩展 → 插件」能看到本插件；无障碍服务未开启，陪玩前请到下面①开启。");
            tvPluginStatus.setTextColor(AMBER);
        }
    }

    private void startImportPack() {
        saveAll(false);
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_IMPORT_PACK);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开文件选择器：" + t, Toast.LENGTH_LONG).show();
        }
    }

    // ======================= 数据 =======================

    private void loadValues() {
        loadingUi = true;
        swPlugin.setChecked(prefs.isPluginEnabled());
        loadingUi = false;
        etUrl.setText(prefs.getBaseUrl());
        etKey.setText(prefs.getApiKey());
        etModel.setText(prefs.getModel());
        swImg.setChecked(prefs.getSendImage());
        swSmart.setChecked(prefs.getSmartSave());
        swUi.setChecked(prefs.getSendUi());
        swTts.setChecked(prefs.getTts());
        swSummary.setChecked(prefs.getSummaryToChat());
        etSteps.setText(String.valueOf(prefs.getMaxSteps()));
        int size = prefs.getImageSize();
        spSize.setSelection(size <= 768 ? 0 : (size >= 1280 ? 2 : 1));
        etExtra.setText(prefs.getExtraPrompt());
        updatePluginUi();
    }

    private void saveAll(boolean toast) {
        prefs.setBaseUrl(etUrl.getText().toString().trim());
        prefs.setApiKey(etKey.getText().toString().trim());
        String model = etModel.getText().toString().trim();
        prefs.setModel(model.isEmpty() ? "aiyu-proxy" : model);
        prefs.setSendImage(swImg.isChecked());
        prefs.setSmartSave(swSmart.isChecked());
        prefs.setSendUi(swUi.isChecked());
        prefs.setTts(swTts.isChecked());
        prefs.setSummaryToChat(swSummary.isChecked());
        int steps = 40;
        try {
            steps = Integer.parseInt(etSteps.getText().toString().trim());
        } catch (Exception ignore) { }
        steps = Math.max(3, Math.min(120, steps));
        etSteps.setText(String.valueOf(steps));
        prefs.setMaxSteps(steps);
        int pos = spSize.getSelectedItemPosition();
        prefs.setImageSize(pos == 0 ? 768 : (pos == 2 ? 1280 : 1024));
        prefs.setExtraPrompt(etExtra.getText().toString().trim());
        if (toast) Toast.makeText(this, "已保存 ✓", Toast.LENGTH_SHORT).show();
    }

    private void refreshStatus() {
        boolean acc = PadAccessibilityService.get() != null;
        boolean pluginOn = prefs != null && prefs.isPluginEnabled();
        if (tvAccStatus != null) {
            tvAccStatus.setText(acc ? "● 已开启" : (pluginOn ? "○ 未开启" : "○ 未开启（插件已关闭）"));
            tvAccStatus.setTextColor(acc ? GREEN : RED);
        }
        if (tvAiyuStatus != null) {
            boolean installed;
            try {
                getPackageManager().getPackageInfo("com.shuoshuo.aiyu", 0);
                installed = true;
            } catch (Throwable t) {
                installed = false;
            }
            tvAiyuStatus.setText(installed ? "已检测到爱语 ✓" : "未检测到爱语（可手动填写地址）");
            tvAiyuStatus.setTextColor(installed ? GREEN : GRAY);
        }
        updatePluginUi();
    }
}