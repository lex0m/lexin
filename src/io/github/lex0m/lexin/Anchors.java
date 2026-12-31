package io.github.lex0m.lexin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 锚点解析：把「功能需要的类」和「某个微信版本里那个类叫什么」解耦。
 *
 * 解析顺序（逐级回退，全部带指纹校验——宁可少一个功能，也不挂错类）：
 *   1) 本版本表        assets/anchors.json 里 versionName 精确命中
 *   2) 邻近版本表      同 major.minor 里离得最近的版本
 *   3) 本机学习缓存    上次运行时扫描出来的结果（按 versionCode 存，换版本自动作废）
 *   4) 运行时扫描      AutoScan 直接读宿主 APK 的 dex，按槽位规则找候选
 *   5) 全都不行        返回 null，调用方静默跳过该功能，不影响其它功能
 *
 * 表里的规则（slots）由 tools/gen-anchors.py 生成，Java 和 Python 共用同一套定义，
 * 不会出现两边不一致。
 */
final class Anchors {

    private static final String T = "svc-anchor: ";

    // ── 槽位 ────────────────────────────────────────────────────────────────

    /** 系统消息解析器 d(String,String,String)->Map：撤回通知的必经之路。 */
    static final String SYSMSG = "sysmsg_parser";
    /** 消息实体：带 field_msgSvrId / field_talker / field_isSend。 */
    static final String MSG = "msg";
    /** 撤回处理器本体 doRevokeMsg：8.0.80 起只有拦这里才真的保住原消息。 */
    static final String REVOKE_HANDLER = "revoke_handler";
    /** 骰子/猜拳消息构造点（发送侧）：面板点击路在 8.0.80 上不触发，只能从这里改点数。 */
    static final String DICE_BUILDER = "dice_builder";
    /** 语音路径工具（Uj(msg,talker,true) -> .amr 绝对路径）：8.0.80 = mc0.b。 */
    static final String VOICE_PATH = "voice_path";
    /** 外发消息服务（所有消息的必经之地）：8.0.80 = s61.b0#Nj(List)。 */
    static final String SEND_SERVICE = "send_service";
    /** NetSceneSendMsg 的 doScene（8.0.80 = q61.s0）：外发消息的唯一出口。 */
    static final String SEND_SCENE = "send_scene";
    /** 聊天行绑定器（版本表命中时用它做撤回标记，更省事）。 */
    static final String CHAT_BINDER = "chat_binder";
    /** 聊天列表适配器：类名长期不变，是行标记的兜底路径。 */
    static final String CHAT_ADAPTER = "chat_adapter";
    /** 随机数入口 Q(int,int)->int（骰子/猜拳改结果）。 */
    static final String RNG = "rng";
    /** 表情面板发送入口 a(View,Context,int,回调)。 */
    static final String EMOJI_PANEL = "emoji_panel";
    /** 图片浏览页。 */
    static final String GALLERY = "gallery";
    /** 关怀模式介绍页（隐蔽入口）。 */
    static final String CARE_MODE = "care_mode";
    /** 朋友圈存储层：SQL 执行口（按 SQL 文本判删除，不误伤读）。 */
    static final String SNS_DB = "sns_db";
    static final String SNS_DB2 = "sns_db2";
    /** 开屏/小程序广告判定。 */
    static final String AD_APPBRAND = "ad_appbrand";
    static final String AD_OPEN = "ad_open";
    /** 朋友圈广告：带广告常量 + (String) 构造器的那个类（8.0.78 是 plugin.sns.storage.ADInfo）。 */
    static final String SNS_AD = "sns_ad";
    /** 扫码结果处理：方法里带 MicroMsg.QBarStringHandler 日志 tag 的那个类（8.0.78 是 v74.v）。 */
    static final String QR_SCAN = "qr_scan";
    /** 微信运动：SportUtil（各家手机步数来源不同，微信自己适配过）。 */
    static final String SPORT_UTIL = "sport_util";
    /** 转发增强：长按菜单构造（注入自己的转发项）。 */
    static final String CHAT_MENU = "chat_menu";
    /** 转发增强：长按菜单点击回调。 */
    static final String CHAT_MENU_SELECT = "chat_menu_select";
    /** 转发增强：多选组件（解除多选上限）。 */
    static final String CHAT_QUICK_SELECT = "chat_quick_select";
    /** 转发增强：每种消息类型各自的菜单项构造（覆盖最全的注入点）。 */
    static final String CHAT_MENU_ITEMS = "chat_menu_items";
    /** 转发增强：往菜单里加项的方法（任何菜单项都要经过它）。 */
    static final String MM_MENU_ADD = "mm_menu_add";
    /** 微信运动：自己听计步器的那条路。 */
    static final String SPORT_DETECTOR = "sport_detector";
    /** 微信运动：推送链路听计步器的那条路。 */
    static final String SPORT_PUSH_DETECTOR = "sport_push_detector";
    // ── v1.3 自动语音转文字（调微信官方「转文字」组件） ──
    static final String TRANSFORM_COMPONENT = "transform_component";
    static final String CHAT_BIND_MVVM = "chat_bind_mvvm";
    static final String CHATTING_CONTEXT = "chatting_context";
    static final String CHATTING_ADAPTER_V3 = "chatting_adapter_v3";
    static final String API_MANAGER = "api_manager";
    // ── v1.3 悬浮聊天底栏 ──
    static final String CHAT_FOOTER = "chat_footer";
    // ── v1.3 批量分类标签 ──
    /**
     * ⚠ 不可信槽位（v1.7.3 真机实证）。
     *
     * 8.0.80 的 `com.tencent.mm.modelbase.s1` **不是网络队列**：它的方法是
     * `nativeVsync` / `startHttpTaskFromNative` / `pagFramePresentedFromNative`，
     * 属于 **XWeb 渲染内核**。挂在它上面的 hook 一次都不会命中（实测 armed=9 / hits=0）。
     *
     * 想找真正的 NetScene：类在 `com.tencent.mm.modelsimple` 包里，
     * 特征是 `doScene(NetSceneQueue, Callbacks)I`（8.0.80 候选 n1 / l1，k0 是视频号 Finder）。
     */
    static final String NET_SCENE_QUEUE = "net_scene_queue";
    static final String MM_KERNEL = "mm_kernel";
    static final String ADD_CONTACT_LABEL = "add_contact_label";
    static final String MODIFY_CONTACT_LABEL = "modify_contact_label";
    static final String CORE_STORAGE = "core_storage";
    static final String SQLITE_DB_WRAPPER = "sqlite_db_wrapper";
    // ── v1.5 隐蔽性：微信自己的三道探针（全在 Java 层可拦） ──
    /** 栈帧自检：遍历调用栈找 de.robv...XposedBridge（TinkerCrashProtect）。 */
    static final String XPOSED_CHECK = "xposed_check";
    /** Matrix 的 native hook 自查（往 libwechatcrash 等 so 里装检测）。 */
    static final String MATRIX_HOOKCHECK = "matrix_hookcheck";
    /** 服务端 sysmsg 探针分派口（ClientCheckHook / Consistency / GetAppList…）。 */
    static final String CLIENT_CHECK = "client_check";
    /** 8.0.80 补丁 dex 里额外的检测入口（栈帧日志 / checkHook 家族 / maps 扫描）。 */
    static final String STEALTH_EXTRA = "stealth_extra";

