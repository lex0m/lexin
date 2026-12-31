package io.github.lex0m.lexin;

import android.app.Application;
import android.content.Context;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** 框架入口。静默：不写日志，异常不向外抛。 */
public final class Entry implements IXposedHookLoadPackage, IXposedHookZygoteInit {

    static final String HOST = Veil.HOST;
    static final String MODULE = Veil.PKG;

    /** 最早的入口回调：框架在这里把模块 APK 路径交给我们，主题资源才能直接从 APK 读。 */
    @Override
    public void initZygote(IXposedHookZygoteInit.StartupParam param) {
        try {
            Assets.init(param.modulePath);
        } catch (Throwable ignored) {
            // 素材不可用就不管了
        }
    }

    /**
     * 每个宿主进程**只写一行**"我还活着"。
     *
     * **默认不写**（发布版零日志）；只有在面板里打开过「诊断日志」之后，重启微信才会写这一行。
     * 有了它就能分清"框架没加载模块"和"加载了但没生效"：
     *   有这行 → 模块进了这个进程（问题在功能层，看后面的适配数）
     *   没这行 → 框架层面就没加载（去查作用域/重启/框架版本，跟模块无关）
     * 只放版本号 + 系统版本 + 适配数，不含任何内部结构。
     */
    private static final java.util.concurrent.atomic.AtomicBoolean SAID =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    static void alive(String where) {
        if (!Log.runtimeOn()) return;       // 默认关：不写日志就不写，一个字都不留
        if (!SAID.compareAndSet(false, true)) return;
        try {
            XposedBridge.log("lexin v" + Features.MODULE_VERSION + " alive in " + where
                    + " (Android " + android.os.Build.VERSION.SDK_INT + ") · " + Status.summary());
        } catch (Throwable ignored) {
            // 日志永不抛异常
        }
    }

    /**
     * 这些微信子进程里装 hook 没有意义，但会重复跑一遍「抓 dex / 装十几个功能」，
     * 白耗启动时间和电量（微信冷启时会同时拉起下面这些进程）：
     *   :xweb_*               内置浏览器的沙箱进程（只跑网页，没有微信界面）
     *   :sandboxed_process*   小程序 / 网页沙箱
     *   :warmup               预热空进程
     * 其余进程（主进程 / :push / :appbrand0、1 / :tools 等）照旧装 —— 去广告的小程序
     * 开屏拦截就在 :appbrand 里，不能一刀切。
     */
    private static boolean skipProcess(String processName) {
        if (processName == null) return false;          // 老框架拿不到进程名：维持原行为
        int i = processName.indexOf(':');
        if (i < 0) return false;                        // 主进程
        String sub = processName.substring(i + 1);
        return sub.startsWith("xweb") || sub.startsWith("sandboxed_process")
                || sub.startsWith("warmup");
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!HOST.equals(lp.packageName)) return;
        if (skipProcess(lp.processName)) return;
        try {
            XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                // ★ 必须是 param.thisObject（Application 本体）。
                                //   attach 阶段 LoadedApk.mApplication 还没赋值，
                                //   context.getApplicationContext() 返回 null —— v1.6.0 及之前
                                //   一直拿的是 null，导致 Storage/Prefs/状态推送全在跑默认值。
                                Features.install((Context) param.thisObject, lp.classLoader);
                            } catch (Throwable ignored) {
                                // 静默
                            }
                            alive(android.app.Application.getProcessName());
                        }
                    });

            // Tinker 在 attachBaseContext 之后才把补丁 dex 挂上（DelegateLastClassLoader）。
            // onCreate 是更早于"首个 Activity"的可靠时点：在这里再采纳一次运行时 loader，
            // 后台（没有 Activity）的收消息路径也能挂到真正执行的类上。
            XposedHelpers.findAndHookMethod(Application.class, "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            try {
                                // ★ v1.7.22（免 root 框架兜底）：LSPatch/NPatch 用
                                //   org.lsposed.lspatch.loader.LSPApplication / LSPAppComponentFactory
                                //   顶替宿主 Application，个别分支不经过 Application.attach(Context)；
                                //   那条 hook 不响 ⇒ install 永远不跑 ⇒ 模块"加载了但什么都不做"，
                                //   而且默认零日志，现场看不出任何异常。onCreate 是最后一道可靠时点。
                                //   install 幂等（installed 标志），重复调用无副作用。
                                if (Features.app == null) {
                                    Context c = (Context) p.thisObject;
                                    Features.install(c, c.getClass().getClassLoader());
                                    alive(android.app.Application.getProcessName());
                                }
                                // v1.7.32：只采纳 Application 实例自己的 loader（权威运行时 loader）。
                                // 以前先后 adopt 线程上下文 loader 与 Application loader；两者不同时
                                // 第二次会改 loader 而不重挂 hook（现已重挂，但仍不该来回切）。
                                ClassLoader appCl = null;
                                try {
                                    appCl = ((Context) p.thisObject).getClass().getClassLoader();
                                } catch (Throwable ignored2) { }
                                if (appCl != null) {
                                    Features.adoptLoader(appCl);
                                } else {
                                    ClassLoader tcl = Thread.currentThread().getContextClassLoader();
                                    if (tcl != null) Features.adoptLoader(tcl);
                                }
                            } catch (Throwable ignored) {
                                // 采纳失败就等首个 Activity
                            }
                        }
                    });
            // ── 第三兜底（v1.7.27）──
            // 晚注入的框架（太极 / 虚拟空间 / 个别 LSPatch 分支）既不走 Application.attach，
            // 也不走 Application.onCreate —— 注释里一直写着"等首个 Activity"，但代码里从来没有。
            // 症状是模块 inert 且默认零日志，现场完全看不出发生了什么。
            // 这里挂 Activity.onCreate 作为最后时点：命中一次就装，之后靠 installed 幂等失效。
            XposedHelpers.findAndHookMethod(android.app.Activity.class, "onCreate",
                    android.os.Bundle.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            try {
                                Object a = p.thisObject;
                                if (a == null) return;
                                if (Features.app == null) {
                                    Features.install((Context) a, a.getClass().getClassLoader());
                                    alive("first-activity");
                                }
                                Features.adoptLoader(a.getClass().getClassLoader());
                            } catch (Throwable ignored) {
                                // 静默
                            }
                        }
                    });
        } catch (Throwable ignored) {
            // 静默
        }
    }
}
