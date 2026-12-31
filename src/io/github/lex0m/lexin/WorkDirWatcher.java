package io.github.lex0m.lexin;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

/**
 * 工作目录监听（v1.7.2）。
 *
 * 背景：微信进程和乐信 App 之间的所有跨进程方式在这台设备上都不通
 * （广播被 ColorOS 的 Greezer 丢弃、provider/bind/Activity 被包可见性挡死）。
 * 唯一不受影响的是 **MediaStore**：微信 targetSdk 34，往 Downloads 写文件不需要任何权限，
 * 而且全程在它自己进程里完成。
 *
 * 所以链路改成「信箱模式」：
 *   微信：点导出 → 把 SILK 写进 Download/乐信/待转换/req_*.silk（MediaStore，零权限）
 *   乐信：本类监听 Downloads 集合 → 发现待转换文件 → 转 MP3 → 落 Download/乐信/语音/ → 删原件
 *
 * 监听用 ContentObserver 而不是轮询：系统会在 Downloads 变化时回调，几乎零开销。
 */
final class WorkDirWatcher {

    private static final String T = "svc-work: ";
    static final String PENDING_DIR = "Download/乐信/待转换";
    private static volatile boolean armed = false;
    /**
     * 防重入（v1.7.5）。
     *
     * 真机第一次跑就抓到了：同一个待转换文件被处理了三遍，产出 3 个同名 mp3。
     * 原因是 drain 有两个触发源（Application.onCreate 和 Service.onCreate 各扫一次，
     * 加上 ContentObserver 回调），它们并发跑，各自 listFiles 都看到同一个文件。
     */
    private static final java.util.concurrent.atomic.AtomicBoolean draining =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 等待当前这一轮扫描结束的回调（JobService 收尾用）：并发 drain 不能提前回调。 */
    private static final java.util.ArrayList<Runnable> DRAIN_WAITERS = new java.util.ArrayList<>();
    private static ContentObserver observer;
    /**
     * 最近一次有意义的动作（v1.7.27）：装监听、收到变更、真的转了一个文件都算。
     * 常驻前台服务靠它判断"还有没有活要干"——MIUI/MilletPolicy 每 5 秒轮询一次常驻服务，
     * 没活还挂着就是纯耗电（用户反馈过的"待机掉电"）。
     */
    private static volatile long lastAt = System.currentTimeMillis();
    /** 无「所有文件访问」时避免每次 MediaStore 变化都起线程/刷日志。 */
    private static volatile long lastNoPermAt = 0L;

    /** App 启动时调一次；重复调用无副作用。 */
    static synchronized void install(Context ctx) {
        if (ctx == null) return;
        installObserverLocked(ctx);
        drain(ctx);
    }

    /** 只装 ContentObserver，不立即扫描（JobService 用：先装观察者，再由自己掌握 drain 完成时机）。 */
    static synchronized void installObserver(Context ctx) {
        if (ctx == null) return;
        installObserverLocked(ctx);
    }