    private static final String[] ALL_SLOTS = {
            SYSMSG, MSG, REVOKE_HANDLER, VOICE_PATH, DICE_BUILDER, SEND_SERVICE, SEND_SCENE, CHAT_BINDER, CHAT_ADAPTER, RNG, EMOJI_PANEL,
            GALLERY, CARE_MODE, SNS_DB, SNS_DB2, AD_APPBRAND, AD_OPEN, SNS_AD, QR_SCAN,
            SPORT_UTIL, SPORT_DETECTOR, SPORT_PUSH_DETECTOR,
            CHAT_MENU, CHAT_MENU_SELECT, CHAT_QUICK_SELECT, CHAT_MENU_ITEMS, MM_MENU_ADD,
            TRANSFORM_COMPONENT, CHAT_BIND_MVVM, CHATTING_CONTEXT, CHATTING_ADAPTER_V3, API_MANAGER,
            CHAT_FOOTER,
            NET_SCENE_QUEUE, MM_KERNEL, ADD_CONTACT_LABEL, MODIFY_CONTACT_LABEL, CORE_STORAGE, SQLITE_DB_WRAPPER,
            XPOSED_CHECK, MATRIX_HOOKCHECK, CLIENT_CHECK,
    };

    /** 功能 -> 它需要的槽位（面板按功能报适配状态，比按槽位报更好懂）。 */
    private static final String[][] FEATURES = {
            {"消息防撤回", SYSMSG, MSG, REVOKE_HANDLER},
            {"撤回标记", CHAT_BINDER, CHAT_ADAPTER},
            {"骰子/猜拳", EMOJI_PANEL, RNG, DICE_BUILDER},
            {"自动查看原图", GALLERY},
            {"朋友圈保留", SNS_DB, SNS_DB2},
            // 开屏 / 小程序 / 朋友圈 三个广告拦截点同属「去广告」这一个开关，
            // 面板里合成一行，别让用户以为还有个独立的开关没找到。
            {"去广告", AD_APPBRAND, AD_OPEN, SNS_AD},
            {"隐蔽入口", CARE_MODE},
            {"解除扫码限制", QR_SCAN},
            {"运动步数", SPORT_UTIL, SPORT_DETECTOR, SPORT_PUSH_DETECTOR},
            // CHAT_MENU_ITEMS / MM_MENU_ADD 是历史遗留的死槽位（代码里没有任何调用方，
            // 生成器里也没有对应规则），留在 FEATURES 里只会让面板一直报"未适配"，去掉。
            {"转发增强", CHAT_MENU, CHAT_MENU_SELECT, CHAT_QUICK_SELECT},
            {"自动语音转文字", TRANSFORM_COMPONENT, CHAT_BIND_MVVM, CHATTING_CONTEXT, CHATTING_ADAPTER_V3, API_MANAGER},
            {"悬浮聊天底栏", CHAT_FOOTER},
            {"批量分类标签", NET_SCENE_QUEUE, MM_KERNEL, ADD_CONTACT_LABEL, MODIFY_CONTACT_LABEL, CORE_STORAGE, SQLITE_DB_WRAPPER},
            // v1.5：三道探针都拦住才算「环境隐蔽」达标（面板一行，不单独拆开关）。
            {"环境隐蔽", XPOSED_CHECK, MATRIX_HOOKCHECK, CLIENT_CHECK},
    };

    // ── 状态 ────────────────────────────────────────────────────────────────

    private static final Object LOCK = new Object();
    private static final Map<String, List<Class<?>>> cache = new ConcurrentHashMap<>();
    private static final Map<String, String> source = new ConcurrentHashMap<>();

