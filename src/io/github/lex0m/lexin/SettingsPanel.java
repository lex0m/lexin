package io.github.lex0m.lexin;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Map;

/**
 * 设置面板：跑在宿主进程内的全屏对话框（跨进程读写配置在 Android 15 上走不通）。
 *
 * 版式：渐变标题卡 → 每日一言 → 交流群 → 适配状态 → 各功能分组卡片。
 * 全部用代码画，配色和圆角统一走 Ui。
 */
final class SettingsPanel {

    private static final String T = "svc-ui: ";
    private static final String GROUP_ID = "186737276";
    /** 适配状态卡是收起还是展开（默认收起：那一块 20 行，展开会顶掉两屏开关）。 */
    static final String K_UI_STATUS_OPEN = "ui_st_open";
    /** 兼容性卡是否展开（v1.7.27，同样只写本侧，不唤醒模块进程）。 */
    static final String K_UI_ENV_OPEN = "ui_env_open";

    private static volatile boolean showing = false;
    private static volatile Dialog current;
    /** 上次关面板时的滚动位置：重开时恢复，避免"改一项就跳回顶部"。 */
    private static volatile int lastScrollY = 0;

    static boolean isShowing() {
        return showing;
    }

    static void show(final Activity host) {
        if (host == null) return;
        if (showing) {
            // 标志位卡住（面板被系统收掉、页面被杀）会让入口"点了没反应"，所以自检一次
            Dialog d = current;
            if (d != null && d.isShowing()) return;
            showing = false;
        }
        try {
            Prefs.init(host);
        } catch (Throwable ignored) {
            // 读不到配置也照样把面板打开
        }
        // 首次打开：强制看完免责声明与传播限制（读过就不再出现）
        Disclaimer.gate(host, new Runnable() {
            @Override
            public void run() {
                try {
                    log("gate passed, building panel");
                    build(host);
                    log("panel built, showing=" + showing);
                } catch (Throwable t) {
                    showing = false;
                    String why = "panel failed: " + t.getClass().getSimpleName()
                            + " " + t.getMessage();
                    Storage.diag(why);
                    log(why);
                    // v1.7.26：失败必须让用户看见，否则就是"入口点了没反应"
                    toast(host, "面板打开失败：" + t.getClass().getSimpleName()
                            + "（可先重启微信再试）");
                }
            }
        });
    }

    static void close() {
        try {
            Dialog d = current;
            if (d != null) d.dismiss();
        } catch (Throwable ignored) {
            // 忽略
        }
        showing = false;
        Beautify.setPanelOpen(false);
    }

    private static void build(final Activity host) {
        showing = true;
        // v1.7.27：按系统深浅色切一套配色。以前只有"禁止系统强转"，深色系统下永远是一块发光白板。
        Ui.theme(host);
        // v1.7.10：面板开着的时候，卡片图一律不铺（面板里的对话框行也是 RecyclerView，
        // 85% 屏宽，图打底会让「裁剪区域」这类选项看不清）。关掉面板立刻恢复。
        Beautify.setPanelOpen(true);

        final Dialog d = new Dialog(host,
                android.R.style.Theme_DeviceDefault_Light_NoActionBar);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        if (w != null) {
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.setBackgroundDrawable(Ui.pageBg(host));
            Ui.noForceDark(w);          // 深色模式下别把浅色面板强制反转
            Ui.edgeToEdge(w);           // v1.7.31：面板全屏 dialog 也按真实 insets 让开系统栏
        }

        ScrollView scroll = new ScrollView(host);
        scroll.setBackground(Ui.pageBg(host));
        scroll.setFillViewport(true);

        LinearLayout root = Ui.page(host);
        scroll.addView(root);

        // ── 顶栏 ──
        LinearLayout hero = Ui.hero(host, "乐信",
                "欢迎使用乐信 · " + Anchors.summary(), "v" + version(host),
                WxAccount.avatar(host), WxAccount.nickname(host),
                new Runnable() {
                    @Override
                    public void run() {
                        close();
                    }
                });
        root.addView(hero);

        // ── 搜索（v1.7.27）──
        // 40+ 行只能滚是上一轮明确列出的短板。搜索框放在标题卡下面：不占一屏、随时可用，
        // 过滤只动可见性，不重建任何行（重建会丢掉开关的本地状态与滚动位置）。
        LinearLayout searchCard = Ui.card(host);
        final android.widget.EditText search = new android.widget.EditText(host);
        search.setHint("搜索设置项：防撤回 / 原图 / 步数 / 透明…");
        search.setSingleLine(true);
        search.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f);
        search.setTextColor(Ui.TEXT);
        search.setHintTextColor(Ui.SUB);
        search.setBackground(null);
        int sp = Ui.dp(host, 14);
        search.setPadding(sp, Ui.dp(host, 4), sp, Ui.dp(host, 4));
        searchCard.addView(search);
        root.addView(searchCard);

