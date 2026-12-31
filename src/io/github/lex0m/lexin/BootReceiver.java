package io.github.lex0m.lexin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** target 35 的 dataSync 服务不能从开机广播启动；等待用户打开模块。 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            String a = intent == null ? null : intent.getAction();
            boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(a);
            boolean quick = "android.intent.action.QUICKBOOT_POWERON".equals(a);
            boolean upgraded = "android.intent.action.MY_PACKAGE_REPLACED".equals(a);
            if (boot || quick || upgraded) {
                // v1.7.31：Android 15+ 不能从开机广播拉 dataSync 前台服务，
                // 但 JobScheduler 不受这个限制 —— 开机先把信箱兜底任务排上，
                // 老系统仍照旧拉起常驻监听。
                WorkDirWatcher.schedule(context);
                // 升级覆盖安装会清掉 JobScheduler 任务（setPersisted 只跨重启）；
                // 重排后不需要也不该在后台拉前台服务。
                if (upgraded) return;
                if (android.os.Build.VERSION.SDK_INT >= 35
                        && context.getApplicationInfo().targetSdkVersion >= 35) {
                    return;
                }
                WorkService.kick(context);
            }
        } catch (Throwable ignored) {
            // 接收器里绝不抛
        }
    }
}
