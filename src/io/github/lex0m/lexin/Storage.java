package io.github.lex0m.lexin;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 配置存储（v1.5 重构：微信进程零落盘）。
 *
 * 设计约束（用户口径：数据不进微信目录 / 自隐藏 / 跨进程 / 无痕 / 稳定）：
 *   1. **唯一数据源 = 模块私有目录 {@code files/.cfg}**，微信进程只读内存镜像，一个字节都不往
 *      {@code /data/data/com.tencent.mm} 里写。老版本把 24 个 {@code ap_*} 键写进微信自己的
 *      {@code com.tencent.mm_preferences.xml}，那是最好抓的证据，已彻底移除。
 *   2. 跨进程（v1.7.31）：优先 {@link BgProvider}（ContentProvider，manifest 加了
 *      {@code android:forceQueryable="true"}，包可见性不再挡路）：读 = {@code call("getAll")}，
 *      写 = {@code call("put")} / {@code call("putAll")}。失败才退回 {@link CfgBus} 广播；
 *      两条路都不往微信目录写东西。XSharedPreferences 只作为只读镜像通道保留。
 *   3. 微信侧带内存缓存（首次一次 IPC，之后零 IPC），模块侧改完推一次全量刷新缓存。
 *   4. 失败一律降级为默认值：provider 没起来 / 被禁 / 抛异常都不影响微信正常运行。
 *   5. 模块侧文件做字节混淆（XOR），即使被 root 工具或备份提取也读不出功能开关语义。
 */
final class Storage {

    private static final String T = "svc-store: ";

    // ── 数据位置（全部在模块私有目录，微信读不到） ─────────────────────────
    /** 配置文件名（模块私有目录下，点号开头）。 */
    private static final String DATA_FILE = ".cfg";
    /**
     * 配置版本号（v1.7.24）。
     *
     * 唯一权威是模块私有目录的 .cfg；版本号单调递增，用于合并与纠偏。
     * v1.7.31 起微信自己的 prefs 不再保留任何镜像（老版本留下的键会在启动时迁移后删除，
     * 见 {@link #convergeHost} / {@link #migrateLegacyPrefs}）。
     */
    static final String K_REV = "_r";
    /** 模块侧包名：宿主侧据此判断"我在哪一边"。 */
    private static final String MODULE_PKG = Veil.PKG;

    // ── keys（对外 API 不变，其它 50 个文件零改动） ────────────────────────

    static final String K_RECALL = "recall";
    /** 防撤回自己（默认关：拦自己撤回会变成"我撤不回自己的消息"，属于异常行为）。 */
    static final String K_RECALL_SELF = "recall_self";
    static final String K_MOMENTS = "moments";
    static final String K_ADS = "ads";
    static final String K_MEDIA = "media";
    static final String K_LIMITS = "limits";
    static final String K_EMOJI = "emoji";
    static final String K_DICE = "dice";
    static final String K_FIST = "fist";
    static final String K_THEME = "theme";
    static final String K_BG = "bg_chat";
    static final String K_BG_HOME = "bg_home";
    static final String K_SCAN = "scan_free";
    /** 诊断日志开关（默认关：发布版一个字都不写）。 */
    static final String K_DIAG = "diag_log";
    /** v1.3 自动语音转文字（默认关：调微信官方转文字，联网识别）。 */
    static final String K_VOICE_TEXT = "voice_text";
    /**
     * v1.7.8 语音导出 MP3 的码率（kbps，默认 48）。
     *
     * 值域在 VoiceExport 里夹到 16~192，这里只存用户选择。
     * 原来的键名是硬编码字符串 "voice_kbps"，散在 ConvertActivity / ForwardPlus 两处
     * （面板一直没入口）——收成常量，改一处就够。
     */
    static final String K_VOICE_KBPS = "voice_kbps";
    /** v1.3 悬浮聊天底栏（默认关：改输入栏外观）。 */
    static final String K_FLOAT_FOOTER = "float_footer";
    /** v1.3 批量分类标签（默认关：走微信官方 netscene 改标签）。 */
    static final String K_BATCH_LABEL = "batch_label";
    /** v1.3.1 主页悬浮底栏（默认关：改主页 TabBar 外观）。 */
    static final String K_HOME_FLOAT_TAB = "home_float_tab";
    /**
     * v1.5 环境隐蔽（默认开）：拦微信自己的三道探针 + 让「已装应用」里查不到本模块。
     * 默认开是刻意的——它不是功能，是我们能一直在的前提。
     */
    static final String K_STEALTH = "stealth";

    // ── 状态 ─────────────────────────────────────────────────────────────────

    private static volatile Context appCtx;
    private static volatile boolean hostSide = false;
    private static volatile boolean inited = false;
    /** 微信侧：从 provider 拉来的全量镜像；模块侧：本地文件的镜像。 */
    /**
     * 配置内存镜像。**必须是并发容器**：读路径（hook 回调线程）不加锁，
     * 写路径（面板/广播线程）在 synchronized 里 clear+put —— 用 HashMap 的话，
     * 读线程会在 clear 与 put 之间读到半张空表，配置瞬间回默认值。
     */
    private static final Map<String, String> mem = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean loaded = false;
    private static volatile boolean loading = false;
    private static volatile long stamp = 0L;
    private static volatile boolean watching = false;
    /** 只在模块侧用：脏标记，写操作后立即落盘（低频，开销可忽略）。 */
    private static volatile boolean dirty = false;
    /**
     * 配置是否已经真的拿到（模块镜像读到了，或广播推送到了）。
     *
     * 懒挂载必须看这个：拿不到配置时按默认值"不挂"会把用户开着的功能饿死，
     * 所以只有"确认拿到配置且明确是关"才跳过挂载。
     */
    private static volatile boolean confident = false;

    /**
     * 宿主侧「刚写、还没被模块确认」的键（v1.7.24）。
     *
     * 模块侧会周期性/事件性推全量（{@link #applyRemote}），而全量推送是整份替换 ——
     * 只要有一次 PUT 没送到（广播被拦、模块进程刚被冻结），下一条全量就会把用户刚点的开关**冲掉**。
     * 这里给最近 120 秒内的本地写入上一把锁：全量到达时先把本地值盖回去，
     * 等到模块真的回了相同（或更新）的值再撤锁。
     */
    private static final Map<String, String> pendingVal = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, Long> pendingTs = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long PENDING_TTL = 120000L;

    /** 配置通道计数（v1.7.25）：广播被系统/ROM 拦掉时，面板能直接看出来。 */
    private static final java.util.concurrent.atomic.AtomicInteger reqCount =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger fullCount =
            new java.util.concurrent.atomic.AtomicInteger();
    private static volatile long lastFullAt = 0L;