        // ── 每日一言 ──
        LinearLayout quote = Ui.card(host);
        Ui.section(host, quote, "每日一言", Ui.GOLD);
        final TextView qText = new TextView(host);
        qText.setText("正在获取今天的句子…");
        qText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f);
        qText.setTextColor(Ui.TEXT);
        qText.setLineSpacing(Ui.dp(host, 4), 1.08f);
        qText.setPadding(Ui.dp(host, 14), Ui.dp(host, 4), Ui.dp(host, 14), Ui.dp(host, 2));
        quote.addView(qText);
        final TextView qFrom = new TextView(host);
        qFrom.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f);
        qFrom.setTextColor(Ui.SUB);
        qFrom.setPadding(Ui.dp(host, 14), 0, Ui.dp(host, 14), Ui.dp(host, 12));
        quote.addView(qFrom);
        root.addView(quote);
        DailyQuote.load(host, new DailyQuote.Cb() {
            @Override
            public void on(final String text, final String from, boolean fresh) {
                try {
                    qText.setText("\u201C" + text + "\u201D");
                    qFrom.setText("—— " + from + (fresh ? "" : "（本地）"));
                } catch (Throwable ignored) {
                    // 界面没了就算了
                }
            }
        });

        // ── 交流群 ──
        LinearLayout group = Ui.card(host);
        Ui.section(host, group, "交流群", Ui.ACCENT);
        final TextView g = new TextView(host);
        g.setText("欢迎加入交流群讨论（群号：" + GROUP_ID + "）");
        g.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f);
        g.setTextColor(Ui.ACCENT);
        g.getPaint().setFakeBoldText(true);
        g.setPadding(Ui.dp(host, 14), Ui.dp(host, 4), Ui.dp(host, 14), Ui.dp(host, 4));
        g.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) host.getSystemService(
                                    Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("群号", GROUP_ID));
                    toast(host, "群号已复制：" + GROUP_ID);
                } catch (Throwable ignored) {
                    toast(host, "群号：" + GROUP_ID);
                }
            }
        });
        group.addView(g);
        root.addView(group);

        // ── 适配状态（v1.7 三态，v1.7.24 可折叠） ──
        LinearLayout st = Ui.card(host);
        // v1.7.8：微信版本 vs 锚点表覆盖。装了新版微信后，用户只会看到一堆红项，
        // 然后以为"模块坏了"——这里先把真正的原因说在前面。
        // v1.7.9：升级成「兼容性结论」——版本不在表里只是其中一条依据，
        // 主判据改成"未适配功能占比"（借 wcx VersionCompat 的分档思路，不按版本号一刀切）。
        String compTip = compatNote(host);
        // v1.6：微信内面板能看到真实命中数（同一进程），不再只报"已生效"
        // v1.7：把「已就位但还没触发」从"未命中（红）"里拆出来单独着色。
        //       真机 2026-11-16：18 项里 16 项红，其实 14 项只是没碰到触发操作，
        //       用户看到的是"整个模块坏了"。现在：绿=真命中、蓝=等触发、红=未适配。
        int nHit = 0, nReady = 0, nNone = 0;
        for (Probe.Row r : Probe.all().values()) {
            if (r.state() == Status.HIT) nHit++;
            else if (r.state() == Status.ARMED) nReady++;
            else nNone++;
        }
        String stSummary = "命中 " + nHit + " · 等触发 " + nReady + " · 未适配 " + nNone
                + (Storage.confident() ? "" : " · 配置未连上");
        // v1.7.24：这一块 20 行文字把面板前两屏全占了，改成可折叠，状态记进配置。
        LinearLayout stBody = Ui.collapsible(host, st, "当前微信适配状态", stSummary, Ui.OK,
                Storage.on(K_UI_STATUS_OPEN, false), new Ui.Fold() {
                    @Override
                    public void on(boolean open) {
                        // 只改本侧：折叠状态不需要唤醒模块进程
                        Storage.setLocal(K_UI_STATUS_OPEN, open);
                    }
                });
        if (compTip != null) Ui.infoRow(host, stBody, compTip, Ui.WARN);
        Ui.infoRow(host, stBody, "绿=已命中 · 蓝=等触发 · 红=未适配"
                + (nReady > 0 ? "（蓝项做一次对应操作就会变绿）" : ""), Ui.SUB);

        for (Map.Entry<String, Probe.Row> e : Probe.all().entrySet()) {
            Probe.Row r = e.getValue();
            int color;
            String detail;
            if (r.state() == Status.HIT) {
                color = Ui.OK;
                detail = "已命中 " + r.hits + " 次";
                if (r.last > 0) {
                    long m = (System.currentTimeMillis() - r.last) / 60000L;
                    detail += m <= 0 ? "（刚刚）" : "（" + m + " 分钟前）";
                }
            } else if (r.state() == Status.ARMED) {
                color = Ui.READY;
                // 说清楚"还差什么"：没这句，蓝色和红色在用户眼里没区别
                String how = Triggers.of(e.getKey());
                detail = "已就位（" + r.armed + " 处 hook）"
                        + (how == null ? " · 等操作触发" : " · " + how);
            } else {
                color = Ui.WARN;
                detail = "未适配（当前微信版本自动跳过）";
            }
            if (r.note != null && !r.note.isEmpty()) detail += " · " + r.note;
            stBody.addView(Ui.statusLine(host, color, e.getKey(), detail));
        }
        // actionRow 内部已经把这一行加进卡片了，这里不要再 addView 一次
        Ui.actionRow(host, st, "独立设置页",
                "打开乐信自己的设置页（不依赖微信）", Ui.OK, new Runnable() {
                    @Override
                    public void run() {
                        try {
                            android.content.Intent i = new android.content.Intent();
                            i.setClassName(Veil.PKG, Veil.ACT_SETTINGS);
                            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                            host.startActivity(i);
                        } catch (Throwable ignored) {
                            toast(host, "打不开，试试从 LSPosed 启动");
                        }
                    }
                });
        Ui.actionRow(host, st, "重新自动适配", "清缓存重扫", Ui.OK, new Runnable() {
                    @Override
                    public void run() {
                        Anchors.forget();
                        AutoScan.schedule();
                        toast(host, "已开始重新适配，稍后重启微信生效");
                    }
                });
        // 现场排查用：资源走哪条路 + 锚点表版本 + 诊断日志开关（日志默认关，发布版一个字不写）
        // v1.7：乐信工作目录（语音 MP3 / 背景图 / 诊断都收在这一个根目录下）
        // 面板跑在微信进程，读不到模块私有目录的 index.tsv，所以这里只给路径 + 一键复制；
        // 真实文件列表在独立设置页（那边是模块自己的进程）。
        Ui.actionRow(host, st, "乐信工作目录",
                "Download/乐信/（点击复制）", Ui.OK, new Runnable() {
                    @Override
                    public void run() {
                        try {
                            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                    host.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                            cm.setPrimaryClip(android.content.ClipData.newPlainText(
                                    "lexin", "Download/乐信/"));
                            toast(host, "路径已复制：Download/乐信/");
                        } catch (Throwable t) {
                            toast(host, "复制失败：" + t.getClass().getSimpleName());
                        }
                    }
                });
        Ui.actionRow(host, st, "诊断日志",
                (Log.runtimeOn() ? "已开启" : "已关闭") + "（点击切换）", Ui.OK, new Runnable() {
                    @Override
                    public void run() {
                        boolean on = !Log.runtimeOn();
                        Log.setRuntime(on);
                        Storage.setOn(Storage.K_DIAG, on);      // 持久化：重启微信后仍记得
                        toast(host, on
                                ? "诊断日志已打开：复现一次问题，然后把 LSPosed 的日志导出"
                                : "诊断日志已关闭");
                        close();
                        show(host);
                    }
                });
        // v1.7.11：一键诊断导出。面板跑在微信进程，Status/日志环都在这一侧，导出的现场最全。
        Ui.actionRow(host, st, "一键诊断导出",
                "→ Download/乐信/诊断/", Ui.OK,
                new Runnable() {
                    @Override
                    public void run() {
                        toast(host, "正在打包诊断信息…");
                        Veil.thread(new Runnable() {
                            @Override
                            public void run() {
                                final String where = Diagnosis.export(host);
                                new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            if (where == null) {
                                                toast(host, "导出失败（诊断日志里会有原因）");
                                            } else {
                                                android.content.ClipboardManager cm =
                                                        (android.content.ClipboardManager)
                                                                host.getSystemService(
                                                                        android.content.Context.CLIPBOARD_SERVICE);
                                                cm.setPrimaryClip(android.content.ClipData
                                                        .newPlainText("lexin", where));
                                                toast(host, "已导出：" + where + "（路径已复制）");
                                            }
                                        } catch (Throwable ignored) {
                                            // 复制失败不影响导出
                                        }
                                    }
                                });
                            }
                        }).start();   // v1.7.32：以前漏了 start()，只弹 toast 实际没起线程
                    }
                });
        root.addView(st);

        // ── 兼容性（v1.7.27）──
        // 回答一个换设备后最先要问的问题：这台机器上哪些路径能用、哪些被系统限制。
        // 内容全部来自 Env（系统/ROM/ABI/框架/内嵌/多用户/屏幕/权限），不是免责声明。
        LinearLayout envCard = Ui.card(host);
        LinearLayout envBody = Ui.collapsible(host, envCard, "兼容性", Env.summary(), Ui.READY,
                Storage.on(K_UI_ENV_OPEN, false), new Ui.Fold() {
                    @Override
                    public void on(boolean open) {
                        Storage.setLocal(K_UI_ENV_OPEN, open);
                    }
                });
        // v1.7.27：正文按需打开。Env.report() 会读宿主 APK 的注入标记（判断内嵌形态），
        // 在 UI 线程上做这件事会让"打开面板"慢几百毫秒 —— 用户点开详情时再算。
        Ui.actionRow(host, envBody, "兼容性详情",
                "系统 / 框架 / ABI / 授权 / 适配来源 / 建议", Ui.TEXT, new Runnable() {
                    @Override
                    public void run() {
                        try {
                            showText(host, "兼容性", Env.report());
                        } catch (Throwable t) {
                            toast(host, "环境探测不可用：" + t.getClass().getSimpleName());
                        }
                    }
                });
        // 分身/多用户：模块 App 若只装在主用户，独立设置页与转码组件在分身里都不存在。
        // 这不是猜测，Env 直接从 uid 推出来的（Process.myUid()/100000）。
        if (Env.secondaryUser()) {
            Ui.infoRow(host, envBody, "当前微信运行在分身/多用户（user " + Env.userId()
                    + "）：模块 App 的组件与独立设置页在这个用户里可能不存在，"
                    + "配置以本面板为准。", Ui.WARN);
        }
        Ui.actionRow(host, envBody, "应用详情页", "自启动 / 电池策略 / 权限在这里改", Ui.READY,
                new Runnable() {
                    @Override
                    public void run() {
                        openAppDetails(host);
                    }
                });
        // 电池白名单：MIUI/HyperOS 等 ROM 冻结后台进程时，配置与转码都会"看运气"。
        // 声明了 REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 却一直没有入口，这里补上。
        Ui.actionRow(host, envBody, "电池优化白名单", "避免后台被冻结导致配置/转码延迟", Ui.READY,
                new Runnable() {
                    @Override
                    public void run() {
                        requestBatteryWhitelist(host);
                    }
                });
        root.addView(envCard);

        // ── 功能分组 ──
        LinearLayout g1 = Ui.card(host);
        Ui.section(host, g1, "聊天行为", Ui.C_CHAT);
        addSwitch(host, g1, Prefs.K_RECALL, "消息防撤回", "对方/自己撤回都留档并标注", Ui.C_CHAT);
        // v1.7.29：自己撤回以前是"拦了但不标记"，表现就是没有变化；现在两个方向都走同一条路。
        // 保留开关是因为拦下自己撤回会失去微信原生的「重新编辑」入口。
        addSwitch(host, g1, Prefs.K_RECALL_SELF, "自己撤回也保留",
                "关掉＝自己撤回仍按微信原生删除（保留原生「重新编辑」）", Ui.C_CHAT);
        // v1.7.28：撤回动效（抖音 @蓝悠 演示里的那种"消散"，以及腾讯专利 CN112035206A 描述的做法：
        // 撤回时先在消息区域播放一段覆盖动画，再处理消息本身）。这里动画结束后不删除，落到留档态。
        addAction(host, g1, "撤回动效", RecallFx.modeLabel(), Ui.C_CHAT, new Runnable() {
            @Override
            public void run() {
                final int[] vals = {RecallFx.DISSOLVE, RecallFx.FADE, RecallFx.OFF};
                final String[] labels = {"粒子消散（默认）", "淡出（省电）", "关闭（直接半透明）"};
                choose(host, "撤回动效", labels,
                        indexOf(Storage.num(RecallFx.K_ANIM, RecallFx.DISSOLVE), vals), new Pick() {
                            @Override
                            public void on(int i) {
                                Storage.setNum(RecallFx.K_ANIM, vals[i]);
                                toast(host, "撤回动效：" + labels[i]);
                                dismissAndReopen(host);
                            }
                        });
            }
        });
        addSwitch(host, g1, Prefs.K_MOMENTS, "朋友圈保留", "删除的评论/动态留副本", Ui.C_CHAT);
        addSwitch(host, g1, Prefs.K_ADS, "屏蔽广告位", "开屏 · 小程序 · 朋友圈", Ui.C_CHAT);
        root.addView(g1);

        LinearLayout g2 = Ui.card(host);
        Ui.section(host, g2, "本地限制与媒体", Ui.C_LOCAL);
        addSwitch(host, g2, Prefs.K_LIMITS, "放宽本地限制", "表情包 · 多选 · 状态字数", Ui.C_LOCAL);
        addSwitch(host, g2, Prefs.K_MEDIA, "自动查看原图", "每张图首次打开时切原图", Ui.C_LOCAL);
        root.addView(g2);

        LinearLayout g3 = Ui.card(host);
        Ui.section(host, g3, "表情玩法", Ui.C_PLAY);
        // v1.7：拍一拍防误触（只拦自己双击头像拍出去，别人拍我照常）
        addSwitch(host, g3, Prefs.K_PAT_BLOCK, "拍一拍防误触", "双击头像不拍出", Ui.C_PLAY);
        addSwitch(host, g3, Prefs.K_DICE, "骰子点数自选", "长按骰子指定点数", Ui.C_PLAY);
        addSwitch(host, g3, Prefs.K_FIST, "猜拳结果自选", "长按猜拳指定出拳", Ui.C_PLAY);
        root.addView(g3);

        // ── 系统与隐私 ──
        LinearLayout g6 = Ui.card(host);
        Ui.section(host, g6, "系统与隐私", Ui.C_LOCAL);
        addSwitch(host, g6, Prefs.K_SCAN, "解除扫码限制", "相册/长按图片可识别", Ui.C_LOCAL);
        addSwitch(host, g6, Steps.K_ON, "运动步数修改", "当前：" + Steps.label(), Ui.C_LOCAL);
        addAction(host, g6, "步数模式", STEP_MODE_LABELS[indexOf(Storage.num(Steps.K_MODE, 2), STEP_MODES)],
                Ui.C_LOCAL, new Runnable() {
                    @Override
                    public void run() {
                        choose(host, "步数模式", STEP_MODE_LABELS,
                                indexOf(Storage.num(Steps.K_MODE, 2), STEP_MODES), new Pick() {
                                    @Override
                                    public void on(int i) {
                                        Storage.setNum(Steps.K_MODE, STEP_MODES[i]);
                                        Storage.setOn(Steps.K_ON, true);
                                        toast(host, "已切换：" + STEP_MODE_LABELS[i] + "（立即生效）");
                                    }
                                });
                    }
                });
        addAction(host, g6, "步数参数", stepParamLabel(), Ui.C_LOCAL, new Runnable() {
            @Override
            public void run() {
                int mode = Storage.num(Steps.K_MODE, 2);
                if (mode == 1) {
                    final int[] vals = {12, 15, 20, 30, 50};
                    final String[] labels = {"1.2 倍", "1.5 倍", "2 倍", "3 倍", "5 倍"};
                    choose(host, "步数倍率", labels,
                            indexOf(Storage.num(Steps.K_MUL, 15), vals), new Pick() {
                                @Override
                                public void on(int i) {
                                    Storage.setNum(Steps.K_MUL, vals[i]);
                                    Storage.setOn(Steps.K_ON, true);
                                    toast(host, "倍率 " + labels[i] + "（立即生效）");
                                }
                            });
                } else if (mode == 3) {
                    askStepBonus(host);
                } else {
                    final int[] vals = {100, 200, 300, 500, 800, 1200};
                    final String[] labels = {"100", "200", "300", "500", "800", "1200"};
                    choose(host, "每小时增加步数", labels,
                            indexOf(Storage.num(Steps.K_RATE, 200), vals), new Pick() {
                                @Override
                                public void on(int i) {
                                    Storage.setNum(Steps.K_RATE, vals[i]);
                                    Storage.setOn(Steps.K_ON, true);
                                    toast(host, "每小时 +" + labels[i] + " 步（重进微信生效）");
                                }
                            });
                }
            }
        });
        addAction(host, g6, "额外步数上限", Storage.num(Steps.K_CAP, 20000) + " 步", Ui.C_LOCAL,
                new Runnable() {
                    @Override
                    public void run() {
                        final int[] vals = {5000, 10000, 20000, 30000, 50000, 80000};
                        final String[] labels = {"5000", "10000", "20000", "30000", "50000", "80000"};
                        choose(host, "额外步数上限", labels,
                                indexOf(Storage.num(Steps.K_CAP, 20000), vals), new Pick() {
                                    @Override
                                    public void on(int i) {
                                        Storage.setNum(Steps.K_CAP, vals[i]);
                                        toast(host, "上限 " + labels[i] + " 步（重进微信生效）");
                                    }
                                });
                    }
                });
        root.addView(g6);

        // ── 转发增强 ──
        LinearLayout g7 = Ui.card(host);
        Ui.section(host, g7, "转发增强", Ui.C_CHAT);
        addSwitch(host, g7, Prefs.K_FWD_MENU, "长按菜单加转发入口", "多一项「转发（乐信）」", Ui.C_CHAT);
        addSwitch(host, g7, Prefs.K_FWD_SELECT, "解除多选上限", "多选消息不限数量", Ui.C_CHAT);
        root.addView(g7);

        // ── v1.3 新功能 ──
        LinearLayout g8 = Ui.card(host);
        Ui.section(host, g8, "语音 · 底栏 · 标签", Ui.C_CHAT);
        addSwitch(host, g8, Prefs.K_VOICE_TEXT, "自动语音转文字", "收到语音自动转", Ui.C_CHAT);
        // v1.7.8：导出码率可选。参数链早就贯通（ConvertActivity 与 ForwardPlus→CfgBus 两条入口
        // 读同一个 voice_kbps 键），唯一缺口是面板没入口 ⇒ 实际永远跑默认 48kbps。
        addAction(host, g8, "语音导出码率",
                VOICE_KBPS_VALUES[indexOf(Storage.num(Prefs.K_VOICE_KBPS, 48), VOICE_KBPS_VALUES)] + " kbps",
                Ui.C_CHAT, new Runnable() {
                    @Override
                    public void run() {
                        choose(host, "语音导出码率", VOICE_KBPS_LABELS,
                                indexOf(Storage.num(Prefs.K_VOICE_KBPS, 48), VOICE_KBPS_VALUES), new Pick() {
                                    @Override
                                    public void on(int i) {
                                        Storage.setNum(Prefs.K_VOICE_KBPS, VOICE_KBPS_VALUES[i]);
                                        toast(host, "已设为 " + VOICE_KBPS_VALUES[i] + " kbps（下次导出生效）");
                                        close();
                                        show(host);
                                    }
                                });
                    }
                });
        addSwitch(host, g8, Prefs.K_FLOAT_FOOTER, "悬浮聊天底栏", "输入栏悬浮卡片", Ui.C_CHAT);
        addSwitch(host, g8, Prefs.K_HOME_FLOAT_TAB, "主页悬浮底栏", "主页底栏悬浮卡片", Ui.C_CHAT);
        addSwitch(host, g8, Prefs.K_BATCH_LABEL, "批量分类标签", "多好友批量打标签", Ui.C_CHAT);
        addAction(host, g8, "批量打标签", "选标签 → 选好友 → 应用", Ui.C_CHAT, new Runnable() {
            @Override
            public void run() {
                batchLabelFlow(host);
            }
        });
        root.addView(g8);

        // ── 外观 ──
        LinearLayout g4 = Ui.card(host);
        Ui.section(host, g4, "界面美化", Ui.C_SKIN);
        addSwitch(host, g4, Prefs.K_THEME, "启用界面美化", "总开关", Ui.C_SKIN);
        // v1.7.13 全息透明：不动任何位图，只把微信窗口调成半透明，桌面实时透出来
        addAction(host, g4, "全息透明", holoLabel(), Ui.C_SKIN, new Runnable() {
            @Override
            public void run() {
                int cur = Holo.on() ? Holo.percent() : 0;
                choose(host, "全息透明（整窗不透明度）", HOLO_LABELS,
                        indexOf(cur, HOLO_VALUES), new Pick() {
                            @Override
                            public void on(int i) {
                                int v = HOLO_VALUES[i];
                                Storage.setOn(Holo.K_HOLO, v > 0);
                                if (v > 0) Storage.setNum(Holo.K_HOLO_ALPHA, v);
                                toast(host, v > 0
                                        ? "全息透明 " + v + "%（切一下界面/重进生效）"
                                        : "全息透明已关闭");
                                dismissAndReopen(host);
                            }
                        });
            }
        });
        addAction(host, g4, "全屏背景", bgLabel(), Ui.C_SKIN, new Runnable() {
            @Override
            public void run() {
                ImagePicker.pick(host, Beautify.K_BG);
            }
        });
        addAction(host, g4, "背景透明度", alphaLabel(), Ui.C_SKIN, new Runnable() {
            @Override
            public void run() {
                choose(host, "背景透明度", ALPHA_LABELS,
                        indexOf(Storage.num(Beautify.K_BG_ALPHA, 200), ALPHAS), new Pick() {
                            @Override
                            public void on(int i) {
                                Storage.setNum(Beautify.K_BG_ALPHA, ALPHAS[i]);
                                Storage.setOn(Prefs.K_THEME, true);
                                toast(host, "透明度 " + ALPHA_LABELS[i] + "（重进界面生效）");
                            }
                        });
            }
        });
        addAction(host, g4, "背景大小", modeLabel(), Ui.C_SKIN, new Runnable() {
            @Override
            public void run() {
                choose(host, "背景大小", MODE_LABELS,
                        indexOfName(Storage.str(Beautify.K_BG_MODE, "fill"), MODE_KEYS), new Pick() {
                            @Override
                            public void on(int i) {
                                Storage.setStr(Beautify.K_BG_MODE, MODE_KEYS[i]);
                                Storage.setOn(Prefs.K_THEME, true);
                                if ("custom".equals(MODE_KEYS[i])) askCustomSize(host);
                                else toast(host, "背景大小 " + MODE_LABELS[i] + "（重进界面生效）");
                            }
                        });
            }
        });
        addAction(host, g4, "自定义尺寸", customLabel(), Ui.C_SKIN, new Runnable() {
            @Override
            public void run() {
                askCustomSize(host);
            }
        });
        addAction(host, g4, "背景裁剪", cropLabel(Beautify.K_BG_CX, Beautify.K_BG_CY,
                Beautify.K_BG_CW, Beautify.K_BG_CH), Ui.C_SKIN, new Runnable() {
            @Override
            public void run() {
                pickCrop(host, Beautify.K_BG_CX, Beautify.K_BG_CY,
                        Beautify.K_BG_CW, Beautify.K_BG_CH);
            }
        });
        addAction(host, g4, "清除背景", "恢复微信默认", Ui.C_SKIN, new Runnable() {
            @Override
            public void run() {
                try {
                    // 两处都删：微信侧本地文件是现在的主路径（provider 在微信进程解析不到）
                    new java.io.File(host.getFilesDir(), Beautify.BG_FILE).delete();
                    new java.io.File(host.getFilesDir(), Beautify.CARD_FILE).delete();
                } catch (Throwable ignored) {
                    // 忽略
                }
                try {
                    host.getContentResolver().delete(BgProvider.uriOf(BgProvider.PATH_BG), null, null);
                } catch (Throwable ignored) {
                    // provider 不可达就算了
                }
                Storage.setStr(Beautify.K_BG, "");
                toast(host, "已清除背景");
                dismissAndReopen(host);
            }
        });
        addSwitch(host, g4, Beautify.K_CORNER_ON, "UI 圆角化", "给界面容器加圆角", Ui.C_SKIN);
        addAction(host, g4, "圆角半径", Storage.num(Beautify.K_CORNER_DP, 12) + "dp", Ui.C_SKIN,
                new Runnable() {
                    @Override
                    public void run() {
                        choose(host, "圆角半径", RADIUS_LABELS,
                                indexOf(Storage.num(Beautify.K_CORNER_DP, 12), RADII), new Pick() {
                                    @Override
                                    public void on(int i) {
                                        Storage.setNum(Beautify.K_CORNER_DP, RADII[i]);
                                        Storage.setOn(Beautify.K_CORNER_ON, true);
                                        Storage.setOn(Prefs.K_THEME, true);
                                        toast(host, "圆角 " + RADIUS_LABELS[i] + "（重进界面生效）");
                                    }
                                });
                    }
                });
        addSwitch(host, g4, Beautify.K_BLUR_ON, "毛玻璃", "GPU 模糊（Android 12+）", Ui.C_SKIN);
        addAction(host, g4, "模糊强度", "半径 " + Storage.num(Beautify.K_BLUR_RADIUS, 20), Ui.C_SKIN,
                new Runnable() {
                    @Override
                    public void run() {
                        final String[] labels = new String[BLURS.length];
                        for (int i = 0; i < BLURS.length; i++) labels[i] = String.valueOf(BLURS[i]);
                        choose(host, "模糊强度", labels,
                                indexOf(Storage.num(Beautify.K_BLUR_RADIUS, 20), BLURS), new Pick() {
                                    @Override
                                    public void on(int i) {
                                        Storage.setNum(Beautify.K_BLUR_RADIUS, BLURS[i]);
                                        Storage.setOn(Beautify.K_BLUR_ON, true);
                                        Storage.setOn(Prefs.K_THEME, true);
                                        toast(host, "模糊强度 " + labels[i] + "（重进界面生效）");
                                    }
                                });
                    }
                });
        root.addView(g4);

        // ── 聊天条卡片化 ──
        LinearLayout g5 = Ui.card(host);
        Ui.section(host, g5, "聊天条卡片化", Ui.C_SKIN);
        // v1.7：把「面板上有、代码里没读」的开关标出来。
        // 审查抓到 6 个假开关：玻璃背景（已接线）、背景图、模糊、模糊强度、裁剪 4 键。
        // 留一个点了没反应的开关，比直接少一个开关更伤信任。
        addSwitch(host, g5, Beautify.K_CARD_ON, "聊天条卡片化", "缩进留边、圆角、独立背景", Ui.C_SKIN);
        addSwitch(host, g5, Beautify.K_CARD_GLASS, "聊天条玻璃背景", "磨砂玻璃", Ui.C_SKIN);
        addAction(host, g5, "聊天条背景图", imgLabel(Beautify.K_CARD_IMG), Ui.C_SKIN, new Runnable() {
            @Override
            public void run() {
                ImagePicker.pick(host, Beautify.K_CARD_IMG);
            }
        });
        addAction(host, g5, "聊天条裁剪", cropLabel(Beautify.K_CARD_CX, Beautify.K_CARD_CY,
                Beautify.K_CARD_CW, Beautify.K_CARD_CH), Ui.C_SKIN, new Runnable() {
            @Override
            public void run() {
                pickCrop(host, Beautify.K_CARD_CX, Beautify.K_CARD_CY,
                        Beautify.K_CARD_CW, Beautify.K_CARD_CH);
            }
        });
        addAction(host, g5, "聊天条透明度", Storage.num(Beautify.K_CARD_ALPHA, 200) + "/255",
                Ui.C_SKIN, new Runnable() {
                    @Override
                    public void run() {
                        choose(host, "聊天条透明度", ALPHA_LABELS,
                                indexOf(Storage.num(Beautify.K_CARD_ALPHA, 200), ALPHAS), new Pick() {
                                    @Override
                                    public void on(int i) {
                                        Storage.setNum(Beautify.K_CARD_ALPHA, ALPHAS[i]);
                                        Storage.setOn(Beautify.K_CARD_ON, true);
                                        Storage.setOn(Prefs.K_THEME, true);
                                        toast(host, "聊天条透明度 " + ALPHA_LABELS[i] + "（重进界面生效）");
                                    }
                                });
                    }
                });
        addAction(host, g5, "聊天条圆角", Storage.num(Beautify.K_CARD_CORNER, 16) + "dp", Ui.C_SKIN,
                new Runnable() {
                    @Override
                    public void run() {
                        choose(host, "聊天条圆角", RADIUS_LABELS,
                                indexOf(Storage.num(Beautify.K_CARD_CORNER, 16), RADII), new Pick() {
                                    @Override
                                    public void on(int i) {
                                        Storage.setNum(Beautify.K_CARD_CORNER, RADII[i]);
                                        Storage.setOn(Prefs.K_THEME, true);
                                        toast(host, "聊天条圆角 " + RADIUS_LABELS[i] + "（重进界面生效）");
                                    }
                                });
                    }
                });
        addAction(host, g5, "左右内缩", Storage.num(Beautify.K_CARD_INSET, 10) + "dp", Ui.C_SKIN,
                new Runnable() {
                    @Override
                    public void run() {
                        final int[] vals = {0, 4, 8, 12, 16, 24};
                        final String[] labels = {"0", "4dp", "8dp", "12dp", "16dp", "24dp"};
                        choose(host, "左右内缩", labels,
                                indexOf(Storage.num(Beautify.K_CARD_INSET, 10), vals), new Pick() {
                                    @Override
                                    public void on(int i) {
                                        Storage.setNum(Beautify.K_CARD_INSET, vals[i]);
                                        Storage.setOn(Prefs.K_THEME, true);
                                        toast(host, "内缩 " + vals[i] + "dp（重进界面生效）");
                                    }
                                });
                    }
                });
        addAction(host, g5, "卡片高度", Storage.num(Beautify.K_CARD_H, 0) + "dp", Ui.C_SKIN,
                new Runnable() {
                    @Override
                    public void run() {
                        final int[] vals = {-24, -16, -8, 0, 8, 16, 24, 32};
                        final String[] labels = {"-24", "-16", "-8", "0", "8", "16", "24", "32"};
                        choose(host, "卡片高度", labels,
                                indexOf(Storage.num(Beautify.K_CARD_H, 0), vals), new Pick() {
                                    @Override
                                    public void on(int i) {
                                        Storage.setNum(Beautify.K_CARD_H, vals[i]);
                                        Storage.setOn(Prefs.K_THEME, true);
                                        toast(host, "卡片高度 " + vals[i] + "dp（重进界面生效）");
                                    }
                                });
                    }
                });
        addAction(host, g5, "卡片间隔", Storage.num(Beautify.K_CARD_GAP, 8) + "dp", Ui.C_SKIN,
                new Runnable() {
                    @Override
                    public void run() {
                        final int[] vals = {0, 2, 4, 8, 12, 16, 24};
                        final String[] labels = {"0", "2dp", "4dp", "8dp", "12dp", "16dp", "24dp"};
                        choose(host, "卡片间隔", labels,
                                indexOf(Storage.num(Beautify.K_CARD_GAP, 8), vals), new Pick() {
                                    @Override
                                    public void on(int i) {
                                        Storage.setNum(Beautify.K_CARD_GAP, vals[i]);
                                        Storage.setOn(Prefs.K_THEME, true);
                                        toast(host, "卡片间隔 " + vals[i] + "dp（重进界面生效）");
                                    }
                                });
                    }
                });
        addSwitch(host, g5, Beautify.K_CARD_BLUR_ON, "聊天条模糊", "API 31+", Ui.C_SKIN);
        addAction(host, g5, "聊天条模糊强度",
                "半径 " + Storage.num(Beautify.K_CARD_BLUR_R, 20), Ui.C_SKIN, new Runnable() {
                    @Override
                    public void run() {
                        final String[] labels = new String[BLURS.length];
                        for (int i = 0; i < BLURS.length; i++) labels[i] = String.valueOf(BLURS[i]);
                        choose(host, "聊天条模糊强度", labels,
                                indexOf(Storage.num(Beautify.K_CARD_BLUR_R, 20), BLURS), new Pick() {
                                    @Override
                                    public void on(int i) {
                                        Storage.setNum(Beautify.K_CARD_BLUR_R, BLURS[i]);
                                        Storage.setOn(Beautify.K_CARD_BLUR_ON, true);
                                        Storage.setOn(Prefs.K_THEME, true);
                                        toast(host, "聊天条模糊 " + labels[i] + "（重进界面生效）");
                                    }
                                });
                    }
                });
        root.addView(g5);

        // ── 隐蔽与安全（v1.7.24） ──
        // 用户报过"有人被微信检测封号"。封号不是单一原因，但能自己控的两头都在这里：
        //   ① 本地检测面（线程名 / 栈帧 / 包名 / 文件 / prefs 键 / 探针）
        //   ② 行为频率（自动转文字 / 自动原图 / 批量标签 —— 这些都会打到服务器）
        LinearLayout gs = Ui.card(host);
        Ui.section(host, gs, "隐蔽与安全", Ui.WARN);
        // v1.7.25：环境隐蔽是常开项，不是可选项 —— 面板不给开关，只留一行简述。
        // 理由：它是"能不能一直在"的前提，不是功能；关掉它的用户等于把自己暴露给检测，
        // 而用户没有任何判据知道什么时候该关。开关留着只会制造"我关了是不是更稳"的误判。
        Ui.actionRow(host, gs, "环境隐蔽", "常开 · 已在运行（点击看细节）", Ui.WARN, new Runnable() {
            @Override
            public void run() {
                showText(host, "环境隐蔽（常开）",
                        "这一项没有开关，始终生效：\n\n"
                                + "· 拦微信自己的检测探针（栈帧自检 / Tinker 反制链 / 已知 check 列表）\n"
                                + "· 摘掉模块在栈帧、线程名、包名枚举、文件枚举、prefs 键里的痕迹\n"
                                + "· 模块自己的查询放行，不会因为隐藏而查不到自己\n\n"
                                + "为什么不给开关：关掉它没有任何好处，只会把模块暴露给检测；"
                                + "而用户手上没有判断依据。\n\n"
                                + "边界：框架自身的注入痕迹（/proc 映射、LSPosed/Vector 组件）与"
                                + "微信 native 层的 so 校验不在模块控制范围内。\n\n"
                                + detectiveDetail());
            }
        });
        Ui.actionRow(host, gs, "配置通道", Storage.channelReport(), Ui.WARN, new Runnable() {
            @Override
            public void run() {
                Storage.retryNow();
                toast(host, "已重新请求配置；3 秒后回来看这一行有没有变成「已连上」");
                close();
                show(host);
            }
        });
        if (!Storage.confident()) {
            // 配置没到 = 面板上所有开关都只是"默认值"，改了也只在本进程生效。
            // 这句必须显式说，否则用户看到的是一堆开关和一堆"没效果"。
            Ui.infoRow(host, gs, "配置通道未连上：当前按默认值运行。"
                    + "常见原因是系统把「微信 → 模块」的广播拦了（冻结/省电策略/广播缓存）；"
                    + "provider 通道也失败时才会这样。"
                    + "点上面那行重试；仍不行就先把模块 App 打开一次，再回微信。", Ui.WARN);
        }
        addSwitch(host, gs, Safe.K_LOW_RISK, "低风险模式",
                "自动转文字 / 自动原图 / 批量标签 降速限量，服务器侧曲线更像真人（慢一点，稳一点）", Ui.WARN);
        Ui.actionRow(host, gs, "本地检测面", detectiveSummary(), Ui.WARN, new Runnable() {
            @Override
            public void run() {
                showText(host, "本地检测面", detectiveDetail());
            }
        });
        Ui.actionRow(host, gs, "行为降噪用量", Safe.report("voice", 2500L, 150)
                + " 语音 · " + Safe.report("orig", 1500L, 400) + " 原图", Ui.WARN,
                new Runnable() {
                    @Override
                    public void run() {
                        showText(host, "行为降噪",
                                "自动语音转文字：今日 " + Safe.report("voice", 2500L, 150) + "（正常上限 150/天）\n"
                                        + "自动查看原图：今日 " + Safe.report("orig", 1500L, 400) + "（正常上限 400/天）\n"
                                        + "批量打标签：单次 " + (Safe.low() ? 10 : 30) + " 个封顶，"
                                        + "每天 " + (Safe.low() ? 60 : 300) + " 个封顶\n\n"
                                        + "这些动作会打到微信服务器，频率是最像机器的地方；"
                                        + "闸门只拉长间隔、不改功能语义。低风险模式把间隔拉到 3 倍、上限压到 1/3。");
                    }
                });
        Ui.actionRow(host, gs, "清理落地痕迹",
                "删掉宿主侧的配置镜像 / 背景图 / 临时文件（模块侧配置保留）", Ui.WARN, new Runnable() {
                    @Override
                    public void run() {
                        try {
                            boolean ok = Veil.wipe(host);
                            toast(host, ok ? "已清理：落盘痕迹删除完毕" : "没有需要清理的痕迹");
                        } catch (Throwable t) {
                            toast(host, "清理失败：" + t.getClass().getSimpleName());
                        }
                    }
                });
        root.addView(gs);

        // ── 页脚 ──
        LinearLayout about = Ui.card(host);
        Ui.section(host, about, "关于", Ui.SUB);
        Ui.infoRow(host, about, "作者 " + author(host) + " · 版本 " + version(host)
                + " · 微信 " + WxVersion.label(), Ui.TEXT);
        Ui.infoRow(host, about, "不收集、不上传任何数据", Ui.SUB);
        root.addView(about);

        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence t, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence t, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                try {
                    Ui.filter(root, e == null ? null : e.toString());
                } catch (Throwable ignored) {
                    // 过滤失败不影响面板本身
                }
            }
        });

        d.setContentView(scroll);
        current = d;
        final ScrollView sc = scroll;
        // v1.7.32：以前这里连设两次 OnDismissListener，后一个覆盖前一个，
        // 返回键/点外部关面板时 Beautify.setPanelOpen(false) 丢失，卡片图会一直不画。
        d.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                try {
                    lastScrollY = sc.getScrollY();
                } catch (Throwable ignored) {
                    // 记不住就从头开始
                }
                showing = false;
                current = null;
                try { Beautify.setPanelOpen(false); } catch (Throwable ignored) { }
            }
        });
        log("dialog show(), view=" + d.getWindow().getDecorView().getClass().getName());
        d.show();
        if (lastScrollY > 0) {
            scroll.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        scroll.scrollTo(0, lastScrollY);
                    } catch (Throwable ignored) {
                        // 忽略
                    }
                }
            });
        }
        log("dialog shown, isShowing=" + d.isShowing());
    }

    // ── 行的语法糖（统一走 Ui，配色按分组） ─────────────────────────────────

    /**
     * 开关行（v1.7.24 重做）。
     *
     * 以前这里只有一句 {@code Prefs.setOn(key, value)} 就完事：
     * 写没写进配置、功能有没有真的装上、要不要重启微信 —— 用户全不知道，
     * 于是"我点开了啊"和"怎么没效果"同时成立。现在三步都必须过：
     *   ① 写配置；② **回读校验**（写入是否真的落到了镜像里）；③ 交给 {@link Hot} 补装/还原。
     * 结论直接 toast 出来，写不进去也如实说（而不是假装成功）。
     */
    private static void addSwitch(final Context ctx, LinearLayout card, final String key,
                                  final String label, String desc, int accent) {
        final String badge = badgeOf(key);
        Ui.switchRow(ctx, card, label, desc, Prefs.on(key, Prefs.def(key)), accent, badge,
                new Ui.Toggle() {
            @Override
            public void on(boolean value) {
                Prefs.setOn(key, value);
                boolean stuck = Storage.verify(key, value);
                // 留一行给诊断包：以后再看"用户到底点没点、点到了什么、落没落盘"
                Storage.diag("toggle " + key + "=" + value + " stuck=" + !stuck
                        + " pending=" + Storage.pending(key) + " rev=" + Storage.rev());
                String msg;
                try {
                    msg = Hot.apply(ctx instanceof Activity ? (Activity) ctx : null, key, value);
                } catch (Throwable t) {
                    msg = "已写入，但补装时出错（" + t.getClass().getSimpleName() + "）";
                }
                if (!stuck) {
                    msg = "配置没落盘（" + (Storage.pending(key) ? "等模块确认" : "读回不一致") + "）· " + msg;
                }
                if (badge != null && value) msg = msg + "（当前微信版本未适配）";
                toast(ctx, label + "：" + msg);
            }
        });
    }

    /**
     * 开关键 → 适配状态里的功能名（没有对应探针的返回 null）。
     *
     * 探针名是各功能自己 {@code Status.arm("...")} 时写的字符串，这里必须逐字对上，
     * 对不上的结果只是"没有角标"，不会误标；所以宁可少标也不猜。
     */
    private static String featureOf(String key) {
        if (key == null) return null;
        if (Prefs.K_RECALL.equals(key)) return "消息防撤回";
        if (Prefs.K_MOMENTS.equals(key)) return "朋友圈保留";
        if (Prefs.K_ADS.equals(key)) return "去广告";
        if (Prefs.K_MEDIA.equals(key)) return "自动查看原图";
        if (Prefs.K_LIMITS.equals(key)) return "放宽本地限制";
        if (Prefs.K_SCAN.equals(key)) return "解除扫码限制";
        if (Prefs.K_DICE.equals(key) || Prefs.K_FIST.equals(key)) return "骰子/猜拳";
        if (Prefs.K_FWD_MENU.equals(key) || Prefs.K_FWD_SELECT.equals(key)) return "转发增强";
        if (Prefs.K_VOICE_TEXT.equals(key)) return "自动语音转文字";
        if (Prefs.K_FLOAT_FOOTER.equals(key)) return "悬浮聊天底栏";
        if (Prefs.K_HOME_FLOAT_TAB.equals(key)) return "主页悬浮底栏";
        if (Prefs.K_BATCH_LABEL.equals(key)) return "批量分类标签";
        if (Prefs.K_PAT_BLOCK.equals(key)) return "拍一拍防误触";
        if (Steps.K_ON.equals(key)) return "运动步数";
        if (Prefs.K_THEME.equals(key)) return "界面美化";
        return null;
    }

    /**
     * 开关行角标（v1.7.27）：「未适配」。
     *
     * 只在「开关开着 + 这一版微信里没挂上任何 hook」时出现 —— 这正是
     * "我明明打开了但没效果"的那一类。开关关着、或功能本来就不用 hook（纯本地）时不出角标。
     */
    private static String badgeOf(String key) {
        try {
            String f = featureOf(key);
            if (f == null) return null;
            if (!Prefs.on(key, Prefs.def(key))) return null;
            if (!Status.all().containsKey(f)) return null;
            return Status.state(f) == Status.NONE ? "未适配" : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 请求把模块 App 加入电池优化白名单（v1.7.27）。
     *
     * 注意：意图里的包名必须是**模块自己**（Veil.PKG），不是跑面板的微信 ——
     * 用 host.getPackageName() 会把用户带到微信的电池设置页，点了也没用。
     */
    private static void requestBatteryWhitelist(Context ctx) {
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null && pm.isIgnoringBatteryOptimizations(Veil.PKG)) {
                toast(ctx, "已在白名单里，无需再改");
                return;
            }
        } catch (Throwable ignored) {
            // 查不到就继续去申请
        }
        try {
            android.content.Intent i = new android.content.Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:" + Veil.PKG));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable t) {
            openAppDetails(ctx);
        }
    }

    /** 打开本模块的系统应用详情页（自启动/电池策略/权限都在那一页附近）。 */
    private static void openAppDetails(Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(android.net.Uri.parse("package:" + Veil.PKG));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable t) {
            toast(ctx, "打不开系统设置，请手动到 设置→应用 里找乐信");
        }
    }

    private static void addAction(Context ctx, LinearLayout card, String label, String value,
                                  int accent, final Runnable action) {
        Ui.actionRow(ctx, card, label, value, accent, action);
    }

    // ── 参数表 ──────────────────────────────────────────────────────────────

    /**
     * 语音导出码率档位（v1.7.8）。
     *
     * 只给三档，是刻意的：微信语音源头是 SILK 窄带（8~16kbps 量级），
     * 转 96/128 只会把文件撑大，音质不会变好 —— 「薄的东西装进大盒子」。
     */
    private static final int[] VOICE_KBPS_VALUES = {32, 48, 64};
    private static final String[] VOICE_KBPS_LABELS = {
            "32 kbps（文件更小）", "48 kbps（默认，推荐）", "64 kbps（兼容老播放器）"};

    private static final int[] ALPHAS = {255, 220, 180, 128, 90, 50};    private static final String[] ALPHA_LABELS = {"100%", "86%", "70%", "50%", "35%", "20%"};
    private static final int[] RADII = {2, 4, 8, 12, 16, 24, 32};
    private static final String[] RADIUS_LABELS =
            {"2dp", "4dp", "8dp", "12dp", "16dp", "24dp", "32dp"};
    private static final int[] BLURS = {5, 10, 20, 30, 45, 60};
    /** 环境快照 + 资源路径 + 锚点表版本数 —— 现场排查第一眼要看的东西。 */
    private static String diagLabel(Context ctx) {
        StringBuilder sb = new StringBuilder();
        // v1.7.9：先报环境（系统版本 / ROM / 框架形态），换设备出问题时这一行就能排除一半可能
        sb.append(Compat.snapshot(ctx));
        sb.append(" · 资源 ").append(Assets.source());
        // 免 root 框架（LSPatch/NPatch 内嵌）下，模块 assets 有可能没被合并进来：
        // 主题图会哑，但锚点表有 dex 内嵌兜底，功能不受影响 —— 这里如实写出来，别让人以为整个模块坏了。
        // v1.7.22：现在会真的去四条来源里找（宿主 assets / DexPathList / 私有快照 / PM），
        //          找不到时把探测过程也带上，省得现场只能猜"到底是框架没合并还是路径不对"。
        if (!Assets.themeAvailable()) {
            String miss = Assets.lastMiss();
            sb.append(" · 主题素材不可用（")
                    .append(Compat.isRootless() ? "宿主 assets 里没有可读的模块包" : "当前框架读不到模块 APK");
            if (miss != null && !miss.isEmpty()) sb.append("，探测记录 ").append(miss);
            sb.append("；锚点表走 dex 内嵌兜底）");
        }
        String rl = Compat.rootlessLimits();
        if (rl != null) sb.append(" · ").append(rl);
        java.util.Set<String> vs = Anchors.knownVersions();
        sb.append(" · 锚点表 ");
        if (vs == null || vs.isEmpty()) {
            sb.append("未读到");
        } else {
            java.util.List<String> list = new java.util.ArrayList<>(vs);
            java.util.Collections.sort(list);
            sb.append(list.size()).append(" 个版本（").append(list.get(0)).append("~")
                    .append(list.get(list.size() - 1)).append("）");
        }
        sb.append(" · 日志 ").append(Log.runtimeOn() ? "开（重启微信后生效）" : "关");
        return sb.toString();
    }

    /**
     * 兼容性结论（v1.7.9）。
     *
     * 三条判据，从强到弱：
     *   ① 微信版本是否在锚点表覆盖范围（结构性风险，先说）
     *   ② **未适配功能占比**（真实结果；排除"默认关所以没挂"的项，否则误伤一批正常功能）
     *   ③ 系统版本是否在已验证区间（只在区间外提一句，不打扰正常用户）
     *
     * 分档参考 wcx `VersionCompat.checkCompatibility`：0 项 → 不打扰；<20% 基本兼容；
     * <50% 部分未适配；≥50% 兼容性差。区别是不拿版本号当唯一依据 ——
     * 版本号决定"理论上该有的类在不在"，失败率决定"实际上挂上了几个"。
     */
    private static String compatNote(Context ctx) {
        try {
            int total = 0, bad = 0;
            for (Map.Entry<String, Probe.Row> e : Probe.all().entrySet()) {
                String note = e.getValue().note;
                // "默认关所以没挂"不是未适配。这条以前在面板上被染成红色，把用户吓过一次。
                if (note != null && note.contains("未开启")) continue;
                total++;
                if (e.getValue().state() == Status.NONE) bad++;
            }

            StringBuilder sb = new StringBuilder();

            // ① 版本覆盖
            java.util.Set<String> vs = Anchors.knownVersions();
            String cur = HostInfo.versionName(ctx);
            if (vs != null && !vs.isEmpty() && cur != null && cur.length() > 0 && !vs.contains(WxVersion.tableName())) {
                java.util.List<String> l = new java.util.ArrayList<>(vs);
                java.util.Collections.sort(l);
                sb.append("微信 ").append(cur).append(" 不在锚点表覆盖范围（")
                        .append(l.get(0)).append(" ~ ").append(l.get(l.size() - 1)).append("）");
            }

            // ② 未适配占比
            String verdict = null;
            if (total > 0) {
                double rate = (double) bad / (double) total;
                if (bad == 0) {
                    verdict = null;                                  // 全绿就别打扰
                } else if (rate < 0.2) {
                    verdict = "基本兼容（" + bad + "/" + total + " 项未适配）";
                } else if (rate < 0.5) {
                    verdict = "部分功能未适配（" + bad + "/" + total + "）· 等模块更新";
                } else {
                    verdict = "兼容性较差（" + bad + "/" + total + " 项未适配）· 先点下面的「重新自动适配」";
                }
            }
            if (verdict != null) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(verdict);
            }

            // ③ 系统版本区间
            if (!Compat.sdkVerified()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(Compat.sdkName()).append(" 超出已验证范围（Android 9–17，API ")
                        .append(Compat.SDK_MIN).append("–").append(Compat.SDK_TESTED).append("）");
            }

            return sb.length() == 0 ? null : sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static final int[] STEP_MODES = {2, 1, 3};
    private static final String[] STEP_MODE_LABELS =
            {"自动增加（每小时 +N）", "倍率（按真实步数放大）", "直接增加（加 N 步，之后照常涨）"};

    private static String stepParamLabel() {
        switch (Storage.num(Steps.K_MODE, 2)) {
            case 1:
                return (Storage.num(Steps.K_MUL, 15) / 10.0) + " 倍";
            case 3: {
                int v = Storage.num(Steps.K_TARGET, 0);
                return v > 0 ? (v + " 步") : "未设置（不加）";
            }
            default:
                return "每小时 +" + Storage.num(Steps.K_RATE, 200) + " 步";
        }
    }

    private static final String[] MODE_KEYS = {"fill", "fit", "stretch", "center", "custom"};
    private static final String[] MODE_LABELS =
            {"填充（裁剪多余）", "适应（留边）", "拉伸（变形填满）", "原图居中", "自定义尺寸"};

    private interface Pick {
        void on(int index);
    }

    private static int indexOf(int value, int[] pool) {
        for (int i = 0; i < pool.length; i++) if (pool[i] == value) return i;
        return 0;
    }

    private static int indexOfName(String value, String[] pool) {
        for (int i = 0; i < pool.length; i++) if (pool[i].equals(value)) return i;
        return 0;
    }

    private static void choose(final Activity host, String title, final String[] labels,
                               int checked, final Pick pick) {
        try {
            new android.app.AlertDialog.Builder(host)
                    .setTitle(title)
                    .setSingleChoiceItems(labels, Math.max(0, checked),
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface d, int which) {
                                    pick.on(which);
                                    d.dismiss();
                                }
                            })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable ignored) {
            toast(host, "设置失败");
        }
    }

    // ── v1.3 批量打标签流程 ─────────────────────────────────────────────────

    private static void batchLabelFlow(final Activity host) {
        if (!Prefs.onDefault(Prefs.K_BATCH_LABEL)) {
            toast(host, "请先打开「批量分类标签」开关");
            return;
        }
        final java.util.List<String[]> labels = BatchLabel.getAllLabels();
        final java.util.List<String[]> friends = BatchLabel.getFriends();
        if (friends.isEmpty()) {
            toast(host, "没读到好友（微信数据库还没就绪，稍后再试）");
            return;
        }
        final int n = labels.size();
        final String[] labelNames = new String[n + 1];
        for (int i = 0; i < n; i++) labelNames[i] = labels.get(i)[1];
        labelNames[n] = "＋ 新建标签";

        choose(host, "选择要打的标签", labelNames, 0, new Pick() {
            @Override
            public void on(int index) {
                if (index == n) {
                    askNewLabel(host, friends);
                } else {
                    pickFriends(host, labels.get(index)[1], friends);
                }
            }
        });
    }

    private static void askNewLabel(final Activity host, final java.util.List<String[]> friends) {
        try {
            final android.widget.EditText in = new android.widget.EditText(host);
            in.setHint("标签名");
            in.setSingleLine(true);
            LinearLayout box = Ui.column(host);
            int pad = Ui.dp(host, 16);
            box.setPadding(pad, pad, pad, pad);
            box.addView(in);
            new android.app.AlertDialog.Builder(host)
                    .setTitle("新建标签")
                    .setView(box)
                    .setPositiveButton("下一步", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            String name = in.getText() == null ? "" : in.getText().toString().trim();
                            if (name.isEmpty()) {
                                toast(host, "标签名不能为空");
                                return;
                            }
                            pickFriends(host, name, friends);
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable ignored) {
            toast(host, "设置失败");
        }
    }

    /** 选好友列表上限：多选对话框一次塞几百项没法用，先取前 N 个（按昵称排序）。 */
    private static final int PICK_LIMIT = 200;

    private static void pickFriends(final Activity host, final String labelName,
                                    final java.util.List<String[]> friends) {
        try {
            final int m = Math.min(friends.size(), PICK_LIMIT);
            if (friends.size() > m) {
                toast(host, "好友较多，只列前 " + PICK_LIMIT + " 个（可在微信里先建小号标签再批量）");
            }
            final String[] names = new String[m];
            for (int i = 0; i < m; i++) names[i] = friends.get(i)[1];
            final boolean[] checked = new boolean[m];
            new android.app.AlertDialog.Builder(host)
                    .setTitle("给「" + labelName + "」选好友（" + m + "）")
                    .setMultiChoiceItems(names, checked, new DialogInterface.OnMultiChoiceClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which, boolean isChecked) {
                            checked[which] = isChecked;
                        }
                    })
                    .setPositiveButton("应用", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            applyLabels(host, labelName, friends, checked);
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable ignored) {
            toast(host, "设置失败");
        }
    }

    private static void applyLabels(final Activity host, final String labelName,
                                    final java.util.List<String[]> friends, final boolean[] checked) {
        int sel = 0;
        for (boolean b : checked) if (b) sel++;
        if (sel == 0) {
            toast(host, "没选中好友");
            return;
        }
        // v1.7.24 行为降噪：这是**打到服务器的批量操作**，是这批功能里最像"营销号"的一条。
        // 单次封顶 + 每日封顶 + 随机间隔，宁可慢，也不要把账号做成一条直线。
        final int cap = Safe.low() ? 10 : 30;
        final int total = Math.min(sel, cap);
        toast(host, "开始为 " + total + " 个好友打标签"
                + (sel > cap ? "（单次上限 " + cap + "，其余请分批）" : "") + "，稍候…");
        Veil.thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 先确保标签存在（存在直接返回 id，不存在走官方 netscene 新建）
                    Integer id = BatchLabel.createLabel(labelName);
                    if (id == null) {
                        toastMain(host, "标签「" + labelName + "」创建失败，稍后再试");
                        return;
                    }
                    int ok = 0;
                    int done = 0;
                    for (int i = 0; i < checked.length; i++) {
                        if (!checked[i]) continue;
                        if (done >= cap) break;
                        if (!Safe.allow("batch", 700L, 300)) {       // 每日/间隔闸门
                            toastMain(host, "已达批量标签的节奏上限，剩下的请明天再打（低风险模式更严格）");
                            break;
                        }
                        if (BatchLabel.addLabel(friends.get(i)[0], labelName)) ok++;
                        done++;
                        try {
                            // 固定 500ms 是最容易被识别的节奏：抖到 700~1600ms
                            Thread.sleep(700L + (long) (Math.random() * 900L));
                        } catch (Throwable ignored) {
                        }
                    }
                    toastMain(host, "已为 " + ok + "/" + total + " 个好友打上「" + labelName + "」");
                } catch (Throwable t) {
                    toastMain(host, "批量打标签失败：" + t.getClass().getSimpleName());
                }
            }
        }).start();
    }

    private static void toastMain(final Activity host, final String s) {
        try {
            host.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    toast(host, s);
                }
            });
        } catch (Throwable ignored) {
            // 宿主已销毁就不提示
        }
    }

    /**
     * 直接增加的步数：不给档位，自己填。只做范围判断，上限就是「额外步数上限」那个值
     * （一开始配好的那个上限，别让填进去的数反过来超了它）。
     */
    private static void askStepBonus(final Activity host) {
        try {
            final int cap = Math.max(1000, Storage.num(Steps.K_CAP, 20000));
            final int cur = Storage.num(Steps.K_TARGET, 0);

            LinearLayout box = Ui.column(host);
            int pad = Ui.dp(host, 16);
            box.setPadding(pad, pad, pad, pad);
            // 不预填、不给默认值：留空就是"不加"，填多少加多少
            final android.widget.EditText in = numInput(host, cur, "留空 = 不增加；1 ~ " + cap + "（受「额外步数上限」约束）");
            in.setText(cur > 0 ? String.valueOf(cur) : "");
            box.addView(in);

            new android.app.AlertDialog.Builder(host)
                    .setTitle("直接增加的步数")
                    .setView(box)
                    .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            String raw = in.getText() == null ? "" : in.getText().toString().trim();
                            if (raw.isEmpty()) {                    // 留空 = 不加，别塞默认值
                                Storage.setNum(Steps.K_TARGET, 0);
                                Storage.setOn(Steps.K_ON, true);
                                toast(host, "已清空：不放任何额外步数（重进微信生效）");
                                return;
                            }
                            int v;
                            try {
                                v = Integer.parseInt(raw.replaceAll("[^0-9]", ""));
                            } catch (Throwable bad) {
                                toast(host, "只能填数字");
                                return;
                            }
                            if (v < 1) {
                                toast(host, "至少 1 步");
                                return;
                            }
                            if (v > cap) {
                                v = cap;
                                toast(host, "最多 " + cap + " 步（额外步数上限）—— 已按上限收紧，"
                                        + "要更大先去改「额外步数上限」");
                            } else {
                                toast(host, "直接加 " + v + " 步（重进微信生效）");
                            }
                            Storage.setNum(Steps.K_TARGET, v);
                            Storage.setOn(Steps.K_ON, true);
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable ignored) {
            toast(host, "设置失败");
        }
    }

    private static void askCustomSize(final Activity host) {
        try {
            LinearLayout box = Ui.column(host);
            int pad = Ui.dp(host, 16);
            box.setPadding(pad, pad, pad, pad);

            final android.widget.EditText wIn = numInput(host,
                    Storage.num(Beautify.K_BG_W, 100), "宽度 %（相对屏幕）");
            final android.widget.EditText hIn = numInput(host,
                    Storage.num(Beautify.K_BG_H, 100), "高度 %（相对屏幕）");
            box.addView(wIn);
            box.addView(hIn);

            new android.app.AlertDialog.Builder(host)
                    .setTitle("自定义背景尺寸")
                    .setView(box)
                    .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            Storage.setNum(Beautify.K_BG_W, parse(wIn, 100));
                            Storage.setNum(Beautify.K_BG_H, parse(hIn, 100));
                            Storage.setStr(Beautify.K_BG_MODE, "custom");
                            Storage.setOn(Prefs.K_THEME, true);
                            toast(host, "已设置 " + parse(wIn, 100) + "% x " + parse(hIn, 100)
                                    + "%（重进界面生效）");
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable ignored) {
            toast(host, "设置失败");
        }
    }

    private static android.widget.EditText numInput(Activity host, int value, String hint) {
        android.widget.EditText e = new android.widget.EditText(host);
        e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        e.setHint(hint);
        e.setText(String.valueOf(value));
        return e;
    }

    private static int parse(android.widget.EditText e, int def) {
        try {
            return Integer.parseInt(e.getText().toString().trim());
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static void dismissAndReopen(final Activity host) {
        try {
            showing = false;
            show(host);
        } catch (Throwable ignored) {
            // 忽略
        }
    }

    /** 全息透明的强度档位（0=关闭）。100% 只清底、文字最实；越低整窗越透。 */
    private static final String[] HOLO_LABELS = {
            "关闭", "100%（只清底 · 字最实）", "92%（默认）", "85%", "78%", "70%", "60%（最透）"};
    private static final int[] HOLO_VALUES = {0, 100, 92, 85, 78, 70, 60};

    private static String holoLabel() {
        if (!Holo.on()) return "关闭（微信界面透出桌面壁纸）";
        return Holo.percent() + "% · 已开";
    }

    private static String bgLabel() {
        String p = Storage.str(Beautify.K_BG, "");
        if (p == null || p.isEmpty()) return "未设置（点击选择图片）";
        return "已设置";
    }

    private static String alphaLabel() {
        int v = Storage.num(Beautify.K_BG_ALPHA, 200);
        for (int i = 0; i < ALPHAS.length; i++) if (ALPHAS[i] == v) return ALPHA_LABELS[i];
        return v + "/255";
    }

    private static String modeLabel() {
        return MODE_LABELS[indexOfName(Storage.str(Beautify.K_BG_MODE, "fill"), MODE_KEYS)];
    }

    private static String customLabel() {
        return Storage.num(Beautify.K_BG_W, 100) + "% x " + Storage.num(Beautify.K_BG_H, 100) + "%";
    }

    // ── 裁剪 ────────────────────────────────────────────────────────────────

    private static final String[] CROP_LABELS = {
            "整张图", "居中放大", "上方三分之一", "中间三分之一", "下方三分之一",
            "左半", "右半", "横向居中 60%", "纵向居中 60%"};
    private static final int[][] CROP_VALUES = {
            {0, 0, 100, 100}, {10, 10, 80, 80}, {0, 0, 100, 33}, {0, 33, 100, 34},
            {0, 66, 100, 34}, {0, 0, 50, 100}, {50, 0, 50, 100},
            {20, 0, 60, 100}, {0, 20, 100, 60}};

    private static String cropLabel(String kx, String ky, String kw, String kh) {
        int x = Storage.num(kx, 0), y = Storage.num(ky, 0);
        int w = Storage.num(kw, 100), h = Storage.num(kh, 100);
        for (int i = 0; i < CROP_VALUES.length; i++) {
            int[] v = CROP_VALUES[i];
            if (v[0] == x && v[1] == y && v[2] == w && v[3] == h) return CROP_LABELS[i];
        }
        return "自定义 " + x + "," + y + " " + w + "x" + h + "%";
    }

    private static void pickCrop(final Activity host, final String kx, final String ky,
                                 final String kw, final String kh) {
        choose(host, "裁剪区域", CROP_LABELS,
                indexOfName(cropLabel(kx, ky, kw, kh), CROP_LABELS), new Pick() {
                    @Override
                    public void on(int i) {
                        int[] v = CROP_VALUES[i];
                        Storage.setNum(kx, v[0]);
                        Storage.setNum(ky, v[1]);
                        Storage.setNum(kw, v[2]);
                        Storage.setNum(kh, v[3]);
                        Storage.setOn(Prefs.K_THEME, true);
                        toast(host, "已裁剪：" + CROP_LABELS[i] + "（重进界面生效）");
                    }
                });
    }

    private static String imgLabel(String key) {
        try {
            String v = Storage.str(key, "");
            return (v == null || v.isEmpty()) ? "未设置（点击选择）" : "已设置";
        } catch (Throwable ignored) {
            return "点击选择";
        }
    }

    /** 面板在宿主进程里，拿不到模块自己的资源，署名直接写常量（与 strings.xml 一致）。 */
    private static String author(Context ctx) {
        return "lex";
    }

    /** 面板在微信进程里跑，ctx.getPackageName() 是微信 —— 要显式问模块自己那一版。 */
    private static String version(Context ctx) {
        try {
            Veil.enter();        // 隐蔽开着时，自己的包查询要放行（否则永远显示兜底版本号）
            try {
                return ctx.getPackageManager()
                        .getPackageInfo(Veil.PKG, 0).versionName;
            } finally {
                Veil.exit();
            }
        } catch (Throwable t) {
            return MODULE_VERSION;
        }
    }

    /** 取不到包信息时的兜底（与 AndroidManifest 的 versionName 保持一致，单一来源 = Features）。 */
    private static final String MODULE_VERSION = Features.MODULE_VERSION;

    /** 检测面摘要：一行能看懂"现在还剩哪些口子"。 */
    private static String detectiveSummary() {
        try {
            int veil = Probe.armed("环境隐蔽");
            String base = "隐蔽 " + veil + " 处 · 栈/线程/包/文件/键 已接管";
            return Veil.ownPrefixOk() ? base : base + "（前缀未识别，栈清洗可能无效）";
        } catch (Throwable t) {
            return "读不到（" + t.getClass().getSimpleName() + "）";
        }
    }

    /** 检测面明细：逐条说清楚拦了什么、没拦什么。 */
    private static String detectiveDetail() {
        StringBuilder sb = new StringBuilder();
        sb.append("已接管：\n");
        sb.append("· 栈帧：Throwable.getStackTrace / Thread.getStackTrace / getAllStackTraces\n");
        sb.append("· 线程：模块线程一律用线程池式名字，不再出现模块前缀\n");
        sb.append("· 包名：getInstalledPackages / getInstalledApplications / getPackageInfo / getApplicationInfo\n");
        sb.append("· 文件/键：模块落过的文件与宿主 prefs 键在枚举时被摘掉\n");
        sb.append("· 探针：栈帧自检（TinkerCrashProtect）、Tinker 反制链、extra check 列表\n\n");
        sb.append("不在控制范围：\n");
        sb.append("· 框架自身的注入痕迹（/proc/self/maps、Xposed/LSPosed 组件）\n");
        sb.append("· native 层自查（Matrix 的 so 校验）—— 模块改不了\n");
        sb.append("· 服务器侧行为风控（批量操作、异常频率）—— 只能靠降噪闸门").append("\n");
        sb.append("\n当前状态：").append(Status.note("环境隐蔽"));
        sb.append("\n配置版本：").append(Storage.rev());
        return sb.toString();
    }

    /** 统一的长文本弹窗（可滚动）。 */
    private static void showText(Activity host, String title, String body) {
        try {
            android.widget.ScrollView sv = new android.widget.ScrollView(host);
            TextView tv = new TextView(host);
            tv.setText(body);
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tv.setTextColor(Ui.TEXT);
            tv.setLineSpacing(Ui.dp(host, 3), 1.05f);
            int pad = Ui.dp(host, 16);
            tv.setPadding(pad, pad, pad, pad);
            sv.addView(tv);
            new android.app.AlertDialog.Builder(host)
                    .setTitle(title)
                    .setView(sv)
                    .setPositiveButton("知道了", null)
                    .show();
        } catch (Throwable ignored) {
            toast(host, title);
        }
    }

    private static void toast(Context ctx, String s) {
        try {
            // v1.7.27：LENGTH_LONG 会盖住输入栏两秒，手机上很挡；改成 SHORT。
            // 长结论（配置没落盘之类）仍然完整输出，只是停留时间短一点。
            Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
            // 忽略
        }
    }

    private static void log(String s) {
        try {
            Log.d(T + s);
        } catch (Throwable ignored) {
            // 忽略
        }
    }
}