    private static volatile JSONObject rules;
    private static volatile JSONObject versions;
    private static volatile String versionIdentity = "";
    private static volatile JSONObject learned;
    private static volatile boolean loaded = false;
    private static volatile boolean tableOk = false;
    /** 已经尝试过几次 init（见 {@link #MAX_ATTEMPTS} 的注释）。 */
    private static volatile int attempts = 0;
    /** 重试上限：读表是纯内存/zip 操作，多试几次没有副作用；但也不能无限试（每次都要走一次 PackageManager 查询）。 */
    private static final int MAX_ATTEMPTS = 4;

    static void init() {
        WxVersion.init(Features.app);
        String identity = WxVersion.cacheKey();
        if (loaded && java.util.Objects.equals(versionIdentity, identity)) return;
        synchronized (LOCK) {
            if (!java.util.Objects.equals(versionIdentity, identity)) {
                versionIdentity = identity;
                cache.clear();
                source.clear();
                learned = readLearned();
            }
            if (loaded) return;
            attempts++;
            try {
                String text = Assets.anchorText();   // v1.6：加密表优先，明文仅降级
                if (text != null) {
                    JSONObject root = new JSONObject(text);
                    rules = root.optJSONObject("slots");
                    versions = root.optJSONObject("versions");
                    tableOk = rules != null && versions != null;
                }
            } catch (Throwable t) {
                Log.d(T + "table broken: " + t.getClass().getSimpleName());
            }
            learned = readLearned();
            // ★ v1.7 修（C-01）：以前这里无条件 loaded=true —— 只要第一次没读到表
            //   （典型场景：免 root 内嵌模式下 getApplicationInfo 拿不到模块路径、initZygote 也没被调），
            //   本进程就**永久**认定"没有锚点表"，后面 AutoScan 扫完补装读到的还是空表，
            //   于是全部功能静默哑掉、没有任何自愈机会（正是"面板全绿、功能全哑"的底层原因之一）。
            //   现在：读到表就封口；没读到就留着下次再试，试满 MAX_ATTEMPTS 才放弃。
            if (tableOk || attempts >= MAX_ATTEMPTS) loaded = true;
            Log.d(T + "table=" + tableOk + " attempts=" + attempts + " versions=" + knownVersions());
        }
    }

    /**
     * 强制再试一次读表（AutoScan 扫完、换 loader、配置到位时调用）。
     *
     * 为什么需要独立入口：{@link #init()} 的封口判断在 synchronized 里，
     * 调用方没法自己判断"要不要重试"，只能通过这个入口表达"现在的环境变了，值得再读一次"。
     */
    static void retry() {
        if (tableOk) return;
        loaded = false;
        attempts = Math.max(0, attempts - 1);   // 不让一次 retry 白吃掉一次配额
        init();
    }


    // ── 解析 ────────────────────────────────────────────────────────────────

    /** 槽位的第一个可用类；解析不到返回 null。 */
    static Class<?> cls(String slot) {
        List<Class<?>> l = all(slot);
        return l.isEmpty() ? null : l.get(0);
    }

    /** 槽位对应的全部类（sns_db 这类一个版本里可能有多个库对象）。 */
    static List<Class<?>> all(String slot) {
        init(); // 查询失败后版本恢复时，不能继续复用未知版本阶段的空缓存。
        List<Class<?>> c = cache.get(slot);
        if (c != null) return c;
        synchronized (LOCK) {
            c = cache.get(slot);
            if (c != null) return c;
            c = resolve(slot);
            cache.put(slot, c);
            if (c.isEmpty()) {
                // 只有"有规则可扫"的槽位才值得触发扫描。没有规则的槽位（如历史遗留的
                // chat_menu_items / mm_menu_add）扫也扫不出来，却会让 AutoScan 每次冷启
                // 把所有 dex 读一遍（CPU/IO 尖峰 + 明显的检测面）。
                boolean scannable = rule(slot) != null;
                if (scannable) AutoScan.markUnresolved(slot);
                Log.d(T + (scannable ? "unresolved " : "no-rule ") + slot
                        + " on " + WxVersion.name());
            }
            return c;
        }
    }

    static boolean ok(String slot) {
        return !all(slot).isEmpty();
    }

    /**
     * 只查缓存/版本表/学习缓存，不触发 DexKit 现扫。
     * 面板摘要与诊断导出跑在 UI/诊断线程，DexKit 的 findClasses 没有硬超时，
     * 表外槽位可能卡住整个诊断包导出；现扫交给后台 AutoScan/功能安装路径。
     */
    private static boolean okNoScan(String slot) {
        init();
        List<Class<?>> c = cache.get(slot);
        if (c != null) return !c.isEmpty();
        List<Class<?>> out = verifyAll(slot, fromVersion(slot, WxVersion.tableName()), "table");
        if (out.isEmpty()) {
            for (String v : nearby(WxVersion.tableName())) {
                out = verifyAll(slot, fromVersion(slot, v), v);
                if (!out.isEmpty()) break;
            }
        }
        if (out.isEmpty()) out = verifyAll(slot, learnedName(slot), "learned");
        if (out.isEmpty()) out = verifyAll(slot, AutoScan.candidates(slot), "scan");
        if (!out.isEmpty()) {
            synchronized (LOCK) {
                if (!cache.containsKey(slot)) cache.put(slot, out);
            }
        }
        return !out.isEmpty();
    }

    static String name(String slot) {
        Class<?> c = cls(slot);
        return c == null ? null : c.getName();
    }

