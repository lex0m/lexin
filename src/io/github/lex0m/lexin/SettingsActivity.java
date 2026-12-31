package io.github.lex0m.lexin;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Map;

/**
 * 模块自己的设置页（跑在模块进程里）。
 *
 * 主入口其实是微信里的隐藏长按（见 Settings），这一页是给「从外部打开」准备的，
 * 版式与面板保持一致：渐变标题卡 → 每日一言 → 交流群 → 适配状态 → 功能分组。
 */
public class SettingsActivity extends Activity {

    private static final String GROUP_ID = "186737276";

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (!Ui.launchedByTrusted(this)) { finish(); return; }   // 第三方拉不开
        Ui.noForceDark(this);          // 深色模式下别把系统强转（配色由 Ui.theme 自己给）
        Ui.theme(this);                // v1.7.27：深色系统下用深色一套，不再是发光白板
        Ui.windowBackground(this, Ui.BG);
        Ui.edgeToEdge(this);           // v1.7.31：Android 15+ 强制 edge-to-edge，insets 交给根布局
        try {
            Env.init(getApplicationContext());
        } catch (Throwable ignored) {
            // 探测失败按默认值
        }
        Prefs.init(getApplicationContext());
        // v1.7.27：权限只能由 Activity 申请（面板跑在微信进程，用微信身份申请是错的）。
        // 通知（33+）与存储（≤28）以前全项目 0 处申请 —— 用户装了就直接处于"没权限"状态。
        askPermissions();
        try {
            WorkDirWatcher.schedule(this);      // 信箱兜底扫描（JobScheduler，15 分钟一次）
        } catch (Throwable ignored) {
            // 排不上就算了
        }
        Disclaimer.gate(this, new Runnable() {
            @Override
            public void run() {
                build();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!isFinishing() && Ui.launchedByTrusted(this)) WorkService.kick(this);
    }

    private static final int REQ_PERM = 0x4C47;

    /**
     * 申请运行期权限（v1.7.27）。
     *
     * 只申请真的会用到的两条：
     *   · POST_NOTIFICATIONS（33+）：转码完成通知、常驻监听通知；
     *   · WRITE_EXTERNAL_STORAGE（≤28）：Android 9 上直接读写公共 Download。
     * 同一次安装只自动弹一次，之后靠设置页里的显式入口，避免每次进来都糊一脸。
     */
    private void askPermissions() {
        try {
            java.util.List<String> want = new java.util.ArrayList<>();
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(
                    "android.permission.POST_NOTIFICATIONS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                want.add("android.permission.POST_NOTIFICATIONS");
            }
            if (Build.VERSION.SDK_INT <= 28 && checkSelfPermission(
                    "android.permission.WRITE_EXTERNAL_STORAGE")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                want.add("android.permission.WRITE_EXTERNAL_STORAGE");
            }
            if (want.isEmpty()) return;
            if (Storage.on("perm_asked", false)) return;
            Storage.setLocal("perm_asked", true);
            requestPermissions(want.toArray(new String[0]), REQ_PERM);
        } catch (Throwable ignored) {
            // 申请不出去不影响任何功能
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] granted) {
        super.onRequestPermissionsResult(req, perms, granted);
        if (req != REQ_PERM) return;
        try {
            Env.invalidate();
            Env.init(getApplicationContext());
        } catch (Throwable ignored) {
            // 重新探测失败按旧结论
        }
    }

    private void build() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        scroll.setFillViewport(true);

        LinearLayout root = Ui.page(this);
        scroll.addView(root);

        root.addView(Ui.hero(this, "乐信", "欢迎使用乐信 · 微信界面美化 · 本地功能增强",
                "v" + version(), WxAccount.avatar(this), WxAccount.nickname(this)));

        LinearLayout quote = Ui.card(this);
        Ui.section(this, quote, "每日一言", Ui.GOLD);
        final TextView qText = new TextView(this);
        qText.setText("正在获取今天的句子…");
        qText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f);
        qText.setTextColor(Ui.TEXT);
        qText.setPadding(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 2));
        quote.addView(qText);
        final TextView qFrom = new TextView(this);
        qFrom.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f);
        qFrom.setTextColor(Ui.SUB);
        qFrom.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 12));
        quote.addView(qFrom);
        root.addView(quote);

        LinearLayout panelCard = Ui.card(this);
        Ui.section(this, panelCard, "微信悬浮面板", Ui.ACCENT);
        Ui.actionRow(this, panelCard, "打开微信面板", "点一下 → 切回微信自动弹出",
                Ui.ACCENT, new Runnable() {
                    @Override
                    public void run() {
                        openPanel();
                    }
                });
        Ui.infoRow(this, panelCard, "微信：我 → 设置 → 更多 → 关怀模式 → 长按「开启」", Ui.SUB);
        // v1.7.27：这一页的开关只写模块自己的配置，要真正作用到微信还得靠广播送达。
        // 以前不说明，用户在设置页里打开、回微信发现没变化，就会认为"开关是假的"。
        if (Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) {
            Ui.actionRow(this, panelCard, "授予「所有文件访问」",
                    "信箱模式（语音导出兜底）需要它", Ui.WARN, new Runnable() {
                        @Override
                        public void run() {
                            WorkDirWatcher.requestAllFiles(SettingsActivity.this);
                        }
                    });
        }
        Ui.infoRow(this, panelCard,
                "本页的开关写入乐信配置，微信收到后生效。"
                        + (Env.broadcastHostile()
                        ? "这台手机的系统中转可能拦截，改完请用上面的「打开微信面板」在微信里再确认一次。"
                        : "如果微信里没变化，点上面的「打开微信面板」进去看当前状态。"), Ui.SUB);
        root.addView(panelCard);

        DailyQuote.load(this, new DailyQuote.Cb() {
            @Override
            public void on(String text, String from, boolean fresh) {
                qText.setText("\u201C" + text + "\u201D");
                qFrom.setText("—— " + from + (fresh ? "" : "（本地）"));
            }
        });

        LinearLayout group = Ui.card(this);
        Ui.section(this, group, "交流群", Ui.ACCENT);
        Ui.infoRow(this, group, "欢迎加入交流群讨论（群号：" + GROUP_ID + "）", Ui.ACCENT);
        root.addView(group);

        LinearLayout g1 = Ui.card(this);
        Ui.section(this, g1, "聊天行为", Ui.C_CHAT);
        sw(g1, Prefs.K_RECALL, "消息防撤回", "撤回后气泡旁标注");
        sw(g1, Prefs.K_MOMENTS, "朋友圈保留", "删除的评论/动态留副本");
        sw(g1, Prefs.K_ADS, "屏蔽广告位", "开屏 · 小程序 · 朋友圈");
        root.addView(g1);

        LinearLayout g2 = Ui.card(this);
        Ui.section(this, g2, "本地限制与媒体", Ui.C_LOCAL);
        sw(g2, Prefs.K_LIMITS, "放宽本地限制", "表情包 · 多选 · 状态字数");
        sw(g2, Prefs.K_MEDIA, "自动查看原图", "每张图首次打开时切原图");
        sw(g2, Prefs.K_DICE, "骰子点数自选", "长按骰子指定点数");
        sw(g2, Prefs.K_FIST, "猜拳结果自选", "长按猜拳指定出拳");
        root.addView(g2);

        LinearLayout g5 = Ui.card(this);
        Ui.section(this, g5, "转发增强", Ui.C_CHAT);
        sw(g5, Prefs.K_FWD_MENU, "长按菜单加转发入口", "多一项「转发（乐信）」");
        sw(g5, Prefs.K_FWD_SELECT, "解除多选上限", "多选消息不限数量");
        root.addView(g5);

        LinearLayout g6 = Ui.card(this);
        Ui.section(this, g6, "语音 · 底栏 · 标签", Ui.C_PLAY);
        sw(g6, Prefs.K_VOICE_TEXT, "自动语音转文字", "收到语音自动转");
        sw(g6, Prefs.K_FLOAT_FOOTER, "悬浮聊天底栏", "输入栏悬浮卡片");
        sw(g6, Prefs.K_HOME_FLOAT_TAB, "主页悬浮底栏", "主页底栏悬浮卡片");
        sw(g6, Prefs.K_BATCH_LABEL, "批量分类标签", "多好友批量打标签");
        root.addView(g6);

        LinearLayout g4 = Ui.card(this);
        Ui.section(this, g4, "系统与隐私", Ui.C_LOCAL);
        sw(g4, Prefs.K_SCAN, "解除扫码限制", "相册/长按图片可识别");
        sw(g4, Steps.K_ON, "运动步数修改", "当前：" + Steps.label());
        Ui.actionRow(this, g4, "诊断日志",
                (Storage.diag() ? "已开启" : "已关闭") + "（改完要重进微信才生效）",
                Ui.OK, new Runnable() {
                    @Override
                    public void run() {
                        boolean on = !Storage.diag();
                        Storage.setOn(Storage.K_DIAG, on);
                        Log.setRuntime(on);
                        toast(on ? "诊断日志已打开" : "诊断日志已关闭");
                    }
                });
        Ui.actionRow(this, g4, "一键诊断导出",
                "→ Download/乐信/诊断/", Ui.OK, new Runnable() {
                    @Override
                    public void run() {
                        toast("正在打包诊断信息…");
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                final String where = Diagnosis.export(SettingsActivity.this);
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        toast(where == null
                                                ? "导出失败（权限或磁盘问题）"
                                                : "已导出：" + where);
                                    }
                                });
                            }
                        }, "lexin-diag").start();
                    }
                });
        root.addView(g4);

        LinearLayout g3 = Ui.card(this);
        Ui.section(this, g3, "界面美化", Ui.C_SKIN);
        Ui.actionRow(this, g3, "主题与背景", "透明度、裁剪、圆角、模糊（独立界面）",
                Ui.C_SKIN, new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Intent i = new Intent();
                            i.setClassName(Veil.PKG, Veil.ACT_THEME);
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(i);
                        } catch (Throwable ignored) {
                            // 界面不可用
                        }
                    }
                });
        root.addView(g3);

        LinearLayout st = Ui.card(this);
        Ui.section(this, st, "适配状态", Ui.OK);
        // 跨进程：面板在模块 App 进程里，Status 是微信进程的内存 Map。
        // 读微信进程推上来的快照（带版本/时间头），不再只读一个布尔。
        String pushed = BgProvider.readStatus(this);
        Map<String, Status.S> rows = Status.parse(pushed);
        if (rows.isEmpty()) {
            Map<String, Boolean> local = Status.all();
            for (Map.Entry<String, Boolean> e : local.entrySet()) {
                Status.S s = new Status.S();
                s.armed = e.getValue() ? 1 : 0;
                s.state = e.getValue() ? Status.ARMED : Status.NONE;
                rows.put(e.getKey(), s);
            }
        }
        if (rows.isEmpty()) {
            Ui.infoRow(this, st, "还没有状态：进微信一次让它装上，然后回这里看。", Ui.SUB);
        } else {
            // 头部：先告诉用户这是「什么时候、哪个微信版本」的快照 ——
            // 没有这一行，旧快照会被当成"刚刚成功"（v1.5 最大的误判来源）。
            String ts = Status.headField(pushed, "ts");
            String wx = Status.headField(pushed, "wx");
            String v = Status.headField(pushed, "v");
            boolean stale = false;
            long ageMin = -1;
            try {
                if (ts != null) {
                    ageMin = (System.currentTimeMillis() - Long.parseLong(ts)) / 60000L;
                    stale = ageMin > 10;
                }
            } catch (Throwable ignored) {
                // 时间戳坏了就只显示版本
            }
            StringBuilder head = new StringBuilder();
            if (wx != null && !wx.isEmpty()) head.append("微信 ").append(wx);
            if (ageMin >= 0) {
                if (head.length() > 0) head.append(" · ");
                head.append(ageMin <= 0 ? "刚刚" : ageMin + " 分钟前");
            }
            if (v != null && !v.isEmpty()) {
                if (head.length() > 0) head.append(" · ");
                head.append("模块 ").append(v);
            }
            if (head.length() > 0) {
                Ui.infoRow(this, st, head.toString()
                        + (stale ? "（旧快照，可能不是本次启动）" : ""), stale ? Ui.WARN : Ui.SUB);
            }
            for (Map.Entry<String, Status.S> e : rows.entrySet()) {
                Status.S s = e.getValue();
                boolean good = s.state == Status.HIT;
                String detail;
                if (s.state == Status.HIT) {
                    detail = "已命中 " + s.hits + " 次";
                    try {
                        if (s.last > 0) {
                            long m = (System.currentTimeMillis() - s.last) / 60000L;
                            detail += m <= 0 ? "（刚刚）" : "（" + m + " 分钟前）";
                        }
                    } catch (Throwable ignored) {
                        // 时间坏了就不显示
                    }
                } else if (s.state == Status.ARMED) {
                    detail = "已挂载 " + s.armed + " 处，未命中";
                } else {
                    detail = "未适配（自动跳过）";
                }
                if (s.note != null && !s.note.isEmpty()) detail += " · " + s.note;
                st.addView(Ui.statusLine(this, good, e.getKey(), detail));
            }
        }
        root.addView(st);

        root.addView(Ui.note(this, "仅供个人学习研究，禁止在国内网络平台传播或售卖。"));

        setContentView(scroll);
    }

    private void sw(LinearLayout card, String key, String label, String desc) {
        final String k = key;
        Ui.switchRow(this, card, label, desc, Prefs.on(k, Prefs.def(k)), Ui.C_CHAT, new Ui.Toggle() {
            @Override
            public void on(boolean value) {
                Prefs.setOn(k, value);
                // 写后回读：写不进镜像时明确说出来，而不是让用户以为已经生效
                boolean stuck = Storage.verify(k, value);
                if (!stuck) toast("配置没落盘（等模块确认）");
            }
        });
    }

    /** 让微信进程把悬浮面板打开（发广播过去，切回微信就能看到）。 */
    private void openPanel() {
        try {
            android.content.Intent i = new android.content.Intent(Bridge.ACTION);
                i.setPackage(Veil.HOST);
            long stamp = System.currentTimeMillis();
            i.putExtra("open_from", stamp);
            i.putExtra(Sig.EXTRA, Sig.of(Bridge.ACTION + "|" + stamp));
            sendBroadcast(i);
            toast("已发送，切回微信即可看到面板");
        } catch (Throwable t) {
            toast("发送失败：请从微信里长按关怀模式「开启」进入");
        }
    }

    private void toast(String s) {
        try {
            android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
            // 忽略
        }
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return Features.MODULE_VERSION;
        }
    }
}