    /** 诊断用的最后一条内部消息（只存内存，绝不落盘）。 */
    private static volatile String lastDiag = "";
    /** XSharedPreferences（模块镜像）拉取结果：0 未试 / 1 成功 / -1 失败（v1.7.27）。 */
    private static volatile int prefsPull = 0;
    /** v1.7.31：ContentProvider 通道计数（微信可见模块组件后，这是最静默的跨进程通道）。 */
    private static final java.util.concurrent.atomic.AtomicInteger provAttempt =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger provOk =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 同一时刻只允许一次拉取（provider 成功就不再发广播）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean pulling =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /**
     * v1.7.32：Provider 不可用时的退避。实测 Android 15/HyperOS 上普通模块即使声明
     * forceQueryable，微信侧 ContentResolver.call 仍被包可见性过滤为 No provider info；
     * 不缓存失败会每个开关/每 15 秒状态推送都打一次错误日志并重复 binder 调用。
     */
    private static volatile long providerBlockedUntil = 0L;

    static boolean providerAllowed() {
        return System.currentTimeMillis() >= providerBlockedUntil;
    }

    static void providerSucceeded() {
        providerBlockedUntil = 0L;
    }

    static void providerFailed() {
        providerBlockedUntil = System.currentTimeMillis() + 60_000L;
    }

    // ── init ─────────────────────────────────────────────────────────────────

    static void init(Context ctx) {
        if (inited) return;
        synchronized (Storage.class) {
            if (inited) return;
            try {
                appCtx = ctx;
                if (ctx != null) {
                    String pkg = ctx.getPackageName();
                    hostSide = Veil.HOST.equals(pkg);
                }
                if (hostSide) {
                    // v1.6：宿主侧零落盘、零读宿主文件。先读模块侧镜像（只读），
                    // 读不到就等广播，再没有就用默认值。
                    //
                    // v1.7.22（免 root 自审）：模块没被独立安装时**不存在模块 prefs**，
                    // 去反射 XSharedPreferences 只会白等一次（Vector 的实现里有
                    // XSharedPreferences-Daemon，缺文件时可能走 daemon/IPC），
                    // 而且它在 Application.attach 期间是同步调的 —— 直接跳过，读微信侧镜像。
                    // ★ v1.7.27：这里以前有 `if (Compat.moduleInstalled())` 门禁。
                    //   moduleInstalled() 用 PackageManager 查模块包，而微信 targetSdk 34 且
                    //   没有 QUERY_ALL_PACKAGES —— **在微信进程里恒为 false**（包可见性），
                    //   于是"唯一不依赖模块进程的配置通道"被自家门禁整条关死，
                    //   真机只剩"微信自己的 prefs 自写自读"。改为无条件尝试：
                    //   读不到只是多一次极短的失败（XP.read 内部吞异常并缓存失败）。
                    loadModulePrefs(ctx);
                    // v1.7.24：两份镜像按版本号取新的那份（修「改了重启回默认」）
                    convergeHost(ctx);
                    loaded = true;
                    watch();
                    prefetch();          // 内含：迁移旧键 → 拉最新全量
                    retryPull();         // v1.7.25：一次没拉到大不了，还有 4 次退避重试
                } else {
                    loadFromDisk();
                    loaded = true;
                    healBackground();
                    purgeLegacyPrefs(ctx);
                    // 模块侧：顺手把微信目录里的历史痕迹清掉（v1.4 及更早写入的 ap_* 键）。
                    // 这一步需要微信目录可写 —— 模块进程没有那个权限，改由下次宿主侧启动时清。
                }
                // v1.7.32：全部初始化成功后才封口；中途抛异常（OOM/类加载/PM 异常）
                // 时留着重试机会，不会让整个进程永久停在半初始化状态。
                inited = true;
            } catch (Throwable t) {
                log("init: " + t.getClass().getSimpleName());
            }
        }
    }

    /**
     * 模块侧：清掉 v1.4 之前留下的 prefs 文件（{@code svc.xml} 里的 {@code ap_*} 键）。
     *
     * 这些键从 v1.5 起就没有任何读取方了，但文件一直在模块私有目录里：
     * ① 备份/换机时会被带走，等于把历史功能名写进备份；② 枚举 prefs 时多一个能对上的名字。
     * 只删"确认不是当前配置"的那一个文件，删失败不影响任何功能。
     */
    private static void purgeLegacyPrefs(Context ctx) {
        try {
            if (ctx == null) return;
            java.io.File dir = new java.io.File(ctx.getApplicationInfo().dataDir, "shared_prefs");
            java.io.File legacy = new java.io.File(dir, "svc.xml");
            if (legacy.isFile() && legacy.delete()) {
                log("legacy prefs removed");
            }
        } catch (Throwable t) {
            // 删不掉就留着，不影响功能
        }
    }

    /**
     * 后台预取：不阻塞调用方。拿不到就继续用默认值，下一次读会再触发一次预取。
     */
    private static void prefetch() {
        if (!hostSide) return;
        tryPull(appCtx);
    }