    private static List<Class<?>> resolve(String slot) {
        init();
        List<Class<?>> out = verifyAll(slot, fromVersion(slot, WxVersion.tableName()), "table");
        if (!out.isEmpty()) return out;
        for (String v : nearby(WxVersion.tableName())) {
            out = verifyAll(slot, fromVersion(slot, v), v);
            if (!out.isEmpty()) return out;
        }
        out = verifyAll(slot, learnedName(slot), "learned");
        if (!out.isEmpty()) return out;
        // v1.7.9：DexKit 按特征串现找（wcx / WeKit 的核心做法）。
        // 只在"当前版本表里没有这个槽位"时启用 —— 见 dexCandidates 里的安全阀说明。
        out = verifyAll(slot, dexCandidates(slot), "dexkit");
        if (!out.isEmpty()) return out;
        out = verifyAll(slot, AutoScan.candidates(slot), "scan");
        return out;
    }

    /**
     * DexKit 兜底的进程内预算（v1.7.27 改成"按耗时"而不是"按次数"）。
     *
     * 为什么改：以前是"一次启动最多试 8 个槽位"，可这 8 次里可能有一半是空扫 ——
     * 在**不在锚点表里的微信版本**（8.0.4x~8.0.70、8.0.81+）上，一共二十多个槽位等着扫，
     * 8 次根本不够，而表内版本通常一次都不需要扫。现在按"耗时上限"控制：
     * 表内版本 600ms（几乎立刻结束），表外版本 2500ms（够扫完绝大多数特征槽位），
     * 且 native 不可用（32 位 / so 缺失）时直接不进这条路。
     */
    private static final java.util.concurrent.atomic.AtomicLong DEX_DEADLINE =
            new java.util.concurrent.atomic.AtomicLong(0L);

    private static boolean dexBudget() {
        if (!DexFind.available()) return false;          // 32 位/so 缺失：别每次都抛一遍再吞掉
        long now = System.currentTimeMillis();
        long d = DEX_DEADLINE.get();
        if (d == 0L) {
            long span = tableCovered() ? 600L : 2500L;
            long want = now + span;
            // 两个线程同时进来时只有一个人能设初值，另一个直接用
            if (DEX_DEADLINE.compareAndSet(0L, want)) d = want;
            else d = DEX_DEADLINE.get();
        }
        return now < d;
    }

