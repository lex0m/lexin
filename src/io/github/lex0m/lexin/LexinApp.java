package io.github.lex0m.lexin;

import android.app.Application;

/**
 * 模块 App 的 Application（v1.7.2）。
 *
 * 只做一件事：把「工作目录监听」立起来 —— 微信把待转换的语音写进
 * Download/乐信/待转换/ 之后，由这里接管转码（跨进程通道在这台设备上全断，
 * MediaStore 是唯一还通的一条，见 WorkDirWatcher 的注释）。
 */
public class LexinApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        // v1.7.32：每一步独立兜底。以前整段一个 try，前面一步抛异常会让后面的
        // WxVersion/Env/工作目录监听全部被跳过，且下次进程启动前没有补救机会。
        try { Storage.init(this); } catch (Throwable ignored) { }
        try { Log.setRuntime(Storage.diag()); } catch (Throwable ignored) { }
        try { WxVersion.init(this); } catch (Throwable ignored) { }
        try { Env.init(this); } catch (Throwable ignored) { }
        try { Anchors.init(); } catch (Throwable ignored) { }
        try { WorkDirWatcher.install(this); } catch (Throwable ignored) { }
        // v1.7.27：即使监听随后被系统回收/空闲自停，JobScheduler 也会每 15 分钟看一眼信箱
        try { WorkDirWatcher.schedule(this); } catch (Throwable ignored) { }
        // Application 也会由开机广播、后台组件创建；不能从这里无条件启动 dataSync FGS。
    }
}
