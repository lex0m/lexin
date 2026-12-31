package io.github.lex0m.lexin;

import android.content.Context;
import android.os.Build;

/** 环境诊断层。APK 注入标记可识别内嵌形态；loader 关系不能证明 Root/框架品牌。 */
final class Compat {

    private static final String T = "svc-compat: ";

    /** 声明支持的系统下限（minSdk），与 AndroidManifest 一致。 */
    static final int SDK_MIN = 28;
    /**
     * 已收集到真机/诊断样本的系统范围（v1.7.31）：Android 9（28）~ Android 17（37）。
     * 诊断样本覆盖 Android 12（realme ColorOS）与 Android 17（vivo），并非每个中间版本都测过。
     */
    static final int SDK_TESTED = 37;

    static final String FW_LSPATCH = "LSPatch/内嵌";
    static final String FW_NPATCH = "NPatch/内嵌";
    static final String FW_LSPOSED = "Xposed API（实现未确认）";
    static final String FW_UNKNOWN = "未知";
    static final String FW_NOT_READY = "未就绪";

    private static volatile String cachedRom;
    private static volatile String cachedFramework;
    private static volatile String cachedSnapshot;
    private static volatile Boolean cachedRootless;

    static int sdk() {
        return Build.VERSION.SDK_INT;
    }

    /**
     * 当前进程是不是 64 位（v1.7.27）。
     *
     * 为什么要有这一条：`lib/` 只带 arm64 的 `libdexkit.so` / `liblexinaudio.so`。
     * 64 位设备上装了 32 位微信（老包、某些渠道包）时，宿主进程是 32 位，
     * `System.loadLibrary` 必抛 `UnsatisfiedLinkError` —— 以前这个异常被
     * {@code DexFind} 的静态块吞掉，面板仍显示"自动适配中"，用户等一个永远不会来的结果。
     * 判定放在这里是因为它比 {@link #sdk()} 只贵一次 native 调用，谁都该用同一份结论。
     */
    static boolean is64Bit() {
        try {
            return android.os.Process.is64Bit();
        } catch (Throwable ignored) {
            try {
                return Build.SUPPORTED_64_BIT_ABIS != null && Build.SUPPORTED_64_BIT_ABIS.length > 0;
            } catch (Throwable ignored2) {
                return false;
            }
        }
    }

    static boolean atLeast(int n) {
        return sdk() >= n;
    }

    /**
     * Android 15（API 35）起，`dataSync` 型前台服务有 **6 小时累计上限**，
     * 超时系统会回调 `Service.onTimeout()` 并停掉前台状态。
     * 语音导出的常驻监听会因此"6 小时后静默失效"——这是真兼容点，不是理论问题。
     */
    static boolean hasFgsTimeout() {
        return sdk() >= 35;
    }

    /** 系统版本短名：Android 9 / 10 … 15 / 16（预览）。 */
    static String sdkName() {
        String rel = Build.VERSION.RELEASE == null ? "" : Build.VERSION.RELEASE;
        int dot = rel.indexOf('.');
        String major = dot > 0 ? rel.substring(0, dot) : rel;
        return major.isEmpty() ? ("API " + sdk()) : ("Android " + major);
    }

    /** ROM 家族（只用于诊断与文案；不参与任何功能分支）。 */
    static String rom() {
        String r = cachedRom;
        if (r != null) return r;
        r = detectRom();
        cachedRom = r;
        return r;
    }

    private static String detectRom() {
        try {
            String oplus = prop("ro.build.version.oplusrom");
            String miui = prop("ro.miui.ui.version.name");
            String honor = prop("ro.build.version.magic");
            if (!oplus.isEmpty()) return "ColorOS/realme UI";
            if (!miui.isEmpty()) return "MIUI/HyperOS";
            if (!honor.isEmpty()) return "MagicOS";
            String vivoName = prop("ro.vivo.os.name");
            String vivoVer = prop("ro.vivo.os.version");
            if (!vivoName.isEmpty() || !vivoVer.isEmpty()) {
                return vivoName.isEmpty() ? "OriginOS" : vivoName;
            }
            if (!prop("ro.build.version.oneui").isEmpty()) return "One UI";
            if (!prop("ro.build.version.emui").isEmpty()
                    || !prop("hw_sc.build.platform.version").isEmpty()) return "HarmonyOS/EMUI";
            String disp = String.valueOf(Build.DISPLAY).toUpperCase();
            String inc = String.valueOf(Build.VERSION.INCREMENTAL).toUpperCase();
            if (disp.contains("COLOROS") || inc.contains("COLOROS")) return "ColorOS";
            if (disp.contains("MIUI") || inc.contains("MIUI")) return "MIUI";
            if (disp.contains("HYPEROS")) return "HyperOS";
            if (disp.contains("FLYME") || inc.contains("FLYME")) return "Flyme";
            String mf = String.valueOf(Build.MANUFACTURER);
            return mf.isEmpty() ? "未知 ROM" : mf;
        } catch (Throwable t) {
            return "未知 ROM";
        }
    }