    /**
     * DexKit 兜底候选（v1.7.9）。
     *
     * 借 wcx / WeKit 的核心做法：**不靠版本号表，按字符串特征在运行时 dex 里现找**。
     * 他们能在 8.0.8x 上跑，靠的就是这一条，而不是维护一张越写越长的版本映射。
     *
     * ★ 安全阀（很重要）：
     *   ① 只有「当前微信版本在这份表里**没有**该槽位」时才启用。
     *      现役版本的映射是逐版人工验过的，绝不能让 DexKit 去覆盖；
     *   ② 只对 anchors.json 里**带 strings** 的槽位生效（40 个里 25 个有）；
     *   ③ DexKit 只返回类名、不含方法名 —— 对"类对、方法搬了"的槽位，
     *      {@link #entryWithMethod(String)} 会拿不到方法而**安全失败**，不会挂错。
     */
    private static List<String> dexCandidates(String slot) {
        try {
            if (versions != null) {
                JSONObject v = versions.optJSONObject(WxVersion.tableName());
                JSONObject s = v == null ? null : v.optJSONObject("slots");
                if (s != null && s.opt(slot) != null) return new ArrayList<>();   // 表里有 → 不碰
            }
            JSONObject def = rules == null ? null : rules.optJSONObject(slot);
            if (def == null) return new ArrayList<>();
            JSONArray arr = def.optJSONArray("strings");
            if (arr == null || arr.length() == 0) return new ArrayList<>();
            List<String> want = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, null);
                if (s != null && !s.isEmpty()) want.add(s);
            }
            if (want.isEmpty()) return new ArrayList<>();
            // 预算闸：按耗时控制（见 dexBudget）。表外版本给 2.5 秒，表内版本 0.6 秒，
            // 保证"老版本用户能多适配几项"和"新版本用户不为兜底买单"同时成立。
            if (!dexBudget()) return new ArrayList<>();
            String pkg = def.optString("pkg", "");
            // exact=false：锚点表里的 strings 是**日志前缀片段**（如 "doRevokeMsg revokeFlag="），
            // 用 usingEqStrings 精确匹配必然 0 命中（真机验证过一次，兜底链看着跑完其实没找着）。
            List<String> found = DexFind.findClasses(Features.loader,
                    pkg == null || pkg.isEmpty() ? null : pkg, false,
                    want.toArray(new String[0]));
            if (!found.isEmpty()) Log.d(T + "dexkit " + slot + " -> " + found);
            return found;
        } catch (Throwable t) {
            Log.d(T + "dexkit failed " + slot + ": " + t.getClass().getSimpleName());
            return new ArrayList<>();
        }
    }

    private static List<String> fromVersion(String slot, String version) {
        List<String> out = new ArrayList<>();
        if (version == null || version.isEmpty() || versions == null) return out;
        try {
            JSONObject v = versions.optJSONObject(version);
            JSONObject s = v == null ? null : v.optJSONObject("slots");
            if (s == null) return out;
            Object val = s.opt(slot);
            if (val instanceof String) {
                out.add((String) val);
            } else if (val instanceof JSONArray) {
                JSONArray arr = (JSONArray) val;
                for (int i = 0; i < arr.length(); i++) {
                    String n = arr.optString(i, null);
                    if (n != null) out.add(n);
                }
            }
        } catch (Throwable ignored) {
            // 表坏了就当没有
        }
        return out;
    }

    private static List<String> learnedName(String slot) {
        return fromJson(learned, slot);
    }

    private static List<String> fromJson(JSONObject o, String slot) {
        List<String> out = new ArrayList<>();
        if (o == null) return out;
        try {
            Object val = o.opt(slot);
            if (val instanceof String) {
                out.add((String) val);
            } else if (val instanceof JSONArray) {
                JSONArray arr = (JSONArray) val;
                for (int i = 0; i < arr.length(); i++) {
                    String n = arr.optString(i, null);
                    if (n != null) out.add(n);
                }
            }
        } catch (Throwable ignored) {
            // 忽略
        }
        return out;
    }

    /** 版本表回退顺序：先比当前低的最接近版本，再比当前高的最接近版本。 */
    private static List<String> nearby(String v) {
        List<String> out = new ArrayList<>();
        if (versions == null || v == null || v.isEmpty()) return out;
        try {
            final int[] me = WxVersion.parse(v);
            List<String> keys = new ArrayList<>();
            Iterator<String> it = versions.keys();
            while (it.hasNext()) keys.add(it.next());
            Collections.sort(keys, new java.util.Comparator<String>() {
                @Override
                public int compare(String a, String b) {
                    return rank(a, me) - rank(b, me);
                }

                private int rank(String k, int[] me) {
                    int[] p = WxVersion.parse(k);
                    if (p[0] != me[0] || p[1] != me[1]) return 900;
                    int d = p[2] - me[2];
                    // v1.6：只回退相邻两个小版本。以前任意远都算候选，8.0.80 缺项时会
                    // 拿 8.0.72 的类名去撞——旧类常常还在，指纹过、语义早就变了。
                    if (d < -2 || d > 2) return 900;
                    return d == 0 ? 899 : (d < 0 ? -d : 100 + d);
                }
            });
            for (String k : keys) {
                if (!k.equals(v) && rank2(k, me) < 900) out.add(k);
            }
        } catch (Throwable ignored) {
            // 回退顺序算不出来就只用精确表
        }
        return out;
    }

    private static int rank2(String k, int[] me) {
        int[] p = WxVersion.parse(k);
        if (p[0] != me[0] || p[1] != me[1]) return 900;
        int d = p[2] - me[2];
        if (d < -2 || d > 2) return 900;      // 同 rank()：只认相邻两个小版本
        return d == 0 ? 899 : (d < 0 ? -d : 100 + d);
    }

    // ── 校验 ────────────────────────────────────────────────────────────────

    private static List<Class<?>> verifyAll(String slot, List<String> names, String from) {
        List<Class<?>> out = new ArrayList<>();
        if (names == null || names.isEmpty()) return out;
        for (String n : names) {
            Class<?> c = verify(slot, n, from);
            if (c != null && !out.contains(c)) out.add(c);
        }
        return out;
    }

    /** 表里可能是 "com.foo.Bar#a"（带方法名）—— 取类名部分。 */
    static String classNameOf(String entry) {
        if (entry == null) return null;
        int i = entry.indexOf('#');
        return i < 0 ? entry : entry.substring(0, i);
    }

    /** 表里 "com.foo.Bar#a" 的方法名部分（没有就返回 null）。 */
    static String methodNameOf(String entry) {
        if (entry == null) return null;
        int i = entry.indexOf('#');
        return i < 0 ? null : entry.substring(i + 1);
    }

    /**
     * 找一个槽位里「带方法名」且**方法真的存在**的记录，返回 类名#方法名。
     *
     * v1.6：以前只挑第一个带 # 的串，不管方法在不在。voice_path 这种给了两个候选的槽位，
     * 第一个候选的方法可能早就没了 —— 调用方会拿着一个死方法名去挂，然后"成功但没效果"。
     */
    static String entryWithMethod(String slot) {
        init();
        for (String src : candidates(slot)) {
            if (src == null || !src.contains("#")) continue;
            String cn = classNameOf(src);
            String mn = methodNameOf(src);
            if (cn == null || mn == null || mn.isEmpty()) continue;
            try {
                Class<?> c = Loaders.load(cn);
                if (c != null && hasNamedMethod(c, mn)) return src;
            } catch (Throwable ignored) {
                // 下一个候选
            }
        }
        return null;
    }

    /** 依次尝试：当前版本 → 邻近版本（拿到第一份非空即可）。 */
    private static List<String> candidates(String slot) {
        List<String> out = fromVersion(slot, WxVersion.tableName());
        if (!out.isEmpty()) return out;
        for (String v : nearby(WxVersion.tableName())) {
            out = fromVersion(slot, v);
            if (!out.isEmpty()) return out;
        }
        return out;
    }

    private static Class<?> verify(String slot, String entry, String from) {
        String className = classNameOf(entry);
        // 表里写成 "类#方法" 时，方法名也是锚点的一部分。以前这里只取类名、
        // 把方法名丢掉（entryWithMethod 只在两个功能里用）—— 类对了、方法搬了照样算命中。
        String methodName = methodNameOf(entry);
        if (className == null || className.isEmpty()) return null;
        try {
            // v1.6.2：不要在单一 loader 上吊死（Tinker 的补丁类在另一个 loader 里）。
            // 按「运行时优先」的顺序逐个 loader 试，拿到真正在用的那一份。
            Class<?> c = Loaders.load(className);
            if (c == null) return null;
            if (!fingerprintOk(slot, c)) {
                Log.d(T + "fingerprint mismatch " + slot + " -> " + className);
                return null;
            }
            if (methodName != null && !methodName.isEmpty() && !hasNamedMethod(c, methodName)) {
                Log.d(T + "method gone " + slot + " -> " + className + "#" + methodName);
                return null;
            }
            source.put(slot, from);
            // v1.7.27：现找出来的结果必须落盘。以前每次冷启动都重新扫一遍，
            // 在表外版本上等于把 2.5 秒预算反复花在同一批槽位上（而且每次都只来得及扫前几个）。
            if (("dexkit".equals(from) || "scan".equals(from)) && methodName == null) {
                learn(slot, className);
            }
            Log.d(T + "resolved " + slot + " -> " + className + " (" + from + ")"
                    + " loader=" + c.getClassLoader());
            return c;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 槽位指纹：规则里写什么查什么，规则没写就只要类存在。 */
    static boolean fingerprintOk(String slot, Class<?> c) {
        init();
        if (rules == null) return true;
        try {
            JSONObject r = rules.optJSONObject(slot);
            if (r == null) return true;

            String exact = r.optString("exact", "");
            if (!exact.isEmpty()) return exact.equals(c.getName());

            String pkg = r.optString("pkg", "");
            if (!pkg.isEmpty() && !c.getName().startsWith(pkg)) return false;

            String simple = r.optString("simple", "");
            if (!simple.isEmpty()) {
                String cn = c.getName();
                String tail = cn.substring(cn.lastIndexOf('.') + 1);
                if (!tail.matches(simple)) return false;
            }

            String fields = r.optString("fields", "");
            if (!fields.isEmpty()) {
                for (String f : fields.split(",")) {
                    if (fieldDeep(c, f.trim()) == null) return false;
                }
            }

            String fp = r.optString("method", "");
            if (!fp.isEmpty() && !hasMethod(c, fp)) return false;
            String cfp = r.optString("ctor", "");
            if (!cfp.isEmpty() && !hasCtor(c, cfp)) return false;
            String fp2 = r.optString("method2", "");
            if (!fp2.isEmpty() && !hasMethod(c, fp2)) return false;
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Field fieldDeep(Class<?> owner, String name) {
        Class<?> c = owner;
        while (c != null && c != Object.class) {
            try {
                return c.getDeclaredField(name);
            } catch (Throwable ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    /** 指纹格式：name(param,param):ret，写 * 表示任意类型；name 为 <init> 时按构造器查。 */
    static boolean hasMethod(Class<?> c, String fp) {
        try {
            int lp = fp.indexOf('(');
            int rp = fp.lastIndexOf(')');
            int colon = fp.indexOf(':', rp);
            if (lp < 0 || rp < 0 || colon < 0) return false;
            String name = fp.substring(0, lp).trim();
            // 构造器不在 getDeclaredMethods() 里 —— 指纹里写 <init> 必须走构造器那条路，
            // 否则 Java 侧永远判定"不匹配"（生成器是解析 dex，构造器在方法表里，两边会打架）。
            if ("<init>".equals(name)) return hasCtor(c, fp);
            String inner = fp.substring(lp + 1, rp);
            String[] params = inner.isEmpty() ? new String[0] : inner.split(",");
            String ret = fp.substring(colon + 1).trim();

            for (Method m : c.getDeclaredMethods()) {
                if (!"*".equals(name) && !m.getName().equals(name)) continue;   // 方法名支持 * 通配
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length != params.length) continue;
                boolean match = true;
                for (int i = 0; i < pt.length && match; i++) {
                    match = typeMatch(params[i].trim(), pt[i]);
                }
                if (match) match = typeMatch(ret, m.getReturnType());
                if (match) return true;
            }
        } catch (Throwable ignored) {
            // 拿不到方法就当不匹配
        }
        return false;
    }

    /** 类里（含父类）有没有这个名字的方法 —— 表里 "#方法" 用它做二次校验。 */
    static boolean hasNamedMethod(Class<?> c, String name) {
        Class<?> k = c;
        while (k != null && k != Object.class) {
            try {
                for (Method m : k.getDeclaredMethods()) {
                    if (name.equals(m.getName())) return true;
                }
            } catch (Throwable ignored) {
                // 拿不到就继续往上
            }
            k = k.getSuperclass();
        }
        return false;
    }

    /** 构造器指纹：<init>(java.lang.String):void —— 构造器不在 getDeclaredMethods 里，得单独查。 */
    static boolean hasCtor(Class<?> c, String fp) {
        try {
            int lp = fp.indexOf('(');
            int rp = fp.lastIndexOf(')');
            if (lp < 0 || rp < 0) return false;
            String inner = fp.substring(lp + 1, rp);
            String[] params = inner.isEmpty() ? new String[0] : inner.split(",");
            for (java.lang.reflect.Constructor<?> ct : c.getDeclaredConstructors()) {
                Class<?>[] pt = ct.getParameterTypes();
                if (pt.length != params.length) continue;
                boolean match = true;
                for (int i = 0; i < pt.length && match; i++) {
                    match = typeMatch(params[i].trim(), pt[i]);
                }
                if (match) return true;
            }
        } catch (Throwable ignored) {
            // 不匹配
        }
        return false;
    }

    private static boolean typeMatch(String expected, Class<?> actual) {
        if ("*".equals(expected)) return true;
        if (actual == null) return false;
        if (expected.equals(actual.getName()) || expected.equals(actual.getSimpleName())) return true;
        // 数组类型必须走 getCanonicalName()：数组的 getName() 是 "[Ljava.lang.Object;"、
        // getSimpleName() 是 "Object[]"，指纹里写的是 "java.lang.Object[]" —— 只比前两个永远不匹配。
        return expected.equals(actual.getCanonicalName());
    }

    // ── 学习缓存 ─────────────────────────────────────────────────────────────

    private static JSONObject readLearned() {
        try {
            String cacheKey = key();
            if (cacheKey == null) return null;
            String s = Storage.str(cacheKey, "");
            if (s == null || s.isEmpty()) return null;
            return new JSONObject(s);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 扫描命中就落盘，下次启动零成本。 */
    static void learn(String slot, String className) {
        try {
            JSONObject cur = learned == null ? new JSONObject() : new JSONObject(learned.toString());
            List<String> have = fromJson(cur, slot);
            if (!have.contains(className)) have.add(className);
            JSONArray arr = new JSONArray();
            for (String n : have) arr.put(n);
            cur.put(slot, arr.length() == 1 ? arr.getString(0) : arr);
            learned = cur;
            String cacheKey = key();
            if (cacheKey != null) Storage.setStr(cacheKey, cur.toString());
        } catch (Throwable ignored) {
            // 缓存写不进去也不影响本次运行
        }
    }

    /** 含版本名与完整 longVersionCode；未知版本不读写跨版本共享缓存。 */
    private static String key() {
        return WxVersion.cacheKey();
    }

    // ── 面板要用的展示接口 ───────────────────────────────────────────────────

    static String source(String slot) {
        String s = source.get(slot);
        return s == null ? "-" : s;
    }

    /**
     * 各解析来源的计数（v1.7.9）。
     *
     * 写进 status.txt 头部，回答一个以前只能翻日志才知道的问题：
     * **这些类名到底是从静态表来的，还是 DexKit 现找的？**
     *
     * 现在尤其重要：DexKit 兜底是新加的一档，没有这个计数就无法证明它真的接管过。
     * 归类规则：`table` / `learned` / `dexkit` / `scan` 原样，其余（形如 8.0.79）都算 near by 回退。
     */
    static String sourceSummary() {
        try {
            int table = 0, near = 0, learnedN = 0, dex = 0, scan = 0;
            for (Map.Entry<String, String> e : source.entrySet()) {
                String v = e.getValue();
                if (v == null) continue;
                if ("table".equals(v)) table++;
                else if ("dexkit".equals(v)) dex++;
                else if ("learned".equals(v)) learnedN++;
                else if ("scan".equals(v)) scan++;
                else near++;
            }
            StringBuilder sb = new StringBuilder();
            if (table > 0) sb.append("table").append(table);
            if (near > 0) sb.append(sb.length() > 0 ? "," : "").append("nearby").append(near);
            if (learnedN > 0) sb.append(sb.length() > 0 ? "," : "").append("learned").append(learnedN);
            if (dex > 0) sb.append(sb.length() > 0 ? "," : "").append("dexkit").append(dex);
            if (scan > 0) sb.append(sb.length() > 0 ? "," : "").append("scan").append(scan);
            return sb.length() == 0 ? "none" : sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }

    /**
     * 诊断导出用：逐功能列出槽位命中情况（面板只给摘要，摘要看不出「哪个槽位没解析到」）。
     * 一行一个功能，✔/✘ 后面跟槽位名。
     */
    static String detail() {
        StringBuilder sb = new StringBuilder(1024);
        try {
            for (String[] f : FEATURES) {
                sb.append(f[0]).append(": ");
                boolean any = false;
                for (int i = 1; i < f.length; i++) {
                    boolean yes = false;
                    try {
                    yes = okNoScan(f[i]);
                    } catch (Throwable ignored) {
                        // 单槽位失败继续
                    }
                    sb.append(yes ? "\u2714" : "\u2718").append(f[i]).append(' ');
                    any |= yes;
                }
                if (!any) sb.append("（未命中）");
                sb.append('\n');
            }
        } catch (Throwable t) {
            sb.append("槽位详情读取失败: ").append(t.getClass().getSimpleName()).append('\n');
        }
        return sb.toString();
    }

    /** 面板顶部的适配摘要。 */
    static String summary() {
        init();
        int okFeatures = 0;
        List<String> miss = new ArrayList<>();
        for (String[] f : FEATURES) {
            boolean yes = false;
            for (int i = 1; i < f.length; i++) {
                if (okNoScan(f[i])) {
                    yes = true;
                    break;
                }
            }
            if (yes) okFeatures++;
            else miss.add(f[0]);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("微信 ").append(WxVersion.label())
                .append(" · 功能适配 ").append(okFeatures).append('/').append(FEATURES.length);
        if (!tableOk) sb.append("（版本表未加载）");
        if (!miss.isEmpty()) {
            sb.append("\n未适配：");
            for (int i = 0; i < miss.size(); i++) {
                if (i > 0) sb.append('、');
                sb.append(miss.get(i));
            }
        }
        return sb.toString();
    }

    /** 每个功能的适配状态，给面板逐行显示。 */
    static Map<String, String> features() {
        Map<String, String> out = new LinkedHashMap<>();
        for (String[] f : FEATURES) {
            StringBuilder detail = new StringBuilder();
            for (int i = 1; i < f.length; i++) {
                if (detail.length() > 0) detail.append(" · ");
                detail.append(label(f[i])).append(okNoScan(f[i]) ? "✓" : "✗");
            }
            out.put(f[0], detail.toString());
        }
        return out;
    }

    static String label(String slot) {
        if (SYSMSG.equals(slot)) return "撤回解析";
        if (MSG.equals(slot)) return "消息实体";
        if (CHAT_BINDER.equals(slot)) return "行绑定";
        if (CHAT_ADAPTER.equals(slot)) return "聊天列表";
        if (RNG.equals(slot)) return "随机数";
        if (EMOJI_PANEL.equals(slot)) return "表情面板";
        if (GALLERY.equals(slot)) return "图片浏览";
        if (CARE_MODE.equals(slot)) return "入口页面";
        if (SNS_DB.equals(slot)) return "朋友圈库";
        if (SNS_DB2.equals(slot)) return "朋友圈库2";
        if (AD_APPBRAND.equals(slot)) return "小程序广告";
        if (AD_OPEN.equals(slot)) return "开屏广告";
        if (SNS_AD.equals(slot)) return "朋友圈广告";
        if (QR_SCAN.equals(slot)) return "扫码处理";
        if (SPORT_UTIL.equals(slot)) return "步数工具";
        if (CHAT_MENU.equals(slot)) return "长按菜单";
        if (CHAT_MENU_SELECT.equals(slot)) return "菜单点击";
        if (CHAT_QUICK_SELECT.equals(slot)) return "多选组件";
        if (CHAT_MENU_ITEMS.equals(slot)) return "类型菜单项";
        if (MM_MENU_ADD.equals(slot)) return "菜单加项";
        if (SPORT_DETECTOR.equals(slot)) return "步数监听";
        if (SPORT_PUSH_DETECTOR.equals(slot)) return "步数推送监听";
        if (TRANSFORM_COMPONENT.equals(slot)) return "转文字组件";
        if (CHAT_BIND_MVVM.equals(slot)) return "消息绑定";
        if (CHATTING_CONTEXT.equals(slot)) return "聊天上下文";
        if (CHATTING_ADAPTER_V3.equals(slot)) return "聊天适配器";
        if (API_MANAGER.equals(slot)) return "组件管理器";
        if (CHAT_FOOTER.equals(slot)) return "聊天输入栏";
        if (NET_SCENE_QUEUE.equals(slot)) return "网络队列";
        if (MM_KERNEL.equals(slot)) return "内核入口";
        if (ADD_CONTACT_LABEL.equals(slot)) return "建标签";
        if (MODIFY_CONTACT_LABEL.equals(slot)) return "改标签";
        if (CORE_STORAGE.equals(slot)) return "核心存储";
        if (SQLITE_DB_WRAPPER.equals(slot)) return "数据库";
        return slot;
    }

    /**
     * 槽位在表里的原始条目（可能是 "类#方法"）。用于那些需要自己按方法挂的检测点。
     * 只读当前版本 + 邻近版本，不做类解析。
     */
    static java.util.List<String> raw(String slot) {
        init();
        return candidates(slot);
    }

    static String[] slots() {
        return ALL_SLOTS.clone();
    }

    static JSONObject rule(String slot) {
        init();
        try {
            return rules == null ? null : rules.optJSONObject(slot);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Set<String> knownVersions() {
        Set<String> out = new TreeSet<>();
        try {
            if (versions != null) {
                Iterator<String> it = versions.keys();
                while (it.hasNext()) out.add(it.next());
            }
        } catch (Throwable ignored) {
            // 空表
        }
        return out;
    }

    /**
     * 扫描完成后清掉「解析失败」留下的空缓存。
     *
     * v1.5 的坑：{@link #all} 把空列表也 put 进 cache，AutoScan 扫完 → Features.retryDeferred
     * 重新调 install → all() 读到的还是那份空缓存，**扫描等于白扫**（补装必然失败）。
     * 只有源码缓存、没有命中结果时才清，已解析成功的槽位保持不动。
     */
    /** 换 ClassLoader 后用：所有已解析的类都作废（可能来自 base dex，而不是热修后的运行时 dex）。 */
    static void clearCacheOnly() {
        synchronized (LOCK) {
            cache.clear();
            source.clear();
            DEX_DEADLINE.set(0L);      // 换代了，重新给一次预算
        }
    }

    static void clearMisses() {
        synchronized (LOCK) {
            List<String> drop = new ArrayList<>();
            for (Map.Entry<String, List<Class<?>>> e : cache.entrySet()) {
                if (e.getValue() == null || e.getValue().isEmpty()) drop.add(e.getKey());
            }
            for (String k : drop) cache.remove(k);
        }
    }

    /**
     * 当前微信版本是否在锚点表的 versions 里（v1.7.27）。
     *
     * 面板/诊断要回答一个问题：**这套适配是查表来的，还是按 dex 特征现找的？**
     * 不在表里的版本（8.0.4x~8.0.70、8.0.81+）只有现找，命中率天然低一些，
     * 这句话决定用户看到的"未适配"该不该当成 bug。
     */
    static boolean tableCovered() {
        try {
            init();
            String v = WxVersion.tableName();
            return versions != null && v != null && !v.isEmpty()
                    && versions.optJSONObject(v) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 本机学习缓存里有几项（换版本自动作废，所以是"这一版已适配多少"的直接证据）。 */
    static int learnedCount() {
        try {
            JSONObject l = learned;
            return l == null ? 0 : l.length();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 面板「重新适配」：清掉内存与学习缓存，触发重扫。 */
    static void forget() {
        synchronized (LOCK) {
            cache.clear();
            source.clear();
            learned = null;
            String cacheKey = key();
            if (cacheKey != null) Storage.setStr(cacheKey, "");
            AutoScan.reset();
            // 重扫要重新登记「哪些槽位没解析出来」：reset() 把 unresolved 清空后，
            // AutoScan.schedule() 会因为「没有待办」直接返回 —— 面板那个按钮以前是假的。
            for (String slot : ALL_SLOTS) {
                if (rule(slot) != null) AutoScan.markUnresolved(slot);
            }
        }
    }

    private Anchors() {}
}
