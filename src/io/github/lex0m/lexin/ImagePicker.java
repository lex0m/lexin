package io.github.lex0m.lexin;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** 帮用户选图并存到 hook 侧能读的位置（面板跑在宿主进程里，存图位置要两边都可达）。 */
final class ImagePicker {

    private static final String T = "svc-ui: ";
    static final int REQ = 0x5C01;      // our request code

    /** Where picked images live. */
    static final String DIR = S.WX_P16;
    private static final String CHAT_NAME = "user_chat_bg.img";
    private static final String HOME_NAME = "user_home_bg.img";

    private static volatile boolean hooked = false;
    private static volatile String pendingTarget = null;

    /** Copies into the shared dir; returns the absolute path or null. */
    static String pathFor(String which) {
        return DIR + "/" + CHAT_NAME;
    }

    static void pick(final Activity host, final String which) {
        if (host == null) return;
        try {
            // 面板/设置页跑在微信进程（宿主侧）时，结果回到微信的 Activity，
            // 只能靠 hook Activity.onActivityResult 接住；ThemeActivity 跑在模块自己的
            // 进程（没有 Xposed API），由 Activity 自己覆写 onActivityResult 转发进来。
            if (Storage.isHostSide()) ensureHook();
            pendingTarget = which;
            // 用 ACTION_GET_CONTENT（与 Wex 一致）：ACTION_OPEN_DOCUMENT 需要文档 Provider 响应，实测取不到图
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("image/*");
            host.startActivityForResult(i, REQ);
        } catch (Throwable t) {
            pendingTarget = null;
            toast(host, "无法打开选择器：" + t.getClass().getSimpleName());
        }
    }

    /** 宿主进程（微信）里接 Activity.onActivityResult；模块进程由调用方 Activity 直接转发。 */
    static void handleResult(final Activity host, int requestCode, int resultCode, Intent data) {
        try {
            if (requestCode != REQ || host == null) return;
            onResult(host, resultCode, data);
        } catch (Throwable ignored) {
            pendingTarget = null;
        }
    }

    /** Global hook: the result comes back to the HOST activity, not to us. */
    private static void ensureHook() {
        if (hooked) return;
        synchronized (ImagePicker.class) {
            if (hooked) return;
            try {
                HostHook.install();
                hooked = true;
            } catch (Throwable ignored) {
                // 选择器不可用
            }
        }
    }

    /**
     * 单独隔开 Xposed API 引用：模块自己的进程里没有这些类，
     * 不把引用留在 ImagePicker 外层类的方法体里，避免类验证阶段解析失败。
     */
    private static final class HostHook {
        static void install() {
            for (java.lang.reflect.Method m : Activity.class.getDeclaredMethods()) {
                if (!"onActivityResult".equals(m.getName())) continue;
                if (m.getParameterCount() != 3) continue;
                m.setAccessible(true);
                de.robv.android.xposed.XposedBridge.hookMethod(m,
                        new de.robv.android.xposed.XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam p) {
                                try {
                                    if (!(p.args[0] instanceof Integer)) return;
                                    if (((Integer) p.args[0]) != REQ) return;
                                    int result = p.args[1] instanceof Integer
                                            ? (Integer) p.args[1] : 0;
                                    Intent data = p.args[2] instanceof Intent
                                            ? (Intent) p.args[2] : null;
                                    handleResult((Activity) p.thisObject, REQ, result, data);
                                } catch (Throwable ignored) {
                                    pendingTarget = null;
                                }
                            }
                        });
                return;
            }
        }
    }

    private static void onResult(final Activity host, int result, Intent data) {
        final String which = pendingTarget;
        pendingTarget = null;
        if (result != Activity.RESULT_OK || data == null || which == null) return;

        Uri src = data.getData();
        if (src == null) return;

        try {
            // 读取选中的图：Android 13+ 上 ACTION_GET_CONTENT 由系统 PhotoPicker 提供，它的授权只覆盖该次回调
            InputStream in = null;
            String how = "openInputStream";
            try {
                in = host.getContentResolver().openInputStream(src);
            } catch (Throwable t) {
                how = "openInputStream(" + t.getClass().getSimpleName() + ")";
            }
            if (in == null) {
                try {
                    android.content.res.AssetFileDescriptor fd =
                            host.getContentResolver().openAssetFileDescriptor(src, "r");
                    if (fd != null) {
                        in = fd.createInputStream();
                        how = "openAssetFileDescriptor";
                    }
                } catch (Throwable t) {
                    how = "openAssetFileDescriptor(" + t.getClass().getSimpleName() + ")";
                }
            }
            if (in == null) {
                toast(host, "无法读取所选图片（" + how + "）");
                Log.d(T + "read failed via " + how + " uri=" + src);
                return;
            }

            // v1.5：**两个进程都不往微信自己的目录写**。
            //   微信进程（面板）→ 走 provider 的写通道，字节由模块进程落进它自己的 files/
            //   模块进程（设置页）→ 直接写自己的 files/
            // 老版本宿主侧写的是 host.getFilesDir()，等于把一张 1.4MB 的陌生图放进微信沙箱。
            boolean card = Beautify.K_CARD_IMG.equals(which);
            long written = 0;
            java.io.OutputStream os = null;
            try {
                if (Storage.isHostSide()) {
                    // 面板跑在微信进程里：只走 provider（模块侧落盘，微信目录不留文件）。
                    // v1.7.31：manifest 给 BgProvider 加了 forceQueryable，包可见性不再挡路；
                    // 仍然失败就明确报错，绝不再把图片写进微信自己的 files/。
                    try {
                        os = host.getContentResolver().openOutputStream(
                                BgProvider.uriOf(card ? BgProvider.PATH_CARD : BgProvider.PATH_BG));
                        Log.d(T + "saving via provider");
                    } catch (Throwable t) {
                        os = null;
                        Log.d(T + "provider unavailable: " + t.getClass().getSimpleName());
                    }
                    if (os == null) {
                        toast(host, "保存失败：模块通道不可用（请确认乐信已安装并启用）");
                        return;
                    }
                } else {
                    os = new java.io.FileOutputStream(
                            card ? BgProvider.cardFile(host) : BgProvider.file(host), false);
                }
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) { os.write(buf, 0, n); written += n; }
            } finally {
                try { if (os != null) os.close(); } catch (Throwable ignored) { }
                try { in.close(); } catch (Throwable ignored) { }
            }
            if (written <= 0) {
                toast(host, "保存失败");
                return;
            }
            Log.d(T + "background saved via " + how + " -> " + written + "B");

            Storage.setStr(which, "host");
            // 换图版本号：微信进程靠它判断卡片图缓存是否过期（跨进程拿不到文件 mtime）。
            // 不写这一行，换图要等重启微信才生效 —— v1.7.10 之前就是这样。
            if (card) Storage.setStr(Beautify.K_CARD_REV, String.valueOf(System.currentTimeMillis()));
            Storage.setOn(Storage.K_THEME, true);
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    toast(host, "已设置，重进界面生效");
                }
            });
        } catch (Throwable t) {
            Log.d(T + "save failed: " + t.getClass().getSimpleName());
            toast(host, "保存失败：" + t.getClass().getSimpleName());
        }
    }

    private static void toast(Context ctx, String s) {
        try {
            Toast.makeText(ctx, s, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
            // 忽略
        }
    }
}