    /** 优先检查宿主 base/split 的注入标记；仅暴露 Xposed API 时不猜测实现。 */
    static String framework() {
        String f = cachedFramework;
        if (f != null) return f;
        f = detectFramework();
        if (conclusive(f)) cachedFramework = f;     // 判不出来不缓存：等 Features.app 就绪再判
        return f;
    }

    private static boolean conclusive(String f) {
        return f != null && !FW_NOT_READY.equals(f) && !FW_UNKNOWN.equals(f) && !FW_LSPOSED.equals(f);
    }

    private static String detectFramework() {
        String injected = detectInjected();
        if (injected != null) return injected;
        try {
            ClassLoader xp = de.robv.android.xposed.XposedBridge.class.getClassLoader();
            if (xp == null) return FW_NOT_READY;
            // loader 是否同一个都不能区分 LSPosed 与补丁框架（LSPatch/NPatch 两种都有；
            // 同一 loader 也可能是补丁包），所以只暴露"Xposed API 在、实现未确认"。
            return Features.app == null ? FW_NOT_READY : FW_LSPOSED;
        } catch (Throwable t) {
            // 模块自己的进程（LSPosed 的 SettingsActivity）里没有 Xposed 类，属正常
            return FW_UNKNOWN;
        }
    }

    /**
     * 宿主 APK 注入标记的扫描结果。
     *
     * 为什么要缓存：`framework()` 在 FW_LSPOSED 上不可缓存（那只是"实现未确认"，
     * 补丁包的标记一旦可读就要改判），于是 {@link #snapshot} / {@link #isRootless}
     * 每次调用都会重新 {@code new ZipFile(微信 base.apk)} 并遍历中央目录 ——
     * 微信 8.0.80 的包是 286 MB / 上万个条目，真机冷读约 0.5 s。状态快照是每次推送都重建的，
     * 放在这里等于把一次几百毫秒的 IO 挂在微信主线程上。
     * 结论只跟"这份 APK 集合"有关，所以按 base+split 的路径签名缓存，路径不变就不重扫。
     */
    private static final class Scan {
        final String key;
        final String result;
        Scan(String key, String result) { this.key = key; this.result = result; }
    }

    private static volatile Scan scanned;

    /** 不把重命名 APK 的文件名当证据；兼容 base/split 分包中的注入资源。 */
    private static String detectInjected() {
        try {
            Context c = Features.app;
            if (c == null) return null;
            android.content.pm.ApplicationInfo ai = c.getApplicationInfo();
            String key = apkKey(ai);
            Scan done = scanned;
            if (done != null && done.key.equals(key)) return done.result;
            String found = scanInjected(ai);
            scanned = new Scan(key, found);
            return found;
        } catch (Throwable ignored) {
            // 无法确认时仅报告 Xposed API，不猜测 Root 方式。
            return null;
        }
    }

    private static String apkKey(android.content.pm.ApplicationInfo ai) {
        StringBuilder sb = new StringBuilder();
        if (ai.sourceDir != null) sb.append(ai.sourceDir);
        if (ai.splitSourceDirs != null) {
            for (String path : ai.splitSourceDirs) sb.append('|').append(path);
        }
        return sb.toString();
    }

