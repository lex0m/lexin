package io.github.lex0m.lexin;

import android.content.Context;
import android.os.Build;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 运行环境探测与**自动适配**（v1.7.27）。
 *
 * <p>为什么要有这一层：模块最终要跑在别人的手机上 —— 不同厂商 ROM、Android 9~16、
 * 微信 8.0.4x~8.0.9x、root 框架（LSPosed / Vector / EdXposed）与免 root 框架
 * （LSPatch / NPatch / 太极）以及"完全没装框架"。这些差异以前散在
 * {@link Compat}（系统/框架形态）、{@link DexFind}（native 是否可用）、
 * {@link Anchors}（版本表覆盖）里，面板只能看到一句"环境快照"，
 * 出问题时无法判断"是这台机器不行，还是这项功能不行"。
 *
 * <p>这一层只做三件事，且**全部只读、全部不抛**：
 * <ol>
 *   <li><b>探测</b>：把会影响行为的差异一次性探清楚（系统 / ROM / ABI / 多用户 /
 *       框架能力 / 内嵌形态 / 宿主 loader / 屏幕 / 深色 / 通知授权）；</li>
 *   <li><b>决策</b>：把探测结果变成 {@code policy()} 里那几个布尔开关，供功能侧与面板
 *       自动降级（不是靠品牌名硬编码"某某 ROM 不支持"）；</li>
 *   <li><b>解释</b>：{@link #report()} 生成人能看懂的一段话，进面板「兼容性」卡与诊断包，
 *       换设备出问题时第一眼就能排除一半可能。</li>
 * </ol>
 *
 * <p>与 {@link Compat} 的分工：Compat 回答"我是什么形态"（内嵌/独立、API 名），
 * Env 回答"在这个形态下我能做什么、该自动关掉什么"。
 */
final class Env {

    private static final String T = "svc-env: ";

    // ── 框架品牌（只用于解释；能力仍然逐项探测） ──────────────────────────────

    static final String FW_NONE = "未装框架";
    static final String FW_LSPOSED = "LSPosed";
    static final String FW_VECTOR = "Vector";
    static final String FW_EDXPOSED = "EdXposed";
    static final String FW_TAICHI = "太极/虚拟空间";
    static final String FW_EMBEDDED = "内嵌（LSPatch/NPatch）";
    static final String FW_API_ONLY = "Xposed API（实现未确认）";
    static final String FW_MODULE = "模块进程";

    // ── 状态 ──────────────────────────────────────────────────────────────────

    private static volatile boolean inited = false;
    private static volatile Context ctx;

    private static volatile int api = 0;
    private static volatile String rom = "";
    private static volatile String brand = "";
    private static volatile String model = "";
    private static volatile String abi = "";
    private static volatile boolean abi64 = false;
    private static volatile int userId = 0;

    private static volatile String fw = "";
    private static volatile int fwApi = 0;
    private static volatile String fwVariant = "";
    private static volatile boolean capHookAll = false;
    private static volatile boolean capFindIfExists = false;
    private static volatile boolean capInvokeOriginal = false;
    private static volatile boolean capSharedPrefs = false;

    /**
     * 内嵌形态 / 模块是否独立安装：**懒探测**（v1.7.27）。
     *
     * 为什么不在 init 里探：Compat.isRootless() 在"框架实现未确认"的机器上
     * （Vector 就是）会去打开 286 MB 的微信 base.apk 遍历中央目录 —— 放进
     * Application.attach 阶段等于给每次冷启动加几百毫秒 IO。这两个值只在面板/诊断/
     * 配置通道判断时才用，那时候再算完全来得及。
     */
    private static volatile Boolean embeddedCache;
    private static volatile Boolean moduleInstalledCache;
    /** 最近一次“未装/未探到”的时间：只短暂记住否定结论，避免一次失败被永久缓存。 */
    private static volatile long moduleProbeAt;
    private static volatile boolean hostSide = false;
    private static volatile int tinkerPatches = 0;
    private static volatile String loader = "";

    private static volatile int widthDp = 0;
    private static volatile int heightDp = 0;
    private static volatile boolean night = false;
    private static volatile boolean notifGranted = true;
    private static volatile boolean allFiles = false;
    /**
     * allFiles 是否代表「本进程所属应用」的真实状态。
     *
     * 面板/诊断跑在微信进程里，而「所有文件访问」是模块 App 的权限 —— 在微信进程里查
     * Environment.isExternalStorageManager() 问的是**微信**有没有这个权限（几乎肯定没有），
     * 会得出"未授权"的错误结论，把用户引到错误的方向。宿主侧一律标为"未知"。
     */
    private static volatile boolean allFilesKnown = true;

    /** 探测过程里出现的异常摘要（只给诊断，不参与判断）。 */
    private static volatile String probeErr = "";

    // ── 初始化 ────────────────────────────────────────────────────────────────

    /** 幂等；任何一步失败都只留下默认值，绝不影响宿主。 */
    static void init(Context c) {
        if (inited) return;
        synchronized (Env.class) {
            if (inited) return;
            inited = true;
            ctx = c;
            try {
                // 顺序有讲究：先判"我在哪一侧"，probeSystem 里的权限结论依赖它。
                probeHost(c);
                probeSystem(c);
                probeFramework();
                probeUi(c);
            } catch (Throwable t) {
                probeErr = t.getClass().getSimpleName();
            }
            Log.d(T + summary());
        }
    }

    private static void probeSystem(Context c) {
        allFilesKnown = true;          // 每次探测都从"可判定"开始（换进程/换侧后结论会变）
        allFiles = false;
        api = Build.VERSION.SDK_INT;
        rom = Compat.rom();
        brand = nz(Build.BRAND);
        model = nz(Build.MODEL);
        try {
            String[] abis = Build.SUPPORTED_ABIS;
            abi = abis != null && abis.length > 0 ? nz(abis[0]) : nz(Build.CPU_ABI);
        } catch (Throwable ignored) {
            abi = "";
        }
        abi64 = Compat.is64Bit();
        try {
            userId = android.os.Process.myUid() / 100000;
        } catch (Throwable ignored) {
            userId = 0;
        }
        /*
         * 「能不能直接读公共 Download」（信箱模式的前提）。三档必须分开，不能一句 api<30 就 true：
         *   · API <= 28：靠 WRITE_EXTERNAL_STORAGE 运行时权限（本项目声明了 maxSdkVersion=28，
         *     但**从未在运行时申请过**，所以默认是没授权）；
         *   · API 29：没有「所有文件访问」这个开关，且 targetSdk 35 下 scoped storage 强制生效
         *     ⇒ 读不到别的应用写进 Downloads 的文件；
         *   · API >= 30：Environment.isExternalStorageManager()。
         * 以前写成 `api<30 || ...`，在 Android 9/10 上是**假阳性** —— 面板说可用，实际读不到。
         */
        try {
            if (hostSide) {
                allFiles = false;
                allFilesKnown = false;
            } else if (api >= 30) {
                allFiles = android.os.Environment.isExternalStorageManager();
            } else if (api == 29) {
                allFiles = false;
            } else {
                allFiles = c == null || c.checkSelfPermission(
                        "android.permission.WRITE_EXTERNAL_STORAGE")
                        == android.content.pm.PackageManager.PERMISSION_GRANTED;
            }
        } catch (Throwable ignored) {
            allFiles = false;
            allFilesKnown = false;
        }
    }

    /**
     * 框架能力探测。
     *
     * 只认「类能不能拿到、方法存不存在」，**不猜品牌**：品牌名对行为没有意义，
     * 真正决定能不能跑的是 {@code hookAllMethods} / {@code findClassIfExists} /
     * {@code XSharedPreferences} 这些 API 在不在。品牌名只在后面按特征解释一句。
     */
    private static void probeFramework() {
        if (!hostSide) {
            // 模块自己的进程里没有 Xposed 类，这是正常的；不要写成"未装框架"误导排查。
            fw = FW_MODULE;
            return;
        }
        try {
            // v1.7.32：Vector/部分 LSPosed 实现下模块类加载器看不到 XposedBridge，
            // 以前只试 Env.class.getClassLoader() 一项 → 误报「未装框架」。
            // 逐级换 loader，最后走直接类型引用（宿主进程内 JVM 会给出正确类）。
            Class<?> bridge = xpClass("de.robv.android.xposed.XposedBridge");
            if (bridge == null) {
                try { bridge = de.robv.android.xposed.XposedBridge.class; } catch (Throwable ignored) { }
            }
            if (bridge == null) {
                fw = FW_NONE;
                return;
            }
            fwApi = intCall(bridge, "getXposedVersion");
            fwVariant = strCall(bridge, "getXposedVariant");
            // ★ v1.7.27：以前探的是 hookAllMethods(Member, XC_MethodHook) —— api-82 里
            //   根本没有这个重载（javap 核对过：只有 hookMethod(Member, XC_MethodHook) 与
            //   hookAllMethods(Class, String, XC_MethodHook)），所以这一位恒为 false。
            Class<?> hook = xpClass("de.robv.android.xposed.XC_MethodHook");
            if (hook == null) throw new ClassNotFoundException("XC_MethodHook");
            capHookAll = hasMethod(bridge, "hookMethod", java.lang.reflect.Member.class, hook)
                    || hasMethod(bridge, "hookAllMethods", Class.class, String.class, hook);
            capInvokeOriginal = hasMethod(bridge, "invokeOriginalMethod",
                    java.lang.reflect.Member.class, Object.class, Object[].class);
            try {
                Class<?> helpers = xpClass("de.robv.android.xposed.XposedHelpers");
                capFindIfExists = helpers != null && hasMethod(helpers, "findClassIfExists",
                        String.class, ClassLoader.class);
            } catch (Throwable ignored) {
                capFindIfExists = false;
            }
            try {
                capSharedPrefs = xpClass("de.robv.android.xposed.XSharedPreferences") != null;
            } catch (Throwable ignored) {
                capSharedPrefs = false;
            }
            fw = brandOf(bridge, fwApi, fwVariant);
        } catch (Throwable t) {
            fw = FW_API_ONLY;
            probeErr = join(probeErr, "fw:" + t.getClass().getSimpleName());
        }
    }

    /** 宿主进程里按多个 ClassLoader 找 Xposed API 类（Vector 下模块 loader 可能看不到）。 */
    private static Class<?> xpClass(String name) {
        try {
            return Class.forName(name, false, Env.class.getClassLoader());
        } catch (Throwable ignored) { }
        try {
            ClassLoader tc = Thread.currentThread().getContextClassLoader();
            if (tc != null) return Class.forName(name, false, tc);
        } catch (Throwable ignored) { }
        try {
            return Class.forName(name);
        } catch (Throwable ignored) { }
        if (ctx != null) {
            try {
                return Class.forName(name, false, ctx.getClass().getClassLoader());
            } catch (Throwable ignored) { }
        }
        return null;
    }

    /**
     * 品牌解释：只按**可验证的特征**归类，判不出来就说判不出来。
     *
     * Vector 是 Zygisk 上的 Xposed API 实现，版本号通常报 82；LSPosed 报 93+ 且
     * 实现了 {@code getXposedVariant()}；太极/虚拟空间里通常拿不到
     * {@code invokeOriginalMethod}（它们的 Hooker 是另一套）。
     */
    private static String brandOf(Class<?> bridge, int version, String variant) {
        String v = variant == null ? "" : variant.toLowerCase(java.util.Locale.ROOT);
        if (v.contains("lsposed") || v.contains("lsplant")) return FW_LSPOSED;
        if (v.contains("vector")) return FW_VECTOR;
        if (v.contains("edxposed")) return FW_EDXPOSED;
        if (v.contains("taichi") || v.contains("virtual")) return FW_TAICHI;
        // 内嵌形态优先于"实现未确认"（注入标记比版本号可靠）
        if (Compat.isRootless()) return FW_EMBEDDED;
        if (version >= 93) return FW_LSPOSED;        // 93+ 基本只有 LSPosed/派生实现
        if (!capInvokeOriginal) return FW_TAICHI;     // 旧 API 实现里缺这个多半是太极系
        return FW_API_ONLY;
    }

    private static void probeHost(Context c) {
        try {
            hostSide = c != null && Veil.HOST.equals(c.getPackageName());
            ClassLoader cl = Features.loader;
            loader = cl == null ? "" : cl.getClass().getSimpleName();
            if (hostSide && c != null) {
                java.io.File tinker = new java.io.File(c.getDataDir(), "tinker");
                java.io.File[] kids = tinker.listFiles();
                tinkerPatches = kids == null ? 0 : kids.length;
            }
        } catch (Throwable t) {
            probeErr = join(probeErr, "host:" + t.getClass().getSimpleName());
        }
    }

    private static void probeUi(Context c) {
        try {
            android.content.res.Configuration cf = c.getResources().getConfiguration();
            widthDp = cf.screenWidthDp;
            heightDp = cf.screenHeightDp;
            night = (cf.uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable ignored) {
            widthDp = 0;
            heightDp = 0;
            night = false;
        }
        try {
            notifGranted = api < 33 || c.checkSelfPermission(
                    "android.permission.POST_NOTIFICATIONS") == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            notifGranted = true;      // 判不出来就按"有授权"走，别把通知关掉
        }
    }

    /** 换 ROM/换框架/换 loader 后重算（由 Features.adoptLoader 调用）。 */
    static void invalidate() {
        inited = false;
        probeErr = "";
        embeddedCache = null;
        moduleInstalledCache = null;
        moduleProbeAt = 0L;
    }

    // ── 读取接口（全部无副作用、不抛） ───────────────────────────────────────

    static int api() { return api; }
    static String rom() { return rom; }
    static String device() {
        if (model.isEmpty()) return brand;
        return brand.isEmpty() ? model : brand + " " + model;
    }
    static String abi() { return abi; }
    static boolean abi64() { return abi64; }
    static int userId() { return userId; }
    static boolean secondaryUser() { return userId > 0; }
    static String framework() { return fw; }
    static int frameworkApi() { return fwApi; }
    static String frameworkVariant() { return fwVariant; }
    static boolean capHookAll() { return capHookAll; }
    static boolean capFindIfExists() { return capFindIfExists; }
    static boolean capInvokeOriginal() { return capInvokeOriginal; }
    static boolean capSharedPrefs() { return capSharedPrefs; }
    static boolean embedded() {
        Boolean v = embeddedCache;
        if (v == null) {
            try {
                v = Compat.isRootless();
            } catch (Throwable t) {
                v = Boolean.FALSE;
            }
            embeddedCache = v;
        }
        return v;
    }

    static boolean moduleInstalled() {
        Boolean v = moduleInstalledCache;
        if (v != null) return v;
        long now = System.currentTimeMillis();
        if (now - moduleProbeAt < 15000L) return false;
        moduleProbeAt = now;
        boolean r;
        try {
            r = Compat.moduleInstalled();
        } catch (Throwable t) {
            r = true;
        }
        if (r) moduleInstalledCache = Boolean.TRUE;
        return r;
    }
    static boolean hostSide() { return hostSide; }
    static int tinkerPatches() { return tinkerPatches; }
    static String loaderName() { return loader; }
    static int widthDp() { return widthDp; }
    static int heightDp() { return heightDp; }
    static boolean night() { return night; }
    static boolean notifGranted() { return notifGranted; }
    static boolean allFiles() { return allFiles; }
    /** allFiles 的结论是否可靠（宿主进程里恒为 false：那是模块 App 的权限）。 */
    static boolean allFilesKnown() { return allFilesKnown; }
    static String probeError() { return probeErr; }

    // ── 自动适配策略 ─────────────────────────────────────────────────────────

    /**
     * 面板是否用紧凑版式：小屏 / 横屏 / 分屏时把留白和字号压一档，
     * 否则在 320dp 宽或左右分屏下每行只剩半个字。
     */
    static boolean compactUi() {
        if (widthDp > 0 && widthDp < 360) return true;
        if (heightDp > 0 && heightDp < 620) return true;        // 横屏/分屏
        return false;
    }

    /** 系统会不会把「微信 → 模块」的广播拦下来（只用于文案与重试节奏，不用于禁用功能）。 */
    static boolean broadcastHostile() {
        String r = rom == null ? "" : rom.toLowerCase(java.util.Locale.ROOT);
        return r.contains("miui") || r.contains("hyperos") || r.contains("coloros")
                || r.contains("magicos") || r.contains("originos") || r.contains("funtouch")
                || r.contains("emui") || r.contains("harmony") || r.contains("one ui")
                || r.contains("flyme");
    }

    /**
     * 配置通道重试次数：被系统拦得越狠，越值得多试几次（每次都是几十微秒的广播）。
     * AOSP/类原生 ROM 上广播通常一次就通，多试只是多几次唤醒。
     */
    static int channelRetries() {
        return broadcastHostile() ? 6 : 3;
    }

    /** 后台启动 Activity 是否受限制（Android 12+）。只影响"从微信拉起模块界面"的提示。 */
    static boolean backgroundLaunchRestricted() {
        return api >= 31;
    }

    /** 前台服务 dataSync 是否有 6 小时累计上限（Android 15+）。 */
    static boolean fgsQuota() {
        return api >= 35;
    }

    /** 32 位进程加载不了 dexkit/liblexinaudio —— 相关功能必须提前降级而不是抛异常。 */
    static boolean nativeUsable() {
        return abi64;
    }

    // ── 报告 ─────────────────────────────────────────────────────────────────

    /** 一行摘要：写进 status 头、面板标题行。 */
    static String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append(Compat.sdkName()).append('(').append(api).append(')');
        if (!rom.isEmpty()) sb.append(' ').append(rom);
        if (!abi.isEmpty()) sb.append(' ').append(abi);
        if (secondaryUser()) sb.append(" 用户").append(userId);
        sb.append(" · ").append(fw.isEmpty() ? FW_API_ONLY : fw);
        if (fwApi > 0) sb.append('(').append(fwApi).append(')');
        // 这里**不**碰 embedded()/moduleInstalled()：两者都会去读宿主 base.apk 的注入标记
        // （286 MB 的 zip 中央目录，冷读几百毫秒）。summary 会在面板构建时被调用，
        // 放在这里等于把这段 IO 挂在 UI 线程上。它们只出现在 report()/tips()（用户点开详情时）。
        if (tinkerPatches > 0) sb.append(" 补丁").append(tinkerPatches);
        return sb.toString();
    }

    /** 多行报告：面板「兼容性」卡 / 诊断包 env.txt。 */
    static String report() {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("系统  ").append(Compat.sdkName()).append(" / API ").append(api)
                .append(" · ").append(rom.isEmpty() ? "未知 ROM" : rom).append('\n');
        sb.append("设备  ").append(device().isEmpty() ? "未知" : device())
                .append(" · ").append(abi.isEmpty() ? "未知 ABI" : abi)
                .append(abi64 ? "（64 位）" : "（32 位）").append('\n');
        if (!hostSide) {
            // 模块自己的进程里本来就没有 Xposed 类 —— 直接写"未装框架"会误导用户去重装框架。
            sb.append("框架  模块进程（框架信息请在微信内的面板查看）\n");
        } else {
            sb.append("框架  ").append(fw.isEmpty() ? FW_API_ONLY : fw);
            if (fwApi > 0) sb.append(" · Xposed API ").append(fwApi);
            if (fwVariant != null && !fwVariant.isEmpty()) sb.append(" · ").append(fwVariant);
            sb.append('\n');
        }
        sb.append("能力  ");
        if (hostSide) {
            sb.append("hookAllMethods=").append(capHookAll ? "有" : "无")
                    .append(" · findClassIfExists=").append(capFindIfExists ? "有" : "无")
                    .append(" · invokeOriginal=").append(capInvokeOriginal ? "有" : "无")
                    .append(" · XSharedPreferences=").append(capSharedPrefs ? "有" : "无").append('\n');
        } else {
            sb.append("（模块进程不探测；框架能力见微信内面板/status.txt）\n");
        }
        sb.append("宿主  ");
        if (hostSide) {
            sb.append("微信 ").append(WxVersion.label());
            if (!loader.isEmpty()) sb.append(" · loader ").append(loader);
            if (tinkerPatches > 0) sb.append(" · Tinker 补丁 ").append(tinkerPatches).append(" 个");
        } else {
            sb.append("模块进程");
        }
        boolean emb = embedded();
        boolean inst = moduleInstalled();
        if (emb) sb.append(" · 内嵌形态（无独立组件）");
        if (secondaryUser()) sb.append(" · 多用户/分身（user ").append(userId).append("）");
        if (!inst) sb.append(" · 模块 App 未装在本用户");
        sb.append('\n');
        sb.append("界面  ");
        if (widthDp > 0) sb.append(widthDp).append('×').append(heightDp).append("dp");
        sb.append(night ? " · 深色" : " · 浅色");
        if (compactUi()) sb.append(" · 紧凑版式");
        sb.append('\n');
        sb.append("权限  ");
        sb.append("通知=").append(notifGranted ? "已授权" : "未授权（导出完成不会有通知）")
                .append(" · 所有文件访问=")
                .append(allFilesKnown ? (allFiles ? "已授权" : "未授权")
                        : "以模块 App 为准");
        if (fgsQuota()) sb.append(" · 前台服务有 6 小时上限");
        sb.append('\n');
        sb.append("适配  ");
        sb.append("自动扫描=").append(Anchors.tableCovered() ? "版本表命中" : "按 dex 特征现找");
        sb.append(" · 学习缓存=").append(Anchors.learnedCount()).append(" 项");
        String dex = DexFind.status();
        if (dex != null && !dex.isEmpty()) sb.append(" · ").append(dex);
        if (!nativeUsable()) sb.append(" · 32 位进程：跳过高阶扫描");
        sb.append('\n');
        List<String> tips = tips();
        for (int i = 0; i < tips.size(); i++) {
            sb.append(i == 0 ? "建议  " : "      ").append(tips.get(i)).append('\n');
        }
        if (probeErr != null && !probeErr.isEmpty()) {
            sb.append("探测异常  ").append(probeErr).append('\n');
        }
        return sb.toString();
    }

    /**
     * 针对当前环境的操作建议（只给"用户能做的"，不给"理论上应该做的"）。
     *
     * 这些不是免责声明，而是**真实会掉功能的系统限制**：MIUI/HyperOS 的唤醒管控会拦
     * 微信→模块的广播（面板里表现为"配置通道未连上"），Android 15 的 dataSync 配额会让
     * 常驻监听 6 小时后静默失效，没给通知权限则导出完成没有提示。
     */
    static List<String> tips() {
        List<String> out = new ArrayList<>();
        if (broadcastHostile()) {
            out.add("把乐信加入自启动白名单、电池策略设为「无限制」，否则微信里的开关可能传不到模块（面板「配置通道」可看状态）");
        }
        if (fgsQuota()) {
            out.add("Android 15 起常驻监听有 6 小时上限，超时后重新打开一次乐信设置页即可续上");
        }
        if (!notifGranted) {
            out.add("通知权限未授予：语音导出完成不会有通知（文件仍会落盘）");
        }
        if (!allFilesKnown) {
            out.add("存储授权以模块 App 为准：语音导出兜底（信箱模式）需要先在乐信设置页授予「所有文件访问」");
        } else if (!allFiles) {
            String why = api >= 30
                    ? "未授予「所有文件访问」"
                    : (api == 29 ? "Android 10 的分区存储" : "未授予存储权限");
            out.add(why + "：微信写进 Download/乐信/待转换 的语音读不到（信箱模式失效）。"
                    + "面板「兼容性 → 授予所有文件访问」可直达授权页；直传通道可用时导出不受影响");
        }
        if (secondaryUser()) {
            out.add("当前是分身/多用户环境（user " + userId + "）：乐信与微信需要装在同一用户，配置通道与转码组件才可用");
        }
        if (!moduleInstalled()) {
            out.add("模块 App 未装在本用户：配置以微信内面板为准，独立设置页不可用");
        }
        if (!nativeUsable()) {
            out.add("32 位进程：dexkit 不可用，锚点会退化到「版本表 + 纯 Java 扫描」，适配项可能变少");
        }
        if (hostSide) {
            if (!capHookAll) {
                out.add("框架缺少 hookMethod：这是最底层的能力，功能会大面积不生效（换 LSPosed/Vector 试试）");
            }
            if (capHookAll && !capFindIfExists) {
                out.add("当前框架缺少 findClassIfExists：个别按需加载的类会走慢路径，不影响功能");
            }
            if (FW_TAICHI.equals(fw)) {
                out.add("太极/虚拟空间系框架缺少 invokeOriginalMethod，部分功能会保持「未适配」");
            }
        }
        return out;
    }

    // ── 小工具（反射一律吞异常） ──────────────────────────────────────────────

    private static int intCall(Class<?> c, String name) {
        try {
            Method m = c.getMethod(name);
            Object v = m.invoke(null);
            return v instanceof Integer ? (Integer) v : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static String strCall(Class<?> c, String name) {
        try {
            Method m = c.getMethod(name);
            Object v = m.invoke(null);
            return v instanceof String ? (String) v : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean hasMethod(Class<?> c, String name, Class<?>... params) {
        try {
            c.getMethod(name, params);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String join(String a, String b) {
        if (a == null || a.isEmpty()) return b;
        return a + "," + b;
    }

    private Env() {}
}
