package io.github.lex0m.lexin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/** 用户打开模块界面时启动的工作目录监听；遵守系统前台服务配额，不用闹钟重启绕过限制。 */
public class WorkService extends Service {
    private static final String CH = "lexin_watch";
    private static final int ID = 0x4C46;
    /** 空闲多久自停：没有新待转换文件就撤掉常驻通知（v1.7.27）。 */
    private static final long IDLE_MS = 30L * 60_000L;
    /** 完全没权限/目录不存在时，最多留 5 分钟（等用户去授权回来）。 */
    private static final long USELESS_MS = 5L * 60_000L;
    private boolean foregroundReady;
    private final android.os.Handler idle = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable idleCheck = new Runnable() {
        @Override
        public void run() {
            try {
                long now = System.currentTimeMillis();
                long since = now - WorkDirWatcher.lastAt();
                if (!WorkDirWatcher.canWork(WorkService.this)) {
                    if (since >= USELESS_MS) {
                        Log.a("svc-work: no permission / no dir, stop after "
                                + (since / 1000L) + "s");
                        stopSelf();
                        return;
                    }
                    idle.postDelayed(this, 60_000L);
                    return;
                }
                if (since >= IDLE_MS) {
                    Log.a("svc-work: idle " + (since / 1000L) + "s, stop");
                    stopSelf();
                    return;
                }
                idle.postDelayed(this, 5L * 60_000L);
            } catch (Throwable t) {
                // 自检失败就当正常，下个周期再看
                idle.postDelayed(this, 5L * 60_000L);
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        try {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel channel = new NotificationChannel(CH, "乐信后台", NotificationManager.IMPORTANCE_MIN);
            channel.setDescription("保持语音导出通道可用");
            manager.createNotificationChannel(channel);
            Notification notification = new Notification.Builder(this, CH)
                    .setContentTitle("乐信正在监听工作目录")
                    .setContentText("语音导出后会自动转成 MP3")
                    .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(ID, notification);
            }
            foregroundReady = true;
        } catch (Throwable failure) {
            Log.a("svc-work: foreground rejected: " + failure.getClass().getSimpleName());
            stopSelf();
            return;
        }
        WorkDirWatcher.install(this);
        idle.removeCallbacks(idleCheck);
        idle.postDelayed(idleCheck, 60_000L);
    }
    @Override public void onDestroy() {
        idle.removeCallbacks(idleCheck);
        super.onDestroy();
    }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!foregroundReady) { stopSelf(startId); return START_NOT_STICKY; }
        WorkDirWatcher.install(this);
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent intent) { return null; }

    /** API 35 dataSync 配额耗尽后必须停止服务；摘通知并不能满足系统要求。 */
    @Override public void onTimeout(int startId, int fgsType) {
        foregroundReady = false;
        try { stopForeground(STOP_FOREGROUND_REMOVE); }
        catch (Throwable failure) { Log.a("svc-work: notification cleanup: " + failure.getClass().getSimpleName()); }
        finally { stopSelf(); }
    }
    /** API 34 shortService 超时回调；不调用旧系统不存在的 super 方法。 */
    @Override public void onTimeout(int startId) {
        onTimeout(startId, 0);
    }
    /** 仅供前台 Activity 调用。系统拒绝时明确记录，不启动自动复活循环。 */
    static void kick(Context context) {
        if (context == null) return;
        try { context.startForegroundService(new Intent(context, WorkService.class)); }
        catch (Throwable failure) {
            Log.a("svc-work: start rejected: " + failure.getClass().getSimpleName());
        }
    }
}
