package io.github.lex0m.lexin;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 隐蔽层（v1.7.24）。
 *
 * 已有的 {@link Stealth} 只拦"微信主动写好的那几个探针"：换一个微信版本、探针换个类名，
 * 或者探针改成读 {@code Thread.getAllStackTraces()} 这种通用接口，就全漏。
 * 真机上被抓到的两处痕迹都很具体：
 *
 *   ① **线程名**：诊断导出线程叫 {@code lexin-diag}，栈里明晃晃写着
 *      {@code io.github.lex0m.lexin.z.nan}。任何"枚举线程 + 看栈"的检测（Matrix checkHook
 *      就是这一类）一眼就能认出模块，连锚点都不用对。
 *   ② **栈帧**：hook 回调一执行，调用栈里必然出现 {@code io.github.lex0m.lexin.*}；
 *      微信只要在任意异常/线程栈里找这个前缀，就能判定"被注入了"。
 *
 * 这一层做四件事，全部是"通用面"而不是"某个类名"：
 *   · {@link #strip}：把栈里的模块帧/框架帧摘掉（Throwable、Thread、getAllStackTraces 三条入口）
 *   · {@link #thread}：模块起的线程一律用无意义的线程池式名字，且不再带模块前缀
 *   · 包 / 组件 / 文件 / prefs 键：查询结果里把模块自己摘掉（含"自己的查询放行"闸门）
 *   · {@link #wipe}：一键清掉落过的痕迹（prefs 键、图片、临时文件）
 *
 * 刻意没做的事：不改 {@code /proc/self/maps}（那是框架的 native 面，改不了）、
 * 不伪装 {@code Build} 指纹（会把微信自己的风控引到别的地方，副作用不可控）。
 */
final class Veil {

    private static final String T = "svc-veil: ";

    /** 模块包名（运行期解，dex 常量池里不留明文）。 */
    static final String PKG = S.d("MzV0PTMuMi84dDY/Imo3dDY/IjM0");
    /** 宿主包名（同上）。 */
    static final String HOST = S.d("OTU3dC4/NDk/NC50Nzc=");

    /** 组件名：全部运行期拼，避免字符串常量被直接扫到。 */
    static final String RECV = PKG + ".CfgReceiver";
    static final String ACT_SETTINGS = PKG + ".SettingsActivity";
    static final String ACT_CONVERT = PKG + ".ConvertActivity";
    static final String ACT_THEME = PKG + ".ThemeActivity";

    /** 已知的注入/框架包前缀：栈里出现就是"被注入了"的直接证据，一律摘掉。 */
    private static final String[] FRAME_PREFIX = {
            "io.github.lex0m.lexin",
            "de.robv.android.xposed",
            "org.lsposed",
            "org.meowcat",
            "com.elderdrivers",
            "me.weishu",
            "top.canyie",
            "com.sollyu",
            "io.github.lsposed",
    };

    /** 落过的文件名（文件枚举时摘掉）。 */
    private static final Set<String> ARTIFACTS = ConcurrentHashMap.newKeySet();

    /** 隐藏的 prefs 键（微信枚举自己的 SharedPreferences 时摘掉）。 */
    private static final Set<String> HIDDEN_KEYS = ConcurrentHashMap.newKeySet();

    /** 自己的查询闸门：深度 > 0 时不隐藏（否则模块自己也会"查不到自己"）。 */
    private static final ThreadLocal<int[]> DEPTH = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[1];
        }
    };

    /** 栈清洗重入闸：清洗本身也会触发栈采集，不加就会无限递归。 */
    private static final ThreadLocal<Boolean> IN_STRIP = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static volatile boolean installed = false;
    private static volatile String ownPrefix;
    private static volatile String r8Prefix;
    /**
     * 本模块 dex 里的**全部类名**（v1.7.24）。
     *
     * 为什么不能只靠包名前缀：R8 的 -repackageclasses 会把一部分类收进短根包（本构建里是 x），
     * 另一部分留在原包 —— 两类帧的前缀不一样，猜前缀一定会漏。
     * 更糟的是"把所有 x.* 都当自己的"会误伤微信自己的帧（它的混淆包也是短名）。
     * 所以直接读自己的 classes.dex 字符串表，得到精确集合；命中用 HashSet，一条一条查。
     */
    private static volatile Set<String> ownSet;
    /** 真正挂上的隐蔽条数（install 只跑一次，后续调用返回 0；面板要的是这个数）。 */
    private static volatile int armedCount = -1;
    private static final AtomicInteger SEQ = new AtomicInteger(0);

    // ── 自己的查询放行 ───────────────────────────────────────────────────────

    static void enter() {
        DEPTH.get()[0]++;
    }

    static void exit() {
        int[] d = DEPTH.get();
        if (d[0] > 0) d[0]--;
    }

    static boolean inside() {
        return DEPTH.get()[0] > 0;
    }

    // ── 安装 ─────────────────────────────────────────────────────────────────

    /**
     * 装上通用隐蔽面。幂等；任何一条挂不上都不影响其它条。
     *
     * @return 成功挂上的条数（给面板显示"隐蔽 N 处"）
     */
    static int install() {
        if (installed) return 0;
        synchronized (Veil.class) {
            if (installed) return 0;
            installed = true;
        }
        ownPrefix = PKG;
        r8Prefix = rootOf(Veil.class.getName());
        // 登记本模块会落在宿主侧的痕迹（文件 / 键）
        ARTIFACTS.add(".bg.dat");
        ARTIFACTS.add(".card.dat");
        ARTIFACTS.add("tree.txt");
        ARTIFACTS.add(".lexin");
        ARTIFACTS.add(hostPrefsFile(PKG) + ".xml");
        HIDDEN_KEYS.add(cfgPrefKey(PKG));

        int n = 0;
        n += stackHooks();
        n += prefHooks();
        n += fileHooks();
        // 自身类名集合放到后台读：dex 有 3MB / 上万个字符串，冷读约 20~40ms。
        // 只在**会被检测的进程**里做（主进程 / 小程序 / 推送），其余进程用前缀兜底 ——
        // 微信一次冷启会拉起 6~8 个进程，每个都读一遍 3MB dex 纯属浪费 IO。
        if (checkedProcess()) {
            try {
                thread(new Runnable() {
                    @Override
                    public void run() {
                        ownClasses();
                    }
                }, true).start();
            } catch (Throwable ignored) {
                // 起不来就只用前缀兜底
            }
        }
        armedCount = n;
        Log.d(T + "armed=" + n + " prefixes=" + ownPrefix + "," + r8Prefix);
        return n;
    }

    /**
     * 读自己的 classes.dex，取出全部类名（懒加载，进程内只读一次）。
     *
     * 只解析 string_ids 表：dex 头部 0x38 是 string 数、0x3C 是表偏移，
     * 每条 string_id 指向一个 uleb128 长度 + MUTF-8 字节的字符串。
     * 类名在 dex 里是 {@code Lcom/foo/Bar;} 形式，转成点分名直接用。
     */
    static Set<String> ownClasses() {
        Set<String> ready = ownSet;
        if (ready != null) return ready;
        synchronized (Veil.class) {
            if (ownSet != null) return ownSet;
            Set<String> out = new java.util.HashSet<>(4096);
            try {
                String apk = Assets.apk();
                // v1.7.27：以前这里 `return ownSet = out` 把空集合缓存了 ——
                // 启动早期 Assets 还没就绪的内嵌形态会永久退化成"只认 x. 前缀"。
                if (apk == null || apk.isEmpty()) return out;
                java.util.zip.ZipFile z = new java.util.zip.ZipFile(apk);
                try {
                    java.util.zip.ZipEntry e = z.getEntry("classes.dex");
                    if (e == null) return out;
                    byte[] all = readAll(z.getInputStream(e), 8 * 1024 * 1024);
                    if (all != null && all.length > 0x40) parseStrings(all, out);
                } finally {
                    try { z.close(); } catch (Throwable ignored) { }
                }
            } catch (Throwable t) {
                Log.d(T + "ownClasses failed: " + t.getClass().getSimpleName());
            }
            // 空集合不缓存：Assets 还没就绪时（启动早期）下次再试
            if (!out.isEmpty()) ownSet = out;
            Log.d(T + "ownClasses n=" + out.size());
            return out;
        }
    }

    private static byte[] readAll(java.io.InputStream is, int cap) {
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(1 << 20);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > cap) break;
            }
            return bo.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            try { is.close(); } catch (Throwable ignored) { }
        }
    }

    /** 解析 dex string_ids（只挑类描述符）。 */
    private static void parseStrings(byte[] dex, Set<String> out) {
        int count = le32(dex, 0x38);
        int off = le32(dex, 0x3C);
        if (count <= 0 || off <= 0 || off + count * 4 > dex.length) return;
        for (int i = 0; i < count; i++) {
            int p = le32(dex, off + i * 4);
            if (p <= 0 || p >= dex.length) continue;
            int q = p;
            // uleb128：字符数（用不到，但要跳过）
            int shift = 0;
            while (q < dex.length) {
                int b = dex[q++] & 0xFF;
                if ((b & 0x80) == 0) break;
                if (++shift > 4) break;
            }
            if (q >= dex.length) continue;
            if (dex[q] != 'L') continue;                 // 只看 "L...;" 类描述符
            int end = q;
            int limit = Math.min(dex.length, q + 512);
            while (end < limit && dex[end] != 0) end++;
            if (end <= q + 2 || dex[end - 1] != ';') continue;
            String raw = new String(dex, q + 1, end - q - 2);   // 去掉 L 和 ;
            String cn = raw.replace('/', '.');
            if (cn.startsWith("java.") || cn.startsWith("android.")
                    || cn.startsWith("com.tencent") || cn.startsWith("dalvik.")) continue;
            out.add(cn);
        }
    }

    private static int le32(byte[] b, int off) {
        if (off < 0 || off + 4 > b.length) return 0;
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    /** 这个进程值不值得为了精确栈清洗读一次 dex。 */
    private static boolean checkedProcess() {
        try {
            if (Features.mainProcess) return true;
            String p = android.app.Application.getProcessName();
            if (p == null) return false;
            return p.endsWith(":appbrand0") || p.endsWith(":appbrand1") || p.endsWith(":push");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 已挂条数（-1 = 还没装；0 = 装了但一条都没挂上）。 */
    static int armedCount() {
        return armedCount;
    }

    /** 前缀推导是否成功（面板用它判断栈清洗是否真的在起作用）。 */
    static boolean ownPrefixOk() {
        String own = ownPrefix;
        return own != null && own.length() > 3 && PKG.equals(own);
    }

    /** "io.github.lex0m.lexin.Zz" → "io.github.lex0m.lexin"；R8 重打包后同理。 */
    private static String rootOf(String className) {
        if (className == null) return "";
        int i = className.lastIndexOf('.');
        return i <= 0 ? className : className.substring(0, i);
    }

    // ── ① 栈清洗 ─────────────────────────────────────────────────────────────

    private static int stackHooks() {
        int n = 0;
        try {
            XposedBridge.hookAllMethods(Throwable.class, "getStackTrace", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object r = p.getResult();
                        if (r instanceof StackTraceElement[]) {
                            p.setResult(strip((StackTraceElement[]) r));
                        }
                    } catch (Throwable ignored) {
                        // 清洗失败就原样返回，绝不打断宿主
                    }
                }
            });
            n++;
        } catch (Throwable ignored) {
            // 没有这个方法就算了
        }
        try {
            XposedBridge.hookAllMethods(Thread.class, "getStackTrace", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object r = p.getResult();
                        if (r instanceof StackTraceElement[]) {
                            p.setResult(strip((StackTraceElement[]) r));
                        }
                    } catch (Throwable ignored) {
                        // 同上
                    }
                }
            });
            n++;
        } catch (Throwable ignored) {
            // 同上
        }
        try {
            // Matrix 的自查走这一条：一次拿到所有线程的栈，逐条找特征帧
            XposedBridge.hookAllMethods(Thread.class, "getAllStackTraces", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object r = p.getResult();
                        if (!(r instanceof Map)) return;
                        Map<?, ?> in = (Map<?, ?>) r;
                        Map<Thread, StackTraceElement[]> out = new java.util.LinkedHashMap<>();
                        for (Map.Entry<?, ?> e : in.entrySet()) {
                            if (!(e.getKey() instanceof Thread)) continue;
                            Object v = e.getValue();
                            if (!(v instanceof StackTraceElement[])) continue;
                            // v1.7.25：**只摘帧，不删线程条目**。
                            // 删条目会让 Java 侧线程数少于 /proc/self/task 的线程数 ——
                            // 这本身就是一个"有人在动线程表"的信号，比留着我们的帧更显眼。
                            out.put((Thread) e.getKey(), strip((StackTraceElement[]) v));
                        }
                        p.setResult(out);
                    } catch (Throwable ignored) {
                        // 同上
                    }
                }
            });
            n++;
        } catch (Throwable ignored) {
            // 同上
        }
        return n;
    }

    /** 摘掉模块帧与框架帧；没有脏帧就原样返回（避免无谓分配）。 */
    static StackTraceElement[] strip(StackTraceElement[] in) {
        if (in == null || in.length == 0) return in;
        if (!dirty(in)) return in;
        Boolean re = IN_STRIP.get();
        if (re) return in;                      // 递归保护
        IN_STRIP.set(Boolean.TRUE);
        try {
            int drop = 0;
            for (StackTraceElement e : in) if (bad(e)) drop++;
            if (drop == 0) return in;
            StackTraceElement[] out = new StackTraceElement[in.length - drop];
            int j = 0;
            for (StackTraceElement e : in) if (!bad(e)) out[j++] = e;
            return out;
        } finally {
            IN_STRIP.set(Boolean.FALSE);
        }
    }

    private static boolean dirty(StackTraceElement[] in) {
        for (StackTraceElement e : in) if (bad(e)) return true;
        return false;
    }

    /** 这一帧是不是"不该被看见"的。热路径：只做前缀比较。 */
    private static boolean bad(StackTraceElement e) {
        String cn = e == null ? null : e.getClassName();
        if (cn == null) return false;
        // 快速排除：微信自己的类/系统类不可能是我们，热路径上先挡掉绝大多数帧
        if (cn.startsWith("com.tencent") || cn.startsWith("java.") || cn.startsWith("android.")
                || cn.startsWith("dalvik.") || cn.startsWith("kotlin.")) return false;
        for (String p : FRAME_PREFIX) {
            if (cn.startsWith(p)) return true;      // 框架/注入包：恒定前缀，先判
        }
        Set<String> own = ownSet;
        if (own != null && own.contains(cn)) return true;
        // 集合还没读出来（或读失败）时用前缀兜底：宁可多摘几帧，也不能把模块露在栈里
        String prefix = ownPrefix;
        if (prefix != null && cn.startsWith(prefix)) return true;
        String rr = r8Prefix;
        return rr != null && rr.length() > 0 && !rr.equals(prefix) && cn.startsWith(rr + ".");
    }

    // ── ② 线程 ───────────────────────────────────────────────────────────────

    /**
     * 模块起的线程：名字走线程池式无意义串，不再出现 lexin / 模块包名。
     *
     * 真机现场：诊断导出线程名 {@code lexin-diag}，栈里 {@code io.github.lex0m.lexin.z.nan}
     * —— 线程枚举一次就穿帮。这里连栈一起管：{@link #strip} 已经把它摘了。
     */
    static Thread thread(Runnable body) {
        return thread(body, false);
    }

    static Thread thread(Runnable body, boolean daemon) {
        final int id = SEQ.incrementAndGet();
        Thread t = new Thread(body, "pool-" + (1 + (id % 4)) + "-thread-" + (id % 16));
        try {
            t.setDaemon(daemon);
        } catch (Throwable ignored) {
            // 设不了就按默认
        }
        try {
            t.setUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                @Override
                public void uncaughtException(Thread th, Throwable e) {
                    // 模块线程崩了也绝不把异常漏到宿主的默认处理器
                    Log.d(T + "thread died: " + e.getClass().getSimpleName());
                }
            });
        } catch (Throwable ignored) {
            // 同上
        }
        return t;
    }

    // ── ③ prefs 键隐藏 ───────────────────────────────────────────────────────

    /** 宿主侧兜底镜像用的 prefs 文件名（微信自己的那个，不新建文件 —— 新建文件才是指纹）。 */
    static String hostPrefsFile(String modulePkg) {
        // v1.7.32：不能写进微信自己的 prefs 文件 —— 微信多进程会用旧副本覆盖，
        // 我们写的兜底键在重启时会被抹掉。改为一个独立的混淆 prefs 文件（Veil 从列表隐藏）。
        try {
            return "mm_" + Integer.toHexString((modulePkg + "#mirror9").hashCode());
        } catch (Throwable t) {
            return "mm_mirror";
        }
    }

    /** 兜底镜像的键名：ap_ + 包名与后缀的 hash，混在微信自己的键堆里。 */
    static String cfgPrefKey(String modulePkg) {
        try {
            return "ap_" + Integer.toHexString((modulePkg + "#cfg3").hashCode());
        } catch (Throwable t) {
            return "ap_cfg3";
        }
    }

    static Set<String> hiddenKeys() {
        return HIDDEN_KEYS;
    }

    static Set<String> artifactNames() {
        return ARTIFACTS;
    }

    private static int prefHooks() {
        int n = 0;
        try {
            Class<?> impl = Class.forName("android.app.SharedPreferencesImpl", false,
                    Veil.class.getClassLoader());
            XposedBridge.hookAllMethods(impl, "getAll", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (inside()) return;
                        Object r = p.getResult();
                        if (!(r instanceof Map)) return;
                        @SuppressWarnings("unchecked")
                        Map<String, ?> m = (Map<String, ?>) r;
                        for (String k : HIDDEN_KEYS) m.remove(k);
                    } catch (Throwable ignored) {
                        // 摘不掉就算了
                    }
                }
            });
            n++;
            XposedBridge.hookAllMethods(impl, "contains", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (inside()) return;
                        if (p.args == null || p.args.length == 0) return;
                        if (HIDDEN_KEYS.contains(String.valueOf(p.args[0]))) p.setResult(Boolean.FALSE);
                    } catch (Throwable ignored) {
                        // 同上
                    }
                }
            });
            n++;
            XposedBridge.hookAllMethods(impl, "getString", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (inside()) return;
                        if (p.args == null || p.args.length == 0) return;
                        if (HIDDEN_KEYS.contains(String.valueOf(p.args[0]))) {
                            // 别人来问 → 当作没这个键
                            p.setResult(p.args.length > 1 ? p.args[1] : null);
                        }
                    } catch (Throwable ignored) {
                        // 同上
                    }
                }
            });
            n++;
        } catch (Throwable ignored) {
            // 没有这个实现类（框架差异）就跳过
        }
        return n;
    }

    // ── ④ 文件枚举隐藏 ───────────────────────────────────────────────────────

    /** 宿主数据目录（/data/user/0/<pkg>）：只有列这里的目录才值得过滤，别的目录一次判断就过。 */
    private static volatile String dataRoot;

    private static boolean inOwnData(Object fileObj) {
        String root = dataRoot;
        if (root == null) return true;                  // 还没算出来：宁可多查几次
        try {
            if (!(fileObj instanceof File)) return false;
            String p = ((File) fileObj).getAbsolutePath();
            return p.startsWith(root);
        } catch (Throwable t) {
            return false;
        }
    }

    private static int fileHooks() {
        // 提前算好数据目录：微信会频繁 list 各种缓存目录，不加这层判断就是每次都全表比对
        try {
            Context c = Features.app;
            if (c != null) {
                File files = c.getFilesDir();
                if (files != null && files.getParentFile() != null) {
                    dataRoot = files.getParentFile().getAbsolutePath();
                }
            }
        } catch (Throwable ignored) {
            // 拿不到就退化成"每次都查"
        }
        int n = 0;
        try {
            XposedBridge.hookAllMethods(File.class, "listFiles", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (inside()) return;
                        if (!inOwnData(p.thisObject)) return;
                        Object r = p.getResult();
                        if (!(r instanceof File[])) return;
                        File[] in = (File[]) r;
                        if (!hasArtifact(in)) return;          // 绝大多数调用直接过，不做分配
                        List<File> out = new ArrayList<>(in.length);
                        for (File f : in) {
                            if (f == null) continue;
                            if (ARTIFACTS.contains(f.getName())) continue;
                            out.add(f);
                        }
                        p.setResult(out.toArray(new File[0]));
                    } catch (Throwable ignored) {
                        // 摘不掉就算了
                    }
                }
            });
            n++;
            XposedBridge.hookAllMethods(File.class, "list", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (inside()) return;
                        if (!inOwnData(p.thisObject)) return;
                        Object r = p.getResult();
                        if (!(r instanceof String[])) return;
                        String[] in = (String[]) r;
                        boolean hit = false;
                        for (String s : in) if (s != null && ARTIFACTS.contains(s)) { hit = true; break; }
                        if (!hit) return;
                        List<String> out = new ArrayList<>(in.length);
                        for (String s : in) if (s != null && !ARTIFACTS.contains(s)) out.add(s);
                        p.setResult(out.toArray(new String[0]));
                    } catch (Throwable ignored) {
                        // 同上
                    }
                }
            });
            n++;
        } catch (Throwable ignored) {
            // File 一定存在；这里只是防御
        }
        return n;
    }

    private static boolean hasArtifact(File[] in) {
        for (File f : in) {
            if (f != null && ARTIFACTS.contains(f.getName())) return true;
        }
        return false;
    }

    // ── ⑤ 痕迹清理 ───────────────────────────────────────────────────────────

    /**
     * 一键清掉宿主侧落过的痕迹：兜底 prefs 键 + 背景图 + 临时文件。
     *
     * 只删"我们自己写的"，不碰微信任何文件；调用方（面板）负责提示用户"清完开关状态会回到默认"。
     */
    static boolean wipe(Context ctx) {
        boolean ok = false;
        if (ctx == null) return false;
        try {
            enter();
            SharedPreferences sp = ctx.getSharedPreferences(hostPrefsFile(PKG), Context.MODE_PRIVATE);
            if (sp.contains(cfgPrefKey(PKG))) {
                sp.edit().remove(cfgPrefKey(PKG)).commit();
                ok = true;
            }
        } catch (Throwable ignored) {
            // 删不掉就继续清文件
        } finally {
            exit();
        }
        for (String name : ARTIFACTS) {
            try {
                File f = new File(ctx.getFilesDir(), name);
                if (f.isFile() && f.delete()) ok = true;
            } catch (Throwable ignored) {
                // 下一个
            }
            try {
                File f = new File(ctx.getCacheDir(), name);
                if (f.isFile() && f.delete()) ok = true;
            } catch (Throwable ignored) {
                // 下一个
            }
        }
        return ok;
    }

    /** 诊断/日志用：把异常栈里的模块帧摘掉再写字面。 */
    static String scrub(Throwable t) {
        if (t == null) return "";
        StringBuilder sb = new StringBuilder(t.getClass().getSimpleName());
        if (t.getMessage() != null) sb.append(": ").append(t.getMessage());
        return sb.toString();
    }

    private Veil() {}
}