    /**
     * 宿主侧一次拉取（v1.7.31）：优先 ContentProvider（微信可见 forceQueryable 的模块
     * provider），失败再退回广播。两条路都不往微信自己的目录写任何东西。
     */
    private static void tryPull(final Context c) {
        if (c == null || !pulling.compareAndSet(false, true)) return;
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        migrateLegacyHostFiles(c);   // 旧背景图/卡片图迁进模块目录后删除
                        migrateLegacyPrefs(c);       // 先把 v1.4 老键搬走并清掉
                        if (providerPull(c)) return; // provider 成功：不再发广播
                        CfgBus.requestAll(c);        // 退回广播（仍不通就等 retryPull）
                    } finally {
                        pulling.set(false);
                    }
                }
            }, "s" + Integer.toHexString((int) (System.nanoTime() & 0xFFF)));
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            pulling.set(false);
        }
    }

    /** 宿主侧：通过 ContentProvider 拿全量；成功即写入内存镜像。 */
    private static boolean providerPull(Context c) {
        if (!providerAllowed()) return false;
        provAttempt.incrementAndGet();
        try {
            Bundle b = c.getContentResolver().call(
                    BgProvider.uriOf(BgProvider.PATH_ALL), "getAll", null, null);
            if (b == null) { providerFailed(); return false; }
            ArrayList<String> kv = b.getStringArrayList(BgProvider.KEY_KV);
            if (kv == null) { providerFailed(); return false; }
            provOk.incrementAndGet();
            providerSucceeded();
            applyRemote(kv);
            return true;
        } catch (Throwable t) {
            providerFailed();
            log("provider pull: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 宿主侧：通过 ContentProvider 写一项；失败返回 false（调用方退回广播）。 */
    private static boolean providerPut(String key, String encoded) {
        Context c = appCtx;
        if (c == null || key == null || !providerAllowed()) return false;
        provAttempt.incrementAndGet();
        try {
            Bundle in = new Bundle();
            in.putString(BgProvider.KEY_KEY, key);
            in.putString(BgProvider.KEY_VAL, encoded);
            Bundle out = c.getContentResolver().call(
                    BgProvider.uriOf(BgProvider.PATH_ALL), "put", null, in);
            if (out == null || !out.getBoolean("ok", false)) { providerFailed(); return false; }
            provOk.incrementAndGet();
            providerSucceeded();
            return true;
        } catch (Throwable t) {
            providerFailed();
            log("provider put: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 宿主侧：通过 ContentProvider 一次推回整份配置；失败返回 false。 */
    private static boolean providerPutAll(Map<String, String> map) {
        Context c = appCtx;
        if (c == null || map == null || !providerAllowed()) return false;
        provAttempt.incrementAndGet();
        try {
            ArrayList<String> kv = new ArrayList<>(map.size());
            for (Map.Entry<String, String> e : map.entrySet()) {
                kv.add(e.getKey() + "=" + e.getValue());
            }
            Bundle in = new Bundle();
            in.putStringArrayList(BgProvider.KEY_KV, kv);
            Bundle out = c.getContentResolver().call(
                    BgProvider.uriOf(BgProvider.PATH_ALL), "putAll", null, in);
            if (out == null || !out.getBoolean("ok", false)) { providerFailed(); return false; }
            provOk.incrementAndGet();
            providerSucceeded();
            return true;
        } catch (Throwable t) {
            providerFailed();
            log("provider putAll: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 宿主侧：把一项改动送出去（provider 优先，失败退回广播）；不写微信目录。 */
    private static void sendHostKeyAsync(final String key, final String encoded) {
        if (!hostSide || appCtx == null || key == null) return;
        try {
            Veil.thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (!providerPut(key, encoded)) {
                            CfgBus.putRemote(appCtx, key, encoded);
                            // Provider 不可用（包可见性被系统过滤）→ 在当前进程自己的 prefs
                            // 留一份混淆镜像；否则设置只在本次进程内存里，重启即丢。
                            writeHostPrefs();
                        }
                    } catch (Throwable ignored) {
                        // 发不出去就只在本次会话生效
                    }
                }
            }, true).start();
        } catch (Throwable t) {
            try {
                if (!providerPut(key, encoded)) {
                    CfgBus.putRemote(appCtx, key, encoded);
                    writeHostPrefs();
                }
            } catch (Throwable ignored) {
                // 同上
            }
        }
    }

    /**
     * 宿主侧旧痕迹迁移（v1.7.31）。
     *
     * 老版本在通道不通时把壁纸/卡片图写进微信自己的 files/（.bg.dat / .card.dat），
     * 并把调试视图树也写在那里（tree.txt / P??-page.txt / L??-*.txt）。
     * provider 可见后先把图片迁回模块私有目录再删旧文件；迁移不成功的图片保留，
     * 不丢用户数据。调试件无条件清理。
     */
    private static void migrateLegacyHostFiles(Context ctx) {
        if (ctx == null) return;
        try {
            File dir = ctx.getFilesDir();
            String[][] imgs = {
                    {".bg.dat", BgProvider.PATH_BG},
                    {".card.dat", BgProvider.PATH_CARD},
            };
            for (String[] pair : imgs) {
                File f = new File(dir, pair[0]);
                if (!f.isFile() || f.length() <= 0) continue;
                java.io.InputStream in = null;
                java.io.OutputStream out = null;
                try {
                    out = ctx.getContentResolver().openOutputStream(
                            BgProvider.uriOf(pair[1]));
                    if (out == null) continue;
                    in = new FileInputStream(f);
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.flush();
                    f.delete();         // 只有写成功才删旧文件
                } catch (Throwable ignored) {
                    // provider 还不可用：图片留在原处，下一轮再试
                } finally {
                    try { if (in != null) in.close(); } catch (Throwable ignored) { }
                    try { if (out != null) out.close(); } catch (Throwable ignored) { }
                }
            }
            String[] junk = {"tree.txt", ".lexin"};
            for (String name : junk) {
                try {
                    File f = new File(dir, name);
                    if (f.isFile()) f.delete();
                } catch (Throwable ignored) { }
            }
            try {
                File[] kids = dir.listFiles();
                if (kids != null) {
                    for (File f : kids) {
                        if (f == null || !f.isFile()) continue;
                        String n = f.getName();
                        if (n.matches("^P\\d\\d-page\\.txt$")
                                || n.matches("^L\\d\\d-.+\\.txt$")) {
                            f.delete();
                        }
                    }
                }
            } catch (Throwable ignored) { }
        } catch (Throwable ignored) {
            // 清理失败不影响任何功能
        }
    }

    /** 微信侧：挂广播总线（CfgBus）。失败不影响任何功能。 */
    private static void watch() {
        if (watching || appCtx == null) return;
        watching = true;
        CfgBus.watchHost(appCtx);
    }

    // ── 读 ───────────────────────────────────────────────────────────────────

    private static void ensureLoaded() {
        if (loaded) return;
        if (hostSide) {
            prefetch();          // 只触发，不等 —— 本次调用用默认值返回
            return;
        }
        synchronized (Storage.class) {
            if (loaded) return;
            loadFromDisk();
            loaded = true;
        }
    }

    /** 缓存失效（模块侧改完 / 收到广播）。下一次读重新拉。 */
    static void invalidate() {
        synchronized (Storage.class) {
            loaded = false;
            stamp = 0L;
            confident = false;      // 配置失效 → 懒挂载闸门回到"未知"，维持旧行为
            if (hostSide) {
                // v1.7.24：宿主侧不能一清了之 —— 清了以后读到的全是默认值，
                // 而 ensureLoaded() 在宿主侧只触发异步预取，不等待 ⇒ 中间这段时间开关会"闪回默认"。
                // 这里直接从宿主镜像重建，pending 的写入再盖回去。
                java.util.Map<String, String> h = readHostPrefsMap();
                mem.clear();
                if (!h.isEmpty()) {
                    mem.putAll(h);
                    loaded = true;
                    confident = true;
                    CfgMerge.applyPending(mem, pendingVal, pendingTs,
                            System.currentTimeMillis(), PENDING_TTL);
                }
            } else {
                mem.clear();
            }
        }
    }

    /**
     * 迁移并清理 v1.4 及更早写进微信自己 prefs 的痕迹（{@code ap_<hex(hashCode)>} 键）。
     *
     * v1.5 第一版直接 remove() 掉，结果**把用户的配置也删了**（键名是 hashCode，删了不可反解）。
     * 现在改成：先把已知键的值按类型读出、经 provider 写进模块侧，再删微信侧的键。
     * 未知的 ap_ 键（反解不出来）只能删除 —— 那部分本来也用不上。
     * 只在宿主侧的后台线程跑：拿不到 provider 就留着不删，下次启动再试。
     */
    private static final String[] LEGACY_KEYS = {
            "bf_all_pages",
            "bf_alpha",
            "bf_bg",
            "bf_blur_on",
            "bf_blur_r",
            "bf_card_alpha",
            "bf_card_blur_on",
            "bf_card_blur_r",
            "bf_card_corner",
            "bf_card_dark",
            "bf_card_gap",
            "bf_card_glass",
            "bf_card_h",
            "bf_card_img",
            "bf_card_inset",
            "bf_card_on",
            "bf_cch",
            "bf_ccw",
            "bf_ccx",
            "bf_ccy",
            "bf_ch",
            "bf_corner_dp",
            "bf_corner_on",
            "bf_cw",
            "bf_cx",
            "bf_cy",
            "bf_dump",
            "bf_h",
            "bf_mode",
            "bf_scale",
            "bf_w",
            "q_d",
            "q_h",
            "fwd_menu",
            "fwd_select",
            "st_cap",
            "st_mode",
            "st_mul",
            "st_on",
            "st_rate",
            "st_target",
            "ads",
            "batch_label",
            "bg_chat",
            "bg_home",
            "diag_log",
            "dice",
            "emoji",
            "fist",
            "float_footer",
            "home_float_tab",
            "limits",
            "media",
            "moments",
            "recall",
            "scan_free",
            "theme",
            "voice_text",
            "theme_bar_tint",
            "theme_tab_tint",
    };

    /** 旧版物理键前缀（v1.4 及更早）。 */
    private static final String LEGACY_PREFIX = "ap_";

    /**
     * 微信侧本地兜底（v1.5.1）。
     *
     * v1.5 把配置改成「微信进程零落盘 + 纯广播」，在本机直接翻车：MIUI 的唤醒路径管控会把
     * 「微信 → 乐信」的广播判成 Security_WakePath 拒掉（logcat 实证：
     * {@code Broadcast Reject caller=com.tencent.mm callee=io.github.lex0m.lexin action=x.q}），
     * 于是微信每次启动都只能读默认值 —— 用户在面板里打开的开关永远不生效。
     *
     * 现在恢复 v1.4 的兜底：微信进程自己也存一份，写进它本来就在用的
     * {@code <pkg>_preferences}，键名做 hex 混淆（{@code ap_616473} = "ads"），
     * 不新建文件、不留明文语义。广播仍然保留，用于「模块侧改完立刻生效」。
     */
    private static String prefKey(String logical) {
        StringBuilder sb = new StringBuilder(LEGACY_PREFIX);
        try {
            for (byte b : logical.getBytes("UTF-8")) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
        } catch (Throwable ignored) {
            return LEGACY_PREFIX + Integer.toHexString(logical.hashCode());
        }
        return sb.toString();
    }

    /** 反解 {@link #prefKey}；老版本那种 hash 键解不出来（返回 null，交给迁移逻辑）。 */
    private static String prefLogical(String phys) {
        if (phys == null || !phys.startsWith(LEGACY_PREFIX)) return null;
        String hex = phys.substring(LEGACY_PREFIX.length());
        if (hex.isEmpty() || (hex.length() & 1) != 0) return null;
        try {
            byte[] b = new byte[hex.length() / 2];
            for (int i = 0; i < b.length; i++) {
                int v = Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
                if (v < 0x20 || v > 0x7E) return null;      // 老 hash 键不是 ASCII
                b[i] = (byte) v;
            }
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 微信侧启动：读模块侧镜像（v1.6.0）。
     *
     * v1.5.1 在这里读的是**微信自己的** prefs，并且把配置写回去当兜底 —— 那是整套方案里最硬的
     * 一处痕迹：微信只要枚举自己的 SharedPreferences 就能看见 ap_* 键，还能顺着键名反推功能。
     * 现在改成只读模块侧（XSharedPreferences，全反射），读不到就等广播，再没有就用默认值。
     * 宁可功能按默认档跑，也不往对方目录写一个字节。
     */
    private static void loadModulePrefs(Context c) {
        try {
            String blob = XP.read(MODULE_PKG, XP.KEY);
            if (blob == null || blob.isEmpty()) {
                prefsPull = -1;
                log("module prefs unavailable");
                return;
            }
            byte[] raw = android.util.Base64.decode(blob, android.util.Base64.NO_WRAP);
            byte[] plain = xor(raw, raw.length);
            String text = new String(plain, "UTF-8");
            int n = 0;
            synchronized (Storage.class) {
                mem.clear();
                for (String line : text.split("\n")) {
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    mem.put(line.substring(0, eq), line.substring(eq + 1));
                    n++;
                }
            }
            if (n > 0) {
                confident = true;
                prefsPull = 1;
                log("module prefs loaded " + n);
            }
        } catch (Throwable t) {
            log("module prefs: " + t.getClass().getSimpleName());
        }
    }

    private static void migrateLegacyPrefs(Context ctx) {
        try {
            // 运行期拼装：dex 常量池里不留这个文件名（R8 会把字面量拼接折叠，必须用运行期值派生）
            String legacyFile = ctx.getPackageName() + "_preferences";
            android.content.SharedPreferences old =
                    ctx.getSharedPreferences(legacyFile, Context.MODE_PRIVATE);
            Map<String, ?> all = old.getAll();
            if (all == null || all.isEmpty()) return;

            android.content.SharedPreferences.Editor e = null;
            int migrated = 0;
            java.util.Set<String> done = new java.util.HashSet<>();
            for (String logical : LEGACY_KEYS) {
                String phys = LEGACY_PREFIX + Integer.toHexString(logical.hashCode());
                if (!all.containsKey(phys)) continue;
                done.add(phys);
                Object v = all.get(phys);
                String enc = null;
                if (v instanceof Boolean) enc = encodeBool((Boolean) v);
                else if (v instanceof Integer) enc = encodeInt((Integer) v);
                else if (v instanceof String) enc = encodeStr((String) v);
                if (enc == null) continue;
                put(logical, enc);
                if (e == null) e = old.edit();
                e.remove(phys);
                migrated++;
            }
            // v1.5.1 写过「ap_+字节hex」形式的键。以前这里把所有 ap_* 一律 remove，
            // 认不出的（正是 v1.5.x 用户的数据）被直接删掉 —— 升级即丢配置。
            // 现在先按 hex 反解再迁一次，最后只删确实搬走了的。
            for (String k : all.keySet()) {
                if (k == null || !k.startsWith(LEGACY_PREFIX)) continue;
                if (done.contains(k)) continue;                  // 已经在上面的循环里处理过
                String logical = prefLogical(k);
                if (logical != null && !mem.containsKey(logical)) {
                    Object v = all.get(k);
                    String enc = null;
                    if (v instanceof Boolean) enc = encodeBool((Boolean) v);
                    else if (v instanceof Integer) enc = encodeInt((Integer) v);
                    else if (v instanceof String) enc = encodeStr((String) v);
                    if (enc != null) {
                        put(logical, enc);
                        migrated++;
                    }
                }
                if (e == null) e = old.edit();
                e.remove(k);
            }
            if (e != null) e.apply();
            if (migrated > 0) {
                log("migrated " + migrated + " legacy keys");
                invalidate();
                prefetch();
            }
        } catch (Throwable ignored) {
            // 迁移失败不影响功能：微信侧继续用默认值，模块侧继续用自己的文件
        }
    }

    /**
     * 背景图自愈：图已经在模块侧（bg.img）但配置项为空（升级/迁移后常见）——
     * 把「有背景」补回去，否则用户会看到背景没了。
     */
    private static void healBackground() {
        try {
            if (appCtx == null) return;
            File bg = new File(appCtx.getFilesDir(), "bg.img");
            if (!bg.isFile() || bg.length() <= 0) return;
            if (!str("bf_bg", "").isEmpty()) return;
            put("bf_bg", encodeStr("host"));
            put("theme", encodeBool(true));
            log("background healed");
        } catch (Throwable ignored) {
            // 自愈失败不影响其它功能
        }
    }

    /** provider 读全量用：返回当前镜像（不改内部状态）。 */
    static Map<String, String> snapshot() {
        ensureLoaded();
        synchronized (Storage.class) {
            return new HashMap<>(mem);
        }
    }

    /** 模块侧写入口（来自 PUT）：值已是编码后的 b:/i:/s: 形式。 */
    static void putEncoded(String key, String encoded) {
        put(key, encoded);
    }

    /**
     * 模块侧批量写入口（来自 PUT_ALL，v1.7.24）。
     *
     * 逐项 put() 会触发 N 次落盘 + N 条回推广播（30 个键就是 30 次 IO 与 30 条广播）。
     * 这里一次合并、一次落盘、一次回推。
     */
    static void applyBulkEncoded(java.util.List<String> kv) {
        if (kv == null || kv.isEmpty()) return;
        synchronized (Storage.class) {
            for (String line : kv) {
                int eq = line == null ? -1 : line.indexOf('=');
                if (eq <= 0) continue;
                mem.put(line.substring(0, eq), line.substring(eq + 1));
            }
            bumpRevLocked();
            loaded = true;
            confident = true;
        }
        if (hostSide) {
            pushAllRemote();
        } else {
            dirty = true;
            flush();
            notifyHosts();
        }
    }

    /**
     * 微信侧：收到模块推来的全量（{@link CfgBus#FULL}）。整份替换内存镜像。
     *
     * v1.7.24：改成**按版本号合并**，不再无条件整份替换 ——
     *   ① 全量比本地旧（模块还没收到刚才那条 PUT）⇒ 只补本地没有的键，本地新值原样保留；
     *   ② 全量比本地新 ⇒ 整份接收，但 pending 里还没被确认的本地写入仍然盖回去；
     *   ③ 收到与 pending 相同的值 ⇒ 视为模块已确认，撤锁。
     * 这条是"开关点了、过几秒自己弹回去"的直接原因。
     */
    static void applyRemote(java.util.List<String> kv) {
        if (kv == null) return;
        noteFull();                 // 通道自述用：真的收到模块推来的全量
        Map<String, String> remote = CfgMerge.parse(kv);
        boolean ready;
        synchronized (Storage.class) {
            // 合并规则见 CfgMerge（纯函数，有单元测试）：版本号大的赢，pending 在保护期内优先
            CfgMerge.merge(mem, remote, pendingVal, pendingTs,
                    System.currentTimeMillis(), PENDING_TTL);
            stamp = System.currentTimeMillis();
            loaded = true;
            loading = false;
            // 空列表不算"拿到配置"：首次安装时模块侧可能还没写出任何键，
            // 把它当"用户全关了"会让懒挂载把功能饿死。
            if (!mem.isEmpty()) confident = true;
            ready = confident;
        }
        // 配置到位 → 让 Features 补装那些因为"配置未知"被跳过的默认关功能
        if (ready) {
            // v1.7.32：只有 Provider 真的可用过或模块镜像可读时才清理宿主兜底镜像；
            // 否则 Android 15 包可见性拦截 + ROM 广播拦截下清掉后重启就丢配置。
            if (hostSide && (prefsPull > 0 || provOk.get() > 0) && pendingVal.isEmpty()) {
                purgeHostPrefs();
            }
            try {
                if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                    Features.onConfigReady();
                } else {
                    new android.os.Handler(android.os.Looper.getMainLooper())
                            .post(new Runnable() {
                                @Override
                                public void run() {
                                    try { Features.onConfigReady(); } catch (Throwable ignored) { }
                                }
                            });
                }
            } catch (Throwable ignored) {
                // 模块还没初始化完就忽略，下次推送再来
            }
        }
    }

    /** 模块侧：读自己的文件（混淆后按行 k=v）。 */
    private static void loadFromDisk() {
        if (appCtx == null) return;
        File f = dataFile();
        if (f == null || !f.isFile() || f.length() <= 0) return;
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(f.length(), 256 * 1024)];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n <= 0) break;
                off += n;
            }
            byte[] plain = xor(buf, off);
            String text = new String(plain, 0, off, "UTF-8");
            synchronized (Storage.class) {
                mem.clear();
                for (String line : text.split("\n")) {
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    mem.put(line.substring(0, eq), unescape(line.substring(eq + 1)));
                }
            }
        } catch (Throwable t) {
            log("disk read: " + t.getClass().getSimpleName());
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
        }
    }

    // ── 写 ───────────────────────────────────────────────────────────────────

    /**
     * 唯一的写入口。
     * 模块侧 → 写自己的文件；微信侧 → 走广播让模块进程写 + 自己留一份兜底镜像。
     *
     * v1.7.24：每次写都推进配置版本号（{@link #K_REV}），并记进 pending（防止被旧的全量冲掉）。
     */
    /**
     * 只写本侧的界面偏好（v1.7.24）。
     *
     * 折叠状态这类键跟功能无关，但走 {@link #put} 会推一条广播把模块进程唤醒 ——
     * 用户点一下"收起"，手机上就多一次跨进程唤醒，纯属噪音。这类键只留在宿主镜像里。
     */
    static void setLocal(String key, boolean value) {
        try {
            if (key == null) return;
            synchronized (Storage.class) {
                mem.put(key, encodeBool(value));
                bumpRevLocked();
            }
            if (hostSide) sendHostKeyAsync(key, encodeBool(value));
            else { dirty = true; flush(); }
        } catch (Throwable ignored) {
            // 界面偏好写不进去不影响任何功能
        }
    }

    private static void put(String key, String encoded) {
        if (key == null) return;
        boolean host;
        synchronized (Storage.class) {
            mem.put(key, encoded);
            bumpRevLocked();
            host = hostSide;
            if (host) {
                pendingVal.put(key, encoded);
                pendingTs.put(key, System.currentTimeMillis());
            }
        }
        if (host) {
            // v1.7.31：宿主进程零落盘 —— 优先 provider（forceQueryable），失败再退回广播。
            // 不再写微信自己的 prefs：哪怕通道不通，也只把改动留在本次进程内存里。
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                sendHostKeyAsync(key, encoded);   // 不让 UI 线程等一次跨进程 IPC
            } else {
                try {
                    if (!providerPut(key, encoded)) CfgBus.putRemote(appCtx, key, encoded);
                } catch (Throwable ignored) {
                    // 发不出去就只在本次会话生效
                }
            }
        } else {
            dirty = true;
            flush();
            notifyHosts();
        }
    }

    /** 版本号只增不减：同一毫秒内连续改多项也能分出先后。 */
    private static long bumpRevLocked() {
        long now = System.currentTimeMillis();
        long cur = asLong(mem.get(K_REV), 0L);
        long rev = now > cur ? now : cur + 1L;
        mem.put(K_REV, encodeLong(rev));
        return rev;
    }

    /**
     * 微信 prefs 里的镜像键名（混淆：ap_ + 包名与后缀的 hash，混在微信自己的键堆里）。
     *
     * v1.7.24：改成由 {@link #hostPrefsKey()} 现算，并在 {@link Veil#hiddenKeys()} 里登记 ——
     * 微信自己枚举 SharedPreferences 时，这个键名会从结果里被摘掉（见 Veil 的键过滤）。
     */
    private static String hostPrefsKey() {
        return Veil.cfgPrefKey(MODULE_PKG);
    }

    /**
     * 哪些键允许写进宿主兜底镜像（v1.7.27）。
     *
     * 内部键一律不落宿主：`_r`（版本号）、`ax2_*`（按微信版本存的学习缓存，值里是类名集合）、
     * `ui_*`（面板折叠状态）、诊断类键。只留用户真正改过的功能键 ——
     * 兜底镜像本来只为"通道不通时别回默认"，不需要也不该带内部信息。
     */
    private static boolean hostMirrorKey(String key) {
        if (key == null || key.isEmpty()) return false;
        if (K_REV.equals(key)) return false;
        if (key.startsWith("ax2_")) return false;
        if (key.startsWith("ui_")) return false;
        if (key.startsWith("diag")) return false;
        if (key.startsWith("_")) return false;
        return true;
    }

    /**
     * 微信侧：从自己的 prefs 里把镜像读回来（模块镜像读不到时的最后一道）。
     *
     * v1.7.24：拆成「读成一张表」，启动时先跟模块镜像比版本号再决定用哪份。
     */
    /**
     * 配置通道最近是否真的通过（10 分钟内收到过模块推来的全量）。
     *
     * 用途：决定"要不要在微信自己的 prefs 里留一份兜底镜像"。
     * 通道正常 ⇒ 模块侧 .cfg 才是权威，微信 prefs 里一个多余键都不写；
     * 通道被系统拦掉（真机：MIUI Greezer 把 x.q/x.p 判成 need cached broadcast）⇒ 才落兜底。
     */
    static boolean channelHealthy() {
        long last = lastFullAt;
        return last > 0L && System.currentTimeMillis() - last < 10L * 60L * 1000L;
    }

    /** 通道恢复后把兜底键删掉（自清洁：痕迹不该留到不需要它的时候）。 */
    private static void purgeHostPrefs() {
        try {
            Context c = appCtx;
            if (c == null) return;
            Veil.enter();
            try {
                android.content.SharedPreferences sp = hostPrefs(c);
                if (sp.contains(hostPrefsKey())) sp.edit().remove(hostPrefsKey()).apply();
            } finally {
                Veil.exit();
            }
        } catch (Throwable ignored) {
            // 删不掉不影响功能
        }
    }

    private static Map<String, String> readHostPrefsMap() {
        Map<String, String> out = new HashMap<>();
        try {
            Context c = appCtx;
            if (c == null) return out;
            String b64;
            Veil.enter();           // 这里是模块自己的读取：放行（否则会被自己的键过滤挡掉）
            try {
                b64 = hostPrefs(c).getString(hostPrefsKey(), null);
            } finally {
                Veil.exit();
            }
            if (b64 == null || b64.isEmpty()) return out;
            byte[] enc = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP);
            String text = new String(xor(enc, enc.length), "UTF-8");
            for (String line : text.split("\n")) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq);
                if (!K_REV.equals(k) && !hostMirrorKey(k)) continue;   // 内部缓存/诊断键不搬回，但版本号要读回
                out.put(k, line.substring(eq + 1));
            }
            if (!out.isEmpty()) log("host prefs loaded " + out.size());
        } catch (Throwable t) {
            // 读不到就当没有：调用方用默认值
        }
        return out;
    }

    private static android.content.SharedPreferences hostPrefs(Context c) {
        return c.getSharedPreferences(Veil.hostPrefsFile(MODULE_PKG), Context.MODE_PRIVATE);
    }

    /** 宿主侧通道不可用时的兜底镜像：单一混淆键，Veil 会在微信枚举 prefs 时隐藏它。 */
    private static void writeHostPrefs() {
        Context c = appCtx;
        if (c == null || !hostSide) return;
        try {
            String text;
            synchronized (Storage.class) {
                StringBuilder sb = new StringBuilder(mem.size() * 24 + 32);
                if (mem.containsKey(K_REV)) {
                    sb.append(K_REV).append('=').append(mem.get(K_REV)).append('\n');
                }
                for (Map.Entry<String, String> e : mem.entrySet()) {
                    if (K_REV.equals(e.getKey())) continue;
                    if (!hostMirrorKey(e.getKey())) continue;
                    sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
                }
                text = sb.toString();
            }
            if (text.isEmpty()) return;
            byte[] raw = text.getBytes("UTF-8");
            byte[] enc = xor(raw, raw.length);
            String b64 = android.util.Base64.encodeToString(enc, android.util.Base64.NO_WRAP);
            Veil.enter();
            try {
                hostPrefs(c).edit().putString(hostPrefsKey(), b64).commit();
            } finally {
                Veil.exit();
            }
        } catch (Throwable ignored) {
            // 写不进也不影响本次进程内生效
        }
    }

    /**
     * 启动时：宿主镜像 vs 模块镜像，按 {@link #K_REV} 取新的那份（调用方持有 init 的锁）。
     *
     * 三种情况：
     *   · 模块侧没有版本号（老版本写的 / 免 root 没模块进程）→ 宿主赢
     *   · 宿主更新 → 宿主赢，并把整份回推给模块（PUT 曾经丢过）
     *   · 模块更新 → 模块赢，顺手把宿主镜像对齐（下次启动不会回退）
     */
    private static void convergeHost(Context ctx) {
        Map<String, String> hostMap = readHostPrefsMap();
        boolean hostWon = false;
        if (!hostMap.isEmpty()) {
            long hostRev = asLong(hostMap.get(K_REV), 0L);
            long modRev;
            synchronized (Storage.class) {
                modRev = asLong(mem.get(K_REV), 0L);
            }
            if (modRev == 0L || hostRev > modRev) {
                hostWon = true;
                synchronized (Storage.class) {
                    // v1.7.25：**合并**而不是整份替换（只是用户配置键，内部缓存不碰）。
                    for (Map.Entry<String, String> e : hostMap.entrySet()) {
                        mem.put(e.getKey(), e.getValue());
                    }
                    CfgMerge.applyPending(mem, pendingVal, pendingTs,
                            System.currentTimeMillis(), PENDING_TTL);
                    confident = true;
                }
                pushAllRemote();
                log("host mirror merged " + hostRev + " > " + modRev);
            }
        }
        // v1.7.32：宿主镜像更新时必须保留，直到模块真正确认；
        // 只有模块镜像可读/Provider 成功且宿主没有更新时才清理。
        if (!hostWon && (prefsPull > 0 || provOk.get() > 0)) purgeHostPrefs();
    }

    /** 宿主侧：把整份镜像回推给模块（用一条批量 PUT，不发 N 条广播）。 */
    private static void pushAllRemote() {
        if (appCtx == null || !hostSide) return;
        try {
            Map<String, String> all = snapshot();
            Map<String, String> user = new HashMap<>();
            for (Map.Entry<String, String> e : all.entrySet()) {
                if (hostMirrorKey(e.getKey())) user.put(e.getKey(), e.getValue());
            }
            if (user.isEmpty()) return;
            if (providerPutAll(user)) return;
            CfgBus.pushAllRemote(appCtx, user);
        } catch (Throwable ignored) {
            // 推不动就靠宿主内存活着
        }
    }

    /** 发了一次「要全量」（{@link CfgBus#REQ}）。 */
    static void noteReq() {
        reqCount.incrementAndGet();
    }

    /** 面板「配置通道」点一下：立刻用当前最优通道（provider → 广播）重拉一次。 */
    static void retryNow() {
        if (hostSide && appCtx != null) tryPull(appCtx);
    }

    /** 收到了一次全量（{@link CfgBus#FULL}）。 */
    static void noteFull() {
        fullCount.incrementAndGet();
        lastFullAt = System.currentTimeMillis();
    }

    /**
     * 配置通道自述（面板/诊断用）。
     *
     * 真机现场（MIUI HyperOS + 微信 8.0.80）：`x.q`/`x.p`/`x.s` 这些"微信 → 模块"的广播
     * 会被 Greezer 以 "need cached broadcast" 拒掉 —— 表现就是**配置永远停在默认值**，
     * 而面板上什么都看不出来。这个字符串就是用来把"通道没通"变成可见状态的。
     */
    static String channelReport() {
        long last = lastFullAt;
        String ago = "从未";
        if (last > 0) {
            long s = Math.max(0, (System.currentTimeMillis() - last) / 1000L);
            ago = s < 60 ? (s + " 秒前") : (s / 60 + " 分钟前");
        }
        String pull = prefsPull > 0 ? "可读" : (prefsPull < 0 ? "读不到" : "未试");
        return (confident ? "已连上" : "未连上（按默认值运行）")
                + " · Provider " + provOk.get() + "/" + provAttempt.get()
                + " · 请求 " + reqCount.get() + " 次 · 全量 " + fullCount.get() + " 次"
                + " · 模块镜像 " + pull
                + " · 最近 " + ago + " · rev " + rev();
    }

    /**
     * 启动时的拉取重试（v1.7.25）。
     *
     * 单次 REQ 被系统丢掉太常见了（冻结/省电策略/广播缓存）。以前只在 init 里发一次，
     * 丢了就整场按默认值跑。现在按 3s / 15s / 60s / 180s 重试，拿到配置就停。
     * 只跑在宿主主进程，且只在"还没拿到配置"时。
     */
    static void retryPull() {
        if (!hostSide || appCtx == null) return;
        // 只在主进程重试：微信用一次冷启会拉起 6~8 个进程，每个都发 4 条广播就是 30 条，
        // 系统侧会当成异常唤醒（真机日志里已经能看到 wake path 拒绝）。
        try {
            if (!Features.mainProcess) return;
        } catch (Throwable ignored) {
            // 拿不到就不限制
        }
        final long[] delays = {3000L, 15000L, 60000L, 180000L};
        for (final long d : delays) {
            try {
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (confident) return;          // 已经拿到，不再打扰模块进程
                            tryPull(appCtx);
                        } catch (Throwable ignored) {
                            // 发不出去就等下一轮
                        }
                    }
                }, d);
            } catch (Throwable ignored) {
                // 排不上队就算了（不影响默认值运行）
            }
        }
    }

    /** 串行化落盘：provider/broadcast/UI 线程可能同时触发 flush。 */
    private static final Object FLUSH_LOCK = new Object();

    /** 模块侧：把内存镜像原子落盘（写 tmp → fsync → rename）。低频（只在用户改设置时发生）。 */
    private static void flush() {
        if (hostSide || appCtx == null) return;
        synchronized (FLUSH_LOCK) {
            File f = dataFile();
            if (f == null) return;
            for (int round = 0; round < 8; round++) {
                String text;
                long rev;
                synchronized (Storage.class) {
                    if (!dirty) return;
                    dirty = false;                 // 先认领这次落盘
                    rev = asLong(mem.get(K_REV), 0L);
                    StringBuilder sb = new StringBuilder(mem.size() * 24 + 32);
                    for (Map.Entry<String, String> e : mem.entrySet()) {
                        sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
                    }
                    text = sb.toString();
                }
                if (!writeConfig(f, text)) {
                    synchronized (Storage.class) {
                        if (asLong(mem.get(K_REV), 0L) == rev) dirty = true;
                    }
                    return;
                }
                boolean changed;
                synchronized (Storage.class) {
                    changed = asLong(mem.get(K_REV), 0L) != rev;
                    if (changed) dirty = true;     // 写盘期间又有新写入，继续下一轮
                }
                if (!changed) break;
            }
            publishForHost();
        }
    }

    /** 原子替换 .cfg：崩溃/断电不会留下半截文件。 */
    private static boolean writeConfig(File f, String text) {
        File tmp = new File(f.getParentFile(), DATA_FILE + ".tmp");
        FileOutputStream os = null;
        try {
            byte[] plain = text.getBytes("UTF-8");
            byte[] enc = xor(plain, plain.length);
            os = new FileOutputStream(tmp, false);
            os.write(enc);
            os.flush();
            try { os.getFD().sync(); } catch (Throwable ignored) { }
            os.close();
            os = null;
            if (tmp.renameTo(f)) return true;
            // 极少数文件系统不支持 rename 覆盖：退回直接写，至少保证可用
            if (f.exists() && !f.delete()) return false;
            return tmp.renameTo(f);
        } catch (Throwable t) {
            log("disk write: " + t.getClass().getSimpleName());
            return false;
        } finally {
            try { if (os != null) os.close(); } catch (Throwable ignored) { }
            try { if (tmp.exists() && !tmp.equals(f)) tmp.delete(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 模块侧：写一份「给宿主读」的镜像（模块私有目录，微信只读）。
     *
     * 为什么不直接让微信读 .cfg：.cfg 在模块进程私有目录，宿主进程没有权限。
     * 这份走框架的 prefs 通道，是唯一「不碰微信目录、又能跨进程读」的路径。
     */
    private static void publishForHost() {
        try {
            Context c = appCtx;
            if (c == null || hostSide) return;
            StringBuilder sb = new StringBuilder(mem.size() * 24 + 32);
            synchronized (Storage.class) {
                for (Map.Entry<String, String> e : mem.entrySet()) {
                    sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
                }
            }
            byte[] plain = sb.toString().getBytes("UTF-8");
            byte[] enc = xor(plain, plain.length);
            String b64 = android.util.Base64.encodeToString(enc, android.util.Base64.NO_WRAP);
            // LSPosed 的新 XSharedPreferences（API 93+）要求模块侧用 MODE_WORLD_READABLE 建文件，
            // 配合 manifest 的 xposedsharedprefs meta-data；targetSdk 35 上会抛 SecurityException，
            // 所以失败就退回私有模式（此时宿主读不到，靠广播）。
            android.content.SharedPreferences sp;
            try {
                sp = c.getSharedPreferences(XP.PREFS, 1);      // MODE_WORLD_READABLE
            } catch (Throwable t2) {
                sp = c.getSharedPreferences(XP.PREFS, Context.MODE_PRIVATE);
            }
            sp.edit().putString(XP.KEY, b64).commit();
            // 尽力放开读权限（SELinux 仍可能拦；拦了就走广播，功能不受影响）
            try {
                java.io.File dir = new java.io.File(c.getApplicationInfo().dataDir, "shared_prefs");
                java.io.File f = new java.io.File(dir, XP.PREFS + ".xml");
                dir.setExecutable(true, false);
                dir.setReadable(true, false);
                f.setReadable(true, false);
            } catch (Throwable ignored) {
                // 改不动权限不影响主流程
            }
        } catch (Throwable t) {
            log("publish: " + t.getClass().getSimpleName());
        }
    }

    /** 模块侧：把最新全量推给微信（改完设置立即生效的那条路）。 */
    private static void notifyHosts() {
        if (appCtx == null) return;
        CfgBus.pushAll(appCtx, snapshot());
    }

    private static File dataFile() {
        try {
            Context c = appCtx;
            if (c == null || hostSide) return null;
            return new File(c.getFilesDir(), DATA_FILE);
        } catch (Throwable t) {
            return null;
        }
    }

    // ── 编解码 ───────────────────────────────────────────────────────────────

    /** b:1 / i:123 / l:1763000000000 / s:文本（换行与反斜杠转义）。 */
    static String encodeBool(boolean v) { return v ? "b:1" : "b:0"; }
    static String encodeInt(int v) { return "i:" + v; }
    /** 64 位值（配置版本号）：int 装不下毫秒时间戳。 */
    static String encodeLong(long v) { return "l:" + v; }
    static String encodeStr(String v) { return "s:" + escape(v == null ? "" : v); }

    private static boolean asBool(String s, boolean def) {
        if (s == null || s.length() < 3 || s.charAt(0) != 'b') return def;
        return "b:1".equals(s);
    }

    private static int asInt(String s, int def) {
        if (s == null || s.length() < 3 || s.charAt(0) != 'i') return def;
        try { return Integer.parseInt(s.substring(2)); } catch (Throwable t) { return def; }
    }

    private static long asLong(String s, long def) {
        if (s == null || s.length() < 3) return def;
        char c = s.charAt(0);
        if (c != 'l' && c != 'i') return def;
        try { return Long.parseLong(s.substring(2)); } catch (Throwable t) { return def; }
    }

    private static String asStr(String s, String def) {
        if (s == null || s.length() < 3 || s.charAt(0) != 's') return def;
        return unescape(s.substring(2));
    }

    /**
     * 诊断导出用：整份配置，**解码成人话**（true / 200 / 文本）。
     *
     * 以前排查最费时间的不是复现，是「用户到底开了什么」——面板十几种开关 + 二十几个内部键，
     * 靠问用户点没点等于重新走一遍。这里一次性全给，敏感键由 {@code Diagnosis} 打码。
     */
    static Map<String, String> dumpDecoded() {
        Map<String, String> sorted = new java.util.TreeMap<>();
        try {
            ensureLoaded();
            synchronized (Storage.class) {
                for (Map.Entry<String, String> e : mem.entrySet()) {
                    String raw = e.getValue();
                    String v;
                    if (raw == null) v = "";
                    else if (raw.startsWith("b:")) v = asBool(raw, false) ? "true" : "false";
                    else if (raw.startsWith("i:")) v = String.valueOf(asInt(raw, 0));
                    else if (raw.startsWith("l:")) v = String.valueOf(asLong(raw, 0L));
                    else if (raw.startsWith("s:")) v = asStr(raw, "");
                    else v = raw;
                    sorted.put(e.getKey(), v);
                }
            }
        } catch (Throwable ignored) {
            // 读不到就交空表，导出别因为这一项失败
        }
        return sorted;
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 'n') sb.append('\n');
                else if (n == 'r') sb.append('\r');
                else sb.append(n);
            } else sb.append(c);
        }
        return sb.toString();
    }

    /**
     * 字节混淆：固定派生密钥的 XOR。
     * 这不是加密（挡不住逆向），目的是让"提出来一个文件就能读出功能开关"这件事不成立。
     */
    private static byte[] xor(byte[] data, int len) {
        byte[] out = new byte[len];
        int k = keySeed();
        for (int i = 0; i < len; i++) {
            out[i] = (byte) (data[i] ^ (byte) ((k >>> ((i & 3) * 8)) & 0xFF));
        }
        return out;
    }

    private static int keySeed() {
        // 由包名与类名派生：改包名不会崩，只是读不出旧文件（此时回落到默认值，安全）
        int h = 0x5f3759df;
        String s = MODULE_PKG + "#" + DATA_FILE;
        for (int i = 0; i < s.length(); i++) h = h * 131 + s.charAt(i);
        return h;
    }

    // ── 对外 API（与原实现逐字节兼容） ───────────────────────────────────────

    static boolean on(String key, boolean def) {
        try {
            ensureLoaded();
            return asBool(mem.get(key), def);
        } catch (Throwable ignored) {
            return def;
        }
    }

    static void setOn(String key, boolean value) {
        try { put(key, encodeBool(value)); } catch (Throwable ignored) { }
    }

    static String str(String key, String def) {
        try {
            ensureLoaded();
            return asStr(mem.get(key), def);
        } catch (Throwable ignored) {
            return def;
        }
    }

    static void setStr(String key, String value) {
        try { put(key, encodeStr(value)); } catch (Throwable ignored) { }
    }

    static int num(String key, int def) {
        try {
            ensureLoaded();
            return asInt(mem.get(key), def);
        } catch (Throwable ignored) {
            return def;
        }
    }

    static void setNum(String key, int value) {
        try { put(key, encodeInt(value)); } catch (Throwable ignored) { }
    }

    /** 诊断是否开启（持久化在模块侧，微信进程只读）。 */
    static boolean diag() {
        return on(K_DIAG, false);
    }

    /**
     * 写后回读（v1.7.24）：面板点完开关立刻验一次，把"到底生效没有"变成可观测的。
     *
     * 以前面板只调 {@code Prefs.setOn()} 就结束，广播丢了 / 被拦了也看不出来，
     * 用户只能靠"用一会儿发现没效果"来怀疑 —— 这就是「开关无效」最常见的一种。
     */
    static boolean verify(String key, boolean want) {
        return on(key, !want) == want;
    }

    /** 当前配置版本号（诊断/面板显示用）。 */
    static long rev() {
        ensureLoaded();
        synchronized (Storage.class) {
            return asLong(mem.get(K_REV), 0L);
        }
    }

    /** 这个键是不是还没被模块侧确认（面板可据此提示"等模块确认"）。 */
    static boolean pending(String key) {
        Long ts = pendingTs.get(key);
        return ts != null && System.currentTimeMillis() - ts <= PENDING_TTL;
    }

    /**
     * 诊断消息：**只进内存**，绝不落盘、绝不进 logcat 之外的任何地方。
     * v1.4 之前这里会往微信 prefs 写明文（实测值 "trigger: panel shown"），已改掉。
     */
    static void diag(String msg) {
        lastDiag = msg == null ? "" : msg;
    }

    static String lastDiag() {
        return lastDiag;
    }

    /** 诊断：当前在哪一侧（不含路径，避免把目录名写进任何地方）。 */
    static String side() {
        return "host=" + hostSide + " loaded=" + loaded + " n=" + mem.size();
    }

    static boolean isHostSide() {
        return hostSide;
    }

    /** 配置是否已确认拿到（懒挂载的闸门）。 */
    static boolean confident() {
        return confident;
    }

    private static void log(String s) {
        try {
            Log.d(T + s);
        } catch (Throwable ignored) {
            // 忽略
        }
    }

    private Storage() {}
}
