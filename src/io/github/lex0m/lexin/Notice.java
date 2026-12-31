package io.github.lex0m.lexin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;

/**
 * 完成后给一条系统通知（v1.7.2）。
 *
 * 为什么用通知而不是 Toast：转码是**异步**发生的（微信把请求写进工作目录后，
 * 由 {@link WorkDirWatcher} 在乐信 App 侧接手），那时用户可能已经切到别的应用了。
 * Android 12+ 对后台 Toast 有严格限制（经常直接被丢），只有通知栏稳。
 */
final class Notice {

    private static final String CH = "lexin_work";
    private static final int ID = 0x4C45;

    static void done(Context ctx, String path, long size) {
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CH, "乐信导出",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("语音转换完成提醒");
                nm.createNotificationChannel(ch);
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, CH)
                    : new Notification.Builder(ctx);
            b.setContentTitle("语音已导出 MP3")
                    .setContentText((path == null ? "" : path)
                            + (size > 0 ? "（" + Math.max(1, size / 1024) + "KB）" : ""))
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setAutoCancel(true);
            nm.notify(ID, b.build());
        } catch (Throwable ignored) {
            // 通知发不出去不影响文件已经落盘
        }
    }

    private static volatile boolean askedAllFiles = false;

    /**
     * 「所有文件访问」没授权时提示一次（v1.7.27）。
     *
     * 为什么用通知而不是 Toast：这一步发生在后台（微信写完信箱、模块被 ContentObserver 唤起），
     * Android 12+ 的后台 Toast 基本都会被丢掉；通知栏是唯一用户真能看到的。
     */
    static synchronized void askAllFiles(Context ctx) {
        if (askedAllFiles || ctx == null) return;
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CH, "乐信导出",
                        NotificationManager.IMPORTANCE_DEFAULT);
                nm.createNotificationChannel(ch);
            }
            android.content.Intent i = new android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    android.net.Uri.parse("package:" + ctx.getPackageName()));
            if (i.resolveActivity(ctx.getPackageManager()) == null) {
                // 个别 ROM 没有按包授权页：退回总开关页
                i = new android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
            }
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(
                    ctx, 0x4C49, i, android.app.PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, CH)
                    : new Notification.Builder(ctx);
            b.setContentTitle("语音导出需要「所有文件访问」")
                    .setContentText("微信写进来的待转换文件读不到，点这里去授权")
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            nm.notify(0x4C49, b.build());
            askedAllFiles = true;
        } catch (Throwable ignored) {
            // 提示发不出去不影响任何功能
        }
    }

    private Notice() {}
}