    private static void installObserverLocked(Context ctx) {
        if (armed) return;
        final Context app = ctx.getApplicationContext() == null ? ctx : ctx.getApplicationContext();
        try {
            observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override
                public void onChange(boolean selfChange, Uri uri) {
                    super.onChange(selfChange, uri);
                    // 任何变化都扫一遍待转换目录（数量少，代价可忽略）
                    drain(app);
                }
            };
            Uri collection = android.os.Build.VERSION.SDK_INT >= 29
                    ? Api29.downloads() : MediaStore.Files.getContentUri("external");
            app.getContentResolver().registerContentObserver(collection, true, observer);
            armed = true; // 只有注册真正成功才封口；权限/系统初始化失败后仍能重试。
            lastAt = System.currentTimeMillis();
            Log.a(T + "observer armed");
        } catch (Throwable t) {
            observer = null;
            armed = false;
            Log.a(T + "observer failed: " + t.getClass().getSimpleName());
        }
    }

    /** 单独隔离 API 29 类型引用，Android 9 走 Files 集合。 */
    private static final class Api29 {
        static Uri downloads() { return MediaStore.Downloads.EXTERNAL_CONTENT_URI; }
    }

    /**
     * 把待转换目录里的文件全部处理掉。
     *
     * ★ 为什么用**文件系统扫描**而不是 ContentResolver 查询（真机踩出来的）：
     *   待转换的文件是**微信**插进 MediaStore 的，Android 11+ 的 scoped storage 规定
     *   应用用 ContentResolver 只能看到**自己创建的**文件 ⇒ 乐信查出来是空集，
     *   文件就在那儿却永远不处理（真机实测：req_1794...silk 躺了半小时没人管）。
     *   拿到「所有文件访问」权限后直接读目录才是对的。
     */
    static void drain(final Context ctx) {
        drain(ctx, null);
    }

    /**
     * v1.7.32：带完成回调的 drain。JobService 必须等这一轮真正结束再 jobFinished，
     * 否则系统可以立刻回收进程，后台线程的转码就断在半路。
     */
    static void drain(final Context ctx, final Runnable done) {
        if (ctx == null) { if (done != null) done.run(); return; }
        lastAt = System.currentTimeMillis();
        // v1.7.33：没权限时在调用线程直接返回。诊断日志里一次启动出现 7 次
        // 「no storage permission, skip drain」，每次都是一条新线程；ColorOS 后台受限时
        // 这种无意义唤醒只会添乱。
        if (!hasAllFiles(ctx)) {
            long now = System.currentTimeMillis();
            if (now - lastNoPermAt > 5000L) {
                lastNoPermAt = now;
                Log.a(T + "no storage permission, skip drain");
                if (android.os.Build.VERSION.SDK_INT >= 30) Notice.askAllFiles(ctx);
            }
            if (done != null) done.run();
            return;
        }
        if (!draining.compareAndSet(false, true)) {
            if (done != null) {
                boolean runNow;
                synchronized (DRAIN_WAITERS) {
                    runNow = !draining.get();
                    if (!runNow) DRAIN_WAITERS.add(done);
                }
                if (runNow) done.run();
            }
            return;
        }
        try {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        java.io.File dir = pendingDir();
                        if (dir == null || !dir.isDirectory()) return;
                        java.io.File[] files = dir.listFiles();
                        if (files == null) return;
                        int doneCount = 0;
                        for (java.io.File f : files) {
                            if (doneCount >= 5) break;                 // 一轮最多 5 条
                            if (f == null || !f.isFile()) continue;
                            String name = f.getName();
                            if (!name.endsWith(".silk")) continue;
                            long size = f.length();
                            if (size <= 0 || size > VoiceExport.MAX_INPUT) continue;
                            if (handleFile(ctx, f, name)) doneCount++;
                        }
                        if (doneCount > 0) {
                            lastAt = System.currentTimeMillis();
                            Log.a(T + "converted " + doneCount);
                        }
                    } catch (Throwable t) {
                        Log.a(T + "drain failed: " + t.getClass().getSimpleName());
                    } finally {
                        finishDrain(done);
                    }
                }
            }, "workdir").start();
        } catch (Throwable t) {
            Log.a(T + "drain start failed: " + t.getClass().getSimpleName());
            finishDrain(done);
        }
    }

    private static void finishDrain(Runnable extra) {
        java.util.ArrayList<Runnable> waiters;
        synchronized (DRAIN_WAITERS) {
            draining.set(false);
            waiters = new java.util.ArrayList<>(DRAIN_WAITERS);
            DRAIN_WAITERS.clear();
        }
        if (extra != null) waiters.add(extra);
        for (Runnable r : waiters) {
            try { r.run(); } catch (Throwable ignored) { }
        }
    }

    /** 待转换目录（公共 Downloads 下）。 */
    static java.io.File pendingDir() {
        try {
            java.io.File dl = android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS);
            return new java.io.File(dl, "乐信/待转换");
        } catch (Throwable t) {
            return null;
        }
    }

    /** 是否已拿到「所有文件访问」权限（Android 11+ 才有这个概念）。 */
    /** JobScheduler 任务 id（信箱兜底扫描）。 */
    private static final int JOB = 0x4C4A;

    /**
     * 周期兜底扫描（v1.7.27）。
     *
     * 为什么需要：常驻前台服务现在会空闲自停（省电），Android 15 起开机也不再拉 dataSync 服务，
     * 而微信往信箱写文件是 MediaStore 插入 —— **不会拉起模块进程**。
     * 于是"自停之后 / 开机之后"没人看目录，文件能躺半小时。
     * JobScheduler 不属于前台服务，不受 6 小时配额与 35+ 开机限制，周期最短 15 分钟，
     * 用它做"最后一道有人看一眼"的保底，比常驻通知省电得多。
     */
    static void schedule(Context ctx) {
        try {
            android.app.job.JobScheduler js = (android.app.job.JobScheduler)
                    ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            // v1.7.32：已有同 id 任务时不要 cancel 重排。每次进程启动/设置页 onResume
            // 都 cancel+schedule 会把 15 分钟周期不断归零，兜底扫描可能长期不触发。
            try {
                for (android.app.job.JobInfo ji : js.getAllPendingJobs()) {
                    if (ji != null && ji.getId() == JOB) return;
                }
            } catch (Throwable ignored) {
                // 个别 ROM 不支持枚举：退回 cancel+schedule
                js.cancel(JOB);
            }
            js.schedule(new android.app.job.JobInfo.Builder(JOB,
                    new android.content.ComponentName(ctx, WatchJob.class))
                    .setPeriodic(15L * 60_000L)
                    .setPersisted(true)       // v1.7.31：重启后系统自动重排（BootReceiver 仍会补一次）
                    .setRequiredNetworkType(android.app.job.JobInfo.NETWORK_TYPE_NONE)
                    .build());
        } catch (Throwable t) {
            Log.a(T + "job schedule failed: " + t.getClass().getSimpleName());
        }
    }

    /** 最近一次有活的时刻（常驻服务空闲自停用）。 */
    static long lastAt() {
        return lastAt;
    }

    /**
     * 这台机器上监听能不能真的工作：没「所有文件访问」权限时，待转换目录读不到，
     * 常驻服务挂再久也没用 —— 这种情况应当尽快自停，而不是一直占着前台通知。
     */
    static boolean canWork(Context ctx) {
        try {
            if (!hasAllFiles(ctx)) return false;
            java.io.File dir = pendingDir();
            return dir != null && dir.isDirectory();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 能不能直接读公共 Download（v1.7.27 修正）。
     *
     * 以前写的是 `SDK < 30 → true`：Android 9/10 上直接返回"有权限"，
     * 结果是 drain 一路走下去、listFiles 拿到 null、静默结束 —— 用户看到的是"什么都没发生"。
     * 三档分开：≤28 看 WRITE_EXTERNAL_STORAGE（本项目以前从未运行时申请），
     * 29 分区存储强制生效、没有 all-files 开关，30+ 看 isExternalStorageManager。
     */
    static boolean hasAllFiles(Context ctx) {
        try {
            int sdk = android.os.Build.VERSION.SDK_INT;
            if (sdk >= 30) return android.os.Environment.isExternalStorageManager();
            if (sdk == 29) return false;
            return ctx != null && ctx.checkSelfPermission(
                    "android.permission.WRITE_EXTERNAL_STORAGE")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 申请「所有文件访问」：跳到系统的授权页。 */
    static void requestAllFiles(Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            i.setData(Uri.parse("package:" + ctx.getPackageName()));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable t) {
            try {
                ctx.startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Throwable ignored) {
            }
        }
    }

    /** 处理一个文件（文件系统路径版）。 */
    private static boolean handleFile(Context ctx, java.io.File f, String name) {
        java.io.InputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(64 * 1024);
            byte[] buf = new byte[16384];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > VoiceExport.MAX_INPUT) return false;
                bos.write(buf, 0, n);
            }
            byte[] silk = bos.toByteArray();
            if (silk.length < 8) return false;
            VoiceExport.R r = VoiceExport.convert(ctx, silk, name, 0);
            if (!r.ok()) {
                Log.a(T + "convert failed: " + r.err + " name=" + name);
                return false;
            }
            Log.a(T + "converted " + name + " -> " + r.shown);
            try {
                f.delete();
            } catch (Throwable ignored) {
            }
            try {
                Notice.done(ctx, r.shown, r.size);
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable t) {
            Log.a(T + "handleFile failed: " + t.getClass().getSimpleName());
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean handle(Context ctx, ContentResolver cr, Uri file, String name) {
        java.io.InputStream in = null;
        try {
            in = cr.openInputStream(file);
            if (in == null) return false;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(64 * 1024);
            byte[] buf = new byte[16384];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > VoiceExport.MAX_INPUT) return false;
                bos.write(buf, 0, n);
            }
            byte[] silk = bos.toByteArray();
            if (silk.length < 8) return false;

            VoiceExport.R r = VoiceExport.convert(ctx, silk, name, 0);
            if (!r.ok()) {
                Log.a(T + "convert failed: " + r.err + " name=" + name);
                return false;      // 保留原件，方便下次重试
            }
            Log.a(T + "converted " + name + " -> " + r.shown);
            try {
                cr.delete(file, null, null);          // 成功才删请求文件
            } catch (Throwable ignored) {
            }
            // 转好了给个系统通知（App 可能在后台）
            try {
                Notice.done(ctx, r.shown, r.size);
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable t) {
            Log.a(T + "handle failed: " + t.getClass().getSimpleName());
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private WorkDirWatcher() {}
}
