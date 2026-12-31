package io.github.lex0m.lexin;

/** 日志：发布版静默。写出去的每一行都会落进宿主的模块日志，等于留痕迹。 */
final class Log {

    /** 由 build.sh 按 --debug 生成（见 BuildFlags），正式包恒为 false。 */
    private static final boolean DEBUG = BuildFlags.DEBUG;

    /**
     * 运行时开关：面板里可以打开（排查现场问题用）。
     * **默认关** —— 发布版一个字都不写；要排查时在面板里打开，重启微信后才会开始记录。
     */
    private static volatile boolean runtime = false;
    /** XposedBridge.log 的反射句柄；模块自己的进程没有 Xposed 类，这里保持空实现。 */
    private static volatile java.lang.reflect.Method xpLog;
    private static volatile boolean xpChecked = false;

    private static void writeXposed(String msg) {
        try {
            if (!xpChecked) {
                synchronized (Log.class) {
                    if (!xpChecked) {
                        try {
                            Class<?> c = Class.forName("de.robv.android.xposed.XposedBridge",
                                    false, Log.class.getClassLoader());
                            xpLog = c.getMethod("log", String.class);
                        } catch (Throwable ignored) { }
                        xpChecked = true;
                    }
                }
            }
            java.lang.reflect.Method m = xpLog;
            if (m != null) m.invoke(null, msg);
        } catch (Throwable ignored) { }
    }

    /**
     * 内存环形缓冲（v1.7.11）：只为「一键诊断导出」留现场。
     *
     * **不落盘、不打日志**，只在进程里留最近 800 行。以前排查要么手抄 logcat、
     * 要么让用户去 LSPosed 里翻日志 —— 真到了现场，这两条都不现实。
     * 记录动作在开关之前执行：发布版不打印，但导出时仍然拿得到最近发生了什么。
     */
    private static final java.util.ArrayDeque<String> RING =
            new java.util.ArrayDeque<String>();
    private static final int RING_MAX = 800;

    /** SimpleDateFormat 不是线程安全的，而且 android.text.format.DateFormat 不认 "SSS"（会原样输出）。 */
    private static final java.text.SimpleDateFormat STAMP =
            new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US);

    private static void record(String level, String msg) {
        try {
            String ts;
            synchronized (STAMP) {
                ts = STAMP.format(new java.util.Date());
            }
            String line = level + " " + ts + " " + msg;
            synchronized (RING) {
                RING.addLast(line);
                while (RING.size() > RING_MAX) RING.removeFirst();
            }
        } catch (Throwable ignored) {
            // 记不下也不影响主流程
        }
    }

    /** 导出用：把环形缓冲整份取出来（旧 → 新）。 */
    static String dumpRing() {
        StringBuilder sb = new StringBuilder(RING_MAX * 48);
        synchronized (RING) {
            for (String s : RING) sb.append(s).append('\n');
        }
        return sb.toString();
    }

    static void setRuntime(boolean on) {
        runtime = on;
    }

    static boolean runtimeOn() {
        return DEBUG || runtime;
    }

    /** App 进程用（那里没有 XposedBridge）：只在 DEBUG 构建里输出。 */
    static void a(String msg) {
        record("A", msg);                       // 环形缓冲先记：导出时才有现场
        if (!DEBUG && !runtime) return;
        try {
            android.util.Log.i("lexin", msg);
        } catch (Throwable ignored) {
            // 日志永不抛异常
        }
    }

    /**
     * 高频行（命中计数）专用：只写框架日志，**不进环形缓冲**（v1.7.25）。
     *
     * 真机诊断包里的现场：800 行里有 700 多行是 "svc-hit: 撤回标记"，
     * 真正有用的（锚点解析失败、广播被拦、面板构建）全被挤掉了。
     * 命中数本来就有 Probe 的计数器，不需要每命中一次就占一行环形缓冲。
     */
    static void dNoRing(String msg) {
        if (!DEBUG && !runtime) return;
        try {
            writeXposed(msg);
        } catch (Throwable ignored) {
            // 日志永不抛异常
        }
    }

    /** 低频但重要的事件行：进环 + 进 logcat，不进 XposedBridge（Vector 那条看不到）。 */
    static void event(String msg) {
        record("E", msg);
        if (!DEBUG && !runtime) return;
        try {
            android.util.Log.d("mm", msg);
        } catch (Throwable ignored) {
            // 同上
        }
    }

    /** Emits only when DEBUG is on（或用户临时打开了运行时日志）. */
    static void d(String msg) {
        record("D", msg);                       // 同上：打印与记录是两条独立的路
        if (!DEBUG && !runtime) return;
        try {
            writeXposed(msg);
        } catch (Throwable ignored) {
            // 日志永不抛异常
        }
        // v1.7.26 热修：Vector 框架不把 XposedBridge.log 写进 /data/adb/lspd/log，
        // 现场只能靠"模块内环形缓冲"，可导出但又得用户手动点。
        // 这里同时写一条 logcat（中性 tag，别的应用读不到系统日志），
        // 排查时可以直接 `logcat -d | grep svc-` 拿到模块自己的时间线。
        try {
            android.util.Log.d("mm", msg);
        } catch (Throwable ignored) {
            // 同上
        }
    }
}