    /** 逐个打开 base/split 找注入资源；单个包读不到不影响其它包。 */
    private static String scanInjected(android.content.pm.ApplicationInfo ai) {
        java.util.List<String> paths = new java.util.ArrayList<>();
        if (ai.sourceDir != null) paths.add(ai.sourceDir);
        if (ai.splitSourceDirs != null) java.util.Collections.addAll(paths, ai.splitSourceDirs);
        for (String path : paths) {
            if (path == null) continue;
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(path)) {
                java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (name.startsWith("assets/npatch/")) return FW_NPATCH;
                    if (name.startsWith("assets/lspatch/")) return FW_LSPATCH;
                }
            } catch (Throwable ignored) {
                // 单一路径不可读不能阻止检查 split；文件名不作为注入证据。
            }
        }
        return null;
    }

    /** 已确认的内嵌形态，仅作诊断；不代表设备没 Root，也不代表独立模块不存在。 */
    static boolean isRootless() {
        Boolean r = cachedRootless;
        if (r != null) return r;
        String f = framework();
        if (!conclusive(f)) return false;           // 还没判出来：先按常规形态走，别提前降级
        r = FW_LSPATCH.equals(f) || FW_NPATCH.equals(f);
        cachedRootless = r;
        return r;
    }

    /**
     * 模块是否被**独立安装**（有 package、有 data dir、有 prefs）。
     *
     * 免 root 内嵌框架下模块只有 dex 被塞进宿主，PackageManager 查不到它 ——
     * 于是所有"模块自己的 prefs / 自己的进程 / 自己的组件"为前提的链路都要降级。
     * 这条判据很便宜（一次 PM 查询），比 {@link #isRootless()}（要读宿主 APK）轻得多，
     * 适合在启动早期（Storage.init / Application.attach）用。
     */
    static boolean moduleInstalled() {
        try {
            Context c = Features.app;
            if (c == null) return true;             // 还没就绪：先按常规形态走
            Assets.SELF_QUERY.set(Boolean.TRUE);
            try {
                c.getPackageManager().getApplicationInfo(Veil.PKG, 0);
                return true;
            } finally {
                Assets.SELF_QUERY.remove();
            }
        } catch (Throwable t) {
            // v1.7.31：微信按包可见性查不到模块包，但 forceQueryable 的 provider 仍然可见 ——
            // 用它探活，避免在面板里误报"模块 App 未装在本用户"。
            try {
                Context c = Features.app;
                if (c != null) {
                    android.os.Bundle b = c.getContentResolver().call(
                            android.net.Uri.parse("content://io.github.lex0m.lexin.bg/all"),
                            "ping", null, null);
                    if (b != null && b.getBoolean("ok", false)) return true;
                }
            } catch (Throwable ignored) {
                // provider 也不可见：多半是免 root 内嵌形态
            }
            return false;
        }
    }

    /** 内嵌形态的能力前置条件；不是依 Root 名称强制禁用。 */
    static String rootlessLimits() {
        if (!isRootless()) return null;
        return "内嵌框架：转码及独立设置页依赖另行安装的模块 App；仅内嵌 dex 不提供这些组件。"
                + "资源与配置按当前可用来源降级，不依据 Root 名称断言能力";
    }

    /** 一行环境快照，写进 status 头 / 面板诊断行。 */
    static String snapshot(Context ctx) {
        String s = cachedSnapshot;
        if (s != null) return s;
        StringBuilder sb = new StringBuilder();
        sb.append(sdkName()).append('(').append(sdk()).append(')');
        sb.append(" · ").append(rom());
        String f = framework();
        sb.append(" · ").append(f);
        try {
            String wx = HostInfo.versionName(ctx);
            if (wx != null && !wx.isEmpty()) sb.append(" · 微信 ").append(wx);
        } catch (Throwable ignored) {
            // 版本读不到就不写
        }
        s = sb.toString();
        if (conclusive(f) && !WxVersion.name().isEmpty() && WxVersion.longCode() > 0) cachedSnapshot = s;
        Log.d(T + s);
        return s;
    }

    /**
     * 当前系统版本是否有历史真机验证记录。
     * SDK_MIN 是安装下限，不等于所有 SDK_MIN~SDK_TESTED 均已验证。
     */
    static boolean sdkVerified() {
        return sdk() >= SDK_MIN && sdk() <= SDK_TESTED;
    }

    /** 反射读系统属性（hidden API 被拦时返回空串，调用方必须容忍）。 */
    private static String prop(String key) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Object v = c.getMethod("get", String.class, String.class).invoke(null, key, "");
            return v instanceof String ? (String) v : "";
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 环境变了（换 ROM/换框架不用重启，但换了宿主版本要重算快照）。
     *
     * 注入标记的扫描结果也一起作废：调用方说"环境变了"的时候，同一个路径上的 APK
     * 可能已经被重新打过补丁（同路径换内容），只按路径签名缓存会一直用旧结论。
     */
    static void invalidate() {
        cachedSnapshot = null;
        cachedRom = null;
        cachedFramework = null;
        cachedRootless = null;
        scanned = null;
    }

    private Compat() {}
}
