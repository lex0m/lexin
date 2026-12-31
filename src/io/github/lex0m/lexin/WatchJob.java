package io.github.lex0m.lexin;

import android.app.job.JobParameters;
import android.app.job.JobService;

/**
 * 信箱兜底扫描任务（v1.7.27）。
 *
 * <p>为什么需要它：微信往 {@code Download/乐信/待转换} 写语音是 MediaStore 插入，
 * **不会拉起模块进程**；而模块侧的常驻前台服务现在会空闲自停（省电），
 * Android 15 起开机也不再自动拉 dataSync 服务。于是"自停之后 / 开机之后"没人看目录，
 * 文件能躺半小时（真机出现过 {@code req_1794…silk} 躺半小时的真实案例）。
 *
 * <p>JobScheduler 不属于前台服务：不受 Android 15 的 6 小时 dataSync 配额、
 * 也不受 35+ 的开机广播限制，周期最短 15 分钟，正好当"最后一道有人看一眼"的保底。
 * 任务本身只做两件事：装监听、扫一遍目录，耗时可控，且随时可以被系统停掉。
 */
public class WatchJob extends JobService {

    @Override
    public boolean onStartJob(final JobParameters params) {
        try {
            WorkDirWatcher.installObserver(this);
        } catch (Throwable ignored) {
            // 观察者装不上也可以继续做这一轮目录扫描
        }
        // v1.7.32：等这一轮 drain 真正结束再收尾（原先立刻 jobFinished，系统可回收进程，
        // 后台线程的转码会断在半路）。drain 启动失败或已有扫描在跑时也会回调。
        WorkDirWatcher.drain(this, new Runnable() {
            @Override public void run() {
                try { jobFinished(params, false); } catch (Throwable ignored) { }
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
